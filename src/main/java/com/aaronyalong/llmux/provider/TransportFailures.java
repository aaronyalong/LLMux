package com.aaronyalong.llmux.provider;

import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;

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
