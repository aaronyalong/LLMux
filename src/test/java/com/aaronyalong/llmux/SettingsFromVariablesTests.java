package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import com.aaronyalong.llmux.budget.BudgetProperties;
import com.aaronyalong.llmux.inflight.CallsInFlightProperties;
import com.aaronyalong.llmux.ratelimit.RateLimitProperties;
import com.aaronyalong.llmux.ratelimit.RateLimitProperties.OnRedisFailure;

/**
 * The settings that the README and .env.example say a variable can change. A variable
 * reaches the gateway in two ways, and they work differently:
 *
 * <ul>
 * <li>As a line in the .env file, which Spring reads like any properties file. There the
 * name is just a name, and it takes effect only because application.properties refers to
 * it: {@code llmux.rate-limit.burst=${LLMUX_RATE_LIMIT_BURST:10}}.</li>
 * <li>As a real environment variable, which is what a container gets from compose.yaml.
 * Spring matches those to properties by their names.</li>
 * </ul>
 *
 * <p>No application is started. The runner loads the configuration files the way Spring
 * Boot does at startup, and the settings are read from that with Spring Boot's own binder.
 */
class SettingsFromVariablesTests {

	private static final Map<String, Object> VARIABLES = Map.of("LLMUX_RATE_LIMIT_BURST", "3",
			"LLMUX_RATE_LIMIT_REQUESTS_PER_MINUTE", "7", "LLMUX_RATE_LIMIT_ON_REDIS_FAILURE", "deny",
			"LLMUX_BUDGET_DEFAULT_MONTHLY_USD", "2.50", "LLMUX_CALLS_IN_FLIGHT_MAX", "9");

	private final ApplicationContextRunner configurationOnly = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer());

	private static RateLimitProperties rateLimit(Environment environment) {
		return Binder.get(environment).bind("llmux.rate-limit", RateLimitProperties.class).get();
	}

	private static BudgetProperties budget(Environment environment) {
		return Binder.get(environment).bind("llmux.budget", BudgetProperties.class).get();
	}

	private static CallsInFlightProperties callsInFlight(Environment environment) {
		return Binder.get(environment).bind("llmux.calls-in-flight", CallsInFlightProperties.class).get();
	}

	private static void assertTheVariablesTookEffect(Environment environment) {
		assertThat(rateLimit(environment)).isEqualTo(new RateLimitProperties(3, 7, OnRedisFailure.DENY));
		assertThat(budget(environment).defaultMonthlyUsd()).isEqualByComparingTo("2.50");
		assertThat(callsInFlight(environment)).isEqualTo(new CallsInFlightProperties(9));
	}

	@Test
	void withoutTheVariablesTheDefaultsApply() {
		configurationOnly.run(context -> {
			assertThat(rateLimit(context.getEnvironment()))
				.isEqualTo(new RateLimitProperties(10, 30, OnRedisFailure.ALLOW));
			assertThat(budget(context.getEnvironment()).defaultMonthlyUsd()).isEqualByComparingTo("5.00");
			assertThat(callsInFlight(context.getEnvironment())).isEqualTo(new CallsInFlightProperties(500));
		});
	}

	@Test
	void aLineInTheEnvFileSetsEachOfThem() {
		// A plain source of properties, as the .env file is: names are taken as they are.
		configurationOnly
			.withInitializer(context -> context.getEnvironment()
				.getPropertySources()
				.addLast(new MapPropertySource("stands-in-for-the-env-file", VARIABLES)))
			.run(context -> assertTheVariablesTookEffect(context.getEnvironment()));
	}

	@Test
	void anEnvironmentVariableSetsEachOfThem() {
		configurationOnly
			.withInitializer(context -> context.getEnvironment()
				.getPropertySources()
				.addFirst(new SystemEnvironmentPropertySource("test-systemEnvironment", VARIABLES)))
			.run(context -> assertTheVariablesTookEffect(context.getEnvironment()));
	}

}
