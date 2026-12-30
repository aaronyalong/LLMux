package com.aaronyalong.llmux.inflight;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code llmux.calls-in-flight}.
 *
 * @param max how many chat calls the gateway works on at the same time, streamed ones
 * included. With a value that is not positive the application does not start.
 */
@ConfigurationProperties("llmux.calls-in-flight")
@Validated
public record CallsInFlightProperties(@DefaultValue("500") @Positive int max) {
}
