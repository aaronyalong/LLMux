package com.aaronyalong.llmux.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;

import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

/**
 * Monthly budgets. What a project has spent is not kept anywhere as a running total:
 * it is the sum of that project's usage rows for the month, read from PostgreSQL each
 * time, so there is a single record of the money and nothing to drift out of step.
 *
 * <p>The check runs before the provider is called, when the cost of the new call is
 * not known yet. A project can therefore go over its budget by the cost of the calls
 * that were already in flight when it reached it.
 */
public class BudgetService {

	private final UsageRecordRepository usageRecords;

	private final BudgetProperties props;

	public BudgetService(UsageRecordRepository usageRecords, BudgetProperties props) {
		this.usageRecords = usageRecords;
		this.props = props;
	}

	/** The project's own budget if it has one, the default otherwise. */
	public BigDecimal budgetFor(Project project) {
		return (project.getMonthlyBudgetUsd() != null) ? project.getMonthlyBudgetUsd() : props.defaultMonthlyUsd();
	}

	/** The cost of the project's calls since the first day of this month, 00:00 UTC. */
	public BigDecimal spentThisMonth(long projectId) {
		Instant monthStart = YearMonth.now(ZoneOffset.UTC).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
		return usageRecords.sumCostSince(projectId, monthStart);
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
