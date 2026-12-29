package com.aaronyalong.llmux.claude;

import java.time.Duration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings for the Claude provider, bound from {@code llmux.claude.*}.
 * The API key has no default: without it the app starts, and chat requests fail with a 503.
 *
 * @param readTimeout the most time a whole answer may take, from sending the request to
 * its last piece. An answer that is still arriving when it runs out is cut off.
 */
@ConfigurationProperties("llmux.claude")
@Validated
public record ClaudeProperties(
		String apiKey,
		@DefaultValue("https://api.anthropic.com") @NotBlank String baseUrl,
		@DefaultValue("claude-opus-5-6") @NotBlank String model,
		@DefaultValue("16000") @Positive int maxTokens,
		@DefaultValue("medium") @NotBlank String effort,
		@DefaultValue("5s") @NotNull Duration connectTimeout,
		@DefaultValue("10m") @NotNull Duration readTimeout) {

	public boolean hasApiKey() {
		return apiKey != null && !apiKey.isBlank();
	}

	/** A record's generated toString would print the key, so it is masked here. */
	@Override
	public String toString() {
		return "ClaudeProperties[apiKey=" + (hasApiKey() ? "***" : "<unset>") + ", baseUrl=" + baseUrl
				+ ", model=" + model + ", maxTokens=" + maxTokens + ", effort=" + effort
				+ ", connectTimeout=" + connectTimeout + ", readTimeout=" + readTimeout + "]";
	}

}
