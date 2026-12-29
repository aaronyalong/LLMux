package com.aaronyalong.llmux.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;

/**
 * Plain unit tests: no Spring, no network and no real waiting. The providers are small
 * scripted fakes, and the waits between retries are written to a list instead of slept.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProviderChainTests {

	private static final List<Duration> TWO_RETRIES = List.of(Duration.ofMillis(500), Duration.ofSeconds(1));

	/** Fails with the scripted kinds, one per call, then with {@code afterwards}, or answers if that is null. */
	private static final class ScriptedProvider implements ChatProvider {

		private final String name;

		private final Queue<Kind> failures = new ArrayDeque<>();

		private Kind afterwards;

		/** Passed to the listener on every call, before the call fails or answers. */
		private List<String> textBeforeTheOutcome = List.of();

		private final List<ProviderException> thrown = new ArrayList<>();

		private int calls;

		ScriptedProvider(String name) {
			this.name = name;
		}

		ScriptedProvider failsOnceWith(Kind kind) {
			failures.add(kind);
			return this;
		}

		ScriptedProvider alwaysFailsWith(Kind kind) {
			afterwards = kind;
			return this;
		}

		ScriptedProvider firstSays(String... texts) {
			textBeforeTheOutcome = List.of(texts);
			return this;
		}

		@Override
		public String name() {
			return name;
		}

		@Override
		public ChatResponse chat(String message, ChatListener listener) {
			calls++;
			listener.onUsage(name + "-model", 10, 1);
			for (String text : textBeforeTheOutcome) {
				listener.onText(text);
			}
			Kind kind = failures.isEmpty() ? afterwards : failures.poll();
			if (kind != null) {
				ProviderException failure = new ProviderException(kind, name + " failed: " + kind);
				thrown.add(failure);
				throw failure;
			}
			return new ChatResponse("reply to " + message, name, name + "-model", StopReason.END_TURN,
					new ChatResponse.Usage(1, 2));
		}

	}

	private final ScriptedProvider primary = new ScriptedProvider("primary");

	private final ScriptedProvider fallback = new ScriptedProvider("fallback");

	private final List<Duration> waits = new ArrayList<>();

	private ProviderChain chainOf(ChatProvider... providers) {
		List<String> order = List.of(providers).stream().map(ChatProvider::name).toList();
		return new ProviderChain(List.of(providers), order, TWO_RETRIES, waits::add);
	}

	private static List<String> linesContaining(CapturedOutput output, String text) {
		return output.getAll().lines().filter(line -> line.contains(text)).toList();
	}

	@Test
	void thePrimaryAnswersAndTheFallbackIsNotAsked() {
		ChatResponse response = chainOf(primary, fallback).chat("Hello");

		assertThat(response.provider()).isEqualTo("primary");
		assertThat(response.reply()).isEqualTo("reply to Hello");
		assertThat(primary.calls).isEqualTo(1);
		assertThat(fallback.calls).isZero();
		assertThat(waits).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(names = { "RATE_LIMITED", "OVERLOADED", "UNAVAILABLE" })
	void aProviderInTroubleIsRetriedTwiceThenTheFallbackAnswers(Kind kind, CapturedOutput output) {
		primary.alwaysFailsWith(kind);

		ChatResponse response = chainOf(primary, fallback).chat("Hello");

		assertThat(response.provider()).isEqualTo("fallback");
		// The first attempt plus two retries, with the configured waits in between.
		assertThat(primary.calls).isEqualTo(3);
		assertThat(waits).containsExactly(Duration.ofMillis(500), Duration.ofSeconds(1));
		assertThat(fallback.calls).isEqualTo(1);
		// A warning, not an error: nothing is misconfigured.
		assertThat(linesContaining(output, "Falling back to fallback")).singleElement()
			.asString()
			.contains("WARN")
			.doesNotContain("ERROR");
	}

	@Test
	void aProviderThatRecoversOnARetryAnswersItself() {
		primary.failsOnceWith(Kind.OVERLOADED);

		ChatResponse response = chainOf(primary, fallback).chat("Hello");

		assertThat(response.provider()).isEqualTo("primary");
		assertThat(primary.calls).isEqualTo(2);
		assertThat(waits).containsExactly(Duration.ofMillis(500));
		assertThat(fallback.calls).isZero();
	}

	@ParameterizedTest
	@EnumSource(names = { "NOT_CONFIGURED", "MISCONFIGURED" })
	void aProviderThatCannotBeUsedFallsBackAtOnceWithAnErrorInTheLog(Kind kind, CapturedOutput output) {
		primary.alwaysFailsWith(kind);

		ChatResponse response = chainOf(primary, fallback).chat("Hello");

		assertThat(response.provider()).isEqualTo("fallback");
		// No retry: the same key or model would be rejected again.
		assertThat(primary.calls).isEqualTo(1);
		assertThat(waits).isEmpty();
		assertThat(linesContaining(output, "Provider primary cannot be used (" + kind + ")")).singleElement()
			.asString()
			.contains("ERROR")
			.contains("Falling back to fallback");
	}

	@Test
	void thatErrorIsLoggedForEveryRequestNotOnce(CapturedOutput output) {
		primary.alwaysFailsWith(Kind.MISCONFIGURED);
		ProviderChain chain = chainOf(primary, fallback);

		chain.chat("One");
		chain.chat("Two");
		chain.chat("Three");

		assertThat(linesContaining(output, "Provider primary cannot be used (MISCONFIGURED)")).hasSize(3)
			.allSatisfy(line -> assertThat(line).contains("ERROR"));
	}

	@ParameterizedTest
	@EnumSource(names = { "REJECTED_REQUEST", "REQUEST_TOO_LARGE", "REFUSED", "TIMEOUT" })
	void aFailureThatIsNotTheProvidersFaultGoesToTheCaller(Kind kind) {
		primary.alwaysFailsWith(kind);

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chainOf(primary, fallback).chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(kind));

		// One attempt, no retry, and the request is not shown to another provider.
		assertThat(primary.calls).isEqualTo(1);
		assertThat(waits).isEmpty();
		assertThat(fallback.calls).isZero();
	}

	@Test
	void whenEveryProviderFailsTheCallerGetsThePrimarysError() {
		primary.alwaysFailsWith(Kind.OVERLOADED);
		fallback.alwaysFailsWith(Kind.UNAVAILABLE);

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chainOf(primary, fallback).chat("Hello"))
			.satisfies(ex -> {
				assertThat(ex.kind()).isEqualTo(Kind.OVERLOADED);
				// The primary's last attempt, with its cause intact; not a copy and not the fallback's.
				assertThat(ex).isSameAs(primary.thrown.get(2));
			});

		// The fallback gets the same retries as the primary.
		assertThat(primary.calls).isEqualTo(3);
		assertThat(fallback.calls).isEqualTo(3);
	}

	@Test
	void aFallbackThatRejectsTheRequestDoesNotReplaceThePrimarysError() {
		primary.alwaysFailsWith(Kind.UNAVAILABLE);
		fallback.alwaysFailsWith(Kind.REJECTED_REQUEST);

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chainOf(primary, fallback).chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE));

		assertThat(fallback.calls).isEqualTo(1);
	}

	@Test
	void aSingleProviderIsRetriedAndThenItsErrorGoesToTheCaller() {
		primary.alwaysFailsWith(Kind.RATE_LIMITED);

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chainOf(primary).chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.RATE_LIMITED));

		assertThat(primary.calls).isEqualTo(3);
	}

	@Test
	void theThirdProviderIsAskedWhenTheFirstTwoFail() {
		ScriptedProvider third = new ScriptedProvider("third");
		primary.alwaysFailsWith(Kind.UNAVAILABLE);
		fallback.alwaysFailsWith(Kind.MISCONFIGURED);

		assertThat(chainOf(primary, fallback, third).chat("Hello").provider()).isEqualTo("third");
	}

	@Test
	void withNoRetryDelaysThereAreNoRetries() {
		primary.alwaysFailsWith(Kind.OVERLOADED);
		ProviderChain chain = new ProviderChain(List.of(primary, fallback), List.of("primary", "fallback"), List.of(),
				waits::add);

		assertThat(chain.chat("Hello").provider()).isEqualTo("fallback");
		assertThat(primary.calls).isEqualTo(1);
		assertThat(waits).isEmpty();
	}

	@Test
	void theOrderComesFromTheConfigurationNotFromTheListOfBeans() {
		ProviderChain chain = new ProviderChain(List.of(primary, fallback), List.of("fallback", "primary"),
				TWO_RETRIES, waits::add);

		assertThat(chain.chat("Hello").provider()).isEqualTo("fallback");
		assertThat(primary.calls).isZero();
	}

	@Test
	void aProviderThatIsNotNamedIsNeverAsked() {
		primary.alwaysFailsWith(Kind.UNAVAILABLE);
		ProviderChain chain = new ProviderChain(List.of(primary, fallback), List.of("primary"), TWO_RETRIES,
				waits::add);

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chain.chat("Hello"));
		assertThat(fallback.calls).isZero();
	}

	@Test
	void anInterruptedWaitEndsTheCallWithoutAskingAnyoneElse() {
		primary.alwaysFailsWith(Kind.OVERLOADED);
		ProviderChain chain = new ProviderChain(List.of(primary, fallback), List.of("primary", "fallback"),
				TWO_RETRIES, delay -> {
					throw new InterruptedException("shutting down");
				});

		try {
			assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> chain.chat("Hello"))
				.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.OVERLOADED));
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
			assertThat(primary.calls).isEqualTo(1);
			assertThat(fallback.calls).isZero();
		}
		finally {
			// Clear the flag, or the next test on this thread would start interrupted.
			Thread.interrupted();
		}
	}

	// From here on: a caller that is streaming.

	@Test
	void aStreamingCallerHearsTheTextAndGetsTheFinishedReply() {
		primary.firstSays("Hi ", "there");
		List<String> heard = new ArrayList<>();

		ChatResponse response = chainOf(primary, fallback).chat("Hello", heard::add);

		assertThat(heard).containsExactly("Hi ", "there");
		assertThat(response.provider()).isEqualTo("primary");
	}

	@Test
	void aStreamFallsBackWhileTheCallerHasBeenSentNothing() {
		primary.alwaysFailsWith(Kind.OVERLOADED);
		fallback.firstSays("Hi");
		List<String> heard = new ArrayList<>();

		ChatResponse response = chainOf(primary, fallback).chat("Hello", heard::add);

		assertThat(response.provider()).isEqualTo("fallback");
		assertThat(primary.calls).isEqualTo(3);
		assertThat(heard).containsExactly("Hi");
	}

	@ParameterizedTest
	@EnumSource(names = { "OVERLOADED", "MISCONFIGURED", "TIMEOUT" })
	void aStreamThatFailsAfterTextWasSentIsNeitherRetriedNorSentElsewhere(Kind kind) {
		primary.firstSays("Hi ").alwaysFailsWith(kind);
		List<String> heard = new ArrayList<>();

		assertThatExceptionOfType(StreamInterruptedException.class)
			.isThrownBy(() -> chainOf(primary, fallback).chat("Hello", heard::add))
			.satisfies(cut -> {
				assertThat(cut.provider()).isEqualTo("primary");
				// What the provider had reported before it failed.
				assertThat(cut.model()).isEqualTo("primary-model");
				assertThat(cut.inputTokens()).isEqualTo(10);
				assertThat(cut.outputTokens()).isEqualTo(1);
				assertThat(cut.failure()).isSameAs(primary.thrown.get(0));
			});

		// A second answer cannot be joined to half of a first one.
		assertThat(heard).containsExactly("Hi ");
		assertThat(primary.calls).isEqualTo(1);
		assertThat(waits).isEmpty();
		assertThat(fallback.calls).isZero();
	}

	@Test
	void aCallerThatStopsListeningEndsTheCallAndIsNotAProviderFailure() {
		primary.firstSays("Hi ", "there");
		IllegalStateException callerHasGone = new IllegalStateException("the caller has gone");

		assertThatExceptionOfType(StreamInterruptedException.class)
			.isThrownBy(() -> chainOf(primary, fallback).chat("Hello", text -> {
				throw callerHasGone;
			}))
			.satisfies(cut -> {
				assertThat(cut.failure()).isNull();
				assertThat(cut.getCause()).isSameAs(callerHasGone);
				assertThat(cut.provider()).isEqualTo("primary");
				assertThat(cut.inputTokens()).isEqualTo(10);
			});

		assertThat(primary.calls).isEqualTo(1);
		assertThat(fallback.calls).isZero();
	}

	@Test
	void aCallerThatIsNotStreamingStillGetsAFallbackAfterPartOfAnAnswer() {
		// The provider produced text and then failed. Nothing had been passed on, so the
		// usual rules apply to the end.
		primary.firstSays("Hi ").alwaysFailsWith(Kind.OVERLOADED);

		ChatResponse response = chainOf(primary, fallback).chat("Hello");

		assertThat(response.provider()).isEqualTo("fallback");
		assertThat(primary.calls).isEqualTo(3);
	}

	@Test
	void refusesToStartWithAnUnknownProviderName() {
		assertThatIllegalStateException()
			.isThrownBy(() -> new ProviderChain(List.of(primary, fallback), List.of("primary", "olama"), TWO_RETRIES))
			.withMessageContaining("'olama'")
			.withMessageContaining("[primary, fallback]");
	}

	@Test
	void refusesToStartWithNoProviders() {
		assertThatIllegalStateException()
			.isThrownBy(() -> new ProviderChain(List.of(primary, fallback), List.of(), TWO_RETRIES))
			.withMessageContaining("llmux.providers is empty");
	}

	@Test
	void refusesToStartWhenAProviderIsNamedTwice() {
		assertThatIllegalStateException()
			.isThrownBy(() -> new ProviderChain(List.of(primary, fallback), List.of("primary", "primary"), TWO_RETRIES))
			.withMessageContaining("more than once");
	}

	@Test
	void refusesToStartWhenTwoProvidersShareAName() {
		assertThatIllegalStateException().isThrownBy(() -> new ProviderChain(
				List.of(primary, new ScriptedProvider("primary")), List.of("primary"), TWO_RETRIES))
			.withMessageContaining("Two providers are named 'primary'");
	}

	@Test
	void refusesToStartWithANegativeRetryDelay() {
		assertThatIllegalStateException().isThrownBy(() -> new ProviderChain(List.of(primary), List.of("primary"),
				List.of(Duration.ofMillis(-1))))
			.withMessageContaining("negative");
	}

}
