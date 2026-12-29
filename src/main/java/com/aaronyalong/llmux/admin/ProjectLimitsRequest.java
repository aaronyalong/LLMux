package com.aaronyalong.llmux.admin;

import java.math.BigDecimal;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * The complete settings of a project. Every field may be null or left out, which means
 * "use the default". The request replaces all three, so there is no difference to work
 * out between a field that is missing and one that is null.
 *
 * @param monthlyBudgetUsd US dollars per calendar month; 0 blocks every chat call
 */
record ProjectLimitsRequest(@PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal monthlyBudgetUsd,
		@Positive Integer rateLimitBurst, @Positive Integer rateLimitRequestsPerMinute) {
}
