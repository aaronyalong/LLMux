package com.aaronyalong.llmux.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.claude.ClaudeClient;
import com.jayway.jsonpath.JsonPath;

/**
 * The admin endpoints against the whole application and a real PostgreSQL, with the
 * admin token set the way it is in production: through the LLMUX_ADMIN_TOKEN variable.
 * Only the Claude client is a mock.
 */
@SpringBootTest(properties = { "ANTHROPIC_API_KEY=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1",
		"LLMUX_ADMIN_TOKEN=" + AdminEndpointsTests.ADMIN_TOKEN })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
@ExtendWith(OutputCaptureExtension.class)
class AdminEndpointsTests {

	/** Made up for these tests; not a real token. */
	static final String ADMIN_TOKEN = "admin-token-for-tests-0123456789-abcdefghij";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private ClaudeClient claude;

	@BeforeEach
	void letClaudeAnswer() {
		// A mock answers null for everything, including its own name, unless told otherwise.
		given(claude.name()).willReturn("claude");
		given(claude.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude-opus-5-6", "end_turn", new ChatResponse.Usage(1, 2)));
	}

	@AfterEach
	void emptyTheTables() {
		jdbc.sql("TRUNCATE usage_log, api_keys, projects").update();
	}

	private MvcTestResult call(HttpMethod method, String uri, String bearer, String json) {
		var request = mvc.method(method).uri(uri);
		if (bearer != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
		}
		if (json != null) {
			request = request.contentType(MediaType.APPLICATION_JSON).content(json);
		}
		return request.exchange();
	}

	private MvcTestResult admin(HttpMethod method, String uri) {
		return call(method, uri, ADMIN_TOKEN, null);
	}

	private MvcTestResult createProject(String name) {
		return call(HttpMethod.POST, "/admin/projects", ADMIN_TOKEN, "{\"name\": \"" + name + "\"}");
	}

	private MvcTestResult chat(String bearer) {
		return call(HttpMethod.POST, "/v1/chat", bearer, """
				{"message": "Hello"}
				""");
	}

	private static <T> T read(MvcTestResult result, String path) throws Exception {
		return JsonPath.read(result.getResponse().getContentAsString(), path);
	}

	private int newProject(String name) throws Exception {
		return read(createProject(name), "$.id");
	}

	// Projects

	@Test
	void createsAProject() throws Exception {
		MvcTestResult result = createProject("alfred");

		assertThat(result).hasStatus(201);
		assertThat(result).bodyJson().extractingPath("$.name").isEqualTo("alfred");
		assertThat(result).bodyJson().extractingPath("$.createdAt").isNotNull();
		int id = read(result, "$.id");
		assertThat(jdbc.sql("SELECT name FROM projects WHERE id = ?").param(id).query(String.class).single())
			.isEqualTo("alfred");
	}

	@Test
	void aSecondProjectWithTheSameNameIs409() {
		createProject("alfred");

		MvcTestResult result = createProject("alfred");

		assertThat(result).hasStatus(409).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("conflict");
		assertThat(jdbc.sql("SELECT count(*) FROM projects").query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void aBlankProjectNameIs400() {
		MvcTestResult result = createProject("  ");

		assertThat(result).hasStatus(400);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("invalid_request");
	}

	// Keys

	@Test
	void anIssuedKeyWorksOnTheChatEndpoint() throws Exception {
		int projectId = newProject("alfred");

		MvcTestResult issued = admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys");

		assertThat(issued).hasStatus(201);
		String key = read(issued, "$.key");
		assertThat(key).matches("llmux_[A-Za-z0-9_-]{43}");
		assertThat(chat(key)).hasStatusOk();
		// The call was logged against the project the key was issued for.
		assertThat(jdbc.sql("SELECT project_id FROM usage_log").query(Integer.class).single()).isEqualTo(projectId);
	}

	@Test
	void theIssueResponseIsNotCacheable() throws Exception {
		MvcTestResult issued = admin(HttpMethod.POST, "/admin/projects/" + newProject("alfred") + "/keys");

		assertThat(issued.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
	}

	@Test
	void theKeyAppearsOnlyInTheIssueResponse() throws Exception {
		int projectId = newProject("alfred");
		MvcTestResult issued = admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys");
		String key = read(issued, "$.key");
		int keyId = read(issued, "$.id");
		String prefix = read(issued, "$.keyPrefix");

		MvcTestResult list = admin(HttpMethod.GET, "/admin/projects/" + projectId + "/keys");

		// Strict: exactly these fields, so neither the key nor its hash can be in the list.
		assertThat(list).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				[{"id": %d, "keyPrefix": "%s", "status": "active"}]
				""".formatted(keyId, prefix));
		assertThat(prefix).hasSize(14);
		assertThat(key).startsWith(prefix);
		String row = jdbc.sql("SELECT k::text FROM api_keys k").query(String.class).single();
		assertThat(row).doesNotContain(key).doesNotContain(key.substring(prefix.length()));
	}

	@Test
	void theKeyAndTheAdminTokenAreNeverLogged(CapturedOutput output) throws Exception {
		int projectId = newProject("alfred");
		MvcTestResult issued = admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys");
		String key = read(issued, "$.key");
		String prefix = read(issued, "$.keyPrefix");
		int keyId = read(issued, "$.id");
		admin(HttpMethod.GET, "/admin/projects/" + projectId + "/keys");
		chat(key);
		admin(HttpMethod.DELETE, "/admin/keys/" + keyId);
		chat(key);

		// The log did record what happened, with the prefix...
		assertThat(output.getAll()).contains("Issued API key").contains(prefix).contains("Revoked API key");
		// ...but not the key, not its secret part, and not the admin token.
		assertThat(output.getAll()).doesNotContain(key)
			.doesNotContain(key.substring(prefix.length()))
			.doesNotContain(ADMIN_TOKEN);
	}

	@Test
	void aRevokedKeyStopsWorkingAndIsListedAsRevoked() throws Exception {
		int projectId = newProject("alfred");
		MvcTestResult first = admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys");
		MvcTestResult second = admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys");
		String firstKey = read(first, "$.key");
		String secondKey = read(second, "$.key");
		int firstId = read(first, "$.id");

		assertThat(admin(HttpMethod.DELETE, "/admin/keys/" + firstId)).hasStatus(204);

		assertThat(chat(firstKey)).hasStatus(401);
		assertThat(chat(secondKey)).hasStatusOk();
		MvcTestResult list = admin(HttpMethod.GET, "/admin/projects/" + projectId + "/keys");
		assertThat(list).bodyJson().extractingPath("$[*].status").asArray().containsExactly("revoked", "active");
		// Revoking again is not an error.
		assertThat(admin(HttpMethod.DELETE, "/admin/keys/" + firstId)).hasStatus(204);
	}

	@Test
	void keysOfOtherProjectsAreNotListed() throws Exception {
		int alfred = newProject("alfred");
		int logbook = newProject("logbook");
		admin(HttpMethod.POST, "/admin/projects/" + alfred + "/keys");

		assertThat(admin(HttpMethod.GET, "/admin/projects/" + logbook + "/keys")).hasStatusOk()
			.bodyJson()
			.isStrictlyEqualTo("[]");
	}

	@Test
	void anUnknownProjectOrKeyIs404() {
		for (MvcTestResult result : new MvcTestResult[] { admin(HttpMethod.POST, "/admin/projects/999999/keys"),
				admin(HttpMethod.GET, "/admin/projects/999999/keys"),
				admin(HttpMethod.DELETE, "/admin/keys/999999") }) {
			assertThat(result).hasStatus(404).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
			assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("not_found");
		}
	}

	// Who may call what

	@Test
	void withoutTheAdminTokenIs401() {
		String almost = ADMIN_TOKEN.substring(0, ADMIN_TOKEN.length() - 1);
		for (String bearer : new String[] { null, "", "wrong", almost, ADMIN_TOKEN + "x" }) {
			MvcTestResult result = call(HttpMethod.POST, "/admin/projects", bearer, """
					{"name": "alfred"}
					""");
			assertThat(result).hasStatus(401).hasHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
			assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("unauthenticated");
		}
		assertThat(jdbc.sql("SELECT count(*) FROM projects").query(Long.class).single()).isZero();
	}

	@Test
	void aProjectKeyOnAnAdminEndpointIs403() throws Exception {
		int projectId = newProject("alfred");
		String key = read(admin(HttpMethod.POST, "/admin/projects/" + projectId + "/keys"), "$.key");

		MvcTestResult result = call(HttpMethod.POST, "/admin/projects/" + projectId + "/keys", key, null);

		assertThat(result).hasStatus(403);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("forbidden");
		assertThat(jdbc.sql("SELECT count(*) FROM api_keys").query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void theAdminTokenOnTheChatEndpointIs403() {
		// The administrator is known, but is not a project: there is nothing to charge the call to.
		assertThat(chat(ADMIN_TOKEN)).hasStatus(403);
		then(claude).shouldHaveNoInteractions();
	}

}
