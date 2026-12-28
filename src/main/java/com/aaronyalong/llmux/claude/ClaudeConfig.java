package com.aaronyalong.llmux.claude;

import java.net.http.HttpClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the {@link ClaudeClient} bean. The HTTP engine underneath {@link RestClient} is
 * the JDK's own {@link HttpClient}, so there is nothing extra on the classpath.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClaudeProperties.class)
class ClaudeConfig {

	@Bean
	ClaudeClient claudeClient(ClaudeProperties props) {
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(props.connectTimeout()).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(props.readTimeout());
		return new ClaudeClient(RestClient.builder().requestFactory(requestFactory), props);
	}

}
