package com.aaronyalong.llmux.error;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.aaronyalong.llmux.budget.BudgetExceededException;
import com.aaronyalong.llmux.inflight.AtCapacityException;
import com.aaronyalong.llmux.ratelimit.RateLimitedException;
import com.aaronyalong.llmux.ratelimit.RateLimiterUnavailableException;

/**
 * Turns exceptions from any controller into RFC 9457 "problem" JSON responses.
 * The base class already does this for Spring's own errors (malformed JSON, wrong
 * method, unknown path); this class adds the provider errors, the field details
 * of validation failures, and the two security errors that SecurityProblemHandler
 * passes in from the filter chain.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

	@ExceptionHandler(ProviderException.class)
	ProblemDetail handleProviderException(ProviderException ex) {
		return problemFor(ex);
	}

	/**
	 * The problem a provider failure is reported as. Public and static because a streamed
	 * answer reports the same problem, as an event, without an exception reaching this class.
	 */
	public static ProblemDetail problemFor(ProviderException ex) {
		HttpStatus status = switch (ex.kind()) {
			case REJECTED_REQUEST -> HttpStatus.BAD_REQUEST;
			case REQUEST_TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
			case REFUSED -> HttpStatus.UNPROCESSABLE_CONTENT;
			case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
			case MISCONFIGURED -> HttpStatus.INTERNAL_SERVER_ERROR;
			case UNAVAILABLE -> HttpStatus.BAD_GATEWAY;
			case NOT_CONFIGURED, OVERLOADED -> HttpStatus.SERVICE_UNAVAILABLE;
			case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
		};
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
		problem.setProperty("code", "provider_" + ex.kind().name().toLowerCase(Locale.ROOT));
		return problem;
	}

	/** 429 from the gateway's own limit. A 429 passed on from the provider has code provider_rate_limited. */
	@ExceptionHandler(RateLimitedException.class)
	ResponseEntity<ProblemDetail> handleRateLimited(RateLimitedException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
		problem.setProperty("code", "rate_limited");
		// Whole seconds, rounded up, and at least 1: "retry after 0 seconds" would be wrong.
		long seconds = Math.max(1, (ex.retryAfter().toMillis() + 999) / 1000);
		return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
			.header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds))
			.body(problem);
	}

	/**
	 * 402, not 429: many clients retry a 429 automatically, and retrying cannot help
	 * before the month ends or the budget is raised.
	 */
	@ExceptionHandler(BudgetExceededException.class)
	ProblemDetail handleBudgetExceeded(BudgetExceededException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PAYMENT_REQUIRED, ex.getMessage());
		problem.setProperty("code", "budget_exceeded");
		problem.setProperty("budgetUsd", ex.budgetUsd());
		problem.setProperty("spentUsd", ex.spentUsd());
		return problem;
	}

	/**
	 * 503: nothing is wrong with the request, the gateway has no room for it right now.
	 * Other 503s have other codes (provider_overloaded, rate_limiter_unavailable).
	 */
	@ExceptionHandler(AtCapacityException.class)
	ResponseEntity<ProblemDetail> handleAtCapacity(AtCapacityException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
		problem.setProperty("code", "at_capacity");
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
			.header(HttpHeaders.RETRY_AFTER, String.valueOf(AtCapacityException.RETRY_AFTER_SECONDS))
			.body(problem);
	}

	@ExceptionHandler(RateLimiterUnavailableException.class)
	ProblemDetail handleRateLimiterUnavailable(RateLimiterUnavailableException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
		problem.setProperty("code", "rate_limiter_unavailable");
		return problem;
	}

	@ExceptionHandler(NotFoundException.class)
	ProblemDetail handleNotFound(NotFoundException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
		problem.setProperty("code", "not_found");
		return problem;
	}

	@ExceptionHandler(ConflictException.class)
	ProblemDetail handleConflict(ConflictException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
		problem.setProperty("code", "conflict");
		return problem;
	}

	/** 401: the gateway does not know who is calling. No key, or a key that is unknown or revoked. */
	@ExceptionHandler(AuthenticationException.class)
	ResponseEntity<ProblemDetail> handleUnauthenticated(AuthenticationException ex) {
		// One message for every cause, so a caller cannot probe which keys exist or were revoked.
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
				"Valid credentials are required. Send them as 'Authorization: Bearer <key>'.");
		problem.setProperty("code", "unauthenticated");
		// HTTP requires a 401 to say which kind of credentials the server accepts.
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
			.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
			.body(problem);
	}

	/** 403: the gateway knows who is calling, and that caller may not do this. */
	@ExceptionHandler(AccessDeniedException.class)
	ProblemDetail handleForbidden(AccessDeniedException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
				"These credentials are not allowed to use this endpoint.");
		problem.setProperty("code", "forbidden");
		return problem;
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (FieldError error : ex.getBindingResult().getFieldErrors()) {
			errors.putIfAbsent(error.getField(), error.getDefaultMessage());
		}
		ProblemDetail problem = ex.getBody();
		problem.setProperty("code", "invalid_request");
		problem.setProperty("errors", errors);
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

}
