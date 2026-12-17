package com.arcticlauncher.polarium;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Who does each item of a batch handed to the helpers: a helper or the
 * caller, never both, and a helper's result is kept only while the caller is
 * still waiting for it.
 *
 * A helper {@link #claim}s an item, works it out, then {@link #publish}es
 * the result. When the caller stops waiting (all done, or it gave up after a
 * time-out), it {@link #settle}s every item: a finished one gives its result;
 * one no helper has started becomes the caller's to do ({@link #MINE}); one a
 * helper is still working on is {@link #ABANDONED}: the caller leaves it
 * alone (it would race with the helper) and the helper's result, if it ever
 * comes, is dropped. A claims object a helper may still be working in is
 * never {@link #reset}: the caller takes a new one.
 */
public final class Claims {
	private static final int FREE = 0;
	private static final int RUNNING = 1;
	private static final int PUBLISHING = 2;
	/** Settled: a helper's result is in. */
	public static final int DONE = 3;
	/** Settled: no helper started it; the caller does it. */
	public static final int MINE = 4;
	/** Settled: a helper was still on it; nobody does it now. */
	public static final int ABANDONED = 5;

	private final AtomicIntegerArray state;
	private final Object[] results;

	public Claims(int capacity) {
		this.state = new AtomicIntegerArray(capacity);
		this.results = new Object[capacity];
	}

	public int capacity() {
		return results.length;
	}

	/** Every item free again, results cleared. Only once no helper can touch this any more. */
	public void reset(int count) {
		for (int i = 0; i < count; i++) {
			state.set(i, FREE);
			results[i] = null;
		}
	}

	/** Helper: take item {@code i}; false if someone else has it. */
	public boolean claim(int i) {
		return state.compareAndSet(i, FREE, RUNNING);
	}

	/** Helper: the result of a claimed item; false (and dropped) if the caller gave up on it. */
	public boolean publish(int i, Object result) {
		if (!state.compareAndSet(i, RUNNING, PUBLISHING)) {
			return false;
		}
		results[i] = result;
		state.set(i, DONE);
		return true;
	}

	/**
	 * Caller: who has item {@code i} now that it stopped waiting: {@link #DONE}
	 * (see {@link #result}), {@link #MINE} or {@link #ABANDONED}. Settling
	 * again gives the same answer.
	 */
	public int settle(int i) {
		while (true) {
			switch (state.get(i)) {
				case FREE -> {
					if (state.compareAndSet(i, FREE, MINE)) {
						return MINE;
					}
				}
				case RUNNING -> {
					if (state.compareAndSet(i, RUNNING, ABANDONED)) {
						return ABANDONED;
					}
				}
				// A helper is storing its result: one array write away.
				case PUBLISHING -> Thread.onSpinWait();
				default -> {
					return state.get(i);
				}
			}
		}
	}

	/** A {@link #DONE} item's result. */
	public Object result(int i) {
		return results[i];
	}

	/** Caller: forget a result once used (so the array holds nothing past the frame). */
	public void clear(int i) {
		results[i] = null;
	}

	/** How many results are held (for tests: none past a frame). */
	int held() {
		int n = 0;
		for (Object result : results) {
			if (result != null) {
				n++;
			}
		}
		return n;
	}
}
