//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates per-quad {@link BlockPos#relative(Direction)} allocation during
 * ambient-occlusion chunk meshing in {@link BlockModelLighter#prepareQuadAmbientOcclusion}.
 * The returned position is only read inside that method and never escapes.
 */
@Mixin(BlockModelLighter.class)
abstract class BlockModelLighterMixin {
	@Unique
	private final BlockPos.MutableBlockPos polarium$facePos = new BlockPos.MutableBlockPos();

	@Redirect(method = "prepareQuadAmbientOcclusion", require = 0,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;relative(Lnet/minecraft/core/Direction;)Lnet/minecraft/core/BlockPos;"))
	private BlockPos polarium$reuseFacePos(BlockPos pos, Direction direction) {
		return this.polarium$facePos.setWithOffset(pos, direction);
	}
}
//#endif
