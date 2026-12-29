package com.aaronyalong.llmux.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The persistence slice plus the recorder, against a real PostgreSQL. Each test runs in
 * a transaction that is rolled back; the recorder has no transaction of its own to hide.
 */
@DataJpaTest
@Import({ TestcontainersConfiguration.class, UsageRecorder.class })
class UsageRecorderTests {

	@Autowired
	private UsageRecorder recorder;

	@Autowired
	private UsageRecordRepository usageRecords;

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private TestEntityManager entityManager;

	@Test
	void savesACallWithoutAProject() {
		recorder.record(null, "claude", "claude-opus-5-6", 12, 34, Duration.ofMillis(1234));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement().satisfies(row -> {
			assertThat(row.getId()).isNotNull();
			assertThat(row.getProject()).isNull();
			assertThat(row.getProvider()).isEqualTo("claude");
			assertThat(row.getModel()).isEqualTo("claude-opus-5-6");
			assertThat(row.getInputTokens()).isEqualTo(12);
			assertThat(row.getOutputTokens()).isEqualTo(34);
			assertThat(row.getDurationMs()).isEqualTo(1234);
			assertThat(row.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
		});
	}

	@Test
	void savesACallForAProject() {
		Project alfred = projects.save(new Project("alfred"));

		recorder.record(alfred, "claude", "claude-opus-5-6", 1, 2, Duration.ofMillis(5));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement()
			.satisfies(row -> assertThat(row.getProject().getName()).isEqualTo("alfred"));
	}

	@Test
	void roundsTheDurationDownToWholeMilliseconds() {
		recorder.record(null, "claude", "claude-opus-5-6", 1, 2, Duration.ofNanos(2_999_999));
		entityManager.flush();
		entityManager.clear();

		assertThat(usageRecords.findAll()).singleElement()
			.satisfies(row -> assertThat(row.getDurationMs()).isEqualTo(2));
	}

	/** No Spring here: a recorder built by hand around a repository that always fails. */
	@Test
	void doesNotThrowWhenTheRowCannotBeSaved() {
		UsageRecordRepository broken = mock(UsageRecordRepository.class);
		given(broken.save(any())).willThrow(new DataAccessResourceFailureException("database is down"));
		UsageRecorder recorderWithBrokenDatabase = new UsageRecorder(broken);

		assertThatCode(() -> recorderWithBrokenDatabase.record(null, "claude", "claude-opus-5-6", 12, 34,
				Duration.ofMillis(5)))
			.doesNotThrowAnyException();
	}

}
