package com.aaronyalong.llmux.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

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
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The security rules against the whole application and a real PostgreSQL: keys are
 * issued and revoked through the real service and looked up by their hash. Only the
 * Claude client is a mock.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class ApiKeyAuthenticationTests {

	private static final String BODY = """
			{"message": "Hello"}
			""";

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

	private IssuedApiKey issued;

	@BeforeEach
	void createAProjectWithAKey() {
		// A mock answers null for everything, including its own name, unless told otherwise.
		given(claude.name()).willReturn("claude");
		issued = apiKeys.issue(projects.save(new Project("alfred")));
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));
	}

	@AfterEach
	void emptyTheTables() {
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
	}

	private MvcTestResult postChat(String authorization) {
		var request = mvc.post().uri("/v1/chat").contentType(MediaType.APPLICATION_JSON).content(BODY);
		if (authorization != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, authorization);
		}
		return request.exchange();
	}

	private void assertUnauthenticated(MvcTestResult result) {
		assertThat(result).hasStatus(401)
			.hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
			.hasHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("unauthenticated");
		then(claude).shouldHaveNoInteractions();
	}

	@Test
	void aValidKeyMayChat() {
		assertThat(postChat("Bearer " + issued.key())).hasStatusOk();
	}

	@Test
	void noKeyIs401() {
		assertUnauthenticated(postChat(null));
	}

	@Test
	void aKeyThatWasNeverIssuedIs401() {
		assertUnauthenticated(postChat("Bearer llmux_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"));
	}

	@Test
	void theStoredPrefixAloneIs401() {
		assertUnauthenticated(postChat("Bearer " + issued.keyPrefix()));
	}

	@Test
	void theStoredHashIsNotAKey() {
		// What someone who read the api_keys table would hold.
		String storedHash = jdbc.sql("SELECT key_hash FROM api_keys").query(String.class).single();

		assertUnauthenticated(postChat("Bearer " + storedHash));
		assertUnauthenticated(postChat("Bearer llmux_" + storedHash));
	}

	@Test
	void aRevokedKeyIs401() {
		apiKeys.revoke(issued.id());

		assertUnauthenticated(postChat("Bearer " + issued.key()));
	}

	@Test
	void theKeyIsNotAcceptedWithoutTheBearerScheme() {
		assertUnauthenticated(postChat(issued.key()));
	}

	@Test
	void pingNeedsNoKey() {
		assertThat(mvc.get().uri("/ping")).hasStatusOk();
	}

	@Test
	void aValidKeyOnAPathThatIsNotOpenedIs403() {
		MvcTestResult result = mvc.get()
			.uri("/internal/anything")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + issued.key())
			.exchange();

		assertThat(result).hasStatus(403).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("forbidden");
	}

	@Test
	void noKeyOnAPathThatIsNotOpenedIs401() {
		MvcTestResult result = mvc.get().uri("/internal/anything").exchange();

		assertThat(result).hasStatus(401).hasHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
	}

	@Test
	void aValidKeyOnAnUnknownChatPathIs404() {
		MvcTestResult result = mvc.get()
			.uri("/v1/nothing-here")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + issued.key())
			.exchange();

		assertThat(result).hasStatus(404);
	}

}
