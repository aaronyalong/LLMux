package com.aaronyalong.llmux.admin;

import java.math.BigDecimal;

/**
 * @param overrides what is set on the project itself; null where it uses the default
 * @param effective what actually applies to the project right now
 * @param spentThisMonthUsd the cost of the project's calls since the first of the month (UTC)
 */
record ProjectLimitsResponse(Values overrides, Values effective, BigDecimal spentThisMonthUsd) {

	record Values(BigDecimal monthlyBudgetUsd, Integer rateLimitBurst, Integer rateLimitRequestsPerMinute) {
	}

}
