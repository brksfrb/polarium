package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.NoSuchElementException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

public class SoundTasksTest {
	@Test
	void emptyQueueRunsNothing() {
		assertFalse(SoundTasks.poll(new ConcurrentLinkedQueue<Runnable>(), false, r -> true, Runnable::run));
	}

	@Test
	void runsHeadOnceAndReportsIt() {
		Queue<Runnable> q = new ConcurrentLinkedQueue<>();
		AtomicInteger ran = new AtomicInteger();
		q.add(ran::incrementAndGet);
		assertTrue(SoundTasks.poll(q, false, r -> true, Runnable::run));
		assertFalse(SoundTasks.poll(q, false, r -> true, Runnable::run));
		assertEquals(1, ran.get());
	}

	@Test
	void taskNotAllowedStaysQueued() {
		Queue<Runnable> q = new ConcurrentLinkedQueue<>();
		q.add(() -> {});
		assertFalse(SoundTasks.poll(q, false, r -> false, Runnable::run));
		assertEquals(1, q.size());
		assertTrue(SoundTasks.poll(q, true, r -> false, Runnable::run));
		assertTrue(q.isEmpty());
	}

	/** The vanilla sequence: queue cleared between peek and remove. */
	@Test
	void clearBetweenPeekAndRemoveDropsTaskWithoutThrowing() {
		Queue<Runnable> q = new ConcurrentLinkedQueue<>();
		AtomicInteger ran = new AtomicInteger();
		q.add(ran::incrementAndGet);
		// shouldRun runs after peek and before remove: clear the queue right there.
		boolean result = SoundTasks.poll(q, false, r -> {
			q.clear();
			return true;
		}, Runnable::run);
		assertFalse(result);
		assertEquals(0, ran.get());
		// the vanilla code in the same spot throws
		Queue<Runnable> v = new ConcurrentLinkedQueue<>();
		v.add(() -> {});
		Runnable peeked = v.peek();
		v.clear();
		org.junit.jupiter.api.Assertions.assertNotNull(peeked);
		org.junit.jupiter.api.Assertions.assertThrows(NoSuchElementException.class, v::remove);
	}

	@Test
	void clearAndNewTaskBetweenPeekAndRemoveRunsNewTaskLater() {
		Queue<Runnable> q = new ConcurrentLinkedQueue<>();
		AtomicInteger first = new AtomicInteger();
		AtomicInteger second = new AtomicInteger();
		q.add(first::incrementAndGet);
		assertFalse(SoundTasks.poll(q, false, r -> {
			q.clear();
			q.add(second::incrementAndGet);
			return true;
		}, Runnable::run));
		assertEquals(0, first.get());
		assertEquals(0, second.get());
		assertTrue(SoundTasks.poll(q, false, r -> true, Runnable::run));
		assertEquals(1, second.get());
	}

	/** A consumer thread polls while another keeps adding and clearing: no exception, no task runs twice. */
	@Test
	void concurrentClearNeverThrowsNorRunsTwice() throws Exception {
		Queue<Runnable> q = new ConcurrentLinkedQueue<>();
		int total = 200_000;
		AtomicInteger[] counts = new AtomicInteger[total];
		for (int i = 0; i < total; i++) {
			counts[i] = new AtomicInteger();
		}
		Throwable[] failure = new Throwable[1];
		CountDownLatch done = new CountDownLatch(1);
		Thread consumer = new Thread(() -> {
			try {
				while (done.getCount() > 0 || !q.isEmpty()) {
					SoundTasks.poll(q, false, r -> true, Runnable::run);
				}
			} catch (Throwable t) {
				failure[0] = t;
			}
		});
		consumer.start();
		for (int i = 0; i < total; i++) {
			int n = i;
			q.add(counts[n]::incrementAndGet);
			if (i % 7 == 0) {
				q.clear();
			}
		}
		done.countDown();
		consumer.join(30_000);
		assertEquals(null, failure[0]);
		for (AtomicInteger c : counts) {
			assertTrue(c.get() <= 1);
		}
	}
}
