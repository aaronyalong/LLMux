package com.aaronyalong.llmux.ollama;

import static com.aaronyalong.llmux.ProviderFixtures.OLLAMA_STREAM_TYPE;
import static com.aaronyalong.llmux.ProviderFixtures.ollamaDone;
import static com.aaronyalong.llmux.ProviderFixtures.ollamaStream;
import static com.aaronyalong.llmux.ProviderFixtures.ollamaText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.aaronyalong.llmux.FakeHttpServer;
import com.aaronyalong.llmux.ProviderFixtures;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.provider.ChatListener;

/**
 * No Spring context. Most tests answer in memory through MockRestServiceServer, as the
 * Claude client's tests do. The last five use the client exactly as the application
 * builds it, against a real socket on this machine. None of them calls a real Ollama.
 * The answers are streams of one JSON object per line, in the shape Ollama documents.
 */
class OllamaClientTests {

	private static final String CHAT_URL = "http://ollama.test/api/chat";

	private static final String ERROR_BODY = """
			{"error": "upstream wording"}
			""";

	private static final MediaType NDJSON = MediaType.parseMediaType(OLLAMA_STREAM_TYPE);

	/** "Hi there" in two pieces, 11 tokens in and 18 out. */
	private static final String ANSWER = ollamaStream("qwen3.5:9b", 11, 18, "stop", "Hi ", "there");

	private MockRestServiceServer server;

	private OllamaClient client;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		client = new OllamaClient(builder, properties("http://ollama.test", Duration.ofSeconds(1)));
	}

	/** Thinking off, as in the default configuration. */
	private static OllamaProperties properties(String baseUrl, Duration readTimeout) {
		return new OllamaProperties(baseUrl, "qwen3.5:9b", false, Duration.ofSeconds(1), readTimeout);
	}

	private void assertFailsWith(Kind expected) {
		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(expected));
	}

	@Test
	void isNamedOllama() {
		assertThat(client.name()).isEqualTo("ollama");
	}

	@Test
	void sendsTheMessageAndReturnsTheReply() {
		server.expect(requestTo(CHAT_URL))
			.andExpect(method(HttpMethod.POST))
			.andExpect(content().json("""
					{"model": "qwen3.5:9b",
					 "messages": [{"role": "user", "content": "Hello"}],
					 "stream": true,
					 "think": false}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess(ANSWER, NDJSON));

		ChatResponse response = client.chat("Hello", ChatListener.NONE);

		// The pieces joined. Ollama's "stop" has become the gateway's "end_turn".
		assertThat(response)
			.isEqualTo(new ChatResponse("Hi there", "ollama", "qwen3.5:9b", StopReason.END_TURN, new ChatResponse.Usage(11, 18)));
		server.verify();
	}

	@Test
	void asksForThinkingWhenItIsSwitchedOn() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer thinkingServer = MockRestServiceServer.bindTo(builder).build();
		OllamaClient thinking = new OllamaClient(builder, new OllamaProperties("http://ollama.test", "qwen3.5:9b",
				true, Duration.ofSeconds(1), Duration.ofSeconds(1)));
		thinkingServer.expect(requestTo(CHAT_URL))
			.andExpect(content().json("""
					{"model": "qwen3.5:9b",
					 "messages": [{"role": "user", "content": "Hello"}],
					 "stream": true,
					 "think": true}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess(ANSWER, NDJSON));

		assertThat(thinking.chat("Hello", ChatListener.NONE).reply()).isEqualTo("Hi there");
		thinkingServer.verify();
	}

	@ParameterizedTest
	@CsvSource({ "stop, END_TURN", "length, MAX_TOKENS", "load, OTHER", "something_new, OTHER" })
	void translatesTheStopReason(String doneReason, StopReason expected) {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withSuccess(ollamaStream("qwen3.5:9b", 1, 2, doneReason, "Hi"), NDJSON));

		assertThat(client.chat("Hello", ChatListener.NONE).stopReason()).isEqualTo(expected);
	}

	@Test
	void aMissingStopReasonIsOther() {
		assertThat(OllamaClient.stopReasonOf(null)).isEqualTo(StopReason.OTHER);
	}

	@Test
	void countsMissingTokenCountsAsZero() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"message": {"role": "assistant", "content": "Hi"}, "done": true, "done_reason": "length"}
				""", NDJSON));

		ChatResponse response = client.chat("Hello", ChatListener.NONE);

		assertThat(response.usage()).isEqualTo(new ChatResponse.Usage(0, 0));
		assertThat(response.stopReason()).isEqualTo(StopReason.MAX_TOKENS);
		// Without a model in the answer, the configured one is reported.
		assertThat(response.model()).isEqualTo("qwen3.5:9b");
	}

	@ParameterizedTest
	@CsvSource({ "400, REJECTED_REQUEST", "401, MISCONFIGURED", "403, MISCONFIGURED", "404, MISCONFIGURED",
			"413, REQUEST_TOO_LARGE", "429, RATE_LIMITED", "500, UNAVAILABLE", "502, UNAVAILABLE",
			"503, OVERLOADED" })
	void mapsErrorStatusToKind(int status, Kind expected) {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertFailsWith(expected);
	}

	@Test
	void passesTheProviderMessageOnForRejectedRequests() {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withRawStatus(400).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.withMessage("upstream wording");
	}

	@Test
	void keepsTheProviderMessageBackWhenTheModelIsMissing() {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withRawStatus(404).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("upstream wording"));
	}

	@Test
	void toleratesAnErrorBodyThatIsNotJson() {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withRawStatus(502).contentType(MediaType.TEXT_HTML).body("<html>Bad Gateway</html>"));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void treatsAnUnreadableSuccessBodyAsUnavailable() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("not json\n", NDJSON));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void tellsTheListenerEachPieceOfTextAndTheCountsAtTheEnd() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess(ANSWER, NDJSON));
		List<String> heard = new ArrayList<>();

		client.chat("Hello", new ChatListener() {
			@Override
			public void onText(String text) {
				heard.add("text " + text);
			}

			@Override
			public void onUsage(String model, long inputTokens, long outputTokens) {
				heard.add("usage " + model + " " + inputTokens + "/" + outputTokens);
			}
		});

		// Ollama counts tokens only on its last line. Before that, only the model is known.
		assertThat(heard).containsExactly("usage qwen3.5:9b 0/0", "text Hi ", "text there",
				"usage qwen3.5:9b 11/18");
	}

	@Test
	void leavesTheModelsThinkingOutOfTheReply() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"model": "qwen3.5:9b", "message": {"role": "assistant", "content": "", "thinking": "The user "}, "done": false}
				{"model": "qwen3.5:9b", "message": {"role": "assistant", "content": "", "thinking": "said hello."}, "done": false}
				"""
				+ ollamaText("qwen3.5:9b", "Hi") + ollamaDone("qwen3.5:9b", "stop", 11, 18), NDJSON));
		List<String> heard = new ArrayList<>();

		assertThat(client.chat("Hello", heard::add).reply()).isEqualTo("Hi");
		assertThat(heard).containsExactly("Hi");
	}

	@Test
	void anErrorLineInsideTheStreamIsUnavailable() {
		// The status was 200 and text had arrived when this went wrong.
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess(ollamaText("qwen3.5:9b", "Hi ") + """
				{"error": "an error was encountered while running the model"}
				""", NDJSON));
		List<String> heard = new ArrayList<>();

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello", heard::add))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE))
			.withMessage("Ollama failed while answering.");
		assertThat(heard).containsExactly("Hi ");
	}

	@Test
	void aStreamThatEndsWithoutItsLastLineIsUnavailable() {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withSuccess(ollamaText("qwen3.5:9b", "Hi ") + ollamaText("qwen3.5:9b", "th"), NDJSON));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void whatTheListenerThrowsComesBackUnchanged() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess(ANSWER, NDJSON));
		IllegalStateException callerHasGone = new IllegalStateException("the caller has gone");

		assertThatThrownBy(() -> client.chat("Hello", text -> {
			throw callerHasGone;
		})).isSameAs(callerHasGone);
	}

	@Test
	void mapsAReadTimeoutToTimeout() {
		server.expect(requestTo(CHAT_URL)).andRespond(withException(new SocketTimeoutException("timed out")));

		assertFailsWith(Kind.TIMEOUT);
	}

	@Test
	void mapsAConnectionFailureToUnavailable() {
		server.expect(requestTo(CHAT_URL)).andRespond(withException(new IOException("connection reset")));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	// From here on: the client as OllamaConfig builds it, over a real socket.

	@Test
	void talksToAServerOverARealSocket() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			ollama.replyWith(200, ANSWER);
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofSeconds(5)));

			assertThat(real.chat("Hello", ChatListener.NONE).reply()).isEqualTo("Hi there");

			assertThat(ollama.requests()).singleElement().satisfies(request -> {
				assertThat(request.method()).isEqualTo("POST");
				assertThat(request.path()).isEqualTo("/api/chat");
				assertThat(request.body()).contains("\"stream\":true")
					.contains("\"think\":false")
					.contains("\"content\":\"Hello\"");
			});
		}
	}

	@Test
	void aServerThatIsNotRunningIsUnavailable() {
		// Nothing listens on port 1, so the connection is refused at once.
		OllamaClient real = new OllamaConfig().ollamaClient(properties("http://127.0.0.1:1", Duration.ofSeconds(5)));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> real.chat("Hello", ChatListener.NONE))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE))
			.withMessage("Ollama could not be reached.");
	}

	@Test
	void anAnswerThatIsStillArrivingWhenTheTimeLimitIsReachedIsATimeout() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			// Nine pieces, 100 ms apart, against a limit of 300 ms for the whole answer.
			ollama.streamWith(OLLAMA_STREAM_TYPE, Duration.ofMillis(100),
					ProviderFixtures.ollamaLines("qwen3.5:9b", 11, 18, "stop", "a", "b", "c", "d", "e", "f", "g", "h"));
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofMillis(300)));
			List<String> heard = new ArrayList<>();

			// Not "unavailable": a timeout is neither retried nor sent to another provider.
			assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> real.chat("Hello", heard::add))
				.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.TIMEOUT));
			assertThat(heard).isNotEmpty().hasSizeLessThan(8);
		}
	}

	@Test
	void hearsAnAnswerPieceByPieceOverARealSocket() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			ollama.streamWith(OLLAMA_STREAM_TYPE, Duration.ofMillis(150),
					ProviderFixtures.ollamaLines("qwen3.5:9b", 11, 18, "stop", "Hi ", "there"));
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofSeconds(5)));
			List<Integer> piecesTheServerHadSentAtEachText = new ArrayList<>();

			real.chat("Hello", text -> piecesTheServerHadSentAtEachText.add(ollama.piecesSent()));

			// The first text was heard while the server still had pieces to send: nothing
			// waited for the whole body. (The answer has three pieces: two texts and the end.)
			assertThat(piecesTheServerHadSentAtEachText).hasSize(2);
			assertThat(piecesTheServerHadSentAtEachText.get(0)).isLessThan(3);
		}
	}

	@Test
	void whenTheListenerFailsOllamaIsHungUpOnAtOnce() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			// An answer that would take three seconds: 15 pieces, 200 ms apart.
			List<String> pieces = ProviderFixtures.ollamaLines("qwen3.5:9b", 11, 18, "stop", "a", "b", "c", "d", "e",
					"f", "g", "h", "i", "j", "k", "l", "m", "n");
			ollama.streamWith(OLLAMA_STREAM_TYPE, Duration.ofMillis(200), pieces);
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofSeconds(10)));
			IllegalStateException callerHasGone = new IllegalStateException("the caller has gone");

			long start = System.nanoTime();
			assertThatThrownBy(() -> real.chat("Hello", text -> {
				throw callerHasGone;
			})).isSameAs(callerHasGone);
			Duration took = Duration.ofNanos(System.nanoTime() - start);

			// Back after the first text, not after reading the rest of the answer...
			assertThat(took).isLessThan(Duration.ofMillis(1500));
			// ...and Ollama finds the connection closed, which is what makes it stop.
			await().atMost(Duration.ofSeconds(2))
				.untilAsserted(() -> assertThat(ollama.abandonedReplies()).isEqualTo(1));
			assertThat(ollama.piecesSent()).isLessThan(pieces.size());
		}
	}

	@Test
	void aServerThatAnswersTooSlowlyIsATimeout() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			ollama.replyWith(200, ANSWER, Duration.ofSeconds(2));
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofMillis(200)));

			assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> real.chat("Hello", ChatListener.NONE))
				.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.TIMEOUT));
		}
	}

}
