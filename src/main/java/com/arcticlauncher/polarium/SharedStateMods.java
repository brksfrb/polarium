package com.arcticlauncher.polarium;

import java.util.List;
import java.util.function.Predicate;

/**
 * Mods that keep something of their own, in a place shared by all entities,
 * while the game makes an entity's render state. That is only safe on one
 * thread, so with any of them installed Polarium makes the states on the
 * render thread, as the game does.
 */
public final class SharedStateMods {
	/** Fabric mod ids. */
	static final List<String> IDS = List.of(
			// Entity Model Features, Figura: what they work out for an entity sits in shared fields.
			"entity_model_features",
			"figura",
			// Health Indicators: LivingEntityRenderer.extractRenderState puts every state in one static
			// WeakHashMap. Written from several threads the map's chains break, and the next put or get
			// loops forever: the game freezes (crashes 952, 957).
			"healthindicators");

	private SharedStateMods() {}

	/** Whether any of them is installed, going by {@code loaded} (a mod id is loaded or not). */
	public static boolean any(Predicate<String> loaded) {
		for (String id : IDS) {
			if (loaded.test(id)) {
				return true;
			}
		}
		return false;
	}
}
