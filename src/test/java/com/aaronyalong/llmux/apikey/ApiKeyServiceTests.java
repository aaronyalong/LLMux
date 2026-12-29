package com.aaronyalong.llmux.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.aaronyalong.llmux.TestcontainersConfiguration;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;

/**
 * The persistence slice plus the service, against a real PostgreSQL.
 *
 * <p>Unlike ProjectRepositoryTests, these tests do not run inside a test transaction
 * ({@code NOT_SUPPORTED} turns it off). A transaction around the whole test would hide
 * two mistakes: a service method that forgot {@code @Transactional}, and a lazy field
 * read after the service's transaction has ended. The price is that rows are really
 * committed, so each test deletes its own.
 */
@DataJpaTest
@Import({ TestcontainersConfiguration.class, ApiKeyService.class })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ApiKeyServiceTests {

	@Autowired
	private ApiKeyService service;

	@Autowired
	private ApiKeyRepository apiKeys;

	@Autowired
	private ProjectRepository projects;

	/** Plain SQL, to see what is really in the table without going through the entity. */
	@Autowired
	private JdbcClient jdbc;

	private Project alfred;

	@BeforeEach
	void createProject() {
		alfred = projects.save(new Project("alfred"));
	}

	@AfterEach
	void deleteRows() {
		apiKeys.deleteAllInBatch();
		projects.deleteAllInBatch();
	}

	@Test
	void storesTheHashAndNeverTheKey() throws Exception {
		IssuedApiKey issued = service.issue(alfred);

		// Computed here, not with ApiKeys.hash, so the test does not check the code against itself.
		String expectedHash = HexFormat.of()
			.formatHex(MessageDigest.getInstance("SHA-256").digest(issued.key().getBytes(StandardCharsets.UTF_8)));
		// The whole row as one string, every column included.
		String row = jdbc.sql("SELECT k::text FROM api_keys k WHERE id = ?")
			.param(issued.id())
			.query(String.class)
			.single();
		String secretPart = issued.key().substring(issued.keyPrefix().length());

		assertThat(row).contains(expectedHash).contains(issued.keyPrefix());
		assertThat(row).doesNotContain(issued.key()).doesNotContain(secretPart);
	}

	@Test
	void findsAnIssuedKeyAndItsProject() {
		IssuedApiKey issued = service.issue(alfred);

		ApiKey found = service.findActive(issued.key()).orElseThrow();

		assertThat(found.getId()).isEqualTo(issued.id());
		assertThat(found.getKeyPrefix()).isEqualTo(issued.keyPrefix());
		assertThat(found.isRevoked()).isFalse();
		// No transaction is open here, so this only works because the query loaded the project.
		assertThat(found.getProject().getName()).isEqualTo("alfred");
	}

	@Test
	void findsNothingForAKeyThatWasNeverIssued() {
		IssuedApiKey issued = service.issue(alfred);
		String key = issued.key();
		char last = key.charAt(key.length() - 1);
		String oneCharacterOff = key.substring(0, key.length() - 1) + (last == 'A' ? 'B' : 'A');

		assertThat(service.findActive(ApiKeys.generate())).isEmpty();
		assertThat(service.findActive(oneCharacterOff)).isEmpty();
		assertThat(service.findActive(issued.keyPrefix())).isEmpty();
		assertThat(service.findActive("not-a-key")).isEmpty();
		assertThat(service.findActive(null)).isEmpty();
	}

	@Test
	void aRevokedKeyIsNoLongerFoundAndOtherKeysStillAre() {
		IssuedApiKey first = service.issue(alfred);
		IssuedApiKey second = service.issue(alfred);

		assertThat(service.revoke(first.id())).isTrue();

		assertThat(service.findActive(first.key())).isEmpty();
		assertThat(service.findActive(second.key())).isPresent();
		assertThat(apiKeys.findById(first.id()).orElseThrow().getRevokedAt()).isNotNull();
	}

	@Test
	void revokingAnUnknownKeyReportsFalse() {
		assertThat(service.revoke(-1L)).isFalse();
	}

	@Test
	void aProjectWithKeysCannotBeDeleted() {
		service.issue(alfred);

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> projects.deleteById(alfred.getId()));
	}

}
