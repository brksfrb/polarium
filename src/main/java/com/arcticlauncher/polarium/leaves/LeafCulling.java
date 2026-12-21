package com.arcticlauncher.polarium.leaves;

/**
 * Smart leaf culling: which faces between two leaf blocks are deep enough inside the foliage to skip.
 * Pure (no game classes), so the rule can be tested without the game; the game side only supplies
 * {@link Blocks}.
 *
 * <p>The face of leaf block A that points in direction {@code dir} at a neighbouring leaf block B is
 * skipped when A and the {@code depth - 1} blocks behind it (A, A-dir, A-2dir, ...) are all leaves or
 * opaque full cubes. Anything else along that ray (air, glass, a slab, a world edge, a section the
 * game hasn't loaded) keeps the face. A face towards anything that isn't a leaf is never touched.
 * With {@code depth} 1 that is every face between two leaves, like Fast leaves; with 2, two outer
 * layers of leaves keep all their faces.
 *
 * <p>Opaque full cubes (logs, dirt, ...) in the ray count as hiding the face: whatever is behind
 * leaf A can't be seen through them, so a face in front of them is inside the foliage.
 */
public final class LeafCulling {
	/** Air, any non-leaf block that isn't an opaque full cube, and anything outside the world. */
	public static final int OPEN = 0;
	/** A leaf block. */
	public static final int LEAF = 1;
	/** An opaque full cube that isn't a leaf. */
	public static final int OPAQUE = 2;

	public static final int MIN_DEPTH = 1;
	public static final int MAX_DEPTH = 4;
	public static final int DEFAULT_DEPTH = 2;

	private LeafCulling() {}

	/** What is at a block position; must answer {@link #OPEN} for positions it can't read. */
	public interface Blocks {
		int kindAt(int x, int y, int z);
	}

	/**
	 * Whether the face of the leaf block at (ax, ay, az) pointing along (dx, dy, dz) (a unit step) is
	 * drawn. {@code vanillaDraws} is what the game decided: a face it skips (Fast leaves, a hidden
	 * face) stays skipped, so Fast leaves are never changed.
	 */
	public static boolean draws(boolean vanillaDraws, Blocks blocks, int ax, int ay, int az, int dx, int dy, int dz, int depth) {
		return vanillaDraws && !hidden(blocks, ax, ay, az, dx, dy, dz, depth);
	}

	/** True when the face is inside the foliage (see the class comment). */
	public static boolean hidden(Blocks blocks, int ax, int ay, int az, int dx, int dy, int dz, int depth) {
		if (blocks.kindAt(ax + dx, ay + dy, az + dz) != LEAF) {
			return false;
		}
		int steps = clampDepth(depth);
		for (int i = 0; i < steps; i++) {
			int kind = blocks.kindAt(ax - i * dx, ay - i * dy, az - i * dz);
			if (i == 0 ? kind != LEAF : kind != LEAF && kind != OPAQUE) {
				return false;
			}
		}
		return true;
	}

	public static int clampDepth(int depth) {
		return depth < MIN_DEPTH ? MIN_DEPTH : Math.min(depth, MAX_DEPTH);
	}

	/** A depth from a JVM argument: clamped to 1..4; missing or not a number gives the default. */
	public static int parseDepth(String raw) {
		if (raw == null) {
			return DEFAULT_DEPTH;
		}
		try {
			return clampDepth(Integer.parseInt(raw.trim()));
		} catch (NumberFormatException e) {
			try {
				// "3.0", "1e0": a number, just not an integer; round it, and an out of range one clamps.
				double value = Double.parseDouble(raw.trim());
				return Double.isNaN(value) ? DEFAULT_DEPTH : clampDepth((int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.round(value))));
			} catch (NumberFormatException again) {
				return DEFAULT_DEPTH;
			}
		}
	}
}
