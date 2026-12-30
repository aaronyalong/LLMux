package com.aaronyalong.llmux.usage;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Saves and finds usage rows. What a project has spent is not added up from here: it is
 * read from the running total ({@link MonthlySpendRepository}).
 */
public interface UsageRecordRepository extends JpaRepository<UsageRecord, Long> {

}
