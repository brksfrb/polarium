package com.arcticlauncher.polarium.legacy;

import com.arcticlauncher.polarium.legacy.mixin.BuiltChunkIndexAccess;
import com.arcticlauncher.polarium.legacy.mixin.CullingCameraViewAccess;
import com.arcticlauncher.polarium.legacy.mixin.StorageAccess;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import net.minecraft.client.render.BaseFrustum;
import net.minecraft.client.render.BuiltChunkStorage;
import net.minecraft.client.render.CameraView;
import net.minecraft.client.render.CullingCameraView;
import net.minecraft.client.world.BuiltChunk;
import net.minecraft.client.world.ChunkAssemblyHelper;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;

/**
 * The game's walk through the chunk sections you can see (WorldRenderer.setupTerrain), same order and
 * same answers, without a new object per section: a queue of arrays, the directions travelled kept as
 * bits, the neighbour found by arithmetic and the frustum test cut to one corner per plane.
 *
 * <p>The frustum test: the game keeps a box when any of its 8 corners is inside every plane. The corner
 * that is furthest along a plane's normal has the largest value of the plane equation (the equation is
 * computed the same way, and float rounding keeps the order), so a box is outside a plane exactly when
 * that one corner is.
 *
 * <p>Turning the camera runs the walk every frame. What it reads about a section (its position, and through which
 * faces it can be seen through) only changes when the section moves or is rebuilt, so it is kept per storage slot
 * in flat arrays and read from there: a section's see-through answers are worked out once per build result (one
 * row per face it is entered from, when first needed), its position once per move. The walk visits the same
 * sections in the same order with the same answers (-Dpolarium.terrain.verify=true still compares every walk with
 * the game's own).
 */
public final class TerrainWalk {
	private static final Direction[] DIRS = Direction.values();
	private static final int[] OPPOSITE = new int[6];
	private static final int[] DX = new int[6];
	private static final int[] DY = new int[6];
	private static final int[] DZ = new int[6];

	static {
		for (Direction d : DIRS) {
			OPPOSITE[d.ordinal()] = d.getOpposite().ordinal();
			DX[d.ordinal()] = d.getOffsetX() * 16;
			DY[d.ordinal()] = d.getOffsetY() * 16;
			DZ[d.ordinal()] = d.getOffsetZ() * 16;
		}
	}

	/** The chunk sections reached, in the order the game visits them. */
	public BuiltChunk[] visible = new BuiltChunk[0];
	public int visibleCount;

	private BuiltChunk[] queue = new BuiltChunk[0];
	/** The storage slot of each queue entry. */
	private int[] queueSlot = new int[0];
	private int[] cameFrom = new int[0];
	private int[] facing = new int[0];
	/** What each visited section's visibility data was when the walk read it (a rebuild can swap it any time). */
	private ChunkAssemblyHelper[] helpers = new ChunkAssemblyHelper[0];
	private int seedCount;
	private int direct;
	private int head;
	private int tail;

	private int frame;
	private boolean cull;
	private int camX;
	private int camZ;
	private int reach;
	private BuiltChunk[] chunks;
	/** The frame each storage slot was last reached in (the game keeps this in every section; here it stays in one array). */
	private int[] stamps = new int[0];
	/** Per slot: the build result the see-through bits below were read from, which rows (entry faces) are read, and the bits (row * 6 + exit face). */
	private ChunkAssemblyHelper[] slotHelper = new ChunkAssemblyHelper[0];
	private int[] slotRows = new int[0];
	private long[] slotSeen = new long[0];
	/** Per slot: the position object the corner below was read from, and the corner. */
	private BlockPos[] slotPos = new BlockPos[0];
	private int[] slotX = new int[0];
	private int[] slotY = new int[0];
	private int[] slotZ = new int[0];
	private int sizeX;
	private int sizeY;
	private int sizeZ;

	private CameraView view;
	private boolean fast;
	private final double[] planes = new double[24];
	private double viewX;
	private double viewY;
	private double viewZ;

	/** Starts a walk; the storage's arrays are sized for the most sections it can hold. */
	public void begin(BuiltChunkStorage storage, CameraView view, int frame, boolean cull, BlockPos cameraChunk, int renderDistance) {
		StorageAccess access = (StorageAccess) storage;
		if (this.chunks != storage.chunks || stamps.length != storage.chunks.length) {
			stamps = new int[storage.chunks.length];
			java.util.Arrays.fill(stamps, -1);
			slotHelper = new ChunkAssemblyHelper[storage.chunks.length];
			slotRows = new int[storage.chunks.length];
			slotSeen = new long[storage.chunks.length];
			slotPos = new BlockPos[storage.chunks.length];
			slotX = new int[storage.chunks.length];
			slotY = new int[storage.chunks.length];
			slotZ = new int[storage.chunks.length];
		}
		this.chunks = storage.chunks;
		this.sizeX = access.polarium$sizeX();
		this.sizeY = access.polarium$sizeY();
		this.sizeZ = access.polarium$sizeZ();
		if (queue.length < chunks.length) {
			queue = new BuiltChunk[chunks.length];
			queueSlot = new int[chunks.length];
			cameFrom = new int[chunks.length];
			facing = new int[chunks.length];
			visible = new BuiltChunk[chunks.length];
			helpers = new ChunkAssemblyHelper[chunks.length];
		}
		head = 0;
		tail = 0;
		visibleCount = 0;
		direct = 0;
		this.frame = frame;
		this.cull = cull;
		this.camX = cameraChunk.getX();
		this.camZ = cameraChunk.getZ();
		this.reach = renderDistance * 16;
		this.view = view;
		this.fast = false;
		if (view instanceof CullingCameraView) {
			CullingCameraViewAccess cv = (CullingCameraViewAccess) view;
			BaseFrustum frustum = cv.polarium$clipper();
			if (frustum != null && frustum.getClass() == net.minecraft.client.render.Frustum.class && frustum.homogeneousCoordinates.length == 6) {
				for (int i = 0; i < 6; i++) {
					float[] p = frustum.homogeneousCoordinates[i];
					for (int j = 0; j < 4; j++) {
						planes[i * 4 + j] = p[j];
					}
				}
				viewX = cv.polarium$x();
				viewY = cv.polarium$y();
				viewZ = cv.polarium$z();
				this.fast = true;
			}
		}
	}

	public boolean inFrustum(Box box) {
		if (!fast) {
			return view.isBoxInFrustum(box);
		}
		double minX = box.minX - viewX;
		double minY = box.minY - viewY;
		double minZ = box.minZ - viewZ;
		double maxX = box.maxX - viewX;
		double maxY = box.maxY - viewY;
		double maxZ = box.maxZ - viewZ;
		double[] p = planes;
		for (int i = 0; i < 24; i += 4) {
			double a = p[i];
			double b = p[i + 1];
			double c = p[i + 2];
			double x = a > 0 ? maxX : minX;
			double y = b > 0 ? maxY : minY;
			double z = c > 0 ? maxZ : minZ;
			if (!(a * x + b * y + c * z + p[i + 3] > 0.0)) {
				return false;
			}
		}
		return true;
	}

	public void setCull(boolean cull) {
		this.cull = cull;
	}

	/** A section the walk starts from (the game has already checked what it needs to); slot is {@link #slotAt}. */
	public void seed(BuiltChunk chunk, int slot) {
		stamps[slot] = frame;
		if (seeds.length < tail + 1) {
			seeds = java.util.Arrays.copyOf(seeds, Math.max(16, seeds.length * 2));
		}
		seeds[tail] = chunk;
		queue[tail] = chunk;
		queueSlot[tail] = slot;
		cameFrom[tail] = -1;
		facing[tail] = 0;
		tail++;
	}

	public void addVisible(BuiltChunk chunk) {
		helpers[visibleCount] = null;
		visible[visibleCount++] = chunk;
		direct++;
	}

	/** Where the game's storage keeps the section at a block position, or -1 when it has none there. */
	public int slotAt(int x, int y, int z) {
		int sy = y >> 4;
		if (sy < 0 || sy >= sizeY) {
			return -1;
		}
		int ix = (x >> 4) % sizeX;
		if (ix < 0) {
			ix += sizeX;
		}
		int iz = (z >> 4) % sizeZ;
		if (iz < 0) {
			iz += sizeZ;
		}
		return (iz * sizeY + sy) * sizeX + ix;
	}

	/** Visits every section reachable from the seeds. */
	public void run() {
		seedCount = tail;
		while (head < tail) {
			BuiltChunk chunk = queue[head];
			int at = queueSlot[head];
			int from = cameFrom[head];
			int mask = facing[head];
			head++;
			ChunkAssemblyHelper helper = chunk.method_10170();
			helpers[visibleCount] = helper;
			visible[visibleCount++] = chunk;
			position(at, chunk);
			int px = slotX[at];
			int py = slotY[at];
			int pz = slotZ[at];
			// the see-through answers out of this section for the face it was entered through
			long seen = cull && from >= 0 ? row(at, helper, OPPOSITE[from]) : -1L;
			for (int d = 0; d < 6; d++) {
				int opposite = OPPOSITE[d];
				if (cull && (mask >> opposite & 1) != 0) {
					continue;
				}
				int nx = px + DX[d];
				int ny = py + DY[d];
				int nz = pz + DZ[d];
				int slot = reachSlot(nx, ny, nz);
				// already reached: nothing below can change that, so the visibility lookup is not needed
				if (slot < 0 || stamps[slot] == frame) {
					continue;
				}
				if ((seen >> d & 1) == 0) {
					continue;
				}
				stamps[slot] = frame;
				// the slot may hold a section from the far edge of the storage, so the test uses that section's own box
				BuiltChunk next = chunks[slot];
				if (inFrustumAt(slot, next)) {
					queue[tail] = next;
					queueSlot[tail] = slot;
					cameFrom[tail] = d;
					facing[tail] = mask | 1 << d;
					tail++;
				}
			}
		}
	}

	/**
	 * Bits 0 to 5: whether the section in this slot can be seen through from face {@code entry} to each face, as its
	 * build result says (read once per build result and entry face).
	 */
	private long row(int slot, ChunkAssemblyHelper helper, int entry) {
		if (slotHelper[slot] != helper) {
			slotHelper[slot] = helper;
			slotRows[slot] = 0;
			slotSeen[slot] = 0L;
		}
		if ((slotRows[slot] >> entry & 1) == 0) {
			long bits = 0L;
			Direction in = DIRS[entry];
			for (int d = 0; d < 6; d++) {
				if (helper.isVisibleThrough(in, DIRS[d])) {
					bits |= 1L << (entry * 6 + d);
				}
			}
			slotSeen[slot] |= bits;
			slotRows[slot] |= 1 << entry;
		}
		return slotSeen[slot] >>> (entry * 6) & 0x3F;
	}

	/** The section's corner, read again only when it has moved (a move makes a new position object). */
	private void position(int slot, BuiltChunk chunk) {
		BlockPos pos = chunk.getPos();
		if (slotPos[slot] != pos) {
			slotPos[slot] = pos;
			slotX[slot] = pos.getX();
			slotY[slot] = pos.getY();
			slotZ[slot] = pos.getZ();
		}
	}

	/** {@link #inFrustum} for the section's box (its corner to 16 blocks further), from the slot's kept corner. */
	private boolean inFrustumAt(int slot, BuiltChunk chunk) {
		if (!fast) {
			return view.isBoxInFrustum(chunk.field_11071);
		}
		position(slot, chunk);
		double minX = slotX[slot] - viewX;
		double minY = slotY[slot] - viewY;
		double minZ = slotZ[slot] - viewZ;
		double maxX = slotX[slot] + 16 - viewX;
		double maxY = slotY[slot] + 16 - viewY;
		double maxZ = slotZ[slot] + 16 - viewZ;
		double[] p = planes;
		for (int i = 0; i < 24; i += 4) {
			double a = p[i];
			double b = p[i + 1];
			double c = p[i + 2];
			double x = a > 0 ? maxX : minX;
			double y = b > 0 ? maxY : minY;
			double z = c > 0 ? maxZ : minZ;
			if (!(a * x + b * y + c * z + p[i + 3] > 0.0)) {
				return false;
			}
		}
		return true;
	}

	/** The section the storage keeps for this block position when it really is at that position, else null. */
	public BuiltChunk sectionAt(int x, int y, int z) {
		int slot = slotAt(x, y, z);
		if (slot < 0 || slot >= chunks.length) {
			return null;
		}
		BuiltChunk chunk = chunks[slot];
		BlockPos pos = chunk.getPos();
		return pos.getX() == (x & ~15) && pos.getY() == (y & ~15) && pos.getZ() == (z & ~15) ? chunk : null;
	}

	private int reachSlot(int x, int y, int z) {
		if (Math.abs(camX - x) > reach || y < 0 || y >= 256 || Math.abs(camZ - z) > reach) {
			return -1;
		}
		return slotAt(x, y, z);
	}

	/** For the pool of per-section records the game's own lists want. */
	public static int indexOf(BuiltChunk chunk) {
		return ((BuiltChunkIndexAccess) chunk).polarium$index();
	}

	/**
	 * -Dpolarium.terrain.verify=true: walks again the way the game's own code does (sets, a linked
	 * queue, the game's neighbour lookup and its own frustum test) from the same seeds, and compares.
	 * Returns what differs, or null when the two walks agree.
	 */
	public String verify(int referenceMark, BuiltChunkStorage storage, BlockPos cameraChunk, int renderDistance) {
		List<BuiltChunk> expected = new ArrayList<>();
		// the chunk builder thread may swap a section's visibility data between the two walks: use what this walk saw
		IdentityHashMap<BuiltChunk, ChunkAssemblyHelper> seen = new IdentityHashMap<>();
		for (int i = 0; i < visibleCount; i++) {
			if (helpers[i] != null) {
				seen.put(visible[i], helpers[i]);
			}
		}
		Queue<Object[]> queue = new LinkedList<>();
		for (int i = 0; i < direct; i++) {
			expected.add(visible[i]);
		}
		for (int i = 0; i < seedCount; i++) {
			BuiltChunk seed = visibleSeed(i);
			seed.method_10156(referenceMark);
			queue.add(new Object[] {seed, null, EnumSet.noneOf(Direction.class)});
		}
		while (!queue.isEmpty()) {
			Object[] entry = queue.poll();
			BuiltChunk chunk = (BuiltChunk) entry[0];
			Direction from = (Direction) entry[1];
			@SuppressWarnings("unchecked")
			Set<Direction> travelled = (Set<Direction>) entry[2];
			expected.add(chunk);
			for (Direction d : Direction.values()) {
				BuiltChunk next = referenceNeighbour(storage, cameraChunk, renderDistance, chunk, d);
				if ((!cull || !travelled.contains(d.getOpposite()))
						&& (!cull || from == null || helperOf(seen, chunk).isVisibleThrough(from.getOpposite(), d))
						&& next != null
						&& next.method_10156(referenceMark)
						&& view.isBoxInFrustum(next.field_11071)) {
					Set<Direction> set = EnumSet.noneOf(Direction.class);
					set.addAll(travelled);
					set.add(d);
					queue.add(new Object[] {next, d, set});
				}
			}
		}
		if (expected.size() != visibleCount) {
			return "game's walk saw " + expected.size() + " sections, this one " + visibleCount;
		}
		for (int i = 0; i < visibleCount; i++) {
			if (expected.get(i) != visible[i]) {
				return "section " + i + " differs";
			}
		}
		return null;
	}

	private static ChunkAssemblyHelper helperOf(IdentityHashMap<BuiltChunk, ChunkAssemblyHelper> seen, BuiltChunk chunk) {
		ChunkAssemblyHelper helper = seen.get(chunk);
		return helper != null ? helper : chunk.method_10170();
	}

	private BuiltChunk[] seeds = new BuiltChunk[0];

	private BuiltChunk visibleSeed(int i) {
		return seeds[i];
	}

	private static BuiltChunk referenceNeighbour(BuiltChunkStorage storage, BlockPos camera, int renderDistance, BuiltChunk chunk, Direction d) {
		BlockPos pos = chunk.method_10161(d);
		if (Math.abs(camera.getX() - pos.getX()) > renderDistance * 16) {
			return null;
		} else if (pos.getY() < 0 || pos.getY() >= 256) {
			return null;
		} else {
			return Math.abs(camera.getZ() - pos.getZ()) > renderDistance * 16 ? null : ((StorageAccess) storage).polarium$chunkAt(pos);
		}
	}
}
