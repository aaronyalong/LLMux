package com.aaronyalong.llmux.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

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
import com.aaronyalong.llmux.apikey.IssuedApiKey;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * The whole application against a real PostgreSQL, with only the Claude client replaced
 * by a mock: a request with a real issued key goes through the security filters, the
 * controller and the recorder into the table. Nothing rolls these rows back, so each
 * test empties the tables.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class ChatUsageLogTests {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UsageRecordRepository usageRecords;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private ClaudeClient claude;

	private Project alfred;

	private Long alfredKeyId;

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		// A mock answers null for everything, including its own name, unless told otherwise.
		given(claude.name()).willReturn("claude");
		alfred = projects.save(new Project("alfred"));
		IssuedApiKey issued = apiKeys.issue(alfred);
		alfredKeyId = issued.id();
		alfredKey = issued.key();
	}

	@AfterEach
	void emptyTheTables() {
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
	}

	private MvcTestResult postChat(String key, String json) {
		return mvc.post()
			.uri("/v1/chat")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json)
			.exchange();
	}

	private Long projectIdOfTheOnlyRow() {
		return jdbc.sql("SELECT project_id FROM usage_log").query(Long.class).single();
	}

	private Long keyIdOfTheOnlyRow() {
		return jdbc.sql("SELECT api_key_id FROM usage_log").query(Long.class).single();
	}

	@Test
	void anAnsweredCallWritesOneRow() {
		given(claude.chat("Hello")).willAnswer(call -> {
			Thread.sleep(60);
			return new ChatResponse("Hi there", "claude-opus-5-5", "end_turn", new ChatResponse.Usage(12, 34));
		});

		assertThat(postChat(alfredKey, """
				{"message": "Hello"}
				""")).hasStatusOk();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("claude");
			// The model from the response, not the configured claude-opus-5-6.
			assertThat(row.getModel()).isEqualTo("claude-opus-5-5");
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(34);
			// claude-opus-5-5: 12 x $4 + 34 x $20 per million tokens.
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000728");
			assertThat(row.getDurationMs()).isBetween(60L, 10_000L);
		});
		assertThat(projectIdOfTheOnlyRow()).isEqualTo(alfred.getId());
		assertThat(keyIdOfTheOnlyRow()).isEqualTo(alfredKeyId);
	}

	@Test
	void aCallIsLoggedForTheKeyThatMadeIt() {
		IssuedApiKey second = apiKeys.issue(alfred);
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));

		postChat(second.key(), """
				{"message": "Hello"}
				""");

		// Same project, but the row names the second key, not the first.
		assertThat(projectIdOfTheOnlyRow()).isEqualTo(alfred.getId());
		assertThat(keyIdOfTheOnlyRow()).isEqualTo(second.id()).isNotEqualTo(alfredKeyId);
	}

	@Test
	void aCallIsLoggedForTheProjectOfItsKey() {
		Project logbook = projects.save(new Project("logbook"));
		String logbookKey = apiKeys.issue(logbook).key();
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));

		postChat(logbookKey, """
				{"message": "Hello"}
				""");

		assertThat(projectIdOfTheOnlyRow()).isEqualTo(logbook.getId()).isNotEqualTo(alfred.getId());
	}

	@Test
	void everyAnsweredCallGetsItsOwnRow() {
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));

		postChat(alfredKey, """
				{"message": "One"}
				""");
		postChat(alfredKey, """
				{"message": "Two"}
				""");

		assertThat(usageRecords.count()).isEqualTo(2);
	}

	@Test
	void aFailedProviderCallWritesNoRow() {
		given(claude.chat(anyString())).willThrow(new ProviderException(Kind.RATE_LIMITED, "slow down"));

		assertThat(postChat(alfredKey, """
				{"message": "Hello"}
				""")).hasStatus(429);

		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void anInvalidRequestWritesNoRow() {
		assertThat(postChat(alfredKey, """
				{"message": " "}
				""")).hasStatus(400);

		assertThat(usageRecords.count()).isZero();
	}

	@Test
	void anUnauthenticatedCallWritesNoRow() {
		assertThat(postChat("llmux_not-a-key-that-was-ever-issued", """
				{"message": "Hello"}
				""")).hasStatus(401);

		assertThat(usageRecords.count()).isZero();
	}

}
