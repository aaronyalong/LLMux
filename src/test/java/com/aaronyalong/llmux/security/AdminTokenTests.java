package com.aaronyalong.llmux.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Plain unit tests: no Spring. */
class AdminTokenTests {

	private static final String TOKEN = "unit-test-admin-token-0123456789-abcdef";

	@Test
	void matchesOnlyTheExactToken() {
		AdminToken adminToken = new AdminToken(TOKEN);

		assertThat(adminToken.isEnabled()).isTrue();
		assertThat(adminToken.matches(TOKEN)).isTrue();
		assertThat(adminToken.matches(TOKEN + "x")).isFalse();
		assertThat(adminToken.matches(TOKEN.substring(0, TOKEN.length() - 1))).isFalse();
		assertThat(adminToken.matches(TOKEN.toUpperCase())).isFalse();
		assertThat(adminToken.matches("")).isFalse();
		assertThat(adminToken.matches(null)).isFalse();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "   ", "\n" })
	void nothingMatchesWhenNoTokenIsConfigured(String configured) {
		AdminToken adminToken = new AdminToken(configured);

		assertThat(adminToken.isEnabled()).isFalse();
		// In particular an empty presented value must not match an empty configured one.
		assertThat(adminToken.matches("")).isFalse();
		assertThat(adminToken.matches(null)).isFalse();
		assertThat(adminToken.matches("   ")).isFalse();
		assertThat(adminToken.matches("anything")).isFalse();
		assertThat(adminToken.matches(TOKEN)).isFalse();
	}

	@Test
	void ignoresWhitespaceAroundTheConfiguredToken() {
		assertThat(new AdminToken("  " + TOKEN + "\n").matches(TOKEN)).isTrue();
	}

	@Test
	void refusesATokenThatIsTooShortWithoutRepeatingIt() {
		String shortToken = "only-twenty-one-chars";

		assertThatIllegalStateException().isThrownBy(() -> new AdminToken(shortToken))
			.withMessageContaining("LLMUX_ADMIN_TOKEN")
			.withMessageContaining("32")
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(shortToken));
	}

	@Test
	void acceptsATokenOfExactlyTheMinimumLength() {
		String token = "a".repeat(AdminToken.MIN_LENGTH);

		assertThat(new AdminToken(token).matches(token)).isTrue();
	}

	@Test
	void doesNotPrintTheToken() {
		assertThat(new AdminToken(TOKEN).toString()).doesNotContain(TOKEN).contains("set");
	}

}
