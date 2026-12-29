package com.aaronyalong.llmux.ollama;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;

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
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;

/**
 * No Spring context. Most tests answer in memory through MockRestServiceServer, as the
 * Claude client's tests do. The last three use the client exactly as the application
 * builds it, against a real socket on this machine. None of them calls a real Ollama.
 */
class OllamaClientTests {

	private static final String CHAT_URL = "http://ollama.test/api/chat";

	private static final String ERROR_BODY = """
			{"error": "upstream wording"}
			""";

	/** The shape from https://docs.ollama.com/api/chat, with a thinking model's extra field. */
	private static final String ANSWER = """
			{"model": "qwen3.5:9b",
			 "created_at": "2026-12-28T10:00:00.000000Z",
			 "message": {"role": "assistant", "content": "Hi there", "thinking": "The user said hello."},
			 "done": true,
			 "done_reason": "stop",
			 "total_duration": 174560334,
			 "load_duration": 101397084,
			 "prompt_eval_count": 11,
			 "prompt_eval_duration": 13074791,
			 "eval_count": 18,
			 "eval_duration": 52479709}
			""";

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
		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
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
					 "stream": false,
					 "think": false}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess(ANSWER, MediaType.APPLICATION_JSON));

		ChatResponse response = client.chat("Hello");

		// The answer only: a thinking field, if the model sends one, is not part of the reply.
		// Ollama's "stop" has become the gateway's "end_turn".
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
					 "stream": false,
					 "think": true}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess(ANSWER, MediaType.APPLICATION_JSON));

		assertThat(thinking.chat("Hello").reply()).isEqualTo("Hi there");
		thinkingServer.verify();
	}

	@ParameterizedTest
	@CsvSource({ "stop, END_TURN", "length, MAX_TOKENS", "load, OTHER", "something_new, OTHER" })
	void translatesTheStopReason(String doneReason, StopReason expected) {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"model": "qwen3.5:9b", "message": {"role": "assistant", "content": "Hi"},
				 "done": true, "done_reason": "%s"}
				""".formatted(doneReason), MediaType.APPLICATION_JSON));

		assertThat(client.chat("Hello").stopReason()).isEqualTo(expected);
	}

	@Test
	void aMissingStopReasonIsOther() {
		assertThat(OllamaClient.stopReasonOf(null)).isEqualTo(StopReason.OTHER);
	}

	@Test
	void countsMissingTokenCountsAsZero() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"message": {"role": "assistant", "content": "Hi"}, "done": true, "done_reason": "length"}
				""", MediaType.APPLICATION_JSON));

		ChatResponse response = client.chat("Hello");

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

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.withMessage("upstream wording");
	}

	@Test
	void keepsTheProviderMessageBackWhenTheModelIsMissing() {
		server.expect(requestTo(CHAT_URL))
			.andRespond(withRawStatus(404).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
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
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void treatsAnAnswerWithoutAMessageAsUnavailable() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"model": "qwen3.5:9b", "done": true}
				""", MediaType.APPLICATION_JSON));

		assertFailsWith(Kind.UNAVAILABLE);
	}

	@Test
	void treatsAnAnswerThatIsNotDoneAsUnavailable() {
		server.expect(requestTo(CHAT_URL)).andRespond(withSuccess("""
				{"model": "qwen3.5:9b", "message": {"role": "assistant", "content": "Hi th"}, "done": false}
				""", MediaType.APPLICATION_JSON));

		assertFailsWith(Kind.UNAVAILABLE);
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

			assertThat(real.chat("Hello").reply()).isEqualTo("Hi there");

			assertThat(ollama.requests()).singleElement().satisfies(request -> {
				assertThat(request.method()).isEqualTo("POST");
				assertThat(request.path()).isEqualTo("/api/chat");
				assertThat(request.body()).contains("\"stream\":false")
					.contains("\"think\":false")
					.contains("\"content\":\"Hello\"");
			});
		}
	}

	@Test
	void aServerThatIsNotRunningIsUnavailable() {
		// Nothing listens on port 1, so the connection is refused at once.
		OllamaClient real = new OllamaConfig().ollamaClient(properties("http://127.0.0.1:1", Duration.ofSeconds(5)));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> real.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE))
			.withMessage("Ollama could not be reached.");
	}

	@Test
	void aServerThatAnswersTooSlowlyIsATimeout() {
		try (FakeHttpServer ollama = new FakeHttpServer()) {
			ollama.replyWith(200, ANSWER, Duration.ofSeconds(2));
			OllamaClient real = new OllamaConfig().ollamaClient(properties(ollama.baseUrl(), Duration.ofMillis(200)));

			assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> real.chat("Hello"))
				.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.TIMEOUT));
		}
	}

}
