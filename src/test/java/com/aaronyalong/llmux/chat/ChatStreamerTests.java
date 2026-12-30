package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.inflight.CallsInFlight;
import com.aaronyalong.llmux.inflight.CallsInFlight.Slot;
import com.aaronyalong.llmux.provider.ChatListener;
import com.aaronyalong.llmux.provider.ProviderChain;
import com.aaronyalong.llmux.usage.UsageRecorder;

/**
 * The streamer by itself. What a stream sends and records is tested through the web
 * layer in ChatControllerTests and over a real connection in ChatStreamOverHttpTests.
 */
class ChatStreamerTests {

	private final ProviderChain providers = mock(ProviderChain.class);

	private final UsageRecorder usage = mock(UsageRecorder.class);

	/**
	 * The request thread returns as soon as the stream has been started, and for the web
	 * server the request is then over for the moment. The stream's place among the calls
	 * in flight must stay taken until the provider call has ended.
	 */
	@Test
	@Timeout(value = 30, unit = TimeUnit.SECONDS)
	void aRunningStreamKeepsItsSlotWhenTheRequestEndsAndGivesItBackWhenTheStreamEnds() {
		CallsInFlight calls = new CallsInFlight(1);
		Slot slot = calls.tryEnter().orElseThrow();
		CountDownLatch providerIsCalled = new CountDownLatch(1);
		CountDownLatch providerMayAnswer = new CountDownLatch(1);
		given(providers.chat(anyString(), any(ChatListener.class))).willAnswer(call -> {
			providerIsCalled.countDown();
			providerMayAnswer.await();
			return new ChatResponse("Hi", "claude", "claude-opus-5-6", StopReason.END_TURN,
					new ChatResponse.Usage(12, 34));
		});
		ChatStreamer streamer = new ChatStreamer(providers, usage);
		try {
			streamer.start(mock(ApiKey.class), "Hello", slot);
			await().atMost(Duration.ofSeconds(10)).until(() -> providerIsCalled.getCount() == 0);

			slot.requestEnded();

			assertThat(calls.inFlight()).isEqualTo(1);
			assertThat(calls.tryEnter()).isEmpty();

			providerMayAnswer.countDown();
			await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(calls.inFlight()).isZero());
		}
		finally {
			providerMayAnswer.countDown();
			streamer.stop();
		}
	}

	/**
	 * A stream takes its slot over from the request, so the end of the request no longer
	 * gives the slot back. If the stream's work then never starts, nothing would. Here
	 * the streamer has been stopped, as it is when the application shuts down, and
	 * refuses new work.
	 */
	@Test
	void aStreamThatNeverStartsGivesItsSlotBack() {
		CallsInFlight calls = new CallsInFlight(1);
		Slot slot = calls.tryEnter().orElseThrow();
		ChatStreamer streamer = new ChatStreamer(providers, usage);
		streamer.stop();

		assertThatThrownBy(() -> streamer.start(mock(ApiKey.class), "Hello", slot))
			.isInstanceOf(RejectedExecutionException.class);

		assertThat(calls.inFlight()).isZero();
		// And it stays given back when the request then ends, as it would after this failure.
		assertThat(calls.tryEnter()).isPresent();
		assertThat(calls.tryEnter()).isEmpty();
		then(providers).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

}
