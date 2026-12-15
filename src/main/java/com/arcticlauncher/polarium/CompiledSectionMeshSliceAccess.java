//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.jspecify.annotations.Nullable;

/**
 * Per-layer cached {@link SectionRenderDispatcher.RenderSectionBufferSlice}
 * stored directly on {@code CompiledSectionMesh} to avoid per-frame
 * {@code UberGpuBuffer.getAllocation} hash lookups and slice allocations.
 */
public interface CompiledSectionMeshSliceAccess {
	SectionRenderDispatcher.@Nullable RenderSectionBufferSlice polarium$getSlice(int layerOrdinal);

	void polarium$setSlice(int layerOrdinal, SectionRenderDispatcher.@Nullable RenderSectionBufferSlice slice);

	void polarium$clearSlices();
}
//#endif
