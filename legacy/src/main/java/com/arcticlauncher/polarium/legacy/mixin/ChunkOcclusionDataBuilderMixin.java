package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.client.render.chunk.ChunkOcclusionDataBuilder;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces {@code LinkedList<Integer>} + {@code IntegerStorage.get} +
 * per-block {@code Direction.values()} in {@link ChunkOcclusionDataBuilder#getOpenFaces(int)}
 * with a zero-allocation thread-local primitive {@code int[4096]} ring buffer.
 */
@Mixin(ChunkOcclusionDataBuilder.class)
abstract class ChunkOcclusionDataBuilderMixin {
	@Shadow
	@Final
	private BitSet closed;

	@Shadow
	protected abstract void addEdgeFaces(int index, Set<Direction> faces);

	@Shadow
	protected abstract int offset(int index, Direction dir);

	@Inject(method = "getOpenFaces(I)Ljava/util/Set;", at = @At("HEAD"), cancellable = true)
	private void polarium$fastGetOpenFaces(int startIndex, CallbackInfoReturnable<Set<Direction>> cir) {
		if (!Flags.OCCLUSION) {
			return;
		}
		EnumSet<Direction> faces = EnumSet.noneOf(Direction.class);
		int[] queue = LegacyPools.OCCLUSION_QUEUE.get();
		int head = 0;
		int tail = 0;
		queue[tail++] = startIndex;
		this.closed.set(startIndex, true);
		Direction[] dirs = LegacyPools.DIRECTIONS;
		while (head < tail) {
			int cur = queue[head++];
			this.addEdgeFaces(cur, faces);
			for (int i = 0; i < 6; i++) {
				int next = this.offset(cur, dirs[i]);
				if (next >= 0 && !this.closed.get(next)) {
					this.closed.set(next, true);
					queue[tail++] = next;
				}
			}
		}
		cir.setReturnValue(faces);
	}
}
