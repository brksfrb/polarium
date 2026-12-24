//#if MC >= 1.21.11
package com.arcticlauncher.polarium;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;

/**
 * Thread-local scratch pools for hot allocation sites in worldgen, chunk
 * serialization, and client chunk section visibility meshing.
 */
public final class PolariumPools {
	private static final class DoubleStack {
		double[][] slots = new double[16][];
		int depth;
	}

	private static final class IntScratch {
		int[] blocks; // 4096
		int[] biomes; // 64
	}

	private static final ThreadLocal<DoubleStack> DOUBLE_STACK = ThreadLocal.withInitial(DoubleStack::new);
	private static final ThreadLocal<IntScratch> INT_SCRATCH = ThreadLocal.withInitial(IntScratch::new);
	private static final ThreadLocal<IntArrayFIFOQueue> VIS_QUEUE =
			ThreadLocal.withInitial(() -> new IntArrayFIFOQueue(512));

	private PolariumPools() {}

	/** Reentrant thread-local scratch {@code double[len]} for {@code DensityFunctions$Ap2.fillArray}. */
	public static double[] borrowDouble(int len) {
		DoubleStack st = DOUBLE_STACK.get();
		int d = st.depth++;
		if (d >= st.slots.length) {
			st.slots = java.util.Arrays.copyOf(st.slots, st.slots.length << 1);
		}
		double[] buf = st.slots[d];
		if (buf == null || buf.length != len) {
			buf = new double[len];
			st.slots[d] = buf;
		}
		return buf;
	}

	public static void releaseDouble() {
		DoubleStack st = DOUBLE_STACK.get();
		if (st.depth > 0) {
			st.depth--;
		}
	}

	/** Thread-local scratch {@code int[size]} for {@code PalettedContainer.reencodeContents}. */
	public static int[] borrowReencodeInt(int size) {
		IntScratch sc = INT_SCRATCH.get();
		if (size == 4096) {
			if (sc.blocks == null) {
				sc.blocks = new int[4096];
			}
			return sc.blocks;
		}
		if (size == 64) {
			if (sc.biomes == null) {
				sc.biomes = new int[64];
			}
			return sc.biomes;
		}
		return new int[size];
	}

	/** Thread-local cleared {@link IntArrayFIFOQueue} for {@code VisGraph.floodFill}. */
	public static IntArrayFIFOQueue borrowVisQueue() {
		IntArrayFIFOQueue q = VIS_QUEUE.get();
		q.clear();
		return q;
	}
}
//#endif
