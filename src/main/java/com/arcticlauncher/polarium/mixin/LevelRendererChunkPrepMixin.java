//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.CompiledSectionMeshSliceAccess;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Optimized {@link LevelRenderer#prepareChunkRenders} for vanilla chunk
 * rendering (skipped when Sodium is loaded):
 * <ul>
 *   <li>Uses cached {@link SectionRenderDispatcher.RenderSectionBufferSlice}
 *       stored on {@code CompiledSectionMesh} instead of per-frame
 *       {@code UberGpuBuffer.getAllocation} hash lookups and slice allocations.</li>
 *   <li>Skips empty sections via {@code hasRenderableLayers()} and empty layers
 *       before touching the dispatcher.</li>
 *   <li>Shares one {@link Matrix4f} snapshot and one {@code Util.getMillis()}
 *       read across all visible sections per frame instead of allocating per section.</li>
 *   <li>Reuses cached per-index {@code BiConsumer} uniform uploaders and
 *       recycles draw-group maps and lists across frames.</li>
 * </ul>
 */
@Mixin(LevelRenderer.class)
abstract class LevelRendererChunkPrepMixin {
	@Shadow
	@Final
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;

	@Shadow
	@Final
	private TextureManager textureManager;
	@Shadow
	@Final
	private net.minecraft.client.renderer.state.level.LevelRenderState levelRenderState;

	@Shadow
	private @Nullable SectionRenderDispatcher sectionRenderDispatcher;

	@Unique
	private static final ChunkSectionLayer[] POLARIUM$LAYERS = ChunkSectionLayer.values();

	@Unique
	private static final int[] POLARIUM$VERTEX_SIZES = polarium$vertexSizes();

	@Unique
	@SuppressWarnings("unchecked")
	private static BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader>[] POLARIUM$UPLOADERS = new BiConsumer[256];

	@Unique
	private @Nullable EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> polarium$drawGroups;

	@Unique
	private final ArrayList<ArrayList<RenderPass.Draw<GpuBufferSlice[]>>> polarium$listPool = new ArrayList<>();

	@Unique
	private final ArrayList<DynamicUniforms.ChunkSectionInfo> polarium$sectionInfos = new ArrayList<>();

	@Unique
	private final int[] polarium$lastBatchKeys = new int[POLARIUM$LAYERS.length];

	@Unique
	@SuppressWarnings("unchecked")
	private final List<RenderPass.Draw<GpuBufferSlice[]>>[] polarium$lastBatchLists = new List[POLARIUM$LAYERS.length];

	@Unique
	private static int[] polarium$vertexSizes() {
		int[] sizes = new int[POLARIUM$LAYERS.length];
		for (int i = 0; i < POLARIUM$LAYERS.length; i++) {
			sizes[i] = POLARIUM$LAYERS[i].pipeline().getVertexFormatBinding(0).getVertexSize();
		}
		return sizes;
	}

	@Unique
	private static BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader> polarium$uploader(int index) {
		BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader>[] table = POLARIUM$UPLOADERS;
		if (index >= table.length) {
			int next = Math.max(index + 1, table.length * 2);
			table = Arrays.copyOf(table, next);
			POLARIUM$UPLOADERS = table;
		}
		BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader> fn = table[index];
		if (fn == null) {
			final int idx = index;
			fn = (slices, uploader) -> uploader.upload("ChunkSection", slices[idx]);
			table[index] = fn;
		}
		return fn;
	}

	@Unique
	private EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> polarium$resetDrawGroups() {
		EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> groups = polarium$drawGroups;
		if (groups == null) {
			groups = new EnumMap<>(ChunkSectionLayer.class);
			for (ChunkSectionLayer layer : POLARIUM$LAYERS) {
				groups.put(layer, new Int2ObjectOpenHashMap<>());
			}
			polarium$drawGroups = groups;
			return groups;
		}
		for (ChunkSectionLayer layer : POLARIUM$LAYERS) {
			Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>> byKey = groups.get(layer);
			if (!byKey.isEmpty()) {
				for (List<RenderPass.Draw<GpuBufferSlice[]>> list : byKey.values()) {
					if (list instanceof ArrayList<RenderPass.Draw<GpuBufferSlice[]>> arrayList) {
						arrayList.clear();
						if (polarium$listPool.size() < 64) {
							polarium$listPool.add(arrayList);
						}
					}
				}
				byKey.clear();
			}
		}
		return groups;
	}

	@Inject(method = "prepareChunkRenders", at = @At("HEAD"), cancellable = true)
	private void polarium$fastPrepareChunkRenders(Matrix4fc modelView, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
		GpuTextureView textureView = this.textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
		ChunkSectionsToRender multi = com.arcticlauncher.polarium.gpu.TerrainMultiDraw.prepare(
				this.levelRenderState.cameraRenderState.projectionMatrix,
				modelView,
				this.levelRenderState.cameraRenderState.blockPos,
				textureView,
				this.sectionRenderDispatcher,
				this.visibleSections);
		if (multi != null) {
			cir.setReturnValue(multi);
			return;
		}
		EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> drawGroups = polarium$resetDrawGroups();
		int maxIndices = 0;
		ArrayList<DynamicUniforms.ChunkSectionInfo> sectionInfos = polarium$sectionInfos;
		sectionInfos.clear();
		int textureWidth = textureView.getWidth(0);
		int textureHeight = textureView.getHeight(0);

		SectionRenderDispatcher dispatcher = this.sectionRenderDispatcher;
		if (dispatcher != null && !this.visibleSections.isEmpty()) {
			Matrix4f sharedModelView = new Matrix4f(modelView);
			long now = Util.getMillis();
			ChunkSectionLayer[] layers = POLARIUM$LAYERS;
			int[] vertexSizes = POLARIUM$VERTEX_SIZES;
			int[] lastKeys = polarium$lastBatchKeys;
			List<RenderPass.Draw<GpuBufferSlice[]>>[] lastLists = polarium$lastBatchLists;
			Arrays.fill(lastKeys, Integer.MIN_VALUE);
			Arrays.fill(lastLists, null);
			ObjectArrayList<SectionRenderDispatcher.RenderSection> visible = this.visibleSections;
			int visibleCount = visible.size();

			dispatcher.lock();
			try {
				for (int s = 0; s < visibleCount; s++) {
					SectionRenderDispatcher.RenderSection section = visible.get(s);
					SectionMesh mesh = section.getSectionMesh();
					if (!mesh.hasRenderableLayers()) {
						continue;
					}
					CompiledSectionMeshSliceAccess cachedMesh =
							mesh instanceof CompiledSectionMeshSliceAccess access ? access : null;
					int sectionIndex = -1;
					BiConsumer<GpuBufferSlice[], RenderPass.UniformUploader> uploader = null;

					for (int li = 0; li < layers.length; li++) {
						ChunkSectionLayer layer = layers[li];
						SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
						if (draw == null) {
							continue;
						}
						SectionRenderDispatcher.RenderSectionBufferSlice slice;
						if (cachedMesh != null) {
							slice = cachedMesh.polarium$getSlice(li);
							if (slice == null) {
								slice = dispatcher.getRenderSectionSlice(mesh, layer);
								if (slice != null) {
									cachedMesh.polarium$setSlice(li, slice);
								}
							}
						} else {
							slice = dispatcher.getRenderSectionSlice(mesh, layer);
						}
						if (slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) {
							continue;
						}
						if (sectionIndex == -1) {
							sectionIndex = sectionInfos.size();
							BlockPos origin = section.getRenderOrigin();
							sectionInfos.add(new DynamicUniforms.ChunkSectionInfo(
									sharedModelView, origin.getX(), origin.getY(), origin.getZ(),
									section.getVisibility(now), textureWidth, textureHeight));
							uploader = polarium$uploader(sectionIndex);
						}

						int batchKey = 173;
						GpuBuffer vertexBuffer = slice.vertexBuffer();
						boolean notTranslucent = layer != ChunkSectionLayer.TRANSLUCENT;
						if (notTranslucent) {
							batchKey = 31 * batchKey + vertexBuffer.hashCode();
						}
						int firstIndex = 0;
						GpuBuffer indexBuffer;
						IndexType indexType;
						if (!draw.hasCustomIndexBuffer()) {
							int idxCount = draw.indexCount();
							if (idxCount > maxIndices) {
								maxIndices = idxCount;
							}
							indexBuffer = null;
							indexType = null;
						} else {
							indexBuffer = slice.indexBuffer();
							indexType = draw.indexType();
							if (notTranslucent) {
								batchKey = 31 * batchKey + indexBuffer.hashCode();
								batchKey = 31 * batchKey + indexType.hashCode();
							}
							firstIndex = (int) (slice.indexBufferOffset() / indexType.bytes);
						}
						int baseVertex = (int) (slice.vertexBufferOffset() / vertexSizes[li]);
						List<RenderPass.Draw<GpuBufferSlice[]>> list = lastLists[li];
						if (list == null || lastKeys[li] != batchKey) {
							Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>> byKey = drawGroups.get(layer);
							list = byKey.get(batchKey);
							if (list == null) {
								list = polarium$listPool.isEmpty()
										? new ArrayList<>(64)
										: polarium$listPool.remove(polarium$listPool.size() - 1);
								byKey.put(batchKey, list);
							}
							lastKeys[li] = batchKey;
							lastLists[li] = list;
						}
						list.add(new RenderPass.Draw<>(0, vertexBuffer, indexBuffer, indexType, firstIndex, draw.indexCount(), baseVertex, uploader));
					}
				}
			} finally {
				dispatcher.unlock();
			}
		}

		GpuBufferSlice[] uniformSlices = RenderSystem.getDynamicUniforms()
				.writeChunkSections(sectionInfos.toArray(new DynamicUniforms.ChunkSectionInfo[sectionInfos.size()]));
		cir.setReturnValue(new ChunkSectionsToRender(textureView, drawGroups, maxIndices, uniformSlices));
	}
}
//#endif
