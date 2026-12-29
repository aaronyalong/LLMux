package com.aaronyalong.llmux.ollama;

import java.time.Duration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings for the Ollama provider, bound from {@code llmux.ollama.*}. Ollama runs on
 * this machine and takes no API key.
 *
 * @param model a model that has already been pulled ({@code ollama pull <model>})
 * @param connectTimeout short, because a local server either accepts at once or is not running
 * @param readTimeout long, because the first call after a pause also loads the model into memory
 */
@ConfigurationProperties("llmux.ollama")
@Validated
public record OllamaProperties(
		@DefaultValue("http://localhost:11434") @NotBlank String baseUrl,
		@DefaultValue("qwen3.5:9b") @NotBlank String model,
		@DefaultValue("2s") @NotNull Duration connectTimeout,
		@DefaultValue("5m") @NotNull Duration readTimeout) {
}
