package com.aaronyalong.llmux.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.apikey.ApiKeyService;
import com.aaronyalong.llmux.budget.BudgetService;
import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.project.ProjectRepository;
import com.aaronyalong.llmux.ratelimit.RateLimiter;
import com.aaronyalong.llmux.security.SecurityConfig;

/**
 * The application with no admin token configured: every admin endpoint must be closed
 * whatever the caller sends. The property is set to empty here on purpose, so that a
 * token in a developer's own .env file cannot change the outcome.
 */
@WebMvcTest(controllers = AdminController.class, properties = "LLMUX_ADMIN_TOKEN=")
@Import(SecurityConfig.class)
class AdminDisabledTests {

	@Autowired
	private MockMvcTester mvc;

	@MockitoBean
	private ProjectRepository projects;

	@MockitoBean
	private ApiKeyService apiKeys;

	@MockitoBean
	private BudgetService budgets;

	@MockitoBean
	private RateLimiter rateLimiter;

	private MvcTestResult call(HttpMethod method, String uri, String authorization) {
		var request = mvc.method(method).uri(uri).contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "alfred"}
				""");
		if (authorization != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, authorization);
		}
		return request.exchange();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "Bearer", "Bearer ", "Bearer    ", "Bearer null", "Bearer anything",
			"Bearer a-long-guess-0123456789-0123456789-0123456789" })
	void everyAdminEndpointIs401WhateverIsSent(String authorization) {
		assertThat(call(HttpMethod.POST, "/admin/projects", authorization)).hasStatus(401);
		assertThat(call(HttpMethod.POST, "/admin/projects/1/keys", authorization)).hasStatus(401);
		assertThat(call(HttpMethod.GET, "/admin/projects/1/keys", authorization)).hasStatus(401);
		assertThat(call(HttpMethod.DELETE, "/admin/keys/1", authorization)).hasStatus(401);
		assertThat(call(HttpMethod.GET, "/admin/projects/1/limits", authorization)).hasStatus(401);
		assertThat(call(HttpMethod.PUT, "/admin/projects/1/limits", authorization)).hasStatus(401);

		then(projects).shouldHaveNoInteractions();
		then(apiKeys).should(never()).issue(any());
		then(apiKeys).should(never()).revoke(anyLong());
		then(budgets).shouldHaveNoInteractions();
	}

	@Test
	void aProjectKeyIsStill403() {
		ApiKey apiKey = mock(ApiKey.class);
		given(apiKey.getProject()).willReturn(new Project("alfred"));
		given(apiKeys.findActive("llmux_a-project-key")).willReturn(Optional.of(apiKey));

		assertThat(call(HttpMethod.POST, "/admin/projects", "Bearer llmux_a-project-key")).hasStatus(403);
		then(projects).shouldHaveNoInteractions();
	}

}
