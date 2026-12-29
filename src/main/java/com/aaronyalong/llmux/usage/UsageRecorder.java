package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.aaronyalong.llmux.apikey.ApiKey;
import com.aaronyalong.llmux.pricing.PriceTable;

/**
 * Writes the usage log. There is no {@code @Transactional} here: a single
 * {@code save} already runs in a transaction of its own inside the repository.
 */
@Service
public class UsageRecorder {

	private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

	private final UsageRecordRepository usageRecords;

	private final PriceTable prices;

	UsageRecorder(UsageRecordRepository usageRecords, PriceTable prices) {
		this.usageRecords = usageRecords;
		this.prices = prices;
	}

	/**
	 * Saves one answered call. This never throws: by the time it runs the provider has
	 * answered and the tokens are spent, so a database problem must not cost the caller
	 * the reply. The numbers go to the error log instead, where they can be recovered.
	 * Such a call is missing from the usage log, and so from the project's budget.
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
			usageRecords.save(new UsageRecord(apiKey, provider, model, inputTokens, outputTokens, costUsd, durationMs,
					interrupted));
		}
		catch (RuntimeException ex) {
			log.error("Usage not saved: api_key_id={} provider={} model={} input_tokens={} output_tokens={} "
					+ "cost_usd={} duration_ms={} interrupted={}", apiKey.getId(), provider, model, inputTokens,
					outputTokens, costUsd.toPlainString(), durationMs, interrupted, ex);
		}
	}

}
