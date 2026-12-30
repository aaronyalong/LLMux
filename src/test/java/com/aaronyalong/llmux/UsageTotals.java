package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The rule that the running totals must keep: for every project and every UTC month,
 * {@code project_monthly_spend.cost_usd} is the sum of {@code usage_log.cost_usd}.
 *
 * <p>The test classes that use the database call {@link #checkThenEmptyTheTables} after
 * each test. So whatever a test did, through whichever part of the application, the rule
 * is checked afterwards, and code that one day writes a usage row without adding it to
 * the total fails a test.
 */
public final class UsageTotals {

	private UsageTotals() {
	}

	public static void assertMatchTheUsageLog(JdbcClient jdbc) {
		assertMatchTheUsageLog(jdbc, "public");
	}

	/**
	 * Compares in both directions with a FULL OUTER JOIN: a month with usage rows and no
	 * total, a total with no usage rows, and a total that differs from the sum all count
	 * as a difference. The month is worked out here in SQL, in the application in Java;
	 * the two have to agree.
	 *
	 * @param schema a schema name from the test's own code, never from outside
	 */
	public static void assertMatchTheUsageLog(JdbcClient jdbc, String schema) {
		List<Map<String, Object>> differences = jdbc.sql("""
				SELECT coalesce(total.project_id, summed.project_id) AS project_id,
				       coalesce(total.month, summed.month) AS month,
				       total.cost_usd AS total,
				       summed.cost_usd AS sum_of_usage_rows
				FROM %1$s.project_monthly_spend total
				FULL OUTER JOIN (
				    SELECT project_id, date_trunc('month', created_at AT TIME ZONE 'UTC')::date AS month,
				           sum(cost_usd) AS cost_usd
				    FROM %1$s.usage_log
				    GROUP BY 1, 2
				) summed ON summed.project_id = total.project_id AND summed.month = total.month
				WHERE total.cost_usd IS DISTINCT FROM summed.cost_usd
				ORDER BY 1, 2
				""".formatted(schema)).query().listOfRows();

		assertThat(differences).as("months in which a project's total is not the sum of its usage rows").isEmpty();
	}

	public static void emptyTheTables(JdbcClient jdbc) {
		jdbc.sql("TRUNCATE project_monthly_spend, usage_log, api_keys, projects").update();
	}

	/** For {@code @AfterEach}. The tables are emptied even when the check fails. */
	public static void checkThenEmptyTheTables(JdbcClient jdbc) {
		try {
			assertMatchTheUsageLog(jdbc);
		}
		finally {
			emptyTheTables(jdbc);
		}
	}

}
