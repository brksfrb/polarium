//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Collections;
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
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Direct GPU-instanced fast path for {@link PrimedTnt} with zero render cap:
 * every visible primed TNT is drawn in a single {@code glDrawElementsInstanced}
 * call via {@link GpuBlocks}/{@link GpuBatches}, bypassing per-TNT
 * {@code TntRenderState}, {@code BlockModelResolver}, Fabric Renderer API
 * mesh submission, {@code PoseStack} copies, and {@code SubmitNodeCollection}.
 *
 * <p>Primed TNT with custom names (e.g. TNT Timer), glowing outlines, or
 * non-TNT block states fall back cleanly to vanilla {@code TntRenderer}.
 */
public final class GpuTnt {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final boolean ON = !"false".equals(System.getProperty("polarium.gpuTnt"));
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final BlockState TNT_STATE = Blocks.TNT.defaultBlockState();
	private static final RenderType RENDER_TYPE = RenderTypes.entitySolid(TextureAtlas.LOCATION_BLOCKS);
	private static final int FLASH_OVERLAY = OverlayTexture.pack(OverlayTexture.u(1.0f), 10);
	private static final int NO_OVERLAY = OverlayTexture.NO_OVERLAY;
	private static final PoseStack IDENTITY_POSE = new PoseStack();
	private static final int[] EMPTY_TINTS = new int[0];

	/** Sentinel list passed in one dummy BlockModel submit so BlockModelFeatureRenderer flushes our batch. */
	public static final List<BlockStateModelPart> SENTINEL_PARTS = Collections.unmodifiableList(new ArrayList<>(0));

	private static @Nullable BlockStateModel cachedModel;
	private static @Nullable ItemMesh cachedMesh;
	private static boolean loggedReady;
	private static boolean active;

	private static double camX;
	private static double camY;
	private static double camZ;
	private static float framePartialTicks;
	private static @Nullable EntityRenderDispatcher frameDispatcher;

	// Flat primitive arrays for zero-allocation per-TNT collection.
	private static float[] posX = new float[256];
	private static float[] posY = new float[256];
	private static float[] posZ = new float[256];
	private static float[] scales = new float[256];
	private static int[] lights = new int[256];
	private static int[] overlays = new int[256];
	private static int count;

	private GpuTnt() {}

	/** Called at the start of LevelExtractor.extractVisibleEntities (render thread). */
	public static void beginFrame(double cx, double cy, double cz, float partialTicks, EntityRenderDispatcher dispatcher) {
		camX = cx;
		camY = cy;
		camZ = cz;
		framePartialTicks = partialTicks;
		frameDispatcher = dispatcher;
		count = 0;
		active = ON && !GpuBatches.disabled() && !GpuBatches.modelMod() && ensureReady();
	}

	/**
	 * Attempts to take a visible {@link PrimedTnt} onto the direct GPU instancing
	 * path. Returns {@code true} if taken (caller skips vanilla extract & submit).
	 */
	public static boolean tryCollect(PrimedTnt tnt) {
		if (!active || frameDispatcher == null) {
			return false;
		}
		if (tnt.getBlockState() != TNT_STATE || tnt.isCurrentlyGlowing()
				|| (tnt.hasCustomName() && tnt.isCustomNameVisible())) {
			return false;
		}
		GpuEntityCulling.markVisible(tnt);
		float partialTicks = framePartialTicks;
		float fuse = (float) tnt.getFuse() - partialTicks + 1.0f;
		float s = 1.0f;
		if (fuse < 10.0f) {
			float f = 1.0f - fuse / 10.0f;
			f = Math.clamp(f, 0.0f, 1.0f);
			f *= f;
			f *= f;
			s = 1.0f + f * 0.3f;
		}
		float ex = (float) (Mth.lerp(partialTicks, tnt.xo, tnt.getX()) - camX);
		float ey = (float) (Mth.lerp(partialTicks, tnt.yo, tnt.getY()) - camY);
		float ez = (float) (Mth.lerp(partialTicks, tnt.zo, tnt.getZ()) - camZ);
		float tx = ex - 0.5f * s;
		float ty = ey + 0.5f - 0.5f * s;
		float tz = ez - 0.5f * s;
		int overlay = ((int) fuse / 5 % 2 == 0) ? FLASH_OVERLAY : NO_OVERLAY;
		int light = frameDispatcher.getPackedLightCoords(tnt, partialTicks);
		synchronized (GpuTnt.class) {
			int i = count;
			if (i == posX.length) {
				int next = i << 1;
				posX = java.util.Arrays.copyOf(posX, next);
				posY = java.util.Arrays.copyOf(posY, next);
				posZ = java.util.Arrays.copyOf(posZ, next);
				scales = java.util.Arrays.copyOf(scales, next);
				lights = java.util.Arrays.copyOf(lights, next);
				overlays = java.util.Arrays.copyOf(overlays, next);
			}
			posX[i] = tx;
			posY[i] = ty;
			posZ[i] = tz;
			scales[i] = s;
			lights[i] = light;
			overlays[i] = overlay;
			count = i + 1;
		}
		return true;
	}

	/** Submits one sentinel block model so BlockModelFeatureRenderer flushes all collected TNT in one GPU batch. */
	public static void submitSentinel(SubmitNodeCollector output) {
		if (count > 0 && cachedMesh != null && !GpuBatches.disabled()) {
			output.submitBlockModel(IDENTITY_POSE, RENDER_TYPE, SENTINEL_PARTS, EMPTY_TINTS, 0, 0, 0);
		}
	}

	/** Writes all collected TNT instances straight into GpuBlocks' batch buffer (one instanced draw call). */
	public static void flush(GpuBlocks blocks) {
		int n = count;
		count = 0;
		ItemMesh mesh = cachedMesh;
		if (n == 0 || mesh == null || !blocks.batches().preparing()) {
			return;
		}
		try {
			GpuBatches batches = blocks.batches();
			for (int i = 0; i < n; i++) {
				InstanceData out = batches.add(RENDER_TYPE, mesh);
				int ov = overlays[i];
				int lt = lights[i];
				float s = scales[i];
				out.put(ov & 0xFFFF, (ov >>> 16) & 0xFFFF, lt & 0xFFFF, (lt >>> 16) & 0xFFFF);
				out.put(s, 0.0f, 0.0f, posX[i]);
				out.put(0.0f, s, 0.0f, posY[i]);
				out.put(0.0f, 0.0f, s, posZ[i]);
				for (int layer = 0; layer < ItemMesh.TINT_SLOTS; layer++) {
					out.put(1.0f, 1.0f, 1.0f, 1.0f);
				}
			}
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't draw primed TNT on the GPU", e);
		}
	}

	private static boolean ensureReady() {
		var pipeline = InstancedPipelines.pipeline(RENDER_TYPE);
		if (!InstancedPipelines.ready(pipeline, ItemMesh.ENTITY_SHADER)) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.getModelManager() == null) {
			return false;
		}
		BlockStateModel model = mc.getModelManager().getBlockStateModelSet().get(TNT_STATE);
		if (model == null) {
			return false;
		}
		if (model != cachedModel || cachedMesh == null) {
			if (cachedMesh != null) {
				cachedMesh.close();
				cachedMesh = null;
			}
			cachedModel = model;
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
				return false;
			}
			cachedMesh = ItemMesh.buildAs(quads.toArray(new BakedQuad[0]), RENDER_TYPE, ItemMesh.ENTITY_SHADER);
			if (cachedMesh != null && !loggedReady) {
				loggedReady = true;
				LOG.info("Polarium: primed TNT drawn directly on the GPU ({} quads, zero cap)", cachedMesh.vertexCount / 4);
			}
		}
		return cachedMesh != null;
	}
}
//#endif
