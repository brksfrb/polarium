//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Per-slot GPU fences for a ring of persistently mapped buffers written by the
 * CPU each pass.
 *
 * <p>Uses a non-blocking poll across {@code baseSlots} in round-robin order
 * (matching the game's 2 frames in flight so normal 1-pass-per-frame rendering
 * reuses completed slots with zero GPU wait and zero extra VRAM), lazily
 * spilling into extra slots when a single frame runs multiple passes (world +
 * hand + inventory) instead of stalling the render thread mid-frame.
 */
final class FrameFences {
	/** Off with -Dpolarium.fences=false (to compare). */
	private static final boolean ON = !"false".equals(System.getProperty("polarium.fences"));
	private final int baseSlots;
	private final @Nullable GpuFence[] fences;
	private final Supplier<GpuFence> factory;
	private int cursor;

	FrameFences(int baseSlots, int maxSlots) {
		this(baseSlots, maxSlots, () -> RenderSystem.getDevice().createCommandEncoder().createFence());
	}

	FrameFences(int baseSlots, int maxSlots, Supplier<GpuFence> factory) {
		if (baseSlots < 1 || maxSlots < baseSlots) {
			throw new IllegalArgumentException("invalid ring sizes: " + baseSlots + "/" + maxSlots);
		}
		this.baseSlots = baseSlots;
		this.fences = new GpuFence[maxSlots];
		this.factory = factory;
	}

	/**
	 * Pick a buffer slot without blocking the CPU on the GPU.
	 *
	 * @return {@code >= 0}: slot index whose buffers are safe to reuse immediately;
	 *         {@code < 0}: {@code ~slot} when every slot is still in flight on the GPU,
	 *         telling the caller to replace that slot's buffers instead of stalling.
	 */
	int acquire() {
		if (!ON) {
			int s = cursor;
			cursor = (cursor + 1) % baseSlots;
			return s;
		}
		// 1. Check the base ring round-robin: in steady 1-pass/frame rendering this hits
		//    a slot from >= 3 submits ago and completes in pure Java with zero GL calls.
		for (int i = 0; i < baseSlots; i++) {
			int s = (cursor + i) % baseSlots;
			if (tryClaim(s)) {
				cursor = (s + 1) % baseSlots;
				return s;
			}
		}
		// 2. Multi-pass frame (e.g. world + hand + inventory): lazily use a spill slot.
		for (int s = baseSlots; s < fences.length; s++) {
			if (tryClaim(s)) {
				return s;
			}
		}
		// 3. Every slot is still in flight: orphan the oldest base slot rather than
		//    stalling the render thread on glClientWaitSync.
		int s = cursor;
		cursor = (s + 1) % baseSlots;
		if (fences[s] != null) {
			fences[s].close();
			fences[s] = null;
		}
		return ~s;
	}

	private boolean tryClaim(int slot) {
		GpuFence fence = fences[slot];
		if (fence == null) {
			return true;
		}
		boolean done;
		try {
			done = fence.awaitCompletion(0L);
		} catch (IllegalStateException e) {
			done = false;
		}
		if (done) {
			fence.close();
			fences[slot] = null;
		}
		return done;
	}

	/** After this pass's draws from {@code slot} were sent to the GPU. */
	void mark(int slot) {
		if (!ON || slot < 0 || slot >= fences.length) {
			return;
		}
		if (fences[slot] != null) {
			fences[slot].close();
		}
		try {
			fences[slot] = factory.get();
		} catch (IllegalStateException e) {
			// A render pass is still open: leave unmarked; next acquire treats it cleanly.
			fences[slot] = null;
		}
	}
}
//#endif
