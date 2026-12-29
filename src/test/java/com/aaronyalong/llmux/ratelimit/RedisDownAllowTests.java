package com.aaronyalong.llmux.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The default policy: when Redis cannot be reached, requests are let through.
 * There is no Redis container here: the application is pointed at a port where nothing
 * listens. That the context starts at all shows that the application does not need
 * Redis to start.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1",
		"spring.data.redis.host=127.0.0.1", "spring.data.redis.port=1",
		"llmux.rate-limit.on-redis-failure=allow" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RedisDownAllowTests {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private ClaudeClient claude;

	private String key;

	@BeforeEach
	void createAProjectWithAKey() {
		// A mock answers null for everything, including its own name, unless told otherwise.
		given(claude.name()).willReturn("claude");
		key = apiKeys.issue(projects.save(new Project("alfred"))).key();
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));
	}

	@AfterEach
	void emptyTheTables() {
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
	}

	private MvcTestResult chat() {
		return mvc.post()
			.uri("/v1/chat")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"message": "Hello"}
					""")
			.exchange();
	}

	@Test
	void chatStillWorksWithoutRedis() {
		assertThat(chat()).hasStatusOk();
		assertThat(chat()).hasStatusOk();
		then(claude).should(times(2)).chat(anyString());
	}

}
