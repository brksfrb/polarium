package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.BiomeColorCacheAccess;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Routes vanilla grass/foliage {@link ColorResolver} lookups inside
 * {@link ClientLevel#calculateBlockTint} through {@link BiomeColorCacheAccess}
 * for zero-allocation chunk tinting while preserving resolver identity and
 * custom modded resolvers.
 */
@Mixin(ClientLevel.class)
abstract class BiomeColorsMixin {
	@Redirect(method = "calculateBlockTint", require = 0,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/ColorResolver;getColor(Lnet/minecraft/world/level/biome/Biome;DD)I"))
	private int polarium$cachedBiomeTint(ColorResolver resolver, Biome biome, double x, double z) {
		if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) {
			return ((BiomeColorCacheAccess) (Object) biome).polarium$foliageColor();
		}
		if (resolver == BiomeColors.GRASS_COLOR_RESOLVER) {
			return ((BiomeColorCacheAccess) (Object) biome).polarium$grassColor(x, z);
		}
		if (resolver == BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER) {
			return ((BiomeColorCacheAccess) (Object) biome).polarium$dryFoliageColor();
		}
		return resolver.getColor(biome, x, z);
	}
}
