//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.TerrainMultiDraw;
import com.mojang.blaze3d.textures.GpuSampler;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Routes multi-draw-prepared chunk sections through {@link TerrainMultiDraw}. */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsToRenderMixin {
	@Inject(method = "renderGroup", at = @At("HEAD"), cancellable = true)
	private void polarium$multiDrawRenderGroup(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo ci) {
		if (TerrainMultiDraw.renderGroup((ChunkSectionsToRender) (Object) this, group, sampler)) {
			ci.cancel();
		}
	}
}
//#endif
