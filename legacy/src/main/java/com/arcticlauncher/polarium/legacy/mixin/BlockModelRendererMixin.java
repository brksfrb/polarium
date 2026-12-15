package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import java.util.BitSet;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.block.BlockModelRenderer;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates all per-block allocations in 1.8.9 {@link BlockModelRenderer}:
 * {@code Direction.values()}, {@code float[12]}, {@code BitSet},
 * {@code AmbientOcclusionCalculator} (plus its {@code float[4]}/{@code int[4]}),
 * and per-face {@code BlockPos.offset}.
 */
@Mixin(BlockModelRenderer.class)
abstract class BlockModelRendererMixin {
	@Shadow
	private void renderQuadsSmooth(BlockView view, Block block, BlockPos pos, BufferBuilder buffer,
			List<BakedQuad> quads, float[] bounds, BitSet flags, BlockModelRenderer.AmbientOcclusionCalculator aoCalc) {
		throw new AssertionError();
	}

	@Redirect(method = "getQuadDimensions", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/Direction;values()[Lnet/minecraft/util/math/Direction;"))
	private Direction[] polarium$cachedDirectionsQuadDims() {
		return Flags.MESHER ? LegacyPools.DIRECTIONS : Direction.values();
	}

	/** @author Polarium @reason Reuse thread-local float[12], BitSet, AmbientOcclusionCalculator, and BlockPos.Mutable. */
	@Overwrite
	public boolean renderSmooth(BlockView view, BakedModel model, Block block, BlockPos pos, BufferBuilder buffer, boolean checkSides) {
		boolean rendered = false;
		float[] bounds;
		BitSet flags;
		BlockModelRenderer.AmbientOcclusionCalculator aoCalc;
		Direction[] dirs;
		BlockPos.Mutable offsetPos;

		if (Flags.MESHER) {
			LegacyPools.MesherScratch sc = LegacyPools.MESHER.get();
			bounds = sc.bounds;
			flags = sc.flags;
			flags.clear();
			BlockModelRenderer self = (BlockModelRenderer) (Object) this;
			if (sc.aoOwner != self || sc.aoCalc == null) {
				sc.aoOwner = self;
				sc.aoCalc = self.new AmbientOcclusionCalculator();
			}
			aoCalc = (BlockModelRenderer.AmbientOcclusionCalculator) sc.aoCalc;
			dirs = LegacyPools.DIRECTIONS;
			offsetPos = sc.offsetPos;
		} else {
			bounds = new float[Direction.values().length * 2];
			flags = new BitSet(3);
			aoCalc = ((BlockModelRenderer) (Object) this).new AmbientOcclusionCalculator();
			dirs = Direction.values();
			offsetPos = null;
		}

		for (int i = 0; i < dirs.length; i++) {
			Direction dir = dirs[i];
			List<BakedQuad> quads = model.getByDirection(dir);
			if (!quads.isEmpty()) {
				BlockPos neighbor = offsetPos != null ? LegacyPools.setOffset(offsetPos, pos, dir) : pos.offset(dir);
				if (!checkSides || block.isSideInvisible(view, neighbor, dir)) {
					this.renderQuadsSmooth(view, block, pos, buffer, quads, bounds, flags, aoCalc);
					rendered = true;
				}
			}
		}

		List<BakedQuad> general = model.getQuads();
		if (general.size() > 0) {
			this.renderQuadsSmooth(view, block, pos, buffer, general, bounds, flags, aoCalc);
			rendered = true;
		}
		return rendered;
	}

	@Redirect(method = "renderFlat", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/Direction;values()[Lnet/minecraft/util/math/Direction;"))
	private Direction[] polarium$cachedDirectionsFlat() {
		return Flags.MESHER ? LegacyPools.DIRECTIONS : Direction.values();
	}

	@Redirect(method = "renderFlat", at = @At(value = "NEW", target = "java/util/BitSet"))
	private BitSet polarium$pooledBitSetFlat(int nbits) {
		if (!Flags.MESHER) {
			return new BitSet(nbits);
		}
		BitSet bs = LegacyPools.MESHER.get().flags;
		bs.clear();
		return bs;
	}

	@Redirect(method = "renderFlat", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;offset(Lnet/minecraft/util/math/Direction;)Lnet/minecraft/util/math/BlockPos;"))
	private BlockPos polarium$pooledOffsetFlat(BlockPos pos, Direction dir) {
		return Flags.MESHER ? LegacyPools.setOffset(LegacyPools.MESHER.get().offsetPos, pos, dir) : pos.offset(dir);
	}
}
