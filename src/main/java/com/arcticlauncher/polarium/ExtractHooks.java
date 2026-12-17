package com.arcticlauncher.polarium;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

/**
 * Whether any other mod has a mixin in the game code that runs while an
 * entity's render state is made, looked at once when the game starts. If one
 * has (or that can't be told), every state is made on the render thread, as
 * the game does: Polarium can't know that another mod's code is safe on
 * several threads at once (crash 1061: a mod's plain map, written from the
 * helpers, sent a look-up into an endless loop).
 *
 * The code in question ({@link #onPath}): all of the game's own code
 * ({@code net.minecraft.}) and Mojang's libraries it's built on
 * ({@code com.mojang.}: math, the GPU layer, profiles and skins), except a
 * short list of packages ({@link #OFF_PATH_PACKAGES}) that making a state
 * doesn't run. Making a state reaches far: shadows read chunks, name tags
 * read teams, the HUD and the font, the server-side hitbox debug view looks
 * the entity up on the singleplayer server, the dragon's beam asks the end
 * podium feature where it is. So the gate counts the whole game as on the
 * way and only lets out what has been checked not to be; a package the game
 * adds later is in.
 *
 * Let through: Polarium's own mixins; hooks that only change how entities
 * are drawn ({@code submit…}/{@code render…} methods of the renderers and
 * the level renderer, which nothing on the way to a state calls: checked
 * against the 26.1.2 and 26.4 game jars); and Arctic, Polarium's own
 * launcher's mod, when its {@code fabric.mod.json} says its hooks are safe
 * on any thread ({@value #VOUCH_KEY}: true). That says it for the version
 * installed, so a later Arctic that doesn't is out again.
 */
final class ExtractHooks {
	static final String OWN_PACKAGE = "com.arcticlauncher.polarium.";
	/** fabric.mod.json custom value by which a mod in {@link #MAY_VOUCH} says its hooks are safe on any thread. */
	static final String VOUCH_KEY = "polarium:extract_safe";
	/** Mods whose word is taken: made alongside Polarium and reviewed with it. */
	static final Set<String> MAY_VOUCH = Set.of("arctic");

	/** Code counted as on the way, apart from {@link #OFF_PATH_PACKAGES}. */
	private static final List<String> PATH_ROOTS = List.of("net.minecraft.", "com.mojang.");
	/**
	 * Packages making a state never runs. Each was checked against the
	 * 26.1.2, 26.2, 26.3 and 26.4 game jars: none of their classes is referred
	 * to by the renderers, the level's extraction, item, model and culling
	 * code, entities, items, components, {@code ClientLevel}, {@code Level}
	 * or {@code LevelRenderer}, except where noted (and there only from
	 * methods that aren't run while states are made). Kept short on purpose:
	 * when in doubt a package stays on the way. Not here, because extraction
	 * does reach them: {@code server.level} and {@code client.server} (the
	 * server-side hitbox debug view), {@code world.level.levelgen} itself
	 * (entities' random sources, height maps), {@code levelgen.feature} (the
	 * dragon's beam), {@code levelgen.structure} ({@code BoundingBox}, in the
	 * frustum test), block entities (banner patterns on shields, player
	 * heads), {@code server.network}, {@code server.packs} and {@code data}.
	 */
	private static final List<String> OFF_PATH_PACKAGES = List.of(
			// The dedicated server, its console, commands and remote access: never in the client's frame.
			"net.minecraft.server.dedicated.",
			"net.minecraft.server.commands.",
			"net.minecraft.server.rcon.",
			"net.minecraft.server.jsonrpc.",
			"net.minecraft.server.gui.",
			"net.minecraft.gametest.",
			// World generation (only while the server makes chunks).
			"net.minecraft.world.level.levelgen.placement.",
			"net.minecraft.world.level.levelgen.carver.",
			"net.minecraft.world.level.levelgen.synth.",
			"net.minecraft.world.level.levelgen.flat.",
			"net.minecraft.world.level.levelgen.presets.",
			"net.minecraft.world.level.levelgen.blending.",
			"net.minecraft.world.level.levelgen.heightproviders.",
			"net.minecraft.world.level.levelgen.material.",
			// Screens: ClientLevel's tick and disconnect and LocalPlayer's tick refer to them, extraction doesn't.
			"net.minecraft.client.gui.screens.",
			// Sound: played from ticks and level events (ClientLevel.play…, LocalPlayer), not from extraction.
			"net.minecraft.client.sounds.",
			"net.minecraft.client.resources.sounds.",
			// Packets: entities and items refer to them only in packet handling (recreateFromPacket, the position codec),
			// ticks and server-side methods (getAddEntityPacket, interactions), none of which run while states are made.
			"net.minecraft.network.protocol.");
	/** Classes whose {@code submit…}/{@code render…} methods only run while the frame is drawn, on the render thread. */
	private static final List<String> DRAWN_ON_RENDER_THREAD = List.of(
			"net.minecraft.client.renderer.entity.",
			"net.minecraft.client.renderer.LevelRenderer",
			"net.minecraft.client.renderer.extract.LevelExtractor");

	/** A mixin applied to a class: the mod it's from, its name, the class (a.b.C) and the mixin's own class (null if unreadable). */
	record Hook(String mod, String mixin, String target, ClassNode node) {}

	private ExtractHooks() {}

	static boolean ours(String mixin) {
		return mixin.startsWith(OWN_PACKAGE);
	}

	/** Whether code of this class ({@code a.b.C}, or {@code a.b.C$D}) may run while a state is made. */
	static boolean onPath(String className) {
		for (String prefix : OFF_PATH_PACKAGES) {
			if (className.startsWith(prefix)) {
				return false;
			}
		}
		for (String prefix : PATH_ROOTS) {
			if (className.startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Why this hook keeps states off the helpers ("mod (mixin on class)"),
	 * or null if it doesn't. {@code vouched}: whether a mod said its hooks
	 * are safe on any thread.
	 */
	static String judge(Hook hook, Predicate<String> vouched) {
		if (ours(hook.mixin()) || !onPath(hook.target())) {
			return null;
		}
		if (MAY_VOUCH.contains(hook.mod()) && vouched.test(hook.mod())) {
			return null;
		}
		if (drawnOnRenderThread(hook.target()) && hook.node() != null && drawOnly(hook.node())) {
			return null;
		}
		return hook.mod() + " (" + hook.mixin() + " on " + hook.target() + ")";
	}

	/** Every reason, in order (empty: none); {@code hooks} null means it can't be told. */
	static List<String> blockers(List<Hook> hooks, Predicate<String> vouched) {
		if (hooks == null) {
			return List.of("which mods' mixins are applied can't be read");
		}
		List<String> out = new ArrayList<>();
		for (Hook hook : hooks) {
			String why = judge(hook, vouched);
			if (why != null && !out.contains(why)) {
				out.add(why);
			}
		}
		return out;
	}

	/** Polarium's own mod id. */
	static final String OWN_MOD = "polarium";
	/** Entrypoint through which mods add work to states brought up on the helpers (see LightStates). */
	static final String LIGHT_STATE = "polarium:light_state";

	/**
	 * Reasons from other mods' {@value #LIGHT_STATE} entrypoints: their code
	 * runs on the helpers from Polarium's own hooks, which the mixin check
	 * lets through, so each one counts like a mixin of its own unless the mod
	 * may vouch for its hooks and did ({@code providers}: the mod ids).
	 */
	static List<String> lightStateBlockers(List<String> providers, Predicate<String> vouched) {
		List<String> out = new ArrayList<>();
		for (String mod : providers) {
			if (mod.equals(OWN_MOD) || MAY_VOUCH.contains(mod) && vouched.test(mod)) {
				continue;
			}
			String why = mod + " (" + LIGHT_STATE + " entrypoint)";
			if (!out.contains(why)) {
				out.add(why);
			}
		}
		return out;
	}

	private static boolean drawnOnRenderThread(String target) {
		for (String prefix : DRAWN_ON_RENDER_THREAD) {
			if (prefix.endsWith(".") ? target.startsWith(prefix) : target.equals(prefix) || target.startsWith(prefix + "$")) {
				return true;
			}
		}
		return false;
	}

	/** Annotations that only declare, add nothing that runs, or make accessors other code calls. */
	private static final List<String> HARMLESS = List.of(
			"Lorg/spongepowered/asm/mixin/Shadow;",
			"Lorg/spongepowered/asm/mixin/Unique;",
			"Lorg/spongepowered/asm/mixin/gen/Accessor;",
			"Lorg/spongepowered/asm/mixin/gen/Invoker;");
	private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";

	/**
	 * Whether everything this mixin adds only runs while the frame is drawn:
	 * every hook's target is a {@code submit…} or {@code render…} method, it
	 * adds no other method the game might call, and its field initializers
	 * (merged into the class's constructors) only set its own new fields.
	 * Constructor hooks are out: one can hand the renderer a mod's model,
	 * item resolver or other collaborator that is then used while states are
	 * made. Unknown or unreadable means no.
	 */
	static boolean drawOnly(ClassNode mixin) {
		for (MethodNode method : mixin.methods) {
			if ((method.access & Opcodes.ACC_SYNTHETIC) != 0 || method.name.equals("<clinit>")) {
				// Lambdas run from the hooks they belong to; static initializers set the mixin's own statics.
				continue;
			}
			if (method.name.equals("<init>")) {
				if (!ownFieldsOnly(mixin, method)) {
					return false;
				}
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

	/** A mixin constructor (its field initializers) that only writes fields the mixin adds, not the class's own (@Shadow) ones. */
	private static boolean ownFieldsOnly(ClassNode mixin, MethodNode init) {
		for (AbstractInsnNode insn = init.instructions.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn instanceof FieldInsnNode field && (field.getOpcode() == Opcodes.PUTFIELD || field.getOpcode() == Opcodes.PUTSTATIC)) {
				if (!field.owner.equals(mixin.name) || !addedField(mixin, field.name)) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean addedField(ClassNode mixin, String name) {
		for (FieldNode field : mixin.fields) {
			if (field.name.equals(name)) {
				return !annotated(field.visibleAnnotations, SHADOW) && !annotated(field.invisibleAnnotations, SHADOW);
			}
		}
		return false;
	}

	private static boolean annotated(List<AnnotationNode> annotations, String desc) {
		if (annotations != null) {
			for (AnnotationNode annotation : annotations) {
				if (annotation.desc.equals(desc)) {
					return true;
				}
			}
		}
		return false;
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

	/** Methods that only draw (on the render thread). Constructors are not: see {@link #drawOnly}. */
	static boolean drawing(String name) {
		return name != null && (name.startsWith("submit") || name.startsWith("render"));
	}

	/**
	 * Every mixin of every mod on a class on the path, as Mixin keeps them
	 * (all mods' mixin configs are read before the game's first class loads);
	 * null if Mixin's records can't be read.
	 */
	static List<Hook> applied() {
		List<String> names = classNames();
		if (names == null) {
			return null;
		}
		List<Hook> hooks = new ArrayList<>();
		for (String name : names) {
			String className = name.replace('/', '.');
			if (!onPath(className)) {
				continue;
			}
			Set<IMixinInfo> mixins = MixinsOn.of(className);
			if (mixins == null) {
				return null;
			}
			for (IMixinInfo mixin : List.copyOf(mixins)) {
				ClassNode node;
				try {
					node = mixin.getClassNode(0);
				} catch (Throwable e) {
					node = null;
				}
				hooks.add(new Hook(MixinsOn.mod(mixin), mixin.getClassName(), className, node));
			}
		}
		return hooks;
	}

	/**
	 * The classes Mixin has records of (every mixin target among them), from
	 * its own map; null if that can't be read. Another thread may be loading
	 * a class meanwhile: a copy that changed under it is taken again.
	 */
	@SuppressWarnings("unchecked")
	private static List<String> classNames() {
		Map<String, ?> cache;
		try {
			Field field = ClassInfo.class.getDeclaredField("cache");
			field.setAccessible(true);
			cache = (Map<String, ?>) field.get(null);
		} catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
		for (int attempt = 0; attempt < 20; attempt++) {
			try {
				int before = cache.size();
				List<String> names = new ArrayList<>(before + 16);
				for (String name : cache.keySet()) {
					names.add(name);
				}
				if (cache.size() == before && names.size() == before) {
					return names;
				}
			} catch (ConcurrentModificationException | ClassCastException | NullPointerException | ArrayIndexOutOfBoundsException e) {
				// Changed while read: again.
			}
			Thread.onSpinWait();
		}
		return null;
	}
}
