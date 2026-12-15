package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.BiomeColorGen;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Caches primitive {@code int} foliage, dry-foliage, and base-grass colors on
 * each immutable {@link Biome}, eliminating {@code Optional.orElseGet} lambda
 * and {@code Integer} boxing allocations on every leaf/grass block during chunk
 * meshing. Automatically refreshes when resource packs reload colormaps.
 */
@Mixin(Biome.class)
abstract class BiomeColorCacheMixin {
	@Unique
	private int polarium$foliageGen;
	@Unique
	private int polarium$foliageColor;

	@Unique
	private int polarium$dryFoliageGen;
	@Unique
	private int polarium$dryFoliageColor;

	@Unique
	private int polarium$grassGen;
	@Unique
	private int polarium$baseGrassColor;

	@WrapMethod(method = "getFoliageColor")
	private int polarium$cachedFoliageColor(Operation<Integer> original) {
		int gen = BiomeColorGen.current();
		if (polarium$foliageGen == gen) {
			return polarium$foliageColor;
		}
		int color = original.call();
		polarium$foliageColor = color;
		polarium$foliageGen = gen;
		return color;
	}

	@WrapMethod(method = "getDryFoliageColor")
	private int polarium$cachedDryFoliageColor(Operation<Integer> original) {
		int gen = BiomeColorGen.current();
		if (polarium$dryFoliageGen == gen) {
			return polarium$dryFoliageColor;
		}
		int color = original.call();
		polarium$dryFoliageColor = color;
		polarium$dryFoliageGen = gen;
		return color;
	}

	@WrapMethod(method = "getBaseGrassColor")
	private int polarium$cachedBaseGrassColor(Operation<Integer> original) {
		int gen = BiomeColorGen.current();
		if (polarium$grassGen == gen) {
			return polarium$baseGrassColor;
		}
		int color = original.call();
		polarium$baseGrassColor = color;
		polarium$grassGen = gen;
		return color;
	}
}
