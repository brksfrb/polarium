//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.CompiledSectionMeshSliceAccess;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Invalidates cached {@link CompiledSectionMeshSliceAccess} entries whenever
 * {@link UberGpuBuffer} removes or frees an allocation for a section mesh.
 */
@Mixin(UberGpuBuffer.class)
abstract class UberGpuBufferMixin<T> {
	@Inject(method = {"removeAllocation", "freeAllocation"}, at = @At("HEAD"))
	private void polarium$invalidateRemoved(T key, CallbackInfo ci) {
		if (key instanceof CompiledSectionMeshSliceAccess mesh) {
			mesh.polarium$clearSlices();
		}
	}
}
//#endif
