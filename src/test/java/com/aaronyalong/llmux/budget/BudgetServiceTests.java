package com.aaronyalong.llmux.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.usage.MonthlySpendRepository;

/**
 * What the budget check reads, against a real PostgreSQL: the project's row of
 * {@code project_monthly_spend} for the current UTC month, and nothing else.
 *
 * <p>The totals are written here directly, without usage rows, so that a test can tell
 * the total from a sum over the usage log. That the two agree whenever the application
 * writes them is checked elsewhere ({@code UsageTotals}).
 *
 * <p>{@code NOT_SUPPORTED} switches off the transaction {@code @DataJpaTest} would wrap
 * each test in. The budget check runs outside a transaction in the application too, so
 * every read goes to the database.
 */
@DataJpaTest
@Import({ TestcontainersConfiguration.class, ApiKeyService.class })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BudgetServiceTests {

	private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);

	private static final LocalDate DECEMBER = LocalDate.of(2026, 12, 1);

	private static final LocalDate JANUARY = LocalDate.of(2027, 1, 1);

	private static final BudgetProperties FIVE_DOLLARS = new BudgetProperties(new BigDecimal("5.00"));

	@Autowired
	private MonthlySpendRepository monthlySpend;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	private Project alfred;

	@BeforeEach
	void createAProject() {
		alfred = projects.save(new Project("alfred"));
	}

	@AfterEach
	void emptyTheTables() {
		UsageTotals.emptyTheTables(jdbc);
	}

	/** A budget service for which it is always the given moment. */
	private BudgetService budgetsAt(String moment) {
		return new BudgetService(monthlySpend, FIVE_DOLLARS, Clock.fixed(Instant.parse(moment), ZoneOffset.UTC));
	}

	/**
	 * Adds to a total with the statement the application uses, sent as plain SQL: the
	 * repository's own method wants a transaction around it, and there is none here.
	 */
	private void addToTotal(Project project, LocalDate month, String costUsd) {
		jdbc.sql("""
				INSERT INTO project_monthly_spend (project_id, month, cost_usd)
				VALUES (?, ?, ?::numeric)
				ON CONFLICT (project_id, month) DO UPDATE SET cost_usd = project_monthly_spend.cost_usd + EXCLUDED.cost_usd
				""").params(project.getId(), month, costUsd).update();
	}

	@Test
	void aProjectWithNoCallsThisMonthHasSpentNothing() {
		BudgetService budgets = budgetsAt("2026-12-15T12:00:00Z");

		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0");
		assertThatCode(() -> budgets.check(alfred)).doesNotThrowAnyException();
	}

	@Test
	void readsTheTotalOfTheUtcMonthItIsNow() {
		addToTotal(alfred, NOVEMBER, "1.00");
		addToTotal(alfred, DECEMBER, "2.50");
		addToTotal(alfred, JANUARY, "4.00");

		assertThat(budgetsAt("2026-11-30T23:59:59.999999999Z").spentThisMonth(alfred.getId()))
			.isEqualByComparingTo("1.00");
		assertThat(budgetsAt("2026-12-01T00:00:00Z").spentThisMonth(alfred.getId())).isEqualByComparingTo("2.50");
		assertThat(budgetsAt("2026-12-31T23:59:59.999999999Z").spentThisMonth(alfred.getId()))
			.isEqualByComparingTo("2.50");
		assertThat(budgetsAt("2027-01-01T00:00:00Z").spentThisMonth(alfred.getId())).isEqualByComparingTo("4.00");
		// A month the project has no row for.
		assertThat(budgetsAt("2027-02-01T00:00:00Z").spentThisMonth(alfred.getId())).isEqualByComparingTo("0");
	}

	@Test
	void anotherProjectsTotalDoesNotCount() {
		Project logbook = projects.save(new Project("logbook"));
		addToTotal(logbook, DECEMBER, "100");
		BudgetService budgets = budgetsAt("2026-12-15T12:00:00Z");

		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0");
		assertThat(budgets.spentThisMonth(logbook.getId())).isEqualByComparingTo("100");
	}

	/** The check no longer adds up usage rows: one without a total counts for nothing. */
	@Test
	void readsTheTotalAndNotTheUsageRows() {
		long keyId = apiKeys.issue(alfred).id();
		jdbc.sql("""
				INSERT INTO usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (?, ?, 'claude', 'claude-opus-5-6', 1, 1, 100, 1, '2026-12-15T12:00:00Z')
				""").params(alfred.getId(), keyId).update();
		BudgetService budgets = budgetsAt("2026-12-15T12:00:00Z");

		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0");

		addToTotal(alfred, DECEMBER, "0.25");

		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0.25");
	}

	@Test
	void seesACostAddedSinceTheLastRead() {
		BudgetService budgets = budgetsAt("2026-12-15T12:00:00Z");
		addToTotal(alfred, DECEMBER, "0.01");
		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0.01");

		addToTotal(alfred, DECEMBER, "0.02");

		assertThat(budgets.spentThisMonth(alfred.getId())).isEqualByComparingTo("0.03");
	}

	@Test
	void theBudgetIsSpentWhenTheTotalReachesItAndNotOneStepBefore() {
		BudgetService budgets = budgetsAt("2026-12-15T12:00:00Z");
		// The smallest amount the column holds below the budget of 5.00.
		addToTotal(alfred, DECEMBER, "4.99999999");

		assertThatCode(() -> budgets.check(alfred)).doesNotThrowAnyException();

		addToTotal(alfred, DECEMBER, "0.00000001");

		assertThatExceptionOfType(BudgetExceededException.class).isThrownBy(() -> budgets.check(alfred))
			.satisfies(refused -> {
				assertThat(refused.budgetUsd()).isEqualByComparingTo("5.00");
				assertThat(refused.spentUsd()).isEqualByComparingTo("5.00");
			});
	}

	@Test
	void lastMonthsSpendingDoesNotCountAgainstThisMonthsBudget() {
		addToTotal(alfred, NOVEMBER, "100");

		assertThatCode(() -> budgetsAt("2026-12-01T00:00:00Z").check(alfred)).doesNotThrowAnyException();
	}

}
