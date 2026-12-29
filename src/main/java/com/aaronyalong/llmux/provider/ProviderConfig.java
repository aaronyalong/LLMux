package com.aaronyalong.llmux.provider;

import java.util.List;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProviderChainProperties.class)
class ProviderConfig {

	/**
	 * A parameter of type {@code List<ChatProvider>} receives every bean that implements
	 * the interface, so a new provider joins this list by being a bean. Which of them are
	 * used, and in which order, comes from the configuration.
	 */
	@Bean
	ProviderChain providerChain(List<ChatProvider> available, ProviderChainProperties props) {
		return new ProviderChain(available, props.providers(), props.retryDelays());
	}

}
