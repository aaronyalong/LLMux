package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MonthlySpendRepository extends JpaRepository<MonthlySpend, MonthlySpendId> {

	/**
	 * Adds a cost to a project's total for a month, creating the row for the first call
	 * of the month.
	 *
	 * <p>This is SQL, not JPA, on purpose. Loading the row, adding in Java and saving it
	 * would lose money when two calls of one project finish together: both read the same
	 * total and the second save overwrites the first. Here the database does the addition
	 * while it holds the row's lock, so the second call waits for the first and adds to
	 * its result. The lock is held until the transaction ends.
	 *
	 * <p>{@code @Modifying} tells Spring Data that the statement changes rows and returns
	 * no entities.
	 */
	@Modifying
	@Query(value = """
			INSERT INTO project_monthly_spend (project_id, month, cost_usd)
			VALUES (:projectId, :month, :costUsd)
			ON CONFLICT (project_id, month)
			DO UPDATE SET cost_usd = project_monthly_spend.cost_usd + EXCLUDED.cost_usd
			""", nativeQuery = true)
	void add(@Param("projectId") long projectId, @Param("month") LocalDate month, @Param("costUsd") BigDecimal costUsd);

}
