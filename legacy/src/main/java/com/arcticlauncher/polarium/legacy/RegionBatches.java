package com.arcticlauncher.polarium.legacy;

import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.List;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.world.ChunkAssemblyHelper;
import net.minecraft.client.render.world.ChunkRenderHelperImpl;
import net.minecraft.client.world.BuiltChunk;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.opengl.GL11;

/**
 * Draws one layer of the visible chunk sections as a few large calls: the sections are grouped by region
 * and each group is one translate and one glCallLists of the sections' display lists.
 *
 * <p>The opaque layers are grouped by region wherever the sections sit in the visible list (nothing two
 * sections draw can overlap, so their order does not matter). The translucent layer keeps the game's
 * back to front order exactly: only neighbours in that order that share a region are drawn together.
 *
 * <p>With vertex buffers on ({@link VboRegions#active}) a group is drawn from the region's shared buffers: one
 * bind and pointer setup per buffer and one glMultiDrawArrays of the sections' ranges, in the same order.
 */
public final class RegionBatches {
	private static final int TABLE_BITS = 10;
	private static final int TABLE_SIZE = 1 << TABLE_BITS;
	/** More regions than this in one layer (never in practice): fall back to runs, which are always correct. */
	private static final int MAX_GROUPS = TABLE_SIZE / 2;

	private int[] lists = new int[0];
	private int[] group = new int[0];
	private int[] regionXOf = new int[0];
	private int[] regionZOf = new int[0];
	private int[] regionX = new int[0];
	private int[] regionZ = new int[0];
	private int[] start = new int[0];
	private int[] fill = new int[0];
	private IntBuffer sorted = allocate(0);
	/** Vertex buffer mode: each entry's range, and the entries in group order. */
	private VboRegions.Slot[] slots = new VboRegions.Slot[0];
	private int[] order = new int[0];
	private IntBuffer firsts = allocate(0);
	private IntBuffer counts = allocate(0);
	private VboRegions.Page[] pages = new VboRegions.Page[8];
	private boolean vbo;

	private final long[] tableKey = new long[TABLE_SIZE];
	private final int[] tableValue = new int[TABLE_SIZE];
	private final int[] tableStamp = new int[TABLE_SIZE];
	private int stamp;

	/** Draws the sections the game collected for this layer, in the game's order of preference. */
	public void render(List<BuiltChunk> sections, RenderLayer layer, double viewX, double viewY, double viewZ) {
		int count = sections.size();
		if (count == 0) {
			return;
		}
		ensure(count);
		vbo = VboRegions.active();
		int ordinal = layer.ordinal();
		for (int i = 0; i < count; i++) {
			BuiltChunk section = sections.get(i);
			if (vbo) {
				putSlot(i, ((SectionSlots) section).polarium$slots()[ordinal], section.getPos());
			} else {
				put(i, listOf(section, layer), section.getPos());
			}
		}
		draw(count, layer == RenderLayer.TRANSLUCENT, viewX, viewY, viewZ);
	}

	/**
	 * One pass over the visible sections for one layer: skips the sections with nothing in this layer and draws
	 * the rest, region by region. Translucent goes from the far end of the list to the near end like the game.
	 * Returns how many sections had something in this layer (what the game's own pass returns).
	 */
	public int renderVisible(BuiltChunk[] visible, int total, RenderLayer layer, double viewX, double viewY, double viewZ) {
		ensure(total);
		boolean ordered = layer == RenderLayer.TRANSLUCENT;
		vbo = VboRegions.active();
		int ordinal = layer.ordinal();
		int found = 0;
		for (int k = 0; k < total; k++) {
			BuiltChunk section = visible[ordered ? total - 1 - k : k];
			ChunkAssemblyHelper helper = section.method_10170();
			if (!helper.method_10149(layer)) {
				if (vbo) {
					putSlot(found++, ((SectionSlots) section).polarium$slots()[ordinal], section.getPos());
				} else {
					put(found++, ((ChunkRenderHelperImpl) section).method_10153(layer, helper), section.getPos());
				}
			}
		}
		if (found > 0) {
			draw(found, ordered, viewX, viewY, viewZ);
		}
		return found;
	}

	private void putSlot(int i, VboRegions.Slot slot, BlockPos pos) {
		boolean drawable = slot != null && slot.count > 0;
		slots[i] = drawable ? slot : null;
		put(i, drawable ? 0 : -1, pos);
	}

	private void put(int i, int list, BlockPos pos) {
		lists[i] = list;
		regionXOf[i] = Regions.origin(pos.getX());
		regionZOf[i] = Regions.origin(pos.getZ());
	}

	private void draw(int count, boolean ordered, double viewX, double viewY, double viewZ) {
		int groups = ordered ? runs(count) : byRegion(count);
		if (groups < 0) {
			groups = runs(count);
		}
		layout(count, groups);
		if (vbo) {
			drawBuffers(groups, ordered, viewX, viewY, viewZ);
			return;
		}
		for (int g = 0; g < groups; g++) {
			int from = start[g];
			int to = g + 1 < groups ? start[g + 1] : drawn;
			if (to == from) {
				continue;
			}
			sorted.limit(to).position(from);
			GlStateManager.pushMatrix();
			GlStateManager.translate((float) (regionX[g] - viewX), (float) (0 - viewY), (float) (regionZ[g] - viewZ));
			GL11.glCallLists(sorted);
			GlStateManager.popMatrix();
		}
	}

	/** The vertex buffer version of the loop above: per group one translate, then the ranges page by page. */
	private void drawBuffers(int groups, boolean ordered, double viewX, double viewY, double viewZ) {
		VboRegions.Page bound = null;
		for (int g = 0; g < groups; g++) {
			int from = start[g];
			int to = g + 1 < groups ? start[g + 1] : drawn;
			if (to == from) {
				continue;
			}
			GlStateManager.pushMatrix();
			GlStateManager.translate((float) (regionX[g] - viewX), (float) (0 - viewY), (float) (regionZ[g] - viewZ));
			if (ordered) {
				// back to front: consecutive ranges of one buffer go in one call, in order
				int k = from;
				while (k < to) {
					VboRegions.Page page = slots[order[k]].page;
					firsts.clear();
					counts.clear();
					while (k < to && slots[order[k]].page == page) {
						VboRegions.Slot slot = slots[order[k++]];
						firsts.put(slot.first);
						counts.put(slot.count);
					}
					bound = flush(page, bound);
				}
			} else {
				int distinct = 0;
				for (int k = from; k < to; k++) {
					VboRegions.Page page = slots[order[k]].page;
					boolean seen = false;
					for (int p = 0; p < distinct; p++) {
						if (pages[p] == page) {
							seen = true;
							break;
						}
					}
					if (!seen) {
						if (distinct == pages.length) {
							pages = java.util.Arrays.copyOf(pages, distinct * 2);
						}
						pages[distinct++] = page;
					}
				}
				for (int p = 0; p < distinct; p++) {
					VboRegions.Page page = pages[p];
					pages[p] = null;
					firsts.clear();
					counts.clear();
					for (int k = from; k < to; k++) {
						VboRegions.Slot slot = slots[order[k]];
						if (slot.page == page) {
							firsts.put(slot.first);
							counts.put(slot.count);
						}
					}
					bound = flush(page, bound);
				}
			}
			GlStateManager.popMatrix();
		}
		VboRegions.bind(null);
	}

	private VboRegions.Page flush(VboRegions.Page page, VboRegions.Page bound) {
		firsts.flip();
		counts.flip();
		if (page != bound) {
			VboRegions.bind(page);
			VboRegions.pointers();
		}
		VboRegions.multiDraw(firsts, counts);
		return page;
	}

	/** Groups by order of first appearance; returns the group count, or -1 when there are too many regions. */
	private int byRegion(int count) {
		stamp++;
		int groups = 0;
		for (int i = 0; i < count; i++) {
			int rx = regionXOf[i];
			int rz = regionZOf[i];
			long key = (long) rx << 32 ^ (rz & 0xFFFFFFFFL);
			int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> (64 - TABLE_BITS));
			while (tableStamp[slot] == stamp && tableKey[slot] != key) {
				slot = slot + 1 & TABLE_SIZE - 1;
			}
			if (tableStamp[slot] != stamp) {
				if (groups == MAX_GROUPS) {
					return -1;
				}
				tableStamp[slot] = stamp;
				tableKey[slot] = key;
				tableValue[slot] = groups;
				regionX[groups] = rx;
				regionZ[groups] = rz;
				groups++;
			}
			group[i] = tableValue[slot];
		}
		return groups;
	}

	/** Groups consecutive sections of one region; returns the group count. */
	private int runs(int count) {
		int groups = 0;
		int lastX = 0;
		int lastZ = 0;
		for (int i = 0; i < count; i++) {
			int rx = regionXOf[i];
			int rz = regionZOf[i];
			if (i == 0 || rx != lastX || rz != lastZ) {
				regionX[groups] = rx;
				regionZ[groups] = rz;
				groups++;
				lastX = rx;
				lastZ = rz;
			}
			group[i] = groups - 1;
		}
		return groups;
	}

	/** Counting sort of the list ids by group, keeping their order inside a group; drops sections with nothing to draw. */
	private void layout(int count, int groups) {
		for (int g = 0; g < groups; g++) {
			fill[g] = 0;
		}
		for (int i = 0; i < count; i++) {
			if (lists[i] >= 0) {
				fill[group[i]]++;
			}
		}
		int total = 0;
		for (int g = 0; g < groups; g++) {
			int size = fill[g];
			start[g] = total;
			fill[g] = total;
			total += size;
		}
		sorted.clear();
		for (int i = 0; i < count; i++) {
			if (lists[i] >= 0) {
				int at = fill[group[i]]++;
				if (vbo) {
					order[at] = i;
				} else {
					sorted.put(at, lists[i]);
				}
			}
		}
		drawn = total;
	}

	/** How many display lists the last layout holds. */
	private int drawn;

	private static int listOf(BuiltChunk section, RenderLayer layer) {
		ChunkRenderHelperImpl impl = (ChunkRenderHelperImpl) section;
		return impl.method_10153(layer, impl.method_10170());
	}

	private void ensure(int count) {
		if (lists.length >= count) {
			return;
		}
		int size = Math.max(count, 1024);
		lists = new int[size];
		group = new int[size];
		regionXOf = new int[size];
		regionZOf = new int[size];
		regionX = new int[size];
		regionZ = new int[size];
		start = new int[size];
		fill = new int[size];
		sorted = allocate(size);
		slots = new VboRegions.Slot[size];
		order = new int[size];
		firsts = allocate(size);
		counts = allocate(size);
	}

	private static IntBuffer allocate(int size) {
		return ByteBuffer.allocateDirect(Math.max(size, 1) * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
	}
}
