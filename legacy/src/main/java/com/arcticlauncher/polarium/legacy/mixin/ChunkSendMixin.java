package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.google.common.collect.Lists;
import java.util.Iterator;
import java.util.List;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.ChunkMapS2CPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The singleplayer server hands each player at most ten chunks a tick: 200 a second, three seconds for
 * render distance 12 and over five for 16, although the chunks are already loaded. The world's owner is
 * connected in memory, so for them the game's own send step runs up to two more times a tick (thirty
 * chunks, still ten to a packet as the game sends them). Players who joined over LAN keep the game's ten.
 */
@Mixin(ServerPlayerEntity.class)
abstract class ChunkSendMixin {
	/** Extra runs of the send step per tick for the owner (the game's own run follows). */
	@Unique
	private static final int POLARIUM_EXTRA_ROUNDS = Math.max(0, Math.min(15, Integer.getInteger("polarium.chunksend.rounds", 2)));

	@Shadow
	public ServerPlayNetworkHandler networkHandler;

	@Shadow
	private void updateBlockEntity(BlockEntity blockEntity) {
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void polarium$sendMoreChunks(CallbackInfo ci) {
		ServerPlayNetworkHandler handler = networkHandler;
		if (!Flags.CHUNK_SEND || handler == null || !handler.connection.isLocal()) {
			return;
		}
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		for (int round = 0; round < POLARIUM_EXTRA_ROUNDS && !self.loadedChunks.isEmpty(); round++) {
			if (!polarium$sendChunks(self)) {
				break;
			}
		}
	}

	/** The chunk part of the game's tick(), unchanged: up to ten loaded, populated chunks, nearest first. */
	@Unique
	private boolean polarium$sendChunks(ServerPlayerEntity self) {
		List<Chunk> chunks = Lists.newArrayList();
		List<BlockEntity> blockEntities = Lists.newArrayList();
		Iterator<ChunkPos> wanted = self.loadedChunks.iterator();
		while (wanted.hasNext() && chunks.size() < 10) {
			ChunkPos pos = wanted.next();
			if (pos == null) {
				wanted.remove();
			} else if (self.world.blockExists(new BlockPos(pos.x << 4, 0, pos.z << 4))) {
				Chunk chunk = self.world.getChunk(pos.x, pos.z);
				if (chunk.isPopulated()) {
					chunks.add(chunk);
					blockEntities.addAll(((ServerWorld) self.world).method_2134(pos.x * 16, 0, pos.z * 16, pos.x * 16 + 16, 256, pos.z * 16 + 16));
					wanted.remove();
				}
			}
		}
		if (chunks.isEmpty()) {
			return false;
		}
		if (chunks.size() == 1) {
			networkHandler.sendPacket(new ChunkDataS2CPacket(chunks.get(0), true, 65535));
		} else {
			networkHandler.sendPacket(new ChunkMapS2CPacket(chunks));
		}
		for (BlockEntity blockEntity : blockEntities) {
			updateBlockEntity(blockEntity);
		}
		for (Chunk chunk : chunks) {
			self.getServerWorld().getEntityTracker().method_4410(self, chunk);
		}
		return true;
	}
}
