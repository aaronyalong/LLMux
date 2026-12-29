package com.aaronyalong.llmux.ollama;

import java.net.http.HttpClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the {@link OllamaClient} bean, in the same way as the Claude one: a
 * {@link RestClient} on the JDK's own {@link HttpClient}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OllamaProperties.class)
class OllamaConfig {

	@Bean
	OllamaClient ollamaClient(OllamaProperties props) {
		HttpClient httpClient = HttpClient.newBuilder()
			// Over an unencrypted connection the JDK client would otherwise ask the server
			// to switch to HTTP/2 with every new connection. A local Ollama has no use for that.
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(props.connectTimeout())
			.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(props.readTimeout());
		return new OllamaClient(RestClient.builder().requestFactory(requestFactory), props);
	}

}
