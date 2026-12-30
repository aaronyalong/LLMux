package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.pricing.PriceTable;

/**
 * Records answered calls: prices them and hands them to {@link UsageWriter}, which saves
 * the usage row and the project's running total in one transaction. The transaction is
 * there and not here so that this class can catch what goes wrong with it.
 */
@Service
public class UsageRecorder {

	private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

	private final UsageWriter writer;

	private final PriceTable prices;

	private final Clock clock;

	UsageRecorder(UsageWriter writer, PriceTable prices, Clock clock) {
		this.writer = writer;
		this.prices = prices;
		this.clock = clock;
	}

	/**
	 * Saves one answered call. This never throws: by the time it runs the provider has
	 * answered and the tokens are spent, so a database problem must not cost the caller
	 * the reply. The numbers go to the error log instead, where they can be recovered.
	 * Such a call is missing from the usage log and from the project's total for the
	 * month, and so from its budget.
	 *
	 * @param apiKey the key the caller authenticated with; its project is the one charged
	 * @param provider the provider that answered
	 * @param duration how long the caller waited for the providers
	 */
	public void record(ApiKey apiKey, String provider, String model, long inputTokens, long outputTokens,
			Duration duration) {
		save(apiKey, provider, model, inputTokens, outputTokens, duration, false);
	}

	/**
	 * Saves a streamed answer that was cut short, with the token counts the provider had
	 * reported up to then. The provider produced more than that, so the row under-counts;
	 * it is marked so that it can be told apart. Like {@link #record}, this never throws.
	 */
	public void recordInterrupted(ApiKey apiKey, String provider, String model, long inputTokens,
			long outputTokensSeen, Duration duration) {
		save(apiKey, provider, model, inputTokens, outputTokensSeen, duration, true);
	}

	private void save(ApiKey apiKey, String provider, String model, long inputTokens, long outputTokens,
			Duration duration, boolean interrupted) {
		long durationMs = duration.toMillis();
		BigDecimal costUsd = prices.costUsd(provider, model, inputTokens, outputTokens);
		try {
			writer.write(new UsageRecord(apiKey, provider, model, inputTokens, outputTokens, costUsd, durationMs,
					interrupted, clock.instant()));
		}
		catch (RuntimeException ex) {
			log.error("Usage not saved: api_key_id={} provider={} model={} input_tokens={} output_tokens={} "
					+ "cost_usd={} duration_ms={} interrupted={}", apiKey.getId(), provider, model, inputTokens,
					outputTokens, costUsd.toPlainString(), durationMs, interrupted, ex);
		}
	}

}
