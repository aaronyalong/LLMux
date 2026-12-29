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

import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The rate limit on the real chat endpoint, with a real PostgreSQL and a real Redis.
 * The burst is 3 here and the refill is one request per minute, so nothing refills
 * while a test runs.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1",
		"LLMUX_ADMIN_TOKEN=" + RateLimitTests.ADMIN_TOKEN, "llmux.rate-limit.burst=3",
		"llmux.rate-limit.requests-per-minute=1" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class RateLimitTests {

	/** Made up for these tests; not a real token. */
	static final String ADMIN_TOKEN = "admin-token-for-tests-0123456789-abcdefghij";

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

	private Project alfred;

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		// A mock answers null for everything, including its own name, unless told otherwise.
		given(claude.name()).willReturn("claude");
		alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.issue(alfred).key();
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));
	}

	@AfterEach
	void emptyTheTables() {
		// Project ids are never reused, so buckets left in Redis cannot affect a later test.
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
	}

	private MvcTestResult chat(String bearer) {
		var request = mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content("""
				{"message": "Hello"}
				""");
		if (bearer != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
		}
		return request.exchange();
	}

	private void useUpTheBurst(String key) {
		for (int i = 0; i < 3; i++) {
			assertThat(chat(key)).as("request %d", i + 1).hasStatusOk();
		}
	}

	@Test
	void theRequestAfterTheBurstIs429() {
		useUpTheBurst(alfredKey);

		MvcTestResult fourth = chat(alfredKey);

		assertThat(fourth).hasStatus(429)
			.hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
			.hasHeader(HttpHeaders.RETRY_AFTER, "60");
		assertThat(fourth).bodyJson().extractingPath("$.code").isEqualTo("rate_limited");
		// The refused request never reached Claude and was not logged as usage.
		then(claude).should(times(3)).chat(anyString());
		assertThat(jdbc.sql("SELECT count(*) FROM usage_log").query(Long.class).single()).isEqualTo(3);
	}

	@Test
	void aSecondKeyOfTheSameProjectSharesTheLimit() {
		String secondKey = apiKeys.issue(alfred).key();
		useUpTheBurst(alfredKey);

		assertThat(chat(secondKey)).hasStatus(429);
	}

	@Test
	void anotherProjectIsNotAffected() {
		String logbookKey = apiKeys.issue(projects.save(new Project("logbook"))).key();
		useUpTheBurst(alfredKey);

		assertThat(chat(alfredKey)).hasStatus(429);
		assertThat(chat(logbookKey)).hasStatusOk();
	}

	@Test
	void requestsWithoutAValidKeyDoNotUseUpAnyonesLimit() {
		for (int i = 0; i < 5; i++) {
			assertThat(chat(null)).hasStatus(401);
			assertThat(chat("llmux_not-a-key-that-was-ever-issued")).hasStatus(401);
		}

		useUpTheBurst(alfredKey);
	}

	@Test
	void pingAndAdminEndpointsAreNotLimited() {
		useUpTheBurst(alfredKey);
		assertThat(chat(alfredKey)).hasStatus(429);

		for (int i = 0; i < 5; i++) {
			assertThat(mvc.get().uri("/ping")).hasStatusOk();
			assertThat(mvc.get()
				.uri("/admin/projects/" + alfred.getId() + "/keys")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN)).hasStatusOk();
		}
	}

}
