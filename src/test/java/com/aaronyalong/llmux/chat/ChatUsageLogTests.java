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
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.apikey.IssuedApiKey;
import com.aaronyalong.llmux.error.ProviderException;
import com.aaronyalong.llmux.error.ProviderException.Kind;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.provider.ProviderChain;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * The whole application against a real PostgreSQL, with only the provider chain replaced
 * by a mock: a request with a real issued key goes through the security filters, the
 * controller and the recorder into the table. Nothing rolls these rows back, so each
 * test empties the tables.
 */
@SpringBootTest(properties = { "llmux.claude.api-key=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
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
	private ProviderChain providers;

	private Project alfred;

	private Long alfredKeyId;

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		alfred = projects.save(new Project("alfred"));
		IssuedApiKey issued = apiKeys.issue(alfred);
		alfredKeyId = issued.id();
		alfredKey = issued.key();
	}

	@AfterEach
	void emptyTheTables() {
		UsageTotals.checkThenEmptyTheTables(jdbc);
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
		given(providers.chat("Hello")).willAnswer(call -> {
			Thread.sleep(60);
			return new ChatResponse("Hi there", "claude", "claude-opus-5-5", StopReason.END_TURN, new ChatResponse.Usage(12, 34));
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
		given(providers.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(1, 2)));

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
		given(providers.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(1, 2)));

		postChat(logbookKey, """
				{"message": "Hello"}
				""");

		assertThat(projectIdOfTheOnlyRow()).isEqualTo(logbook.getId()).isNotEqualTo(alfred.getId());
	}

	@Test
	void everyAnsweredCallGetsItsOwnRow() {
		given(providers.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(1, 2)));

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
		given(providers.chat(anyString())).willThrow(new ProviderException(Kind.RATE_LIMITED, "slow down"));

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
