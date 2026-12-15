package com.arcticlauncher.polarium.legacy;

import java.util.BitSet;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.block.BlockModelRenderer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.biome.Biome;

/**
 * Thread-local scratch pools and cached enum arrays for 1.8.9 chunk meshing,
 * occlusion flood-fill, biome coloring, lighting, and worldgen.
 */
public final class LegacyPools {
	public static final Direction[] DIRECTIONS = Direction.values();

	public static final class MesherScratch {
		public final float[] bounds = new float[12];
		public final BitSet flags = new BitSet(3);
		public final BlockPos.Mutable offsetPos = new BlockPos.Mutable();
		public final BlockPos.Mutable aoBase = new BlockPos.Mutable();
		public final BlockPos.Mutable ao0 = new BlockPos.Mutable();
		public final BlockPos.Mutable ao1 = new BlockPos.Mutable();
		public final BlockPos.Mutable ao2 = new BlockPos.Mutable();
		public final BlockPos.Mutable ao3 = new BlockPos.Mutable();
		public final BlockPos.Mutable aoTmp = new BlockPos.Mutable();
		public Object aoCalc;
		public BlockModelRenderer aoOwner;
	}

	public static final class CacheScratch {
		public final int[] light = new int[8000];
		public final BlockState[] states = new BlockState[8000];
		public final Biome[] biomes = new Biome[400];
	}

	public static final ThreadLocal<MesherScratch> MESHER = new ThreadLocal<MesherScratch>() {
		@Override
		protected MesherScratch initialValue() {
			return new MesherScratch();
		}
	};

	public static final ThreadLocal<CacheScratch> CACHE = new ThreadLocal<CacheScratch>() {
		@Override
		protected CacheScratch initialValue() {
			return new CacheScratch();
		}
	};

	public static final ThreadLocal<int[]> OCCLUSION_QUEUE = new ThreadLocal<int[]>() {
		@Override
		protected int[] initialValue() {
			return new int[4096];
		}
	};

	public static final ThreadLocal<BlockPos.Mutable> BIOME_POS = new ThreadLocal<BlockPos.Mutable>() {
		@Override
		protected BlockPos.Mutable initialValue() {
			return new BlockPos.Mutable();
		}
	};

	public static final ThreadLocal<BlockPos.Mutable> LIGHT_POS = new ThreadLocal<BlockPos.Mutable>() {
		@Override
		protected BlockPos.Mutable initialValue() {
			return new BlockPos.Mutable();
		}
	};

	public static final ThreadLocal<BlockPos.Mutable[]> FLUID_POS = new ThreadLocal<BlockPos.Mutable[]>() {
		@Override
		protected BlockPos.Mutable[] initialValue() {
			return new BlockPos.Mutable[]{new BlockPos.Mutable(), new BlockPos.Mutable(), new BlockPos.Mutable(), new BlockPos.Mutable(), new BlockPos.Mutable(), new BlockPos.Mutable()};
		}
	};

	public static final ThreadLocal<BlockPos.Mutable> ORE_POS = new ThreadLocal<BlockPos.Mutable>() {
		@Override
		protected BlockPos.Mutable initialValue() {
			return new BlockPos.Mutable();
		}
	};

	private LegacyPools() {
	}

	public static BlockPos.Mutable setOffset(BlockPos.Mutable dst, BlockPos src, Direction dir) {
		return dst.setPosition(
				src.getX() + dir.getOffsetX(),
				src.getY() + dir.getOffsetY(),
				src.getZ() + dir.getOffsetZ());
	}
}
