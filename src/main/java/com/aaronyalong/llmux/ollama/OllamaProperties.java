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
 * @param think whether the model reasons before it answers. Off by default: a local
 * model answers much sooner without it. Only a model that supports thinking accepts
 * {@code true}; Ollama answers 400 otherwise. Every model accepts {@code false}.
 * @param connectTimeout short, because a local server either accepts at once or is not running
 * @param readTimeout the most time a whole answer may take, from sending the request to
 * its last piece. Long, because the first call after a pause also loads the model into memory.
 */
@ConfigurationProperties("llmux.ollama")
@Validated
public record OllamaProperties(
		@DefaultValue("http://localhost:11434") @NotBlank String baseUrl,
		@DefaultValue("qwen3.5:9b") @NotBlank String model,
		@DefaultValue("false") boolean think,
		@DefaultValue("2s") @NotNull Duration connectTimeout,
		@DefaultValue("5m") @NotNull Duration readTimeout) {
}
