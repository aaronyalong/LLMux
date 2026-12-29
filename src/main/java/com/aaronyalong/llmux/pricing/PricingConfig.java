package com.aaronyalong.llmux.pricing;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PricingProperties.class)
public class PricingConfig {

	@Bean
	PriceTable priceTable(PricingProperties props) {
		return new PriceTable(props);
	}

}
