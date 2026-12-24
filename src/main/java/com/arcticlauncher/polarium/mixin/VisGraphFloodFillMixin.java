//#if MC >= 1.21.11
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.PolariumPools;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import net.minecraft.client.renderer.chunk.VisGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Reuses a pre-sized thread-local {@link IntArrayFIFOQueue} during
 * {@link VisGraph#floodFill} on chunk meshing threads instead of allocating and
 * resizing a fresh queue for every section flood-fill.
 */
@Mixin(VisGraph.class)
abstract class VisGraphFloodFillMixin {
	@Redirect(method = "floodFill", at = @At(value = "NEW", target = "it/unimi/dsi/fastutil/ints/IntArrayFIFOQueue"))
	private IntArrayFIFOQueue polarium$pooledQueue() {
		return PolariumPools.borrowVisQueue();
	}
}
//#endif
