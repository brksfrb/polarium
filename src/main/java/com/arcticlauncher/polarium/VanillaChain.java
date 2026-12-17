package com.arcticlauncher.polarium;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Whether a class is the game's own all the way up: the class and every
 * class above it, up to {@code root}, are Minecraft's ({@code net.minecraft.})
 * and carry no method another mod's mixin merged in ({@code @MixinMerged}).
 * Entity states are only made on the helpers for entities and renderers that
 * pass (a mod's entity or renderer, or a mod's subclass of the game's, runs
 * that mod's code). Which other mods hook the game's own classes on the way
 * is decided once for all, see {@link ExtractHooks}; the merged-method look
 * here is a second net, for a mixin that decision didn't see.
 *
 * Each class is looked at once (on the render thread) and the answer kept;
 * helpers only read kept answers.
 */
public final class VanillaChain {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final String MIXIN_MERGED = "org.spongepowered.asm.mixin.transformer.meta.MixinMerged";

	private final Class<?> base;
	private final Class<?> root;
	private final String vanilla;
	/** Other mods' mixins already looked at (and found fine) by {@link ExtractHooks}. */
	private final Predicate<String> seen;
	/** Written on the render thread only; helpers read it (no shared field written per look-up). */
	private final Map<Class<?>, Boolean> decided = new ConcurrentHashMap<>();

	/**
	 * @param base the classes that may be trusted at all (LivingEntityRenderer, Entity)
	 * @param root the game's base class (EntityRenderer, Entity): the classes from a class up to this one are looked at
	 */
	public VanillaChain(Class<?> base, Class<?> root, Predicate<String> seen) {
		this(base, root, seen, "net.minecraft.");
	}

	/** {@code vanilla}: the game's package (another one in tests). */
	VanillaChain(Class<?> base, Class<?> root, Predicate<String> seen, String vanilla) {
		this.base = base;
		this.root = root;
		this.seen = seen;
		this.vanilla = vanilla;
	}

	/** Any thread: the kept answer, or null if this class hasn't been looked at yet (then: not on a helper). */
	public Boolean known(Class<?> type) {
		return decided.get(type);
	}

	/** Render thread: whether this class may be used on the helpers (looked at once, then kept). */
	public boolean decide(Class<?> type) {
		Boolean known = decided.get(type);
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
		return trusted;
	}

	private boolean check(Class<?> type) {
		if (!base.isAssignableFrom(type) || !root.isAssignableFrom(type)) {
			return false;
		}
		for (Class<?> c = type; ; c = c.getSuperclass()) {
			if (c == null || !c.getName().startsWith(vanilla) || unseenMerged(c)) {
				return false;
			}
			if (c == root) {
				return true;
			}
		}
	}

	/** Whether a mixin of another mod, not already looked at, merged methods into this class (Mixin marks them {@code @MixinMerged}). */
	boolean unseenMerged(Class<?> type) {
		for (String mixin : mergedMixins(type)) {
			if (!ExtractHooks.ours(mixin) && !seen.test(mixin)) {
				return true;
			}
		}
		return false;
	}

	/** The mixins that merged methods into this class, by the {@code @MixinMerged} on them ("?" for one that can't be read). */
	private static Set<String> mergedMixins(Class<?> type) {
		Set<String> mixins = new HashSet<>();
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
}
