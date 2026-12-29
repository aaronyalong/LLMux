package com.aaronyalong.llmux;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Gives a test a throwaway PostgreSQL in Docker. Import it with
 * {@code @Import(TestcontainersConfiguration.class)}. Spring starts the container with
 * the test context, and {@code @ServiceConnection} replaces the datasource URL, user
 * and password with the container's, so no connection settings are needed in tests.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	/** Keep the version in step with compose.yaml. */
	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer("postgres:18");
	}

}
