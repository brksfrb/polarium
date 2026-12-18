package com.arcticlauncher.polarium;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Keeps client FPS smooth during massive multiplayer TNT explosions (hundreds
 * of thousands or millions of TNT).
 *
 * <p>Normal gameplay (1–256 primed TNT, a handful of explosions per tick, 1–2
 * nearby chunk rebuilds per frame) is completely untouched. Under heavy
 * multiplayer explosion storms:
 * <ul>
 *   <li>Explosion sounds and burst particles from {@code ClientboundExplodePacket}
 *       are spatially deduplicated and capped per tick (player knockback is
 *       always applied unchanged).</li>
 *   <li>{@code ClientExplosionTracker} entries are capped per tick so its
 *       weighted sampling stays O(1) instead of O(512 * N).</li>
 *   <li>Primed TNT smoke particles are strided when hundreds or thousands of
 *       TNT are active, avoiding tens of thousands of immediately-evicted
 *       particle allocations per tick.</li>
 *   <li>Stacked/overlapping visible primed TNT cubes are spatially deduplicated
 *       via a lock-free generational hash table (zero per-frame clearing,
 *       thread-safe for parallel extraction) with an adaptive cell size and
 *       per-frame render cap.</li>
 *   <li>Excess synchronous nearby chunk section rebuilds in a single frame
 *       spill onto the background async chunk workers instead of stalling the
 *       render thread.</li>
 * </ul>
 *
 * <p>Disable with {@code -Dpolarium.fastTnt=false}.
 */
public final class TntThrottle {
	public static final boolean ON = !"false".equals(System.getProperty("polarium.fastTnt"));
	public static final int MAX_EXPLOSION_SOUNDS = Integer.getInteger("polarium.maxExplosionSounds", 8);
	public static final int MAX_EXPLOSION_PARTICLES = Integer.getInteger("polarium.maxExplosionParticles", 64);
	public static final int MAX_EXPLOSION_TRACKED = Integer.getInteger("polarium.maxExplosionTracked", 512);
	public static final int MAX_RENDERED_TNT = Integer.getInteger("polarium.maxRenderedTnt", 4096);
	public static final int MAX_SYNC_SECTION_COMPILES = Integer.getInteger("polarium.maxSyncSectionCompiles", 2);
	public static final long MAX_SYNC_COMPILE_NANOS = Integer.getInteger("polarium.maxSyncCompileMs", 2) * 1_000_000L;

	/** Below this many primed TNT in the level, zero TNT entities are ever culled. */
	static final int DEDUP_THRESHOLD = 256;
	/** Below this many primed TNT, every TNT emits its vanilla smoke puff every tick. */
	static final int SMOKE_THRESHOLD = 128;

	// Per-tick explosion dedup (render/client thread only).
	private static final int SOUND_SLOTS = 256;
	private static final int SOUND_MASK = SOUND_SLOTS - 1;
	private static final long[] SOUND_CELLS = new long[SOUND_SLOTS];

	private static final int PARTICLE_SLOTS = 1024;
	private static final int PARTICLE_MASK = PARTICLE_SLOTS - 1;
	private static final long[] PARTICLE_CELLS = new long[PARTICLE_SLOTS];

	private static int tickGen = 1;
	private static int explosionSoundsThisTick;
	private static int explosionParticlesThisTick;
	private static int explosionTrackedThisTick;

	private static volatile int liveTntCount;
	private static volatile int smokeStride = 1;

	// Per-frame spatial dedup for visible PrimedTnt (thread-safe for ParallelExtract).
	private static final int RENDER_SLOTS = 16384;
	private static final int RENDER_MASK = RENDER_SLOTS - 1;
	private static final AtomicLongArray RENDER_CELLS = new AtomicLongArray(RENDER_SLOTS);
	private static volatile int frameGen = 1;
	private static final AtomicInteger RENDERED_THIS_FRAME = new AtomicInteger();

	private TntThrottle() {}

	/** Called once per client tick (at the start of ClientLevel.tickEntities) with the previous tick's PrimedTnt count. */
	public static void onClientTick(int prevPrimedTntCount) {
		int nextGen = tickGen + 1;
		if ((nextGen & 0xFFFFF) == 0) {
			nextGen = 1;
			java.util.Arrays.fill(SOUND_CELLS, 0L);
			java.util.Arrays.fill(PARTICLE_CELLS, 0L);
		}
		tickGen = nextGen;
		explosionSoundsThisTick = 0;
		explosionParticlesThisTick = 0;
		explosionTrackedThisTick = 0;
		liveTntCount = prevPrimedTntCount;
		smokeStride = prevPrimedTntCount <= SMOKE_THRESHOLD ? 1 : Math.max(1, prevPrimedTntCount / SMOKE_THRESHOLD);
	}

	/** Called once per frame before entity extraction begins. */
	public static void onFrameStart() {
		int nextGen = frameGen + 1;
		if ((nextGen & 0xFFFFF) == 0) {
			nextGen = 1;
			for (int i = 0; i < RENDER_SLOTS; i++) {
				RENDER_CELLS.set(i, 0L);
			}
		}
		frameGen = nextGen;
		RENDERED_THIS_FRAME.set(0);
	}

	/** Whether this explosion packet should play its local sound (deduplicated per 4x4x4 cell and capped per tick). */
	public static boolean allowExplosionSound(double x, double y, double z) {
		if (!ON) {
			return true;
		}
		if (explosionSoundsThisTick >= MAX_EXPLOSION_SOUNDS) {
			return false;
		}
		long fp = packCell(floorDiv(x, 4.0), floorDiv(y, 4.0), floorDiv(z, 4.0), 0);
		if (!claimSingleThread(SOUND_CELLS, SOUND_MASK, tickGen, fp)) {
			return false;
		}
		explosionSoundsThisTick++;
		return true;
	}

	/** Whether this explosion packet should spawn its main explosion particle (deduplicated spatially and capped per tick). */
	public static boolean allowExplosionParticle(double x, double y, double z) {
		if (!ON) {
			return true;
		}
		if (explosionParticlesThisTick >= MAX_EXPLOSION_PARTICLES) {
			return false;
		}
		double cellSize = explosionParticlesThisTick < 32 ? 2.0 : 4.0;
		long fp = packCell(floorDiv(x, cellSize), floorDiv(y, cellSize), floorDiv(z, cellSize), 0);
		if (!claimSingleThread(PARTICLE_CELLS, PARTICLE_MASK, tickGen, fp)) {
			return false;
		}
		explosionParticlesThisTick++;
		return true;
	}

	/** Whether this explosion packet should be added to ClientExplosionTracker (capped per tick for O(1) sampling). */
	public static boolean allowExplosionTrack() {
		if (!ON) {
			return true;
		}
		if (explosionTrackedThisTick >= MAX_EXPLOSION_TRACKED) {
			return false;
		}
		explosionTrackedThisTick++;
		return true;
	}

	/** Whether a PrimedTnt should emit its per-tick smoke puff (strided when >128 TNT are active). */
	public static boolean allowTntSmoke(int entityId, int tickCount) {
		if (!ON) {
			return true;
		}
		int stride = smokeStride;
		return stride <= 1 || (((entityId + tickCount) & Integer.MAX_VALUE) % stride) == 0;
	}

	/**
	 * Whether an in-frustum PrimedTnt should be extracted and drawn this frame.
	 * Deduplicates stacked/overlapping TNT within an adaptive voxel cell (keeping
	 * flashing and non-flashing cubes distinct) and enforces a per-frame cap.
	 */
	public static boolean allowTntRender(double x, double y, double z, int fuse) {
		if (!ON) {
			return true;
		}
		int live = liveTntCount;
		if (live <= DEDUP_THRESHOLD) {
			return true;
		}
		if (RENDERED_THIS_FRAME.get() >= MAX_RENDERED_TNT) {
			return false;
		}
		int cx, cy, cz;
		if (live <= 2048) {
			cx = (int) Math.floor(x * 2.0);
			cy = (int) Math.floor(y * 2.0);
			cz = (int) Math.floor(z * 2.0);
		} else if (live <= 16384) {
			cx = (int) Math.floor(x);
			cy = (int) Math.floor(y);
			cz = (int) Math.floor(z);
		} else {
			cx = (int) Math.floor(x * 0.5);
			cy = (int) Math.floor(y * 0.5);
			cz = (int) Math.floor(z * 0.5);
		}
		int flashBit = ((fuse / 5) & 1);
		long fp = packCell(cx, cy, cz, flashBit);
		int gen = frameGen;
		long tagged = ((long) (gen & 0xFFFFF) << 44) | fp;
		int slot0 = mixSlot(fp) & RENDER_MASK;
		int slot1 = (slot0 + 1) & RENDER_MASK;
		long cur0 = RENDER_CELLS.get(slot0);
		if (cur0 == tagged) {
			return false;
		}
		long cur1 = RENDER_CELLS.get(slot1);
		if (cur1 == tagged) {
			return false;
		}
		// Claim an empty/stale slot if available, else replace slot0 (2-way set-associative).
		int targetSlot = ((int) (cur0 >>> 44) != (gen & 0xFFFFF)) ? slot0
				: ((int) (cur1 >>> 44) != (gen & 0xFFFFF)) ? slot1 : slot0;
		long expected = targetSlot == slot0 ? cur0 : cur1;
		if (!RENDER_CELLS.compareAndSet(targetSlot, expected, tagged)) {
			// Another thread wrote concurrently; check if it wrote the exact same cell.
			if (RENDER_CELLS.get(targetSlot) == tagged) {
				return false;
			}
		}
		return RENDERED_THIS_FRAME.incrementAndGet() <= MAX_RENDERED_TNT;
	}

	/** Current live PrimedTnt count reported on the last client tick. */
	public static int liveTntCount() {
		return liveTntCount;
	}

	private static int floorDiv(double v, double cellSize) {
		return (int) Math.floor(v / cellSize);
	}

	/** Packs 3 cell coordinates and a 1-bit flag into a 44-bit fingerprint. */
	private static long packCell(int cx, int cy, int cz, int flag) {
		long k = (((long) cx & 0x1FFFFFL) << 22)
				^ (((long) cz & 0x1FFFFFL) << 1)
				^ (((long) cy & 0xFFFL) << 32)
				^ (flag & 1L);
		// Mix bits so neighboring coordinates distribute well across hash slots.
		k ^= (k >>> 23);
		k *= 0x2127599BF4325C37L;
		k ^= (k >>> 27);
		return k & 0xFFFFFFFFFFFL; // 44 bits
	}

	private static int mixSlot(long fp) {
		return (int) (fp ^ (fp >>> 16) ^ (fp >>> 32));
	}

	private static boolean claimSingleThread(long[] table, int mask, int gen, long fp) {
		long tagged = ((long) (gen & 0xFFFFF) << 44) | fp;
		int slot0 = mixSlot(fp) & mask;
		int slot1 = (slot0 + 1) & mask;
		long cur0 = table[slot0];
		if (cur0 == tagged) {
			return false;
		}
		long cur1 = table[slot1];
		if (cur1 == tagged) {
			return false;
		}
		if ((int) (cur0 >>> 44) != (gen & 0xFFFFF)) {
			table[slot0] = tagged;
		} else {
			table[slot1] = tagged;
		}
		return true;
	}
}
