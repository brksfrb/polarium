package com.arcticlauncher.polarium;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Which entity renderers may make their render states on Polarium's helper
 * threads: an allowlist. Only Minecraft's own renderers, and only while no
 * other mod has put code of its own in them where a state is made:
 *
 * <ul>
 * <li>the renderer and every class above it, up to the game's base
 * renderer, are Minecraft's ({@code net.minecraft.}): a mod's renderer, or a
 * mod's subclass of a vanilla one, is out;</li>
 * <li>no other mod's mixin in any of those classes does more than hook the
 * methods that draw ({@code submit…}, {@code render…}), which run on the
 * render thread anyway. Anything else (an inject, redirect, wrap or
 * overwrite of extractRenderState or of anything else, a method added under
 * a name the game might call, a target that can't be read) puts the
 * renderer out.</li>
 * </ul>
 *
 * The mixins applied to a class are read from Mixin's class info; when that
 * can't be read, a class with methods merged in by another mod's mixin
 * ({@code @MixinMerged}) is out. Everything that isn't let in has its states
 * made on the render thread, as the game does. Each renderer class is
 * looked at once (on the render thread) and the answer kept; helpers only
 * read kept answers.
 */
public final class RendererTrust {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	/** Polarium's own mixins (made for this). */
	private static final String OWN_PACKAGE = "com.arcticlauncher.polarium.";
	private static final String MIXIN_MERGED = "org.spongepowered.asm.mixin.transformer.meta.MixinMerged";
	/**
	 * Other mods' mixins on the living-entity renderers that were read and
	 * found safe on any thread (as of the versions noted), so that the usual
	 * mods don't turn this off for everyone. A new mixin class, or one
	 * renamed, is out until it's looked at.
	 */
	static final java.util.Set<String> REVIEWED = java.util.Set.of(
			// Sodium 0.9.4: EntityRenderer.shouldRender also asks its own section visibility (a read).
			"net.caffeinemc.mods.sodium.mixin.features.render.entity.cull.EntityRendererMixin",
			// Entity Culling 1.12.3: adds methods its own culling calls; the game's extraction never does.
			"dev.tr7zw.entityculling.mixin.EntityRendererMixin",
			// TRansition (in Entity Culling): extractRenderState notes the entity on that entity's own state.
			"dev.tr7zw.transition.mixin.EntityRendererMixin",
			// Entity Texture Features 7.2.10: extractRenderState notes the entity on its own state; light override reads
			// its config; the rest hooks submit. The player renderer's hooks are the constructor, renderHand and
			// getTextureLocation, which the game calls only while drawing.
			"traben.entity_texture_features.mixin.mixins.entity.renderer.MixinEntityRenderer",
			"traben.entity_texture_features.mixin.mixins.entity.renderer.MixinPlayerEntityRenderer",
			// Fabric API (rendering v1 27.3.4): a look-up in its armor renderer registry (filled at resource reload),
			// and that renderer's shouldRenderDefaultHeadItem where a mod registered one.
			"net.fabricmc.fabric.mixin.client.rendering.LivingEntityRendererMixin",
			"net.fabricmc.fabric.mixin.client.rendering.HumanoidMobRendererMixin");

	/** Mixins applied to a class, as their class names and nodes; null if Mixin can't say. */
	public interface Applied {
		List<Applied.Mixin> of(Class<?> type);

		record Mixin(String className, ClassNode node) {}
	}

	private final Class<?> base;
	private final Class<?> root;
	private final Applied applied;
	private final String vanilla;
	private final Map<Class<?>, Boolean> decided = new ConcurrentHashMap<>();
	/** The last renderer class asked about, and the answer: a crowd is mostly one kind of entity. */
	private volatile Last last = new Last(Void.class, false);

	private record Last(Class<?> type, boolean trusted) {}

	/**
	 * @param base the renderers that may be trusted at all (LivingEntityRenderer)
	 * @param root the game's base renderer (EntityRenderer): the classes from a renderer up to this one are looked at
	 */
	public RendererTrust(Class<?> base, Class<?> root, Applied applied) {
		this(base, root, applied, "net.minecraft.");
	}

	/** {@code vanilla}: the game's package (another one in tests). */
	RendererTrust(Class<?> base, Class<?> root, Applied applied, String vanilla) {
		this.base = base;
		this.root = root;
		this.applied = applied;
		this.vanilla = vanilla;
	}

	/** Any thread: the kept answer, or null if this class hasn't been looked at yet (then: not on a helper). */
	public Boolean known(Class<?> type) {
		Last known = last;
		if (known.type == type) {
			return known.trusted;
		}
		Boolean trusted = decided.get(type);
		if (trusted != null) {
			last = new Last(type, trusted);
		}
		return trusted;
	}

	/** Render thread: whether this renderer class may make states on the helpers (looked at once, then kept). */
	public boolean decide(Class<?> type) {
		Boolean known = known(type);
		if (known != null) {
			return known;
		}
		boolean trusted;
		try {
			trusted = check(type);
		} catch (Throwable e) {
			LOG.debug("Polarium: couldn't look at {}; its entity states are made on the render thread", type.getName(), e);
			trusted = false;
		}
		decided.put(type, trusted);
		last = new Last(type, trusted);
		if (!trusted && type.getName().startsWith(vanilla)) {
			LOG.debug("Polarium: {} has another mod's code in it; its entity states are made on the render thread", type.getName());
		}
		return trusted;
	}

	private boolean check(Class<?> type) {
		if (!base.isAssignableFrom(type) || !root.isAssignableFrom(type)) {
			return false;
		}
		for (Class<?> c = type; ; c = c.getSuperclass()) {
			if (c == null || !c.getName().startsWith(vanilla) || touched(c)) {
				return false;
			}
			if (c == root) {
				return true;
			}
		}
	}

	/** Whether another mod's mixin put code in this class that may run while a state is made. */
	private boolean touched(Class<?> type) {
		java.util.Set<String> merged = mergedMixins(type);
		List<Applied.Mixin> mixins;
		try {
			mixins = applied.of(type);
		} catch (Throwable e) {
			mixins = null;
		}
		if (mixins == null) {
			// Mixin's records out of reach: any other mod's merged method keeps it out.
			for (String mixin : merged) {
				if (!ours(mixin) && !REVIEWED.contains(mixin)) {
					return true;
				}
			}
			return false;
		}
		java.util.Set<String> listed = new java.util.HashSet<>();
		for (Applied.Mixin mixin : mixins) {
			listed.add(mixin.className());
			if (ours(mixin.className()) || REVIEWED.contains(mixin.className())) {
				continue;
			}
			if (mixin.node() == null || !drawOnly(mixin.node())) {
				return true;
			}
		}
		// Merged code no listed mixin accounts for: don't guess.
		for (String mixin : merged) {
			if (!ours(mixin) && !listed.contains(mixin)) {
				return true;
			}
		}
		return false;
	}

	private static boolean ours(String mixin) {
		return mixin.startsWith(OWN_PACKAGE);
	}

	/** Whether another mod's mixin merged methods into this class (Mixin marks them {@code @MixinMerged}). */
	static boolean foreignMerged(Class<?> type) {
		for (String mixin : mergedMixins(type)) {
			if (!ours(mixin)) {
				return true;
			}
		}
		return false;
	}

	/** The mixins that merged methods into this class, by the {@code @MixinMerged} on them ("?" for one that can't be read). */
	private static java.util.Set<String> mergedMixins(Class<?> type) {
		java.util.Set<String> mixins = new java.util.HashSet<>();
		for (Method method : type.getDeclaredMethods()) {
			for (java.lang.annotation.Annotation annotation : method.getDeclaredAnnotations()) {
				if (annotation.annotationType().getName().equals(MIXIN_MERGED)) {
					try {
						mixins.add(String.valueOf(annotation.annotationType().getMethod("mixin").invoke(annotation)));
					} catch (ReflectiveOperationException | RuntimeException e) {
						mixins.add("?");
					}
				}
			}
		}
		return mixins;
	}

	/** Annotations that only declare, add nothing that runs, or make accessors other code calls. */
	private static final List<String> HARMLESS = List.of(
			"Lorg/spongepowered/asm/mixin/Shadow;",
			"Lorg/spongepowered/asm/mixin/Unique;",
			"Lorg/spongepowered/asm/mixin/gen/Accessor;",
			"Lorg/spongepowered/asm/mixin/gen/Invoker;");

	/**
	 * Whether everything this mixin adds to a renderer only runs while it
	 * draws: every hook's target is a {@code submit…} or {@code render…}
	 * method (or a constructor), and it adds no other method a state's making
	 * might call. Unknown or unreadable means no.
	 */
	static boolean drawOnly(ClassNode mixin) {
		for (MethodNode method : mixin.methods) {
			if ((method.access & Opcodes.ACC_SYNTHETIC) != 0 || method.name.equals("<init>") || method.name.equals("<clinit>")) {
				// Lambdas run from the hooks they belong to; a mixin's field initializers run where the renderer is made.
				continue;
			}
			List<AnnotationNode> annotations = new ArrayList<>();
			if (method.visibleAnnotations != null) {
				annotations.addAll(method.visibleAnnotations);
			}
			if (method.invisibleAnnotations != null) {
				annotations.addAll(method.invisibleAnnotations);
			}
			boolean harmless = false;
			boolean hook = false;
			for (AnnotationNode annotation : annotations) {
				if (HARMLESS.contains(annotation.desc)) {
					harmless = true;
					continue;
				}
				List<String> targets = targets(annotation);
				if (targets == null) {
					continue;
				}
				hook = true;
				if (targets.isEmpty()) {
					// A target given some other way (@Desc): can't tell.
					return false;
				}
				for (String target : targets) {
					if (!drawing(targetName(target))) {
						return false;
					}
				}
			}
			if (hook || harmless) {
				continue;
			}
			// Overwrite, or a plain method merged in: it takes (or may take) the place of the game's one of that name.
			if (!drawing(method.name)) {
				return false;
			}
		}
		return true;
	}

	/** An injector's {@code method} targets; empty if it has a {@code target} instead; null if it's not one. */
	private static List<String> targets(AnnotationNode annotation) {
		if (annotation.values == null) {
			return annotation.desc.contains("/injection/") || annotation.desc.contains("/injector/") ? List.of() : null;
		}
		List<String> methods = null;
		boolean other = false;
		for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
			String key = (String) annotation.values.get(i);
			Object value = annotation.values.get(i + 1);
			if (key.equals("method")) {
				methods = new ArrayList<>();
				if (value instanceof List<?> list) {
					for (Object o : list) {
						methods.add(String.valueOf(o));
					}
				} else {
					methods.add(String.valueOf(value));
				}
			} else if (key.equals("target") && !(value instanceof String)) {
				other = true;
			}
		}
		if (methods != null) {
			return methods;
		}
		if (other || annotation.desc.contains("/injection/") || annotation.desc.contains("/injector/")) {
			return List.of();
		}
		return null;
	}

	/** The method name in a target selector ({@code Lowner;name(desc)ret}, {@code name(desc)}, {@code name}); null if it's a pattern. */
	static String targetName(String selector) {
		String s = selector.trim();
		if (s.isEmpty() || s.startsWith("/") || s.startsWith("@") || s.contains("*")) {
			return null;
		}
		if (s.startsWith("L")) {
			int semi = s.indexOf(';');
			if (semi >= 0 && semi < s.indexOf('(') || semi >= 0 && s.indexOf('(') < 0) {
				s = s.substring(semi + 1);
			}
		}
		int end = s.length();
		for (char stop : new char[] {'(', ':', ' '}) {
			int at = s.indexOf(stop);
			if (at >= 0 && at < end) {
				end = at;
			}
		}
		s = s.substring(0, end);
		return s.isEmpty() ? null : s;
	}

	/** Methods that only draw (on the render thread), and constructors. */
	static boolean drawing(String name) {
		return name != null && (name.startsWith("submit") || name.startsWith("render") || name.equals("<init>") || name.equals("<clinit>"));
	}

	/** The mixins targeting a class, as Mixin keeps them (see {@link MixinsOn}; null if it can't be had). */
	public static final Applied MIXIN = type -> {
		java.util.Set<org.spongepowered.asm.mixin.extensibility.IMixinInfo> set = MixinsOn.of(type.getName());
		if (set == null) {
			return null;
		}
		List<Applied.Mixin> mixins = new ArrayList<>();
		for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : List.copyOf(set)) {
			ClassNode node;
			try {
				node = mixin.getClassNode(0);
			} catch (Throwable e) {
				node = null;
			}
			mixins.add(new Applied.Mixin(mixin.getClassName(), node));
		}
		return mixins;
	};

	/** For tests: mixins given by class. */
	static Applied of(Function<Class<?>, List<Applied.Mixin>> lookup) {
		return lookup::apply;
	}
}
