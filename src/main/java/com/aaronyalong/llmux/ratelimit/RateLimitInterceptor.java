package com.aaronyalong.llmux.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

import com.aaronyalong.llmux.ratelimit.RateLimiter.Decision;
import com.aaronyalong.llmux.security.ApiKeyAuthentication;

/**
 * Runs before the controller for each request it is registered for. An interceptor is
 * part of Spring MVC, so it runs after the security filters (the caller is already
 * known) and an exception thrown here is turned into a response by ApiExceptionHandler
 * like any controller exception.
 */
class RateLimitInterceptor implements HandlerInterceptor {

	private final RateLimiter rateLimiter;

	RateLimitInterceptor(RateLimiter rateLimiter) {
		this.rateLimiter = rateLimiter;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		// The limit is per project, not per key: a second key must not double the allowance.
		if (authentication instanceof ApiKeyAuthentication project) {
			Decision decision = rateLimiter.tryAcquire(project.getPrincipal().getProject().getId());
			if (!decision.allowed()) {
				throw new RateLimitedException(decision.retryAfter());
			}
		}
		// true: carry on to the controller.
		return true;
	}

}
