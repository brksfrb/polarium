package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.SectionSlots;
import com.arcticlauncher.polarium.legacy.VboRegions;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.world.BuiltChunk;
import net.minecraft.client.world.ChunkAssemblyHelper;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A section's ranges in the region vertex buffers ({@link VboRegions}), given back when it moves, is deleted or a
 * rebuild leaves a layer empty.
 */
@Mixin(BuiltChunk.class)
abstract class BuiltChunkSlotsMixin implements SectionSlots {
	@Unique
	private VboRegions.Slot[] polarium$slots;
	@Unique
	private volatile boolean polarium$deleted;

	@Override
	public VboRegions.Slot[] polarium$slots() {
		VboRegions.Slot[] slots = polarium$slots;
		if (slots == null) {
			slots = new VboRegions.Slot[4];
			polarium$slots = slots;
		}
		return slots;
	}

	@Override
	public boolean polarium$deleted() {
		return polarium$deleted;
	}

	@Unique
	private void polarium$freeAll() {
		VboRegions.Slot[] slots = polarium$slots;
		if (slots == null) {
			return;
		}
		for (int i = 0; i < slots.length; i++) {
			VboRegions.free(slots[i]);
			slots[i] = null;
		}
	}

	/** Moved to another position (another region, maybe): its old vertices are of no use. */
	@Inject(method = "method_10160", at = @At("HEAD"))
	private void polarium$moved(BlockPos pos, CallbackInfo ci) {
		polarium$freeAll();
	}

	@Inject(method = "delete", at = @At("HEAD"))
	private void polarium$deleted(CallbackInfo ci) {
		polarium$deleted = true;
		polarium$freeAll();
	}

	/**
	 * New build results: a layer they leave empty had no upload, so its old range is given back here (the range
	 * object stays, marked free, and is never drawn).
	 * Only on the render thread, where uploads happen too: the game calls this on a builder thread only when the
	 * build uploaded nothing at all, and a newer build's upload could then be on its way; those ranges wait for the
	 * section to move or be deleted, as the game's own buffers keep their old contents.
	 */
	@Inject(method = "method_10159", at = @At("HEAD"))
	private void polarium$data(ChunkAssemblyHelper next, CallbackInfo ci) {
		VboRegions.Slot[] slots = polarium$slots;
		if (slots != null && next != null && MinecraftClient.getInstance().isOnThread()) {
			RenderLayer[] layers = RenderLayer.values();
			for (int i = 0; i < slots.length && i < layers.length; i++) {
				if (slots[i] != null && next.method_10149(layers[i])) {
					VboRegions.free(slots[i]);
				}
			}
		}
	}
}
