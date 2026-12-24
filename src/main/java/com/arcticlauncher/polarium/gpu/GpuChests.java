//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.arcticlauncher.polarium.mixin.ChestRendererAccess;
import com.arcticlauncher.polarium.mixin.FrustumAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.List;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.renderer.MultiblockChestResources;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Retained direct GPU-instanced fast path for closed vanilla chests (single,
 * double, trapped, ender, christmas) across both Vanilla and Sodium.
 *
 * <p>Performs zero-alloc frustum culling, optional EntityCulling occlusion
 * checks (without AABB allocation), per-BlockEntity cached metadata and
 * staggered light refresh, precomputed closed-pose instance templates, and
 * 1-call-per-type bulk {@link GpuBatches} submission (1–3 GPU draw calls total).
 *
 * <p>Any chest that is opening/open, being mined (breakProgress != null), or
 * is a modded/copper subclass falls back seamlessly to vanilla {@code ChestRenderer}.
 * Disable with {@code -Dpolarium.gpuChests=false}.
 */
public final class GpuChests {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final boolean ON = !"false".equals(System.getProperty("polarium.gpuChests"));
	private static final double VIEW_DIST_SQ = 64.0 * 64.0;
	private static final ChestType[] CHEST_TYPES = {ChestType.SINGLE, ChestType.LEFT, ChestType.RIGHT};
	private static final Direction[] FACINGS = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
	private static final ChestRenderState.ChestMaterialType[] MATERIALS = {
		ChestRenderState.ChestMaterialType.REGULAR,
		ChestRenderState.ChestMaterialType.TRAPPED,
		ChestRenderState.ChestMaterialType.ENDER_CHEST,
		ChestRenderState.ChestMaterialType.CHRISTMAS
	};
	private static final PoseStack IDENTITY_POSE = new PoseStack();

	/** Sentinel state object on our one dummy Model submit so ModelFeatureRenderer flushes our batch. */
	public static final Float SENTINEL_STATE = Float.valueOf(Float.NaN);

	// Optional zero-dep EntityCulling Cullable bridge (2ns occlusion check, no AABB alloc).
	private static final @Nullable Class<?> CULLABLE_CLASS;
	private static final boolean CULLABLE_ON_BE;
	private static final @Nullable MethodHandle EC_IS_CULLED;
	private static final @Nullable MethodHandle EC_IS_FORCED_VISIBLE;
	private static final @Nullable MethodHandle EC_SET_OUT_OF_CAMERA;

	static {
		Class<?> cls = null;
		MethodHandle isCulled = null;
		MethodHandle isForced = null;
		MethodHandle setOoc = null;
		try {
			cls = Class.forName("dev.tr7zw.entityculling.access.Cullable");
			MethodHandles.Lookup lk = MethodHandles.publicLookup();
			isCulled = lk.findVirtual(cls, "isCulled", MethodType.methodType(boolean.class))
					.asType(MethodType.methodType(boolean.class, Object.class));
			isForced = lk.findVirtual(cls, "isForcedVisible", MethodType.methodType(boolean.class))
					.asType(MethodType.methodType(boolean.class, Object.class));
			setOoc = lk.findVirtual(cls, "setOutOfCamera", MethodType.methodType(void.class, boolean.class))
					.asType(MethodType.methodType(void.class, Object.class, boolean.class));
		} catch (Throwable ignored) {
			cls = null;
		}
		CULLABLE_CLASS = cls;
		CULLABLE_ON_BE = cls != null && cls.isAssignableFrom(BlockEntity.class);
		EC_IS_CULLED = isCulled;
		EC_IS_FORCED_VISIBLE = isForced;
		EC_SET_OUT_OF_CAMERA = setOoc;
	}

	private static @Nullable MultiblockChestResources<ChestModel> cachedModels;
	private static @Nullable SpriteGetter cachedSprites;
	private static @Nullable RenderType renderType;
	private static boolean xmasTextures;
	private static boolean loggedReady;
	private static boolean active;
	private static boolean framePipelineReady;

	private static final int MAX_LIGHT_REFRESHES_PER_FRAME = 64;

	// Precomputed closed-pose instance templates [chestType][facing] and sprite UVs [material][chestType][4].
	private static final float[][][] TEMPLATES = new float[3][4][];
	private static final int[][][] PART_OFFSETS = new int[3][4][];
	private static final float[][][] SPRITE_UVS = new float[4][3][4];
	private static boolean templatesBuilt;

	private static double camX;
	private static double camY;
	private static double camZ;
	private static @Nullable FrustumAccess frameFrustum;
	private static int clientTick;
	private static int lightRefreshes;

	// 1-entry 16x16x16 section cache (Sodium iterates section-by-section, eliminating ~95% of frustum/dist checks).
	// lastSecVis: 0 = outside/out-of-range, 1 = fully inside frustum & range, 2 = inside frustum (check range), 3 = border (check both).
	private static int lastSecX;
	private static int lastSecY;
	private static int lastSecZ;
	private static int lastSecVis;

	// Flat primitive arrays for zero-allocation per-chest collection.
	private static int[] posX = new int[256];
	private static int[] posY = new int[256];
	private static int[] posZ = new int[256];
	private static int[] lights = new int[256];
	/** Packed: (materialIdx << 4) | (chestTypeIdx << 2) | facingIdx */
	private static int[] keys = new int[256];
	private static final int[] TYPE_COUNTS = new int[3];
	private static int count;

	// Retained per-section chest cache for Sodium (keyed by Sodium's stable RenderRegion BlockEntity[] array).
	private static final WeakHashMap<BlockEntity[], SectionChests> SECTION_CACHE = new WeakHashMap<>();
	private static @Nullable Level lastLevel;
	private static @Nullable Long2ObjectMap<?> breakProgressMap;
	private static SectionChests[] visibleSections = new SectionChests[128];
	private static byte[] visibleSectionVis = new byte[128];
	private static int visibleSectionCount;

	private static final class SectionChests {
		final BlockEntity[] chests;
		final @Nullable BlockEntity[] partners;
		final int[] bx;
		final int[] by;
		final int[] bz;
		final byte[] meta;
		final int[] lights;
		final int[] lightTicks;
		final BlockEntity @Nullable [] others;
		final int chestCount;
		final double minX, minY, minZ, maxX, maxY, maxZ;

		SectionChests(BlockEntity[] chests, @Nullable BlockEntity[] partners, int[] bx, int[] by, int[] bz,
				byte[] meta, BlockEntity @Nullable [] others, int chestCount,
				double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
			this.chests = chests;
			this.partners = partners;
			this.bx = bx;
			this.by = by;
			this.bz = bz;
			this.meta = meta;
			this.lights = new int[chestCount];
			Arrays.fill(this.lights, -1);
			this.lightTicks = new int[chestCount];
			this.others = others;
			this.chestCount = chestCount;
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
			this.maxX = maxX;
			this.maxY = maxY;
			this.maxZ = maxZ;
		}
	}

	private GpuChests() {}

	/** Called at the start of LevelExtractor.extractVisibleEntities with the exact live camera position and frustum. */
	public static void beginFrame(double cx, double cy, double cz, @Nullable Frustum frustum) {
		camX = cx;
		camY = cy;
		camZ = cz;
		frameFrustum = frustum != null && frustum.getClass() == Frustum.class ? (FrustumAccess) frustum : null;
		count = 0;
		visibleSectionCount = 0;
		TYPE_COUNTS[0] = 0;
		TYPE_COUNTS[1] = 0;
		TYPE_COUNTS[2] = 0;
		lightRefreshes = 0;
		lastSecX = Integer.MIN_VALUE;
		lastSecY = Integer.MIN_VALUE;
		lastSecZ = Integer.MIN_VALUE;
		lastSecVis = 3;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != lastLevel) {
			SECTION_CACHE.clear();
			ActiveChestLids.clear();
			lastLevel = mc.level;
		}
		clientTick = mc.level != null ? (int) mc.level.getGameTime() : 0;
		active = ON && !GpuBatches.disabled() && !GpuBatches.modelMod();
		framePipelineReady = active && renderType != null
				&& InstancedPipelines.ready(InstancedPipelines.pipeline(renderType), ModelMesh.SHADER);
	}

	/**
	 * Attempts to take a closed vanilla chest onto the retained GPU instancing
	 * path. Returns {@code true} if taken (caller returns null from tryExtractRenderState).
	 */
	public static boolean tryCollect(BlockEntity be, float partialTick, BlockEntityRenderDispatcher dispatcher) {
		if (!active) {
			return false;
		}
		Class<?> cls = be.getClass();
		int matIdx;
		if (cls == ChestBlockEntity.class) {
			matIdx = 0;
		} else if (cls == TrappedChestBlockEntity.class) {
			matIdx = 1;
		} else if (cls == EnderChestBlockEntity.class) {
			matIdx = 2;
		} else {
			return false;
		}

		BlockPos pos = be.getBlockPos();
		int bx = pos.getX();
		int by = pos.getY();
		int bz = pos.getZ();

		// 16x16x16 section-level distance + frustum test (cached across consecutive chests in the same section).
		int sx = bx >> 4;
		int sy = by >> 4;
		int sz = bz >> 4;
		int secVis = lastSecVis;
		if (sx != lastSecX || sy != lastSecY || sz != lastSecZ) {
			lastSecX = sx;
			lastSecY = sy;
			lastSecZ = sz;
			double x0 = sx << 4;
			double y0 = sy << 4;
			double z0 = sz << 4;
			double x1 = x0 + 16.0;
			double y1 = y0 + 16.0;
			double z1 = z0 + 16.0;
			double cdx = camX < x0 ? x0 - camX : (camX > x1 ? camX - x1 : 0.0);
			double cdy = camY < y0 ? y0 - camY : (camY > y1 ? camY - y1 : 0.0);
			double cdz = camZ < z0 ? z0 - camZ : (camZ > z1 ? camZ - z1 : 0.0);
			if (cdx * cdx + cdy * cdy + cdz * cdz >= VIEW_DIST_SQ) {
				secVis = 0;
			} else {
				FrustumAccess frustum = frameFrustum;
				int fvis = frustum != null ? frustum.polarium$cubeInFrustum(x0, y0, z0, x1, y1, z1) : -2;
				if (fvis != -2 && fvis != -1) {
					secVis = 0;
				} else if (fvis == -2) {
					double fdx = Math.max(Math.abs(camX - x0), Math.abs(camX - x1));
					double fdy = Math.max(Math.abs(camY - y0), Math.abs(camY - y1));
					double fdz = Math.max(Math.abs(camZ - z0), Math.abs(camZ - z1));
					secVis = (fdx * fdx + fdy * fdy + fdz * fdz < VIEW_DIST_SQ) ? 1 : 2;
				} else {
					secVis = 3;
				}
			}
			lastSecVis = secVis;
		}

		if (secVis == 0) {
			return true;
		}
		if (secVis >= 2) {
			double dx = bx + 0.5 - camX;
			double dy = by + 0.5 - camY;
			double dz = bz + 0.5 - camZ;
			if (dx * dx + dy * dy + dz * dz >= VIEW_DIST_SQ) {
				return true;
			}
			if (secVis == 3) {
				FrustumAccess frustum = frameFrustum;
				if (frustum != null) {
					int vis = frustum.polarium$cubeInFrustum(bx, by, bz, bx + 1.0, by + 1.0, bz + 1.0);
					if (vis != -2 && vis != -1) {
						if (CULLABLE_ON_BE) {
							try {
								EC_SET_OUT_OF_CAMERA.invokeExact((Object) be, true);
							} catch (Throwable ignored) {}
						}
						return true;
					}
				}
			}
		}

		// Respect EntityCulling's background-thread occlusion result (2ns check, zero AABB allocation).
		if (CULLABLE_ON_BE) {
			try {
				EC_SET_OUT_OF_CAMERA.invokeExact((Object) be, false);
				if ((boolean) EC_IS_CULLED.invokeExact((Object) be) && !(boolean) EC_IS_FORCED_VISIBLE.invokeExact((Object) be)) {
					return true;
				}
			} catch (Throwable ignored) {}
		}

		// If this chest is open or animating, let vanilla ChestRenderer draw it.
		if (((LidBlockEntity) be).getOpenNess(partialTick) > 0.0f) {
			return false;
		}

		if (!framePipelineReady && !ensureModels(be, dispatcher)) {
			return false;
		}

		BlockState state = be.getBlockState();
		BlockEntityChestCache cache = (BlockEntityChestCache) be;
		int meta;
		BlockEntity partner = cache.polarium$chestPartner();
		if (cache.polarium$chestState() == state) {
			meta = cache.polarium$chestMeta();
			if (meta < 0) {
				return false;
			}
			if (partner != null && partner.isRemoved()) {
				partner = findPartner(be.getLevel(), pos, state);
				cache.polarium$chestPartner(partner);
			}
		} else {
			meta = computeMeta(state, matIdx);
			cache.polarium$chestState(state);
			cache.polarium$chestMeta(meta);
			cache.polarium$chestLight(-1);
			if (meta < 0) {
				cache.polarium$chestPartner(null);
				return false;
			}
			int typeIdx = (meta >> 2) & 3;
			partner = typeIdx != 0 ? findPartner(be.getLevel(), pos, state) : null;
			cache.polarium$chestPartner(partner);
		}

		if (partner instanceof LidBlockEntity lid && lid.getOpenNess(partialTick) > 0.0f) {
			return false;
		}

		int light = cache.polarium$chestLight();
		if (light < 0 || (lightRefreshes < MAX_LIGHT_REFRESHES_PER_FRAME
				&& (((bx * 31 + by * 17 + bz + clientTick) & 63) == 0)
				&& cache.polarium$chestLightTick() != clientTick)) {
			if (light >= 0) {
				lightRefreshes++;
			}
			Level level = be.getLevel();
			if (level != null) {
				light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos));
				if (partner != null) {
					BlockPos pPos = partner.getBlockPos();
					int pLight = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, pPos), level.getBrightness(LightLayer.SKY, pPos));
					int b = Math.max(light & 0xFFFF, pLight & 0xFFFF);
					int s = Math.max((light >>> 16) & 0xFFFF, (pLight >>> 16) & 0xFFFF);
					light = (s << 16) | b;
				}
			} else {
				light = 0x00F000F0;
			}
			cache.polarium$chestLight(light);
			cache.polarium$chestLightTick(clientTick);
		}

		int i = count;
		if (i == posX.length) {
			int next = i << 1;
			posX = Arrays.copyOf(posX, next);
			posY = Arrays.copyOf(posY, next);
			posZ = Arrays.copyOf(posZ, next);
			lights = Arrays.copyOf(lights, next);
			keys = Arrays.copyOf(keys, next);
		}
		posX[i] = bx;
		posY[i] = by;
		posZ[i] = bz;
		lights[i] = light;
		keys[i] = meta;
		TYPE_COUNTS[(meta >> 2) & 3]++;
		count = i + 1;
		return true;
	}

	public static void setBreakProgressMap(@Nullable Long2ObjectMap<?> map) {
		breakProgressMap = map;
	}

	/**
	 * Section-level fast path called from {@code SodiumBlockEntityMixin}.
	 * Takes all closed vanilla chests in a {@code 16x16x16} section in O(1) and
	 * returns {@code null} (or only non-chest block entities) so Sodium skips its
	 * per-chest loop entirely.
	 */
	public static BlockEntity @Nullable [] takeSodiumSection(BlockEntity @Nullable [] raw) {
		if (raw == null || raw.length == 0 || !framePipelineReady) {
			return raw;
		}
		SectionChests sc = SECTION_CACHE.get(raw);
		if (sc == null) {
			sc = compileSection(raw);
			SECTION_CACHE.put(raw, sc);
		}
		if (sc.chestCount == 0) {
			return raw;
		}

		// Section AABB distance test against 64-block render distance.
		double cdx = camX < sc.minX ? sc.minX - camX : (camX > sc.maxX ? camX - sc.maxX : 0.0);
		double cdy = camY < sc.minY ? sc.minY - camY : (camY > sc.maxY ? camY - sc.maxY : 0.0);
		double cdz = camZ < sc.minZ ? sc.minZ - camZ : (camZ > sc.maxZ ? camZ - sc.maxZ : 0.0);
		if (cdx * cdx + cdy * cdy + cdz * cdz >= VIEW_DIST_SQ) {
			return sc.others;
		}

		// Section AABB frustum test.
		FrustumAccess frustum = frameFrustum;
		int fvis = frustum != null ? frustum.polarium$cubeInFrustum(sc.minX, sc.minY, sc.minZ, sc.maxX, sc.maxY, sc.maxZ) : -2;
		if (fvis != -2 && fvis != -1) {
			return sc.others;
		}

		// If any chest is open/animating or blocks are being mined, check if this section is affected.
		boolean checkActive = !ActiveChestLids.isEmpty();
		Long2ObjectMap<?> breaks = breakProgressMap;
		boolean checkBreaks = breaks != null && !breaks.isEmpty();
		if (checkActive || checkBreaks) {
			BlockEntity[] chests = sc.chests;
			BlockEntity[] partners = sc.partners;
			for (int i = 0; i < sc.chestCount; i++) {
				BlockEntity be = chests[i];
				if (checkActive && (ActiveChestLids.isActive(be) || (partners[i] != null && ActiveChestLids.isActive(partners[i])))) {
					return raw;
				}
				if (checkBreaks && breaks.containsKey(be.getBlockPos().asLong())) {
					return raw;
				}
			}
		}

		byte secVis;
		if (fvis == -2) {
			double fdx = Math.max(Math.abs(camX - sc.minX), Math.abs(camX - sc.maxX));
			double fdy = Math.max(Math.abs(camY - sc.minY), Math.abs(camY - sc.maxY));
			double fdz = Math.max(Math.abs(camZ - sc.minZ), Math.abs(camZ - sc.maxZ));
			secVis = (byte) ((fdx * fdx + fdy * fdy + fdz * fdz < VIEW_DIST_SQ) ? 1 : 2);
		} else {
			secVis = 3;
		}

		int idx = visibleSectionCount;
		if (idx == visibleSections.length) {
			int next = idx << 1;
			visibleSections = Arrays.copyOf(visibleSections, next);
			visibleSectionVis = Arrays.copyOf(visibleSectionVis, next);
		}
		visibleSections[idx] = sc;
		visibleSectionVis[idx] = secVis;
		visibleSectionCount = idx + 1;
		return sc.others;
	}

	private static SectionChests compileSection(BlockEntity[] raw) {
		int len = raw.length;
		BlockEntity[] tmpChests = new BlockEntity[len];
		BlockEntity[] tmpPartners = new BlockEntity[len];
		int[] tmpBx = new int[len];
		int[] tmpBy = new int[len];
		int[] tmpBz = new int[len];
		byte[] tmpMeta = new byte[len];
		BlockEntity[] tmpOthers = null;
		int chestCount = 0;
		int otherCount = 0;
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

		for (int i = 0; i < len; i++) {
			BlockEntity be = raw[i];
			int matIdx = -1;
			if (be != null) {
				Class<?> cls = be.getClass();
				if (cls == ChestBlockEntity.class) {
					matIdx = 0;
				} else if (cls == TrappedChestBlockEntity.class) {
					matIdx = 1;
				} else if (cls == EnderChestBlockEntity.class) {
					matIdx = 2;
				}
			}
			int meta = matIdx >= 0 ? computeMeta(be.getBlockState(), matIdx) : -1;
			if (meta >= 0) {
				BlockPos pos = be.getBlockPos();
				int x = pos.getX();
				int y = pos.getY();
				int z = pos.getZ();
				tmpChests[chestCount] = be;
				tmpBx[chestCount] = x;
				tmpBy[chestCount] = y;
				tmpBz[chestCount] = z;
				tmpMeta[chestCount] = (byte) meta;
				int typeIdx = (meta >> 2) & 3;
				tmpPartners[chestCount] = typeIdx != 0 ? findPartner(be.getLevel(), pos, be.getBlockState()) : null;
				if (x < minX) minX = x;
				if (y < minY) minY = y;
				if (z < minZ) minZ = z;
				if (x + 1 > maxX) maxX = x + 1;
				if (y + 1 > maxY) maxY = y + 1;
				if (z + 1 > maxZ) maxZ = z + 1;
				chestCount++;
			} else {
				if (tmpOthers == null) {
					tmpOthers = new BlockEntity[len];
				}
				tmpOthers[otherCount++] = be;
			}
		}

		return new SectionChests(
				chestCount == len ? tmpChests : Arrays.copyOf(tmpChests, chestCount),
				chestCount == len ? tmpPartners : Arrays.copyOf(tmpPartners, chestCount),
				chestCount == len ? tmpBx : Arrays.copyOf(tmpBx, chestCount),
				chestCount == len ? tmpBy : Arrays.copyOf(tmpBy, chestCount),
				chestCount == len ? tmpBz : Arrays.copyOf(tmpBz, chestCount),
				chestCount == len ? tmpMeta : Arrays.copyOf(tmpMeta, chestCount),
				otherCount == 0 ? null : Arrays.copyOf(tmpOthers, otherCount),
				chestCount,
				minX, minY, minZ, maxX, maxY, maxZ);
	}

	private static void drainVisibleSections() {
		int sCount = visibleSectionCount;
		visibleSectionCount = 0;
		if (sCount == 0) {
			return;
		}
		FrustumAccess frustum = frameFrustum;
		double cx = camX, cy = camY, cz = camZ;
		int tick = clientTick;
		for (int s = 0; s < sCount; s++) {
			SectionChests sc = visibleSections[s];
			visibleSections[s] = null;
			int secVis = visibleSectionVis[s];
			int cc = sc.chestCount;
			BlockEntity[] chests = sc.chests;
			BlockEntity[] partners = sc.partners;
			int[] sbx = sc.bx;
			int[] sby = sc.by;
			int[] sbz = sc.bz;
			byte[] smeta = sc.meta;
			int[] slights = sc.lights;
			int[] slightTicks = sc.lightTicks;
			for (int i = 0; i < cc; i++) {
				BlockEntity be = chests[i];
				if (be.isRemoved()) {
					continue;
				}
				int x = sbx[i];
				int y = sby[i];
				int z = sbz[i];
				if (secVis >= 2) {
					double dx = x + 0.5 - cx;
					double dy = y + 0.5 - cy;
					double dz = z + 0.5 - cz;
					if (dx * dx + dy * dy + dz * dz >= VIEW_DIST_SQ) {
						continue;
					}
					if (secVis == 3 && frustum != null) {
						int vis = frustum.polarium$cubeInFrustum(x, y, z, x + 1.0, y + 1.0, z + 1.0);
						if (vis != -2 && vis != -1) {
							if (CULLABLE_ON_BE) {
								try {
									EC_SET_OUT_OF_CAMERA.invokeExact((Object) be, true);
								} catch (Throwable ignored) {}
							}
							continue;
						}
					}
				}
				if (CULLABLE_ON_BE) {
					try {
						EC_SET_OUT_OF_CAMERA.invokeExact((Object) be, false);
						if ((boolean) EC_IS_CULLED.invokeExact((Object) be) && !(boolean) EC_IS_FORCED_VISIBLE.invokeExact((Object) be)) {
							continue;
						}
					} catch (Throwable ignored) {}
				}
				int lt = slights[i];
				if (lt < 0 || (lightRefreshes < MAX_LIGHT_REFRESHES_PER_FRAME
						&& (((x * 31 + y * 17 + z + tick) & 63) == 0)
						&& slightTicks[i] != tick)) {
					if (lt >= 0) {
						lightRefreshes++;
					}
					Level level = be.getLevel();
					if (level != null) {
						BlockPos pos = be.getBlockPos();
						lt = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos));
						BlockEntity partner = partners[i];
						if (partner != null && !partner.isRemoved()) {
							BlockPos pPos = partner.getBlockPos();
							int pLight = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, pPos), level.getBrightness(LightLayer.SKY, pPos));
							int b = Math.max(lt & 0xFFFF, pLight & 0xFFFF);
							int sk = Math.max((lt >>> 16) & 0xFFFF, (pLight >>> 16) & 0xFFFF);
							lt = (sk << 16) | b;
						}
					} else {
						lt = 0x00F000F0;
					}
					slights[i] = lt;
					slightTicks[i] = tick;
				}
				int m = smeta[i] & 0xFF;
				int outIdx = count;
				if (outIdx == posX.length) {
					int next = outIdx << 1;
					posX = Arrays.copyOf(posX, next);
					posY = Arrays.copyOf(posY, next);
					posZ = Arrays.copyOf(posZ, next);
					lights = Arrays.copyOf(lights, next);
					keys = Arrays.copyOf(keys, next);
				}
				posX[outIdx] = x;
				posY[outIdx] = y;
				posZ[outIdx] = z;
				lights[outIdx] = lt;
				keys[outIdx] = m;
				TYPE_COUNTS[(m >> 2) & 3]++;
				count = outIdx + 1;
			}
		}
	}

	/** Submits one sentinel model so ModelFeatureRenderer flushes all collected chests in 1–3 GPU draw calls. */
	public static void submitSentinel(SubmitNodeCollector output) {
		if ((count > 0 || visibleSectionCount > 0) && cachedModels != null && cachedSprites != null && !GpuBatches.disabled()) {
			ChestModel model = cachedModels.select(ChestType.SINGLE);
			SpriteId spriteId = Sheets.chooseSprite(ChestRenderState.ChestMaterialType.REGULAR, ChestType.SINGLE);
			//#if MC >= 26.3
			output.submitModel(model, SENTINEL_STATE, IDENTITY_POSE, 0, OverlayTexture.NO_OVERLAY, -1, spriteId, cachedSprites, 0);
			//#else
			output.submitModel(model, SENTINEL_STATE, IDENTITY_POSE, 0, OverlayTexture.NO_OVERLAY, -1, spriteId, cachedSprites, 0, null);
			//#endif
		}
	}

	/** Writes all collected closed chests directly into GpuEntities' batch buffers (1 batch lookup per chest type). */
	public static void flush(GpuEntities gpu) {
		drainVisibleSections();
		int n = count;
		count = 0;
		if (n == 0 || cachedModels == null || cachedSprites == null || renderType == null || !gpu.batches().preparing()) {
			return;
		}
		try {
			if (!templatesBuilt) {
				buildTemplates(gpu);
			}
			if (!templatesBuilt) {
				return;
			}
			GpuBatches batches = gpu.batches();
			ModelMesh[] meshes = {
				gpu.mesh(cachedModels.select(ChestType.SINGLE)),
				gpu.mesh(cachedModels.select(ChestType.LEFT)),
				gpu.mesh(cachedModels.select(ChestType.RIGHT))
			};
			// Reserve all instances per chest type in at most 3 calls instead of N calls!
			float[][] outArrs = new float[3][];
			int[] outPos = new int[3];
			int[] floatsPer = new int[3];
			for (int t = 0; t < 3; t++) {
				int tc = TYPE_COUNTS[t];
				if (tc > 0) {
					ModelMesh mesh = meshes[t];
					InstanceData data = batches.add(renderType, mesh, null, tc);
					int texels = mesh.texelsPerInstance;
					outPos[t] = data.reserve(texels * tc) * 4;
					outArrs[t] = data.array();
					floatsPer[t] = texels * 4;
				}
			}
			double cx = camX;
			double cy = camY;
			double cz = camZ;
			for (int i = 0; i < n; i++) {
				int key = keys[i];
				int facingIdx = key & 3;
				int typeIdx = (key >> 2) & 3;
				int matIdx = (key >> 4) & 3;
				float[] tpl = TEMPLATES[typeIdx][facingIdx];
				int[] offsets = PART_OFFSETS[typeIdx][facingIdx];
				float[] uv = SPRITE_UVS[matIdx][typeIdx];
				float[] out = outArrs[typeIdx];
				int start = outPos[typeIdx];
				outPos[typeIdx] = start + floatsPer[typeIdx];
				System.arraycopy(tpl, 0, out, start, tpl.length);
				int lt = lights[i];
				out[start + 6] = lt & 0xFFFF;
				out[start + 7] = (lt >>> 16) & 0xFFFF;
				out[start + 8] = uv[0];
				out[start + 9] = uv[1];
				out[start + 10] = uv[2];
				out[start + 11] = uv[3];
				float tx = (float) (posX[i] - cx);
				float ty = (float) (posY[i] - cy);
				float tz = (float) (posZ[i] - cz);
				for (int p = 0; p < offsets.length; p++) {
					int po = start + offsets[p];
					out[po + 3] += tx;
					out[po + 7] += ty;
					out[po + 11] += tz;
				}
			}
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't draw closed chests on the GPU", e);
		}
	}

	private static boolean ensureModels(BlockEntity be, BlockEntityRenderDispatcher dispatcher) {
		BlockEntityRenderer<?, ?> renderer = dispatcher.getRenderer(be);
		if (!(renderer instanceof ChestRenderer<?>)) {
			return false;
		}
		ChestRendererAccess access = (ChestRendererAccess) renderer;
		MultiblockChestResources<ChestModel> models = access.polarium$models();
		SpriteGetter sprites = access.polarium$sprites();
		if (models == null || sprites == null) {
			return false;
		}
		if (models != cachedModels || sprites != cachedSprites) {
			cachedModels = models;
			cachedSprites = sprites;
			xmasTextures = access.polarium$xmasTextures();
			renderType = models.select(ChestType.SINGLE).renderType(Sheets.CHEST_SHEET);
			templatesBuilt = false;
			SECTION_CACHE.clear();
		}
		var pipeline = InstancedPipelines.pipeline(renderType);
		boolean ready = InstancedPipelines.ready(pipeline, ModelMesh.SHADER);
		framePipelineReady = ready;
		return ready;
	}

	private static void buildTemplates(GpuEntities gpu) {
		if (cachedModels == null || cachedSprites == null) {
			return;
		}
		float[] dummyUv = {0f, 0f, 1f, 1f};
		List<Matrix4f> stack = new ArrayList<>();
		for (int t = 0; t < 3; t++) {
			ChestModel model = cachedModels.select(CHEST_TYPES[t]);
			ModelMesh mesh = gpu.mesh(model);
			model.setupAnim(0.0f);
			float[] partVals = new float[mesh.parts.length * PartPoses.VALUES_PER_PART];
			PartPoses.copyParts(mesh.parts, partVals, 0);
			int floatsPerInst = mesh.texelsPerInstance * 4;
			for (int f = 0; f < 4; f++) {
				Matrix4f root = new Matrix4f(ChestRenderer.modelTransformation(FACINGS[f]).getMatrix());
				float[] tpl = new float[floatsPerInst];
				PartPoses.write(mesh, partVals, 0, root, -1, OverlayTexture.NO_OVERLAY, 0, dummyUv, 0, tpl, 0, stack);
				TEMPLATES[t][f] = tpl;
				int[] tmpOffsets = new int[mesh.parts.length];
				int drawnCount = 0;
				for (int p = 0; p < mesh.parts.length; p++) {
					int po = PartPoses.HEADER_TEXELS * 4 + p * 12;
					if (tpl[po] != 0f || tpl[po + 1] != 0f || tpl[po + 2] != 0f
							|| tpl[po + 4] != 0f || tpl[po + 5] != 0f || tpl[po + 6] != 0f
							|| tpl[po + 8] != 0f || tpl[po + 9] != 0f || tpl[po + 10] != 0f) {
						tmpOffsets[drawnCount++] = po;
					}
				}
				PART_OFFSETS[t][f] = Arrays.copyOf(tmpOffsets, drawnCount);
			}
			for (int m = 0; m < 4; m++) {
				SpriteId sid = Sheets.chooseSprite(MATERIALS[m], CHEST_TYPES[t]);
				TextureAtlasSprite sp = cachedSprites.get(sid);
				float u0 = sp.getU0();
				float v0 = sp.getV0();
				SPRITE_UVS[m][t][0] = u0;
				SPRITE_UVS[m][t][1] = v0;
				SPRITE_UVS[m][t][2] = sp.getU1() - u0;
				SPRITE_UVS[m][t][3] = sp.getV1() - v0;
			}
		}
		templatesBuilt = true;
		if (!loggedReady) {
			loggedReady = true;
			LOG.info("Polarium: closed chests drawn directly on the GPU (retained metadata, frustum+occlusion culled, bulk batched)");
		}
	}

	private static int computeMeta(BlockState state, int baseMatIdx) {
		Direction facing;
		int typeIdx;
		if (baseMatIdx == 2) {
			if (!state.hasProperty(EnderChestBlock.FACING)) {
				return -1;
			}
			facing = state.getValue(EnderChestBlock.FACING);
			typeIdx = 0;
		} else {
			if (!(state.getBlock() instanceof ChestBlock) || state.getBlock().getClass() != ChestBlock.class
					&& state.getBlock().getClass() != net.minecraft.world.level.block.TrappedChestBlock.class) {
				return -1;
			}
			if (!state.hasProperty(ChestBlock.FACING) || !state.hasProperty(ChestBlock.TYPE)) {
				return -1;
			}
			facing = state.getValue(ChestBlock.FACING);
			ChestType ct = state.getValue(ChestBlock.TYPE);
			typeIdx = ct == ChestType.SINGLE ? 0 : ct == ChestType.LEFT ? 1 : 2;
		}
		int facingIdx = switch (facing) {
			case NORTH -> 0;
			case SOUTH -> 1;
			case WEST -> 2;
			case EAST -> 3;
			default -> -1;
		};
		if (facingIdx < 0) {
			return -1;
		}
		int matIdx = (xmasTextures && baseMatIdx != 2) ? 3 : baseMatIdx;
		return (matIdx << 4) | (typeIdx << 2) | facingIdx;
	}

	private static @Nullable BlockEntity findPartner(@Nullable Level level, BlockPos pos, BlockState state) {
		if (level == null || !state.hasProperty(ChestBlock.TYPE) || !state.hasProperty(ChestBlock.FACING)) {
			return null;
		}
		Direction dir = ChestBlock.getConnectedDirection(state);
		BlockEntity other = level.getBlockEntity(pos.relative(dir));
		return other instanceof ChestBlockEntity ? other : null;
	}
}
//#endif
