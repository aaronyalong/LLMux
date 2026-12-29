package com.aaronyalong.llmux.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aaronyalong.llmux.pricing.PricingProperties.ModelPrice;

/**
 * Turns token counts into dollars. The result is an estimate from list prices; the
 * provider's invoice is what was really charged.
 */
public class PriceTable {

	private static final Logger log = LoggerFactory.getLogger(PriceTable.class);

	private static final BigDecimal TOKENS_PER_MTOK = BigDecimal.valueOf(1_000_000);

	/** Decimal places of a cost; matches the cost_usd column. */
	static final int SCALE = 8;

	private final PricingProperties props;

	/** For a model that has no price: the highest input and the highest output price. */
	private final ModelPrice highest;

	private final Set<String> warnedModels = ConcurrentHashMap.newKeySet();

	public PriceTable(PricingProperties props) {
		this.props = props;
		BigDecimal maxInput = props.models().values().stream().map(ModelPrice::inputPerMtok)
			.max(Comparator.naturalOrder()).orElseThrow();
		BigDecimal maxOutput = props.models().values().stream().map(ModelPrice::outputPerMtok)
			.max(Comparator.naturalOrder()).orElseThrow();
		this.highest = new ModelPrice(maxInput, maxOutput);
	}

	/**
	 * The cost of one call in US dollars. A call answered by a free provider costs
	 * nothing, whatever the model; for every other provider the model decides the price.
	 */
	public BigDecimal costUsd(String provider, String model, long inputTokens, long outputTokens) {
		// An immutable Set throws on contains(null), so the null check comes first.
		if (provider != null && props.freeProviders().contains(provider)) {
			return BigDecimal.ZERO.setScale(SCALE);
		}
		ModelPrice price = priceOf(model);
		return BigDecimal.valueOf(inputTokens).multiply(price.inputPerMtok())
			.add(BigDecimal.valueOf(outputTokens).multiply(price.outputPerMtok()))
			.divide(TOKENS_PER_MTOK, SCALE, RoundingMode.HALF_UP);
	}

	/**
	 * A model without a configured price is charged at the highest one, never at zero:
	 * over-counting stops a budget early, under-counting would let it be overrun.
	 */
	private ModelPrice priceOf(String model) {
		ModelPrice price = (model != null) ? props.models().get(model) : null;
		if (price != null) {
			return price;
		}
		if (warnedModels.add(String.valueOf(model))) {
			log.warn("No price is configured for model '{}'. Its calls are charged at the highest configured "
					+ "price (input {}, output {} dollars per million tokens). Add it under llmux.pricing.models.",
					model, highest.inputPerMtok(), highest.outputPerMtok());
		}
		return highest;
	}

}
