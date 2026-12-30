package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.SseEvent;
import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.inflight.CallsInFlightConfig;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.provider.ChatListener;
import com.aaronyalong.llmux.provider.ProviderChain;
import com.aaronyalong.llmux.provider.StreamInterruptedException;
import com.aaronyalong.llmux.security.SecurityConfig;
import com.aaronyalong.llmux.usage.UsageRecorder;

/**
 * Web-layer tests. ProviderChain, UsageRecorder and ApiKeyService are replaced by Mockito
 * mocks, so these check only what the security rules, the controller, the streamer and
 * the exception handler do. No database is started here: the mocked ApiKeyService knows
 * one key.
 *
 * <p>A slice does not pick up {@code @Service} classes, so ChatStreamer is imported by
 * name. CallsInFlightConfig is imported too: the controller needs the slot its interceptor
 * takes for each request. With the default of 500 slots it refuses nothing here.
 */
@WebMvcTest(ChatController.class)
@Import({ SecurityConfig.class, ChatStreamer.class, CallsInFlightConfig.class })
class ChatControllerTests {

	private static final String KEY = "llmux_a-key-for-these-tests";

	private final Project alfred = new Project("alfred");

	private ApiKey apiKey;

	@Autowired
	private MockMvcTester mvc;

	@MockitoBean
	private ProviderChain providers;

	@MockitoBean
	private UsageRecorder usage;

	@MockitoBean
	private ApiKeyService apiKeys;

	@BeforeEach
	void knowOneKey() {
		apiKey = mock(ApiKey.class);
		given(apiKey.getProject()).willReturn(alfred);
		given(apiKeys.findActive(KEY)).willReturn(Optional.of(apiKey));
	}

	/** A request with the valid key. */
	private MvcTestResult postChat(String json) {
		return postChat(json, "Bearer " + KEY);
	}

	private MvcTestResult postChat(String json, String authorization) {
		var request = mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content(json);
		if (authorization != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, authorization);
		}
		return request.exchange();
	}

	private void assertUnauthenticated(MvcTestResult result) {
		assertThat(result).hasStatus(401)
			.hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
			.hasHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("unauthenticated");
		then(providers).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void rejectsARequestWithoutAKey() {
		assertUnauthenticated(postChat("""
				{"message": "Hello"}
				""", null));
	}

	@Test
	void rejectsAKeyTheServiceDoesNotKnow() {
		assertUnauthenticated(postChat("""
				{"message": "Hello"}
				""", "Bearer llmux_some-other-key"));
	}

	@Test
	void rejectsAnotherAuthorizationScheme() {
		assertUnauthenticated(postChat("""
				{"message": "Hello"}
				""", "Basic " + KEY));
		then(apiKeys).shouldHaveNoInteractions();
	}

	@Test
	void checksTheKeyBeforeTheBody() {
		// Malformed JSON would be a 400, but an anonymous caller never gets that far.
		assertUnauthenticated(postChat("{not json", null));
	}

	@Test
	void acceptsTheSchemeInAnyCase() {
		given(providers.chat("Hello"))
			.willReturn(new ChatResponse("Hi there", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(12, 34)));

		assertThat(postChat("""
				{"message": "Hello"}
				""", "bearer " + KEY)).hasStatusOk();
	}

	@Test
	void returnsTheReply() {
		given(providers.chat("Hello"))
			.willReturn(new ChatResponse("Hi there", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(12, 34)));

		MvcTestResult result = postChat("""
				{"message": "Hello"}
				""");

		assertThat(result).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				{"reply": "Hi there",
				 "provider": "claude",
				 "model": "claude-opus-5-6",
				 "stopReason": "end_turn",
				 "usage": {"inputTokens": 12, "outputTokens": 34}}
				""");
		// One usage record, for the key the caller sent.
		then(usage).should()
			.record(same(apiKey), eq("claude"), eq("claude-opus-5-6"), eq(12L), eq(34L), any(Duration.class));
	}

	@ParameterizedTest
	@CsvSource({ "END_TURN, end_turn", "MAX_TOKENS, max_tokens", "OTHER, other" })
	void writesTheStopReasonInLowerCase(StopReason stopReason, String inJson) {
		given(providers.chat("Hello")).willReturn(
				new ChatResponse("Hi", "ollama", "qwen3.5:9b", stopReason, new ChatResponse.Usage(1, 2)));

		assertThat(postChat("""
				{"message": "Hello"}
				""")).hasStatusOk().bodyJson().extractingPath("$.stopReason").isEqualTo(inJson);
	}

	@Test
	void doesNotStreamUnlessAsked() {
		given(providers.chat("Hello")).willReturn(new ChatResponse("Hi there", "claude", "claude-opus-5-6",
				StopReason.END_TURN, new ChatResponse.Usage(12, 34)));

		MvcTestResult result = postChat("""
				{"message": "Hello", "stream": false}
				""");

		assertThat(result).hasStatusOk().hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
		assertThat(result).bodyJson().extractingPath("$.reply").isEqualTo("Hi there");
	}

	@Test
	void doesNotStreamWhenTheFlagIsNull() {
		given(providers.chat("Hello")).willReturn(new ChatResponse("Hi there", "claude", "claude-opus-5-6",
				StopReason.END_TURN, new ChatResponse.Usage(12, 34)));

		assertThat(postChat("""
				{"message": "Hello", "stream": null}
				""")).hasStatusOk().hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
	}

	@Test
	void rejectsAStreamFlagThatIsNotTrueOrFalse() {
		assertThat(postChat("""
				{"message": "Hello", "stream": "sometimes"}
				""")).hasStatus(400);
		then(providers).shouldHaveNoInteractions();
	}

	// From here on: "stream": true.

	private static final String STREAM_HELLO = """
			{"message": "Hello", "stream": true}
			""";

	private List<SseEvent> eventsOf(MvcTestResult result) throws Exception {
		assertThat(result).hasStatusOk().hasContentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM);
		return SseEvent.parse(result.getResponse().getContentAsString());
	}

	@Test
	void streamsTheAnswerAsEvents() throws Exception {
		given(providers.chat(eq("Hello"), any(ChatListener.class))).willAnswer(call -> {
			ChatListener listener = call.getArgument(1);
			listener.onText("Hi ");
			listener.onText("there");
			return new ChatResponse("Hi there", "claude", "claude-opus-5-6", StopReason.END_TURN,
					new ChatResponse.Usage(12, 34));
		});

		List<SseEvent> events = eventsOf(postChat(STREAM_HELLO));

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "delta", "done");
		assertThat(events.get(0).data()).isEqualTo("{\"text\":\"Hi \"}");
		assertThat(events.get(1).data()).isEqualTo("{\"text\":\"there\"}");
		// Everything a ChatResponse has, except the reply the deltas already carried.
		assertThat(events.get(2).data()).isEqualTo("{\"provider\":\"claude\",\"model\":\"claude-opus-5-6\","
				+ "\"stopReason\":\"end_turn\",\"usage\":{\"inputTokens\":12,\"outputTokens\":34}}");
		then(usage).should()
			.record(same(apiKey), eq("claude"), eq("claude-opus-5-6"), eq(12L), eq(34L), any(Duration.class));
	}

	@Test
	void aStreamThatNoProviderCouldStartEndsWithOneErrorEvent() throws Exception {
		given(providers.chat(eq("Hello"), any(ChatListener.class)))
			.willThrow(new ProviderException(Kind.OVERLOADED, "what went wrong"));

		List<SseEvent> events = eventsOf(postChat(STREAM_HELLO));

		// The status is 200: it was sent before the provider was asked. The error event
		// carries what the HTTP error would have been, with the same code.
		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.name()).isEqualTo("error");
			assertThat(event.data()).contains("\"code\":\"provider_overloaded\"")
				.contains("\"status\":503")
				.contains("\"detail\":\"what went wrong\"");
		});
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void aStreamTheProviderCutShortEndsWithAnErrorEventAndIsRecordedAsInterrupted() throws Exception {
		given(providers.chat(eq("Hello"), any(ChatListener.class))).willAnswer(call -> {
			ChatListener listener = call.getArgument(1);
			listener.onText("Hi ");
			ProviderException failure = new ProviderException(Kind.UNAVAILABLE, "what went wrong");
			throw new StreamInterruptedException("claude", "claude-opus-5-6", 12, 1, failure, failure);
		});

		List<SseEvent> events = eventsOf(postChat(STREAM_HELLO));

		assertThat(events).extracting(SseEvent::name).containsExactly("delta", "error");
		assertThat(events.get(1).data()).contains("\"code\":\"provider_unavailable\"");
		then(usage).should()
			.recordInterrupted(same(apiKey), eq("claude"), eq("claude-opus-5-6"), eq(12L), eq(1L),
					any(Duration.class));
		then(usage).shouldHaveNoMoreInteractions();
	}

	@Test
	void anUnexpectedFailureEndsTheStreamWithAnErrorEventThatSaysNothingInternal() throws Exception {
		given(providers.chat(eq("Hello"), any(ChatListener.class)))
			.willThrow(new IllegalStateException("a secret detail of the implementation"));

		List<SseEvent> events = eventsOf(postChat(STREAM_HELLO));

		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.name()).isEqualTo("error");
			assertThat(event.data()).contains("\"code\":\"internal_error\"").doesNotContain("secret detail");
		});
	}

	@Test
	void aStreamRequestWithoutAKeyIsAnOrdinary401() {
		assertUnauthenticated(postChat(STREAM_HELLO, null));
	}

	@Test
	void aStreamRequestWithABlankMessageIsAnOrdinary400() {
		MvcTestResult result = postChat("""
				{"message": " ", "stream": true}
				""");

		assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("invalid_request");
		then(providers).shouldHaveNoInteractions();
	}

	@Test
	void rejectsABlankMessage() {
		MvcTestResult result = postChat("""
				{"message": "  "}
				""");

		assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("invalid_request");
		assertThat(result).bodyJson().extractingPath("$.errors.message").isEqualTo("must not be blank");
		then(providers).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void rejectsAMissingMessage() {
		assertThat(postChat("{}")).hasStatus(400);
		then(providers).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void rejectsMalformedJson() {
		MvcTestResult result = postChat("{not json");

		assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		then(providers).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@ParameterizedTest
	@CsvSource({ "REJECTED_REQUEST, 400, provider_rejected_request",
			"REQUEST_TOO_LARGE, 413, provider_request_too_large", "REFUSED, 422, provider_refused",
			"RATE_LIMITED, 429, provider_rate_limited", "MISCONFIGURED, 500, provider_misconfigured",
			"UNAVAILABLE, 502, provider_unavailable", "NOT_CONFIGURED, 503, provider_not_configured",
			"OVERLOADED, 503, provider_overloaded", "TIMEOUT, 504, provider_timeout" })
	void mapsProviderErrorsToStatusCodes(Kind kind, int status, String code) {
		given(providers.chat(anyString())).willThrow(new ProviderException(kind, "what went wrong"));

		MvcTestResult result = postChat("""
				{"message": "Hello"}
				""");

		assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("what went wrong");
		then(usage).shouldHaveNoInteractions();
	}

}
