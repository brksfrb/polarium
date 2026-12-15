package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.BiomeColorGen;
import net.minecraft.world.level.DryFoliageColor;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.GrassColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidates {@link BiomeColorGen} whenever resource packs reload grass/foliage colormaps. */
@Mixin({FoliageColor.class, GrassColor.class, DryFoliageColor.class})
abstract class ColormapInvalidateMixin {
	@Inject(method = "init", at = @At("TAIL"))
	private static void polarium$invalidateBiomeColors(int[] pixels, CallbackInfo ci) {
		BiomeColorGen.invalidate();
	}
}
