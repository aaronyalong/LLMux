package com.aaronyalong.llmux.ratelimit;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code llmux.rate-limit}.
 *
 * @param burst how many requests a project may make at once (the size of its bucket)
 * @param requestsPerMinute the steady rate at which the bucket refills
 * @param onRedisFailure what to do with a request when Redis cannot be reached
 */
@ConfigurationProperties("llmux.rate-limit")
@Validated
public record RateLimitProperties(@DefaultValue("10") @Positive int burst,
		@DefaultValue("30") @Positive int requestsPerMinute,
		@DefaultValue("allow") @NotNull OnRedisFailure onRedisFailure) {

	public enum OnRedisFailure {

		/** Let the request through. Callers keep working; the monthly budget still caps spending. */
		ALLOW,

		/** Refuse the request with 503. Nothing gets past the limit, and a Redis outage stops all chat calls. */
		DENY

	}

	/** Milliseconds to refill one token, for example 2000 at 30 requests per minute. */
	double refillMillisPerToken() {
		return 60_000.0 / requestsPerMinute;
	}

}
