//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
//#if MC < 26.4
import com.mojang.blaze3d.systems.ScissorState;
//#endif
//#if MC < 26.3
import net.minecraft.client.renderer.rendertype.OutputTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
//#endif
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.PrimitiveTopology;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import com.arcticlauncher.polarium.ShaderPacks;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entities drawn on the GPU, for one of the game's feature renderers. While
 * the game prepares a frame, a front end ({@link GpuEntities}, {@link GpuItems})
 * adds each entity it takes over to a batch: entities sharing a mesh and a
 * render type, whose per-entity data (poses, light, colors) is all that's
 * kept. When the game draws a group, its batches are drawn first, each with
 * one instanced call; the GPU places every vertex itself.
 *
 * Render thread only.
 */
public final class GpuBatches implements GpuFeature {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	/** Mods that change entity models themselves (animated or custom models); leave them to it. */
	private static final boolean MODEL_MOD = loaded("entity_model_features", "figura");
	/** Meshes unused for this many frames are freed (models from a resource reload, say). */
	static final long MESH_IDLE_FRAMES = 600;
	private static final int BASE_SLOTS = 3;
	private static final int MAX_SLOTS = 6;
	private final FrameFences fences = new FrameFences(BASE_SLOTS, MAX_SLOTS);
	/** Off for the session: a model mod is installed, or the GPU path failed. A shader pack only pauses it (ShaderPacks). */
	private static volatile boolean disabled = MODEL_MOD;
	private static boolean announced;

	private final Runnable evictIdleMeshes;
	/** Runs before the frame's instance data is uploaded (finishing work deferred from {@link #add}). */
	private Runnable beforeUpload = () -> {};
	/** Runs once the frame is drawn. */
	private Runnable afterFrame = () -> {};
	/** What the batches hold, for the log ("entity models", "items"). */
	private String label = "entities";
	private final Map<RenderType, PreparedRenderType> prepared = new IdentityHashMap<>();
	/** Batches per prepared group, in group order (the game's group index). */
	private final List<List<Batch>> groups = new ArrayList<>();
	private final List<Batch> spare = new ArrayList<>();
	private @Nullable List<Batch> current;
	private boolean strictlyOrdered;
	private boolean uploaded;
	private long frame;
	private long lastReport;
	private static final long REPORT_NANOS = 10_000_000_000L;
	private final GpuBuffer[] instanceBuffers = new GpuBuffer[MAX_SLOTS];
	private final GpuBuffer[] drawBuffers = new GpuBuffer[MAX_SLOTS];
	private int activeSlot = -1;

	private static final class Batch {
		PreparedRenderType prepared;
		RenderPipeline pipeline;
		GpuMesh mesh;
		/** Entities may join from anywhere in the group (opaque, or the group's order is free). */
		boolean anyOrder;
		/** Its entities' textures are cells of this atlas, bound in place of Sampler0 (null: the render type's own). */
		@Nullable GpuTextureView atlas;
		final InstanceData data = new InstanceData();
		/** Its debug group's name, fixed for this render type (see {@link PassGuard#debugLabel}). */
		java.util.function.Supplier<String> debugLabel = NO_LABEL;
		int instances;
		int firstTexel;
		long drawOffset;
	}

	private static final java.util.function.Supplier<String> NO_LABEL = PassGuard.debugLabel("");

	/** {@code evictIdleMeshes} runs every {@link #MESH_IDLE_FRAMES} frames, to free meshes no longer drawn. */
	GpuBatches(String label, Runnable evictIdleMeshes) {
		this.label = label;
		this.evictIdleMeshes = evictIdleMeshes;
	}

	void beforeUpload(Runnable task) {
		this.beforeUpload = task;
	}

	void afterFrame(Runnable task) {
		this.afterFrame = task;
	}

	/** Off, or paused while a shader pack is on (as decided at the frame's start). */
	static boolean disabled() {
		return disabled || ShaderPacks.paused();
	}

	/** {@link #disabled}, asking the shaders mod again: before drawing what the frame took. */
	static boolean disabledNow() {
		return disabled || ShaderPacks.pausedNow();
	}

	static boolean modelMod() {
		return MODEL_MOD;
	}

	long frame() {
		return frame;
	}

	/** True when a group is being prepared and the GPU path is on. */
	boolean preparing() {
		return current != null && !disabled();
	}

	/** The game is about to prepare a group of model submits. */
	@Override
	public void beginGroup(boolean strictlyOrdered) {
		this.strictlyOrdered = strictlyOrdered;
		List<Batch> group = new ArrayList<>();
		groups.add(group);
		current = group;
	}

	@Override
	public void endGroup() {
		current = null;
	}

	/**
	 * The instance data to add one entity to: the batch for this render type
	 * and mesh, made if needed. The caller writes exactly
	 * {@code mesh.texelsPerInstance} texels to it.
	 */
	/** The render type as the game prepares it for drawing (kept for the frame). */
	PreparedRenderType prepare(RenderType renderType) {
		return prepared.computeIfAbsent(renderType, RenderType::prepare);
	}

	InstanceData add(RenderType renderType, GpuMesh mesh) {
		return add(renderType, mesh, null);
	}

	/**
	 * Where this entity's instance data goes. With an {@code atlas}, its
	 * texture is a cell of it: entities whose render types differ only in that
	 * texture share a batch (and a draw).
	 */
	InstanceData add(RenderType renderType, GpuMesh mesh, @Nullable GpuTextureView atlas) {
		return add(renderType, mesh, atlas, 1);
	}

	/** Like {@link #add}, for {@code count} entities in a row (their texels reserved one after another by the caller). */
	InstanceData add(RenderType renderType, GpuMesh mesh, @Nullable GpuTextureView atlas, int count) {
		List<Batch> group = java.util.Objects.requireNonNull(current, "not preparing a group");
		mesh.lastUsedFrame = frame;
		PreparedRenderType preparedType = prepare(renderType);
		// As the game: consecutive entities of one render type share a draw; when the
		// group's order is free they share it from anywhere. Opaque ones look the
		// same in any order (the depth test decides), so those share freely too.
		boolean consolidate = renderType.canConsolidateConsecutiveGeometry();
		boolean anyOrder = !strictlyOrdered || !renderType.hasBlending();
		Batch batch = consolidate ? find(group, preparedType, mesh, anyOrder, atlas) : null;
		if (batch == null) {
			batch = spare.isEmpty() ? new Batch() : spare.removeLast();
			batch.prepared = preparedType;
			//#if MC >= 26.3
			batch.debugLabel = PassGuard.debugLabel(preparedType.name());
			//#endif
			batch.pipeline = InstancedPipelines.twin(InstancedPipelines.pipeline(preparedType), mesh.vertexShader);
			//#if MC >= 26.3 && MC < 26.4
			if (preparedType.oitPipelineSet() != null) {
				// Its transparency stages' twins too, before the game hands it over again (see drawInto).
				InstancedPipelines.alsoNeedsOit(InstancedPipelines.pipeline(preparedType), mesh.vertexShader, preparedType.oitPipelineSet());
			}
			//#endif
			batch.mesh = mesh;
			batch.anyOrder = anyOrder;
			batch.atlas = atlas;
			batch.instances = 0;
			batch.data.clear();
			group.add(batch);
		}
		batch.instances += count;
		return batch.data;
	}

	/** The batch to add to: the last one if it matches, or (when order doesn't matter) any matching one. */
	private static @Nullable Batch find(List<Batch> group, PreparedRenderType preparedType, GpuMesh mesh, boolean anyOrder,
			@Nullable GpuTextureView atlas) {
		for (int i = group.size() - 1; i >= 0; i--) {
			Batch batch = group.get(i);
			if (batch.mesh == mesh && batch.atlas == atlas
					&& (atlas == null ? samePrepared(batch.prepared, preparedType) : sameButSampler0(batch.prepared, preparedType))) {
				return batch;
			}
			if (!anyOrder || !batch.anyOrder) {
				return null;
			}
		}
		return null;
	}

	//#if MC < 26.4
	/** Value equality for ScissorState (the game's class does not override equals/hashCode). */
	static boolean sameScissor(@Nullable ScissorState a, @Nullable ScissorState b) {
		if (a == b) {
			return true;
		}
		if (a == null || b == null) {
			return false;
		}
		boolean enabled = a.enabled();
		if (enabled != b.enabled()) {
			return false;
		}
		return !enabled || (a.x() == b.x() && a.y() == b.y() && a.width() == b.width() && a.height() == b.height());
	}

	/** HashMap-safe key for a ScissorState (zero allocation when scissor is disabled). */
	static Object scissorKey(ScissorState s) {
		return s.enabled() ? List.of(s.x(), s.y(), s.width(), s.height()) : Boolean.FALSE;
	}
	//#endif

	/** Value equality for PreparedRenderType, comparing ScissorState by value. */
	private static boolean samePrepared(PreparedRenderType a, PreparedRenderType b) {
		if (a == b) {
			return true;
		}
		//#if MC >= 26.4
		return InstancedPipelines.pipeline(a) == InstancedPipelines.pipeline(b)
				&& a.dynamicTransforms().equals(b.dynamicTransforms()) && a.textures().equals(b.textures());
		//#else
		//#if MC >= 26.3
		boolean sameTarget = a.oitPipelineSet() == b.oitPipelineSet();
		//#else
		boolean sameTarget = a.outputTarget() == b.outputTarget();
		//#endif
		return a.pipeline() == b.pipeline() && sameTarget && sameScissor(a.scissorState(), b.scissorState())
				&& a.dynamicTransforms().equals(b.dynamicTransforms()) && a.textures().equals(b.textures());
		//#endif
	}

	/** The same render type but for the texture bound as Sampler0 (the one an atlas replaces). */
	private static boolean sameButSampler0(PreparedRenderType a, PreparedRenderType b) {
		if (a == b) {
			return true;
		}
		//#if MC >= 26.4
		if (InstancedPipelines.pipeline(a) != InstancedPipelines.pipeline(b) || a.textures().size() != b.textures().size()) {
		//#else
		//#if MC >= 26.3
		boolean sameTarget = a.oitPipelineSet() == b.oitPipelineSet();
		//#else
		boolean sameTarget = a.outputTarget() == b.outputTarget();
		//#endif
		if (a.pipeline() != b.pipeline() || !sameTarget || !sameScissor(a.scissorState(), b.scissorState())
				|| a.textures().size() != b.textures().size()) {
		//#endif
			return false;
		}
		for (int i = 0; i < a.textures().size(); i++) {
			PreparedRenderType.Texture ta = a.textures().get(i);
			PreparedRenderType.Texture tb = b.textures().get(i);
			if (!ta.name().equals(tb.name())) {
				return false;
			}
			if ("Sampler0".equals(ta.name())) {
				// Each texture has its own sampler object; what matters is that they sample alike.
				if (!sameSettings(ta.sampler(), tb.sampler())) {
					return false;
				}
			} else if (ta.sampler() != tb.sampler() || ta.textureView() != tb.textureView()) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameSettings(com.mojang.blaze3d.textures.GpuSampler a, com.mojang.blaze3d.textures.GpuSampler b) {
		return a == b || (a.getAddressModeU() == b.getAddressModeU() && a.getAddressModeV() == b.getAddressModeV()
				&& a.getMinFilter() == b.getMinFilter() && a.getMagFilter() == b.getMagFilter()
				&& a.getMaxAnisotropy() == b.getMaxAnisotropy() && a.getMaxLod().equals(b.getMaxLod()));
	}

	//#if MC >= 26.3
	/** Draw group {@code groupIndex} into the game's open pass (in transparency stage {@code stage}, if any). */
	@Override
	public void executeGroup(int groupIndex, RenderPass pass, net.minecraft.client.renderer.oit.@Nullable OitStage stage) {
		// Whatever pass it is (the game's or a mod's own layout, like TaCZ's hand stencil), the batches
		// draw in it with their twins compiled for its subpass (see PassGuard): nothing captured is lost.
		this.pass = pass;
		this.stage = stage;
		try {
			executeGroup(groupIndex);
		} finally {
			this.pass = null;
			this.stage = null;
		}
	}

	/** The game's pass and transparency stage for the group being drawn (26.3 hands them over). */
	private @Nullable RenderPass pass;
	private net.minecraft.client.renderer.oit.@Nullable OitStage stage;
	//#endif

	/** Draw this group's batches (the game draws the rest of the group after). */
	@Override
	public void executeGroup(int groupIndex) {
		if (groupIndex < 0 || groupIndex >= groups.size() || groups.get(groupIndex).isEmpty()) {
			return;
		}
		boolean timed = false;
		try {
			upload(true);
			if (!uploaded || disabled() || activeSlot < 0) {
				return;
			}
			com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.CROWD_DRAWS);
			timed = true;
			//#if MC >= 26.3
			drawer.drawInto(java.util.Objects.requireNonNull(pass, "no render pass"), stage, instanceBuffers[activeSlot], drawBuffers[activeSlot]);
			PassGuard.drawGroup(groups.get(groupIndex), drawer);
			//#else
			drawAll(groups.get(groupIndex), instanceBuffers[activeSlot], drawBuffers[activeSlot]);
			//#endif
		} catch (RuntimeException e) {
			disable("drawing models on the GPU failed", e);
		} finally {
			//#if MC >= 26.3
			drawer.done();
			//#endif
			if (timed) {
				com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.CROWD_DRAWS);
			}
		}
	}

	@Override
	public void prepareDraws() {
		try {
			InstancedPipelines.advanceAll();
			upload(false);
		} catch (RuntimeException e) {
			disable("preparing models for the GPU failed", e);
		}
	}

	/** The frame's layout, deferred work and upload, once; {@code fromDraw}: at the first group (before 26.3). */
	private void upload(boolean fromDraw) {
		//#if MC >= 26.3
		// Done before the passes open (prepareDraws); a group drawn without it has nothing to draw.
		if (fromDraw) {
			return;
		}
		//#endif
		if (uploaded || groups.stream().allMatch(List::isEmpty) || disabledNow()) {
			return;
		}
		com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.CROWD_LAYOUT);
		layOut();
		com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.CROWD_LAYOUT);
		com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.CROWD_COMPUTE);
		beforeUpload.run();
		com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.CROWD_COMPUTE);
		com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.CROWD_UPLOAD);
		upload();
		com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.CROWD_UPLOAD);
		uploaded = true;
	}

	private long layoutTexels;
	private long layoutDrawBytes;

	/**
	 * Each batch's place in the instance buffer, before the deferred work
	 * writes the data: an entity may point at another's (see
	 * {@link PartPoses#writeBorrowed}), which needs where that one lands.
	 */
	private void layOut() {
		int alignment = Math.max(16, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
		long texels = 0;
		long drawBytes = 0;
		for (List<Batch> group : groups) {
			for (Batch batch : group) {
				batch.firstTexel = (int) texels;
				batch.data.base = (int) texels;
				texels += batch.data.texels();
				batch.drawOffset = drawBytes;
				drawBytes += alignment;
			}
		}
		layoutTexels = texels;
		layoutDrawBytes = drawBytes;
	}

	/** Every batch's instance data in one texel buffer, and each batch's place in it in one uniform buffer. */
	private void upload() {
		GpuDevice device = RenderSystem.getDevice();
		long texels = layoutTexels;
		long drawBytes = layoutDrawBytes;
		if (texels == 0) {
			return;
		}
		int acquired = fences.acquire();
		int slot = acquired >= 0 ? acquired : ~acquired;
		if (acquired < 0) {
			instanceBuffers[slot] = closed(instanceBuffers[slot]);
			drawBuffers[slot] = closed(drawBuffers[slot]);
		}
		activeSlot = slot;
		instanceBuffers[slot] = ensure(device, instanceBuffers[slot], texels * 16,
				GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE,
				"Polarium entity instances");
		drawBuffers[slot] = ensure(device, drawBuffers[slot], drawBytes,
				GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE,
				"Polarium entity draws");
		try (GpuBufferSlice.MappedView view = instanceBuffers[slot].slice(0, texels * 16).map(false, true)) {
			ByteBuffer instanceBytes = view.data().order(ByteOrder.nativeOrder());
			copyInstances(instanceBytes, texels);
		}
		try (GpuBufferSlice.MappedView drawView = drawBuffers[slot].slice(0, drawBytes).map(false, true)) {
			ByteBuffer drawBytesBuffer = drawView.data().order(ByteOrder.nativeOrder());
			for (List<Batch> group : groups) {
				for (Batch batch : group) {
					drawBytesBuffer.putInt((int) batch.drawOffset, batch.firstTexel);
					drawBytesBuffer.putInt((int) batch.drawOffset + 4, batch.mesh.texelsPerInstance);
				}
			}
		}
	}

	/** Null, after closing {@code buffer} if there was one. */
	static @Nullable GpuBuffer closed(@Nullable GpuBuffer buffer) {
		if (buffer != null) {
			buffer.close();
		}
		return null;
	}

	/** Copies bigger than this (in floats) are split over the helper threads. */
	private static final int PARALLEL_COPY_FLOATS = 256 * 1024;
	/** The size of a piece of such a copy, in floats (1 MB). */
	private static final int COPY_PIECE_FLOATS = 256 * 1024;

	/**
	 * Every batch's instance data into the mapped buffer, at its place. With
	 * thousands of entities that's megabytes a frame: then in pieces, on the
	 * helper threads (each writes its own range).
	 */
	private void copyInstances(ByteBuffer target, long texels) {
		java.nio.FloatBuffer floats = target.asFloatBuffer();
		if (texels * 4 < PARALLEL_COPY_FLOATS) {
			for (List<Batch> group : groups) {
				for (Batch batch : group) {
					floats.put(batch.firstTexel * 4, batch.data.array(), 0, batch.data.texels() * 4);
				}
			}
			return;
		}
		List<Runnable> pieces = new ArrayList<>();
		for (List<Batch> group : groups) {
			for (Batch batch : group) {
				float[] source = batch.data.array();
				int length = batch.data.texels() * 4;
				int at = batch.firstTexel * 4;
				for (int from = 0; from < length; from += COPY_PIECE_FLOATS) {
					int start = from;
					int count = Math.min(COPY_PIECE_FLOATS, length - from);
					pieces.add(() -> floats.duplicate().put(at + start, source, start, count));
				}
			}
		}
		com.arcticlauncher.polarium.Workers.runAll(pieces);
	}

	private static GpuBuffer ensure(GpuDevice device, @Nullable GpuBuffer buffer, long size, int usage, String label) {
		if (buffer != null && !buffer.isClosed() && buffer.size() >= size) {
			return buffer;
		}
		if (buffer != null) {
			buffer.close();
		}
		// Room to grow, so a crowd that changes a little doesn't reallocate every frame.
		long capacity = Math.max(size + size / 2, 64 * 1024);
		return device.createBuffer(() -> label, usage, capacity);
	}

	//#if MC >= 26.3
	private final Drawer drawer = new Drawer();

	/**
	 * A group's batches into the game's own render pass, each one instanced draw set up the way
	 * the game draws its render type (PreparedRenderType.draw): compiled pipeline (the stage's
	 * transparency pipeline in an OIT stage), scissor, default uniforms, dynamic transforms and
	 * textures, plus the instances and the batch's draw data. On 26.4 each batch draws with its
	 * twin compiled for the pass's active subpass; {@link PassGuard#drawGroup} keeps the pass balanced
	 * and never sets a pipeline that doesn't fit it. One per GpuBatches, reused.
	 */
	private static final class Drawer implements PassGuard.Target<Batch, com.mojang.blaze3d.pipeline.CompiledRenderPipeline> {
		private @Nullable RenderPass pass;
		private net.minecraft.client.renderer.oit.@Nullable OitStage stage;
		private @Nullable GpuBuffer instances;
		private @Nullable GpuBuffer draws;
		private RenderSystem.@Nullable AutoStorageIndexBuffer indices;
		//#if MC >= 26.4
		private com.mojang.renderpearl.api.pipeline.RenderPassLayout.@Nullable Subpass active;
		//#endif

		void drawInto(RenderPass pass, net.minecraft.client.renderer.oit.@Nullable OitStage stage, GpuBuffer instances, GpuBuffer draws) {
			this.pass = pass;
			this.stage = stage;
			this.instances = instances;
			this.draws = draws;
			this.indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
			//#if MC >= 26.4
			this.active = pass.activeSubpass();
			InstancedPipelines.checkCache();
			InstancedPipelines.noteSubpass(active);
			//#endif
		}

		void done() {
			//#if MC >= 26.4
			active = null;
			//#endif
			pass = null;
			stage = null;
			instances = null;
			draws = null;
			indices = null;
		}

		@Override
		public @Nullable CompiledRenderPipeline compiled(Batch batch) {
			//#if MC >= 26.4
			// The twin's own (async) compile in the subpass it was made for; in any other subpass the
			// twin compiled for it on first use, like the game's own pipeline there (see PassGuard).
			return InstancedPipelines.compiledFor(batch.pipeline, stage, active);
			//#else
			// Never RenderSystem.getCompiledPipeline: on a twin not in the game's cache it waits on the
			// compile, forever if that stalls (crash 596). One not compiled (yet) isn't drawn: the game's
			// pipelines draw entities until their twins are ready (InstancedPipelines.ready).
			PreparedRenderType type = batch.prepared;
			RenderPipeline pipeline = stage != null && type.oitPipelineSet() != null
					? InstancedPipelines.twin(type.oitPipelineSet().getPipeline(stage), batch.mesh.vertexShader)
					: batch.pipeline;
			return InstancedPipelines.compiled(pipeline);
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
			pass.pushDebugGroup(batch.debugLabel);
		}

		@Override
		public void draw(Batch batch, com.mojang.blaze3d.pipeline.CompiledRenderPipeline compiled) {
			PreparedRenderType type = batch.prepared;
			int indexCount = batch.mesh.vertexCount / 4 * 6;
			pass.setPipeline(compiled);
			//#if MC < 26.4
			if (type.scissorState().enabled()) {
				pass.enableScissor(type.scissorState().x(), type.scissorState().y(), type.scissorState().width(), type.scissorState().height());
			}
			//#endif
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", type.dynamicTransforms());
			pass.setUniform("PolariumInstances", instances);
			pass.setUniform("PolariumDraw", draws.slice(batch.drawOffset, 16));
			pass.setVertexBuffer(0, batch.mesh.vertexSlice);
			for (PreparedRenderType.Texture texture : type.textures()) {
				GpuTextureView view = batch.atlas != null && "Sampler0".equals(texture.name()) ? batch.atlas : texture.textureView();
				pass.setUniform(texture.name(), view, texture.sampler());
			}
			pass.setIndexBuffer(indices.getBuffer(indexCount), indices.type());
			pass.drawIndexed(indexCount, batch.instances, 0, 0, 0);
		}

		@Override
		public void close() {
			pass.popDebugGroup();
		}
	}
	//#else
	/**
	 * A group's batches, each one instanced draw set up the way the game draws
	 * its render type, sharing a render pass while they draw to the same target.
	 */
	private static void drawAll(List<Batch> batches, GpuBuffer instances, GpuBuffer draws) {
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		RenderPass pass = null;
		OutputTarget passTarget = null;
		ScissorState passScissor = null;
		RenderPipeline lastPipeline = null;
		GpuBufferSlice lastTransforms = null;
		GpuMesh lastMesh = null;
		try {
			for (Batch batch : batches) {
				PreparedRenderType type = batch.prepared;
				// setPipeline compiles and links a twin the device doesn't hold, on this thread, inside the pass (ARC-J78ZF3: a
				// 26 s freeze). Entities are only captured once their twin is ready and cached, and every frame starts by
				// dropping the ones a reload cleared, so this only skips a batch if the cache was cleared in mid-frame.
				if (!InstancedPipelines.drawable(batch.pipeline)) {
					noteSkipped(batch.mesh);
					continue;
				}
				if (pass == null || type.outputTarget() != passTarget || !sameScissor(type.scissorState(), passScissor)) {
					if (pass != null) {
						pass.close();
					}
					pass = openPass(type, instances);
					passTarget = type.outputTarget();
					passScissor = type.scissorState();
					lastPipeline = null;
					lastTransforms = null;
					lastMesh = null;
				}
				int indexCount = batch.mesh.vertexCount / 4 * 6;
				if (batch.pipeline != lastPipeline) {
					pass.setPipeline(batch.pipeline);
					lastPipeline = batch.pipeline;
				}
				GpuBufferSlice transforms = type.dynamicTransforms();
				if (!transforms.equals(lastTransforms)) {
					pass.setUniform("DynamicTransforms", transforms);
					lastTransforms = transforms;
				}
				pass.setUniform("PolariumDraw", draws.slice(batch.drawOffset, 16));
				if (batch.mesh != lastMesh) {
					pass.setVertexBuffer(0, batch.mesh.vertexSlice);
					lastMesh = batch.mesh;
				}
				for (PreparedRenderType.Texture texture : type.textures()) {
					GpuTextureView view = batch.atlas != null && "Sampler0".equals(texture.name()) ? batch.atlas : texture.textureView();
					pass.bindTexture(texture.name(), view, texture.sampler());
				}
				pass.setIndexBuffer(indices.getBuffer(indexCount), indices.type());
				pass.drawIndexed(indexCount, batch.instances, 0, 0, 0);
			}
		} finally {
			if (pass != null) {
				pass.close();
			}
		}
	}

	private static int skipped;

	/**
	 * A batch (of {@code what}) that wasn't drawn this frame because its twin isn't compiled and cached (26.2): the game
	 * doesn't draw it instead, so it is missing for the frame. Logged the first time and then every 1000th, never per frame.
	 */
	static void noteSkipped(Object what) {
		if (skipped++ % 1000 == 0) {
			org.slf4j.LoggerFactory.getLogger("Polarium").warn(
					"Polarium: skipped a batch of {} (skip #{}): its instanced pipeline was not compiled and cached (the game's pipeline cache "
							+ "was cleared after it was captured); it compiles again off the render thread and draws once ready", what, skipped);
		}
	}

	/** The game cleared its pipeline caches (26.2 only; GpuDeviceClearMixin): compiled twins are gone, crowds are recorded again. */
	public static void pipelineCacheCleared() {
		InstancedPipelines.cacheCleared();
	}

	/**
	 * Start of every frame (render thread, before anything is captured or any pass opens), 26.2 only: twins the
	 * game's pipeline cache dropped (reload) are noted and compiled again, so nothing captured this frame uses one.
	 */
	public static void beginFrame() {
		InstancedPipelines.beginFrame();
	}

	/** Once the frame's submits are prepared and before any pass opens (26.2 only): this frame's one queued twin link. */
	public static void compileQueued() {
		InstancedPipelines.compileQueued();
	}

	private static RenderPass openPass(PreparedRenderType type, GpuBuffer instances) {
		RenderTarget target = type.outputTarget().getRenderTarget();
		GpuTextureView color = RenderSystem.outputColorTextureOverride != null
				? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
		GpuTextureView depth = target.useDepth
				? (RenderSystem.outputDepthTextureOverride != null ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView())
				: null;
		RenderPass pass = RenderSystem.getDevice().createCommandEncoder()
				.createRenderPass(() -> "Polarium instanced entities", color, Optional.empty(), depth, OptionalDouble.empty());
		if (type.scissorState().enabled()) {
			pass.enableScissor(type.scissorState().x(), type.scissorState().y(), type.scissorState().width(), type.scissorState().height());
		}
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("PolariumInstances", instances);
		return pass;
	}
	//#endif

	/** The frame's draws are done: get ready for the next. */
	@Override
	public void endFrame() {
		int entities = 0;
		int draws = 0;
		for (List<Batch> group : groups) {
			for (Batch batch : group) {
				entities += batch.instances;
			}
			draws += group.size();
			spare.addAll(group);
		}
		report(entities, draws);
		if (uploaded && activeSlot >= 0) {
			fences.mark(activeSlot);
		}
		activeSlot = -1;
		afterFrame.run();
		if (ShaderPacks.paused()) {
			// Nothing is drawn from them while a shader pack is on; made again when it's off.
			for (int slot = 0; slot < MAX_SLOTS; slot++) {
				instanceBuffers[slot] = closed(instanceBuffers[slot]);
				drawBuffers[slot] = closed(drawBuffers[slot]);
			}
		}
		groups.clear();
		prepared.clear();
		current = null;
		uploaded = false;
		frame++;
		if (frame % MESH_IDLE_FRAMES == 0) {
			evictIdleMeshes.run();
		}
	}

	/** Every ten seconds or so, how many entities took how many draws (for checking batching works). */
	private void report(int entities, int draws) {
		String what = label;
		long now = System.nanoTime();
		if (com.arcticlauncher.polarium.Timeline.REPORTS && entities > 0 && now - lastReport > REPORT_NANOS) {
			lastReport = now;
			LOG.info("Polarium: {} {} in {} GPU draws this frame", entities, what, draws);
		}
	}


	/** Free the meshes in {@code meshes} not drawn for a while. */
	static void evictIdle(Map<?, ? extends GpuMesh> meshes, long frame) {
		Iterator<? extends GpuMesh> it = meshes.values().iterator();
		while (it.hasNext()) {
			GpuMesh mesh = it.next();
			if (frame - mesh.lastUsedFrame() > MESH_IDLE_FRAMES) {
				mesh.close();
				it.remove();
			}
		}
	}

	/** The GPU path is off for good; never throws (it runs while the game's pass is open). */
	static void disable(String what, Throwable e) {
		if (!disabled) {
			disabled = true;
			try {
				LOG.error("Polarium: {}; models are drawn the game's way from now on", what, e);
			} catch (Throwable ignored) {
				// A broken logger must not take the frame down with it.
			}
		}
	}

	/** Logged once, so it's clear in the log which path entities take. */
	public static void announce() {
		if (!announced) {
			announced = true;
			LOG.info(ShaderPacks.cantAsk() ? "Polarium: a shaders mod is installed; entity models stay on the game's renderer"
					: ShaderPacks.installed() && !MODEL_MOD
					? "Polarium: a shaders mod is installed; entity models are drawn on the GPU while no shader pack is on"
					: MODEL_MOD ? "Polarium: a mod that changes entity models is installed; they stay on the game's renderer"
					: "Polarium: entity models drawn on the GPU");
		}
	}

	/**
	 * The mod that keeps entity models off the GPU for the whole session, by
	 * its name (null: none). Shown to the player once (see StepAsideNoticeMixin).
	 * A shaders mod isn't one: it only pauses the GPU path while a pack is on.
	 */
	public static @Nullable String steppedAsideFor() {
		for (String id : MODEL_MOD ? new String[] {"entity_model_features", "figura"} : new String[0]) {
			var mod = FabricLoader.getInstance().getModContainer(id);
			if (mod.isPresent()) {
				return mod.get().getMetadata().getName();
			}
		}
		return null;
	}

	private static boolean loaded(String... ids) {
		for (String id : ids) {
			if (FabricLoader.getInstance().isModLoaded(id)) {
				return true;
			}
		}
		return false;
	}
}
//#endif
