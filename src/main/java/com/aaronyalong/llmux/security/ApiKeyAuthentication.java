package com.aaronyalong.llmux.security;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import com.aaronyalong.llmux.apikey.ApiKey;

/**
 * "This request comes from a project": what the API-key filter puts in the security
 * context after it has found the key. An {@code Authentication} answers two questions
 * for the rest of the request: who is calling (the principal) and what they may do
 * (the authorities).
 */
public class ApiKeyAuthentication extends AbstractAuthenticationToken {

	/** Checked by the rule {@code hasRole("PROJECT")}; Spring adds the ROLE_ prefix there. */
	static final String ROLE = "ROLE_PROJECT";

	private final transient ApiKey apiKey;

	public ApiKeyAuthentication(ApiKey apiKey) {
		super(List.of(new SimpleGrantedAuthority(ROLE)));
		this.apiKey = apiKey;
		setAuthenticated(true);
	}

	/** The key row with its project loaded. A controller gets it with {@code @AuthenticationPrincipal}. */
	@Override
	public ApiKey getPrincipal() {
		return apiKey;
	}

	/** Nothing to keep: the key the caller sent is not held after the lookup. */
	@Override
	public Object getCredentials() {
		return null;
	}

	@Override
	public String getName() {
		return "project:" + apiKey.getProject().getName();
	}

}
