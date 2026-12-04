package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Regions;
import com.arcticlauncher.polarium.legacy.SectionSlots;
import com.arcticlauncher.polarium.legacy.VboRegions;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.client.world.BuiltChunk;
import net.minecraft.client.world.ChunkAssemblyHelper;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * With region vertex buffers on, a section layer's vertices (built and, for translucent, sorted on a chunk builder
 * thread) go into its range of the region's buffer: on the render thread only the copy into video memory is left.
 * Off the render thread the game queues the same call for the render thread, which then lands here.
 */
@Mixin(ChunkBuilder.class)
abstract class ChunkUploadVboMixin {
	@Inject(method = "upload(Lnet/minecraft/client/render/RenderLayer;Lnet/minecraft/client/render/BufferBuilder;Lnet/minecraft/client/world/BuiltChunk;Lnet/minecraft/client/world/ChunkAssemblyHelper;)Lcom/google/common/util/concurrent/ListenableFuture;",
			at = @At("HEAD"), cancellable = true)
	private void polarium$upload(RenderLayer layer, BufferBuilder buffer, BuiltChunk chunk, ChunkAssemblyHelper helper,
			CallbackInfoReturnable<ListenableFuture<Object>> cir) {
		if (!VboRegions.active() || !MinecraftClient.getInstance().isOnThread()) {
			return;
		}
		SectionSlots section = (SectionSlots) chunk;
		if (!section.polarium$deleted()) {
			VboRegions.Slot[] slots = section.polarium$slots();
			int ordinal = layer.ordinal();
			BlockPos pos = chunk.getPos();
			buffer.reset();
			slots[ordinal] = VboRegions.upload(slots[ordinal], ordinal, Regions.origin(pos.getX()), Regions.origin(pos.getZ()), buffer.getByteBuffer());
		}
		buffer.offset(0.0, 0.0, 0.0);
		cir.setReturnValue(Futures.immediateFuture(null));
	}
}
