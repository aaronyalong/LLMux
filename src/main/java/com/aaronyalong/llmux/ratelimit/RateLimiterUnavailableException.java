package com.aaronyalong.llmux.ratelimit;

/** Redis could not be reached and the gateway is configured to refuse requests in that case. */
public class RateLimiterUnavailableException extends RuntimeException {

	public RateLimiterUnavailableException(Throwable cause) {
		super("The rate limiter is unavailable. Try again later.", cause);
	}

}
