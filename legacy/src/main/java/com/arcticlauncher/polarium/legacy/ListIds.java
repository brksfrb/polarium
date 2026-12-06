package com.arcticlauncher.polarium.legacy;

import net.minecraft.client.util.GlAllocationUtils;

/**
 * Display list ids for chunk sections, reserved a block at a time. The game makes one glGenLists call per
 * section when a world is set up or the renderer reloads: 10,000 calls at render distance 12 and 67,600
 * at 32, inside a single frame. A section still gets four consecutive ids of its own and deletes exactly
 * those, as before. Client thread only (the game makes sections there).
 */
public final class ListIds {
	/** Ids per reservation: 1,024 sections' worth. */
	private static final int BLOCK = 4096;

	private static int next;
	private static int left;

	private ListIds() {
	}

	public static int take(int count) {
		if (!Flags.LIST_IDS || count > BLOCK) {
			return GlAllocationUtils.genLists(count);
		}
		if (left < count) {
			if (left > 0) {
				// the tail of the old block is too short for this request: give it back
				GlAllocationUtils.deleteLists(next, left);
			}
			next = GlAllocationUtils.genLists(BLOCK);
			left = BLOCK;
		}
		int first = next;
		next += count;
		left -= count;
		return first;
	}
}
