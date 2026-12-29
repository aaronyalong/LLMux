package com.aaronyalong.llmux.security;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Writes the 401 and 403 responses. The security filters run before the request
 * reaches Spring MVC, so their errors never pass through ApiExceptionHandler on their
 * own. This class hands them to MVC's exception resolver on purpose, which keeps every
 * error body of the gateway in one format and one place.
 *
 * <ul>
 * <li>{@code AuthenticationEntryPoint}: called when an anonymous caller needs to
 * authenticate (401).</li>
 * <li>{@code AccessDeniedHandler}: called when an authenticated caller is not allowed
 * (403).</li>
 * </ul>
 */
class SecurityProblemHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

	private final HandlerExceptionResolver resolver;

	SecurityProblemHandler(HandlerExceptionResolver resolver) {
		this.resolver = resolver;
	}

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
			throws IOException {
		handle(request, response, ex, HttpStatus.UNAUTHORIZED);
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex)
			throws IOException {
		handle(request, response, ex, HttpStatus.FORBIDDEN);
	}

	private void handle(HttpServletRequest request, HttpServletResponse response, Exception ex, HttpStatus fallback)
			throws IOException {
		if (this.resolver.resolveException(request, response, null, ex) == null) {
			// No handler took it: still answer with the right status, without a body.
			response.sendError(fallback.value());
		}
	}

}
