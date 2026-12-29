package com.aaronyalong.llmux.usage;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.aaronyalong.llmux.apikey.ApiKey;

/**
 * Writes the usage log. There is no {@code @Transactional} here: a single
 * {@code save} already runs in a transaction of its own inside the repository.
 */
@Service
public class UsageRecorder {

	private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

	private final UsageRecordRepository usageRecords;

	UsageRecorder(UsageRecordRepository usageRecords) {
		this.usageRecords = usageRecords;
	}

	/**
	 * Saves one answered call. This never throws: by the time it runs the provider has
	 * answered and the tokens are spent, so a database problem must not cost the caller
	 * the reply. The numbers go to the error log instead, where they can be recovered.
	 *
	 * @param apiKey the key the caller authenticated with; its project is the one charged
	 * @param duration how long the provider took to answer
	 */
	public void record(ApiKey apiKey, String provider, String model, long inputTokens, long outputTokens,
			Duration duration) {
		long durationMs = duration.toMillis();
		try {
			usageRecords.save(new UsageRecord(apiKey, provider, model, inputTokens, outputTokens, durationMs));
		}
		catch (RuntimeException ex) {
			log.error("Usage not saved: api_key_id={} provider={} model={} input_tokens={} output_tokens={} duration_ms={}",
					apiKey.getId(), provider, model, inputTokens, outputTokens, durationMs, ex);
		}
	}

}
