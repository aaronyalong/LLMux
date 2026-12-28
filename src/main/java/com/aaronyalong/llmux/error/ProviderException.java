package com.aaronyalong.llmux.error;

/**
 * A call to an LLM provider failed. {@link Kind} says what went wrong in provider-neutral
 * terms; {@link ApiExceptionHandler} decides which HTTP status the caller gets.
 * The message is shown to the caller, so it must not contain secrets.
 */
public class ProviderException extends RuntimeException {

	public enum Kind {

		/** The gateway has no credentials for the provider. */
		NOT_CONFIGURED,

		/** The provider rejected the gateway's credentials, account or model. */
		MISCONFIGURED,

		/** The provider rejected the content of the request. */
		REJECTED_REQUEST,

		/** The request is larger than the provider accepts. */
		REQUEST_TOO_LARGE,

		/** The provider answered, but declined to produce a reply. */
		REFUSED,

		RATE_LIMITED,

		OVERLOADED,

		TIMEOUT,

		/** The provider failed, could not be reached, or sent something unreadable. */
		UNAVAILABLE

	}

	private final Kind kind;

	public ProviderException(Kind kind, String message) {
		this(kind, message, null);
	}

	public ProviderException(Kind kind, String message, Throwable cause) {
		super(message, cause);
		this.kind = kind;
	}

	public Kind kind() {
		return kind;
	}

}
