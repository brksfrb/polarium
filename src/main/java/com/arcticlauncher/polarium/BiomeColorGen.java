package com.arcticlauncher.polarium;

/**
 * Generation counter bumped whenever grass/foliage colormaps are reloaded
 * (resource pack switch), keeping per-{@code Biome} primitive color caches
 * exact while avoiding {@code Optional.orElseGet} + {@code Integer} boxing
 * during chunk meshing.
 */
public final class BiomeColorGen {
	private static volatile int generation = 1;

	private BiomeColorGen() {}

	public static int current() {
		return generation;
	}

	public static void invalidate() {
		generation++;
	}
}
