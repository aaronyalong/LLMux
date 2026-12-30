package com.aaronyalong.llmux.budget;

import java.math.BigDecimal;
import java.time.Clock;

import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.usage.MonthlySpend;
import com.aaronyalong.llmux.usage.MonthlySpendId;
import com.aaronyalong.llmux.usage.MonthlySpendRepository;

/**
 * Monthly budgets. What a project has spent this month is one row of
 * {@code project_monthly_spend} ({@link MonthlySpend}), read by its primary key on every
 * request. The row is kept up to date by the transaction that writes each usage row, so
 * the read costs the same on the last day of the month as on the first.
 *
 * <p>The check runs before the provider is called, when the cost of the new call is
 * not known yet. A project can therefore go over its budget by the cost of the calls
 * that were already in flight when it reached it.
 */
public class BudgetService {

	private final MonthlySpendRepository monthlySpend;

	private final BudgetProperties props;

	private final Clock clock;

	public BudgetService(MonthlySpendRepository monthlySpend, BudgetProperties props, Clock clock) {
		this.monthlySpend = monthlySpend;
		this.props = props;
		this.clock = clock;
	}

	/** The project's own budget if it has one, the default otherwise. */
	public BigDecimal budgetFor(Project project) {
		return (project.getMonthlyBudgetUsd() != null) ? project.getMonthlyBudgetUsd() : props.defaultMonthlyUsd();
	}

	/**
	 * The cost of the project's calls since the first day of this month, 00:00 UTC. A
	 * project gets its row for a month with its first call of that month; until then
	 * there is none, and it has spent nothing.
	 */
	public BigDecimal spentThisMonth(long projectId) {
		MonthlySpendId thisMonth = new MonthlySpendId(projectId, MonthlySpend.monthOf(clock.instant()));
		return monthlySpend.findById(thisMonth).map(MonthlySpend::getCostUsd).orElse(BigDecimal.ZERO);
	}

	/** @throws BudgetExceededException when the project has spent its budget or more */
	public void check(Project project) {
		BigDecimal budget = budgetFor(project);
		BigDecimal spent = spentThisMonth(project.getId());
		// compareTo, not equals: for BigDecimal, 5.0 and 5.00 are not "equal".
		if (spent.compareTo(budget) >= 0) {
			throw new BudgetExceededException(budget, spent);
		}
	}

}
