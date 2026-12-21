package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Compile jobs run on the worker thread, in order, and a slow or failing one never runs on or blocks the caller. */
class CompileWorkerTest {
	@Test
	void jobsRunOnTheWorkerNotTheCaller() throws Exception {
		AtomicReference<Thread> initThread = new AtomicReference<>();
		CompileWorker worker = new CompileWorker("test-compile", () -> initThread.set(Thread.currentThread()));
		Thread job = worker.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
		assertNotEquals(Thread.currentThread(), job);
		assertEquals(job, initThread.get());
		assertEquals("test-compile", job.getName());
		assertTrue(job.isDaemon());
	}

	@Test
	void aStuckJobDoesNotBlockSubmit() throws Exception {
		CompileWorker worker = new CompileWorker("test-compile", () -> {});
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch started = new CountDownLatch(1);
		CompletableFuture<String> stuck = worker.submit(() -> {
			started.countDown();
			release.await();
			return "late";
		});
		assertTrue(started.await(5, TimeUnit.SECONDS));
		CompletableFuture<String> behind = worker.submit(() -> "next");
		assertTrue(!stuck.isDone() && !behind.isDone());
		assertTrue(worker.runningMillis() > 0);
		release.countDown();
		assertEquals("late", stuck.get(5, TimeUnit.SECONDS));
		assertEquals("next", behind.get(5, TimeUnit.SECONDS));
		assertEquals(0, worker.runningMillis());
	}

	@Test
	void jobsRunInOrder() throws Exception {
		CompileWorker worker = new CompileWorker("test-compile", () -> {});
		List<Integer> order = Collections.synchronizedList(new ArrayList<>());
		List<CompletableFuture<Integer>> futures = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			int n = i;
			futures.add(worker.submit(() -> {
				order.add(n);
				return n;
			}));
		}
		for (CompletableFuture<Integer> future : futures) {
			future.get(5, TimeUnit.SECONDS);
		}
		assertEquals(List.of(0, 1, 2, 3, 4), order);
	}

	@Test
	void aFailingJobOnlyFailsItself() throws Exception {
		CompileWorker worker = new CompileWorker("test-compile", () -> {});
		CompletableFuture<String> bad = worker.submit(() -> {
			throw new IllegalStateException("link failed");
		});
		CompletableFuture<String> good = worker.submit(() -> "ok");
		ExecutionException e = assertThrows(ExecutionException.class, () -> bad.get(5, TimeUnit.SECONDS));
		assertEquals("link failed", e.getCause().getMessage());
		assertEquals("ok", good.get(5, TimeUnit.SECONDS));
	}

	@Test
	void failedInitFailsEveryJobWithoutRunningIt() throws Exception {
		CompileWorker worker = new CompileWorker("test-compile", () -> {
			throw new IllegalStateException("no context");
		});
		List<String> ran = Collections.synchronizedList(new ArrayList<>());
		CompletableFuture<String> job = worker.submit(() -> {
			ran.add("ran");
			return "x";
		});
		ExecutionException e = assertThrows(ExecutionException.class, () -> job.get(5, TimeUnit.SECONDS));
		assertEquals("no context", e.getCause().getCause().getMessage());
		assertTrue(ran.isEmpty());
	}
}
