package com.aaronyalong.llmux.claude;

import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_MESSAGE_STOP;
import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_PING;
import static com.aaronyalong.llmux.ProviderFixtures.CLAUDE_STREAM_TYPE;
import static com.aaronyalong.llmux.ProviderFixtures.claudeError;
import static com.aaronyalong.llmux.ProviderFixtures.claudeEvent;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageDelta;
import static com.aaronyalong.llmux.ProviderFixtures.claudeMessageStart;
import static com.aaronyalong.llmux.ProviderFixtures.claudeStream;
import static com.aaronyalong.llmux.ProviderFixtures.claudeText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.aaronyalong.llmux.FakeHttpServer;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.provider.ChatListener;

/**
 * Plain unit tests: no Spring context and no network. MockRestServiceServer replaces the
 * HTTP engine under the RestClient, so every request is answered in memory. The answers
 * are event streams, in the shape the Claude API documents.
 */
class ClaudeClientTests {

	private static final String MESSAGES_URL = "https://claude.test/v1/messages";

	private static final MediaType EVENT_STREAM = MediaType.TEXT_EVENT_STREAM;

	private static final String ERROR_BODY = """
			{"type": "error",
			 "error": {"type": "some_error", "message": "upstream wording"},
			 "request_id": "req_test"}
			""";

	/** Writes down everything a listener is told, in order. */
	private static final class Heard implements ChatListener {

		private final List<String> texts = new ArrayList<>();

		private final List<String> usages = new ArrayList<>();

		@Override
		public void onText(String text) {
			texts.add(text);
		}

		@Override
		public void onUsage(String model, long inputTokens, long outputTokens) {
			usages.add(model + " " + inputTokens + "/" + outputTokens);
		}

	}

	private MockRestServiceServer server;

	private ClaudeClient client;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		client = new ClaudeClient(builder, properties("test-key"));
	}

	private static ClaudeProperties properties(String apiKey) {
		return new ClaudeProperties(apiKey, "https://claude.test", "claude-opus-5-6", 16000, "medium",
				Duration.ofSeconds(1), Duration.ofSeconds(1));
	}

	private void answerWith(String eventStream) {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withSuccess(eventStream, EVENT_STREAM));
	}

	private void assertFailsWith(Kind expected) {
		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(expected));
	}

	@Test
	void sendsTheMessageAndReturnsTheReply() {
		server.expect(requestTo(MESSAGES_URL))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("x-api-key", "test-key"))
			.andExpect(header("anthropic-version", "2026-10-21"))
			.andExpect(header("anthropic-beta", "server-side-fallback-2026-07-01"))
			.andExpect(content().json("""
					{"model": "claude-opus-5-6",
					 "max_tokens": 16000,
					 "messages": [{"role": "user", "content": "Hello"}],
					 "output_config": {"effort": "medium"},
					 "fallbacks": "default",
					 "stream": true}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess(claudeStream("claude-opus-5-6", 12, 34, "end_turn", "Hi ", "there"), EVENT_STREAM));

		ChatResponse response = client.chat("Hello", ChatListener.NONE);

		assertThat(response).isEqualTo(new ChatResponse("Hi there", "claude", "claude-opus-5-6", StopReason.END_TURN,
				new ChatResponse.Usage(12, 34)));
		server.verify();
	}

	@Test
	void tellsTheListenerEachPieceOfTextAndTheCountsAsTheyArrive() {
		answerWith(claudeStream("claude-opus-5-6", 12, 34, "end_turn", "Hi ", "there"));
		Heard heard = new Heard();

		client.chat("Hello", heard);

		assertThat(heard.texts).containsExactly("Hi ", "there");
		// From message_start: the input count is exact, the output count has only begun.
		// From message_delta, at the end: the final output count.
		assertThat(heard.usages).containsExactly("claude-opus-5-6 12/1", "claude-opus-5-6 12/34");
	}

	@Test
	void leavesThinkingAndUnknownEventsOutOfTheReply() {
		answerWith(claudeMessageStart("claude-opus-5-6", 12)
				+ claudeEvent("content_block_start", """
						{"type": "content_block_start", "index": 0, "content_block": {"type": "thinking", "thinking": ""}}""")
				+ claudeEvent("content_block_delta", """
						{"type": "content_block_delta", "index": 0, "delta": {"type": "thinking_delta", "thinking": ""}}""")
				+ claudeEvent("content_block_delta", """
						{"type": "content_block_delta", "index": 0, "delta": {"type": "signature_delta", "signature": "sig"}}""")
				+ claudeEvent("content_block_stop", """
						{"type": "content_block_stop", "index": 0}""")
				+ CLAUDE_PING
				+ claudeEvent("an_event_added_later", """
						{"type": "an_event_added_later", "some_new_field": {"nested": 1}}""")
				+ ": a comment line, which the format allows\n\n"
				+ claudeText("Hi")
				+ claudeMessageDelta("end_turn", 34)
				+ CLAUDE_MESSAGE_STOP);
		Heard heard = new Heard();

		assertThat(client.chat("Hello", heard).reply()).isEqualTo("Hi");
		assertThat(heard.texts).containsExactly("Hi");
	}

	@Test
	void namesTheModelThatTookOverInsideTheStream() {
		// The API's own fallback: the first model declined partway, another one continues.
		answerWith(claudeMessageStart("claude-opus-5-6", 12)
				+ claudeText("Start with ")
				+ claudeEvent("content_block_start", """
						{"type": "content_block_start", "index": 1, "content_block": {"type": "fallback", \
						"from": {"model": "claude-opus-5-6"}, "to": {"model": "claude-opus-5-5"}, \
						"trigger": {"type": "refusal", "category": "cyber"}}}""")
				+ claudeEvent("content_block_stop", """
						{"type": "content_block_stop", "index": 1}""")
				+ claudeText("bounds checks.")
				+ claudeEvent("message_delta", """
						{"type": "message_delta", "delta": {"stop_reason": "end_turn", "stop_sequence": null}, \
						"usage": {"input_tokens": 20, "output_tokens": 30}}""")
				+ CLAUDE_MESSAGE_STOP);
		Heard heard = new Heard();

		ChatResponse response = client.chat("Hello", heard);

		// Nothing that was already received is withdrawn: the reply is both parts.
		assertThat(response.reply()).isEqualTo("Start with bounds checks.");
		assertThat(response.model()).isEqualTo("claude-opus-5-5");
		// The final counts are those of the model that finished the answer.
		assertThat(response.usage()).isEqualTo(new ChatResponse.Usage(20, 30));
		assertThat(heard.usages).containsExactly("claude-opus-5-6 12/1", "claude-opus-5-5 12/1",
				"claude-opus-5-5 20/30");
	}

	@ParameterizedTest
	@CsvSource({ "end_turn, END_TURN", "stop_sequence, END_TURN", "max_tokens, MAX_TOKENS",
			"model_context_window_exceeded, MAX_TOKENS", "pause_turn, OTHER", "tool_use, OTHER",
			"something_new, OTHER" })
	void translatesTheStopReason(String claudeStopReason, StopReason expected) {
		answerWith(claudeStream("claude-opus-5-6", 1, 2, claudeStopReason, "Hi"));

		assertThat(client.chat("Hello", ChatListener.NONE).stopReason()).isEqualTo(expected);
	}

	@Test
	void aMissingStopReasonIsOther() {
		assertThat(ClaudeClient.stopReasonOf(null)).isEqualTo(StopReason.OTHER);
	}

	@ParameterizedTest
	@CsvSource({ "400, REJECTED_REQUEST", "401, MISCONFIGURED", "402, MISCONFIGURED", "403, MISCONFIGURED",
			"404, MISCONFIGURED", "413, REQUEST_TOO_LARGE", "429, RATE_LIMITED", "500, UNAVAILABLE",
			"504, TIMEOUT", "529, OVERLOADED" })
	void mapsErrorStatusToKind(int status, Kind expected) {
		// A request that fails before the stream starts gets an ordinary JSON error.
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertFailsWith(expected);
	}

	@Test
	void passesTheProviderMessageOnForRejectedRequests() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(400).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.withMessage("upstream wording");
	}

	@Test
	void keepsTheProviderMessageBackForCredentialErrors() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(401).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("upstream wording"));
	}

	@Test
	void toleratesAnErrorBodyThatIsNotJson() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(502).contentType(MediaType.TEXT_HTML).body("<html>Bad Gateway</html>"));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@ParameterizedTest
	@CsvSource({ "overloaded_error, OVERLOADED", "rate_limit_error, RATE_LIMITED", "api_error, UNAVAILABLE",
			"timeout_error, TIMEOUT", "invalid_request_error, REJECTED_REQUEST",
			"authentication_error, MISCONFIGURED", "something_new, UNAVAILABLE" })
	void mapsAnErrorEventInsideTheStreamToKind(String errorType, Kind expected) {
		// The status was 200 and text had arrived when this went wrong.
		answerWith(claudeMessageStart("claude-opus-5-6", 12) + claudeText("Hi ") + claudeError(errorType, "Overloaded"));
		Heard heard = new Heard();

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", heard))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(expected));
		assertThat(heard.texts).containsExactly("Hi ");
		assertThat(heard.usages).containsExactly("claude-opus-5-6 12/1");
	}

	@Test
	void aStreamThatEndsWithoutItsLastEventIsUnavailable() {
		answerWith(claudeMessageStart("claude-opus-5-6", 12) + claudeText("Hi ") + claudeMessageDelta("end_turn", 34));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void aConnectionThatBreaksInTheMiddleOfAnAnswerIsUnavailable() {
		byte[] start = (claudeMessageStart("claude-opus-5-6", 12) + claudeText("Hi ")).getBytes(StandardCharsets.UTF_8);
		InputStream broken = new InputStream() {
			@Override
			public int read() throws IOException {
				throw new IOException("connection reset");
			}
		};
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(request -> new MockClientHttpResponse(
					new SequenceInputStream(new ByteArrayInputStream(start), broken), HttpStatus.OK));
		Heard heard = new Heard();

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", heard))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE));
		assertThat(heard.texts).containsExactly("Hi ");
	}

	@Test
	void treatsABodyThatIsNotAnEventStreamAsUnavailable() {
		answerWith("not an event stream");

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void treatsAnEventThatIsNotJsonAsUnavailable() {
		answerWith(claudeMessageStart("claude-opus-5-6", 12) + "event: content_block_delta\ndata: {not json\n\n");

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void reportsARefusal() {
		answerWith(claudeMessageStart("claude-opus-5-6", 12) + claudeMessageDelta("refusal", 0) + CLAUDE_MESSAGE_STOP);

		assertFailsWith(Kind.REFUSED);
	}

	@Test
	void whatTheListenerThrowsComesBackUnchanged() {
		answerWith(claudeStream("claude-opus-5-6", 12, 34, "end_turn", "Hi ", "there"));
		IllegalStateException callerHasGone = new IllegalStateException("the caller has gone");
		List<String> heard = new ArrayList<>();

		assertThatThrownBy(() -> client.chat("Hello", text -> {
			heard.add(text);
			throw callerHasGone;
		})).isSameAs(callerHasGone);

		// Reading stopped at once: the second piece of text was never passed on.
		assertThat(heard).containsExactly("Hi ");
	}

	@Test
	void whenTheListenerFailsTheApiIsHungUpOnAtOnce() {
		// The client as ClaudeConfig builds it, over a real socket, and an answer that would
		// take three seconds: 15 pieces, 200 ms apart.
		try (FakeHttpServer claudeApi = new FakeHttpServer()) {
			List<String> pieces = new ArrayList<>();
			pieces.add(claudeMessageStart("claude-opus-5-6", 12));
			for (int i = 0; i < 14; i++) {
				pieces.add(claudeText("word "));
			}
			claudeApi.streamWith(CLAUDE_STREAM_TYPE, Duration.ofMillis(200), pieces);
			ClaudeClient real = new ClaudeConfig().claudeClient(new ClaudeProperties("key-from-test",
					claudeApi.baseUrl(), "claude-opus-5-6", 16000, "medium", Duration.ofSeconds(1),
					Duration.ofSeconds(10)));
			IllegalStateException callerHasGone = new IllegalStateException("the caller has gone");

			long start = System.nanoTime();
			assertThatThrownBy(() -> real.chat("Hello", text -> {
				throw callerHasGone;
			})).isSameAs(callerHasGone);
			Duration took = Duration.ofNanos(System.nanoTime() - start);

			// Back after the first text, not after reading the rest of the answer...
			assertThat(took).isLessThan(Duration.ofMillis(1500));
			// ...and the API finds the connection closed, which is what makes it stop.
			await().atMost(Duration.ofSeconds(2))
				.untilAsserted(() -> assertThat(claudeApi.abandonedReplies()).isEqualTo(1));
			assertThat(claudeApi.piecesSent()).isLessThan(pieces.size());
		}
	}

	@Test
	void mapsAReadTimeoutToTimeout() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withException(new SocketTimeoutException("timed out")));

		assertFailsWith(Kind.TIMEOUT);
	}

	@Test
	void mapsAConnectionFailureToUnavailable() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withException(new IOException("connection reset")));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void doesNotCallTheApiWithoutAKey() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer untouched = MockRestServiceServer.bindTo(builder).build();
		ClaudeClient withoutKey = new ClaudeClient(builder, properties(" "));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> withoutKey.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.NOT_CONFIGURED));
		untouched.verify();
	}

	@Test
	void doesNotPrintTheKey() {
		assertThat(properties("secret-value").toString()).doesNotContain("secret-value");
	}

}
