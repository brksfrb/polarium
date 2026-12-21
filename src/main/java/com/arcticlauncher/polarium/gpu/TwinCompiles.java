//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;

/**
 * Compiles Polarium's twin pipelines on 26.2 without the render thread ever running a glCompileShader or
 * glLinkProgram (an Intel driver froze the game for good inside one: ARC-J78ZF3).
 *
 * <p><b>OpenGL.</b> The game's GlDevice compiles on whatever thread asks, in its own pipeline caches (plain
 * maps). Here a hidden GLFW window sharing the game's context gives one worker thread ({@link CompileWorker})
 * a context of its own: GL shader and program objects are shared between such contexts, so the worker
 * compiles and links the twin there, from the very same sources the game would use (read from the device's
 * own ShaderSource on the render thread, defines injected by the game's own GlslPreprocessor) and the same
 * attribute locations ({@link LinkPlan}). Nothing of the device's caches is touched off the render thread.
 * When the link is done the render thread (cheap: no link) wraps the program id as the game's own
 * {@code GlProgram} (uniform and bind group setup is the game's setupBindGroupLayouts) and puts the resulting
 * {@code GlRenderPipeline} in the device's pipeline cache, so setPipeline finds it and compiles nothing.
 *
 * <p><b>Anything else (Vulkan).</b> There is no GL context to share, so the compile stays the game's own
 * ({@code precompilePipeline}) on the render thread, one per frame at the start of the frame
 * ({@link #compileQueued}), never inside a render pass. It isn't a GL link, and isn't moved off the thread.
 *
 * <p>If the second context or the worker can't be had, the twin fails for good and the game draws its
 * entities its own way: nothing is ever compiled on the render thread instead.
 */
final class TwinCompiles {
	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Polarium");
	private static final String GL_DEVICE = "com.mojang.blaze3d.opengl.GlDevice";
	/** A link that runs this long (milliseconds) is noted once: the game isn't waiting for it, its own pipeline draws. */
	private static final long STALLED_MILLIS = 10_000L;

	/** What a compile starts from; later checked again against the then current device and sources. */
	static final class Snapshot {
		final Object backend;
		/** The sources as the game's own compile would take them (null: not a GL device). */
		final @Nullable String vertex;
		final @Nullable String fragment;

		Snapshot(Object backend, @Nullable String vertex, @Nullable String fragment) {
			this.backend = backend;
			this.vertex = vertex;
			this.fragment = fragment;
		}

		boolean gl() {
			return vertex != null;
		}
	}

	private static final CompileQueue<CompiledRenderPipeline> QUEUE = new CompileQueue<>(1);
	/** Bumped each time the game clears its pipeline caches (see CrowdRecipe#due). */
	private static volatile int breaks;
	private static @Nullable CompileWorker worker;
	private static boolean workerFailed;
	private static boolean stallNoted;
	private static @Nullable Field backendField;
	private static @Nullable Field cacheField;
	private static @Nullable Field sourceField;
	private static @Nullable Constructor<GlProgram> programConstructor;

	private TwinCompiles() {}

	static int breaks() {
		return breaks;
	}

	/** The game cleared its pipeline caches (GpuDevice.clearPipelineCache, on a reload): everything compiled is gone. */
	static void cleared() {
		breaks++;
	}

	/** Runs this frame's queued compile of the non-GL path, and notes a stalled link (render thread, before any pass opens). */
	static void compileQueued() {
		QUEUE.runNext();
		CompileWorker w = worker;
		if (w != null && !stallNoted && w.runningMillis() >= STALLED_MILLIS) {
			stallNoted = true;
			LOG.warn("Polarium: the GPU driver has been linking a shader for {} s on the compile thread; the game keeps running and "
					+ "draws those entities its own way until it finishes", w.runningMillis() / 1000);
		}
	}

	// ---- device access (render thread) ----

	private static Object backend() {
		try {
			if (backendField == null) {
				Field field = com.mojang.blaze3d.systems.GpuDevice.class.getDeclaredField("backend");
				field.setAccessible(true);
				backendField = field;
			}
			Object backend = backendField.get(RenderSystem.getDevice());
			if (backend == null) {
				throw new IllegalStateException("no device backend");
			}
			return backend;
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("can't read the device's backend", e);
		}
	}

	/** The backend's pipeline cache (an identity-keyed plain map, render thread only). */
	private static Map<Object, Object> cache(Object backend) {
		try {
			if (cacheField == null || !cacheField.getDeclaringClass().isInstance(backend)) {
				Field field = backend.getClass().getDeclaredField("pipelineCache");
				field.setAccessible(true);
				cacheField = field;
			}
			@SuppressWarnings("unchecked")
			Map<Object, Object> map = (Map<Object, Object>) cacheField.get(backend);
			if (map == null) {
				throw new IllegalStateException("no pipeline cache");
			}
			return map;
		} catch (ReflectiveOperationException | ClassCastException e) {
			throw new IllegalStateException("can't read the device's pipeline cache", e);
		}
	}

	/** Whether the device still holds {@code twin}'s compiled pipeline; false if that can't be told (render thread). */
	static boolean cached(RenderPipeline twin) {
		try {
			return cache(backend()).containsKey(twin);
		} catch (RuntimeException e) {
			return false;
		}
	}

	private static boolean isGl(Object backend) {
		return GL_DEVICE.equals(backend.getClass().getName());
	}

	// ---- starting a compile (render thread) ----

	/**
	 * Reads what a compile needs, here, on the render thread: the device's sources are not safe to read from
	 * the worker. Throws if the twin can't be compiled safely at all (then the game draws its entities).
	 */
	static Snapshot begin(RenderPipeline twin) {
		Object backend = backend();
		cache(backend);
		if (!isGl(backend)) {
			return new Snapshot(backend, null, null);
		}
		return new Snapshot(backend, shaderText(backend, twin, twin.getVertexShader(), ShaderType.VERTEX),
				shaderText(backend, twin, twin.getFragmentShader(), ShaderType.FRAGMENT));
	}

	/** Whether the device and the shaders are still those {@code snapshot} was taken from (a reload changes them). */
	static boolean current(RenderPipeline twin, Snapshot snapshot) {
		try {
			Object backend = backend();
			if (backend != snapshot.backend) {
				return false;
			}
			if (!snapshot.gl()) {
				return true;
			}
			return snapshot.vertex.equals(shaderText(backend, twin, twin.getVertexShader(), ShaderType.VERTEX))
					&& snapshot.fragment.equals(shaderText(backend, twin, twin.getFragmentShader(), ShaderType.FRAGMENT));
		} catch (RuntimeException e) {
			return false;
		}
	}

	private static String shaderText(Object backend, RenderPipeline twin, Identifier id, ShaderType type) {
		try {
			if (sourceField == null) {
				Field field = backend.getClass().getDeclaredField("defaultShaderSource");
				field.setAccessible(true);
				sourceField = field;
			}
			ShaderSource source = (ShaderSource) sourceField.get(backend);
			String text = source.get(id, type);
			if (text == null) {
				throw new IllegalStateException("no " + type.getName() + " shader source for " + id);
			}
			ShaderDefines defines = twin.getShaderDefines();
			return GlslPreprocessor.injectDefines(text, defines);
		} catch (ReflectiveOperationException | ClassCastException e) {
			throw new IllegalStateException("can't read the device's shader sources", e);
		}
	}

	/**
	 * Starts the compile; never waits and never links here. On GL the future completes once the worker has linked,
	 * with a finisher for the render thread; elsewhere it completes when {@link #compileQueued} reaches it.
	 */
	static CompletableFuture<Supplier<CompiledRenderPipeline>> submit(RenderPipeline twin, Snapshot snapshot) {
		if (!snapshot.gl()) {
			return QUEUE.submit(() -> {
				CompiledRenderPipeline compiled = RenderSystem.getDevice().precompilePipeline(twin);
				return compiled.isValid() ? compiled : null;
			});
		}
		CompileWorker w = worker();
		String vertex = snapshot.vertex;
		String fragment = snapshot.fragment;
		List<List<String>> names = new ArrayList<>();
		for (VertexFormat format : twin.getVertexFormatBindings()) {
			if (format == null) {
				names.add(null);
				continue;
			}
			List<String> elements = new ArrayList<>();
			format.getElements().forEach(element -> elements.add(element.name()));
			names.add(elements);
		}
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(names);
		String label = twin.getLocation().toString();
		return w.submit(() -> link(vertex, fragment, bindings, label)).thenApply(program -> () -> finish(twin, program, label));
	}

	// ---- the worker thread ----

	private static CompileWorker worker() {
		if (workerFailed) {
			throw new IllegalStateException("no second GL context for shader compiles");
		}
		CompileWorker w = worker;
		if (w == null) {
			try {
				w = createWorker();
			} catch (RuntimeException | LinkageError e) {
				workerFailed = true;
				LOG.warn("Polarium: can't make a second GL context for compiling shaders off the render thread; "
						+ "instanced entities stay off (the game draws them)", e);
				throw new IllegalStateException("no second GL context for shader compiles", e);
			}
			worker = w;
		}
		return w;
	}

	/** A hidden window sharing the game's GL context (GLFW windows are made on the main/render thread), and the thread that owns it. */
	private static CompileWorker createWorker() {
		if (!RenderSystem.isOnRenderThread()) {
			throw new IllegalStateException("not on the render thread");
		}
		long share = Minecraft.getInstance().getWindow().handle();
		// The game's own context hints (GlBackend.setWindowHints), but invisible.
		GLFW.glfwDefaultWindowHints();
		GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_OPENGL_API);
		GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_NATIVE_CONTEXT_API);
		GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
		GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
		GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
		GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
		GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
		GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE);
		long window;
		try {
			window = GLFW.glfwCreateWindow(1, 1, "Polarium shader compiler", 0L, share);
		} finally {
			// Hints only matter when a window is made; leave none of ours behind.
			GLFW.glfwDefaultWindowHints();
		}
		if (window == 0L) {
			throw new IllegalStateException("glfwCreateWindow for the shared context failed");
		}
		LOG.info("Polarium: compiling instanced shaders on their own thread (shared GL context)");
		return new CompileWorker("Polarium shader compile", () -> {
			GLFW.glfwMakeContextCurrent(window);
			GL.createCapabilities();
		});
	}

	/** Compiles both shaders and links them, as GlDevice.compileShader and GlProgram.link do; worker thread only. Returns the program id. */
	private static int link(String vertex, String fragment, List<LinkPlan.Binding> bindings, String label) {
		int vs = 0;
		int fs = 0;
		int program = 0;
		boolean linked = false;
		try {
			vs = compileShader(GL20C.GL_VERTEX_SHADER, vertex, "vertex", label);
			fs = compileShader(GL20C.GL_FRAGMENT_SHADER, fragment, "fragment", label);
			program = GL20C.glCreateProgram();
			if (program <= 0) {
				throw new IllegalStateException("glCreateProgram returned " + program);
			}
			for (LinkPlan.Binding binding : bindings) {
				GL20C.glBindAttribLocation(program, binding.location(), binding.name());
			}
			GL20C.glAttachShader(program, vs);
			GL20C.glAttachShader(program, fs);
			GL20C.glLinkProgram(program);
			int status = GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS);
			String log = GL20C.glGetProgramInfoLog(program, 32768);
			if (status == 0 || log.contains("Failed for unknown reason")) {
				throw new IllegalStateException("couldn't link " + label + ": " + log);
			}
			if (!log.isEmpty()) {
				LOG.info("Info log when linking {}: {}", label, log);
			}
			GL20C.glDetachShader(program, vs);
			GL20C.glDetachShader(program, fs);
			// The render thread uses the program from its own context: make the link visible to it.
			GL11C.glFinish();
			linked = true;
			return program;
		} finally {
			if (vs != 0) {
				GL20C.glDeleteShader(vs);
			}
			if (fs != 0) {
				GL20C.glDeleteShader(fs);
			}
			if (!linked && program > 0) {
				GL20C.glDeleteProgram(program);
			}
		}
	}

	private static int compileShader(int type, String source, String kind, String label) {
		int shader = GL20C.glCreateShader(type);
		if (shader == 0) {
			throw new IllegalStateException("glCreateShader failed for " + label);
		}
		boolean ok = false;
		try {
			GL20C.glShaderSource(shader, source);
			GL20C.glCompileShader(shader);
			if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == 0) {
				throw new IllegalStateException("couldn't compile the " + kind + " shader of " + label + ": "
						+ GL20C.glGetShaderInfoLog(shader, 32768).trim());
			}
			ok = true;
			return shader;
		} finally {
			if (!ok) {
				GL20C.glDeleteShader(shader);
			}
		}
	}

	// ---- finishing (render thread) ----

	/** Makes the game's pipeline of a linked program: no GL link here, only uniform and bind group lookups, as the game does after linking. */
	private static @Nullable CompiledRenderPipeline finish(RenderPipeline twin, int programId, String label) {
		GlProgram program;
		try {
			if (programConstructor == null) {
				Constructor<GlProgram> constructor = GlProgram.class.getDeclaredConstructor(int.class, String.class);
				constructor.setAccessible(true);
				programConstructor = constructor;
			}
			program = programConstructor.newInstance(programId, label);
		} catch (ReflectiveOperationException | RuntimeException e) {
			GlStateManager.glDeleteProgram(programId);
			throw new IllegalStateException("can't wrap the linked program of " + label, e);
		}
		try {
			program.setupBindGroupLayouts(twin.getBindGroupLayouts());
		} catch (IllegalArgumentException e) {
			// The game's own handling (GlDevice.compileProgram): an unusable program.
			LOG.error("Couldn't create the uniforms of {}: {}", label, e.getMessage());
			program.close();
			return null;
		}
		return new GlRenderPipeline(twin, program);
	}

	/** Gives the compiled twin to the device's cache, where setPipeline finds it (render thread). */
	static void publish(RenderPipeline twin, Snapshot snapshot, CompiledRenderPipeline compiled) {
		if (!snapshot.gl()) {
			return;
		}
		Object existing = cache(backend()).putIfAbsent(twin, compiled);
		if (existing != null && existing != compiled) {
			// The game compiled it itself meanwhile: keep that, free ours.
			discard(snapshot, compiled);
		}
	}

	static void discard(Snapshot snapshot, CompiledRenderPipeline compiled) {
		if (snapshot.gl() && compiled instanceof GlRenderPipeline gl) {
			gl.program().close();
		}
	}
}
//#endif
