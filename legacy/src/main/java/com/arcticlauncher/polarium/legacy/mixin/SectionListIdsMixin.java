package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ListIds;
import net.minecraft.client.render.world.ChunkRenderHelperImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A section's display list ids come out of a reserved block instead of a glGenLists call each ({@link ListIds}). */
@Mixin(ChunkRenderHelperImpl.class)
abstract class SectionListIdsMixin {
	@Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/util/GlAllocationUtils;genLists(I)I"))
	private int polarium$fromBlock(int count) {
		return ListIds.take(count);
	}
}
