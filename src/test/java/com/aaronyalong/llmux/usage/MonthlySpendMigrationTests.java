package com.aaronyalong.llmux.usage;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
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

/**
 * Tests migration V8 against a usage log that already holds rows: the totals it creates
 * must be the sums of those rows, by project and by UTC month.
 *
 * <p>Each test runs Flyway by hand in a separate schema: first up to V7, then it inserts
 * usage rows, then it migrates the rest of the way. Flyway's connections are put in a
 * time zone far from UTC (Auckland, 13 hours ahead in December), so that a backfill
 * which used the session's time zone for the month would put rows in the wrong one.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MonthlySpendMigrationTests {

	private static final String SCHEMA = "spend_migration_test";

	private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);

	private static final LocalDate DECEMBER = LocalDate.of(2026, 12, 1);

	private static final LocalDate JANUARY = LocalDate.of(2027, 1, 1);

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcClient jdbc;

	private Flyway flywayUpTo(String version) {
		return Flyway.configure()
			.dataSource(dataSource)
			.schemas(SCHEMA)
			.target(version)
			.initSql("SET TIME ZONE 'Pacific/Auckland'")
			.load();
	}

	@BeforeEach
	void migrateToV7() {
		flywayUpTo("7").migrate();
	}

	@AfterEach
	void dropTheSchema() {
		jdbc.sql("DROP SCHEMA IF EXISTS spend_migration_test CASCADE").update();
	}

	private long createProject(String name) {
		return jdbc.sql("INSERT INTO spend_migration_test.projects (name, created_at) VALUES (?, now()) RETURNING id")
			.param(name)
			.query(Long.class)
			.single();
	}

	/** A usage row as the application wrote it up to V7, at a time given with its offset. */
	private void insertUsage(long projectId, String createdAt, String costUsd) {
		Long keyId = jdbc.sql("SELECT id FROM spend_migration_test.api_keys WHERE project_id = ?")
			.param(projectId)
			.query(Long.class)
			.optional()
			.orElseGet(() -> jdbc.sql("""
					INSERT INTO spend_migration_test.api_keys (project_id, key_hash, key_prefix, created_at)
					VALUES (?, ?, 'llmux_prefix', now()) RETURNING id
					""").params(projectId, "a-hash-" + projectId).query(Long.class).single());
		jdbc.sql("""
				INSERT INTO spend_migration_test.usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (?, ?, 'claude', 'claude-opus-5-6', 1, 1, ?::numeric, 1, ?::timestamptz)
				""").params(projectId, keyId, costUsd, createdAt).update();
	}

	private BigDecimal total(long projectId, LocalDate month) {
		return jdbc.sql("SELECT cost_usd FROM spend_migration_test.project_monthly_spend WHERE project_id = ? AND month = ?")
			.params(projectId, month)
			.query(BigDecimal.class)
			.single();
	}

	private long totals() {
		return jdbc.sql("SELECT count(*) FROM spend_migration_test.project_monthly_spend").query(Long.class).single();
	}

	@Test
	void givesEveryProjectATotalForEachUtcMonthItHasUsageIn() {
		long alfred = createProject("alfred");
		long logbook = createProject("logbook");
		createProject("oracle");
		// Just before and just after the two month boundaries, in UTC.
		insertUsage(alfred, "2026-11-30T23:59:59.999999Z", "0.10");
		insertUsage(alfred, "2026-12-01T00:00:00Z", "0.20");
		insertUsage(alfred, "2026-12-31T23:59:59.999999Z", "0.40");
		insertUsage(alfred, "2027-01-01T00:00:00Z", "0.80");
		// Written with another offset: half past midnight on 1 December in Berlin is still
		// 30 November in UTC.
		insertUsage(alfred, "2026-12-01T00:30:00+01:00", "0.01");
		// The smallest amount the column holds.
		insertUsage(alfred, "2026-12-15T12:00:00Z", "0.00000001");
		insertUsage(logbook, "2026-12-15T12:00:00Z", "1.50");
		// A call that cost nothing, as one answered by a free provider does.
		insertUsage(logbook, "2027-01-10T12:00:00Z", "0");

		flywayUpTo("latest").migrate();

		assertThat(total(alfred, NOVEMBER)).isEqualByComparingTo("0.11");
		assertThat(total(alfred, DECEMBER)).isEqualByComparingTo("0.60000001");
		assertThat(total(alfred, JANUARY)).isEqualByComparingTo("0.80");
		assertThat(total(logbook, DECEMBER)).isEqualByComparingTo("1.50");
		assertThat(total(logbook, JANUARY)).isEqualByComparingTo("0");
		// Nothing else: oracle has no usage and gets no row.
		assertThat(totals()).isEqualTo(5);
		UsageTotals.assertMatchTheUsageLog(jdbc, SCHEMA);
	}

	@Test
	void anEmptyUsageLogGivesNoTotals() {
		createProject("alfred");

		flywayUpTo("latest").migrate();

		assertThat(totals()).isZero();
	}

	/**
	 * A total with fewer decimal places than the rows it adds up would round, and one
	 * with fewer digits would overflow sooner. So the two columns have one type.
	 */
	@Test
	void theTotalHasTheSameTypeAsTheCostOfAUsageRow() {
		flywayUpTo("latest").migrate();

		Map<String, Object> costOfARow = typeOfCostUsdIn("usage_log");
		Map<String, Object> total = typeOfCostUsdIn("project_monthly_spend");

		assertThat(total).isEqualTo(costOfARow);
		assertThat(total).containsEntry("data_type", "numeric")
			.containsEntry("numeric_precision", 16)
			.containsEntry("numeric_scale", 8)
			.containsEntry("is_nullable", "NO");
	}

	private Map<String, Object> typeOfCostUsdIn(String table) {
		return jdbc.sql("""
				SELECT data_type, numeric_precision, numeric_scale, is_nullable
				FROM information_schema.columns
				WHERE table_schema = 'spend_migration_test' AND table_name = ? AND column_name = 'cost_usd'
				""").param(table).query().singleRow();
	}

}
