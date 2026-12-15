//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;

/**
 * Items held, worn or dropped, on the GPU: each item model's quads are
 * uploaded once ({@link ItemMesh}), and per entity only the pose, light and
 * tint colors go up. Items in menus and item outlines stay on the game's path,
 * as does enchantment glint (drawn after, on top). One of these per
 * {@link ItemFeatureRenderer}; render thread only.
 */
public final class GpuItems {
	private static final Identifier ITEM_SHADER = Identifier.withDefaultNamespace("core/item");
	private static final Identifier GLINT_SHADER = Identifier.withDefaultNamespace("core/glint");
	private static final boolean GPU_ITEM_GLINT = !"false".equals(System.getProperty("polarium.gpuItemGlint"));
	/** Meshes by the quads they were made from (the game refills one list per item every frame). */
	private final Map<QuadsKey, List<ItemMesh>> meshes = new HashMap<>();
	//#if MC >= 26.3
	/** Single-pass glint meshes on 26.3+ (built with MaterialInfo.itemGlintRenderType). */
	private final Map<QuadsKey, List<ItemMesh>> glintMeshes = new HashMap<>();
	private final Map<BakedQuad, Quick> glintQuick = new java.util.IdentityHashMap<>();
	//#else
	/** Submits whose STANDARD foil was captured on GPU during prepareMainSubmit (skip CPU prepareFoilSubmit). */
	private final java.util.Set<ItemFeatureRenderer.Submit> capturedFoil =
			java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
	//#endif
	private final QuadsKey probe = new QuadsKey();
	/**
	 * In front of {@link #meshes}: by the list's first quad, checked against its
	 * last quad and count. A model's quads are shared objects, so that tells
	 * models apart without hashing or comparing every quad of every item.
	 */
	private final Map<BakedQuad, Quick> quick = new java.util.IdentityHashMap<>();

	private record Quick(int size, BakedQuad last, List<ItemMesh> meshes) {}
	private final GpuBatches batches = new GpuBatches("items", this::evictIdle);

	public GpuItems() {
		batches.beforeUpload(CrowdFrame::computeAll);
		//#if MC < 26.3
		batches.afterFrame(capturedFoil::clear);
		//#endif
	}

	//#if MC < 26.3
	/** True if this submit's foil pass was already queued on the GPU during capture(). */
	public boolean consumeCapturedFoil(ItemFeatureRenderer.Submit submit) {
		return capturedFoil.remove(submit);
	}

	private static net.minecraft.client.renderer.rendertype.RenderType glintRenderTypeFor(
			net.minecraft.client.renderer.rendertype.RenderType base) {
		boolean transparent = net.minecraft.client.Minecraft.getInstance().gameRenderer.gameRenderState().useShaderTransparency()
				&& base.outputTarget() == net.minecraft.client.renderer.rendertype.OutputTarget.ITEM_ENTITY_TARGET;
		return transparent
				? net.minecraft.client.renderer.rendertype.RenderTypes.glintTranslucent()
				: net.minecraft.client.renderer.rendertype.RenderTypes.glint();
	}
	//#endif

	public GpuBatches batches() {
		return batches;
	}

	/** Take this item onto the GPU path; false to let the game build its vertices. */
	public boolean capture(ItemFeatureRenderer.Submit submit) {
		if (submit.quads() instanceof Crowd.ItemQuads crowd) {
			addCrowd(crowd);
			return true;
		}
		ItemStackRenderState.FoilType foil = submit.foilType();
		boolean standardGlint = foil == ItemStackRenderState.FoilType.STANDARD;
		if (!batches.preparing() || submit.outlineColor() != 0 || submit.displayContext() == ItemDisplayContext.GUI
				|| (foil != ItemStackRenderState.FoilType.NONE && !(standardGlint && GPU_ITEM_GLINT))
				|| submit.quads().isEmpty()) {
			return false;
		}
		try {
			//#if MC >= 26.3
			List<ItemMesh> parts = standardGlint ? glintMeshes(submit.quads()) : meshes(submit.quads());
			if (parts.isEmpty()) {
				return false;
			}
			for (ItemMesh mesh : parts) {
				if (!InstancedPipelines.usable(mesh.renderType, ITEM_SHADER, ItemMesh.SHADER)) {
					return false;
				}
			}
			for (ItemMesh mesh : parts) {
				write(batches.add(mesh.renderType, mesh), submit);
			}
			//#else
			List<ItemMesh> parts = meshes(submit.quads());
			if (parts.isEmpty()) {
				return false;
			}
			for (ItemMesh mesh : parts) {
				if (!InstancedPipelines.usable(mesh.renderType, ITEM_SHADER, ItemMesh.SHADER)) {
					return false;
				}
				if (standardGlint && !InstancedPipelines.usable(glintRenderTypeFor(mesh.renderType), GLINT_SHADER, ItemMesh.GLINT_SHADER)) {
					return false;
				}
			}
			for (ItemMesh mesh : parts) {
				write(batches.add(mesh.renderType, mesh), submit);
				if (standardGlint) {
					write(batches.add(glintRenderTypeFor(mesh.renderType), mesh.glintView()), submit);
				}
			}
			if (standardGlint) {
				capturedFoil.add(submit);
			}
			//#endif
			return true;
		} catch (RuntimeException | LinkageError e) {
			GpuBatches.disable("couldn't take an item onto the GPU", e);
			return false;
		}
	}

	/** A crowd's item bucket (see {@link Crowd}): one instance per player, per render type the item uses. */
	private void addCrowd(Crowd.ItemQuads quads) {
		com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.PREP_ITEMS);
		try {
			if (!batches.preparing()) {
				return;
			}
			try {
				boolean glint = quads.bucket.glint;
				//#if MC >= 26.3
				List<ItemMesh> parts = glint ? glintMeshes(quads) : meshes(quads);
				//#else
				List<ItemMesh> parts = meshes(quads);
				//#endif
				boolean translucent = false;
				for (ItemMesh mesh : parts) {
					translucent |= mesh.renderType.hasBlending();
				}
				if (translucent) {
					CrowdFrame.sortFarToNear(quads.bucket.members);
				}
				it.unimi.dsi.fastutil.ints.IntArrayList members = quads.bucket.members;
				if (parts.size() == 1 && members.size() >= BULK_MIN
						//#if MC < 26.3
						&& !glint
						//#endif
				) {
					// One render type (most items): one batch for everyone, places written on the helper threads.
					ItemMesh mesh = parts.get(0);
					int count = members.size();
					int[] ids = members.elements();
					InstanceData data = batches.add(mesh.renderType, mesh, null, count);
					int base = data.reserve(ItemMesh.TEXELS * count);
					int firstTarget = CrowdFrame.reserveTargets(count);
					int pieces = com.arcticlauncher.polarium.Workers.PARTS;
					java.util.List<Runnable> jobs = new java.util.ArrayList<>(pieces);
					for (int p = 0; p < pieces; p++) {
						int from = count * p / pieces;
						int to = count * (p + 1) / pieces;
						jobs.add(() -> {
							for (int i = from; i < to; i++) {
								CrowdFrame.itemTargetAt(firstTarget + i, ids[i], data, base + i * ItemMesh.TEXELS);
							}
						});
					}
					com.arcticlauncher.polarium.Workers.runAll(jobs);
					return;
				}
				for (int i = 0; i < members.size(); i++) {
					int member = members.getInt(i);
					for (ItemMesh mesh : parts) {
						InstanceData data = batches.add(mesh.renderType, mesh);
						CrowdFrame.target(member, data, data.reserve(ItemMesh.TEXELS), null, null);
						//#if MC < 26.3
						if (glint) {
							InstanceData gdata = batches.add(glintRenderTypeFor(mesh.renderType), mesh.glintView());
							CrowdFrame.target(member, gdata, gdata.reserve(ItemMesh.TEXELS), null, null);
						}
						//#endif
					}
				}
			} catch (RuntimeException | LinkageError e) {
				GpuBatches.disable("couldn't take a crowd's items onto the GPU", e);
			}
			} finally {
			com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.PREP_ITEMS);
		}
	}

	/** Below this many players a crowd's items aren't worth the helper threads. */
	private static final int BULK_MIN = 256;

	/** Whether these quads can be drawn on the GPU path (checked before a crowd relies on it). */
	static boolean drawable(BakedQuad[] quads) {
		return drawable(quads, false);
	}

	static boolean drawable(BakedQuad[] quads, boolean glint) {
		if (glint && !GPU_ITEM_GLINT) {
			return false;
		}
		for (BakedQuad quad : quads) {
			BakedQuad.MaterialInfo material = quad.materialInfo();
			//#if MC >= 26.3
			net.minecraft.client.renderer.rendertype.RenderType rt = glint ? material.itemGlintRenderType() : material.itemRenderType();
			if (material.isTinted() && material.tintIndex() >= ItemMesh.TINT_SLOTS
					|| !InstancedPipelines.usable(rt, ITEM_SHADER, ItemMesh.SHADER)
					|| rt.hasBlending()) {
				return false;
			}
			//#else
			net.minecraft.client.renderer.rendertype.RenderType rt = material.itemRenderType();
			if (material.isTinted() && material.tintIndex() >= ItemMesh.TINT_SLOTS
					|| !InstancedPipelines.usable(rt, ITEM_SHADER, ItemMesh.SHADER)) {
				return false;
			}
			if (glint && !InstancedPipelines.usable(glintRenderTypeFor(rt), GLINT_SHADER, ItemMesh.GLINT_SHADER)) {
				return false;
			}
			//#endif
		}
		return true;
	}

	/** One item's instance data at {@code out[o]} (as {@link #write(InstanceData, ItemFeatureRenderer.Submit)} puts it). */
	static void write(float[] out, int o, int overlay, int light, Matrix4f m, int[] tints) {
		out[o] = overlay & 0xFFFF;
		out[o + 1] = (overlay >>> 16) & 0xFFFF;
		out[o + 2] = light & 0xFFFF;
		out[o + 3] = (light >>> 16) & 0xFFFF;
		out[o + 4] = m.m00();
		out[o + 5] = m.m10();
		out[o + 6] = m.m20();
		out[o + 7] = m.m30();
		out[o + 8] = m.m01();
		out[o + 9] = m.m11();
		out[o + 10] = m.m21();
		out[o + 11] = m.m31();
		out[o + 12] = m.m02();
		out[o + 13] = m.m12();
		out[o + 14] = m.m22();
		out[o + 15] = m.m32();
		for (int layer = 0; layer < ItemMesh.TINT_SLOTS; layer++) {
			int color = layer < tints.length ? tints[layer] : -1;
			int at = o + 16 + layer * 4;
			out[at] = ((color >> 16) & 0xFF) / 255f;
			out[at + 1] = ((color >> 8) & 0xFF) / 255f;
			out[at + 2] = (color & 0xFF) / 255f;
			out[at + 3] = ((color >>> 24) & 0xFF) / 255f;
		}
	}

	private List<ItemMesh> meshes(List<BakedQuad> quads) {
		int size = quads.size();
		BakedQuad first = quads.get(0);
		BakedQuad last = quads.get(size - 1);
		Quick known = quick.get(first);
		if (known != null && known.size == size && known.last == last) {
			return known.meshes;
		}
		List<ItemMesh> found = fullLookup(quads);
		quick.put(first, new Quick(size, last, found));
		return found;
	}

	private List<ItemMesh> fullLookup(List<BakedQuad> quads) {
		probe.look(quads);
		List<ItemMesh> found = meshes.get(probe);
		if (found == null) {
			BakedQuad[] copy = quads.toArray(new BakedQuad[0]);
			found = ItemMesh.build(copy, false);
			meshes.put(new QuadsKey(copy, probe.hash), found);
		}
		return found;
	}

	//#if MC >= 26.3
	private List<ItemMesh> glintMeshes(List<BakedQuad> quads) {
		int size = quads.size();
		BakedQuad first = quads.get(0);
		BakedQuad last = quads.get(size - 1);
		Quick known = glintQuick.get(first);
		if (known != null && known.size == size && known.last == last) {
			return known.meshes;
		}
		probe.look(quads);
		List<ItemMesh> found = glintMeshes.get(probe);
		if (found == null) {
			BakedQuad[] copy = quads.toArray(new BakedQuad[0]);
			found = ItemMesh.build(copy, true);
			glintMeshes.put(new QuadsKey(copy, probe.hash), found);
		}
		glintQuick.put(first, new Quick(size, last, found));
		return found;
	}
	//#endif

	private static void write(InstanceData out, ItemFeatureRenderer.Submit submit) {
		int overlay = submit.overlayCoords();
		int light = submit.lightCoords();
		out.put(overlay & 0xFFFF, (overlay >>> 16) & 0xFFFF, light & 0xFFFF, (light >>> 16) & 0xFFFF);
		Matrix4f m = submit.pose().pose();
		out.put(m.m00(), m.m10(), m.m20(), m.m30());
		out.put(m.m01(), m.m11(), m.m21(), m.m31());
		out.put(m.m02(), m.m12(), m.m22(), m.m32());
		int[] tints = submit.tintLayers();
		for (int layer = 0; layer < ItemMesh.TINT_SLOTS; layer++) {
			// As the game: a layer it has no color for is white.
			int color = layer < tints.length ? tints[layer] : -1;
			out.put(((color >> 16) & 0xFF) / 255f, ((color >> 8) & 0xFF) / 255f, (color & 0xFF) / 255f, ((color >>> 24) & 0xFF) / 255f);
		}
	}

	private void evictIdle() {
		long frame = batches.frame();
		// Some of these may point at meshes about to close: they're found again next time.
		quick.clear();
		meshes.values().removeIf(parts -> {
			boolean idle = !parts.isEmpty() && parts.stream().allMatch(mesh -> frame - mesh.lastUsedFrame() > GpuBatches.MESH_IDLE_FRAMES);
			if (idle) {
				parts.forEach(GpuMesh::close);
			}
			return idle;
		});
		//#if MC >= 26.3
		glintQuick.clear();
		glintMeshes.values().removeIf(parts -> {
			boolean idle = !parts.isEmpty() && parts.stream().allMatch(mesh -> frame - mesh.lastUsedFrame() > GpuBatches.MESH_IDLE_FRAMES);
			if (idle) {
				parts.forEach(GpuMesh::close);
			}
			return idle;
		});
		//#endif
	}

	/** A list of quads, compared by which quad objects it holds (they come from baked models, so they're shared). */
	private static final class QuadsKey {
		private BakedQuad[] quads;
		private List<BakedQuad> list;
		int hash;

		QuadsKey() {}

		QuadsKey(BakedQuad[] quads, int hash) {
			this.quads = quads;
			this.hash = hash;
		}

		/** Point this (reusable) key at a list, for a lookup. */
		void look(List<BakedQuad> list) {
			this.list = list;
			this.quads = null;
			this.hash = hash(list.size(), list::get);
		}

		/**
		 * From the count and a few of the quads (hashing every quad of every
		 * item each frame added up); equal keys still compare every quad.
		 */
		private static int hash(int size, java.util.function.IntFunction<BakedQuad> quad) {
			if (size == 0) {
				return 0;
			}
			int h = size;
			h = h * 31 + System.identityHashCode(quad.apply(0));
			h = h * 31 + System.identityHashCode(quad.apply(size / 2));
			return h * 31 + System.identityHashCode(quad.apply(size - 1));
		}

		private int size() {
			return quads != null ? quads.length : list.size();
		}

		private BakedQuad get(int i) {
			return quads != null ? quads[i] : list.get(i);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object other) {
			if (!(other instanceof QuadsKey key) || key.hash != hash || key.size() != size()) {
				return false;
			}
			for (int i = 0; i < size(); i++) {
				if (key.get(i) != get(i)) {
					return false;
				}
			}
			return true;
		}
	}
}
//#endif
