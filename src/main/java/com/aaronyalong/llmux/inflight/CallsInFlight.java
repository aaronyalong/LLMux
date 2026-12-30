package com.aaronyalong.llmux.inflight;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Counts the chat calls the gateway is working on, and lets no more than a fixed number
 * in at once. Each call in flight holds memory until its answer is complete, so without
 * this the number of callers decides how much memory the gateway needs.
 *
 * <p>A {@link Semaphore} is a counter of free places that threads can take from and give
 * back to safely at the same time. It lives in this process's memory and not in Redis,
 * because it protects this process.
 */
public class CallsInFlight {

	private static final Logger log = LoggerFactory.getLogger(CallsInFlight.class);

	/** Refusals are logged as a count, at most this often, so that a flood of them is not a flood of lines. */
	static final Duration LOG_AT_MOST_EVERY = Duration.ofSeconds(10);

	private final int max;

	private final Semaphore free;

	private final LongSupplier nanoTime;

	private final AtomicLong refusedSinceTheLastLine = new AtomicLong();

	private final AtomicLong nextLineNotBefore;

	public CallsInFlight(int max) {
		this(max, System::nanoTime);
	}

	/** @param nanoTime the clock for the log line, which a test replaces */
	CallsInFlight(int max, LongSupplier nanoTime) {
		this.max = max;
		this.free = new Semaphore(max);
		this.nanoTime = nanoTime;
		this.nextLineNotBefore = new AtomicLong(nanoTime.getAsLong());
	}

	/**
	 * Takes a slot if one is free. Never waits: a full gateway says so at once, and no
	 * queue of waiting callers builds up behind it.
	 * @return the slot, to be given back when the call is over, or empty when all are taken
	 */
	public Optional<Slot> tryEnter() {
		if (free.tryAcquire()) {
			return Optional.of(new Slot());
		}
		noteARefusal();
		return Optional.empty();
	}

	public int max() {
		return max;
	}

	/** How many slots are taken at this moment. */
	public int inFlight() {
		return max - free.availablePermits();
	}

	/**
	 * The first refusal is logged at once; after that a line is written at most every
	 * {@link #LOG_AT_MOST_EVERY}, by the next refusal that comes, with the count since the
	 * last line. Refusals after the last line are counted and never logged if no other follows.
	 */
	private void noteARefusal() {
		refusedSinceTheLastLine.incrementAndGet();
		long now = nanoTime.getAsLong();
		long notBefore = nextLineNotBefore.get();
		// The subtraction, not "now >= notBefore": nanoTime may be negative and may wrap around.
		// compareAndSet lets one of several threads that arrive together write the line.
		if (now - notBefore >= 0 && nextLineNotBefore.compareAndSet(notBefore, now + LOG_AT_MOST_EVERY.toNanos())) {
			log.warn("At capacity: {} calls are in flight, the most allowed (llmux.calls-in-flight.max). "
					+ "Refused with 503 since the last line like this one: {}", max,
					refusedSinceTheLastLine.getAndSet(0));
		}
	}

	/**
	 * One place among the calls in flight. It has one holder at a time: the request that
	 * took it, or what {@linkplain #takeOver() took it over} from the request. It can be
	 * given back once; giving it back again does nothing.
	 */
	public final class Slot {

		private final AtomicBoolean givenBack = new AtomicBoolean();

		private volatile boolean takenOver;

		private Slot() {
		}

		/**
		 * For work that goes on after the request that took the slot has returned: a streamed
		 * answer. From now on the end of the request no longer gives the slot back, and
		 * whoever called this must call {@link #giveBack()} when the work is over.
		 */
		public void takeOver() {
			takenOver = true;
		}

		/**
		 * Called when the request that took the slot is over. Gives the slot back unless
		 * it was taken over.
		 */
		public void requestEnded() {
			if (!takenOver) {
				giveBack();
			}
		}

		public void giveBack() {
			if (givenBack.compareAndSet(false, true)) {
				free.release();
			}
		}

	}

}
