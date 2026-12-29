package com.aaronyalong.llmux;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/**
 * Gives a test a throwaway Redis in Docker, the same way TestcontainersConfiguration
 * gives it a PostgreSQL. It is a separate class so that tests of the database layer
 * alone do not start a Redis they never use.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisTestcontainersConfiguration {

	/** Keep the version in step with compose.yaml. */
	public static final String IMAGE = "redis:8";

	/** There is no Redis-specific container class, so the name tells Spring what this is. */
	@Bean
	@ServiceConnection(name = "redis")
	GenericContainer<?> redisContainer() {
		return new GenericContainer<>(IMAGE).withExposedPorts(6379);
	}

}
