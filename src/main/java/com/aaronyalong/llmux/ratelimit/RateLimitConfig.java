package com.aaronyalong.llmux.ratelimit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Wires the rate limiter. {@code StringRedisTemplate} is created by Spring Boot from the
 * {@code spring.data.redis.*} settings; it connects on first use, so the application
 * starts even when Redis is down.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

	/** Interceptors with a lower order run first. */
	public static final int INTERCEPTOR_ORDER = 1;

	@Bean
	RateLimiter rateLimiter(StringRedisTemplate redis, RateLimitProperties props) {
		return new RateLimiter(redis, props);
	}

	/** A {@code WebMvcConfigurer} bean is how an application adds to Spring MVC's setup. */
	@Bean
	WebMvcConfigurer rateLimitWebMvcConfigurer(RateLimiter rateLimiter) {
		return new WebMvcConfigurer() {
			@Override
			public void addInterceptors(InterceptorRegistry registry) {
				registry.addInterceptor(new RateLimitInterceptor(rateLimiter))
					.addPathPatterns("/v1/**")
					.order(INTERCEPTOR_ORDER);
			}
		};
	}

}
