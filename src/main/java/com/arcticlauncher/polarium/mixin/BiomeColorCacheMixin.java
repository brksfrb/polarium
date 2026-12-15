package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.BiomeColorCacheAccess;
import com.arcticlauncher.polarium.BiomeColorGen;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Stores per-{@link Biome} primitive {@code int} foliage, dry-foliage, and
 * base-grass color caches (invalidated on resource-pack colormap reload via
 * {@link BiomeColorGen}). On first miss delegates to vanilla methods so any
 * mod hooking {@code Biome} color getters is preserved, with zero allocations
 * on hits.
 */
@Mixin(Biome.class)
abstract class BiomeColorCacheMixin implements BiomeColorCacheAccess {
	@Shadow
	@Final
	private BiomeSpecialEffects specialEffects;

	@Shadow
	public abstract int getFoliageColor();

	@Shadow
	public abstract int getDryFoliageColor();

	@Shadow
	protected abstract int getBaseGrassColor();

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

	@Override
	public int polarium$foliageColor() {
		int gen = BiomeColorGen.current();
		if (polarium$foliageGen == gen) {
			return polarium$foliageColor;
		}
		int color = this.getFoliageColor();
		polarium$foliageColor = color;
		polarium$foliageGen = gen;
		return color;
	}

	@Override
	public int polarium$dryFoliageColor() {
		int gen = BiomeColorGen.current();
		if (polarium$dryFoliageGen == gen) {
			return polarium$dryFoliageColor;
		}
		int color = this.getDryFoliageColor();
		polarium$dryFoliageColor = color;
		polarium$dryFoliageGen = gen;
		return color;
	}

	@Override
	public int polarium$grassColor(double x, double z) {
		int gen = BiomeColorGen.current();
		int base;
		if (polarium$grassGen == gen) {
			base = polarium$baseGrassColor;
		} else {
			base = this.getBaseGrassColor();
			polarium$baseGrassColor = base;
			polarium$grassGen = gen;
		}
		return this.specialEffects.grassColorModifier().modifyColor(x, z, base);
	}
}
