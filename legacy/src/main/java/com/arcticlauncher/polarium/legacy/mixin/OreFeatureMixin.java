package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.OreFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Uses a thread-local {@link BlockPos.Mutable} for {@code getBlockState} probes
 * inside {@link OreFeature#generate}, converting to an immutable {@link BlockPos}
 * only when {@code setBlockState} actually places a block (preventing mutation
 * of positions retained by scheduled ticks for falling blocks like gravel).
 */
@Mixin(OreFeature.class)
abstract class OreFeatureMixin {
	@Redirect(method = "generate", at = @At(value = "NEW", target = "net/minecraft/util/math/BlockPos"))
	private BlockPos polarium$pooledOrePos(int x, int y, int z) {
		return Flags.LIGHT_ALLOC ? LegacyPools.ORE_POS.get().setPosition(x, y, z) : new BlockPos(x, y, z);
	}

	@Redirect(method = "generate", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;I)Z"))
	private boolean polarium$immutableSetBlockState(World world, BlockPos pos, BlockState state, int flags) {
		return world.setBlockState(Flags.LIGHT_ALLOC ? new BlockPos(pos.getX(), pos.getY(), pos.getZ()) : pos, state, flags);
	}
}
