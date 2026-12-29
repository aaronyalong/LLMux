package com.aaronyalong.llmux.provider;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import org.springframework.web.client.ResourceAccessException;

import com.aaronyalong.llmux.error.ProviderException.Kind;

/**
 * Sorts the failures where a provider sent no HTTP response at all. The difference
 * matters to {@link ProviderChain}: a request that never reached the provider is safe to
 * send again or to send elsewhere, a request the provider was still working on is not.
 */
public final class TransportFailures {

	private TransportFailures() {
	}

	/**
	 * As {@link #kindOf(ResourceAccessException)}, for a call whose answer is read as a
	 * stream. The HTTP client's read timeout limits the whole answer, not the wait for its
	 * first byte. When it runs out while the body is still arriving, the client closes the
	 * connection and reading fails with a plain "closed" error that does not say why. The
	 * clock does: a failure at or after the limit is that limit.
	 * @param elapsed how long ago the call was started
	 * @param readTimeout the limit the HTTP client was given
	 */
	public static Kind kindOf(ResourceAccessException failure, Duration elapsed, Duration readTimeout) {
		for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
			// The connection never opened, however long that took.
			if (cause instanceof HttpConnectTimeoutException) {
				return Kind.UNAVAILABLE;
			}
		}
		return (elapsed.compareTo(readTimeout) >= 0) ? Kind.TIMEOUT : kindOf(failure);
	}

	/**
	 * Hangs up on a provider whose answer will not be read to its end: the caller has
	 * gone, or the answer has failed. Without this the HTTP client would read the rest of
	 * the answer before closing, so that it can use the connection again, and the provider
	 * would go on producing an answer nobody reads, at full price. Closing the body
	 * directly closes the connection, which is what tells the provider to stop.
	 * @param body the response body, as the HTTP client handed it over
	 */
	public static void hangUp(InputStream body) {
		try {
			body.close();
		}
		catch (IOException alreadyBroken) {
			// The connection is gone either way.
		}
	}

	/**
	 * @return {@link Kind#TIMEOUT} when the request was sent and the answer did not come in
	 * time; {@link Kind#UNAVAILABLE} when no connection could be made, including when
	 * connecting took too long
	 */
	public static Kind kindOf(ResourceAccessException failure) {
		for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
			// Checked first: HttpConnectTimeoutException is a subclass of HttpTimeoutException.
			if (cause instanceof HttpConnectTimeoutException) {
				return Kind.UNAVAILABLE;
			}
			if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
				return Kind.TIMEOUT;
			}
		}
		return Kind.UNAVAILABLE;
	}

}
