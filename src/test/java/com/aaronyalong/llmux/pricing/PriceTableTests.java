package com.aaronyalong.llmux.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.aaronyalong.llmux.pricing.PricingProperties.ModelPrice;

/** Plain unit tests: no Spring. The prices here are made up for the arithmetic. */
class PriceTableTests {

	private final PriceTable prices = new PriceTable(new PricingProperties(Map.of(
			"cheap", new ModelPrice(new BigDecimal("0.10"), new BigDecimal("0.50")),
			"mid", new ModelPrice(new BigDecimal("4.00"), new BigDecimal("20.00")),
			"odd", new ModelPrice(new BigDecimal("6.00"), new BigDecimal("15.00")))));

	@Test
	void multipliesTokensByThePricePerMillion() {
		// 1000 x $4 + 300 x $20 = $10,000 per million = $0.01
		assertThat(prices.costUsd("mid", 1000, 300)).isEqualByComparingTo("0.01");
		assertThat(prices.costUsd("mid", 1_000_000, 0)).isEqualByComparingTo("4");
		assertThat(prices.costUsd("mid", 0, 1_000_000)).isEqualByComparingTo("20");
	}

	@Test
	void isExactForASingleCheapToken() {
		assertThat(prices.costUsd("cheap", 1, 0)).isEqualByComparingTo("0.0000001");
		assertThat(prices.costUsd("cheap", 12, 34)).isEqualByComparingTo("0.0000182");
	}

	@Test
	void costsNothingForNoTokens() {
		assertThat(prices.costUsd("mid", 0, 0)).isEqualByComparingTo("0");
	}

	@Test
	void alwaysHasEightDecimalPlaces() {
		assertThat(prices.costUsd("mid", 1000, 300).scale()).isEqualTo(8);
	}

	@Test
	void chargesAnUnknownModelAtTheHighestInputAndTheHighestOutputPrice() {
		// Highest input is "odd" at $6, highest output is "mid" at $20.
		BigDecimal expected = new BigDecimal("0.012"); // 1000 x 6 + 300 x 20 = 12,000 per million

		assertThat(prices.costUsd("never-heard-of-it", 1000, 300)).isEqualByComparingTo(expected);
		assertThat(prices.costUsd(null, 1000, 300)).isEqualByComparingTo(expected);
	}

}
