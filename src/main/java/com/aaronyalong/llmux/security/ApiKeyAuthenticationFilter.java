package com.aaronyalong.llmux.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.aaronyalong.llmux.apikey.ApiKeyService;

/**
 * Reads {@code Authorization: Bearer <key>} and, when the key is a valid LLMux key,
 * records who is calling. It never rejects a request: with no key or a bad key it does
 * nothing, the request stays anonymous, and the authorization rules further down the
 * chain decide what an anonymous caller may do.
 *
 * <p>This class is deliberately not a {@code @Component}. Spring Boot registers every
 * filter bean with the web server as well, so it would run a second time outside the
 * security chain. SecurityConfig creates it with {@code new} instead.
 */
class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

	private static final String SCHEME = "Bearer ";

	private final ApiKeyService apiKeys;

	ApiKeyAuthenticationFilter(ApiKeyService apiKeys) {
		this.apiKeys = apiKeys;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		// The scheme name is case-insensitive in HTTP.
		if (header != null && header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
			String presentedKey = header.substring(SCHEME.length()).trim();
			apiKeys.findActive(presentedKey).ifPresent(apiKey -> {
				SecurityContext context = SecurityContextHolder.createEmptyContext();
				context.setAuthentication(new ApiKeyAuthentication(apiKey));
				SecurityContextHolder.setContext(context);
			});
		}
		// Always hand the request on to the next filter.
		chain.doFilter(request, response);
	}

}
