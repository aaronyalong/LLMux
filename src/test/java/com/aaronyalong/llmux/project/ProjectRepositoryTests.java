package com.aaronyalong.llmux.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import com.aaronyalong.llmux.TestcontainersConfiguration;

/**
 * A persistence slice test: only JPA, Flyway and the repositories are started, against a
 * real PostgreSQL. Each test runs in a transaction that is rolled back afterwards, so
 * tests do not see each other's rows.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class ProjectRepositoryTests {

	@Autowired
	private ProjectRepository projects;

	@Autowired
	private TestEntityManager entityManager;

	@Test
	void savesAProjectAndFindsItByName() {
		Project saved = projects.save(new Project("alfred"));
		// Write to the database and forget the in-memory copy, so the read below is a real query.
		entityManager.flush();
		entityManager.clear();

		Project found = projects.findByName("alfred").orElseThrow();

		assertThat(found.getId()).isNotNull().isEqualTo(saved.getId());
		assertThat(found.getName()).isEqualTo("alfred");
		assertThat(found.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
	}

	@Test
	void findsNothingForAnUnknownName() {
		assertThat(projects.findByName("nobody")).isEmpty();
	}

	@Test
	void rejectsADuplicateName() {
		projects.saveAndFlush(new Project("alfred"));

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> projects.saveAndFlush(new Project("alfred")));
	}

}
