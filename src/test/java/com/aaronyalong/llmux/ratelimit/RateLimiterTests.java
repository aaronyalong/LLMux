package com.aaronyalong.llmux.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import com.aaronyalong.llmux.RedisTestcontainersConfiguration;
import com.aaronyalong.llmux.ratelimit.RateLimitProperties.OnRedisFailure;
import com.aaronyalong.llmux.ratelimit.RateLimiter.Decision;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;

/**
 * The limiter against a real Redis, because the logic is a Lua script that only Redis
 * can run. There is no Spring context: the container and the Redis client are created
 * by hand, which shows what Spring Boot otherwise sets up from the properties.
 */
class RateLimiterTests {

	private static final GenericContainer<?> REDIS = new GenericContainer<>(RedisTestcontainersConfiguration.IMAGE)
		.withExposedPorts(6379);

	private static final List<LettuceConnectionFactory> FACTORIES = new ArrayList<>();

	/** A different project for every test, so that tests do not share a bucket. */
	private static final AtomicLong NEXT_PROJECT = new AtomicLong(1);

	private static StringRedisTemplate redis;

	@BeforeAll
	static void startRedis() {
		REDIS.start();
		redis = templateFor(REDIS.getHost(), REDIS.getMappedPort(6379));
	}

	@AfterAll
	static void stopRedis() {
		FACTORIES.forEach(LettuceConnectionFactory::destroy);
		REDIS.stop();
	}

	private static StringRedisTemplate templateFor(String host, int port) {
		Duration timeout = Duration.ofMillis(250);
		LettuceClientConfiguration client = LettuceClientConfiguration.builder()
			.commandTimeout(timeout)
			.clientOptions(ClientOptions.builder()
				.socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
				.build())
			.build();
		LettuceConnectionFactory factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port),
				client);
		factory.afterPropertiesSet();
		FACTORIES.add(factory);
		return new StringRedisTemplate(factory);
	}

	private static RateLimiter limiter(int burst, int requestsPerMinute) {
		return new RateLimiter(redis, new RateLimitProperties(burst, requestsPerMinute, OnRedisFailure.ALLOW));
	}

	private static long newProject() {
		return NEXT_PROJECT.getAndIncrement();
	}

	@Test
	void allowsTheBurstAndThenRefuses() {
		RateLimiter limiter = limiter(10, 30);
		long project = newProject();

		for (int i = 0; i < 10; i++) {
			assertThat(limiter.tryAcquire(project).allowed()).as("request %d", i + 1).isTrue();
		}
		Decision eleventh = limiter.tryAcquire(project);

		assertThat(eleventh.allowed()).isFalse();
		// At 30 per minute one token takes 2 seconds; a little has already refilled.
		assertThat(eleventh.retryAfter()).isBetween(Duration.ofMillis(1000), Duration.ofMillis(2000));
	}

	@Test
	void anAllowedRequestHasNothingToWaitFor() {
		assertThat(limiter(10, 30).tryAcquire(newProject())).isEqualTo(new Decision(true, Duration.ZERO));
	}

	@Test
	void refillsAtTheConfiguredRate() throws Exception {
		// 600 per minute: one token every 100 ms.
		RateLimiter limiter = limiter(2, 600);
		long project = newProject();
		limiter.tryAcquire(project);
		limiter.tryAcquire(project);
		assertThat(limiter.tryAcquire(project).allowed()).isFalse();

		Thread.sleep(150);

		// One token came back, not two.
		assertThat(limiter.tryAcquire(project).allowed()).isTrue();
		assertThat(limiter.tryAcquire(project).allowed()).isFalse();
	}

	@Test
	void neverHoldsMoreThanTheBurst() throws Exception {
		RateLimiter limiter = limiter(2, 600);
		long project = newProject();
		limiter.tryAcquire(project);

		// Long enough to refill five tokens if there were no cap.
		Thread.sleep(500);

		assertThat(limiter.tryAcquire(project).allowed()).isTrue();
		assertThat(limiter.tryAcquire(project).allowed()).isTrue();
		assertThat(limiter.tryAcquire(project).allowed()).isFalse();
	}

	@Test
	void eachProjectHasItsOwnBucket() {
		RateLimiter limiter = limiter(1, 1);
		long alfred = newProject();
		long logbook = newProject();

		assertThat(limiter.tryAcquire(alfred).allowed()).isTrue();
		assertThat(limiter.tryAcquire(alfred).allowed()).isFalse();
		assertThat(limiter.tryAcquire(logbook).allowed()).isTrue();
	}

	@Test
	void simultaneousRequestsCannotTakeMoreThanTheBurst() throws Exception {
		// One token per minute, so nothing refills while the test runs.
		RateLimiter limiter = limiter(10, 1);
		long project = newProject();
		Callable<Boolean> request = () -> limiter.tryAcquire(project).allowed();

		long allowed = 0;
		try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
			List<Future<Boolean>> results = new ArrayList<>();
			for (int i = 0; i < 100; i++) {
				results.add(pool.submit(request));
			}
			for (Future<Boolean> result : results) {
				if (result.get()) {
					allowed++;
				}
			}
		}

		assertThat(allowed).isEqualTo(10);
	}

	@Test
	void aBucketIsForgottenOnceItWouldBeFullAgain() {
		RateLimiter limiter = limiter(10, 30);
		long project = newProject();

		limiter.tryAcquire(project);

		// 10 tokens at 2 seconds each: full again after 20 seconds.
		Long ttlMillis = redis.getExpire(RateLimiter.bucketKey(project), java.util.concurrent.TimeUnit.MILLISECONDS);
		assertThat(ttlMillis).isBetween(15_000L, 20_000L);
	}

	// Redis down: nothing listens on port 1.

	@Test
	void letsRequestsThroughWhenRedisIsDownAndThePolicyIsAllow() {
		RateLimiter limiter = new RateLimiter(templateFor("127.0.0.1", 1),
				new RateLimitProperties(10, 30, OnRedisFailure.ALLOW));

		assertThat(limiter.tryAcquire(newProject())).isEqualTo(new Decision(true, Duration.ZERO));
	}

	@Test
	void refusesRequestsWhenRedisIsDownAndThePolicyIsDeny() {
		RateLimiter limiter = new RateLimiter(templateFor("127.0.0.1", 1),
				new RateLimitProperties(10, 30, OnRedisFailure.DENY));

		assertThatExceptionOfType(RateLimiterUnavailableException.class)
			.isThrownBy(() -> limiter.tryAcquire(newProject()));
	}

}
