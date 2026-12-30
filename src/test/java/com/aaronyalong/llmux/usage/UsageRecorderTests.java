package com.aaronyalong.llmux.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.TimeConfig;
import com.aaronyalong.llmux.UsageTotals;
import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.apikey.IssuedApiKey;
import com.aaronyalong.llmux.pricing.PriceTable;
import com.aaronyalong.llmux.pricing.PricingConfig;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The persistence slice plus the recorder, against a real PostgreSQL. Each test runs in
 * a transaction that is rolled back. The writer's own transaction joins that one, so
 * what these tests cannot show is a rollback or two calls at once; those are in
 * {@link MonthlySpendTests}.
 */
@DataJpaTest
@Import({ TestcontainersConfiguration.class, UsageRecorder.class, UsageWriter.class, ApiKeyService.class,
		PricingConfig.class, TimeConfig.class })
class UsageRecorderTests {

	@Autowired
	private UsageRecorder recorder;

	@Autowired
	private UsageRecordRepository usageRecords;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private ApiKeyService apiKeys;

	@Autowired
	private TestEntityManager entityManager;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PriceTable prices;

	private Project alfred;

	private ApiKey alfredKey;

	@BeforeEach
	void createAProjectWithAKey() {
		alfred = projects.save(new Project("alfred"));
		IssuedApiKey issued = apiKeys.issue(alfred);
		alfredKey = apiKeys.findActive(issued.key()).orElseThrow();
	}

	@Test
	void savesACallWithItsKeyAndProject() {
		recorder.record(alfredKey, "claude", "claude-opus-5-6", 12, 34, Duration.ofMillis(1234));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getId()).isNotNull();
			assertThat(row.getApiKey().getId()).isEqualTo(alfredKey.getId());
			assertThat(row.getProject().getName()).isEqualTo("alfred");
			assertThat(row.getProvider()).isEqualTo("claude");
			assertThat(row.getModel()).isEqualTo("claude-opus-5-6");
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(34);
			// 12 x $4 + 34 x $20 per million tokens, from application.properties.
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000728");
			assertThat(row.getDurationMs()).isEqualTo(1234);
			assertThat(row.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
		});
	}

	@Test
	void addsTheCostOfEachCallToTheProjectsTotalForTheMonth() {
		recorder.record(alfredKey, "claude", "claude-opus-5-6", 12, 34, Duration.ofMillis(5));
		recorder.recordInterrupted(alfredKey, "claude", "claude-opus-5-6", 12, 1, Duration.ofMillis(5));
		entityManager.flush();

		// $0.000728 for the complete answer and $0.000068 for the one that was cut short.
		assertThat(jdbc.sql("SELECT cost_usd FROM project_monthly_spend WHERE project_id = ?")
			.param(alfred.getId())
			.query(BigDecimal.class)
			.single()).isEqualByComparingTo("0.000796");
		UsageTotals.assertMatchTheUsageLog(jdbc);
	}

	@Test
	void savesACallToAFreeProviderWithACostOfZero() {
		recorder.record(alfredKey, "ollama", "qwen3.5:9b", 1200, 3400, Duration.ofMillis(5));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getProvider()).isEqualTo("ollama");
			assertThat(row.getModel()).isEqualTo("qwen3.5:9b");
			// The tokens are still counted; ollama is under llmux.pricing.free-providers.
			assertThat(row.getInputTokens()).isEqualTo(1200);
			assertThat(row.getOutputTokens()).isEqualTo(3400);
			assertThat(row.getCostUsd()).isEqualByComparingTo("0");
		});
	}

	@Test
	void aCompleteAnswerIsNotMarkedInterrupted() {
		recorder.record(alfredKey, "claude", "claude-opus-5-6", 12, 34, Duration.ofMillis(5));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> assertThat(row.isInterrupted()).isFalse());
	}

	@Test
	void savesAnAnswerThatWasCutShortWithTheCountsSeenAndAMark() {
		// 12 input tokens are exact; 1 output token is what the provider had reported so far.
		recorder.recordInterrupted(alfredKey, "claude", "claude-opus-5-6", 12, 1, Duration.ofMillis(5));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.isInterrupted()).isTrue();
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(1);
			// 12 x $4 + 1 x $20 per million tokens: priced from the counts that were seen.
			assertThat(row.getCostUsd()).isEqualByComparingTo("0.000068");
		});
	}

	@Test
	void roundsTheDurationDownToWholeMilliseconds() {
		recorder.record(alfredKey, "claude", "claude-opus-5-6", 1, 2, Duration.ofNanos(2_999_999));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement()
			.satisfies(row -> assertThat(row.getDurationMs()).isEqualTo(2));
	}

	/** Plain SQL, past the entity: the database itself refuses a row without a project. */
	@Test
	void theDatabaseRejectsARowWithoutAProject() {
		entityManager.flush();

		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc.sql("""
				INSERT INTO usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (NULL, ?, 'claude', 'm', 1, 2, 0, 3, now())
				""").param(alfredKey.getId()).update()).withMessageContaining("project_id");
	}

	@Test
	void theDatabaseRejectsARowWithoutAKey() {
		entityManager.flush();

		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc.sql("""
				INSERT INTO usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (?, NULL, 'claude', 'm', 1, 2, 0, 3, now())
				""").param(alfred.getId()).update()).withMessageContaining("api_key_id");
	}

	@Test
	void theDatabaseRejectsAKeyThatDoesNotExist() {
		entityManager.flush();

		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc.sql("""
				INSERT INTO usage_log (project_id, api_key_id, provider, model, input_tokens, output_tokens, cost_usd, duration_ms, created_at)
				VALUES (?, -1, 'claude', 'm', 1, 2, 0, 3, now())
				""").param(alfred.getId()).update()).withMessageContaining("usage_log_api_key_id_fkey");
	}

	/** No Spring here: a recorder built by hand around a writer that always fails. */
	@Test
	void doesNotThrowWhenTheRowCannotBeSaved() {
		UsageWriter broken = mock(UsageWriter.class);
		willThrow(new DataAccessResourceFailureException("database is down")).given(broken).write(any());
		UsageRecorder recorderWithBrokenDatabase = new UsageRecorder(broken, prices, Clock.systemUTC());

		assertThatCode(() -> recorderWithBrokenDatabase.record(alfredKey, "claude", "claude-opus-5-6", 12, 34,
				Duration.ofMillis(5)))
			.doesNotThrowAnyException();
	}

}
