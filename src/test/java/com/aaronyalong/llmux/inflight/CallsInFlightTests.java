package com.aaronyalong.llmux.inflight;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.aaronyalong.llmux.inflight.CallsInFlight.Slot;

/** The counter by itself: no Spring, no web server. */
@ExtendWith(OutputCaptureExtension.class)
class CallsInFlightTests {

	@Test
	void theCallAfterTheLastSlotIsRefused() {
		CallsInFlight calls = new CallsInFlight(2);

		assertThat(calls.tryEnter()).isPresent();
		assertThat(calls.tryEnter()).isPresent();

		assertThat(calls.tryEnter()).isEmpty();
		assertThat(calls.inFlight()).isEqualTo(2);
		assertThat(calls.max()).isEqualTo(2);
	}

	@Test
	void aSlotThatWasGivenBackCanBeTakenAgain() {
		CallsInFlight calls = new CallsInFlight(1);
		Slot first = calls.tryEnter().orElseThrow();
		assertThat(calls.tryEnter()).isEmpty();

		first.giveBack();

		assertThat(calls.inFlight()).isZero();
		assertThat(calls.tryEnter()).isPresent();
	}

	@Test
	void givingASlotBackTwiceFreesOnePlaceNotTwo() {
		CallsInFlight calls = new CallsInFlight(2);
		Slot first = calls.tryEnter().orElseThrow();
		calls.tryEnter().orElseThrow();

		first.giveBack();
		first.giveBack();
		first.requestEnded();

		// One place is free. With two, the cap would have grown to three calls at once.
		assertThat(calls.inFlight()).isEqualTo(1);
		assertThat(calls.tryEnter()).isPresent();
		assertThat(calls.tryEnter()).isEmpty();
	}

	@Test
	void theEndOfTheRequestGivesTheSlotBack() {
		CallsInFlight calls = new CallsInFlight(1);
		Slot slot = calls.tryEnter().orElseThrow();

		slot.requestEnded();

		assertThat(calls.inFlight()).isZero();
	}

	@Test
	void aSlotThatWasTakenOverOutlivesTheRequestAndIsGivenBackByItsNewHolder() {
		CallsInFlight calls = new CallsInFlight(1);
		Slot slot = calls.tryEnter().orElseThrow();

		slot.takeOver();
		slot.requestEnded();

		// The stream is still running: its place is still taken.
		assertThat(calls.inFlight()).isEqualTo(1);
		assertThat(calls.tryEnter()).isEmpty();

		slot.giveBack();

		assertThat(calls.inFlight()).isZero();
	}

	/**
	 * Many threads take and give back at the same time. Each counts itself in while it
	 * holds a slot; the highest count ever seen must not pass the cap.
	 */
	@Test
	@Timeout(value = 60, unit = TimeUnit.SECONDS)
	void withManyThreadsAtOnceTheCountNeverPassesTheCap() throws Exception {
		int cap = 8;
		int threads = 64;
		int attemptsEach = 20_000;
		CallsInFlight calls = new CallsInFlight(cap);
		AtomicInteger holding = new AtomicInteger();
		AtomicInteger mostHolding = new AtomicInteger();
		AtomicInteger entered = new AtomicInteger();
		CountDownLatch go = new CountDownLatch(1);

		// Platform threads, so that they really run at the same time on every CPU.
		try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
			List<Future<?>> all = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				all.add(pool.submit(() -> {
					go.await();
					for (int i = 0; i < attemptsEach; i++) {
						Optional<Slot> slot = calls.tryEnter();
						if (slot.isPresent()) {
							mostHolding.accumulateAndGet(holding.incrementAndGet(), Math::max);
							entered.incrementAndGet();
							Thread.onSpinWait();
							holding.decrementAndGet();
							slot.get().giveBack();
						}
					}
					return null;
				}));
			}
			go.countDown();
			for (Future<?> one : all) {
				one.get();
			}
		}

		assertThat(mostHolding.get()).isLessThanOrEqualTo(cap);
		// The test means something only if the threads did get in each other's way.
		assertThat(mostHolding.get()).as("the most threads that held a slot at once").isGreaterThan(1);
		assertThat(entered.get()).isLessThan(threads * attemptsEach);
		assertThat(calls.inFlight()).isZero();
	}

	@Test
	void refusalsAreLoggedAsACountAndNotMoreOftenThanEveryTenSeconds(CapturedOutput output) {
		AtomicLong nanos = new AtomicLong(-5_000_000_000L);
		CallsInFlight calls = new CallsInFlight(1, nanos::get);
		calls.tryEnter().orElseThrow();

		calls.tryEnter();
		assertThat(linesAbout(output)).singleElement().asString().contains(" WARN ").endsWith(": 1");

		calls.tryEnter();
		calls.tryEnter();
		nanos.addAndGet(CallsInFlight.LOG_AT_MOST_EVERY.toNanos() - 1);
		calls.tryEnter();
		assertThat(linesAbout(output)).hasSize(1);

		nanos.addAndGet(1);
		calls.tryEnter();
		// The four refusals since the first line, in one line.
		assertThat(linesAbout(output)).hasSize(2).last().asString().endsWith(": 4");
	}

	private static List<String> linesAbout(CapturedOutput output) {
		return output.getAll().lines().filter(line -> line.contains("At capacity")).toList();
	}

}
