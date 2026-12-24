//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Direct GPU-instanced fast path for {@link FallingBlockEntity} (sand, gravel,
 * concrete powder, anvils, dragon eggs, etc.) with zero render cap.
 *
 * <p>Every visible falling block of the same {@link BlockState} is drawn in a
 * single {@code glDrawElementsInstanced} call via {@link GpuBlocks}/{@link GpuBatches},
 * bypassing per-entity {@code FallingBlockRenderState}, {@code MovingBlockRenderState},
 * {@code PoseStack} copies, and CPU quad tessellation.
 *
 * <p>Translucent, biome-tinted, glowing, custom-named, or non-MODEL falling blocks
 * fall back cleanly to vanilla {@code FallingBlockRenderer}.
 * Disable with {@code -Dpolarium.gpuFallingBlocks=false}.
 */
public final class GpuFallingBlocks {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final boolean ON = !"false".equals(System.getProperty("polarium.gpuFallingBlocks"));
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final RenderType RENDER_TYPE = RenderTypes.entityCutoutCull(TextureAtlas.LOCATION_BLOCKS);
	private static final int NO_OVERLAY = OverlayTexture.NO_OVERLAY;
	private static final PoseStack IDENTITY_POSE = new PoseStack();
	private static final int[] EMPTY_TINTS = new int[0];

	/** Sentinel list passed in one dummy BlockModel submit so BlockModelFeatureRenderer flushes our batch. */
	public static final List<BlockStateModelPart> SENTINEL_PARTS = Collections.unmodifiableList(new ArrayList<>(0));

	private static final class Entry {
		final int id;
		final boolean supported;
		@Nullable BakedQuad[] pendingQuads;
		@Nullable ItemMesh mesh;
		int frameCount;
		int outPos;
		@Nullable float[] outArr;

		Entry(int id, boolean supported, @Nullable BakedQuad[] pendingQuads) {
			this.id = id;
			this.supported = supported;
			this.pendingQuads = pendingQuads;
		}
	}

	private static final IdentityHashMap<BlockState, Entry> ENTRIES = new IdentityHashMap<>();
	private static Entry[] entryById = new Entry[32];
	private static int entryCount;
	private static @Nullable BlockStateModelSet cachedModelSet;
	private static boolean loggedReady;
	private static boolean active;

	private static double camX;
	private static double camY;
	private static double camZ;
	private static float framePartialTicks;
	private static @Nullable EntityRenderDispatcher frameDispatcher;

	// Flat primitive arrays for zero-allocation per-falling-block collection.
	private static float[] posX = new float[256];
	private static float[] posY = new float[256];
	private static float[] posZ = new float[256];
	private static int[] lights = new int[256];
	private static int[] entryIds = new int[256];
	private static int count;

	private GpuFallingBlocks() {}

	/** Called at the start of LevelExtractor.extractVisibleEntities (render thread). */
	public static void beginFrame(double cx, double cy, double cz, float partialTicks, EntityRenderDispatcher dispatcher) {
		camX = cx;
		camY = cy;
		camZ = cz;
		framePartialTicks = partialTicks;
		frameDispatcher = dispatcher;
		count = 0;
		for (int i = 0; i < entryCount; i++) {
			entryById[i].frameCount = 0;
		}
		boolean ready = ON && !GpuBatches.disabled() && !GpuBatches.modelMod()
				&& InstancedPipelines.ready(InstancedPipelines.pipeline(RENDER_TYPE), ItemMesh.ENTITY_SHADER);
		if (ready) {
			Minecraft mc = Minecraft.getInstance();
			BlockStateModelSet modelSet = mc.getModelManager() != null ? mc.getModelManager().getBlockStateModelSet() : null;
			if (modelSet == null) {
				ready = false;
			} else if (modelSet != cachedModelSet) {
				closeMeshes();
				cachedModelSet = modelSet;
			}
		}
		active = ready;
	}

	/**
	 * Attempts to take a visible {@link FallingBlockEntity} onto the direct GPU
	 * instancing path. Returns {@code true} if taken (caller skips vanilla extract & submit).
	 */
	public static boolean tryCollect(FallingBlockEntity fb) {
		if (!active || frameDispatcher == null) {
			return false;
		}
		if (fb.isCurrentlyGlowing() || (fb.hasCustomName() && fb.isCustomNameVisible())) {
			return false;
		}
		BlockState state = fb.getBlockState();
		if (state.getRenderShape() != RenderShape.MODEL) {
			return false;
		}
		Entry entry;
		synchronized (GpuFallingBlocks.class) {
			entry = ENTRIES.get(state);
			if (entry == null) {
				entry = inspectState(state);
				ENTRIES.put(state, entry);
			}
		}
		if (!entry.supported) {
			return false;
		}
		GpuEntityCulling.markVisible(fb);
		float partialTicks = framePartialTicks;
		float tx = (float) (Mth.lerp(partialTicks, fb.xo, fb.getX()) - camX) - 0.5f;
		float ty = (float) (Mth.lerp(partialTicks, fb.yo, fb.getY()) - camY);
		float tz = (float) (Mth.lerp(partialTicks, fb.zo, fb.getZ()) - camZ) - 0.5f;
		int light = frameDispatcher.getPackedLightCoords(fb, partialTicks);
		synchronized (GpuFallingBlocks.class) {
			int i = count;
			if (i == posX.length) {
				int next = i << 1;
				posX = Arrays.copyOf(posX, next);
				posY = Arrays.copyOf(posY, next);
				posZ = Arrays.copyOf(posZ, next);
				lights = Arrays.copyOf(lights, next);
				entryIds = Arrays.copyOf(entryIds, next);
			}
			posX[i] = tx;
			posY[i] = ty;
			posZ[i] = tz;
			lights[i] = light;
			entryIds[i] = entry.id;
			entry.frameCount++;
			count = i + 1;
		}
		return true;
	}

	private static Entry inspectState(BlockState state) {
		BlockStateModelSet modelSet = cachedModelSet;
		if (modelSet == null) {
			return new Entry(-1, false, null);
		}
		BlockStateModel model = modelSet.get(state);
		if (model == null) {
			return new Entry(-1, false, null);
		}
		List<BlockStateModelPart> parts = new ArrayList<>(2);
		model.collectParts(RandomSource.create(42L), parts);
		List<BakedQuad> quads = new ArrayList<>(6);
		for (BlockStateModelPart part : parts) {
			for (Direction side : DIRECTIONS) {
				quads.addAll(part.getQuads(side));
			}
			quads.addAll(part.getQuads(null));
		}
		if (quads.isEmpty()) {
			return new Entry(-1, false, null);
		}
		for (BakedQuad q : quads) {
			BakedQuad.MaterialInfo info = q.materialInfo();
			if (info.isTinted() || (info.flags() & BakedQuad.FLAG_TRANSLUCENT) != 0) {
				return new Entry(-1, false, null);
			}
		}
		int id = entryCount;
		if (id == entryById.length) {
			entryById = Arrays.copyOf(entryById, id << 1);
		}
		Entry e = new Entry(id, true, quads.toArray(new BakedQuad[0]));
		entryById[id] = e;
		entryCount = id + 1;
		return e;
	}

	/** Submits one sentinel block model so BlockModelFeatureRenderer flushes all collected falling blocks. */
	public static void submitSentinel(SubmitNodeCollector output) {
		if (count > 0 && !GpuBatches.disabled()) {
			output.submitBlockModel(IDENTITY_POSE, RENDER_TYPE, SENTINEL_PARTS, EMPTY_TINTS, 0, 0, 0);
		}
	}

	/** Writes all collected falling blocks into GpuBlocks' batch buffers (1 draw call per unique BlockState). */
	public static void flush(GpuBlocks blocks) {
		int n = count;
		count = 0;
		if (n == 0 || !blocks.batches().preparing()) {
			return;
		}
		try {
			GpuBatches batches = blocks.batches();
			int floatsPer = (4 + ItemMesh.TINT_SLOTS) * 4;
			// Reserve instances in bulk: 1 batches.add call per unique BlockState.
			for (int id = 0; id < entryCount; id++) {
				Entry e = entryById[id];
				int fc = e.frameCount;
				if (fc == 0) {
					e.outArr = null;
					continue;
				}
				ItemMesh mesh = e.mesh;
				if (mesh == null && e.pendingQuads != null) {
					mesh = ItemMesh.buildAs(e.pendingQuads, RENDER_TYPE, ItemMesh.ENTITY_SHADER);
					e.mesh = mesh;
					e.pendingQuads = null;
					if (mesh != null && !loggedReady) {
						loggedReady = true;
						LOG.info("Polarium: falling blocks drawn directly on the GPU (zero cap, bulk instanced)");
					}
				}
				if (mesh == null) {
					e.outArr = null;
					continue;
				}
				InstanceData data = batches.add(RENDER_TYPE, mesh, null, fc);
				e.outPos = data.reserve(mesh.texelsPerInstance * fc) * 4;
				e.outArr = data.array();
			}
			int ov0 = NO_OVERLAY & 0xFFFF;
			int ov1 = (NO_OVERLAY >>> 16) & 0xFFFF;
			for (int i = 0; i < n; i++) {
				Entry e = entryById[entryIds[i]];
				float[] out = e.outArr;
				if (out == null) {
					continue;
				}
				int o = e.outPos;
				e.outPos = o + floatsPer;
				int lt = lights[i];
				out[o] = ov0;
				out[o + 1] = ov1;
				out[o + 2] = lt & 0xFFFF;
				out[o + 3] = (lt >>> 16) & 0xFFFF;
				out[o + 4] = 1.0f;
				out[o + 5] = 0.0f;
				out[o + 6] = 0.0f;
				out[o + 7] = posX[i];
				out[o + 8] = 0.0f;
				out[o + 9] = 1.0f;
				out[o + 10] = 0.0f;
				out[o + 11] = posY[i];
				out[o + 12] = 0.0f;
				out[o + 13] = 0.0f;
				out[o + 14] = 1.0f;
				out[o + 15] = posZ[i];
				for (int layer = 0; layer < ItemMesh.TINT_SLOTS; layer++) {
					int to = o + 16 + layer * 4;
					out[to] = 1.0f;
					out[to + 1] = 1.0f;
					out[to + 2] = 1.0f;
					out[to + 3] = 1.0f;
				}
			}
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't draw falling blocks on the GPU", e);
		}
	}

	private static void closeMeshes() {
		for (int i = 0; i < entryCount; i++) {
			ItemMesh mesh = entryById[i].mesh;
			if (mesh != null) {
				mesh.close();
			}
			entryById[i] = null;
		}
		entryCount = 0;
		ENTRIES.clear();
	}
}
//#endif
