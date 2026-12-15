//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.CompiledSectionMeshSliceAccess;
import java.util.Arrays;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caches {@link SectionRenderDispatcher.RenderSectionBufferSlice} per
 * {@link ChunkSectionLayer} on each {@link CompiledSectionMesh} and invalidates
 * whenever vertex/index buffers are uploaded or closed.
 */
@Mixin(CompiledSectionMesh.class)
abstract class CompiledSectionMeshMixin implements CompiledSectionMeshSliceAccess {
	@Unique
	private static final int POLARIUM$LAYER_COUNT = ChunkSectionLayer.values().length;

	@Unique
	private final SectionRenderDispatcher.@Nullable RenderSectionBufferSlice[] polarium$slices =
			new SectionRenderDispatcher.RenderSectionBufferSlice[POLARIUM$LAYER_COUNT];

	@Override
	public SectionRenderDispatcher.@Nullable RenderSectionBufferSlice polarium$getSlice(int layerOrdinal) {
		return polarium$slices[layerOrdinal];
	}

	@Override
	public void polarium$setSlice(int layerOrdinal, SectionRenderDispatcher.@Nullable RenderSectionBufferSlice slice) {
		polarium$slices[layerOrdinal] = slice;
	}

	@Override
	public void polarium$clearSlices() {
		Arrays.fill(polarium$slices, null);
	}

	@Inject(method = {"setVertexBufferUploaded", "setIndexBufferUploaded"}, at = @At("HEAD"))
	private void polarium$invalidateLayer(ChunkSectionLayer layer, CallbackInfo ci) {
		polarium$slices[layer.ordinal()] = null;
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void polarium$invalidateAll(CallbackInfo ci) {
		Arrays.fill(polarium$slices, null);
	}
}
//#endif
