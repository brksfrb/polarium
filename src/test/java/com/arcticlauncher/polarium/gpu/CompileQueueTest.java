package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Queued compiles never run when asked for, only when the frame start runs them, a few at a time, oldest first. */
class CompileQueueTest {
	@Test
	void submitNeverCompiles() {
		CompileQueue<String> queue = new CompileQueue<>(1);
		List<String> ran = new ArrayList<>();
		CompletableFuture<Supplier<String>> future = queue.submit(() -> {
			ran.add("a");
			return "a";
		});
		assertFalse(future.isDone());
		assertTrue(ran.isEmpty());
		assertEquals(1, queue.pending());
	}

	@Test
	void runsOldestFirstWithinBudget() {
		CompileQueue<String> queue = new CompileQueue<>(2);
		List<String> ran = new ArrayList<>();
		List<CompletableFuture<Supplier<String>>> futures = new ArrayList<>();
		for (String name : List.of("a", "b", "c")) {
			futures.add(queue.submit(() -> {
				ran.add(name);
				return name;
			}));
		}
		assertEquals(2, queue.runNext());
		assertEquals(List.of("a", "b"), ran);
		assertTrue(futures.get(1).isDone());
		assertFalse(futures.get(2).isDone());
		assertEquals("a", futures.get(0).join().get());
		assertEquals(1, queue.runNext());
		assertEquals(List.of("a", "b", "c"), ran);
		assertEquals(0, queue.runNext());
	}

	@Test
	void failureOnlyFailsItsOwnFuture() {
		CompileQueue<String> queue = new CompileQueue<>(5);
		CompletableFuture<Supplier<String>> bad = queue.submit(() -> {
			throw new IllegalStateException("link failed");
		});
		CompletableFuture<Supplier<String>> good = queue.submit(() -> "ok");
		queue.runNext();
		assertThrows(CompletionException.class, bad::join);
		assertEquals("ok", good.join().get());
	}

	@Test
	void nothingCompiledGivesNull() {
		CompileQueue<String> queue = new CompileQueue<>(1);
		CompletableFuture<Supplier<String>> future = queue.submit(() -> null);
		queue.runNext();
		assertNull(future.join().get());
	}

	@Test
	void budgetIsAtLeastOne() {
		CompileQueue<String> queue = new CompileQueue<>(0);
		queue.submit(() -> "a");
		assertEquals(1, queue.runNext());
	}
}
