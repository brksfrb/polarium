package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** EntityCollideMixin is skipped only with Moonrise; other mixins are unaffected. */
class PolariumMixinsTest {
	@Test
	void collideSkippedOnlyWithMoonrise() {
		assertTrue(PolariumMixins.skipsEntityCollide(true));
		assertFalse(PolariumMixins.skipsEntityCollide(false));
	}

	@Test
	void chunkPrepSkippedOnlyWithSodium() {
		assertTrue(PolariumMixins.skipsChunkPrep(true));
		assertFalse(PolariumMixins.skipsChunkPrep(false));
	}

	@Test
	void otherMixinsStillApplyWithoutMoonrise() {
		PolariumMixins plugin = new PolariumMixins();
		assertTrue(plugin.shouldApplyMixin("net.minecraft.world.entity.Entity", "x.mixin.SomeOtherMixin"));
	}
}
