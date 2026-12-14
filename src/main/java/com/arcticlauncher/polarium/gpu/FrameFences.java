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
	/** Abstraction over {@link GpuFence} so unit tests run across MC 26.2 and 26.3+. */
	interface Fence {
		boolean awaitCompletion(long timeoutNanos);

		void close();
	}

	/** Off with -Dpolarium.fences=false (to compare). */
	private static final boolean ON = !"false".equals(System.getProperty("polarium.fences"));
	private final int baseSlots;
	private final @Nullable Fence[] fences;
	private final Supplier<Fence> factory;
	private int cursor;

	FrameFences(int baseSlots, int maxSlots) {
		this(baseSlots, maxSlots, () -> {
			GpuFence fence = RenderSystem.getDevice().createCommandEncoder().createFence();
			return new Fence() {
				@Override
				public boolean awaitCompletion(long timeoutNanos) {
					return fence.awaitCompletion(timeoutNanos);
				}

				@Override
				public void close() {
					fence.close();
				}
			};
		});
	}

	FrameFences(int baseSlots, int maxSlots, Supplier<Fence> factory) {
		this.baseSlots = baseSlots;
		this.fences = new Fence[maxSlots];
		this.factory = factory;
	}

	int maxSlots() {
		return fences.length;
	}

	/**
	 * Pick a slot that is ready to write without blocking the render thread.
	 *
	 * @return {@code >= 0} for a ready slot (either never used or its fence
	 *         signaled), or {@code ~slot} (negative) when all slots are still
	 *         in flight so the caller should orphan/reallocate {@code slot}
	 *         rather than stalling the CPU on the GPU.
	 */
	int acquire() {
		int n = fences.length;
		int base = Math.min(baseSlots, n);
		// Prefer the base ring in round-robin order when a slot is free or already completed.
		for (int i = 0; i < base; i++) {
			int slot = (cursor + i) % base;
			if (tryRelease(slot)) {
				cursor = (slot + 1) % base;
				return slot;
			}
		}
		// Base ring is busy (e.g. multi-pass frame): spill lazily into extra slots.
		for (int slot = base; slot < n; slot++) {
			if (tryRelease(slot)) {
				return slot;
			}
		}
		// All slots still in flight: caller should orphan the oldest base slot instead of stalling.
		int slot = cursor;
		cursor = (slot + 1) % base;
		Fence old = fences[slot];
		if (old != null) {
			old.close();
			fences[slot] = null;
		}
		return ~slot;
	}

	private boolean tryRelease(int slot) {
		Fence fence = fences[slot];
		if (fence == null) {
			return true;
		}
		if (fence.awaitCompletion(0L)) {
			fence.close();
			fences[slot] = null;
			return true;
		}
		return false;
	}

	/** Mark {@code slot}'s draws in flight; call after the render pass closes. */
	void mark(int slot) {
		if (!ON) {
			return;
		}
		Fence previous = fences[slot];
		if (previous != null) {
			previous.close();
		}
		fences[slot] = factory.get();
	}

	/** Close every pending fence (called when the buffers are freed). */
	void close() {
		for (int i = 0; i < fences.length; i++) {
			if (fences[i] != null) {
				fences[i].close();
				fences[i] = null;
			}
		}
	}
}
//#endif
