package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class TntThrottleTest {
	@Test
	void explosionSoundsDeduplicateAndCapPerTick() {
		TntThrottle.onClientTick(0);
		assertTrue(TntThrottle.allowExplosionSound(10.1, 64.2, -5.3));
		assertFalse(TntThrottle.allowExplosionSound(10.9, 64.8, -5.1));
		int allowed = 1;
		for (int i = 1; i < 100; i++) {
			if (TntThrottle.allowExplosionSound(100 + i * 16.0, 64.0, 0.0)) {
				allowed++;
			}
		}
		assertEquals(TntThrottle.MAX_EXPLOSION_SOUNDS, allowed);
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
		TntThrottle.onClientTick(50);
		for (int id = 0; id < 50; id++) {
			assertTrue(TntThrottle.allowTntSmoke(id, 10));
		}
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
	void fullClientPhysicsTickStridesOnlyAboveThreshold() {
		TntThrottle.onClientTick(500);
		for (int id = 0; id < 500; id++) {
			assertTrue(TntThrottle.allowTntFullTick(id));
		}
		TntThrottle.onClientTick(100_000);
		int full = 0;
		for (int id = 0; id < 100_000; id++) {
			if (TntThrottle.allowTntFullTick(id)) {
				full++;
			}
		}
		assertTrue(full >= 800 && full <= 1300, "expected ~1024 full physics ticks, got " + full);
	}
}
