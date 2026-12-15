package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.client.color.world.BiomeColors;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Eliminates {@code BlockPos.mutableIterate}, {@code AbstractIterator},
 * {@code BlockPos.add}, and Mixin {@code CallbackInfoReturnable} allocations
 * in 1.8.9 {@link BiomeColors}.
 */
@Mixin(BiomeColors.class)
abstract class BiomeColorsMixin {
	/** @author Polarium @reason Zero-allocation 3x3 grass biome color blend. */
	@Overwrite
	public static int getGrassColor(BlockView view, BlockPos pos) {
		int r = 0, g = 0, b = 0;
		int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
		if (Flags.BIOME_COLORS) {
			BlockPos.Mutable cur = LegacyPools.BIOME_POS.get();
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					cur.setPosition(px + dx, py, pz + dz);
					int c = view.getBiome(cur).getGrassColor(cur);
					r += (c & 0xFF0000) >> 16;
					g += (c & 0x00FF00) >> 8;
					b += c & 0x0000FF;
				}
			}
		} else {
			for (BlockPos.Mutable cur : BlockPos.mutableIterate(pos.add(-1, 0, -1), pos.add(1, 0, 1))) {
				int c = view.getBiome(cur).getGrassColor(cur);
				r += (c & 0xFF0000) >> 16;
				g += (c & 0x00FF00) >> 8;
				b += c & 0x0000FF;
			}
		}
		return (r / 9 & 255) << 16 | (g / 9 & 255) << 8 | (b / 9 & 255);
	}

	/** @author Polarium @reason Zero-allocation 3x3 foliage biome color blend. */
	@Overwrite
	public static int getFoliageColor(BlockView view, BlockPos pos) {
		int r = 0, g = 0, b = 0;
		int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
		if (Flags.BIOME_COLORS) {
			BlockPos.Mutable cur = LegacyPools.BIOME_POS.get();
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					cur.setPosition(px + dx, py, pz + dz);
					int c = view.getBiome(cur).getFoliageColor(cur);
					r += (c & 0xFF0000) >> 16;
					g += (c & 0x00FF00) >> 8;
					b += c & 0x0000FF;
				}
			}
		} else {
			for (BlockPos.Mutable cur : BlockPos.mutableIterate(pos.add(-1, 0, -1), pos.add(1, 0, 1))) {
				int c = view.getBiome(cur).getFoliageColor(cur);
				r += (c & 0xFF0000) >> 16;
				g += (c & 0x00FF00) >> 8;
				b += c & 0x0000FF;
			}
		}
		return (r / 9 & 255) << 16 | (g / 9 & 255) << 8 | (b / 9 & 255);
	}

	/** @author Polarium @reason Zero-allocation 3x3 water biome color blend. */
	@Overwrite
	public static int getWaterColor(BlockView view, BlockPos pos) {
		int r = 0, g = 0, b = 0;
		int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
		if (Flags.BIOME_COLORS) {
			BlockPos.Mutable cur = LegacyPools.BIOME_POS.get();
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					cur.setPosition(px + dx, py, pz + dz);
					int c = view.getBiome(cur).waterColor;
					r += (c & 0xFF0000) >> 16;
					g += (c & 0x00FF00) >> 8;
					b += c & 0x0000FF;
				}
			}
		} else {
			for (BlockPos.Mutable cur : BlockPos.mutableIterate(pos.add(-1, 0, -1), pos.add(1, 0, 1))) {
				int c = view.getBiome(cur).waterColor;
				r += (c & 0xFF0000) >> 16;
				g += (c & 0x00FF00) >> 8;
				b += c & 0x0000FF;
			}
		}
		return (r / 9 & 255) << 16 | (g / 9 & 255) << 8 | (b / 9 & 255);
	}
}
