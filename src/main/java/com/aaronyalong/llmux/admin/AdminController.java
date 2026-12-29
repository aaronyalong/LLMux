package com.aaronyalong.llmux.admin;

import java.util.List;

import jakarta.validation.Valid;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.apikey.IssuedApiKey;
import com.aaronyalong.llmux.budget.BudgetService;
import com.aaronyalong.llmux.error.ConflictException;
import com.aaronyalong.llmux.error.NotFoundException;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.ratelimit.RateLimiter;
import com.aaronyalong.llmux.ratelimit.RateLimiter.Limits;

/**
 * Manages projects and their API keys. There is no security code in this class: the
 * filter chain only lets a request through to {@code /admin/**} when it carried the
 * admin token.
 */
@RestController
@RequestMapping("/admin")
class AdminController {

	private static final Logger log = LoggerFactory.getLogger(AdminController.class);

	private final ProjectRepository projects;

	private final ApiKeyService apiKeys;

	private final BudgetService budgets;

	private final RateLimiter rateLimiter;

	AdminController(ProjectRepository projects, ApiKeyService apiKeys, BudgetService budgets,
			RateLimiter rateLimiter) {
		this.projects = projects;
		this.apiKeys = apiKeys;
		this.budgets = budgets;
		this.rateLimiter = rateLimiter;
	}

	@PostMapping("/projects")
	@ResponseStatus(HttpStatus.CREATED)
	ProjectResponse createProject(@Valid @RequestBody CreateProjectRequest request) {
		String name = request.name().strip();
		Project project;
		try {
			project = projects.save(new Project(name));
		}
		catch (DataIntegrityViolationException ex) {
			// The unique constraint on the name. Letting the database decide is safe even when
			// two requests arrive at the same moment; checking first and saving after is not.
			throw new ConflictException("A project named '" + name + "' already exists.");
		}
		log.info("Created project id={} name={}", project.getId(), project.getName());
		return ProjectResponse.of(project);
	}

	/**
	 * The response body is the only place the key ever appears. It is not stored, and
	 * the log line below carries the prefix, never the key.
	 */
	@PostMapping("/projects/{projectId}/keys")
	@ResponseStatus(HttpStatus.CREATED)
	IssuedApiKey issueKey(@PathVariable long projectId) {
		IssuedApiKey issued = apiKeys.issue(findProject(projectId));
		log.info("Issued API key id={} prefix={} for project id={}", issued.id(), issued.keyPrefix(), projectId);
		return issued;
	}

	@GetMapping("/projects/{projectId}/keys")
	List<ApiKeySummary> listKeys(@PathVariable long projectId) {
		findProject(projectId);
		return apiKeys.findByProject(projectId).stream().map(ApiKeySummary::of).toList();
	}

	/** Revoking a key that is already revoked succeeds and changes nothing. */
	@DeleteMapping("/keys/{keyId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revokeKey(@PathVariable long keyId) {
		if (!apiKeys.revoke(keyId)) {
			throw new NotFoundException("No API key with id " + keyId + ".");
		}
		log.info("Revoked API key id={}", keyId);
	}

	/** The project's budget and rate limit, and what it has spent this month. */
	@GetMapping("/projects/{projectId}/limits")
	ProjectLimitsResponse getLimits(@PathVariable long projectId) {
		return limitsOf(findProject(projectId));
	}

	/** Replaces the project's budget and rate limit. A null field goes back to the default. */
	@PutMapping("/projects/{projectId}/limits")
	ProjectLimitsResponse setLimits(@PathVariable long projectId, @Valid @RequestBody ProjectLimitsRequest request) {
		Project project = findProject(projectId);
		project.setLimits(request.monthlyBudgetUsd(), request.rateLimitBurst(), request.rateLimitRequestsPerMinute());
		// Outside a transaction a changed entity is not written by itself; save does it.
		project = projects.save(project);
		log.info("Set limits of project id={}: monthly_budget_usd={} rate_limit_burst={} rate_limit_requests_per_minute={}",
				projectId, request.monthlyBudgetUsd(), request.rateLimitBurst(), request.rateLimitRequestsPerMinute());
		return limitsOf(project);
	}

	private ProjectLimitsResponse limitsOf(Project project) {
		Limits limits = rateLimiter.limitsFor(project);
		return new ProjectLimitsResponse(
				new ProjectLimitsResponse.Values(project.getMonthlyBudgetUsd(), project.getRateLimitBurst(),
						project.getRateLimitRequestsPerMinute()),
				new ProjectLimitsResponse.Values(budgets.budgetFor(project), limits.burst(),
						limits.requestsPerMinute()),
				budgets.spentThisMonth(project.getId()));
	}

	private Project findProject(long projectId) {
		return projects.findById(projectId)
			.orElseThrow(() -> new NotFoundException("No project with id " + projectId + "."));
	}

}
