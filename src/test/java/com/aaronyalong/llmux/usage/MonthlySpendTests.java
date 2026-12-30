package com.aaronyalong.llmux.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.TimeConfig;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.pricing.PriceTable;
import com.aaronyalong.llmux.pricing.PricingConfig;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The running total of what a project has spent in a month, against a real PostgreSQL.
 *
 * <p>{@code @DataJpaTest} would run each test in one transaction and roll it back.
 * These tests are about what the writer's own transaction commits and rolls back, and
 * about calls that finish at the same moment, so that is switched off
 * ({@code NOT_SUPPORTED}): everything here really commits, and the tables are emptied
 * by hand afterwards.
 */
@DataJpaTest
@Import({ TestcontainersConfiguration.class, UsageRecorder.class, UsageWriter.class, ApiKeyService.class,
		PricingConfig.class, TimeConfig.class })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(OutputCaptureExtension.class)
class MonthlySpendTests {

	private static final LocalDate DECEMBER = LocalDate.of(2026, 12, 1);

	private static final LocalDate JANUARY = LocalDate.of(2027, 1, 1);

	/** The largest amount a cost column holds: numeric(16, 8). */
	private static final String LARGEST_AMOUNT = "99999999.99999999";

	@Autowired
	private UsageRecorder recorder;

	@Autowired
	private UsageWriter writer;

	@Autowired
	private PriceTable prices;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private DataSource dataSource;

	private Project alfred;

	private ApiKey alfredKey;

	private ApiKey logbookKey;

	@BeforeEach
	void createTwoProjectsWithAKeyEach() {
		alfred = projects.save(new Project("alfred"));
		alfredKey = apiKeys.findActive(apiKeys.issue(alfred).key()).orElseThrow();
		Project logbook = projects.save(new Project("logbook"));
		logbookKey = apiKeys.findActive(apiKeys.issue(logbook).key()).orElseThrow();
	}

	@AfterEach
	void emptyTheTables() {
		UsageTotals.emptyTheTables(jdbc);
	}

	/** A recorder for which it is always the given moment. */
	private UsageRecorder recorderAt(String moment) {
		return new UsageRecorder(writer, prices, Clock.fixed(Instant.parse(moment), ZoneOffset.UTC));
	}

	private BigDecimal total(ApiKey key, LocalDate month) {
		return jdbc.sql("SELECT cost_usd FROM project_monthly_spend WHERE project_id = ? AND month = ?")
			.params(key.getProject().getId(), month)
			.query(BigDecimal.class)
			.single();
	}

	private long rowsIn(String table) {
		return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
	}

	@Test
	void theFirstCallOfAMonthCreatesTheTotalAndLaterCallsAddToIt() {
		UsageRecorder inDecember = recorderAt("2026-12-15T12:00:00Z");

		// 1000 input and 300 output tokens on claude-opus-5-6 cost one cent.
		inDecember.record(alfredKey, "claude", "claude-opus-5-6", 1000, 300, Duration.ofMillis(5));
		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0.01");

		inDecember.record(alfredKey, "claude", "claude-opus-5-6", 1000, 300, Duration.ofMillis(5));
		inDecember.recordInterrupted(alfredKey, "claude", "claude-opus-5-6", 1000, 0, Duration.ofMillis(5));

		// Two complete answers at one cent, and one cut short that is priced at its input: $0.004.
		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0.024");
		assertThat(rowsIn("project_monthly_spend")).isEqualTo(1);
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	@Test
	void eachProjectHasItsOwnTotal() {
		UsageRecorder inDecember = recorderAt("2026-12-15T12:00:00Z");

		inDecember.record(alfredKey, "claude", "claude-opus-5-6", 1000, 300, Duration.ofMillis(5));
		inDecember.record(logbookKey, "claude", "claude-opus-5-6", 2000, 600, Duration.ofMillis(5));

		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0.01");
		assertThat(total(logbookKey, DECEMBER)).isEqualByComparingTo("0.02");
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	/**
	 * The last nanosecond of December and the first instant of January, in UTC. Java's
	 * clock has nanoseconds and PostgreSQL stores microseconds, so the first moment is
	 * also one that must not be rounded up into January on its way to the database.
	 */
	@Test
	void aCallCountsInTheUtcMonthItWasAnsweredIn() {
		recorderAt("2026-12-31T23:59:59.999999999Z").record(alfredKey, "claude", "claude-opus-5-6", 1000, 300,
				Duration.ofMillis(5));
		recorderAt("2027-01-01T00:00:00Z").record(alfredKey, "claude", "claude-opus-5-6", 2000, 600,
				Duration.ofMillis(5));

		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0.01");
		assertThat(total(alfredKey, JANUARY)).isEqualByComparingTo("0.02");
		assertThat(rowsIn("project_monthly_spend")).isEqualTo(2);
		// The check works the month out in SQL from the stored time; it has to agree with Java.
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	@Test
	void aCallThatCostNothingStillHasATotal() {
		recorderAt("2026-12-15T12:00:00Z").record(alfredKey, "ollama", "qwen3.5:9b", 1200, 3400, Duration.ofMillis(5));

		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0");
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	/**
	 * 16 threads record 400 calls for two projects, all let go at the same moment. If the
	 * total were read, added to in Java and written back, calls that finish together
	 * would overwrite each other and the totals would come out too low.
	 */
	@Test
	void theTotalsAreTheSumsWhenManyCallsFinishTogether() throws Exception {
		int threads = 16;
		int callsPerThread = 25;
		BigDecimal expectedForAlfred = BigDecimal.ZERO;
		BigDecimal expectedForLogbook = BigDecimal.ZERO;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> running = new ArrayList<>();
		try {
			for (int thread = 0; thread < threads; thread++) {
				List<Runnable> calls = new ArrayList<>();
				for (int call = 0; call < callsPerThread; call++) {
					// Different token counts, so that the costs differ from call to call.
					long inputTokens = 1000 + call;
					long outputTokens = 300 + thread;
					boolean forAlfred = (thread + call) % 2 == 0;
					BigDecimal cost = prices.costUsd("claude", "claude-opus-5-6", inputTokens, outputTokens);
					if (forAlfred) {
						expectedForAlfred = expectedForAlfred.add(cost);
					}
					else {
						expectedForLogbook = expectedForLogbook.add(cost);
					}
					calls.add(() -> recorder.record(forAlfred ? alfredKey : logbookKey, "claude", "claude-opus-5-6",
							inputTokens, outputTokens, Duration.ofMillis(1)));
				}
				running.add(pool.submit(() -> {
					start.await();
					calls.forEach(Runnable::run);
					return null;
				}));
			}
			start.countDown();
			for (Future<?> thread : running) {
				thread.get(60, TimeUnit.SECONDS);
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(rowsIn("usage_log")).isEqualTo(threads * callsPerThread);
		UsageTotals.assertMatchTheUsageLog(jdbc);
		// And against a sum worked out here, in case the usage rows themselves were wrong.
		assertThat(totalOverAllMonths(alfredKey)).isEqualByComparingTo(expectedForAlfred);
		assertThat(totalOverAllMonths(logbookKey)).isEqualByComparingTo(expectedForLogbook);
	}

	/** This test uses the real clock, so in the last second of a month there could be two totals. */
	private BigDecimal totalOverAllMonths(ApiKey key) {
		return jdbc.sql("SELECT sum(cost_usd) FROM project_monthly_spend WHERE project_id = ?")
			.param(key.getProject().getId())
			.query(BigDecimal.class)
			.single();
	}

	/**
	 * The total is made to fail for real: it already holds the largest amount the column
	 * can, so adding to it overflows. The usage row was inserted before that, in the same
	 * transaction, and must be gone again.
	 */
	@Test
	void whenTheTotalCannotBeUpdatedTheUsageRowIsNotKeptEither(CapturedOutput output) {
		jdbc.sql("INSERT INTO project_monthly_spend (project_id, month, cost_usd) VALUES (?, ?, ?::numeric)")
			.params(alfred.getId(), DECEMBER, LARGEST_AMOUNT)
			.update();

		recorderAt("2026-12-15T12:00:00Z").record(alfredKey, "claude", "claude-opus-5-6", 1000, 300,
				Duration.ofMillis(5));

		assertThat(rowsIn("usage_log")).isZero();
		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo(LARGEST_AMOUNT);
		// The caller is not told; the numbers are in the error log.
		assertThat(output).contains("Usage not saved").contains("cost_usd=0.01");
	}

	/**
	 * The order inside the transaction: the usage row first, the total last, so that the
	 * total's lock is held for as short a time as possible.
	 *
	 * <p>Another connection takes the lock on alfred's total for December and keeps it.
	 * A call recorded now has to wait at the total. While it waits, the test looks at the
	 * counter that numbers the usage rows. A counter in PostgreSQL moves when a row is
	 * inserted and does not move back, whatever happens to the transaction, so it shows
	 * whether the usage INSERT has already run.
	 */
	@Test
	void theUsageRowIsWrittenBeforeTheTotalIsLocked() throws Exception {
		ExecutorService call = Executors.newSingleThreadExecutor();
		try (Connection other = dataSource.getConnection()) {
			other.setAutoCommit(false);
			try (PreparedStatement lockTheTotal = other.prepareStatement(
					"INSERT INTO project_monthly_spend (project_id, month, cost_usd) VALUES (?, ?, 0)")) {
				lockTheTotal.setLong(1, alfred.getId());
				lockTheTotal.setObject(2, DECEMBER);
				lockTheTotal.executeUpdate();
			}
			String counterBefore = usageRowCounter();

			Future<?> recording = call.submit(() -> recorderAt("2026-12-15T12:00:00Z").record(alfredKey, "claude",
					"claude-opus-5-6", 1000, 300, Duration.ofMillis(5)));

			await().atMost(Duration.ofSeconds(20)).until(this::aStatementWaitsForTheTotalsLock);
			assertThat(usageRowCounter()).as("the usage INSERT has run while the call waits for the total")
				.isNotEqualTo(counterBefore);

			// The other connection gives up its row, and the call goes through.
			other.rollback();
			recording.get(20, TimeUnit.SECONDS);
		}
		finally {
			call.shutdownNow();
		}

		assertThat(total(alfredKey, DECEMBER)).isEqualByComparingTo("0.01");
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	private String usageRowCounter() {
		return jdbc.sql("SELECT last_value || ' ' || is_called FROM usage_log_id_seq").query(String.class).single();
	}

	private boolean aStatementWaitsForTheTotalsLock() {
		return jdbc.sql("""
				SELECT count(*) FROM pg_stat_activity
				WHERE wait_event_type = 'Lock' AND query ILIKE 'INSERT INTO project_monthly_spend%'
				""").query(Long.class).single() == 1;
	}

	/** The other way round: a model name too long for its column stops the usage row. */
	@Test
	void whenTheUsageRowCannotBeSavedTheTotalIsNotChanged(CapturedOutput output) {
		recorderAt("2026-12-15T12:00:00Z").record(alfredKey, "claude", "m".repeat(101), 1000, 300, Duration.ofMillis(5));

		assertThat(rowsIn("usage_log")).isZero();
		assertThat(rowsIn("project_monthly_spend")).isZero();
		assertThat(output).contains("Usage not saved");
	}

	@Test
	void theDatabaseRejectsATotalForADayThatIsNotTheFirstOfAMonth() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(
				() -> jdbc.sql("INSERT INTO project_monthly_spend (project_id, month, cost_usd) VALUES (?, ?, 0)")
					.params(alfred.getId(), LocalDate.of(2026, 12, 2))
					.update())
			.withMessageContaining("project_monthly_spend_month_is_a_first");
	}

}
