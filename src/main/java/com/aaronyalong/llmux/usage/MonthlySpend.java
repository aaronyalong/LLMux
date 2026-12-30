package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * One row of the {@code project_monthly_spend} table: what one project has spent in one
 * month. It is always the sum of the project's usage rows for that month, because
 * {@link UsageWriter} adds to it in the transaction that inserts the usage row.
 *
 * <p>The entity is only read: the budget check loads it by its key. The total is
 * changed by one SQL statement in {@link MonthlySpendRepository}, never by loading this
 * object and saving it again.
 */
@Entity
@Table(name = "project_monthly_spend")
public class MonthlySpend {

	@EmbeddedId
	private MonthlySpendId id;

	/** The same precision and scale as a usage row's cost. */
	@Column(name = "cost_usd", nullable = false, precision = 16, scale = 8)
	private BigDecimal costUsd;

	/** For JPA only. */
	protected MonthlySpend() {
	}

	/** The month a moment falls in: the first day of its month in UTC. */
	public static LocalDate monthOf(Instant moment) {
		return moment.atOffset(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1);
	}

	public MonthlySpendId getId() {
		return id;
	}

	public BigDecimal getCostUsd() {
		return costUsd;
	}

}
