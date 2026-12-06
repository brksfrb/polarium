package com.arcticlauncher.polarium.legacy;

/**
 * How many threads build chunk sections. The game always starts two, whatever the processor, and lets
 * five sections be in flight (being built or waiting for their upload) at once.
 */
public final class ChunkWorkers {
	/**
	 * Half the logical processors less one, between the game's 2 and 4: 3 on 4 cores/8 threads, 4 from
	 * 10 threads up, 2 below 8. Each extra thread costs one more buffer set (10.5 MB off-heap).
	 */
	public static final int THREADS = Flags.BUILDERS
			? Math.max(2, Math.min(4, Integer.getInteger("polarium.builders.threads", Runtime.getRuntime().availableProcessors() / 2 - 1)))
			: 2;

	/** Buffer sets: one per thread plus three waiting for upload, as the game's 2 + 3. */
	public static final int BUFFERS = THREADS + 3;

	private ChunkWorkers() {
	}
}
