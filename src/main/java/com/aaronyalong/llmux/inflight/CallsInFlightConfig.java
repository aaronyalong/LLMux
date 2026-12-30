package com.aaronyalong.llmux.inflight;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.aaronyalong.llmux.ratelimit.RateLimitConfig;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CallsInFlightProperties.class)
public class CallsInFlightConfig {

	/**
	 * Before the rate limit and the budget. The key has been checked by then, because the
	 * security filters run before every interceptor. So a caller without a key is still told
	 * 401, and a call refused for lack of a slot costs neither a Redis call nor a database
	 * read, and does not use up one of its project's requests.
	 */
	public static final int INTERCEPTOR_ORDER = RateLimitConfig.INTERCEPTOR_ORDER - 1;

	/**
	 * The name of the request attribute that holds the request's {@link CallsInFlight.Slot}.
	 * Written out, because a value used in an annotation must be a constant.
	 */
	public static final String SLOT_ATTRIBUTE = "com.aaronyalong.llmux.inflight.slot";

	@Bean
	CallsInFlight callsInFlight(CallsInFlightProperties props) {
		return new CallsInFlight(props.max());
	}

	@Bean
	WebMvcConfigurer callsInFlightWebMvcConfigurer(CallsInFlight callsInFlight) {
		return new WebMvcConfigurer() {
			@Override
			public void addInterceptors(InterceptorRegistry registry) {
				registry.addInterceptor(new CallsInFlightInterceptor(callsInFlight))
					.addPathPatterns("/v1/**")
					.order(INTERCEPTOR_ORDER);
			}
		};
	}

}
