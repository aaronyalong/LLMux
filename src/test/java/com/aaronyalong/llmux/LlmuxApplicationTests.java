package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.aaronyalong.llmux.claude.ClaudeProperties;
import com.aaronyalong.llmux.ollama.OllamaProperties;
import com.aaronyalong.llmux.pricing.PricingProperties;
import com.aaronyalong.llmux.provider.ProviderChainProperties;

/**
 * Starts the whole application against a throwaway PostgreSQL, which also runs the Flyway
 * migrations and Hibernate's check of the entities against the schema.
 * Test properties outrank real environment variables, so a key exported in the shell is
 * never used here, and the base URL points at a closed local port so that nothing in this
 * context could reach the real API.
 */
@SpringBootTest(properties = { "llmux.claude.api-key=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class LlmuxApplicationTests {

	@Autowired
	private ClaudeProperties claudeProperties;

	@Autowired
	private OllamaProperties ollamaProperties;

	@Autowired
	private ProviderChainProperties chainProperties;

	@Autowired
	private PricingProperties pricingProperties;

	@Test
	void contextLoads() {
	}

	@Test
	void bindsTheClaudeSettings() {
		assertThat(claudeProperties.apiKey()).isEqualTo("key-from-test");
		assertThat(claudeProperties.model()).isEqualTo("claude-opus-5-6");
		assertThat(claudeProperties.maxTokens()).isEqualTo(16000);
	}

	@Test
	void bindsTheOllamaSettings() {
		assertThat(ollamaProperties.model()).isEqualTo("qwen3.5:9b");
		assertThat(ollamaProperties.think()).isFalse();
		assertThat(ollamaProperties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
	}

	@Test
	void bindsTheProviderOrderAndTheRetryDelays() {
		assertThat(chainProperties.providers()).containsExactly("claude", "ollama");
		assertThat(chainProperties.retryDelays()).containsExactly(Duration.ofMillis(500), Duration.ofSeconds(1));
		assertThat(pricingProperties.freeProviders()).containsExactly("ollama");
	}

	/**
	 * This test class does not set the Ollama address, so the value here comes from
	 * src/test/resources/config/application.properties: a closed port, not the Ollama
	 * that runs on this machine.
	 */
	@Test
	void testsCannotReachARealOllama() {
		assertThat(ollamaProperties.baseUrl()).isEqualTo("http://127.0.0.1:1");
	}

}
