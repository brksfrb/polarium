package com.arcticlauncher.polarium.leaves;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The game's blocks as {@link LeafCulling.Blocks}, for one chunk section being meshed. One per chunk builder
 * thread, so nothing is allocated per face. Positions the mesher's block copy can't answer for count as open.
 */
public final class LeafBlocks implements LeafCulling.Blocks {
	private static final ThreadLocal<LeafBlocks> LOCAL = ThreadLocal.withInitial(LeafBlocks::new);

	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	private BlockAndTintGetter level;

	private LeafBlocks() {}

	/** This thread's instance, reading from {@code level} until {@link #release()}. */
	public static LeafBlocks of(BlockAndTintGetter level) {
		LeafBlocks blocks = LOCAL.get();
		blocks.level = level;
		return blocks;
	}

	/** Lets go of the block copy (it holds a whole region of sections). */
	public void release() {
		this.level = null;
	}

	@Override
	public int kindAt(int x, int y, int z) {
		BlockAndTintGetter level = this.level;
		if (level == null || level.isOutsideBuildHeight(y)) {
			return LeafCulling.OPEN;
		}
		try {
			BlockState state = level.getBlockState(this.pos.set(x, y, z));
			if (state.getBlock() instanceof LeavesBlock) {
				return LeafCulling.LEAF;
			}
			return state.isSolidRender() ? LeafCulling.OPAQUE : LeafCulling.OPEN;
		} catch (RuntimeException e) {
			// A position outside the copied sections: draw the face.
			return LeafCulling.OPEN;
		}
	}
}
