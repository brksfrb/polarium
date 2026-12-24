package com.arcticlauncher.polarium;

import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Vanilla's {@code BlockableEventLoop.pollTask} does {@code peek()} and later {@code remove()} on its pending
 * queue. The sound engine's executor has its queue cleared ({@code dropAllTasks}) by another thread on a
 * sound reload or device change, while its own thread may sit between those two calls: {@code remove()} then
 * finds the queue empty and throws {@link java.util.NoSuchElementException}, killing the game (Crash #1211).
 */
public final class SoundTasks {
	private SoundTasks() {}

	/**
	 * {@code pollTask} without the race. The peeked task is only run if this call also takes it off the queue
	 * ({@code remove(Object)} is atomic on the concurrent queue): if the queue was cleared in between, the task was
	 * dropped on purpose and nothing runs. Never runs a task twice, never runs a dropped one.
	 *
	 * @return true if a task ran, as {@code pollTask} does
	 */
	public static <R> boolean poll(Queue<R> pending, boolean runAll, Predicate<R> shouldRun, Consumer<R> run) {
		R task = pending.peek();
		if (task == null) {
			return false;
		}
		if (!runAll && !shouldRun.test(task)) {
			return false;
		}
		if (!pending.remove(task)) {
			return false;
		}
		run.accept(task);
		return true;
	}
}
