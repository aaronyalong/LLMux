package com.aaronyalong.llmux.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;

import java.math.BigDecimal;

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
import com.aaronyalong.llmux.chat.ChatResponse;
import com.aaronyalong.llmux.chat.StopReason;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.provider.ProviderChain;

/**
 * Budgets on the real chat endpoint, with a real PostgreSQL. The default budget is one
 * cent here, and the mocked provider reports 1000 input and 300 output tokens, which at
 * the configured claude-opus-5-6 prices ($4 and $20 per million) is exactly one cent.
 * So one call uses up the default budget.
 */
@SpringBootTest(properties = { "llmux.claude.api-key=key-from-test", "llmux.claude.base-url=http://127.0.0.1:1",
		"llmux.budget.default-monthly-usd=0.01" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RedisTestcontainersConfiguration.class })
class BudgetTests {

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

	private IssuedApiKey alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.issue(alfred);
		aProviderAnswersWithModel("claude-opus-5-6");
	}

	@AfterEach
	void emptyTheTables() {
		UsageTotals.checkThenEmptyTheTables(jdbc);
	}

	private void aProviderAnswersWithModel(String model) {
		given(providers.chat(anyString()))
			.willReturn(new ChatResponse("Hi", "claude", model, StopReason.END_TURN, new ChatResponse.Usage(1000, 300)));
	}

	private MvcTestResult chat(String key) {
		return mvc.post()
			.uri("/v1/chat")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"message": "Hello"}
					""")
			.exchange();
	}

	private void setBudget(Project project, String dollars) {
		project.setLimits((dollars != null) ? new BigDecimal(dollars) : null, null, null);
		projects.save(project);
	}

	/**
	 * A usage row written directly, at a time given as an SQL expression, and its cost
	 * added to the total of that month as the application would have done.
	 */
	private void insertUsage(String createdAtSql, String costUsd) {
		jdbc.sql("""
				INSERT INTO usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (?, ?, 'claude', 'claude-opus-5-6', 1, 1, ?::numeric, 1, %s)
				""".formatted(createdAtSql)).params(alfred.getId(), alfredKey.id(), costUsd).update();
		jdbc.sql("""
				INSERT INTO project_monthly_spend (project_id, month, cost_usd)
				VALUES (?, date_trunc('month', (%s) AT TIME ZONE 'UTC')::date, ?::numeric)
				ON CONFLICT (project_id, month) DO UPDATE SET cost_usd = project_monthly_spend.cost_usd + EXCLUDED.cost_usd
				""".formatted(createdAtSql)).params(alfred.getId(), costUsd).update();
	}

	@Test
	void storesTheCostOfEachCall() {
		assertThat(chat(alfredKey.key())).hasStatusOk();

		assertThat(jdbc.sql("SELECT cost_usd FROM usage_log").query(BigDecimal.class).single())
			.isEqualByComparingTo("0.01");
	}

	@Test
	void chargesAModelWithoutAPriceAtTheHighestPrice() {
		setBudget(alfred, "1.00");
		aProviderAnswersWithModel("a-model-with-no-configured-price");

		assertThat(chat(alfredKey.key())).hasStatusOk();

		// 1000 x $5 + 300 x $25 per million, the highest prices in application.properties.
		assertThat(jdbc.sql("SELECT cost_usd FROM usage_log").query(BigDecimal.class).single())
			.isEqualByComparingTo("0.0125");
	}

	@Test
	void theCallAfterTheBudgetIsSpentIs402() {
		assertThat(chat(alfredKey.key())).hasStatusOk();

		MvcTestResult second = chat(alfredKey.key());

		assertThat(second).hasStatus(402).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(second).bodyJson().extractingPath("$.code").isEqualTo("budget_exceeded");
		assertThat(second).bodyJson().extractingPath("$.budgetUsd").isEqualTo(0.01);
		assertThat(second).bodyJson().extractingPath("$.spentUsd").isEqualTo(0.01);
		// The refused call never reached a provider and cost nothing.
		then(providers).should(times(1)).chat(anyString());
		assertThat(jdbc.sql("SELECT count(*) FROM usage_log").query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void aSecondKeyOfTheSameProjectSharesTheBudget() {
		String secondKey = apiKeys.issue(alfred).key();
		assertThat(chat(alfredKey.key())).hasStatusOk();

		assertThat(chat(secondKey)).hasStatus(402);
	}

	@Test
	void anotherProjectHasItsOwnBudget() {
		String logbookKey = apiKeys.issue(projects.save(new Project("logbook"))).key();
		assertThat(chat(alfredKey.key())).hasStatusOk();

		assertThat(chat(alfredKey.key())).hasStatus(402);
		assertThat(chat(logbookKey)).hasStatusOk();
	}

	@Test
	void aProjectsOwnBudgetReplacesTheDefault() {
		setBudget(alfred, "0.03");

		assertThat(chat(alfredKey.key())).hasStatusOk();
		assertThat(chat(alfredKey.key())).hasStatusOk();
		assertThat(chat(alfredKey.key())).hasStatusOk();
		assertThat(chat(alfredKey.key())).hasStatus(402);
	}

	@Test
	void aBudgetOfZeroBlocksEveryCall() {
		setBudget(alfred, "0.00");

		assertThat(chat(alfredKey.key())).hasStatus(402);
		then(providers).shouldHaveNoInteractions();
	}

	@Test
	void usageFromLastMonthDoesNotCount() {
		// One second before this month began, in UTC.
		insertUsage("(date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC') - interval '1 second'", "100");

		assertThat(chat(alfredKey.key())).hasStatusOk();
	}

	@Test
	void usageFromTheFirstInstantOfThisMonthCounts() {
		insertUsage("date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'", "100");

		assertThat(chat(alfredKey.key())).hasStatus(402);
	}

	@Test
	void pingIsNotAffectedByAnyBudget() {
		setBudget(alfred, "0.00");

		assertThat(mvc.get().uri("/ping")).hasStatusOk();
	}

}
