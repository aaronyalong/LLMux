package com.aaronyalong.llmux.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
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

import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;

/**
 * Plain unit tests: no Spring context and no network. MockRestServiceServer replaces the
 * HTTP engine under the RestClient, so every request is answered in memory.
 */
class ClaudeClientTests {

	private static final String MESSAGES_URL = "https://claude.test/v1/messages";

	private static final String ERROR_BODY = """
			{"type": "error",
			 "error": {"type": "some_error", "message": "upstream wording"},
			 "request_id": "req_test"}
			""";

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
					 "fallbacks": "default"}
					""", JsonCompareMode.STRICT))
			.andRespond(withSuccess("""
					{"id": "msg_test", "type": "message", "role": "assistant",
					 "model": "claude-opus-5-6",
					 "content": [
					   {"type": "thinking", "thinking": "", "signature": "sig"},
					   {"type": "text", "text": "Hi "},
					   {"type": "text", "text": "there"}],
					 "stop_reason": "end_turn",
					 "stop_details": null,
					 "usage": {"input_tokens": 12, "output_tokens": 34, "some_new_field": 1}}
					""", MediaType.APPLICATION_JSON));

		ChatResponse response = client.chat("Hello");

		assertThat(response)
			.isEqualTo(new ChatResponse("Hi there", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(12, 34)));
		server.verify();
	}

	@ParameterizedTest
	@CsvSource({ "end_turn, END_TURN", "stop_sequence, END_TURN", "max_tokens, MAX_TOKENS",
			"model_context_window_exceeded, MAX_TOKENS", "pause_turn, OTHER", "tool_use, OTHER",
			"something_new, OTHER" })
	void translatesTheStopReason(String claudeStopReason, StopReason expected) {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withSuccess("""
				{"model": "claude-opus-5-6", "content": [{"type": "text", "text": "Hi"}],
				 "stop_reason": "%s", "usage": {"input_tokens": 1, "output_tokens": 2}}
				""".formatted(claudeStopReason), MediaType.APPLICATION_JSON));

		assertThat(client.chat("Hello").stopReason()).isEqualTo(expected);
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
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(expected));
	}

	@Test
	void passesTheProviderMessageOnForRejectedRequests() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(400).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.withMessage("upstream wording");
	}

	@Test
	void keepsTheProviderMessageBackForCredentialErrors() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(401).contentType(MediaType.APPLICATION_JSON).body(ERROR_BODY));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("upstream wording"));
	}

	@Test
	void toleratesAnErrorBodyThatIsNotJson() {
		server.expect(requestTo(MESSAGES_URL))
			.andRespond(withRawStatus(502).contentType(MediaType.TEXT_HTML).body("<html>Bad Gateway</html>"));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE));
	}

	@Test
	void treatsAnUnreadableSuccessBodyAsUnavailable() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE));
	}

	@Test
	void reportsARefusal() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withSuccess("""
				{"model": "claude-opus-5-6", "content": [], "stop_reason": "refusal",
				 "stop_details": {"type": "refusal", "category": "cyber"},
				 "usage": {"input_tokens": 12, "output_tokens": 0}}
				""", MediaType.APPLICATION_JSON));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.REFUSED));
	}

	@Test
	void mapsAReadTimeoutToTimeout() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withException(new SocketTimeoutException("timed out")));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.TIMEOUT));
	}

	@Test
	void mapsAConnectionFailureToUnavailable() {
		server.expect(requestTo(MESSAGES_URL)).andRespond(withException(new IOException("connection reset")));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> client.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.UNAVAILABLE));
	}

	@Test
	void doesNotCallTheApiWithoutAKey() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer untouched = MockRestServiceServer.bindTo(builder).build();
		ClaudeClient withoutKey = new ClaudeClient(builder, properties(" "));

		assertThatExceptionOfType(ProviderException.class).isThrownBy(() -> withoutKey.chat("Hello"))
			.satisfies(ex -> assertThat(ex.kind()).isEqualTo(Kind.NOT_CONFIGURED));
		untouched.verify();
	}

	@Test
	void doesNotPrintTheKey() {
		assertThat(properties("secret-value").toString()).doesNotContain("secret-value");
	}

}
