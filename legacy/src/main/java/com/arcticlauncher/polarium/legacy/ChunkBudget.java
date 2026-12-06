package com.arcticlauncher.polarium.legacy;

/**
 * How much of a frame goes to finished chunk sections. The game allows a quarter of a frame at the
 * frame rate it is aiming for, but counts it from the start of the frame: the tick, the sky and the
 * terrain walk come out of it first, and what is usually left is nothing. Then one layer is uploaded
 * and one section is queued for building per frame, and at 30 FPS a world that arrived in two seconds
 * takes twenty to appear.
 *
 * Here uploads get a quarter of the frame time the game is actually running at, counted from the moment
 * uploading starts, and never less than the game's own limit. Queueing sections for the builder threads
 * (a few microseconds each) is not timed at all; the builder's queue of 100 bounds it. Client thread only.
 */
public final class ChunkBudget {
	/** Frames longer than this count as this long (a quarter is then 12.5 ms). */
	private static final long LONGEST_FRAME_NANOS = 50_000_000L;

	private static long lastFrame;
	private static long frameNanos;

	private ChunkBudget() {
	}

	/** The time uploads may run until this frame, given the game's own limit. */
	public static long uploadLimit(long gameLimit) {
		long now = System.nanoTime();
		long since = now - lastFrame;
		lastFrame = now;
		if (!Flags.CHUNK_BUDGET) {
			return gameLimit;
		}
		if (since > 0) {
			// Half the new measurement: one long frame (a tick with many chunks) does not set the pace.
			frameNanos = (frameNanos + Math.min(since, LONGEST_FRAME_NANOS)) / 2;
		}
		return Math.max(gameLimit, now + frameNanos / 4);
	}
}
