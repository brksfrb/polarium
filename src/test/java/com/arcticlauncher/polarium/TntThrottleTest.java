package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class TntThrottleTest {
	@Test
	void explosionSoundsDeduplicateAndCapPerTick() {
		TntThrottle.onClientTick(0);
		// Same 4x4x4 cell: only first sound allowed.
		assertTrue(TntThrottle.allowExplosionSound(10.1, 64.2, -5.3));
		assertFalse(TntThrottle.allowExplosionSound(10.9, 64.8, -5.1));
		// Distinct cells up to MAX_EXPLOSION_SOUNDS.
		int allowed = 1;
		for (int i = 1; i < 100; i++) {
			if (TntThrottle.allowExplosionSound(100 + i * 16.0, 64.0, 0.0)) {
				allowed++;
			}
		}
		assertEquals(TntThrottle.MAX_EXPLOSION_SOUNDS, allowed);
		// Next tick resets the budget.
		TntThrottle.onClientTick(0);
		assertTrue(TntThrottle.allowExplosionSound(10.1, 64.2, -5.3));
	}

	@Test
	void explosionParticlesDeduplicateAndCapPerTick() {
		TntThrottle.onClientTick(0);
		assertTrue(TntThrottle.allowExplosionParticle(0.1, 64.1, 0.1));
		assertFalse(TntThrottle.allowExplosionParticle(0.9, 64.9, 0.9));
		int allowed = 1;
		for (int i = 1; i < 1000; i++) {
			if (TntThrottle.allowExplosionParticle(i * 10.0, 64.0, 0.0)) {
				allowed++;
			}
		}
		assertEquals(TntThrottle.MAX_EXPLOSION_PARTICLES, allowed);
	}

	@Test
	void explosionTrackerCapsPerTick() {
		TntThrottle.onClientTick(0);
		int allowed = 0;
		for (int i = 0; i < 5000; i++) {
			if (TntThrottle.allowExplosionTrack()) {
				allowed++;
			}
		}
		assertEquals(TntThrottle.MAX_EXPLOSION_TRACKED, allowed);
	}

	@Test
	void smokeParticlesStrideUnderMassiveTnt() {
		// Under threshold: all smoke allowed.
		TntThrottle.onClientTick(50);
		for (int id = 0; id < 50; id++) {
			assertTrue(TntThrottle.allowTntSmoke(id, 10));
		}
		// 100,000 TNT: only ~128 smoke particles per tick.
		TntThrottle.onClientTick(100_000);
		int allowed = 0;
		for (int id = 0; id < 100_000; id++) {
			if (TntThrottle.allowTntSmoke(id, 10)) {
				allowed++;
			}
		}
		assertTrue(allowed >= 100 && allowed <= 200, "expected ~128 smoke puffs, got " + allowed);
	}

	@Test
	void stackedTntDeduplicatesWhileKeepingFlashAndNormalGameplayUntouched() {
		// Normal gameplay (<=256 TNT): never culls even at identical coordinates.
		TntThrottle.onClientTick(100);
		TntThrottle.onFrameStart();
		for (int i = 0; i < 100; i++) {
			assertTrue(TntThrottle.allowTntRender(10.0, 64.0, 10.0, 40));
		}

		// Massive TNT pile (50,000 TNT): stacked TNT in same 2x2x2 cell collapses,
		// while flashing vs non-flashing remain distinct.
		TntThrottle.onClientTick(50_000);
		TntThrottle.onFrameStart();
		assertTrue(TntThrottle.allowTntRender(10.1, 64.1, 10.1, 10)); // flashBit = (10/5)&1 = 0
		assertFalse(TntThrottle.allowTntRender(10.4, 64.4, 10.4, 11)); // same cell, same flashBit = 0
		assertTrue(TntThrottle.allowTntRender(10.4, 64.4, 10.4, 15)); // same cell, flashBit = 1
		assertFalse(TntThrottle.allowTntRender(10.2, 64.2, 10.2, 16)); // same cell, flashBit = 1

		// Next frame resets O(1) without clearing.
		TntThrottle.onFrameStart();
		assertTrue(TntThrottle.allowTntRender(10.1, 64.1, 10.1, 10));
	}

	@Test
	void renderedTntRespectsPerFrameCap() {
		TntThrottle.onClientTick(100_000);
		TntThrottle.onFrameStart();
		int allowed = 0;
		for (int i = 0; i < 20_000; i++) {
			if (TntThrottle.allowTntRender(i * 4.0, 64.0, 0.0, 40)) {
				allowed++;
			}
		}
		assertEquals(TntThrottle.MAX_RENDERED_TNT, allowed);
	}
}
