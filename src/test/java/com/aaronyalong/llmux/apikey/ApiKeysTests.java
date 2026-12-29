package com.aaronyalong.llmux.apikey;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Plain unit tests: no Spring and no database. */
class ApiKeysTests {

	@Test
	void hashesWithSha256() {
		// The published SHA-256 test vector for "abc".
		assertThat(ApiKeys.hash("abc"))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	@Test
	void givesTheSameHashForTheSameKey() {
		String key = ApiKeys.generate();

		assertThat(ApiKeys.hash(key)).isEqualTo(ApiKeys.hash(key)).hasSize(64);
	}

	@Test
	void generatesAPrefixFollowedBy32RandomBytesInBase64() {
		assertThat(ApiKeys.generate()).matches("llmux_[A-Za-z0-9_-]{43}");
	}

	@Test
	void generatesADifferentKeyEveryTime() {
		Set<String> keys = new HashSet<>();
		for (int i = 0; i < 1000; i++) {
			keys.add(ApiKeys.generate());
		}

		assertThat(keys).hasSize(1000);
	}

	@Test
	void displayPrefixIsTheStartOfTheKey() {
		String key = ApiKeys.generate();

		assertThat(ApiKeys.displayPrefix(key)).hasSize(14).startsWith("llmux_");
		assertThat(key).startsWith(ApiKeys.displayPrefix(key));
	}

	@Test
	void recognisesWhatCannotBeAKey() {
		assertThat(ApiKeys.looksLikeKey(ApiKeys.generate())).isTrue();
		assertThat(ApiKeys.looksLikeKey(null)).isFalse();
		assertThat(ApiKeys.looksLikeKey("")).isFalse();
		assertThat(ApiKeys.looksLikeKey("llmux_")).isFalse();
		assertThat(ApiKeys.looksLikeKey("sk-something-else")).isFalse();
	}

	@Test
	void anIssuedKeyDoesNotPrintItsKey() {
		String key = ApiKeys.generate();
		IssuedApiKey issued = new IssuedApiKey(7L, key, ApiKeys.displayPrefix(key));

		assertThat(issued.toString()).doesNotContain(key).contains(ApiKeys.displayPrefix(key));
	}

}
