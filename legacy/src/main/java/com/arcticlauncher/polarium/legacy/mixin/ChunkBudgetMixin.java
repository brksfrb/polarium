package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ChunkBudget;
import com.arcticlauncher.polarium.legacy.Flags;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.chunk.ChunkBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The per-frame time for chunk uploads and for queueing sections ({@link ChunkBudget}). */
@Mixin(WorldRenderer.class)
abstract class ChunkBudgetMixin {
	@Redirect(method = "updateChunks", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/chunk/ChunkBuilder;upload(J)Z"))
	private boolean polarium$uploadWithBudget(ChunkBuilder builder, long limitTime) {
		return builder.upload(ChunkBudget.uploadLimit(limitTime));
	}

	/**
	 * The loop that queues sections reads the clock after each one and stops when the limit has passed.
	 * Answering with the limit itself keeps it going until the builder's queue is full or nothing is left.
	 */
	@Redirect(method = "updateChunks", at = @At(value = "INVOKE", target = "Ljava/lang/System;nanoTime()J"))
	private long polarium$queueUntilFull(long limitTime) {
		return Flags.CHUNK_BUDGET ? limitTime : System.nanoTime();
	}
}
