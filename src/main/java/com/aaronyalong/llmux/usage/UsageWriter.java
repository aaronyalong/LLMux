package com.aaronyalong.llmux.usage;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes one usage row and adds its cost to the project's total for the month, in one
 * database transaction: both are saved or neither is.
 *
 * <p>This is a bean of its own because of how {@code @Transactional} works. Spring wraps
 * the bean in a proxy that begins the transaction before the method and commits it
 * after, or rolls it back when the method throws. Only a call that comes in through the
 * proxy, from another bean, gets that. A method that {@link UsageRecorder} called on
 * itself would run with no transaction around the two statements.
 */
@Component
class UsageWriter {

	private final UsageRecordRepository usageRecords;

	private final MonthlySpendRepository monthlySpend;

	UsageWriter(UsageRecordRepository usageRecords, MonthlySpendRepository monthlySpend) {
		this.usageRecords = usageRecords;
		this.monthlySpend = monthlySpend;
	}

	/**
	 * The order matters. The usage row goes first: it waits for nobody. The total goes
	 * last: it locks the project's row for the month, and every other call of that
	 * project that finishes now waits for that lock until this transaction ends. Putting
	 * it last makes that wait as short as it can be.
	 *
	 * <p>{@code saveAndFlush} sends the INSERT now. A plain {@code save} may leave it to
	 * Hibernate to send it later, which could be after the total.
	 */
	@Transactional
	public void write(UsageRecord record) {
		usageRecords.saveAndFlush(record);
		monthlySpend.add(record.getProject().getId(), MonthlySpend.monthOf(record.getCreatedAt()), record.getCostUsd());
	}

}
