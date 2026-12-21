//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * One daemon thread that runs compile jobs one after another, so the render thread never waits on one
 * (a driver link that stalls for seconds, or for good, only stalls this thread). {@code init} runs first,
 * on that thread; if it throws, every job fails at once and nothing ever runs on the caller.
 *
 * <p>{@link #submit} never runs the job on the calling thread and never blocks. Any thread.
 */
final class CompileWorker {
	private final ExecutorService executor;
	private volatile Throwable initFailure;
	/** {@link System#nanoTime} when the running job started, 0 while idle. */
	private volatile long runningSince;

	CompileWorker(String name, Runnable init) {
		this.executor = Executors.newSingleThreadExecutor(task -> {
			Thread thread = new Thread(task, name);
			thread.setDaemon(true);
			return thread;
		});
		executor.execute(() -> {
			try {
				init.run();
			} catch (Throwable e) {
				initFailure = e;
			}
		});
	}

	/** Runs {@code job} on the worker; the future fails with the job's exception, or at once if {@code init} failed. */
	<R> CompletableFuture<R> submit(Callable<R> job) {
		CompletableFuture<R> future = new CompletableFuture<>();
		try {
			executor.execute(() -> {
				Throwable failure = initFailure;
				if (failure != null) {
					future.completeExceptionally(new IllegalStateException("the compile thread couldn't start", failure));
					return;
				}
				runningSince = System.nanoTime();
				try {
					future.complete(job.call());
				} catch (Throwable e) {
					future.completeExceptionally(e);
				} finally {
					runningSince = 0;
				}
			});
		} catch (RejectedExecutionException e) {
			future.completeExceptionally(e);
		}
		return future;
	}

	/** How long the job now running has been running, in milliseconds; 0 if idle. */
	long runningMillis() {
		long since = runningSince;
		return since == 0 ? 0 : Math.max(1, (System.nanoTime() - since) / 1_000_000L);
	}
}
//#endif
