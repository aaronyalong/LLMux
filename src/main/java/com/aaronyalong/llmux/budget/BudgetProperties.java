package com.aaronyalong.llmux.budget;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param defaultMonthlyUsd what a project may spend per calendar month (UTC) unless it
 * has a budget of its own
 */
@ConfigurationProperties("llmux.budget")
@Validated
public record BudgetProperties(@DefaultValue("5.00") @NotNull @PositiveOrZero BigDecimal defaultMonthlyUsd) {
}
