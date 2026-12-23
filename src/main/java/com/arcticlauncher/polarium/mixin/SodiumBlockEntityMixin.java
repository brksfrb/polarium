//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.GpuChests;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.SortedSet;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Section-level fast path for Sodium's {@code SodiumWorldRenderer.extractBlockEntities}.
 *
 * <p>Instead of letting Sodium iterate tens of thousands of closed chests one by
 * one through {@code extractBlockEntity} -> {@code tryExtractRenderState}, we
 * intercept each {@code 16x16x16} section's {@code BlockEntity[]} array once
 * per frame, take all closed vanilla chests in O(1) via {@link GpuChests}, and
 * return {@code null} (or only non-chest / open / mined block entities).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class SodiumBlockEntityMixin {
	@Inject(method = "extractBlockEntities", at = @At("HEAD"), require = 0)
	private void polarium$beginSodiumSections(
			Camera camera, float tickDelta,
			Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions,
			LevelRenderState levelRenderState, CallbackInfo ci) {
		GpuChests.setBreakProgressMap(blockBreakingProgressions);
	}

	@ModifyVariable(method = "extractBlockEntities", at = @At("STORE"), ordinal = 0, require = 0)
	private BlockEntity[] polarium$takeSodiumSection(BlockEntity[] blockEntities) {
		return GpuChests.takeSodiumSection(blockEntities);
	}

	@Inject(method = "extractBlockEntities", at = @At("RETURN"), require = 0)
	private void polarium$endSodiumSections(
			Camera camera, float tickDelta,
			Long2ObjectMap<SortedSet<BlockDestructionProgress>> blockBreakingProgressions,
			LevelRenderState levelRenderState, CallbackInfo ci) {
		GpuChests.setBreakProgressMap(null);
	}
}
//#endif
