package com.aaronyalong.llmux;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The application's clock. Code that needs the time asks this bean for it instead of
 * calling {@code Instant.now()}, so that a test can hand it a clock that stands still at
 * a chosen moment, such as the last instant of a month.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
