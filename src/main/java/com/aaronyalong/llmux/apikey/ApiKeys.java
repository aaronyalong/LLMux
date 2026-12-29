package com.aaronyalong.llmux.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Creates and hashes API keys. A key is {@code llmux_} followed by 32 random bytes in
 * URL-safe Base64, 49 characters in all.
 *
 * <p>The hash is plain SHA-256. A slow password hash (bcrypt, Argon2) exists to make
 * guessing a short, human-chosen password expensive. A key here is 256 random bits,
 * which cannot be guessed however fast the hash is, and a fast hash with no salt gives
 * the same output every time, so a key can be found with one indexed lookup.
 */
final class ApiKeys {

	static final String PREFIX = "llmux_";

	private static final int RANDOM_BYTES = 32;

	/** The prefix plus the first 8 random characters: enough to tell keys apart. */
	private static final int DISPLAY_PREFIX_LENGTH = PREFIX.length() + 8;

	private static final SecureRandom RANDOM = new SecureRandom();

	private ApiKeys() {
	}

	static String generate() {
		byte[] bytes = new byte[RANDOM_BYTES];
		RANDOM.nextBytes(bytes);
		return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** SHA-256 of the key, as 64 lower-case hex characters. */
	static String hash(String key) {
		try {
			MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(sha256.digest(key.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			// Every Java runtime is required to provide SHA-256.
			throw new IllegalStateException(ex);
		}
	}

	static String displayPrefix(String key) {
		return key.substring(0, DISPLAY_PREFIX_LENGTH);
	}

	/** A cheap check that saves a database query for values that cannot be a key. */
	static boolean looksLikeKey(String value) {
		return value != null && value.startsWith(PREFIX) && value.length() > DISPLAY_PREFIX_LENGTH;
	}

}
