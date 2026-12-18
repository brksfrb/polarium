package com.arcticlauncher.polarium;

import java.util.Arrays;

/**
 * Keeps client FPS smooth during massive multiplayer TNT explosions (hundreds
 * of thousands or millions of TNT) without hiding or capping visible TNT.
 *
 * <p>Normal gameplay (1–128 primed TNT, a handful of explosions per tick, 1–2
 * nearby chunk rebuilds per frame) is completely untouched. Under heavy
 * multiplayer explosion storms:
 * <ul>
 *   <li>Explosion sounds and burst particles from {@code ClientboundExplodePacket}
 *       are spatially deduplicated and capped per tick (player knockback is
 *       always applied unchanged).</li>
 *   <li>{@code ClientExplosionTracker} entries are capped per tick so its
 *       weighted sampling stays O(1) instead of O(512 * N).</li>
 *   <li>Primed TNT smoke particles are strided when >128 TNT are active.</li>
 *   <li>When >2,048 client-side PrimedTnt are active, excess TNT run a minimal
 *       fuse-only client tick instead of running full block collision and
 *       section-move physics 200,000 times per tick.</li>
 *   <li>Excess synchronous nearby chunk section rebuilds spill onto async
 *       chunk workers instead of stalling the render thread.</li>
 * </ul>
 *
 * <p>Disable with {@code -Dpolarium.fastTnt=false}.
 */
public final class TntThrottle {
	public static final boolean ON = !"false".equals(System.getProperty("polarium.fastTnt"));
	public static final int MAX_EXPLOSION_SOUNDS = Integer.getInteger("polarium.maxExplosionSounds", 8);
	public static final int MAX_EXPLOSION_PARTICLES = Integer.getInteger("polarium.maxExplosionParticles", 64);
	public static final int MAX_EXPLOSION_TRACKED = Integer.getInteger("polarium.maxExplosionTracked", 512);
	public static final int MAX_SYNC_SECTION_COMPILES = Integer.getInteger("polarium.maxSyncSectionCompiles", 2);
	public static final long MAX_SYNC_COMPILE_NANOS = Integer.getInteger("polarium.maxSyncCompileMs", 2) * 1_000_000L;

	/** Below this many primed TNT, every TNT emits its vanilla smoke puff every tick. */
	static final int SMOKE_THRESHOLD = 128;
	/** Above this many client-side primed TNT, excess TNT run a fuse-only tick instead of full block collision. */
	static final int FULL_TICK_THRESHOLD = 2048;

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
	private static volatile int fullTickStride = 1;

	private TntThrottle() {}

	/** Called once per client tick (at the start of ClientLevel.tickEntities) with the previous tick's PrimedTnt count. */
	public static void onClientTick(int prevPrimedTntCount) {
		int nextGen = tickGen + 1;
		if ((nextGen & 0xFFFFF) == 0) {
			nextGen = 1;
			Arrays.fill(SOUND_CELLS, 0L);
			Arrays.fill(PARTICLE_CELLS, 0L);
		}
		tickGen = nextGen;
		explosionSoundsThisTick = 0;
		explosionParticlesThisTick = 0;
		explosionTrackedThisTick = 0;
		liveTntCount = prevPrimedTntCount;
		smokeStride = prevPrimedTntCount <= SMOKE_THRESHOLD ? 1 : Math.max(1, prevPrimedTntCount / SMOKE_THRESHOLD);
		fullTickStride = prevPrimedTntCount <= FULL_TICK_THRESHOLD ? 1 : Math.max(1, prevPrimedTntCount / 1024);
	}

	/** Kept for frame hook compatibility. */
	public static void onFrameStart() {}

	/** Whether a client-side PrimedTnt should run full physics (move/collide/fluid) or a minimal fuse-only tick. */
	public static boolean allowTntFullTick(int entityId) {
		if (!ON) {
			return true;
		}
		int stride = fullTickStride;
		return stride <= 1 || ((entityId & Integer.MAX_VALUE) % stride) == 0;
	}

	/** Whether this explosion packet should play its local sound (deduplicated per 4x4x4 cell and capped per tick). */
	public static boolean allowExplosionSound(double x, double y, double z) {
		if (!ON) {
			return true;
		}
		if (explosionSoundsThisTick >= MAX_EXPLOSION_SOUNDS) {
			return false;
		}
		long fp = packCell(floorDiv(x, 4.0), floorDiv(y, 4.0), floorDiv(z, 4.0));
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
		long fp = packCell(floorDiv(x, cellSize), floorDiv(y, cellSize), floorDiv(z, cellSize));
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

	public static int liveTntCount() {
		return liveTntCount;
	}

	private static int floorDiv(double v, double cellSize) {
		return (int) Math.floor(v / cellSize);
	}

	private static long packCell(int cx, int cy, int cz) {
		long k = (((long) cx & 0x1FFFFFL) << 22)
				^ (((long) cz & 0x1FFFFFL) << 1)
				^ (((long) cy & 0xFFFL) << 32);
		k ^= (k >>> 23);
		k *= 0x2127599BF4325C37L;
		k ^= (k >>> 27);
		return k & 0xFFFFFFFFFFFL;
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
