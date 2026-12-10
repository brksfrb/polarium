package com.arcticlauncher.polarium.legacy;

import com.mojang.blaze3d.platform.GLX;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLContext;

/**
 * Region batches with "Use VBOs" on. The game gives every chunk section its own vertex buffer per layer and draws
 * each one with a push, translate, matrix, bind, four pointer calls, a draw and a pop. Here the sections of one
 * region (see {@link Regions}) and one layer share a few large vertex buffers ("pages"): a section's vertices are
 * a range in one page, written with glBufferSubData when the chunk builder hands them over, and a region's
 * sections are drawn with one translate, one bind and pointer setup per page, and one glMultiDrawArrays.
 *
 * <p>Vertices are region relative (the same build offset as the display list path). Everything here runs on the
 * render thread; ranges freed elsewhere wait in a queue for it.
 */
public final class VboRegions {
	/** Bytes per vertex of the game's block format (position, colour, texture, light map). */
	public static final int STRIDE = 28;
	private static final int LAYERS = 4;
	/** The first page of a region and layer, in vertices (about 0.9 MB for the solid layer). */
	private static final int FIRST_PAGE_SOLID = 1 << 15;
	private static final int FIRST_PAGE_OTHER = 1 << 13;
	/** Pages grow up to this many vertices (about 14 MB); a bigger section gets a page of its own size. */
	private static final int MAX_PAGE = 1 << 19;
	/** Ranges are handed out in steps of this many vertices (one quad is 4). */
	private static final int GRAIN = 64;

	private static volatile boolean supported;
	private static boolean decided;

	@SuppressWarnings("unchecked")
	private static final Map<Long, Pages>[] REGIONS = new HashMap[LAYERS];
	private static final ConcurrentLinkedQueue<Slot> LATE_FREES = new ConcurrentLinkedQueue<>();

	static {
		for (int i = 0; i < LAYERS; i++) {
			REGIONS[i] = new HashMap<>();
		}
	}

	private VboRegions() {
	}

	/** One vertex buffer of a region and layer, and its free ranges (start to length, in vertices). */
	public static final class Page {
		final int id;
		final int capacity;
		final Pages owner;
		int used;
		final TreeMap<Integer, Integer> free = new TreeMap<>();

		Page(int id, int capacity, Pages owner) {
			this.id = id;
			this.capacity = capacity;
			this.owner = owner;
			free.put(0, capacity);
		}
	}

	/** The pages of one region and layer. */
	static final class Pages {
		final long key;
		final int layer;
		final ArrayList<Page> list = new ArrayList<>(2);

		Pages(long key, int layer) {
			this.key = key;
			this.layer = layer;
		}
	}

	/** Where one section's vertices of one layer are. */
	public static final class Slot {
		public final Page page;
		public final int first;
		final int capacity;
		public int count;
		boolean freed;

		Slot(Page page, int first, int capacity) {
			this.page = page;
			this.first = first;
			this.capacity = capacity;
		}
	}

	/**
	 * Decides once, on the render thread, whether the driver has what this needs (OpenGL 1.5 buffers and 1.4
	 * glMultiDrawArrays). Called before the world renderer makes its sections.
	 */
	public static void decide() {
		if (decided) {
			return;
		}
		decided = true;
		boolean ok = false;
		try {
			ContextCapabilities caps = GLContext.getCapabilities();
			ok = caps.OpenGL15 && caps.OpenGL14;
		} catch (Throwable t) {
			System.out.println("[Polarium] vertex buffer regions off: " + t);
		}
		supported = Flags.VBO_REGIONS && Flags.REGIONS && ok;
		System.out.println("[Polarium] vertex buffer regions " + (supported ? "available" : "off (driver or -Dpolarium.vboregions=false)"));
	}

	/** The driver can do it and the flag is on (vertex buffers themselves may still be off in the options). */
	public static boolean supported() {
		return supported;
	}

	/** Vertex buffers are on and drawn by region. */
	public static boolean active() {
		return supported && GLX.supportsVbo();
	}

	/** The pages' key for a region corner. */
	static long key(int regionX, int regionZ) {
		return (long) regionX << 32 ^ (regionZ & 0xFFFFFFFFL);
	}

	/**
	 * A section's new vertices for one layer (the buffer from position 0 to its limit), into its range: the same
	 * range when they still fit, else a new one. Returns the slot to keep (null when there are no vertices).
	 */
	public static Slot upload(Slot old, int layer, int regionX, int regionZ, ByteBuffer data) {
		drainLateFrees();
		int bytes = data.limit();
		int vertices = bytes / STRIDE;
		if (vertices <= 0) {
			free(old);
			return null;
		}
		long key = key(regionX, regionZ);
		Slot slot = old;
		if (slot == null || slot.freed || slot.page.owner.key != key || slot.page.owner.layer != layer || slot.capacity < vertices) {
			free(old);
			slot = allocate(layer, key, vertices);
		}
		slot.count = vertices;
		data.position(0);
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, slot.page.id);
		GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) slot.first * STRIDE, data);
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
		data.position(0);
		return slot;
	}

	/** Gives a range back. Safe from any thread: off the render thread it waits for the next upload. */
	public static void free(Slot slot) {
		if (slot == null || slot.freed) {
			return;
		}
		if (!MinecraftClient.getInstance().isOnThread()) {
			LATE_FREES.add(slot);
			return;
		}
		release(slot);
	}

	private static void drainLateFrees() {
		Slot slot;
		while ((slot = LATE_FREES.poll()) != null) {
			release(slot);
		}
	}

	private static void release(Slot slot) {
		if (slot.freed) {
			return;
		}
		slot.freed = true;
		slot.count = 0;
		Page page = slot.page;
		page.used -= slot.capacity;
		int start = slot.first;
		int length = slot.capacity;
		Map.Entry<Integer, Integer> before = page.free.floorEntry(start);
		if (before != null && before.getKey() + before.getValue() == start) {
			start = before.getKey();
			length += before.getValue();
			page.free.remove(before.getKey());
		}
		Integer after = page.free.get(start + length);
		if (after != null) {
			page.free.remove(start + length);
			length += after;
		}
		page.free.put(start, length);
		if (page.used == 0) {
			Pages owner = page.owner;
			owner.list.remove(page);
			GL15.glDeleteBuffers(page.id);
			if (owner.list.isEmpty()) {
				REGIONS[owner.layer].remove(owner.key);
			}
		}
	}

	private static Slot allocate(int layer, long key, int vertices) {
		int capacity = roundUp(vertices + vertices / 8);
		Pages pages = REGIONS[layer].get(key);
		if (pages == null) {
			pages = new Pages(key, layer);
			REGIONS[layer].put(key, pages);
		}
		for (Page page : pages.list) {
			Slot slot = take(page, capacity);
			if (slot == null && capacity > vertices) {
				slot = take(page, roundUp(vertices));
			}
			if (slot != null) {
				return slot;
			}
		}
		int largest = 0;
		for (Page page : pages.list) {
			largest = Math.max(largest, page.capacity);
		}
		int size = largest == 0 ? (layer == 0 ? FIRST_PAGE_SOLID : FIRST_PAGE_OTHER) : Math.min(MAX_PAGE, largest * 2);
		size = Math.max(size, capacity);
		int id = GL15.glGenBuffers();
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, id);
		GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) size * STRIDE, GL15.GL_STATIC_DRAW);
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
		Page page = new Page(id, size, pages);
		pages.list.add(page);
		return take(page, capacity);
	}

	/** First fit in one page, or null. */
	private static Slot take(Page page, int capacity) {
		for (Iterator<Map.Entry<Integer, Integer>> it = page.free.entrySet().iterator(); it.hasNext();) {
			Map.Entry<Integer, Integer> range = it.next();
			int length = range.getValue();
			if (length >= capacity) {
				int start = range.getKey();
				it.remove();
				if (length > capacity) {
					page.free.put(start + capacity, length - capacity);
				}
				page.used += capacity;
				return new Slot(page, start, capacity);
			}
		}
		return null;
	}

	private static int roundUp(int vertices) {
		return (vertices + GRAIN - 1) / GRAIN * GRAIN;
	}

	/** The pointers of the game's block format, for the bound buffer (as the game's own vertex buffer renderer sets them). */
	static void pointers() {
		GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, 0L);
		GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, STRIDE, 12L);
		GL11.glTexCoordPointer(2, GL11.GL_FLOAT, STRIDE, 16L);
		GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
		GL11.glTexCoordPointer(2, GL11.GL_SHORT, STRIDE, 24L);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
	}

	static void bind(Page page) {
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, page == null ? 0 : page.id);
	}

	static void multiDraw(java.nio.IntBuffer firsts, java.nio.IntBuffer counts) {
		GL14.glMultiDrawArrays(GL11.GL_QUADS, firsts, counts);
	}

	/** The client arrays the game enables around its own vertex buffer terrain pass. */
	public static void enableArrays() {
		GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
		GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
	}

	/** And switches them off again the way the game does afterwards. */
	public static void disableArrays() {
		GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
		GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
		com.mojang.blaze3d.platform.GlStateManager.clearColor();
	}
}
