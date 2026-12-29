package com.aaronyalong.llmux.project;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One row of the {@code projects} table. An entity is a plain class, not a record:
 * JPA needs a no-argument constructor and creates subclasses of it at runtime.
 */
@Entity
@Table(name = "projects")
public class Project {

	/** Assigned by the database (identity column) when the row is inserted. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, unique = true, length = 100)
	private String name;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	/** The three settings below are null when the project uses the configured default. */
	@Column(name = "monthly_budget_usd", precision = 10, scale = 2)
	private BigDecimal monthlyBudgetUsd;

	@Column(name = "rate_limit_burst")
	private Integer rateLimitBurst;

	@Column(name = "rate_limit_requests_per_minute")
	private Integer rateLimitRequestsPerMinute;

	/** For JPA only. */
	protected Project() {
	}

	public Project(String name) {
		this.name = name;
		this.createdAt = Instant.now();
	}

	public Long getId() {
		return id;
	}

	public String getName() {
		return name;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	/** Replaces all three settings; null means "use the default". */
	public void setLimits(BigDecimal monthlyBudgetUsd, Integer rateLimitBurst, Integer rateLimitRequestsPerMinute) {
		this.monthlyBudgetUsd = monthlyBudgetUsd;
		this.rateLimitBurst = rateLimitBurst;
		this.rateLimitRequestsPerMinute = rateLimitRequestsPerMinute;
	}

	public BigDecimal getMonthlyBudgetUsd() {
		return monthlyBudgetUsd;
	}

	public Integer getRateLimitBurst() {
		return rateLimitBurst;
	}

	public Integer getRateLimitRequestsPerMinute() {
		return rateLimitRequestsPerMinute;
	}

}
