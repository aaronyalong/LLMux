package com.aaronyalong.llmux.budget;

import java.math.BigDecimal;

/** The project has spent its budget for the current month. */
public class BudgetExceededException extends RuntimeException {

	private final transient BigDecimal budgetUsd;

	private final transient BigDecimal spentUsd;

	public BudgetExceededException(BigDecimal budgetUsd, BigDecimal spentUsd) {
		super("This project has used up its budget for this month.");
		this.budgetUsd = budgetUsd;
		this.spentUsd = spentUsd;
	}

	public BigDecimal budgetUsd() {
		return budgetUsd;
	}

	public BigDecimal spentUsd() {
		return spentUsd;
	}

}
