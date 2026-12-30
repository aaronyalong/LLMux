package com.aaronyalong.llmux.usage;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * The two columns that together are the primary key of {@code project_monthly_spend}.
 * JPA wants a key of more than one column as a class of its own.
 *
 * @param month the first day of the month, in UTC
 */
@Embeddable
public record MonthlySpendId(@Column(name = "project_id") Long projectId, @Column(name = "month") LocalDate month) {
}
