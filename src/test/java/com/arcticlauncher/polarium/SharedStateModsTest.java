package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Parallel state making steps aside only for the mods that can't take it. */
class SharedStateModsTest {
	@Test
	void healthIndicatorsTurnsItOff() {
		assertTrue(SharedStateMods.any(Set.of("healthindicators", "sodium")::contains));
	}

	@Test
	void modelModsStillTurnItOff() {
		assertTrue(SharedStateMods.any("entity_model_features"::equals));
		assertTrue(SharedStateMods.any("figura"::equals));
	}

	@Test
	void staysOnWithoutThem() {
		assertFalse(SharedStateMods.any(id -> false));
		assertFalse(SharedStateMods.any(Set.of("sodium", "iris", "entity_texture_features", "polarium")::contains));
	}
}
