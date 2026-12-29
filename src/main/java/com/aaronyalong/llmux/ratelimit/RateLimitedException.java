package com.aaronyalong.llmux.ratelimit;

import java.time.Duration;

/** The project has used up its burst and must wait for the bucket to refill. */
public class RateLimitedException extends RuntimeException {

	private final transient Duration retryAfter;

	public RateLimitedException(Duration retryAfter) {
		super("Too many requests for this project. Try again shortly.");
		this.retryAfter = retryAfter;
	}

	public Duration retryAfter() {
		return retryAfter;
	}

}
