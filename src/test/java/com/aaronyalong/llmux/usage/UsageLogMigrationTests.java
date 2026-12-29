package com.aaronyalong.llmux.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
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

/**
 * Tests migration V4 against a database that already holds rows, which is the case that
 * matters for a migration that deletes data. The other tests always start from an empty
 * database, where V4 has nothing to delete.
 *
 * <p>Each test runs Flyway by hand in a separate schema: first up to V3, then it inserts
 * rows the way the Phase 3 application wrote them, then it migrates the rest of the way.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UsageLogMigrationTests {

	private static final String SCHEMA = "migration_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcClient jdbc;

	private Long projectId;

	private Flyway flywayUpTo(String version) {
		return Flyway.configure().dataSource(dataSource).schemas(SCHEMA).target(version).load();
	}

	@BeforeEach
	void migrateToV3AndCreateAProject() {
		flywayUpTo("3").migrate();
		projectId = jdbc.sql("INSERT INTO migration_test.projects (name, created_at) VALUES ('alfred', now()) RETURNING id")
			.query(Long.class)
			.single();
	}

	@AfterEach
	void dropTheSchema() {
		jdbc.sql("DROP SCHEMA IF EXISTS migration_test CASCADE").update();
	}

	private void insertV3UsageRow(Long project) {
		jdbc.sql("""
				INSERT INTO migration_test.usage_log (project_id, provider, model, input_tokens, output_tokens, duration_ms, created_at)
				VALUES (?, 'claude', 'claude-opus-5-6', 1, 2, 3, now())
				""").param(project).update();
	}

	private long usageRows() {
		return jdbc.sql("SELECT count(*) FROM migration_test.usage_log").query(Long.class).single();
	}

	private String nullable(String column) {
		return jdbc.sql("""
				SELECT is_nullable FROM information_schema.columns
				WHERE table_schema = 'migration_test' AND table_name = 'usage_log' AND column_name = ?
				""").param(column).query(String.class).optional().orElse("no such column");
	}

	private String schemaVersion() {
		return flywayUpTo("latest").info().current().getVersion().getVersion();
	}

	@Test
	void deletesRowsWithoutAProjectAndTightensTheColumns() {
		insertV3UsageRow(null);
		insertV3UsageRow(null);

		flywayUpTo("latest").migrate();

		assertThat(usageRows()).isZero();
		assertThat(nullable("project_id")).isEqualTo("NO");
		assertThat(nullable("api_key_id")).isEqualTo("NO");
	}

	@Test
	void migratesAnEmptyUsageLog() {
		flywayUpTo("latest").migrate();

		assertThat(nullable("project_id")).isEqualTo("NO");
		assertThat(nullable("api_key_id")).isEqualTo("NO");
	}

	@Test
	void stopsAndChangesNothingWhenARowHasAProjectButNoKey() {
		insertV3UsageRow(null);
		insertV3UsageRow(projectId);

		assertThatExceptionOfType(FlywayException.class).isThrownBy(() -> flywayUpTo("4").migrate())
			.withMessageContaining("api_key_id");

		// The migration ran in one transaction, so its DELETE was undone as well.
		assertThat(schemaVersion()).isEqualTo("3");
		assertThat(usageRows()).isEqualTo(2);
		assertThat(nullable("project_id")).isEqualTo("YES");
		assertThat(nullable("api_key_id")).isEqualTo("no such column");
	}

}
