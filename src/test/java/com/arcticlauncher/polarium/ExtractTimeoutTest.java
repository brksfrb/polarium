package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;

/**
 * A helper stuck in an entity (crash 1061) must not hang the render thread:
 * the wait gives up, what no helper started is done by the caller, every
 * item is done exactly once (the stuck one by nobody that frame, its late
 * result dropped), and parallel extraction turns off with one warning.
 */
class ExtractTimeoutTest {
	private static final int ITEMS = 400;

	/** Jobs over ITEMS items in the shape ParallelExtract uses; the first helper to run one gets stuck in its first item. */
	private static List<Runnable> jobs(Claims claims, AtomicIntegerArray done, Thread caller, AtomicBoolean stuckTaken, CountDownLatch inside,
			CountDownLatch release) {
		int parts = 16;
		List<Runnable> jobs = new ArrayList<>();
		for (int p = 0; p < parts; p++) {
			int from = ITEMS * p / parts;
			int to = ITEMS * (p + 1) / parts;
			jobs.add(() -> {
				for (int i = from; i < to; i++) {
					if (!claims.claim(i)) {
						continue;
					}
					if (Thread.currentThread() != caller && stuckTaken.compareAndSet(false, true)) {
						inside.countDown();
						try {
							release.await();
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
					done.incrementAndGet(i);
					claims.publish(i, "helper " + i);
				}
			});
		}
		return jobs;
	}

	/** Whole tests within a bound, on one thread (the one that starts a batch joins it): a hang fails instead of stalling the build. */
	private interface Body {
		void run() throws Exception;
	}

	private static void bounded(Body body) {
		assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
			body.run();
			return null;
		});
	}

	@Test
	void stuckHelperDoesNotHangJoinAndEveryItemIsDoneOnce() {
		bounded(ExtractTimeoutTest::stuckHelper);
	}

	private static void stuckHelper() throws Exception {
		Claims claims = new Claims(ITEMS);
		claims.reset(ITEMS);
		AtomicIntegerArray done = new AtomicIntegerArray(ITEMS);
		AtomicBoolean stuckTaken = new AtomicBoolean();
		CountDownLatch inside = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExtractGate gate = new ExtractGate(true, TimeUnit.MILLISECONDS.toNanos(200));
		Workers.load(10_000);
		Workers.Started work = Workers.start(jobs(claims, done, Thread.currentThread(), stuckTaken, inside, release));
		assertTrue(inside.await(10, TimeUnit.SECONDS), "a helper took a job");

		long t0 = System.nanoTime();
		int outcome = gate.await(work);
		long waited = System.nanoTime() - t0;
		assertEquals(ExtractGate.TIMED_OUT, outcome);
		assertTrue(waited >= TimeUnit.MILLISECONDS.toNanos(150), "waited the time-out, not less: " + waited);
		assertTrue(gate.enabled(), "still on until the caller reports it");

		// The caller settles every item: results, its own to do, or the stuck one.
		int mine = 0;
		int abandoned = -1;
		List<String> results = new ArrayList<>();
		for (int i = 0; i < ITEMS; i++) {
			switch (claims.settle(i)) {
				case Claims.DONE -> results.add((String) claims.result(i));
				case Claims.MINE -> {
					done.incrementAndGet(i);
					mine++;
				}
				case Claims.ABANDONED -> {
					assertEquals(-1, abandoned, "only one item is stuck");
					abandoned = i;
				}
				default -> throw new AssertionError();
			}
			// Settled is settled.
			int again = claims.settle(i);
			assertTrue(again == Claims.DONE || again == Claims.MINE || again == Claims.ABANDONED);
		}
		assertTrue(abandoned >= 0, "the stuck item is left to its helper");
		assertTrue(mine > 0, "the stuck helper's other items were done by the caller");

		String warning = gate.stuck(work, "making entity render states", List.of("entity Stuck, renderer StuckRenderer"), List.of("StuckRenderer"));
		assertNotNull(warning);
		assertTrue(warning.contains("Polarium Worker"), warning);
		assertTrue(warning.contains("CountDownLatch.await"), "the stuck helper's stack: " + warning);
		assertTrue(warning.contains("StuckRenderer"), warning);
		assertTrue(warning.contains("every entity drawn by StuckRenderer is hidden"), warning);
		assertFalse(gate.enabled(), "parallel extraction off for good");
		assertNull(gate.stuck(work, "again", List.of(), List.of()), "one warning only");

		// The helper comes back: its item counts once, but its result is dropped.
		release.countDown();
		long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (done.get(abandoned) == 0 && System.nanoTime() < until) {
			Thread.sleep(5);
		}
		Thread.sleep(50);
		assertEquals(Claims.ABANDONED, claims.settle(abandoned));
		for (int i = 0; i < ITEMS; i++) {
			assertEquals(1, done.get(i), "item " + i + " done exactly once");
		}
		assertEquals(ITEMS - 1 - mine, results.size());
		assertFalse(results.contains("helper " + abandoned));

		// Batches after that still run (the helper is free again or, if stuck for good, simply not waited for).
		Claims next = new Claims(ITEMS);
		next.reset(ITEMS);
		AtomicIntegerArray nextDone = new AtomicIntegerArray(ITEMS);
		Workers.Started again = Workers.start(jobs(next, nextDone, Thread.currentThread(), new AtomicBoolean(true), new CountDownLatch(1),
				new CountDownLatch(0)));
		long t1 = System.nanoTime();
		assertTrue(Workers.join(again, TimeUnit.SECONDS.toNanos(5)));
		assertTrue(System.nanoTime() - t1 < TimeUnit.SECONDS.toNanos(4), "not waiting out the time-out");
		for (int i = 0; i < ITEMS; i++) {
			assertEquals(Claims.DONE, next.settle(i));
			assertEquals(1, nextDone.get(i));
		}
	}

	@Test
	void normalBatchFinishesWellWithinTheTimeout() {
		bounded(ExtractTimeoutTest::normalBatch);
	}

	private static void normalBatch() {
		Claims claims = new Claims(ITEMS);
		claims.reset(ITEMS);
		AtomicIntegerArray done = new AtomicIntegerArray(ITEMS);
		ExtractGate gate = new ExtractGate(true, TimeUnit.SECONDS.toNanos(3));
		Workers.load(10_000);
		Workers.Started work = Workers.start(jobs(claims, done, Thread.currentThread(), new AtomicBoolean(true), new CountDownLatch(1),
				new CountDownLatch(0)));
		assertEquals(ExtractGate.DONE, gate.await(work));
		assertTrue(gate.enabled());
		for (int i = 0; i < ITEMS; i++) {
			assertEquals(Claims.DONE, claims.settle(i));
			assertEquals("helper " + i, claims.result(i));
			assertEquals(1, done.get(i));
		}
	}

	@Test
	void failureTurnsItOffWithoutWaiting() {
		bounded(ExtractTimeoutTest::failure);
	}

	private static void failure() {
		ExtractGate gate = new ExtractGate(true, TimeUnit.SECONDS.toNanos(3));
		Workers.load(10_000);
		List<Runnable> jobs = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			int n = i;
			jobs.add(() -> {
				if (n == 3) {
					throw new IllegalStateException("boom");
				}
			});
		}
		assertEquals(ExtractGate.FAILED, gate.await(Workers.start(jobs)));
		assertFalse(gate.enabled());
	}

	@Test
	void lateHelperCannotPublishIntoAnAbandonedItem() {
		Claims claims = new Claims(3);
		claims.reset(3);
		assertTrue(claims.claim(0));
		assertTrue(claims.claim(1));
		assertTrue(claims.publish(1, "one"));
		assertEquals(Claims.ABANDONED, claims.settle(0));
		assertEquals(Claims.DONE, claims.settle(1));
		assertEquals(Claims.MINE, claims.settle(2));
		assertFalse(claims.publish(0, "late"), "dropped");
		assertFalse(claims.claim(2), "the caller's now");
		assertNull(claims.result(0));
		assertEquals("one", claims.result(1));
	}

	/** A suspend or long pause of the waiting thread: the helpers get the time-out again rather than being given up on. */
	@Test
	void stallGivesTheHelpersTheTimeoutAgain() {
		bounded(() -> {
			java.util.concurrent.atomic.AtomicLong offset = new java.util.concurrent.atomic.AtomicLong();
			java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
			java.util.function.LongSupplier clock = () -> {
				if (reads.incrementAndGet() == 2) {
					// The machine slept for a second right after the wait began.
					offset.addAndGet(TimeUnit.SECONDS.toNanos(1));
				}
				return System.nanoTime() + offset.get();
			};
			long start = System.nanoTime();
			AtomicBoolean done = new AtomicBoolean();
			Thread helper = new Thread(() -> {
				try {
					Thread.sleep(100);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				done.set(true);
			});
			helper.start();
			assertTrue(Workers.await(done::get, TimeUnit.MILLISECONDS.toNanos(200), clock), "not given up on after the sleep");
			assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(90));
			helper.join();
		});
	}

	@Test
	void doneIsAskedOnceMoreBeforeGivingUp() {
		// A clock that moves 50 ms per read (no stall): done turns true only once the deadline has passed.
		long[] now = {0};
		java.util.function.LongSupplier clock = () -> now[0] += TimeUnit.MILLISECONDS.toNanos(50);
		assertTrue(Workers.await(() -> now[0] >= TimeUnit.MILLISECONDS.toNanos(250), TimeUnit.MILLISECONDS.toNanos(200), clock));
	}

	@Test
	void stallsDontPutTheTimeOutOffForever() {
		bounded(() -> {
			long[] now = {0};
			// Every read a second later: the thread keeps stalling, the helper never finishes.
			java.util.function.LongSupplier clock = () -> now[0] += TimeUnit.SECONDS.toNanos(1);
			assertFalse(Workers.await(() -> false, TimeUnit.MILLISECONDS.toNanos(200), clock));
		});
	}

	/** A join with a time-out leaves every job to the helpers: the caller can't be caught in what a helper is stuck in. */
	@Test
	void boundedJoinDoesntRunJobsOnTheCaller() {
		bounded(() -> {
			Workers.load(10_000);
			Thread caller = Thread.currentThread();
			AtomicBoolean ranHere = new AtomicBoolean();
			List<Runnable> jobs = new ArrayList<>();
			for (int i = 0; i < 64; i++) {
				jobs.add(() -> {
					if (Thread.currentThread() == caller) {
						ranHere.set(true);
					}
				});
			}
			assertTrue(Workers.join(Workers.start(jobs), TimeUnit.SECONDS.toNanos(5)));
			assertFalse(ranHere.get());
		});
	}
}
