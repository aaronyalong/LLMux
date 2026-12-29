package com.aaronyalong.llmux.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Checks a presented value against the configured admin token.
 *
 * <p>Without a configured token nothing matches, so the admin endpoints are closed to
 * everyone rather than open to anyone.
 *
 * <p>The comparison takes the same time whether the first character is wrong or the
 * last. An ordinary {@code equals} stops at the first difference, and that timing can
 * be measured to guess a secret one character at a time. Both values are hashed first,
 * which makes them the same length, so the token's length does not show either. Only
 * the hash of the configured token is kept in this object.
 */
final class AdminToken {

	/** A short token could be guessed, and this token can mint keys that spend money. */
	static final int MIN_LENGTH = 32;

	/** Null when no token is configured. */
	private final byte[] expectedHash;

	/**
	 * @param configured the value of LLMUX_ADMIN_TOKEN; null or blank disables the admin endpoints
	 * @throws IllegalStateException when a token is set but too short, which stops the
	 * application from starting; the message never contains the token
	 */
	AdminToken(String configured) {
		String token = (configured != null) ? configured.strip() : "";
		if (token.isEmpty()) {
			this.expectedHash = null;
		}
		else if (token.length() < MIN_LENGTH) {
			throw new IllegalStateException("LLMUX_ADMIN_TOKEN is set but shorter than " + MIN_LENGTH
					+ " characters. Use a long random value, or leave it empty to disable the admin endpoints.");
		}
		else {
			this.expectedHash = sha256(token);
		}
	}

	boolean isEnabled() {
		return this.expectedHash != null;
	}

	boolean matches(String presented) {
		if (this.expectedHash == null || presented == null || presented.isEmpty()) {
			return false;
		}
		return MessageDigest.isEqual(this.expectedHash, sha256(presented));
	}

	private static byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException ex) {
			// Every Java runtime is required to provide SHA-256.
			throw new IllegalStateException(ex);
		}
	}

	@Override
	public String toString() {
		return "AdminToken[" + (isEnabled() ? "set" : "not set") + "]";
	}

}
