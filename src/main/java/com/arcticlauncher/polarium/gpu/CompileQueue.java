//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Compiles that must run on the render thread (26.2 has no way to compile a pipeline anywhere else: its
 * GL calls need the render thread's context and its pipeline caches aren't thread-safe), kept out of the
 * draw path: a compile is only {@link #submit queued} when it's asked for, and {@link #runNext} runs a few
 * of them at a moment the caller picks (the start of a frame, before any render pass opens), never one
 * per asker, so a frame links at most {@code perFrame} programs and drawing never links one.
 *
 * <p>Render thread only.
 */
final class CompileQueue<C> {
	interface Job<C> {
		/** The compiled result, or null if it didn't compile. */
		C compile() throws Exception;
	}

	private record Entry<C>(Job<C> job, CompletableFuture<Supplier<C>> future) {}

	private final ArrayDeque<Entry<C>> queue = new ArrayDeque<>();
	private final int perFrame;

	CompileQueue(int perFrame) {
		this.perFrame = Math.max(1, perFrame);
	}

	/** Queues a compile; the future completes when {@link #runNext} reaches it. Never compiles now. */
	CompletableFuture<Supplier<C>> submit(Job<C> job) {
		CompletableFuture<Supplier<C>> future = new CompletableFuture<>();
		queue.add(new Entry<>(job, future));
		return future;
	}

	/** Runs the oldest queued compiles, at most {@code perFrame}; returns how many ran. */
	int runNext() {
		int ran = 0;
		while (ran < perFrame) {
			Entry<C> entry = queue.poll();
			if (entry == null) {
				break;
			}
			ran++;
			try {
				C result = entry.job().compile();
				entry.future().complete(() -> result);
			} catch (Exception | LinkageError e) {
				entry.future().completeExceptionally(e);
			}
		}
		return ran;
	}

	int pending() {
		return queue.size();
	}
}
//#endif
