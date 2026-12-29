package com.aaronyalong.llmux.security;

import jakarta.servlet.DispatcherType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.aaronyalong.llmux.apikey.ApiKeyService;

/**
 * The security rules of the whole gateway, in one place. A {@code SecurityFilterChain}
 * bean is an ordered list of servlet filters that every request passes through before
 * it can reach a controller. Defining one replaces Spring Boot's default, which would
 * put a login form and a generated password in front of everything.
 *
 * <p>{@code @EnableWebSecurity} makes this class bring Spring Security's own setup with
 * it (the {@code HttpSecurity} builder used below). The full application would get that
 * from auto-configuration anyway, but a {@code @WebMvcTest} slice does not, and with the
 * annotation a test only has to import this one class.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfig {

	private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

	/**
	 * {@code @Value} injects one setting directly; the part after the colon is the
	 * default, here empty. For a single value this is lighter than a
	 * {@code @ConfigurationProperties} class.
	 */
	@Bean
	AdminToken adminToken(@Value("${llmux.admin.token:}") String configured) {
		AdminToken adminToken = new AdminToken(configured);
		if (!adminToken.isEnabled()) {
			log.warn("LLMUX_ADMIN_TOKEN is not set: the admin endpoints are disabled.");
		}
		return adminToken;
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, AdminToken adminToken, ApiKeyService apiKeys,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) throws Exception {
		SecurityProblemHandler problems = new SecurityProblemHandler(resolver);

		http
			// Callers are programs sending a key in a header. There are no cookies, so there is
			// no session to keep and no cross-site request forgery to defend against.
			.csrf(AbstractHttpConfigurer::disable)
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			// Authentication: find out who is calling. Placed where Spring's own login filters go.
			.addFilterBefore(new BearerAuthenticationFilter(adminToken, apiKeys),
					UsernamePasswordAuthenticationFilter.class)
			// Authorization: decide what that caller may do. The first matching rule wins.
			.authorizeHttpRequests(rules -> rules
				// When a request fails, the server re-dispatches it to /error to render the
				// answer. That internal step must not be blocked, or a 500 would turn into a 401.
				.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
				.requestMatchers("/ping").permitAll()
				.requestMatchers("/v1/**").hasRole("PROJECT")
				// Always required. With no admin token configured nobody can have this role.
				.requestMatchers("/admin/**").hasRole("ADMIN")
				// Anything not listed above is closed, including paths added later by mistake.
				.anyRequest().denyAll())
			// What to answer when a rule says no: 401 for an anonymous caller, 403 for a known one.
			.exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems));
		return http.build();
	}

}
