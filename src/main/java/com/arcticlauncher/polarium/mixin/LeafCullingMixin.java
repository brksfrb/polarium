package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.leaves.LeafBlocks;
import com.arcticlauncher.polarium.leaves.LeafCulling;
import com.arcticlauncher.polarium.leaves.LeafSettings;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Smart leaf culling in the game's own chunk mesher: after the game has decided to draw a leaf face
 * (Fancy and Fabulous leaves; Fast leaves already skip it), skip it if it is deep inside the foliage
 * ({@link LeafCulling}). Only faces of leaf blocks towards leaf blocks are ever dropped. The
 * mixin is left out with Sodium (which has its own mesher), another leaf-culling mod, or
 * {@code -Dpolarium.smartLeaves=false}.
 */
@Mixin(ModelBlockRenderer.class)
abstract class LeafCullingMixin {
	//#if MC >= 26.1
	@Shadow
	@Final
	private boolean cull;

	/** {@code pos} is the neighbour's position, {@code state} the block drawing the face. */
	@Inject(method = "shouldRenderFace", at = @At("RETURN"), cancellable = true, require = 0)
	private void polarium$smartLeaves(BlockAndTintGetter level, BlockState state, Direction direction, BlockPos pos,
			CallbackInfoReturnable<Boolean> cir) {
		boolean cull = this.cull;
	//#else
	// 1.21.11: a static method, handed the mesher's cull flag.
	@Inject(method = "shouldRenderFace", at = @At("RETURN"), cancellable = true, require = 0)
	private static void polarium$smartLeaves(BlockAndTintGetter level, BlockState state, boolean cull, Direction direction, BlockPos pos,
			CallbackInfoReturnable<Boolean> cir) {
	//#endif
		// Only the section mesher's block copy (not item or moving-block drawing), and only faces the game draws.
		if (!cir.getReturnValueZ() || !cull || !(state.getBlock() instanceof LeavesBlock) || !(level instanceof RenderSectionRegion)) {
			return;
		}
		int dx = direction.getStepX();
		int dy = direction.getStepY();
		int dz = direction.getStepZ();
		LeafBlocks blocks = LeafBlocks.of(level);
		try {
			if (LeafCulling.hidden(blocks, pos.getX() - dx, pos.getY() - dy, pos.getZ() - dz, dx, dy, dz, LeafSettings.DEPTH)) {
				cir.setReturnValue(false);
			}
		} finally {
			blocks.release();
		}
	}
}
