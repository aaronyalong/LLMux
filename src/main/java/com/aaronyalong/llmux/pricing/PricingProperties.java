package com.aaronyalong.llmux.pricing;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The price table under {@code llmux.pricing}. A {@code Map} property is written as
 * {@code llmux.pricing.models.<model id>.<field>=<value>}.
 *
 * @param models price per model id, as the provider reports the model in its response
 */
@ConfigurationProperties("llmux.pricing")
@Validated
public record PricingProperties(@NotEmpty Map<String, @Valid ModelPrice> models) {

	/**
	 * US dollars per million tokens. BigDecimal, not double: money must not pick up
	 * binary rounding errors.
	 */
	public record ModelPrice(@NotNull @PositiveOrZero BigDecimal inputPerMtok,
			@NotNull @PositiveOrZero BigDecimal outputPerMtok) {
	}

}
