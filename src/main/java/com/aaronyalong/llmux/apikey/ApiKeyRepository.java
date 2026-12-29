package com.aaronyalong.llmux.apikey;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

interface ApiKeyRepository extends JpaRepository<ApiKey, Long> {

	/**
	 * The entity graph makes this one query with a join that also loads the project.
	 * Without it the project would be a lazy placeholder, and reading it after the
	 * transaction has ended would fail.
	 */
	@EntityGraph(attributePaths = "project")
	Optional<ApiKey> findByKeyHash(String keyHash);

	/** Derived from the name: keys whose project has this id, oldest first. */
	List<ApiKey> findByProjectIdOrderById(Long projectId);

}
