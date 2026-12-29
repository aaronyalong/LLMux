package com.aaronyalong.llmux.usage;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UsageRecordRepository extends JpaRepository<UsageRecord, Long> {

	/**
	 * A query too specific for a derived method name, written in JPQL: like SQL, but
	 * over entities and their fields. coalesce turns "no rows" into 0 instead of null.
	 */
	@Query("select coalesce(sum(u.costUsd), 0) from UsageRecord u where u.project.id = :projectId and u.createdAt >= :from")
	BigDecimal sumCostSince(@Param("projectId") long projectId, @Param("from") Instant from);

}
