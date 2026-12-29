package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * The whole application against a real PostgreSQL, with only the Claude client replaced
 * by a mock: a request goes through the controller and the recorder into the table.
 * Nothing rolls these rows back, so each test deletes them.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ChatUsageLogTests {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UsageRecordRepository usageRecords;

	@MockitoBean
	private ClaudeClient claude;

	@AfterEach
	void deleteRows() {
		usageRecords.deleteAllInBatch();
	}

	private MvcTestResult postChat(String json) {
		return mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content(json).exchange();
	}

	@Test
	void anAnsweredCallWritesOneRow() {
		given(claude.chat("Hello")).willAnswer(call -> {
			Thread.sleep(60);
			return new ChatResponse("Hi there", "claude-opus-5-5", "end_turn", new ChatResponse.Usage(12, 34));
		});

		assertThat(postChat("""
				{"message": "Hello"}
				""")).hasStatusOk();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProject()).isNull();
			assertThat(row.getProvider()).isEqualTo("claude");
			// The model from the response, not the configured claude-opus-5-6.
			assertThat(row.getModel()).isEqualTo("claude-opus-5-5");
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(34);
			assertThat(row.getDurationMs()).isBetween(60L, 10_000L);
		});
	}

	@Test
	void everyAnsweredCallGetsItsOwnRow() {
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));

		postChat("""
				{"message": "One"}
				""");
		postChat("""
				{"message": "Two"}
				""");

		assertThat(usageRecords.count()).isEqualTo(2);
	}

	@Test
	void aFailedProviderCallWritesNoRow() {
		given(claude.chat(anyString())).willThrow(new ProviderException(Kind.RATE_LIMITED, "slow down"));

		assertThat(postChat("""
				{"message": "Hello"}
				""")).hasStatus(429);

		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void anInvalidRequestWritesNoRow() {
		assertThat(postChat("""
				{"message": " "}
				""")).hasStatus(400);

		assertThat(usageRecords.count()).isZero();
	}

}
