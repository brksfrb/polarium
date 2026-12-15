package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.block.AbstractFluidBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.material.Material;
import net.minecraft.client.render.block.FluidRenderer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates per-fluid-block {@link BlockPos} allocations in both
 * {@link FluidRenderer#render} and {@link FluidRenderer#getFluidHeight}.
 */
@Mixin(FluidRenderer.class)
abstract class FluidRendererMixin {
	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;up()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidUp(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[2].setPosition(pos.getX(), pos.getY() + 1, pos.getZ()) : pos.up();
	}

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;down()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidDown(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[2].setPosition(pos.getX(), pos.getY() - 1, pos.getZ()) : pos.down();
	}

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;north()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidNorth(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[2].setPosition(pos.getX(), pos.getY(), pos.getZ() - 1) : pos.north();
	}

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;west()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidWest(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[2].setPosition(pos.getX() - 1, pos.getY(), pos.getZ()) : pos.west();
	}

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;east()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidEast(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[3].setPosition(pos.getX() + 1, pos.getY(), pos.getZ()) : pos.east();
	}

	@Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;south()Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$fluidSouth(BlockPos pos) {
		return Flags.MESHER ? LegacyPools.FLUID_POS.get()[4].setPosition(pos.getX(), pos.getY(), pos.getZ() + 1) : pos.south();
	}

	/** @author Polarium @reason Zero-allocation fluid corner height calculation. */
	@Overwrite
	private float getFluidHeight(BlockView view, BlockPos pos, Material material) {
		int count = 0;
		float sum = 0.0f;
		int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
		BlockPos.Mutable[] scratch = LegacyPools.FLUID_POS.get();
		BlockPos.Mutable cur = scratch[0];
		BlockPos.Mutable up = scratch[1];
		for (int i = 0; i < 4; i++) {
			int nx = px - (i & 1);
			int nz = pz - ((i >> 1) & 1);
			up.setPosition(nx, py + 1, nz);
			if (view.getBlockState(up).getBlock().getMaterial() == material) {
				return 1.0f;
			}
			cur.setPosition(nx, py, nz);
			BlockState state = view.getBlockState(cur);
			Material mat = state.getBlock().getMaterial();
			if (mat == material) {
				int level = state.get(AbstractFluidBlock.LEVEL);
				if (level >= 8 || level == 0) {
					sum += AbstractFluidBlock.getHeightPercent(level) * 10.0f;
					count += 10;
				}
				sum += AbstractFluidBlock.getHeightPercent(level);
				count++;
			} else if (!mat.isSolid()) {
				sum += 1.0f;
				count++;
			}
		}
		return 1.0f - sum / (float) count;
	}
}
