//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla chunk render preparation calls ChunkSectionLayer.values() inside the
 * per-section loop (allocating a new array per visible section per frame) and
 * queries SectionRenderDispatcher.getRenderSectionSlice even for empty layers.
 * Skipped when Sodium is loaded (see PolariumMixins).
 */
@Mixin(LevelRenderer.class)
abstract class LevelRendererChunkPrepMixin {
	private static final ChunkSectionLayer[] POLARIUM$LAYERS = ChunkSectionLayer.values();

	@WrapOperation(method = "prepareChunkRenders",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;values()[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"))
	private ChunkSectionLayer[] polarium$cachedLayers(Operation<ChunkSectionLayer[]> original) {
		return POLARIUM$LAYERS;
	}

	@WrapOperation(method = "prepareChunkRenders",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;getRenderSectionSlice(Lnet/minecraft/client/renderer/chunk/SectionMesh;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSectionBufferSlice;"))
	private SectionRenderDispatcher.RenderSectionBufferSlice polarium$skipEmptyLayerSlice(SectionRenderDispatcher dispatcher,
			SectionMesh mesh, ChunkSectionLayer layer, Operation<SectionRenderDispatcher.RenderSectionBufferSlice> original) {
		if (mesh.getSectionDraw(layer) == null) {
			return null;
		}
		return original.call(dispatcher, mesh, layer);
	}
}
//#endif
