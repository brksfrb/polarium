//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.gpu;

import com.arcticlauncher.polarium.CompiledSectionMeshSliceAccess;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.DeviceFeatures;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Util;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collapses chunk section rendering from ~2,000 individual GL draw calls + UBO
 * binds per frame into ~2–6 GPU-driven {@code glMultiDrawElementsIndirect}
 * calls using {@code baseInstance} ({@code gl_BaseInstanceARB}) and a compact
 * per-section texel buffer (16 bytes/section instead of 256 bytes UBO/section).
 *
 * <p>Preserves exact vanilla translucent back-to-front ordering, chunk fade
 * visibility, and vertex/fragment precision (relative offsets {@code origin -
 * cameraBlockPos}). Falls back cleanly to vanilla rendering when wireframe
 * mode, shader mods, custom incompatible terrain shaders, or drivers lacking
 * multi-draw-indirect + shader draw parameters are active. Render thread only.
 */
public final class TerrainMultiDraw {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final boolean ON = !"false".equals(System.getProperty("polarium.terrainMultiDraw"));
	private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();
	private static final int LAYER_COUNT = LAYERS.length;
	private static final int[] VERTEX_SIZES = new int[LAYER_COUNT];
	private static final int INDIRECT_CMD_BYTES = 20; // 5 ints: count, instanceCount, firstIndex, baseVertex, baseInstance
	private static final EnumMap<ChunkSectionLayer, Int2ObjectOpenHashMap<List<RenderPass.Draw<GpuBufferSlice[]>>>> EMPTY_DRAW_GROUPS =
			new EnumMap<>(ChunkSectionLayer.class);
	private static final int BASE_SLOTS = 3;
	private static final int MAX_SLOTS = 6;

	static {
		for (int i = 0; i < LAYER_COUNT; i++) {
			VERTEX_SIZES[i] = LAYERS[i].vertexFormat().getVertexSize();
			EMPTY_DRAW_GROUPS.put(LAYERS[i], new Int2ObjectOpenHashMap<>(0));
		}
	}

	private static final class Bucket {
		GpuBuffer vertexBuffer;
		@Nullable GpuBuffer indexBuffer;
		@Nullable IndexType indexType;
		int[] firstIndices = new int[128];
		int[] indexCounts = new int[128];
		int[] baseVertices = new int[128];
		float[] data = new float[128 * 4];
		int count;

		void reset(GpuBuffer vb, @Nullable GpuBuffer ib, @Nullable IndexType it) {
			this.vertexBuffer = vb;
			this.indexBuffer = ib;
			this.indexType = it;
			this.count = 0;
		}

		void add(int firstIndex, int indexCount, int baseVertex, float relX, float relY, float relZ, float visibility) {
			int i = count;
			if (i == indexCounts.length) {
				int next = i << 1;
				firstIndices = Arrays.copyOf(firstIndices, next);
				indexCounts = Arrays.copyOf(indexCounts, next);
				baseVertices = Arrays.copyOf(baseVertices, next);
				data = Arrays.copyOf(data, next * 4);
			}
			firstIndices[i] = firstIndex;
			indexCounts[i] = indexCount;
			baseVertices[i] = baseVertex;
			int d = i << 2;
			data[d] = relX;
			data[d + 1] = relY;
			data[d + 2] = relZ;
			data[d + 3] = visibility;
			count = i + 1;
		}
	}

	private static final class Batch {
		GpuBuffer vertexBuffer;
		@Nullable GpuBuffer indexBuffer;
		@Nullable IndexType indexType;
		int firstDraw;
		int drawCount;
	}

	private static boolean capabilityChecked;
	private static boolean capable;
	private static boolean disabled;
	private static boolean announced;
	private static final RenderPipeline[] TWIN_PIPELINES = new RenderPipeline[LAYER_COUNT];

	@SuppressWarnings("unchecked")
	private static final ArrayList<Bucket>[] OPAQUE_BUCKETS = new ArrayList[LAYER_COUNT];
	private static final int[] OPAQUE_BUCKET_COUNTS = new int[LAYER_COUNT];

	private static GpuBuffer[] transVb = new GpuBuffer[128];
	private static @Nullable GpuBuffer[] transIb = new GpuBuffer[128];
	private static @Nullable IndexType[] transIt = new IndexType[128];
	private static int[] transFirstIndices = new int[128];
	private static int[] transIndexCounts = new int[128];
	private static int[] transBaseVertices = new int[128];
	private static float[] transData = new float[128 * 4];
	private static int transCount;

	@SuppressWarnings("unchecked")
	private static final ArrayList<Batch>[] LAYER_BATCHES = new ArrayList[LAYER_COUNT];
	private static final int[] LAYER_BATCH_COUNTS = new int[LAYER_COUNT];

	static {
		for (int i = 0; i < LAYER_COUNT; i++) {
			OPAQUE_BUCKETS[i] = new ArrayList<>(4);
			LAYER_BATCHES[i] = new ArrayList<>(8);
		}
	}

	private static final FrameFences FENCES = new FrameFences(BASE_SLOTS, MAX_SLOTS);
	private static final GpuBuffer[] INSTANCE_BUFFERS = new GpuBuffer[MAX_SLOTS];
	private static final GpuBuffer[] INDIRECT_BUFFERS = new GpuBuffer[MAX_SLOTS];
	private static int activeSlot = -1;

	private static final DynamicUniforms.ChunkSectionInfo[] SINGLE_INFO = new DynamicUniforms.ChunkSectionInfo[1];
	private static final Matrix4f SHARED_MODEL_VIEW = new Matrix4f();

	private static @Nullable ChunkSectionsToRender preparedToken;
	private static @Nullable GpuBufferSlice preparedChunkSectionSlice;
	private static int preparedMaxIndices;

	private TerrainMultiDraw() {}

	private static boolean checkReady() {
		if (!ON || disabled || com.arcticlauncher.polarium.ShaderPacks.paused()) {
			return false;
		}
		if (!capabilityChecked) {
			capabilityChecked = true;
			try {
				DeviceFeatures features = RenderSystem.getDevice().getDeviceInfo().features();
				boolean hwOk = features.drawIndirect()
						&& features.multiDrawIndirect()
						&& features.shaderDrawParameters()
						&& features.nonZeroFirstInstance();
				boolean shadersOk = true;
				for (ChunkSectionLayer layer : LAYERS) {
					RenderPipeline p = layer.pipeline();
					if (!ShaderSources.TERRAIN_SHADER.equals(InstancedPipelines.vertexShader(p))
							|| !ShaderSources.TERRAIN_SHADER.equals(p.getFragmentShader())) {
						shadersOk = false;
						break;
					}
				}
				capable = hwOk && shadersOk;
				if (!capable) {
					LOG.info("Polarium: multi-draw indirect terrain skipped (hwOk={}, shadersOk={})", hwOk, shadersOk);
				}
			} catch (Throwable t) {
				LOG.warn("Polarium: multi-draw terrain capability probe failed; staying on vanilla path", t);
				capable = false;
			}
		}
		if (!capable) {
			return false;
		}
		for (int i = 0; i < LAYER_COUNT; i++) {
			RenderPipeline orig = LAYERS[i].pipeline();
			if (!InstancedPipelines.terrainReady(orig, ShaderSources.TERRAIN_MULTIDRAW_SHADER)) {
				return false;
			}
			TWIN_PIPELINES[i] = InstancedPipelines.terrainTwin(orig, ShaderSources.TERRAIN_MULTIDRAW_SHADER);
		}
		return true;
	}

	public static @Nullable ChunkSectionsToRender prepare(
			Matrix4fc projectionMatrix,
			Matrix4fc modelView,
			BlockPos cameraBlockPos,
			GpuTextureView textureView,
			@Nullable SectionRenderDispatcher dispatcher,
			ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections) {
		Minecraft mc = Minecraft.getInstance();
		if ((SharedConstants.DEBUG_HOTKEYS && mc.wireframe) || !checkReady()) {
			preparedToken = null;
			return null;
		}
		try {
			return prepareInternal(projectionMatrix, modelView, cameraBlockPos, textureView, dispatcher, visibleSections);
		} catch (RuntimeException | LinkageError e) {
			LOG.warn("Polarium: multi-draw terrain failed; falling back to vanilla terrain rendering", e);
			disabled = true;
			preparedToken = null;
			return null;
		}
	}

	private static ChunkSectionsToRender prepareInternal(
			Matrix4fc projectionMatrix,
			Matrix4fc modelView,
			BlockPos cameraBlockPos,
			GpuTextureView textureView,
			@Nullable SectionRenderDispatcher dispatcher,
			ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections) {
		for (int i = 0; i < LAYER_COUNT; i++) {
			OPAQUE_BUCKET_COUNTS[i] = 0;
			LAYER_BATCH_COUNTS[i] = 0;
		}
		transCount = 0;
		int maxIndices = 0;
		int totalDraws = 0;

		int camX = cameraBlockPos.getX();
		int camY = cameraBlockPos.getY();
		int camZ = cameraBlockPos.getZ();

		if (dispatcher != null && !visibleSections.isEmpty()) {
			long now = Util.getMillis();
			int visibleCount = visibleSections.size();
			dispatcher.lock();
			try {
				for (int s = 0; s < visibleCount; s++) {
					SectionRenderDispatcher.RenderSection section = visibleSections.get(s);
					SectionMesh mesh = section.getSectionMesh();
					if (!mesh.hasRenderableLayers()) {
						continue;
					}
					CompiledSectionMeshSliceAccess cachedMesh =
							mesh instanceof CompiledSectionMeshSliceAccess access ? access : null;
					boolean hasOrigin = false;
					float relX = 0f, relY = 0f, relZ = 0f, visibility = 1f;

					for (int li = 0; li < LAYER_COUNT; li++) {
						ChunkSectionLayer layer = LAYERS[li];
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
						if (!hasOrigin) {
							hasOrigin = true;
							BlockPos origin = section.getRenderOrigin();
							relX = (float) (origin.getX() - camX);
							relY = (float) (origin.getY() - camY);
							relZ = (float) (origin.getZ() - camZ);
							visibility = section.getVisibility(now);
						}

						GpuBuffer vb = slice.vertexBuffer();
						GpuBuffer ib;
						IndexType it;
						int firstIndex;
						int indexCount = draw.indexCount();
						if (!draw.hasCustomIndexBuffer()) {
							if (indexCount > maxIndices) {
								maxIndices = indexCount;
							}
							ib = null;
							it = null;
							firstIndex = 0;
						} else {
							ib = slice.indexBuffer();
							it = draw.indexType();
							firstIndex = (int) (slice.indexBufferOffset() / it.bytes);
						}
						int baseVertex = (int) (slice.vertexBufferOffset() / VERTEX_SIZES[li]);

						if (layer == ChunkSectionLayer.TRANSLUCENT) {
							addTranslucent(vb, ib, it, firstIndex, indexCount, baseVertex, relX, relY, relZ, visibility);
						} else {
							Bucket b = findOrAddBucket(li, vb, ib, it);
							b.add(firstIndex, indexCount, baseVertex, relX, relY, relZ, visibility);
						}
						totalDraws++;
					}
				}
			} finally {
				dispatcher.unlock();
			}
		}

		projectionMatrix.mul(modelView, SHARED_MODEL_VIEW);
		SINGLE_INFO[0] = new DynamicUniforms.ChunkSectionInfo(
				SHARED_MODEL_VIEW, 0, 0, 0, 1.0f, textureView.getWidth(0), textureView.getHeight(0));
		GpuBufferSlice[] singleSlice = RenderSystem.getDynamicUniforms().writeChunkSections(SINGLE_INFO);
		preparedChunkSectionSlice = singleSlice[0];
		preparedMaxIndices = maxIndices;

		if (totalDraws > 0) {
			flattenAndUpload(totalDraws);
		} else {
			activeSlot = -1;
		}

		ChunkSectionsToRender result = new ChunkSectionsToRender(textureView, EMPTY_DRAW_GROUPS, maxIndices, singleSlice);
		preparedToken = result;
		return result;
	}

	private static Bucket findOrAddBucket(int li, GpuBuffer vb, @Nullable GpuBuffer ib, @Nullable IndexType it) {
		ArrayList<Bucket> list = OPAQUE_BUCKETS[li];
		int active = OPAQUE_BUCKET_COUNTS[li];
		for (int i = 0; i < active; i++) {
			Bucket b = list.get(i);
			if (b.vertexBuffer == vb && b.indexBuffer == ib && b.indexType == it) {
				return b;
			}
		}
		Bucket b;
		if (active < list.size()) {
			b = list.get(active);
		} else {
			b = new Bucket();
			list.add(b);
		}
		b.reset(vb, ib, it);
		OPAQUE_BUCKET_COUNTS[li] = active + 1;
		return b;
	}

	private static void addTranslucent(
			GpuBuffer vb, @Nullable GpuBuffer ib, @Nullable IndexType it,
			int firstIndex, int indexCount, int baseVertex,
			float relX, float relY, float relZ, float visibility) {
		int i = transCount;
		if (i == transIndexCounts.length) {
			int next = i << 1;
			transVb = Arrays.copyOf(transVb, next);
			transIb = Arrays.copyOf(transIb, next);
			transIt = Arrays.copyOf(transIt, next);
			transFirstIndices = Arrays.copyOf(transFirstIndices, next);
			transIndexCounts = Arrays.copyOf(transIndexCounts, next);
			transBaseVertices = Arrays.copyOf(transBaseVertices, next);
			transData = Arrays.copyOf(transData, next * 4);
		}
		transVb[i] = vb;
		transIb[i] = ib;
		transIt[i] = it;
		transFirstIndices[i] = firstIndex;
		transIndexCounts[i] = indexCount;
		transBaseVertices[i] = baseVertex;
		int d = i << 2;
		transData[d] = relX;
		transData[d + 1] = relY;
		transData[d + 2] = relZ;
		transData[d + 3] = visibility;
		transCount = i + 1;
	}

	private static Batch nextBatch(int li) {
		ArrayList<Batch> list = LAYER_BATCHES[li];
		int active = LAYER_BATCH_COUNTS[li];
		Batch batch;
		if (active < list.size()) {
			batch = list.get(active);
		} else {
			batch = new Batch();
			list.add(batch);
		}
		LAYER_BATCH_COUNTS[li] = active + 1;
		return batch;
	}

	private static void flattenAndUpload(int totalDraws) {
		GpuDevice device = RenderSystem.getDevice();
		int acquired = FENCES.acquire();
		int slot = acquired >= 0 ? acquired : ~acquired;
		if (acquired < 0) {
			INSTANCE_BUFFERS[slot] = closeBuffer(INSTANCE_BUFFERS[slot]);
			INDIRECT_BUFFERS[slot] = closeBuffer(INDIRECT_BUFFERS[slot]);
		}
		activeSlot = slot;

		long instanceBytes = (long) totalDraws * 16L;
		long indirectBytes = (long) totalDraws * INDIRECT_CMD_BYTES;
		INSTANCE_BUFFERS[slot] = ensureBuffer(device, INSTANCE_BUFFERS[slot], instanceBytes,
				GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE,
				"Polarium terrain instances");
		INDIRECT_BUFFERS[slot] = ensureBuffer(device, INDIRECT_BUFFERS[slot], indirectBytes,
				GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE,
				"Polarium terrain indirect");

		int drawCursor = 0;
		int totalBatches = 0;

		try (GpuBufferSlice.MappedView instView = INSTANCE_BUFFERS[slot].slice(0, instanceBytes).map(false, true);
			 GpuBufferSlice.MappedView cmdView = INDIRECT_BUFFERS[slot].slice(0, indirectBytes).map(false, true)) {
			ByteBuffer instBuf = instView.data().order(ByteOrder.nativeOrder());
			ByteBuffer cmdBuf = cmdView.data().order(ByteOrder.nativeOrder());

			// 1. Opaque layers: each bucket becomes 1 GPU multi-draw-indirect batch.
			for (int li = 0; li < LAYER_COUNT; li++) {
				if (LAYERS[li] == ChunkSectionLayer.TRANSLUCENT) {
					continue;
				}
				int bucketCount = OPAQUE_BUCKET_COUNTS[li];
				ArrayList<Bucket> buckets = OPAQUE_BUCKETS[li];
				for (int bi = 0; bi < bucketCount; bi++) {
					Bucket b = buckets.get(bi);
					int n = b.count;
					if (n == 0) {
						continue;
					}
					Batch batch = nextBatch(li);
					batch.vertexBuffer = b.vertexBuffer;
					batch.indexBuffer = b.indexBuffer;
					batch.indexType = b.indexType;
					batch.firstDraw = drawCursor;
					batch.drawCount = n;
					totalBatches++;

					int[] firsts = b.firstIndices;
					int[] cnts = b.indexCounts;
					int[] bvs = b.baseVertices;
					float[] data = b.data;
					for (int i = 0; i < n; i++) {
						int baseInst = drawCursor + i;
						cmdBuf.putInt(cnts[i]);
						cmdBuf.putInt(1);
						cmdBuf.putInt(firsts[i]);
						cmdBuf.putInt(bvs[i]);
						cmdBuf.putInt(baseInst);
						int d = i << 2;
						instBuf.putFloat(data[d]);
						instBuf.putFloat(data[d + 1]);
						instBuf.putFloat(data[d + 2]);
						instBuf.putFloat(data[d + 3]);
					}
					drawCursor += n;
				}
			}

			// 2. Translucent layer: reversed (back-to-front), coalescing consecutive matching buffers.
			if (transCount > 0) {
				int tli = ChunkSectionLayer.TRANSLUCENT.ordinal();
				Batch current = null;
				for (int i = transCount - 1; i >= 0; i--) {
					GpuBuffer vb = transVb[i];
					GpuBuffer ib = transIb[i];
					IndexType it = transIt[i];
					if (current == null || current.vertexBuffer != vb || current.indexBuffer != ib || current.indexType != it) {
						current = nextBatch(tli);
						current.vertexBuffer = vb;
						current.indexBuffer = ib;
						current.indexType = it;
						current.firstDraw = drawCursor;
						current.drawCount = 0;
						totalBatches++;
					}
					cmdBuf.putInt(transIndexCounts[i]);
					cmdBuf.putInt(1);
					cmdBuf.putInt(transFirstIndices[i]);
					cmdBuf.putInt(transBaseVertices[i]);
					cmdBuf.putInt(drawCursor);
					int d = i << 2;
					instBuf.putFloat(transData[d]);
					instBuf.putFloat(transData[d + 1]);
					instBuf.putFloat(transData[d + 2]);
					instBuf.putFloat(transData[d + 3]);
					current.drawCount++;
					drawCursor++;
				}
			}
		}

		if (!announced) {
			announced = true;
			LOG.info("Polarium: multi-draw indirect terrain active ({} section draws merged into {} GL MDI calls)",
					totalDraws, totalBatches);
		}
	}

	public static boolean renderGroup(ChunkSectionsToRender sections, ChunkSectionLayerGroup group, GpuSampler sampler) {
		if (sections != preparedToken) {
			return false;
		}
		ChunkSectionLayer[] layers = group.layers();
		boolean hasAny = false;
		for (ChunkSectionLayer layer : layers) {
			if (LAYER_BATCH_COUNTS[layer.ordinal()] > 0) {
				hasAny = true;
				break;
			}
		}
		if (!hasAny || activeSlot < 0) {
			return true;
		}

		GpuBuffer instanceBuffer = INSTANCE_BUFFERS[activeSlot];
		GpuBuffer indirectBuffer = INDIRECT_BUFFERS[activeSlot];
		if (instanceBuffer == null || indirectBuffer == null || preparedChunkSectionSlice == null) {
			return true;
		}

		RenderSystem.AutoStorageIndexBuffer autoStorage = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		GpuBuffer autoIndexBuffer = preparedMaxIndices == 0 ? null : autoStorage.getBuffer(preparedMaxIndices);
		IndexType autoIndexType = preparedMaxIndices == 0 ? null : autoStorage.type();

		Minecraft mc = Minecraft.getInstance();
		RenderTarget target = group.outputTarget();
		GpuSampler lightmapSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

		try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
				() -> "Chunk sections " + group.label(),
				target.getColorTextureView(),
				Optional.empty(),
				target.getDepthTextureView(),
				OptionalDouble.empty())) {
			RenderSystem.bindDefaultUniforms(pass);
			pass.bindTexture("Sampler0", sections.textureView(), sampler);
			pass.bindTexture("Sampler2", mc.gameRenderer.lightmap(), lightmapSampler);
			pass.setUniform("ChunkSection", preparedChunkSectionSlice);
			pass.setUniform("PolariumInstances", instanceBuffer);

			for (ChunkSectionLayer layer : layers) {
				int li = layer.ordinal();
				int bc = LAYER_BATCH_COUNTS[li];
				if (bc == 0) {
					continue;
				}
				// Never let setPipeline compile the twin if the game's cache lost it since prepare() (26.2): skip the layer.
				if (!InstancedPipelines.drawable(TWIN_PIPELINES[li])) {
					GpuBatches.noteSkipped("terrain layer " + layer);
					continue;
				}
				pass.setPipeline(TWIN_PIPELINES[li]);
				ArrayList<Batch> batches = LAYER_BATCHES[li];
				for (int bi = 0; bi < bc; bi++) {
					Batch batch = batches.get(bi);
					GpuBuffer ib = batch.indexBuffer != null ? batch.indexBuffer : autoIndexBuffer;
					IndexType it = batch.indexType != null ? batch.indexType : autoIndexType;
					if (ib == null || it == null) {
						continue;
					}
					pass.setVertexBuffer(0, batch.vertexBuffer.slice());
					pass.setIndexBuffer(ib, it);
					long offset = (long) batch.firstDraw * INDIRECT_CMD_BYTES;
					long length = (long) batch.drawCount * INDIRECT_CMD_BYTES;
					pass.drawIndexedIndirect(indirectBuffer.slice(offset, length), batch.drawCount);
				}
			}
		}
		FENCES.mark(activeSlot);
		return true;
	}

	private static @Nullable GpuBuffer closeBuffer(@Nullable GpuBuffer buf) {
		if (buf != null && !buf.isClosed()) {
			buf.close();
		}
		return null;
	}

	private static GpuBuffer ensureBuffer(GpuDevice device, @Nullable GpuBuffer current, long needed, int usage, String label) {
		if (current != null && !current.isClosed() && current.size() >= needed) {
			return current;
		}
		closeBuffer(current);
		long size = Math.max(4096L, Long.highestOneBit(Math.max(1L, needed - 1L)) << 1);
		return device.createBuffer(() -> label, usage, size);
	}
}
//#endif
