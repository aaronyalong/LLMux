package com.aaronyalong.llmux.budget;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.aaronyalong.llmux.ratelimit.RateLimitConfig;
import com.aaronyalong.llmux.usage.UsageRecordRepository;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BudgetProperties.class)
public class BudgetConfig {

	/** Runs after the rate limit: the cheap check in Redis first, the database query second. */
	public static final int INTERCEPTOR_ORDER = RateLimitConfig.INTERCEPTOR_ORDER + 1;

	@Bean
	BudgetService budgetService(UsageRecordRepository usageRecords, BudgetProperties props, Clock clock) {
		return new BudgetService(usageRecords, props, clock);
	}

	@Bean
	WebMvcConfigurer budgetWebMvcConfigurer(BudgetService budgets) {
		return new WebMvcConfigurer() {
			@Override
			public void addInterceptors(InterceptorRegistry registry) {
				registry.addInterceptor(new BudgetInterceptor(budgets))
					.addPathPatterns("/v1/**")
					.order(INTERCEPTOR_ORDER);
			}
		};
	}

}
