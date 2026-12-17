//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

//#if MC >= 26.4
import com.arcticlauncher.polarium.mixin.RenderSetupAccess;
import com.arcticlauncher.polarium.mixin.RenderTypeAccess;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.oit.OitStage;
//#endif
//#if MC >= 26.3
import com.mojang.blaze3d.pipeline.PipelineCache;
//#endif
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.PolygonMode;
import com.mojang.blaze3d.shaders.UniformType;
//#if MC >= 26.3
import com.mojang.blaze3d.shaders.ShaderType;
//#endif
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * For each of Minecraft's entity pipelines, a twin that differs only in its
 * vertex shader and vertex data: same fragment shader and defines, blending,
 * depth, culling and textures, so pixels come out the same.
 */
final class InstancedPipelines {
	/** Instanced meshes: where each draw's entities start, and every entity's data. */
	static final BindGroupLayout INSTANCES = BindGroupLayout.builder()
			.withUniform("PolariumDraw", UniformType.UNIFORM_BUFFER)
			.withUniform("PolariumInstances", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
			.build();
	/** Streams whose vertices name their own entity: only the entities' data. */
	static final BindGroupLayout ENTITY_DATA = BindGroupLayout.builder()
			.withUniform("PolariumInstances", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
			.build();
	//#if MC >= 26.4
	/** RenderPearl compiles for a specific subpass. Use the same key as the game's cache. */
	private static final Map<PipelineCache.Key, Map<Identifier, Twin>> TWINS = new ConcurrentHashMap<>();
	//#else
	/** Twins by original pipeline (identity: RenderPipeline doesn't override equals), then by vertex shader. */
	private static final Map<RenderPipeline, Map<Identifier, Twin>> TWINS = new ConcurrentHashMap<>();
	//#endif
	/** The same twins by their own pipeline, for drawing with them. */
	private static final Map<RenderPipeline, Twin> BY_PIPELINE = new ConcurrentHashMap<>();
	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Polarium");
	private static @Nullable Constructor<RenderPipeline> constructor;

	/** A twin pipeline and its compile, which nothing ever waits on (see {@link AsyncCompile}). */
	private static final class Twin {
		final RenderPipeline pipeline;
		final AsyncCompile<CompiledRenderPipeline> compile;
		/** Other twins it can't draw without (26.3: its transparency stages' twins). */
		volatile List<Twin> alsoNeeds = List.of();
		/** Couldn't be compiled for a subpass it had to draw in (see {@link #unfit}): the game draws its render type from then on. */
		volatile boolean broken;
		//#if MC >= 26.4
		/** The subpass it is compiled for. */
		final Subpass subpass;
		/** Compiled for the other subpasses it was drawn in (see {@link #compiledFor}). Render thread. */
		final PassGuard.Variants<Subpass, CompiledRenderPipeline> variants = new PassGuard.Variants<>();
		/** Compiles it for another subpass exactly like the game compiles its own pipelines on first use in a pass. */
		final PassGuard.Compiler<Subpass, CompiledRenderPipeline> variantCompiler;
		//#endif

		//#if MC >= 26.4
		Twin(RenderPipeline original, RenderPipeline pipeline, Subpass subpass) {
		//#else
		Twin(RenderPipeline original, RenderPipeline pipeline) {
		//#endif
			this.pipeline = pipeline;
			//#if MC >= 26.4
			this.subpass = subpass;
			this.variantCompiler = new PassGuard.Compiler<>() {
				@Override
				public @Nullable CompiledRenderPipeline compile(Subpass other) {
					// PreparedRenderType.draw's own call: the game's cache, compiling now if it hasn't yet.
					return RenderSystem.getCompiledPipelineNullable(pipeline, other);
				}

				@Override
				public boolean isClosed(CompiledRenderPipeline compiled) {
					return compiled.isClosed();
				}
			};
			//#endif
			this.compile = new AsyncCompile<>(new AsyncCompile.Compiler<>() {
				//#if MC >= 26.3
				private PipelineCache cache;

				@Override
				public CompletableFuture<Supplier<CompiledRenderPipeline>> start() {
					cache = activeCache();
					return ((PipelineShaders) cache).polarium$compile(source ->
							//#if MC >= 26.4
							RenderSystem.getPipelineBuilder().compilePipeline(pipeline, subpass, source, net.minecraft.util.Util.backgroundExecutor()))
							//#else
							RenderSystem.getDevice().compilePipeline(pipeline, source, net.minecraft.util.Util.backgroundExecutor()))
							//#endif
							.thenApply(pending -> pending::finishCompile);
				}

				@Override
				public boolean isCurrent() {
					return cache == activeCache();
				}

				@Override
				public void publish(CompiledRenderPipeline compiled) {
					//#if MC >= 26.4
					cache.insert(new PipelineCache.Key(pipeline, subpass), compiled);
					//#else
					cache.insert(pipeline, compiled);
					//#endif
				}

				@Override
				public void discard(CompiledRenderPipeline compiled) {
					compiled.close();
				}
				//#else
				@Override
				public CompletableFuture<Supplier<CompiledRenderPipeline>> start() {
					return InstancedPipelines.start(pipeline);
				}
				//#endif

				@Override
				public boolean isClosed(CompiledRenderPipeline compiled) {
					//#if MC >= 26.3
					return compiled.isClosed();
					//#else
					return false;
					//#endif
				}
			}, e -> LOG.warn("Polarium: the GPU couldn't compile its version of {}; the game draws it its own way from now on",
					original.getLocation(), e));
		}

		/** Compiled and ready, with everything it also needs; on the render thread, moves the compiles along first. */
		boolean ready() {
			if (broken) {
				return false;
			}
			boolean renderThread = RenderSystem.isOnRenderThread();
			boolean ready = (renderThread ? compile.advance() : compile.ready()) != null;
			for (Twin other : alsoNeeds) {
				ready &= !other.broken && (renderThread ? other.compile.advance() : other.compile.ready()) != null;
			}
			return ready;
		}
	}

	private InstancedPipelines() {}

	static RenderPipeline pipeline(RenderType type) {
		//#if MC >= 26.4
		return ((RenderTypeAccess) type).polarium$pipeline();
		//#else
		return type.pipeline();
		//#endif
	}

	static RenderPipeline pipeline(PreparedRenderType type) {
		//#if MC >= 26.4
		return type.pipelineProvider().apply(null);
		//#else
		return type.pipeline();
		//#endif
	}

	private static final Identifier GLINT_SHADER = Identifier.withDefaultNamespace("core/glint");

	/** Whether this pipeline is one of the game's pipelines for {@code vertexShader} (whose instanced twin Polarium has). */
	static boolean supports(RenderPipeline pipeline, Identifier vertexShader) {
		VertexFormat binding = pipeline.getVertexFormatBinding(0);
		return vertexShader.equals(vertexShader(pipeline))
				&& pipeline.getPrimitiveTopology() == PrimitiveTopology.QUADS
				&& (DefaultVertexFormat.ENTITY.equals(binding)
						|| (GLINT_SHADER.equals(vertexShader) && DefaultVertexFormat.POSITION_TEX.equals(binding)));
	}

	static RenderPipeline twin(RenderPipeline original, Identifier vertexShader) {
		return twin(original, vertexShader, ModelMesh.FORMAT, INSTANCES);
	}

	/** {@code original} with this vertex shader, vertex format and extra bind group. */
	static RenderPipeline twin(RenderPipeline original, Identifier vertexShader, VertexFormat format, BindGroupLayout layout) {
		return twin(original, vertexShader, layout, format);
	}

	/**
	 * {@code original} with this vertex shader, extra bind group and these vertex buffers (bindings 0, 1, ...),
	 * made now if new. Not necessarily compiled yet: only build batches with it once {@link #ready} said so,
	 * and draw them with {@link #compiled}.
	 */
	static RenderPipeline twin(RenderPipeline original, Identifier vertexShader, BindGroupLayout layout, VertexFormat... formats) {
		return entry(original, vertexShader, layout, formats).pipeline;
	}

	private static Twin entry(RenderPipeline original, Identifier vertexShader, BindGroupLayout layout, VertexFormat... formats) {
		//#if MC >= 26.4
		return entry(original, vertexShader, RenderPassLayouts.COLOR_DEPTH.subpass(0), layout, formats);
	}

	private static Twin entry(RenderPipeline original, Identifier vertexShader, Subpass subpass, BindGroupLayout layout, VertexFormat... formats) {
		Map<Identifier, Twin> twins = TWINS.computeIfAbsent(new PipelineCache.Key(original, subpass), p -> new ConcurrentHashMap<>());
		//#else
		Map<Identifier, Twin> twins = TWINS.computeIfAbsent(original, p -> new ConcurrentHashMap<>());
		//#endif
		Twin twin = twins.get(vertexShader);
		if (twin == null) {
			twin = twins.computeIfAbsent(vertexShader, shader -> {
				// The pipeline keeps one slot per possible binding: fill ours, clear the rest.
				//#if MC >= 26.3
				VertexFormat[] bindings = original.getVertexFormatBindings().toArray(new VertexFormat[0]);
				//#else
				VertexFormat[] bindings = original.getVertexFormatBindings().clone();
				//#endif
				java.util.Arrays.fill(bindings, null);
				System.arraycopy(formats, 0, bindings, 0, formats.length);
				//#if MC >= 26.4
				Twin made = new Twin(original, create(original, shader, layout, bindings), subpass);
				//#else
				Twin made = new Twin(original, create(original, shader, layout, bindings));
				//#endif
				BY_PIPELINE.put(made.pipeline, made);
				return made;
			});
		}
		return twin;
	}

	/** Moves every twin's compile along (render thread, once a frame): starts new ones, takes finished ones. */
	static void advanceAll() {
		for (Twin twin : BY_PIPELINE.values()) {
			twin.compile.advance();
		}
	}

	/**
	 * Whether {@code original}'s twin with this vertex shader is compiled (with whatever else it
	 * needs): until then the game draws it its own way. Starts its compile if new; never waits.
	 */
	static boolean ready(RenderPipeline original, Identifier vertexShader) {
		Map<Identifier, Twin> twins = TWINS.get(original);
		if (twins != null) {
			Twin twin = twins.get(vertexShader);
			if (twin != null) {
				return twin.ready();
			}
		}
		return ready(original, vertexShader, ModelMesh.FORMAT, INSTANCES);
	}

	static boolean ready(RenderPipeline original, Identifier vertexShader, VertexFormat format, BindGroupLayout layout) {
		Map<Identifier, Twin> twins = TWINS.get(original);
		if (twins != null) {
			Twin twin = twins.get(vertexShader);
			if (twin != null) {
				return twin.ready();
			}
		}
		return ready(original, vertexShader, layout, format);
	}

	static boolean ready(RenderPipeline original, Identifier vertexShader, BindGroupLayout layout, VertexFormat... formats) {
		return entry(original, vertexShader, layout, formats).ready();
	}

	//#if MC >= 26.4
	static RenderPipeline twin(RenderPipeline original, Identifier vertexShader, boolean colorOnly, BindGroupLayout layout, VertexFormat... formats) {
		Subpass subpass = colorOnly ? RenderPassLayouts.COLOR_ONLY.subpass(0) : RenderPassLayouts.COLOR_DEPTH.subpass(0);
		return entry(original, vertexShader, subpass, layout, formats).pipeline;
	}

	/** Like {@link #ready}, supporting COLOR_ONLY (see-through) or COLOR_DEPTH + OIT transparency subpass twins. */
	static boolean readyWithOit(RenderType type, Identifier vertexShader, boolean colorOnly, BindGroupLayout layout, VertexFormat... formats) {
		RenderPipeline pipeline = pipeline(type);
		if (colorOnly) {
			return entry(pipeline, vertexShader, RenderPassLayouts.COLOR_ONLY.subpass(0), layout, formats).ready();
		}
		Twin twin = entry(pipeline, vertexShader, layout, formats);
		if (type.hasBlending() && twin.alsoNeeds.isEmpty()) {
			var setup = ((RenderTypeAccess) type).polarium$state();
			var provider = ((RenderSetupAccess) (Object) setup).polarium$pipelineProvider();
			List<Twin> stages = new ArrayList<>();
			for (OitStage stage : OitStage.values()) {
				RenderPipeline variant = provider.apply(stage);
				if (variant == null) {
					return stages.isEmpty() && twin.ready();
				}
				stages.add(entry(variant, vertexShader, stage.subpass(), layout, formats));
			}
			twin.alsoNeeds = List.copyOf(stages);
		}
		return twin.ready();
	}
	//#endif

	//#if MC >= 26.3 && MC < 26.4
	static void alsoNeedsOit(RenderPipeline original, Identifier vertexShader,
			net.minecraft.client.renderer.oit.OitPipelineSet stages, BindGroupLayout layout, VertexFormat... formats) {
		Twin twin = entry(original, vertexShader, layout, formats);
		if (!twin.alsoNeeds.isEmpty()) {
			return;
		}
		List<Twin> needs = new ArrayList<>();
		for (net.minecraft.client.renderer.oit.OitStage stage : net.minecraft.client.renderer.oit.OitStage.values()) {
			needs.add(entry(stages.getPipeline(stage), vertexShader, layout, formats));
		}
		twin.alsoNeeds = List.copyOf(needs);
	}
	//#endif

	/**
	 * Whether this pipeline is one of the game's for {@code gameShader} and its twin with
	 * {@code twinShader} is ready (see {@link #supports}, {@link #ready}).
	 */
	static boolean usable(RenderType type, Identifier gameShader, Identifier twinShader) {
		RenderPipeline pipeline = pipeline(type);
		if (!supports(pipeline, gameShader)) {
			return false;
		}
		//#if MC >= 26.4
		// Resolve the stages before accepting the first submit. A partially compiled set
		// would make the entity disappear in one or more transparency passes.
		Twin twin = entry(pipeline, twinShader, INSTANCES, ModelMesh.FORMAT);
		if (type.hasBlending() && twin.alsoNeeds.isEmpty()) {
			var setup = ((RenderTypeAccess) type).polarium$state();
			var provider = ((RenderSetupAccess) (Object) setup).polarium$pipelineProvider();
			List<Twin> stages = new ArrayList<>();
			for (OitStage stage : OitStage.values()) {
				RenderPipeline variant = provider.apply(stage);
				if (variant == null) {
					// A non-OIT provider returns null for every stage. Leave partial sets to the game.
					return stages.isEmpty() && twin.ready();
				}
				stages.add(entry(variant, twinShader, stage.subpass(), INSTANCES, ModelMesh.FORMAT));
			}
			twin.alsoNeeds = List.copyOf(stages);
		}
		return twin.ready();
		//#else
		return ready(pipeline, twinShader);
		//#endif
	}

	//#if MC >= 26.3 && MC < 26.4
	/**
	 * {@code original}'s twin also needs its transparency stages' twins to draw: until they compiled
	 * too, {@link #ready} says no for it (and the game draws it); if one never compiles, for good.
	 */
	static void alsoNeedsOit(RenderPipeline original, Identifier vertexShader, net.minecraft.client.renderer.oit.OitPipelineSet stages) {
		Twin twin = entry(original, vertexShader, INSTANCES, ModelMesh.FORMAT);
		if (!twin.alsoNeeds.isEmpty()) {
			return;
		}
		List<Twin> needs = new ArrayList<>();
		for (net.minecraft.client.renderer.oit.OitStage stage : net.minecraft.client.renderer.oit.OitStage.values()) {
			needs.add(entry(stages.getPipeline(stage), vertexShader, INSTANCES, ModelMesh.FORMAT));
		}
		twin.alsoNeeds = List.copyOf(needs);
	}
	//#endif

	//#if MC >= 26.4
	/** Use exactly the stage twins checked before accepting the submit, in OitStage.values() order. */
	static @Nullable CompiledRenderPipeline compiled(RenderPipeline twin, @Nullable OitStage stage) {
		Twin entry = stageTwin(twin, stage);
		return entry != null ? entry.compile.advance() : null;
	}

	/**
	 * The twin {@code twin} (its {@code stage} twin in a transparency stage) compiled for the pass's
	 * {@code active} subpass, as the game does for its own pipeline (PreparedRenderType.draw):
	 * the twin's own compile when the subpass is the one it was made for, otherwise compiled for
	 * {@code active} on first use (a mod's layout like TaCZ's hand stencil, or COLOR_DEPTH for a
	 * see-through tag drawn in the hand / GUI pass) and kept. Null only if it can't be compiled for
	 * {@code active} (the game couldn't draw its own pipeline there either). Render thread; no allocation once compiled.
	 */
	static @Nullable CompiledRenderPipeline compiledFor(RenderPipeline twin, @Nullable OitStage stage, Subpass active) {
		Twin entry = stageTwin(twin, stage);
		if (entry == null) {
			return null;
		}
		CompiledRenderPipeline own = PassGuard.sameSubpass(entry.subpass, active) ? entry.compile.advance() : null;
		return PassGuard.pick(own, active, entry.variants, entry.variantCompiler);
	}

	/** The twin drawn in {@code stage} (null: the twin itself), or null if there's none. */
	private static @Nullable Twin stageTwin(RenderPipeline twin, @Nullable OitStage stage) {
		Twin entry = BY_PIPELINE.get(twin);
		if (entry == null || stage == null) {
			return entry;
		}
		List<Twin> stages = entry.alsoNeeds;
		return stage.ordinal() < stages.size() ? stages.get(stage.ordinal()) : null;
	}

	/** Whether {@code compiled} can be set in a pass whose active subpass is {@code active} (RenderPearl throws on any other). */
	static boolean fits(CompiledRenderPipeline compiled, Subpass active) {
		if (compiled instanceof com.mojang.renderpearl.frontend.FrontendRenderPipeline frontend) {
			return PassGuard.sameSubpass(frontend.subpass(), active);
		}
		return true;
	}

	/**
	 * A batch with {@code twin} couldn't be drawn in {@code active}: its twin couldn't be compiled for
	 * it (where the game's own pipeline couldn't be either). Its render type is left to the game from
	 * the next frame on, so the models aren't lost again; nothing else changes.
	 */
	static void unfit(RenderPipeline twin, @Nullable OitStage stage, Subpass active) {
		Twin entry = stageTwin(twin, stage);
		Twin base = BY_PIPELINE.get(twin);
		boolean wasBroken = base == null || base.broken;
		if (entry != null) {
			entry.broken = true;
		}
		if (base != null) {
			base.broken = true;
		}
		if (!wasBroken) {
			LOG.warn("Polarium: {} couldn't be compiled for render pass {} (subpass {}); the game draws it its own way from now on",
					twin.getLocation(), active.renderPassLayout().name(), active.name());
		}
	}

	private static Object @Nullable [] knownSubpasses;

	/**
	 * Whether {@code active} is one of the game's own subpasses: every subpass of every layout in
	 * RenderPassLayouts (COLOR_ONLY, DEPTH_ONLY, COLOR_DEPTH, WATER_MASK, OIT and its stage subpasses)
	 * and every transparency stage's. Anything else is a layout a mod made (TaCZ's hand stencil);
	 * Polarium draws there too (see {@link #compiledFor}), this only says it is noted once.
	 */
	static boolean knownSubpass(Subpass active) {
		Object[] known = knownSubpasses;
		if (known == null) {
			List<Object> all = new ArrayList<>();
			for (com.mojang.renderpearl.api.pipeline.RenderPassLayout layout : new com.mojang.renderpearl.api.pipeline.RenderPassLayout[] {
					RenderPassLayouts.COLOR_ONLY, RenderPassLayouts.DEPTH_ONLY, RenderPassLayouts.COLOR_DEPTH,
					RenderPassLayouts.WATER_MASK, RenderPassLayouts.OIT}) {
				all.addAll(layout.subpasses());
			}
			all.add(RenderPassLayouts.OIT_DEPTH_BOUNDS_SUBPASS);
			all.add(RenderPassLayouts.OIT_DEPTH_BOUNDS_CULL_SUBPASS);
			all.add(RenderPassLayouts.OIT_TRANSMITTANCE_SUBPASS);
			all.add(RenderPassLayouts.OIT_ACCUMULATE_SUBPASS);
			all.add(RenderPassLayouts.OIT_COMPOSITE_SUBPASS);
			for (OitStage stage : OitStage.values()) {
				all.add(stage.subpass());
			}
			known = all.toArray();
			knownSubpasses = known;
		}
		return PassGuard.isKnown(active, known);
	}

	private static @Nullable Subpass lastForeign;

	/** Notes once per new layout that Polarium draws into a pass a mod opened (for crash reports). Render thread. */
	static void noteSubpass(Subpass active) {
		if (active == lastForeign || knownSubpass(active)) {
			return;
		}
		lastForeign = active;
		LOG.info("Polarium: drawing into render pass {} (subpass {}), compiling its models for it on first use",
				active.renderPassLayout().name(), active.name());
	}
	//#endif

	//#if MC >= 26.3
	/**
	 * The compiled twin to draw with, or null: still compiling, couldn't compile, or freed by a
	 * resource reload (compiling again). Then skip the draw. Render thread; never waits.
	 */
	static @Nullable CompiledRenderPipeline compiled(RenderPipeline twin) {
		Twin entry = BY_PIPELINE.get(twin);
		return entry != null ? entry.compile.advance() : null;
	}

	private static java.lang.reflect.@Nullable Field currentCache;
	private static java.lang.reflect.@Nullable Field fallbackCache;

	/** The cache RenderSystem.getCompiledPipeline looks in first. */
	private static PipelineCache activeCache() {
		try {
			if (currentCache == null || fallbackCache == null) {
				java.lang.reflect.Field current = RenderSystem.class.getDeclaredField("currentPipelineCache");
				java.lang.reflect.Field fallback = RenderSystem.class.getDeclaredField("fallbackPipelineCache");
				current.setAccessible(true);
				fallback.setAccessible(true);
				currentCache = current;
				fallbackCache = fallback;
			}
			Object cache = currentCache.get(null);
			if (cache == null) {
				cache = fallbackCache.get(null);
			}
			if (cache == null) {
				throw new IllegalStateException("no pipeline cache yet");
			}
			return (PipelineCache) cache;
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("can't find the game's pipeline cache", e);
		}
	}

	//#else
	/** 26.2 compiles at once, on this thread (no future to wait on): finished the moment it's started. */
	private static CompletableFuture<Supplier<CompiledRenderPipeline>> start(RenderPipeline twin) {
		CompiledRenderPipeline compiled = RenderSystem.getDevice().precompilePipeline(twin);
		return CompletableFuture.completedFuture(() -> compiled.isValid() ? compiled : null);
	}
	//#endif

	//#if MC < 26.3
	static boolean terrainReady(RenderPipeline original, Identifier shader) {
		return terrainEntry(original, shader).ready();
	}

	static RenderPipeline terrainTwin(RenderPipeline original, Identifier shader) {
		return terrainEntry(original, shader).pipeline;
	}

	private static Twin terrainEntry(RenderPipeline original, Identifier shader) {
		Map<Identifier, Twin> twins = TWINS.computeIfAbsent(original, p -> new ConcurrentHashMap<>());
		Twin twin = twins.get(shader);
		if (twin == null) {
			twin = twins.computeIfAbsent(shader, sh -> {
				VertexFormat[] bindings = original.getVertexFormatBindings().clone();
				Twin made = new Twin(original, create(original, sh, sh, ENTITY_DATA, bindings));
				BY_PIPELINE.put(made.pipeline, made);
				return made;
			});
		}
		return twin;
	}
	//#endif

	private static RenderPipeline create(RenderPipeline original, Identifier vertexShader, BindGroupLayout layout, VertexFormat[] bindings) {
		//#if MC >= 26.3
		return create(original, vertexShader, null, layout, bindings);
		//#else
		return create(original, vertexShader, original.getFragmentShader(), layout, bindings);
		//#endif
	}

	private static RenderPipeline create(RenderPipeline original, Identifier vertexShader, @Nullable Identifier fragmentShader, BindGroupLayout layout, VertexFormat[] bindings) {
		List<BindGroupLayout> layouts = new ArrayList<>(original.getBindGroupLayouts());
		layouts.add(layout);
		Identifier location = Identifier.fromNamespaceAndPath("polarium",
				"instanced/" + original.getLocation().getNamespace() + "/" + original.getLocation().getPath() + "/" + vertexShader.getPath());
		try {
			//#if MC >= 26.3
			java.util.Map<ShaderType, Identifier> shaders = new java.util.EnumMap<>(ShaderType.class);
			shaders.putAll(original.getShaders());
			shaders.put(ShaderType.VERTEX, vertexShader);
			return constructor().newInstance(location, shaders, original.getShaderDefines(), List.copyOf(layouts),
					original.getColorTargetStates().toArray(new ColorTargetState[0]), original.getDepthStencilState(),
					original.getPolygonMode(), original.isCull(), bindings, original.getPrimitiveTopology(),
					//#if MC >= 26.4
					original.pushConstantSize());
					//#else
					original.pushConstantSize(), original.getSortKey());
					//#endif
			//#else
			return constructor().newInstance(location, vertexShader, fragmentShader,
					original.getShaderDefines(), List.copyOf(layouts), original.getColorTargetStates().clone(),
					original.getDepthStencilState(), original.getPolygonMode(), original.isCull(), bindings,
					original.getPrimitiveTopology(), original.getSortKey());
			//#endif
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("can't make an instanced twin of " + original, e);
		}
	}

	/** A pipeline's vertex shader (26.3 keeps the shaders in one map by stage). */
	static @Nullable Identifier vertexShader(RenderPipeline pipeline) {
		//#if MC >= 26.3
		return pipeline.getShaders().get(ShaderType.VERTEX);
		//#else
		return pipeline.getVertexShader();
		//#endif
	}

	/** RenderPipeline's own constructor (the builder can't copy an existing pipeline's settings). */
	@SuppressWarnings("unchecked")
	private static Constructor<RenderPipeline> constructor() throws NoSuchMethodException {
		if (constructor == null) {
			//#if MC >= 26.3
			Constructor<RenderPipeline> found = RenderPipeline.class.getDeclaredConstructor(Identifier.class, java.util.Map.class,
					ShaderDefines.class, java.util.Collection.class, ColorTargetState[].class, DepthStencilState.class,
					//#if MC >= 26.4
					PolygonMode.class, boolean.class, VertexFormat[].class, PrimitiveTopology.class, int.class);
					//#else
					PolygonMode.class, boolean.class, VertexFormat[].class, PrimitiveTopology.class, int.class, int.class);
					//#endif
			//#else
			Constructor<RenderPipeline> found = RenderPipeline.class.getDeclaredConstructor(Identifier.class, Identifier.class,
					Identifier.class, ShaderDefines.class, List.class, ColorTargetState[].class, DepthStencilState.class,
					PolygonMode.class, boolean.class, VertexFormat[].class, PrimitiveTopology.class, int.class);
			//#endif
			found.setAccessible(true);
			constructor = found;
		}
		return constructor;
	}
}
//#endif
