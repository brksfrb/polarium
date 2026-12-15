package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;

/**
 * Eliminates all 14 per-quad {@link BlockPos#offset(Direction)} allocations in
 * 1.8.9 {@code BlockModelRenderer$AmbientOcclusionCalculator.apply}.
 */
@Mixin(targets = "net.minecraft.client.render.block.BlockModelRenderer$AmbientOcclusionCalculator")
abstract class AmbientOcclusionCalculatorMixin {
	@Redirect(method = "apply", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;", ordinal = 0))
	private BlockPos polarium$aoBase(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().aoBase, pos, dir) : pos.offset(dir);
	}

	@Redirect(method = "apply", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;", ordinal = 1))
	private BlockPos polarium$ao0(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().ao0, pos, dir) : pos.offset(dir);
	}

	@Redirect(method = "apply", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;", ordinal = 2))
	private BlockPos polarium$ao1(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().ao1, pos, dir) : pos.offset(dir);
	}

	@Redirect(method = "apply", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;", ordinal = 3))
	private BlockPos polarium$ao2(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().ao2, pos, dir) : pos.offset(dir);
	}

	@Redirect(method = "apply", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;", ordinal = 4))
	private BlockPos polarium$ao3(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().ao3, pos, dir) : pos.offset(dir);
	}

	@Redirect(
			method = "apply",
			slice = @Slice(from = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;getAmbientOcclusionLightLevel()F", ordinal = 0)),
			at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$aoTmp(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().aoTmp, pos, dir) : pos.offset(dir);
	}
}
