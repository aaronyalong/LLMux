package com.aaronyalong.llmux.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import com.aaronyalong.llmux.apikey.ApiKeyService;

/**
 * Reads {@code Authorization: Bearer <value>} and records who is calling: the
 * administrator when the value is the admin token, a project when it is a valid LLMux
 * key. It never rejects a request: with no value or an unknown one it does nothing,
 * the request stays anonymous, and the authorization rules further down the chain
 * decide what an anonymous caller may do.
 *
 * <p>This class is deliberately not a {@code @Component}. Spring Boot registers every
 * filter bean with the web server as well, so it would run a second time outside the
 * security chain. SecurityConfig creates it with {@code new} instead.
 */
class BearerAuthenticationFilter extends OncePerRequestFilter {

	private static final String SCHEME = "Bearer ";

	private final AdminToken adminToken;

	private final ApiKeyService apiKeys;

	/**
	 * Keeps the caller on the request itself, as a request attribute. A streamed answer is
	 * dispatched through the security filters a second time when it ends (an "async
	 * dispatch"), and this filter runs only once per request. The second time, Spring
	 * Security finds the caller here, so the request is authorized as who it was at the
	 * start, without the key being looked up again.
	 */
	private final SecurityContextRepository callerOnTheRequest = new RequestAttributeSecurityContextRepository();

	BearerAuthenticationFilter(AdminToken adminToken, ApiKeyService apiKeys) {
		this.adminToken = adminToken;
		this.apiKeys = apiKeys;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		// The scheme name is case-insensitive in HTTP.
		if (header != null && header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
			String presented = header.substring(SCHEME.length()).trim();
			if (adminToken.matches(presented)) {
				authenticate(new AdminAuthentication(), request, response);
			}
			else {
				apiKeys.findActive(presented)
					.ifPresent(apiKey -> authenticate(new ApiKeyAuthentication(apiKey), request, response));
			}
		}
		// Always hand the request on to the next filter.
		chain.doFilter(request, response);
	}

	private void authenticate(Authentication authentication, HttpServletRequest request,
			HttpServletResponse response) {
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(authentication);
		// For the rest of this pass through the filters and the controller...
		SecurityContextHolder.setContext(context);
		// ...and for a later pass of the same request.
		callerOnTheRequest.saveContext(context, request, response);
	}

}
