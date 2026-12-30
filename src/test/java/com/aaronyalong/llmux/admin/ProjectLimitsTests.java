package com.aaronyalong.llmux.admin;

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
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.provider.ProviderChain;

/**
 * Reading and setting a project's budget and rate limit through the admin endpoints,
 * against the whole application with the defaults from application.properties:
 * $5.00 per month, a burst of 10, 30 requests per minute.
 */
@SpringBootTest(properties = { "llmux.claude.api-key=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1",
		"LLMUX_ADMIN_TOKEN=" + AdminEndpointsTests.ADMIN_TOKEN })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class ProjectLimitsTests {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private ProviderChain providers;

	private Project alfred;

	private String alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.issue(alfred).key();
		// 1000 input and 300 output tokens on claude-opus-5-6 cost one cent.
		given(providers.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude", "claude-opus-5-6", StopReason.END_TURN, new ChatResponse.Usage(1000, 300)));
	}

	@AfterEach
	void emptyTheTables() {
		UsageTotals.checkThenEmptyTheTables(jdbc);
	}

	private String limitsUri() {
		return "/admin/projects/" + alfred.getId() + "/limits";
	}

	private MvcTestResult getLimits() {
		return mvc.get().uri(limitsUri()).header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminEndpointsTests.ADMIN_TOKEN)
			.exchange();
	}

	private MvcTestResult putLimits(String uri, String bearer, String json) {
		var request = mvc.method(HttpMethod.PUT).uri(uri).contentType(MediaType.APPLICATION_JSON).content(json);
		if (bearer != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
		}
		return request.exchange();
	}

	private MvcTestResult putLimits(String json) {
		return putLimits(limitsUri(), AdminEndpointsTests.ADMIN_TOKEN, json);
	}

	private MvcTestResult chat() {
		return mvc.post()
			.uri("/v1/chat")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + alfredKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"message": "Hello"}
					""")
			.exchange();
	}

	@Test
	void aNewProjectUsesTheDefaults() {
		assertThat(getLimits()).hasStatusOk().bodyJson().isStrictlyEqualTo("""
				{"overrides": {"monthlyBudgetUsd": null, "rateLimitBurst": null, "rateLimitRequestsPerMinute": null},
				 "effective": {"monthlyBudgetUsd": 5.00, "rateLimitBurst": 10, "rateLimitRequestsPerMinute": 30},
				 "spentThisMonthUsd": 0}
				""");
	}

	@Test
	void setsAllThreeAndReportsThem() {
		MvcTestResult put = putLimits("""
				{"monthlyBudgetUsd": 20.00, "rateLimitBurst": 5, "rateLimitRequestsPerMinute": 120}
				""");

		String expected = """
				{"overrides": {"monthlyBudgetUsd": 20.00, "rateLimitBurst": 5, "rateLimitRequestsPerMinute": 120},
				 "effective": {"monthlyBudgetUsd": 20.00, "rateLimitBurst": 5, "rateLimitRequestsPerMinute": 120},
				 "spentThisMonthUsd": 0}
				""";
		assertThat(put).hasStatusOk().bodyJson().isStrictlyEqualTo(expected);
		assertThat(getLimits()).hasStatusOk().bodyJson().isStrictlyEqualTo(expected);
	}

	@Test
	void aFieldLeftOutGoesBackToTheDefault() {
		putLimits("""
				{"monthlyBudgetUsd": 20.00, "rateLimitBurst": 5, "rateLimitRequestsPerMinute": 120}
				""");

		putLimits("""
				{"rateLimitBurst": 7}
				""");

		assertThat(getLimits()).bodyJson().isStrictlyEqualTo("""
				{"overrides": {"monthlyBudgetUsd": null, "rateLimitBurst": 7, "rateLimitRequestsPerMinute": null},
				 "effective": {"monthlyBudgetUsd": 5.00, "rateLimitBurst": 7, "rateLimitRequestsPerMinute": 30},
				 "spentThisMonthUsd": 0}
				""");
	}

	@Test
	void reportsWhatTheProjectHasSpentThisMonth() {
		chat();
		chat();

		assertThat(getLimits()).bodyJson().extractingPath("$.spentThisMonthUsd").isEqualTo(0.02);
	}

	@Test
	void aLoweredBurstAppliesToTheNextRequests() {
		putLimits("""
				{"rateLimitBurst": 1, "rateLimitRequestsPerMinute": 1}
				""");

		assertThat(chat()).hasStatusOk();
		assertThat(chat()).hasStatus(429);
	}

	@Test
	void aLoweredBudgetAppliesToTheNextRequest() {
		assertThat(chat()).hasStatusOk();

		putLimits("""
				{"monthlyBudgetUsd": 0.01}
				""");

		assertThat(chat()).hasStatus(402);
	}

	@Test
	void valuesThatMakeNoSenseAre400() {
		for (String json : new String[] { "{\"monthlyBudgetUsd\": -1}", "{\"monthlyBudgetUsd\": 1.005}",
				"{\"rateLimitBurst\": 0}", "{\"rateLimitRequestsPerMinute\": -5}", "{\"rateLimitBurst\": \"many\"}" }) {
			assertThat(putLimits(json)).as(json).hasStatus(400);
		}
		// Nothing was changed.
		assertThat(getLimits()).bodyJson().extractingPath("$.overrides.rateLimitBurst").isNull();
	}

	@Test
	void anUnknownProjectIs404() {
		String uri = "/admin/projects/999999/limits";

		assertThat(putLimits(uri, AdminEndpointsTests.ADMIN_TOKEN, "{}")).hasStatus(404);
		assertThat(mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminEndpointsTests.ADMIN_TOKEN))
			.hasStatus(404);
	}

	@Test
	void onlyTheAdministratorMayReadOrSetLimits() {
		assertThat(putLimits(limitsUri(), null, "{\"monthlyBudgetUsd\": 1000}")).hasStatus(401);
		assertThat(putLimits(limitsUri(), alfredKey, "{\"monthlyBudgetUsd\": 1000}")).hasStatus(403);
		assertThat(mvc.get().uri(limitsUri()).header(HttpHeaders.AUTHORIZATION, "Bearer " + alfredKey))
			.hasStatus(403);
		// A project cannot raise its own budget.
		assertThat(getLimits()).bodyJson().extractingPath("$.overrides.monthlyBudgetUsd").isNull();
	}

}
