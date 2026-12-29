package com.aaronyalong.llmux.provider;

import java.time.Duration;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Which providers are used, and how a failing one is retried. A {@code List} property is
 * written as comma-separated values: {@code llmux.providers=claude,ollama}.
 *
 * @param providers provider names in the order they are tried; the first is the primary
 * @param retryDelays the waits before each new attempt at the same provider, so the
 * number of entries is the number of retries; empty means no retries
 */
@ConfigurationProperties("llmux")
@Validated
public record ProviderChainProperties(
		@NotEmpty List<@NotBlank String> providers,
		@NotNull List<@NotNull Duration> retryDelays) {
}
