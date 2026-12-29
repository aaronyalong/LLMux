package com.aaronyalong.llmux.apikey;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.aaronyalong.llmux.project.Project;

/**
 * Issues, checks and revokes API keys. {@code @Service} registers it as a bean, like
 * {@code @Component}; the different name only says that it holds business logic.
 */
@Service
public class ApiKeyService {

	private final ApiKeyRepository apiKeys;

	ApiKeyService(ApiKeyRepository apiKeys) {
		this.apiKeys = apiKeys;
	}

	/**
	 * Creates a key for the project. The returned object carries the key; the database
	 * gets only its hash and its first characters.
	 */
	@Transactional
	public IssuedApiKey issue(Project project) {
		String key = ApiKeys.generate();
		ApiKey saved = apiKeys.save(new ApiKey(project, ApiKeys.hash(key), ApiKeys.displayPrefix(key)));
		return new IssuedApiKey(saved.getId(), key, saved.getKeyPrefix());
	}

	/**
	 * Looks up a key a caller presented: hash it, then search for the hash. Returns
	 * empty for an unknown or revoked key. The project of the returned key is loaded.
	 */
	@Transactional(readOnly = true)
	public Optional<ApiKey> findActive(String presentedKey) {
		if (!ApiKeys.looksLikeKey(presentedKey)) {
			return Optional.empty();
		}
		return apiKeys.findByKeyHash(ApiKeys.hash(presentedKey)).filter(key -> !key.isRevoked());
	}

	/** All keys of a project, active and revoked, oldest first. */
	@Transactional(readOnly = true)
	public List<ApiKey> findByProject(long projectId) {
		return apiKeys.findByProjectIdOrderById(projectId);
	}

	/**
	 * Marks a key as revoked and reports whether the key exists. There is no save call:
	 * inside a transaction Hibernate notices the changed field and writes the UPDATE at
	 * commit.
	 */
	@Transactional
	public boolean revoke(long apiKeyId) {
		Optional<ApiKey> found = apiKeys.findById(apiKeyId);
		found.ifPresent(ApiKey::revoke);
		return found.isPresent();
	}

}
