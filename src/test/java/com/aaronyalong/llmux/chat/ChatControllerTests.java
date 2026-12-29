package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.usage.UsageRecorder;

/**
 * Web-layer tests. The real ClaudeClient and UsageRecorder are replaced by Mockito mocks,
 * so these check only what the controller and the exception handler do. No database is
 * started here.
 */
@WebMvcTest(ChatController.class)
class ChatControllerTests {

	@Autowired
	private MockMvcTester mvc;

	@MockitoBean
	private ClaudeClient claude;

	@MockitoBean
	private UsageRecorder usage;

	private MvcTestResult postChat(String json) {
		return mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content(json).exchange();
	}

	@Test
	void returnsTheReply() {
		given(claude.chat("Hello"))
			.willReturn(new ChatResponse("Hi there", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(12, 34)));

		MvcTestResult result = postChat("""
				{"message": "Hello"}
				""");

		assertThat(result).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				{"reply": "Hi there",
				 "model": "claude-opus-5-6",
				 "stopReason": "end_turn",
				 "usage": {"inputTokens": 12, "outputTokens": 34}}
				""");
		// One usage record, with no project until Phase 4.
		then(usage).should()
			.record(isNull(), eq("claude"), eq("claude-opus-5-6"), eq(12L), eq(34L), any(Duration.class));
	}

	@Test
	void rejectsABlankMessage() {
		MvcTestResult result = postChat("""
				{"message": "  "}
				""");

		assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("invalid_request");
		assertThat(result).bodyJson().extractingPath("$.errors.message").isEqualTo("must not be blank");
		then(claude).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void rejectsAMissingMessage() {
		assertThat(postChat("{}")).hasStatus(400);
		then(claude).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@Test
	void rejectsMalformedJson() {
		MvcTestResult result = postChat("{not json");

		assertThat(result).hasStatus(400).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		then(claude).shouldHaveNoInteractions();
		then(usage).shouldHaveNoInteractions();
	}

	@ParameterizedTest
	@CsvSource({ "REJECTED_REQUEST, 400, provider_rejected_request",
			"REQUEST_TOO_LARGE, 413, provider_request_too_large", "REFUSED, 422, provider_refused",
			"RATE_LIMITED, 429, provider_rate_limited", "MISCONFIGURED, 500, provider_misconfigured",
			"UNAVAILABLE, 502, provider_unavailable", "NOT_CONFIGURED, 503, provider_not_configured",
			"OVERLOADED, 503, provider_overloaded", "TIMEOUT, 504, provider_timeout" })
	void mapsProviderErrorsToStatusCodes(Kind kind, int status, String code) {
		given(claude.chat(anyString())).willThrow(new ProviderException(kind, "what went wrong"));

		MvcTestResult result = postChat("""
				{"message": "Hello"}
				""");

		assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("what went wrong");
		then(usage).shouldHaveNoInteractions();
	}

}
