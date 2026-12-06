package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ChunkWorkers;
import net.minecraft.client.render.chunk.ChunkBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * The chunk builder's thread and buffer counts (2 and 5 in the game) follow the processor. The 5 appears
 * three times and all three must agree: the buffer queue's capacity, the loop that fills it, and the
 * count stop() collects back.
 */
@Mixin(ChunkBuilder.class)
abstract class ChunkBuilderThreadsMixin {
	@ModifyConstant(method = "<init>", constant = @Constant(intValue = 2))
	private int polarium$threads(int two) {
		return ChunkWorkers.THREADS;
	}

	@ModifyConstant(method = {"<init>", "stop"}, constant = @Constant(intValue = 5), require = 3, allow = 3)
	private int polarium$buffers(int five) {
		return ChunkWorkers.BUFFERS;
	}
}
