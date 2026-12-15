package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates {@code Direction.values()} and per-neighbor {@code BlockPos.offset}
 * allocations inside 1.8.9 {@code World.getLightAtPos(BlockPos, LightType)}.
 */
@Mixin(World.class)
abstract class WorldLightAllocMixin {
	@Redirect(
			method = "getLightAtPos(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/world/LightType;)I",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/Direction;values()[Lnet/minecraft/util/math/Direction;"))
	private Direction[] polarium$cachedDirectionsLight() {
		return Flags.LIGHT_ALLOC ? LegacyPools.DIRECTIONS : Direction.values();
	}

	@Redirect(
			method = "getLightAtPos(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/world/LightType;)I",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$pooledOffsetLight(BlockPos pos, Direction dir) {
		return Flags.LIGHT_ALLOC ? LegacyPools.setOffset(LegacyPools.LIGHT_POS.get(), pos, dir) : pos.offset(dir);
	}
}
