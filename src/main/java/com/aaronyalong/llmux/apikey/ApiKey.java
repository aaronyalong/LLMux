package com.aaronyalong.llmux.apikey;

import java.time.Instant;

import com.aaronyalong.llmux.project.Project;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * One row of the {@code api_keys} table. It holds the hash of a key and never the key:
 * there is no field the key could be read back from.
 */
@Entity
@Table(name = "api_keys")
public class ApiKey {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/**
	 * The foreign key {@code project_id}, mapped as an object. LAZY means the project
	 * row is only read when it is first used, and only while a transaction is open.
	 */
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "project_id", nullable = false, updatable = false)
	private Project project;

	@Column(name = "key_hash", nullable = false, unique = true, updatable = false, length = 64)
	private String keyHash;

	@Column(name = "key_prefix", nullable = false, updatable = false, length = 16)
	private String keyPrefix;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	/** Null while the key is valid. */
	@Column(name = "revoked_at")
	private Instant revokedAt;

	/** For JPA only. */
	protected ApiKey() {
	}

	ApiKey(Project project, String keyHash, String keyPrefix) {
		this.project = project;
		this.keyHash = keyHash;
		this.keyPrefix = keyPrefix;
		this.createdAt = Instant.now();
	}

	/** Revoking twice keeps the first time. */
	void revoke() {
		if (this.revokedAt == null) {
			this.revokedAt = Instant.now();
		}
	}

	public boolean isRevoked() {
		return revokedAt != null;
	}

	public Long getId() {
		return id;
	}

	public Project getProject() {
		return project;
	}

	public String getKeyPrefix() {
		return keyPrefix;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getRevokedAt() {
		return revokedAt;
	}

}
