package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import java.util.Arrays;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ChunkRenderCache;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reuses thread-local {@code int[8000]} light, {@code BlockState[8000]} block,
 * and 20x20 XZ {@code Biome[400]} arrays in {@link ChunkRenderCache} instead of
 * allocating 64 KB per rebuilt chunk section and hitting {@code World.getBiome}
 * hash maps on every grass/leaf/water block.
 */
@Mixin(ChunkRenderCache.class)
abstract class ChunkRenderCacheMixin extends ChunkCache {
	@Shadow
	@Final
	private BlockPos startPos;

	@Shadow
	private int[] field_10663;

	@Shadow
	private BlockState[] field_10664;

	@Unique
	private Biome[] polarium$biomes;

	@Unique
	private int polarium$startX;

	@Unique
	private int polarium$startZ;

	protected ChunkRenderCacheMixin(World world, BlockPos pos1, BlockPos pos2, int padding) {
		super(world, pos1, pos2, padding);
	}

	@ModifyConstant(method = "<init>", constant = @Constant(intValue = 8000))
	private int polarium$skipArrayAlloc(int original) {
		return Flags.CHUNK_CACHE ? 0 : original;
	}

	@Inject(method = "<init>", at = @At("TAIL"))
	private void polarium$attachPooledArrays(World world, BlockPos pos1, BlockPos pos2, int padding, CallbackInfo ci) {
		if (!Flags.CHUNK_CACHE) {
			return;
		}
		LegacyPools.CacheScratch scratch = LegacyPools.CACHE.get();
		Arrays.fill(scratch.light, -1);
		Arrays.fill(scratch.states, null);
		Arrays.fill(scratch.biomes, null);
		this.field_10663 = scratch.light;
		this.field_10664 = scratch.states;
		this.polarium$biomes = scratch.biomes;
		this.polarium$startX = this.startPos.getX();
		this.polarium$startZ = this.startPos.getZ();
	}

	@Override
	public Biome getBiome(BlockPos pos) {
		Biome[] biomes = this.polarium$biomes;
		if (biomes != null) {
			int dx = pos.getX() - this.polarium$startX;
			int dz = pos.getZ() - this.polarium$startZ;
			if ((dx | dz) >= 0 && dx < 20 && dz < 20) {
				int idx = dx * 20 + dz;
				Biome cached = biomes[idx];
				if (cached != null) {
					return cached;
				}
				int cx = (pos.getX() >> 4) - this.minX;
				int cz = (pos.getZ() >> 4) - this.minZ;
				if (cx >= 0 && cx < this.chunks.length && cz >= 0 && cz < this.chunks[cx].length) {
					Chunk chunk = this.chunks[cx][cz];
					if (chunk != null) {
						cached = chunk.getBiomeAt(pos, this.world.getBiomeSource());
						biomes[idx] = cached;
						return cached;
					}
				}
			}
		}
		return super.getBiome(pos);
	}
}
