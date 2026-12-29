package com.aaronyalong.llmux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * Tests must give the same result on every machine, so they do not read a developer's
 * .env file, and they do not take settings from the variables exported in a developer's
 * shell. These tests say something on a machine that has those. On one that has neither,
 * such as CI, they pass without proving much.
 *
 * <p>No application is started. The runner loads the configuration files the way Spring
 * Boot does at startup, and nothing else.
 */
class OutsideConfigurationTests {

	private final ApplicationContextRunner configurationOnly = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer());

	@Test
	void theEnvFileIsNotReadInTests() {
		configurationOnly.run(context -> {
			assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("test");
			// Every source of settings has a name, and a file's name contains its path.
			assertThat(context.getEnvironment().getPropertySources()).extracting(PropertySource::getName)
				.isNotEmpty()
				.noneMatch(name -> name.contains(".env"));
		});
	}

	@Test
	void theClaudeKeyIsEmptyWhateverTheShellHolds() {
		configurationOnly.run(
				context -> assertThat(context.getEnvironment().getProperty("llmux.claude.api-key")).isEmpty());
	}

	@Test
	void noSettingExportedInAShellReachesTheTests() {
		// pom.xml tells Surefire which variables to leave out of this JVM's environment, by
		// exact name. This test keeps that list complete. An editor starts tests without
		// Surefire, so there the variables are all still present and the test does not apply.
		assumeTrue(Boolean.getBoolean("tests.environment.stripped"), "not started by Maven");

		assertThat(System.getenv().keySet())
			.filteredOn(name -> name.startsWith("LLMUX_") || name.startsWith("SPRING_")
					|| name.equals("SERVER_PORT") || name.equals("ANTHROPIC_API_KEY"))
			.as("variables exported in this shell that Spring would read as settings. Add each to "
					+ "<excludedEnvironmentVariables> in pom.xml")
			.isEmpty();
	}

	@Test
	void theRestOfTheMainFileIsStillReadInTests() {
		// Only the .env import is switched off. A setting that only the main file has:
		configurationOnly.run(context -> assertThat(context.getEnvironment().getProperty("llmux.providers"))
			.isEqualTo("claude,ollama"));
	}

	@Test
	void outsideTestsTheMainFileReadsTheEnvFileAndTheEnvironment() throws IOException {
		// The main file as Spring Boot splits it: two documents. No test starts the
		// application with the second one, or with the key line of the first, which the test
		// configuration replaces, so this is where they are checked.
		List<PropertySource<?>> documents = new PropertiesPropertySourceLoader().load("main",
				new ClassPathResource("application.properties"));

		assertThat(documents).hasSize(2);
		PropertySource<?> always = documents.get(0);
		assertThat(always.getProperty("llmux.claude.api-key")).hasToString("${ANTHROPIC_API_KEY:}");
		assertThat(always.getProperty("llmux.admin.token")).hasToString("${LLMUX_ADMIN_TOKEN:}");
		assertThat(always.containsProperty("spring.config.activate.on-profile")).isFalse();

		PropertySource<?> notInTests = documents.get(1);
		assertThat(notInTests.getProperty("spring.config.activate.on-profile")).hasToString("!test");
		assertThat(notInTests.getProperty("spring.config.import")).hasToString("optional:file:.env[.properties]");
	}

}
