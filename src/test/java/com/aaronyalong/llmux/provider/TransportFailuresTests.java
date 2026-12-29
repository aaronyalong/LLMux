package com.aaronyalong.llmux.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import com.aaronyalong.llmux.error.ProviderException.Kind;

class TransportFailuresTests {

	private static Kind kindOf(Throwable cause) {
		return TransportFailures.kindOf(new ResourceAccessException("I/O error on POST request", wrap(cause)));
	}

	/** ResourceAccessException takes an IOException; everything used here already is one. */
	private static IOException wrap(Throwable cause) {
		return (cause instanceof IOException io) ? io : new IOException(cause);
	}

	@Test
	void aRefusedConnectionIsUnavailable() {
		assertThat(kindOf(new ConnectException("Connection refused"))).isEqualTo(Kind.UNAVAILABLE);
	}

	@Test
	void aConnectionThatTookTooLongToOpenIsUnavailableNotATimeout() {
		// Nothing was sent, so this is "cannot connect": safe to retry and to send elsewhere.
		assertThat(kindOf(new HttpConnectTimeoutException("HTTP connect timed out"))).isEqualTo(Kind.UNAVAILABLE);
	}

	@Test
	void anAnswerThatTookTooLongIsATimeout() {
		assertThat(kindOf(new HttpTimeoutException("Request timed out"))).isEqualTo(Kind.TIMEOUT);
		assertThat(kindOf(new SocketTimeoutException("Read timed out"))).isEqualTo(Kind.TIMEOUT);
	}

	@Test
	void findsATimeoutThatIsWrappedInAnotherException() {
		assertThat(kindOf(new IOException("wrapper", new HttpTimeoutException("Request timed out"))))
			.isEqualTo(Kind.TIMEOUT);
		assertThat(kindOf(new IOException("wrapper", new HttpConnectTimeoutException("HTTP connect timed out"))))
			.isEqualTo(Kind.UNAVAILABLE);
	}

	@Test
	void anyOtherFailureIsUnavailable() {
		assertThat(kindOf(new IOException("connection reset"))).isEqualTo(Kind.UNAVAILABLE);
		assertThat(TransportFailures.kindOf(new ResourceAccessException("no cause at all")))
			.isEqualTo(Kind.UNAVAILABLE);
	}

}
