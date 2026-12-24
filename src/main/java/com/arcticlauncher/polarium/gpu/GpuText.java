//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.arcticlauncher.polarium.GlyphRuns;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Name tags on the GPU, kept there between frames. A tag's quads are recorded
 * once in its own space ({@link GlyphRuns}) and uploaded once into a glyph
 * pool on the GPU; each frame a tag costs only its pose and light, plus one
 * small record per run (where its glyphs are, how many, which tag). A render
 * type's tags are one instanced draw: each instance is one run, its vertices
 * read from the pool, and slots past a short run's end collapse to nothing.
 * Draws keep the order the game submitted them in, as the game merges a
 * render type's tags within a group.
 *
 * When the pool fills (tag texts keep changing) it grows, up to a limit, and
 * then starts over; runs simply upload again when next drawn.
 *
 * On by default; -Dpolarium.gpuText=false keeps name tags on the game's path.
 * One of these per NameTagFeatureRenderer; render thread only.
 */
public final class GpuText implements GpuFeature {
	/** Per vertex of the shared slot buffer: its number within a run. */
	static final VertexFormat SLOT_FORMAT = VertexFormat.builder(0)
			.addAttribute("Slot", GpuFormat.R32_SINT)
			.build();
	/** Per instance: the run's first pool vertex, its vertex count, its tag. */
	static final VertexFormat ITEM_FORMAT = VertexFormat.builder(1)
			.addAttribute("Item", GpuFormat.RGB32_SINT)
			.build();
	private static final int ITEM_BYTES = 12;
	/** The tags' data and the glyph pool. */
	static final BindGroupLayout LAYOUT = BindGroupLayout.builder()
			.withUniform("PolariumInstances", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
			.withUniform("PolariumGlyphs", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
			.build();
	/** Pose rows, then light. */
	private static final int TEXELS_PER_TAG = 4;
	/** Floats per pool vertex (two texels). */
	private static final int GLYPH_FLOATS = 8;
	private static final int FIRST_POOL_VERTICES = 64 * 1024;
	/** About 64 MB: past this the pool starts over instead of growing. */
	private static final int MAX_POOL_VERTICES = 2 * 1024 * 1024;
	static final Identifier TEXT_SHADER = Identifier.fromNamespaceAndPath("polarium", "core/text_pooled");
	static final Identifier BACKGROUND_SHADER = Identifier.fromNamespaceAndPath("polarium", "core/text_background_pooled");
	private static final Identifier GAME_TEXT = Identifier.withDefaultNamespace("core/text");
	private static final Identifier GAME_BACKGROUND = Identifier.withDefaultNamespace("core/text_background");
	private static final int BASE_SLOTS = 3;
	private static final int MAX_SLOTS = 6;
	private final FrameFences fences = new FrameFences(BASE_SLOTS, MAX_SLOTS);
	private static final boolean ENABLED = !"false".equals(System.getProperty("polarium.gpuText"));

	/** Whether name tags go to the GPU at all. */
	static boolean enabled() {
		return ENABLED;
	}

	private final Map<RenderType, PreparedRenderType> prepared = new IdentityHashMap<>();
	private final List<List<Batch>> groups = new ArrayList<>();
	private final List<Batch> spare = new ArrayList<>();
	private final InstanceData tags = new InstanceData();
	private @Nullable List<Batch> current;
	private boolean uploaded;
	private long frame;
	private long lastReport;
	private final GpuBuffer[] itemBuffers = new GpuBuffer[MAX_SLOTS];
	private final GpuBuffer[] tagBuffers = new GpuBuffer[MAX_SLOTS];
	private int activeSlot = -1;

	// The glyph pool: runs' vertices, placed once and drawn from every frame. One
	// for every GpuText (the game has several name tag renderers), since a run
	// remembers a single place in it.
	private static @Nullable GpuBuffer pool;
	private static int poolCapacity;
	private static int poolUsed;
	/** Bumped whenever the pool starts over: runs placed before must be placed again. */
	private static int poolGeneration;
	/** Vertices placed but not uploaded yet: they're {@code [pendingFrom, poolUsed)}. */
	private static int pendingFrom;
	private static float[] pending = new float[GLYPH_FLOATS * 4096];
	/** The pool ran out: it grows (or starts over) at the end of the frame. */
	private static boolean poolFull;
	/** Vertices placed since the last report (for the log: steady tags place none). */
	private static long placedSinceReport;

	// Slot numbers 0..n-1, shared by every draw.
	private static @Nullable GpuBuffer slots;
	private static @Nullable GpuBufferSlice slotsSlice;
	private static int slotCount;

	private static final class Batch {
		RenderType type;
		PreparedRenderType prepared;
		RenderPipeline pipeline;
		int[] items = new int[3 * 256];
		int count;
		int maxVertices;
		long offset;
	}

	@Override
	public void beginGroup(boolean strictlyOrdered) {
		List<Batch> group = new ArrayList<>();
		groups.add(group);
		current = group;
	}

	@Override
	public void endGroup() {
		current = null;
	}

	/** Take this tag onto the GPU; false to let the game write its vertices. */
	public boolean capture(Font.PreparedText text, Font.DisplayMode mode, Matrix4fc pose, int lightCoords) {
		if (!ENABLED || current == null || GpuBatches.disabled() || poolFull) {
			return false;
		}
		return captureRuns(GlyphRuns.runs(text, mode), mode, pose, lightCoords);
	}

	/** {@link #capture} with the text's runs for this mode already at hand (kept by the caller). */
	public boolean captureRuns(GlyphRuns.Run[] runs, Font.DisplayMode mode, Matrix4fc pose, int lightCoords) {
		List<Batch> group = current;
		if (!ENABLED || group == null || GpuBatches.disabled() || poolFull) {
			return false;
		}
		try {
			if (!placeable(runs, mode)) {
				return false;
			}
			commit(group, runs, mode, putTag(pose, lightCoords));
			return true;
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't take a name tag onto the GPU", e);
			return false;
		}
	}

	/**
	 * Glowing text: its outline and its main text, both onto the GPU or neither (false: the game
	 * draws the submit, outline and all). Taking the outline alone drew it twice.
	 */
	public boolean captureBoth(Font.PreparedText first, Font.DisplayMode firstMode, Font.PreparedText second, Font.DisplayMode secondMode,
			Matrix4fc pose, int lightCoords) {
		List<Batch> group = current;
		if (!ENABLED || group == null || GpuBatches.disabled() || poolFull) {
			return false;
		}
		try {
			GlyphRuns.Run[] a = GlyphRuns.runs(first, firstMode);
			GlyphRuns.Run[] b = GlyphRuns.runs(second, secondMode);
			if (!placeable(a, firstMode) || !placeable(b, secondMode)) {
				return false;
			}
			int tag = putTag(pose, lightCoords);
			commit(group, a, firstMode, tag);
			commit(group, b, secondMode, tag);
			return true;
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't take a name tag onto the GPU", e);
			return false;
		}
	}

	/** Whether every run's twin is ready, placing its glyphs in the pool (writes no tag yet). */
	private static boolean placeable(GlyphRuns.Run[] runs, Font.DisplayMode mode) {
		boolean seeThrough = mode == Font.DisplayMode.SEE_THROUGH;
		for (GlyphRuns.Run run : runs) {
			if (shaderFor(run.renderType(mode), seeThrough) == null || !place(run)) {
				return false;
			}
		}
		return true;
	}

	private int putTag(Matrix4fc pose, int lightCoords) {
		int tag = tags.texels() / TEXELS_PER_TAG;
		tags.put(pose.m00(), pose.m10(), pose.m20(), pose.m30());
		tags.put(pose.m01(), pose.m11(), pose.m21(), pose.m31());
		tags.put(pose.m02(), pose.m12(), pose.m22(), pose.m32());
		tags.put(lightCoords & 0xFFFF, (lightCoords >>> 16) & 0xFFFF, 0, 0);
		return tag;
	}

	private void commit(List<Batch> group, GlyphRuns.Run[] runs, Font.DisplayMode mode, int tag) {
		boolean seeThrough = mode == Font.DisplayMode.SEE_THROUGH;
		for (GlyphRuns.Run run : runs) {
			add(batchFor(group, run.renderType(mode), seeThrough), run, tag);
		}
	}

	/** Make sure the run's vertices are in the pool; false if the pool is full this frame. */
	/**
	 * Many tags at once (a crowd's: see CrowdTags), in order: the
	 * {@code i}th has runs {@code runs[i]} (null: not drawn), and its pose and
	 * light are those of tag {@code order[i]} ({@code poses[16 * order[i]]},
	 * {@code lights[order[i]]}). As {@link #captureRuns}
	 * for each, but with the per-tag work on the helper threads: checking the
	 * runs are on the GPU, then counting, then writing every tag's data and
	 * run records. What can't be shared (placing new runs in the glyph pool,
	 * setting up batches) happens on this thread in between.
	 */
	/** Where a list's tags' runs come from (see CrowdTags#draw). */
	public interface RunSource {
		/** The tag's runs if laid out already, else null (read-only: safe on any thread). */
		GlyphRuns.Run @Nullable [] kept(int k);

		/** The tag's runs, laid out now (render thread). */
		GlyphRuns.Run[] layOut(int k);
	}

	private boolean[] bulkReady = new boolean[0];

	private static int indexOfType(RenderType[] types, int len, RenderType target) {
		for (int i = 0; i < len; i++) {
			if (types[i] == target) {
				return i;
			}
		}
		return -1;
	}

	public void captureMany(int count, GlyphRuns.Run[][] runs, int[] order, float[] poses, int[] lights, RunSource source) {
		List<Batch> group = current;
		if (!ENABLED || group == null || GpuBatches.disabled() || count == 0) {
			return;
		}
		try {
			// Small flat array of render types (typically 2-3: glyph pages + background) for fast == scans on helpers.
			int knownTypes = BULK_TYPES.size();
			RenderType[] typeList = new RenderType[Math.max(4, knownTypes + 4)];
			Batch[] batchArr = new Batch[typeList.length];
			int typeCount = 0;
			for (RenderType type : BULK_TYPES.keySet()) {
				typeList[typeCount] = type;
				batchArr[typeCount] = batchFor(group, type);
				typeCount++;
			}
			if (bulkReady.length < count) {
				bulkReady = new boolean[Math.max(count, bulkReady.length * 2)];
			}
			boolean[] ready = bulkReady;
			int parts = count < BULK_PARALLEL_MIN ? 1 : com.arcticlauncher.polarium.Workers.PARTS;
			int initialTypes = typeCount;
			RenderType[] initialTypeList = typeList;
			int gen = poolGeneration;
			// 1. Each tag's kept runs, whether everything is in place already, and counts per part.
			int[][] perBatch = new int[parts][initialTypes];
			int[] tagsIn = new int[parts];
			int[][] longest = new int[parts][initialTypes];
			runParts(parts, count, (from, to) -> {
				int part = partOf(from, count, parts);
				int[] pb = perBatch[part];
				int[] lg = longest[part];
				int tIn = 0;
				for (int i = from; i < to; i++) {
					GlyphRuns.Run[] r = runs[i];
					if (r == null) {
						r = source.kept(i);
						runs[i] = r;
					}
					boolean ok = r != null;
					if (ok) {
						for (GlyphRuns.Run run : r) {
							if (run.poolGeneration != gen || run.poolStart < 0 || indexOfType(initialTypeList, initialTypes, run.type()) < 0) {
								ok = false;
								break;
							}
						}
					}
					ready[i] = ok;
					if (ok) {
						tIn++;
						for (GlyphRuns.Run run : r) {
							int b = indexOfType(initialTypeList, initialTypes, run.type());
							pb[b]++;
							int vc = run.vertexCount();
							if (vc > lg[b]) {
								lg[b] = vc;
							}
						}
					}
				}
				tagsIn[part] = tIn;
			});
			// 2. The rest, here: lay out new texts, place their runs, set up their batches.
			boolean more = false;
			for (int i = 0; i < count; i++) {
				if (ready[i]) {
					continue;
				}
				if (runs[i] == null) {
					runs[i] = source.layOut(i);
				}
				boolean ok = true;
				for (GlyphRuns.Run run : runs[i]) {
					if (shaderFor(run.type()) == null || !place(run)) {
						ok = false;
						break;
					}
				}
				if (!ok) {
					continue;
				}
				for (GlyphRuns.Run run : runs[i]) {
					RenderType rt = run.type();
					if (indexOfType(typeList, typeCount, rt) < 0) {
						BULK_TYPES.put(rt, Boolean.TRUE);
						if (typeCount == typeList.length) {
							typeList = Arrays.copyOf(typeList, typeList.length * 2);
							batchArr = Arrays.copyOf(batchArr, batchArr.length * 2);
						}
						typeList[typeCount] = rt;
						batchArr[typeCount] = batchFor(group, rt);
						typeCount++;
					}
				}
				ready[i] = true;
				more = true;
			}
			int types = typeCount;
			if (types == 0) {
				return;
			}
			RenderType[] finalTypes = typeList;
			int[][] perBatchFinal = perBatch;
			int[][] longestFinal = longest;
			if (more) {
				java.util.Arrays.fill(tagsIn, 0);
				int[][] counted = new int[parts][types];
				int[][] longestCounted = new int[parts][types];
				runParts(parts, count, (from, to) -> {
					int part = partOf(from, count, parts);
					int[] pb = counted[part];
					int[] lg = longestCounted[part];
					int tIn = 0;
					for (int i = from; i < to; i++) {
						if (!ready[i]) {
							continue;
						}
						tIn++;
						for (GlyphRuns.Run run : runs[i]) {
							int b = indexOfType(finalTypes, types, run.type());
							pb[b]++;
							int vc = run.vertexCount();
							if (vc > lg[b]) {
								lg[b] = vc;
							}
						}
					}
					tagsIn[part] = tIn;
				});
				perBatchFinal = counted;
				longestFinal = longestCounted;
			}
			int firstTag = tags.texels() / TEXELS_PER_TAG;
			int totalTags = 0;
			int[] tagAt = new int[parts];
			for (int p = 0; p < parts; p++) {
				tagAt[p] = firstTag + totalTags;
				totalTags += tagsIn[p];
			}
			tags.reserve(totalTags * TEXELS_PER_TAG);
			int[][] itemAt = new int[parts][types];
			int[][] batchItems = new int[types][];
			for (int b = 0; b < types; b++) {
				Batch batch = batchArr[b];
				int at = batch.count;
				for (int p = 0; p < parts; p++) {
					itemAt[p][b] = at;
					at += perBatchFinal[p][b];
					batch.maxVertices = Math.max(batch.maxVertices, longestFinal[p][b]);
				}
				if (at * 3 > batch.items.length) {
					batch.items = Arrays.copyOf(batch.items, Math.max(batch.items.length * 2, at * 3));
				}
				batch.count = at;
				batchItems[b] = batch.items;
			}
			group.removeIf(batch -> batch.count == 0);
			float[] tagData = tags.array();
			runParts(parts, count, (from, to) -> {
				int part = partOf(from, count, parts);
				int tag = tagAt[part];
				int[] next = itemAt[part];
				for (int i = from; i < to; i++) {
					if (!ready[i]) {
						continue;
					}
					int o = tag * TEXELS_PER_TAG * 4;
					int ord = order[i];
					int pose = ord * 16;
					tagData[o] = poses[pose];
					tagData[o + 1] = poses[pose + 4];
					tagData[o + 2] = poses[pose + 8];
					tagData[o + 3] = poses[pose + 12];
					tagData[o + 4] = poses[pose + 1];
					tagData[o + 5] = poses[pose + 5];
					tagData[o + 6] = poses[pose + 9];
					tagData[o + 7] = poses[pose + 13];
					tagData[o + 8] = poses[pose + 2];
					tagData[o + 9] = poses[pose + 6];
					tagData[o + 10] = poses[pose + 10];
					tagData[o + 11] = poses[pose + 14];
					int light = lights[ord];
					tagData[o + 12] = light & 0xFFFF;
					tagData[o + 13] = (light >>> 16) & 0xFFFF;
					tagData[o + 14] = 0;
					tagData[o + 15] = 0;
					for (GlyphRuns.Run run : runs[i]) {
						int b = indexOfType(finalTypes, types, run.type());
						int[] items = batchItems[b];
						int at = next[b]++ * 3;
						items[at] = run.poolStart;
						items[at + 1] = run.vertexCount();
						items[at + 2] = tag;
					}
					tag++;
				}
			});
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't take a crowd's name tags onto the GPU", e);
		}
	}

	/** Render types crowds' tags have used (a few: the font's glyph pages, the background). */
	private static final Map<RenderType, Boolean> BULK_TYPES = new IdentityHashMap<>();

	/** Below this many tags the helper threads aren't worth waking. */
	private static final int BULK_PARALLEL_MIN = 256;

	private interface Range {
		void run(int from, int to);
	}

	/** {@code [0, count)} in {@code parts} even parts, on the helper threads (one part: here). */
	private static void runParts(int parts, int count, Range range) {
		if (parts == 1) {
			range.run(0, count);
			return;
		}
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = count * p / parts;
			int to = count * (p + 1) / parts;
			jobs.add(() -> range.run(from, to));
		}
		com.arcticlauncher.polarium.Workers.runAll(jobs);
	}

	/** Which part {@code from} starts (the inverse of runParts' split). */
	private static int partOf(int from, int count, int parts) {
		for (int p = 0; p < parts; p++) {
			if (count * p / parts == from) {
				return p;
			}
		}
		throw new IllegalStateException("not a part start: " + from);
	}

	/** Whether every run is in the glyph pool and has a batch already (read-only: safe on any thread). */
	private static boolean placedAndKnown(GlyphRuns.Run[] runs, Map<RenderType, Integer> typeIndex) {
		for (GlyphRuns.Run run : runs) {
			if (run.poolGeneration != poolGeneration || run.poolStart < 0 || !typeIndex.containsKey(run.type())) {
				return false;
			}
		}
		return true;
	}

	private static boolean place(GlyphRuns.Run run) {
		if (run.poolGeneration == poolGeneration && run.poolStart >= 0) {
			return true;
		}
		int count = run.vertexCount();
		if (pool == null || poolUsed + count > poolCapacity) {
			poolFull = true;
			return false;
		}
		int at = (poolUsed - pendingFrom) * GLYPH_FLOATS;
		if (at + count * GLYPH_FLOATS > pending.length) {
			pending = Arrays.copyOf(pending, Math.max(pending.length * 2, at + count * GLYPH_FLOATS));
		}
		run.writeGlyphs(pending, at);
		run.poolStart = poolUsed;
		run.poolGeneration = poolGeneration;
		poolUsed += count;
		placedSinceReport += count;
		return true;
	}

	/**
	 * The vertex shader of this type's twin, if Polarium draws it and the twin is compiled
	 * (until then the game draws the tag; never waits on the compile).
	 */
	private static @Nullable Identifier shaderFor(RenderType type) {
		return shaderFor(type, false);
	}

	private static @Nullable Identifier shaderFor(RenderType type, boolean seeThrough) {
		Identifier shader = twinShader(type);
		if (shader == null) {
			return null;
		}
		//#if MC >= 26.4
		return InstancedPipelines.readyWithOit(type, shader, seeThrough, LAYOUT, SLOT_FORMAT, ITEM_FORMAT) ? shader : null;
		//#else
		return InstancedPipelines.ready(InstancedPipelines.pipeline(type), shader, LAYOUT, SLOT_FORMAT, ITEM_FORMAT) ? shader : null;
		//#endif
	}

	/** The vertex shader of this type's twin, if Polarium draws text of this type. */
	private static @Nullable Identifier twinShader(RenderType type) {
		RenderPipeline pipeline = InstancedPipelines.pipeline(type);
		if (pipeline.getPrimitiveTopology() != PrimitiveTopology.QUADS) {
			return null;
		}
		if (GAME_TEXT.equals(InstancedPipelines.vertexShader(pipeline))) {
			return TEXT_SHADER;
		}
		if (GAME_BACKGROUND.equals(InstancedPipelines.vertexShader(pipeline))) {
			return BACKGROUND_SHADER;
		}
		return null;
	}

	private Batch batchFor(List<Batch> group, RenderType type) {
		return batchFor(group, type, false);
	}

	private Batch batchFor(List<Batch> group, RenderType type, boolean seeThrough) {
		for (Batch batch : group) {
			if (batch.type == type) {
				return batch;
			}
		}
		Batch batch = spare.isEmpty() ? new Batch() : spare.removeLast();
		batch.type = type;
		batch.prepared = prepared.computeIfAbsent(type, RenderType::prepare);
		//#if MC >= 26.4
		batch.pipeline = InstancedPipelines.twin(InstancedPipelines.pipeline(batch.prepared), twinShader(type), seeThrough, LAYOUT, SLOT_FORMAT, ITEM_FORMAT);
		//#else
		batch.pipeline = InstancedPipelines.twin(InstancedPipelines.pipeline(batch.prepared), twinShader(type), LAYOUT, SLOT_FORMAT, ITEM_FORMAT);
		//#endif
		//#if MC >= 26.3 && MC < 26.4
		if (batch.prepared.oitPipelineSet() != null) {
			InstancedPipelines.alsoNeedsOit(InstancedPipelines.pipeline(batch.prepared), twinShader(type), batch.prepared.oitPipelineSet(), LAYOUT, SLOT_FORMAT, ITEM_FORMAT);
		}
		//#endif
		batch.count = 0;
		batch.maxVertices = 0;
		group.add(batch);
		return batch;
	}

	private static void add(Batch batch, GlyphRuns.Run run, int tag) {
		int at = batch.count * 3;
		if (at + 3 > batch.items.length) {
			batch.items = Arrays.copyOf(batch.items, batch.items.length * 2);
		}
		batch.items[at] = run.poolStart;
		batch.items[at + 1] = run.vertexCount();
		batch.items[at + 2] = tag;
		batch.count++;
		batch.maxVertices = Math.max(batch.maxVertices, run.vertexCount());
	}

	//#if MC >= 26.3
	/** 26.3: into the game's open pass (the group's transparency stage, if any, is the game's to apply). */
	@Override
	public void executeGroup(int groupIndex, RenderPass pass, net.minecraft.client.renderer.oit.@Nullable OitStage stage) {
		// Any pass, the game's or a mod's own layout: the tags draw with twins compiled for its subpass (see PassGuard).
		this.pass = pass;
		this.stage = stage;
		try {
			executeGroup(groupIndex);
		} finally {
			this.pass = null;
			this.stage = null;
		}
	}

	private @Nullable RenderPass pass;
	private net.minecraft.client.renderer.oit.@Nullable OitStage stage;
	//#endif

	@Override
	public void executeGroup(int groupIndex) {
		if (groupIndex < 0 || groupIndex >= groups.size() || groups.get(groupIndex).isEmpty()) {
			return;
		}
		try {
			//#if MC < 26.3
			prepareDraws();
			//#endif
			if (!uploaded) {
				return;
			}
			draw(groups.get(groupIndex));
		} catch (RuntimeException e) {
			GpuBatches.disable("drawing name tags on the GPU failed", e);
		}
	}

	@Override
	public void prepareDraws() {
		if (!uploaded && !groups.stream().allMatch(List::isEmpty) && !GpuBatches.disabledNow()) {
			upload();
			uploaded = true;
		}
	}

	private void upload() {
		GpuDevice device = RenderSystem.getDevice();
		flushPool(device);
		long itemBytes = 0;
		int maxVertices = 0;
		for (List<Batch> group : groups) {
			for (Batch batch : group) {
				batch.offset = itemBytes;
				itemBytes += (long) batch.count * ITEM_BYTES;
				maxVertices = Math.max(maxVertices, batch.maxVertices);
			}
		}
		if (itemBytes == 0) {
			return;
		}
		ensureSlots(device, maxVertices);
		int acquired = fences.acquire();
		int slot = acquired >= 0 ? acquired : ~acquired;
		if (acquired < 0) {
			itemBuffers[slot] = GpuBatches.closed(itemBuffers[slot]);
			tagBuffers[slot] = GpuBatches.closed(tagBuffers[slot]);
		}
		activeSlot = slot;
		itemBuffers[slot] = ensure(device, itemBuffers[slot], itemBytes,
				GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE, "Polarium name tag runs");
		long tagBytes = (long) tags.texels() * 16;
		tagBuffers[slot] = ensure(device, tagBuffers[slot], tagBytes,
				GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE, "Polarium name tags");
		try (GpuBufferSlice.MappedView view = itemBuffers[slot].slice(0, itemBytes).map(false, true)) {
			java.nio.IntBuffer out = view.data().order(ByteOrder.nativeOrder()).asIntBuffer();
			for (List<Batch> group : groups) {
				for (Batch batch : group) {
					out.put(batch.items, 0, batch.count * 3);
				}
			}
		}
		try (GpuBufferSlice.MappedView view = tagBuffers[slot].slice(0, tagBytes).map(false, true)) {
			tags.writeTo(view.data().order(ByteOrder.nativeOrder()));
		}
	}

	/** Upload what was placed since the last flush: one contiguous stretch at the end of the pool. */
	private static void flushPool(GpuDevice device) {
		int newVertices = poolUsed - pendingFrom;
		if (newVertices > 0 && pool != null) {
			int floats = newVertices * GLYPH_FLOATS;
			ByteBuffer data = MemoryUtil.memAlloc(floats * 4).order(ByteOrder.nativeOrder());
			try {
				data.asFloatBuffer().put(pending, 0, floats);
				device.createCommandEncoder().writeToBuffer(pool.slice((long) pendingFrom * GLYPH_FLOATS * 4, (long) floats * 4), data);
			} finally {
				MemoryUtil.memFree(data);
			}
		}
		pendingFrom = poolUsed;
	}

	/** The slot buffer covers the longest run. */
	private static void ensureSlots(GpuDevice device, int vertices) {
		if (slots != null && !slots.isClosed() && slotCount >= vertices) {
			return;
		}
		if (slots != null) {
			slots.close();
		}
		int count = Math.max(1024, Integer.highestOneBit(Math.max(1, vertices - 1)) << 1);
		ByteBuffer data = MemoryUtil.memAlloc(count * 4).order(ByteOrder.nativeOrder());
		try {
			for (int i = 0; i < count; i++) {
				data.putInt(i);
			}
			data.flip();
			slots = device.createBuffer(() -> "Polarium name tag slots", GpuBuffer.USAGE_VERTEX, data);
			slotsSlice = slots.slice();
			slotCount = count;
		} finally {
			MemoryUtil.memFree(data);
		}
	}

	/** A pool of {@code vertices}; runs placed before (in another pool) place themselves again. */
	private static void newPool(int vertices) {
		if (pool != null) {
			pool.close();
		}
		pool = RenderSystem.getDevice().createBuffer(() -> "Polarium name tag glyphs",
				GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST, (long) vertices * GLYPH_FLOATS * 4);
		poolCapacity = vertices;
		poolUsed = 0;
		pendingFrom = 0;
		poolGeneration++;
	}

	private static GpuBuffer ensure(GpuDevice device, @Nullable GpuBuffer buffer, long size, int usage, String label) {
		if (buffer != null && !buffer.isClosed() && buffer.size() >= size) {
			return buffer;
		}
		if (buffer != null) {
			buffer.close();
		}
		return device.createBuffer(() -> label, usage, Math.max(size + size / 2, 64 * 1024));
	}

	//#if MC >= 26.3
	private final Drawer drawer = new Drawer();

	/** One group's tag batches into the game's pass (see {@link PassGuard#drawGroup}); reused. */
	private final class Drawer implements PassGuard.Target<Batch, com.mojang.blaze3d.pipeline.CompiledRenderPipeline> {
		@Nullable RenderPass pass;
		net.minecraft.client.renderer.oit.@Nullable OitStage stage;
		@Nullable GpuBuffer items;
		@Nullable GpuBuffer tagData;
		RenderSystem.@Nullable AutoStorageIndexBuffer indices;
		//#if MC >= 26.4
		com.mojang.renderpearl.api.pipeline.RenderPassLayout.@Nullable Subpass active;
		//#endif

		@Override
		public boolean empty(Batch batch) {
			return batch.count == 0;
		}

		@Override
		public @Nullable CompiledRenderPipeline compiled(Batch batch) {
			//#if MC >= 26.4
			// Its own (async) compile in the subpass it was made for (COLOR_ONLY for see-through tags);
			// in any other (COLOR_DEPTH in the hand / GUI pass, a mod's own layout) compiled for it on
			// first use, like the game's own pipeline there.
			return InstancedPipelines.compiledFor(batch.pipeline, stage, active);
			//#else
			// Never RenderSystem.getCompiledPipeline: it can wait on a stalled compile forever (crash 596).
			PreparedRenderType type = batch.prepared;
			RenderPipeline stagePipe = stage != null && type.oitPipelineSet() != null
					? InstancedPipelines.twin(type.oitPipelineSet().getPipeline(stage), twinShader(batch.type), LAYOUT, SLOT_FORMAT, ITEM_FORMAT)
					: batch.pipeline;
			return InstancedPipelines.compiled(stagePipe);
			//#endif
		}

		@Override
		public boolean fits(Batch batch, com.mojang.blaze3d.pipeline.CompiledRenderPipeline compiled) {
			//#if MC >= 26.4
			return InstancedPipelines.fits(compiled, active);
			//#else
			return true;
			//#endif
		}

		@Override
		public void unfit(Batch batch) {
			//#if MC >= 26.4
			InstancedPipelines.unfit(batch.pipeline, stage, active);
			//#endif
		}

		@Override
		public void open(Batch batch) {
		}

		@Override
		public void draw(Batch batch, com.mojang.blaze3d.pipeline.CompiledRenderPipeline compiled) {
			PreparedRenderType type = batch.prepared;
			int indexCount = (batch.maxVertices + 3) / 4 * 6;
			pass.setPipeline(compiled);
			//#if MC < 26.4
			if (type.scissorState().enabled()) {
				pass.enableScissor(type.scissorState().x(), type.scissorState().y(), type.scissorState().width(), type.scissorState().height());
			}
			//#endif
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", type.dynamicTransforms());
			pass.setUniform("PolariumInstances", tagData);
			pass.setUniform("PolariumGlyphs", pool);
			pass.setVertexBuffer(0, slotsSlice);
			pass.setVertexBuffer(1, items.slice(batch.offset, (long) batch.count * ITEM_BYTES));
			for (PreparedRenderType.Texture texture : type.textures()) {
				pass.setUniform(texture.name(), texture.textureView(), texture.sampler());
			}
			pass.setIndexBuffer(indices.getBuffer(indexCount), indices.type());
			pass.drawIndexed(indexCount, batch.count, 0, 0, 0);
		}

		@Override
		public void close() {
		}
	}
	//#endif

	private void draw(List<Batch> batches) {
		int slot = activeSlot;
		if (slot < 0) {
			return;
		}
		GpuBuffer items = itemBuffers[slot];
		GpuBuffer tagData = tagBuffers[slot];
		if (items == null || tagData == null || pool == null || slots == null || slotsSlice == null) {
			return;
		}
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		//#if MC >= 26.3
		RenderPass pass = java.util.Objects.requireNonNull(this.pass, "no render pass");
		drawer.pass = pass;
		drawer.stage = stage;
		drawer.items = items;
		drawer.tagData = tagData;
		drawer.indices = indices;
		try {
			//#if MC >= 26.4
			drawer.active = pass.activeSubpass();
			InstancedPipelines.checkCache();
			InstancedPipelines.noteSubpass(drawer.active);
			//#endif
			PassGuard.drawGroup(batches, drawer);
		} finally {
			//#if MC >= 26.4
			drawer.active = null;
			//#endif
			drawer.pass = null;
			drawer.stage = null;
			drawer.items = null;
			drawer.tagData = null;
			drawer.indices = null;
		}
		//#else
		RenderPass pass = null;
		net.minecraft.client.renderer.rendertype.OutputTarget passTarget = null;
		com.mojang.blaze3d.systems.ScissorState passScissor = null;
		try {
			for (Batch batch : batches) {
				if (batch.count == 0) {
					continue;
				}
				// Never let setPipeline compile a twin the device dropped (see GpuBatches.drawAll); readiness gates capture.
				if (!InstancedPipelines.drawable(batch.pipeline)) {
					GpuBatches.noteSkipped("text");
					continue;
				}
				PreparedRenderType type = batch.prepared;
				if (pass == null || type.outputTarget() != passTarget || !GpuBatches.sameScissor(type.scissorState(), passScissor)) {
					if (pass != null) {
						pass.close();
					}
					RenderTarget target = type.outputTarget().getRenderTarget();
					GpuTextureView color = RenderSystem.outputColorTextureOverride != null
							? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
					GpuTextureView depth = target.useDepth
							? (RenderSystem.outputDepthTextureOverride != null ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView())
							: null;
					pass = RenderSystem.getDevice().createCommandEncoder()
							.createRenderPass(() -> "Polarium name tags", color, Optional.empty(), depth, OptionalDouble.empty());
					if (type.scissorState().enabled()) {
						pass.enableScissor(type.scissorState().x(), type.scissorState().y(), type.scissorState().width(), type.scissorState().height());
					}
					RenderSystem.bindDefaultUniforms(pass);
					pass.setUniform("PolariumInstances", tagData);
					pass.setUniform("PolariumGlyphs", pool);
					pass.setVertexBuffer(0, slotsSlice);
					passTarget = type.outputTarget();
					passScissor = type.scissorState();
				}
				int indexCount = (batch.maxVertices + 3) / 4 * 6;
				pass.setPipeline(batch.pipeline);
				pass.setUniform("DynamicTransforms", type.dynamicTransforms());
				pass.setVertexBuffer(1, items.slice(batch.offset, (long) batch.count * ITEM_BYTES));
				for (PreparedRenderType.Texture texture : type.textures()) {
					pass.bindTexture(texture.name(), texture.textureView(), texture.sampler());
				}
				pass.setIndexBuffer(indices.getBuffer(indexCount), indices.type());
				pass.drawIndexed(indexCount, batch.count, 0, 0, 0);
			}
		} finally {
			if (pass != null) {
				pass.close();
			}
		}
		//#endif
	}

	@Override
	public void endFrame() {
		int draws = 0;
		for (List<Batch> group : groups) {
			draws += group.size();
			spare.addAll(group);
		}
		long now = System.nanoTime();
		if (com.arcticlauncher.polarium.Timeline.REPORTS && tags.texels() > 0 && now - lastReport > 10_000_000_000L) {
			lastReport = now;
			org.slf4j.LoggerFactory.getLogger("Polarium").info(
					"Polarium: {} name tags in {} GPU draws this frame ({} glyph vertices kept, {} placed in the last 10 s)",
					tags.texels() / TEXELS_PER_TAG, draws, poolUsed, placedSinceReport);
			placedSinceReport = 0;
		}
		if (pool == null) {
			newPool(FIRST_POOL_VERTICES);
		} else if (poolFull) {
			// Grow while there's room; past that, start over (tags upload again as they're drawn).
			newPool(Math.min(poolCapacity * 2, MAX_POOL_VERTICES));
		}
		poolFull = false;
		groups.clear();
		prepared.clear();
		tags.clear();
		current = null;
		if (uploaded && activeSlot >= 0) {
			fences.mark(activeSlot);
		}
		activeSlot = -1;
		uploaded = false;
		frame++;
		if (com.arcticlauncher.polarium.ShaderPacks.paused()) {
			// Nothing is drawn from them while a shader pack is on; made again when it's off.
			for (int slot = 0; slot < MAX_SLOTS; slot++) {
				itemBuffers[slot] = GpuBatches.closed(itemBuffers[slot]);
				tagBuffers[slot] = GpuBatches.closed(tagBuffers[slot]);
			}
		}
	}
}
//#endif
