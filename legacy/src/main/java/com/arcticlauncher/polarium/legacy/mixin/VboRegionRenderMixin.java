package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.RegionBatches;
import com.arcticlauncher.polarium.legacy.VboRegions;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.world.VboChunkRenderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * With region vertex buffers on, the sections' own vertex buffers stay empty: the game's vertex buffer pass
 * (used when Polarium's terrain walk is off) draws the layer from the region buffers instead.
 */
@Mixin(VboChunkRenderManager.class)
abstract class VboRegionRenderMixin {
	@Unique
	private RegionBatches polarium$batches;

	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void polarium$render(RenderLayer layer, CallbackInfo ci) {
		if (!VboRegions.active()) {
			return;
		}
		ci.cancel();
		AbstractManagerAccess access = (AbstractManagerAccess) this;
		if (access.polarium$ready()) {
			if (polarium$batches == null) {
				polarium$batches = new RegionBatches();
			}
			polarium$batches.render(access.polarium$helpers(), layer, access.polarium$viewX(), access.polarium$viewY(), access.polarium$viewZ());
			GlStateManager.clearColor();
			access.polarium$helpers().clear();
		}
	}
}
