package com.aaronyalong.llmux.inflight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The setting by itself. The runner starts a Spring context with this one configuration
 * class in it: no web server, no database.
 */
class CallsInFlightPropertiesTests {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(CallsInFlightConfig.class);

	@Test
	void withoutTheSettingTheCapIs500() {
		runner.run(context -> assertThat(context.getBean(CallsInFlight.class).max()).isEqualTo(500));
	}

	@Test
	void theSettingIsTheCap() {
		runner.withPropertyValues("llmux.calls-in-flight.max=7")
			.run(context -> assertThat(context.getBean(CallsInFlight.class).max()).isEqualTo(7));
	}

	/** A cap of 0 would refuse every call, and a typing mistake should not do that quietly. */
	@ParameterizedTest
	@ValueSource(strings = { "0", "-1" })
	void theApplicationDoesNotStartWithACapThatIsNotPositive(String max) {
		runner.withPropertyValues("llmux.calls-in-flight.max=" + max)
			.run(context -> assertThat(context).hasFailed()
				.getFailure()
				.rootCause()
				.hasMessageContaining("llmux.calls-in-flight")
				.hasMessageContaining("must be greater than 0"));
	}

	/**
	 * For a gateway that is configured through its environment, as in a container. Spring
	 * matches a variable to a property by its name alone, so this is where a wrong name
	 * would show. pom.xml keeps a variable of this name in a shell away from the tests.
	 */
	@Test
	void theEnvironmentVariableSetsTheCap() {
		runner
			.withInitializer(context -> context.getEnvironment()
				.getPropertySources()
				.addFirst(new SystemEnvironmentPropertySource("test-systemEnvironment",
						Map.of("LLMUX_CALLS_IN_FLIGHT_MAX", "9"))))
			.run(context -> assertThat(context.getBean(CallsInFlight.class).max()).isEqualTo(9));
	}

}
