package com.arcticlauncher.polarium;

/** Zero-allocation cached primitive color lookups on immutable {@code Biome}. */
public interface BiomeColorCacheAccess {
	int polarium$foliageColor();

	int polarium$dryFoliageColor();

	int polarium$grassColor(double x, double z);
}
