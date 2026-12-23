//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.mojang.blaze3d.systems.GpuDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The game clears its compiled pipelines here (resource and shader reloads), freeing the programs Polarium's
 * twins were compiled to: notes it, so crowds recorded before are recorded again and every twin compiles again.
 */
@Mixin(GpuDevice.class)
abstract class GpuDeviceClearMixin {
	@Inject(method = "clearPipelineCache", at = @At("HEAD"))
	private void polarium$cleared(CallbackInfo ci) {
		com.arcticlauncher.polarium.gpu.GpuBatches.pipelineCacheCleared();
	}
}
//#endif
