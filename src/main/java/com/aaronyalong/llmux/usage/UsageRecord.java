package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.aaronyalong.llmux.apikey.ApiKey;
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
 * One row of the {@code usage_log} table: one answered provider call. Rows are only
 * ever inserted, so every column is {@code updatable = false} and there are no setters.
 */
@Entity
@Table(name = "usage_log")
public class UsageRecord {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** The project the call is counted against: always the project of {@link #apiKey}. */
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "project_id", nullable = false, updatable = false)
	private Project project;

	/** The key the caller authenticated with. */
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "api_key_id", nullable = false, updatable = false)
	private ApiKey apiKey;

	@Column(nullable = false, updatable = false, length = 32)
	private String provider;

	/** The model that answered, which can differ from the configured one after a fallback. */
	@Column(nullable = false, updatable = false, length = 100)
	private String model;

	@Column(name = "input_tokens", nullable = false, updatable = false)
	private long inputTokens;

	@Column(name = "output_tokens", nullable = false, updatable = false)
	private long outputTokens;

	/** How long the provider took to answer. */
	@Column(name = "duration_ms", nullable = false, updatable = false)
	private long durationMs;

	/** In US dollars, from the price table at the time of the call. */
	@Column(name = "cost_usd", nullable = false, updatable = false, precision = 16, scale = 8)
	private BigDecimal costUsd;

	/**
	 * True when a streamed answer was cut short. The token counts are then the last ones
	 * the provider reported, so the output count and the cost are lower bounds.
	 */
	@Column(nullable = false, updatable = false)
	private boolean interrupted;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	/** For JPA only. */
	protected UsageRecord() {
	}

	/**
	 * The project is taken from the key, so the two columns cannot disagree.
	 *
	 * @param createdAt when the call was answered. It is cut to microseconds, which is
	 * what PostgreSQL stores, so that this object and its row hold the same moment. The
	 * month the cost is added to is worked out from it, and a moment that the database
	 * rounded up across midnight on the last day of a month would count in the wrong one.
	 */
	UsageRecord(ApiKey apiKey, String provider, String model, long inputTokens, long outputTokens,
			BigDecimal costUsd, long durationMs, boolean interrupted, Instant createdAt) {
		this.apiKey = apiKey;
		this.project = apiKey.getProject();
		this.provider = provider;
		this.model = model;
		this.inputTokens = inputTokens;
		this.outputTokens = outputTokens;
		this.costUsd = costUsd;
		this.durationMs = durationMs;
		this.interrupted = interrupted;
		this.createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
	}

	public Long getId() {
		return id;
	}

	public Project getProject() {
		return project;
	}

	public ApiKey getApiKey() {
		return apiKey;
	}

	public String getProvider() {
		return provider;
	}

	public String getModel() {
		return model;
	}

	public long getInputTokens() {
		return inputTokens;
	}

	public long getOutputTokens() {
		return outputTokens;
	}

	public BigDecimal getCostUsd() {
		return costUsd;
	}

	public long getDurationMs() {
		return durationMs;
	}

	public boolean isInterrupted() {
		return interrupted;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
