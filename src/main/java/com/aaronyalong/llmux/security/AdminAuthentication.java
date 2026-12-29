package com.aaronyalong.llmux.security;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * "This request comes from the administrator": what the filter puts in the security
 * context when the admin token was presented. It has no project, which is why it is
 * not allowed to call the chat endpoint.
 */
public class AdminAuthentication extends AbstractAuthenticationToken {

	/** Checked by the rule {@code hasRole("ADMIN")}. */
	static final String ROLE = "ROLE_ADMIN";

	public AdminAuthentication() {
		super(List.of(new SimpleGrantedAuthority(ROLE)));
		setAuthenticated(true);
	}

	@Override
	public Object getPrincipal() {
		return "admin";
	}

	/** Nothing to keep: the token the caller sent is not held after the check. */
	@Override
	public Object getCredentials() {
		return null;
	}

}
