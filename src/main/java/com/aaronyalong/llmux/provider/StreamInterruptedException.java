package com.aaronyalong.llmux.provider;

import com.aaronyalong.llmux.error.ProviderException;

/**
 * An answer that had started to reach the caller and did not finish, either because the
 * provider failed partway or because the caller stopped listening. No other provider is
 * tried at that point: the caller already holds part of an answer.
 *
 * <p>The token counts are the last ones the provider reported before the stream was cut:
 * the output count is a lower bound of what was really generated.
 */
public class StreamInterruptedException extends RuntimeException {

	private final String provider;

	private final String model;

	private final long inputTokens;

	private final long outputTokens;

	private final ProviderException failure;

	/**
	 * @param failure what the provider reported, or null when the caller stopped listening
	 * @param cause the provider's failure, or what went wrong while telling the caller
	 */
	public StreamInterruptedException(String provider, String model, long inputTokens, long outputTokens,
			ProviderException failure, Throwable cause) {
		super("The answer from " + provider + " was cut short.", cause);
		this.provider = provider;
		this.model = model;
		this.inputTokens = inputTokens;
		this.outputTokens = outputTokens;
		this.failure = failure;
	}

	public String provider() {
		return provider;
	}

	public String model() {
		return model;
	}

	public long inputTokens() {
		return inputTokens;
	}

	public long outputTokens() {
		return outputTokens;
	}

	/** The provider's failure, or null when it was the caller who stopped listening. */
	public ProviderException failure() {
		return failure;
	}

}
