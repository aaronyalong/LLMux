package com.aaronyalong.llmux.ratelimit;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import com.aaronyalong.llmux.project.Project;
import com.aaronyalong.llmux.ratelimit.RateLimitProperties.OnRedisFailure;

/**
 * Decides whether a project may make one more request right now. The state (how many
 * tokens each project has left) lives in Redis, not in this object, so the limit holds
 * across restarts and across several gateway instances.
 */
public class RateLimiter {

	private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

	/** At most one error line per this many milliseconds while Redis is down. */
	private static final long LOG_INTERVAL_MS = 60_000;

	@SuppressWarnings("rawtypes")
	private static final RedisScript<List> TOKEN_BUCKET = RedisScript.of(new ClassPathResource("redis/token_bucket.lua"),
			List.class);

	private final StringRedisTemplate redis;

	private final RateLimitProperties props;

	private final AtomicLong lastFailureLogged = new AtomicLong();

	public RateLimiter(StringRedisTemplate redis, RateLimitProperties props) {
		this.redis = redis;
		this.props = props;
	}

	/** The project's own limits where it has them, the defaults otherwise. */
	public Limits limitsFor(Project project) {
		return new Limits((project.getRateLimitBurst() != null) ? project.getRateLimitBurst() : props.burst(),
				(project.getRateLimitRequestsPerMinute() != null) ? project.getRateLimitRequestsPerMinute()
						: props.requestsPerMinute());
	}

	/**
	 * Takes one token from the project's bucket if there is one.
	 * @throws RateLimiterUnavailableException when Redis cannot be reached and the policy is DENY
	 */
	public Decision tryAcquire(Project project) {
		return tryAcquire(project.getId(), limitsFor(project));
	}

	/** With the default limits. */
	Decision tryAcquire(long projectId) {
		return tryAcquire(projectId, new Limits(props.burst(), props.requestsPerMinute()));
	}

	private Decision tryAcquire(long projectId, Limits limits) {
		List<?> result;
		try {
			// The limits travel with every call, so a changed limit applies to the next request.
			result = redis.execute(TOKEN_BUCKET, List.of(bucketKey(projectId)), String.valueOf(limits.burst()),
					String.valueOf(60_000.0 / limits.requestsPerMinute()));
		}
		catch (RuntimeException ex) {
			return onRedisFailure(ex);
		}
		boolean allowed = ((Number) result.get(0)).longValue() == 1;
		Duration retryAfter = Duration.ofMillis(((Number) result.get(1)).longValue());
		return new Decision(allowed, retryAfter);
	}

	static String bucketKey(long projectId) {
		return "llmux:ratelimit:project:" + projectId;
	}

	private Decision onRedisFailure(RuntimeException ex) {
		boolean allow = props.onRedisFailure() == OnRedisFailure.ALLOW;
		long now = System.currentTimeMillis();
		long last = lastFailureLogged.get();
		if (now - last >= LOG_INTERVAL_MS && lastFailureLogged.compareAndSet(last, now)) {
			log.error("Redis could not be reached, so rate limits are not being checked. Requests are {}.",
					allow ? "let through" : "refused", ex);
		}
		if (allow) {
			return new Decision(true, Duration.ZERO);
		}
		throw new RateLimiterUnavailableException(ex);
	}

	/**
	 * @param burst how many requests at once
	 * @param requestsPerMinute the steady refill rate
	 */
	public record Limits(int burst, int requestsPerMinute) {
	}

	/**
	 * @param allowed whether the request may go ahead
	 * @param retryAfter when refused, how long until the next token is available
	 */
	public record Decision(boolean allowed, Duration retryAfter) {
	}

}
