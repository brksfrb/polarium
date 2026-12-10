package com.arcticlauncher.polarium;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Whether a shader pack is drawing the world right now. A shaders mod (Iris,
 * Oculus) replaces the entity pipelines with the pack's own while a pack is
 * on, so Polarium's GPU drawing pauses for exactly that long: with the mod
 * installed and no pack on, the game's pipelines are untouched and it stays
 * on.
 *
 * The mod is asked through its public API, found by name (no dependency on
 * it): {@code IrisApi.getInstance().isShaderPackInUse()}. Asked once a frame
 * ({@link #frame}), before anything of the frame is made, so a frame is
 * drawn one way or the other and never half of each. If the mod can't be
 * asked, a pack counts as on (as before: entity models stay on the game's
 * renderer).
 *
 * Without a shaders mod nothing is ever asked and {@link #paused} is a
 * constant false.
 */
public final class ShaderPacks {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final String[] MOD_IDS = {"iris", "oculus"};
	private static final boolean INSTALLED = installedMod() != null;
	/** The API by its names over the years: Iris 1.7 and later, then Iris up to 1.6 (and Oculus builds of that age). */
	static final String[] API = {"net.irisshaders.iris.api.v0.IrisApi", "net.coderbot.iris.api.v0.IrisApi"};
	/** Its implementation, where the interface has no {@code getInstance} to hand it out. */
	static final String[] API_IMPL = {"net.irisshaders.iris.apiimpl.IrisApiV0Impl", "net.coderbot.iris.apiimpl.IrisApiV0Impl"};
	/** The mod's main class: the pack it has loaded, known before the first frame is drawn with it. */
	static final String[] MAIN = {"net.irisshaders.iris.Iris", "net.coderbot.iris.Iris"};

	/** Until first asked, a pack counts as on. */
	private static volatile boolean paused = INSTALLED;
	private static boolean asked;
	private static volatile boolean failed;
	private static Probe probe;
	private static volatile int pauses;

	private ShaderPacks() {}

	/** Whether a shaders mod is installed at all (a pack may or may not be on). */
	public static boolean installed() {
		return INSTALLED;
	}

	/** GPU drawing is paused: a shader pack is on (or the shaders mod couldn't be asked). */
	public static boolean paused() {
		return INSTALLED && paused;
	}

	/** Paused because the shaders mod couldn't be asked, for the rest of the session (a pack may not be on at all). */
	public static boolean cantAsk() {
		return failed;
	}

	/** How many times a pack came on this session (each time is news for the player, see StepAsideNoticeMixin). */
	public static int pauses() {
		return pauses;
	}

	/** The shaders mod's name, for messages (null: none installed). */
	public static String modName() {
		String id = installedMod();
		return id == null ? null : FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getName()).orElse(id);
	}

	/** A frame starts (render thread, before any of it is extracted or drawn): ask once, for the whole frame. */
	public static void frame() {
		if (INSTALLED) {
			set(ask());
		}
	}

	/**
	 * Just before drawing: true if GPU drawing is paused, asking again if it
	 * wasn't at the frame's start. A pack that came on since (the shaders mod
	 * makes its pipeline when the level is first drawn) must not be drawn
	 * into with the game's pipelines.
	 */
	public static boolean pausedNow() {
		if (!INSTALLED) {
			return false;
		}
		if (!paused && ask()) {
			set(true);
		}
		return paused;
	}

	private static void set(boolean on) {
		if (asked && on == paused) {
			return;
		}
		boolean first = !asked;
		asked = true;
		paused = on;
		if (on) {
			pauses++;
			if (!failed) {
				LOG.info("Polarium: a shader pack is on; GPU drawing is paused until it's off (entity models are drawn by the shader pack)");
			}
		} else {
			LOG.info(first ? "Polarium: {} is installed with no shader pack on; GPU drawing stays on"
					: "Polarium: the shader pack is off; GPU drawing is back on", modName());
		}
	}

	private static boolean ask() {
		if (failed) {
			return true;
		}
		try {
			if (probe == null) {
				probe = Probe.find(ShaderPacks.class.getClassLoader(), API, API_IMPL, MAIN);
			}
			return probe.packOn();
		} catch (Throwable e) {
			failed = true;
			LOG.warn("Polarium: can't ask {} whether a shader pack is on; entity models stay on the game's renderer", modName(), e);
			return true;
		}
	}

	private static String installedMod() {
		for (String id : MOD_IDS) {
			try {
				if (FabricLoader.getInstance().isModLoaded(id)) {
					return id;
				}
			} catch (Throwable e) {
				// No loader (unit tests): no shaders mod.
				return null;
			}
		}
		return null;
	}

	/** The shaders mod's own answers, as method handles looked up once. */
	static final class Probe {
		/** {@code boolean isShaderPackInUse()}, bound to the API instance. */
		private final MethodHandle inUse;
		/** {@code Optional<?> getCurrentPack()} of the main class (null: this build has none). */
		private final MethodHandle currentPack;

		private Probe(MethodHandle inUse, MethodHandle currentPack) {
			this.inUse = inUse;
			this.currentPack = currentPack;
		}

		/**
		 * A pack is drawing, or is loaded and about to: after a pack is
		 * switched on, or on entering a world, the mod makes its pipeline when
		 * the level is next drawn, and until then its API still says no.
		 */
		boolean packOn() throws Throwable {
			if ((boolean) inUse.invokeExact()) {
				return true;
			}
			return currentPack != null && ((Optional<?>) currentPack.invokeExact()).isPresent();
		}

		/** Throws if the API isn't there under any of its names (the caller then treats a pack as on). */
		static Probe find(ClassLoader loader, String[] apis, String[] impls, String[] mains) throws ReflectiveOperationException {
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			ReflectiveOperationException last = null;
			for (int i = 0; i < apis.length; i++) {
				try {
					Class<?> api = Class.forName(apis[i], true, loader);
					Object instance = instance(lookup, api, impls[i], loader);
					MethodHandle inUse = lookup.findVirtual(api, "isShaderPackInUse", MethodType.methodType(boolean.class))
							.bindTo(instance).asType(MethodType.methodType(boolean.class));
					return new Probe(inUse, currentPack(lookup, mains[i], loader));
				} catch (ReflectiveOperationException e) {
					last = e;
				}
			}
			throw last != null ? last : new ClassNotFoundException("no shaders API named");
		}

		private static Object instance(MethodHandles.Lookup lookup, Class<?> api, String impl, ClassLoader loader)
				throws ReflectiveOperationException {
			Object instance;
			try {
				instance = api.getMethod("getInstance").invoke(null);
			} catch (NoSuchMethodException e) {
				instance = Class.forName(impl, true, loader).getField("INSTANCE").get(null);
			}
			if (!api.isInstance(instance)) {
				throw new ClassNotFoundException(api.getName() + " has no instance");
			}
			return instance;
		}

		/** Not part of the API, so optional: without it, {@link ShaderPacks#pausedNow} still catches the pack at the first draw. */
		private static MethodHandle currentPack(MethodHandles.Lookup lookup, String main, ClassLoader loader) {
			try {
				return lookup.findStatic(Class.forName(main, false, loader), "getCurrentPack", MethodType.methodType(Optional.class))
						.asType(MethodType.methodType(Optional.class));
			} catch (ReflectiveOperationException | LinkageError e) {
				return null;
			}
		}
	}
}
