package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.aaronyalong.llmux.claude.ClaudeProperties;

/**
 * Starts the whole application against a throwaway PostgreSQL, which also runs the Flyway
 * migrations and Hibernate's check of the entities against the schema.
 * Test properties outrank real environment variables, so a key exported in the shell is
 * never used here, and the base URL points at a closed local port so that nothing in this
 * context could reach the real API.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class LlmuxApplicationTests {

	@Autowired
	private ClaudeProperties claudeProperties;

	@Test
	void contextLoads() {
	}

	@Test
	void bindsTheClaudeSettings() {
		assertThat(claudeProperties.apiKey()).isEqualTo("key-from-test");
		assertThat(claudeProperties.model()).isEqualTo("claude-opus-5-6");
		assertThat(claudeProperties.maxTokens()).isEqualTo(16000);
	}

}
