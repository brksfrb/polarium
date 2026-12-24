package com.arcticlauncher.polarium;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entity render states made on several threads. Making one mostly reads the
 * entity (position, pose, equipment) into a fresh state object, so entities
 * can be done at once, as long as nothing on the way keeps anything of its
 * own. Only when that's known: with no other mod's code anywhere on the way
 * (see {@link ExtractHooks}, checked once at start), no other mod's items or
 * blocks, and then only for the game's own living entities and their
 * renderers (see {@link VanillaChain}); anything else is done on the render
 * thread, as the game does.
 *
 * The render thread never waits for the helpers forever: if one of them is
 * still on an entity after {@link #TIMEOUT_NANOS}, what no helper started is
 * done on the render thread, except for entities with the stuck one's
 * renderer, which are left out (hidden) until that helper comes out (see
 * {@link EntityStates}); one warning with the helper's stack is logged, and
 * parallel extraction stays off. That ends the wait, not every way to hang:
 * if what got the helper stuck was another mod's shared structure broken by
 * writes from several threads, the render thread can still get stuck in it
 * on its own. Keeping such code off the helpers ({@link ExtractHooks}) is
 * what prevents that.
 *
 * If a parallel frame ever fails, it's redone the game's way and parallel
 * extraction stays off. Turn it off with -Dpolarium.parallelExtract=false.
 */
public final class ParallelExtract {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	/**
	 * How long the render thread waits for helpers still making states
	 * (-Dpolarium.extractTimeoutMs). A frame's
	 * whole extraction takes milliseconds even with thousands of entities;
	 * this is only reached when a helper is stuck.
	 */
	static final long TIMEOUT_NANOS = Math.max(1L, Long.getLong("polarium.extractTimeoutMs", 3000L)) * 1_000_000L;
	/** Other mods' mixins {@link #allowed} looked at (all found fine if states are made on the helpers). */
	private static Set<String> seen = Set.of();
	private static final VanillaChain RENDERERS = new VanillaChain(LivingEntityRenderer.class, EntityRenderer.class, mixin -> seen.contains(mixin));
	private static final VanillaChain ENTITIES = new VanillaChain(LivingEntity.class, Entity.class, mixin -> seen.contains(mixin));
	private static final ExtractGate GATE = new ExtractGate(allowed(), TIMEOUT_NANOS);
	private static final EntityStates<Entity, EntityRenderState> STATES = new EntityStates<>(GATE, new EntityStates.Trust<>() {
		@Override
		public boolean known(Entity entity, Object renderer) {
			return Boolean.TRUE.equals(RENDERERS.known(renderer.getClass())) && Boolean.TRUE.equals(ENTITIES.known(entity.getClass()));
		}

		@Override
		public boolean decide(Entity entity, Object renderer) {
			return RENDERERS.decide(renderer.getClass()) & ENTITIES.decide(entity.getClass());
		}
	}, new EntityStates.Hooks<>() {
		@Override
		public void inLevel(boolean making) {
			KeptStates.inLevel(making);
		}

		@Override
		public boolean broughtUp() {
			//#if MC >= 26.2
			return LightStates.broughtUp();
			//#else
			return false;
			//#endif
		}
	}, Timeline.ON);
	private static boolean announced;

	/** With -Dpolarium.debugTimeline: visibility tests of short lists, of long lists, and of untrusted entities one by one. */
	public static final long[] VISIBLE_CALLS = EntityStates.VISIBLE_CALLS;
	/** With the timeline: helper time in the level's extraction jobs, and in their visibility tests and state making. */
	public static final java.util.concurrent.atomic.LongAdder JOB_NANOS = EntityStates.JOB_NANOS;
	public static final java.util.concurrent.atomic.LongAdder VISIBLE_NANOS = EntityStates.VISIBLE_NANOS;
	public static final java.util.concurrent.atomic.LongAdder MADE_NANOS = EntityStates.MADE_NANOS;
	/** With the timeline: helper time in states made in full (not brought up), and how many. */
	public static final java.util.concurrent.atomic.LongAdder FULL_NANOS = EntityStates.FULL_NANOS;
	public static final java.util.concurrent.atomic.LongAdder FULL_COUNT = EntityStates.FULL_COUNT;

	/** The game's own visibility test for one entity. */
	public interface Visibility {
		boolean visible(Entity entity);
	}

	/** The game's own per-entity extraction (with whatever other mods add to it). */
	public interface Extractor {
		EntityRenderState extract(Entity entity, float partialTicks);
	}

	/** Which entities the frame shows, besides being visible: the game's camera rules (see LevelExtractorMixin). */
	public interface Shown {
		boolean shown(Entity entity);
	}

	/** An entity's partial tick this frame (frozen entities have their own). */
	public interface Partial {
		float of(Entity entity);
	}

	private ParallelExtract() {}

	/**
	 * Whether the helpers' states are waited for only where the game first
	 * reads them (LevelRenderer.submitEntities), so the render thread sets
	 * up the rest of the frame meanwhile. Not while a shader pack is on: its
	 * shadow pass reads them before. Off with -Dpolarium.lateJoin=false.
	 */
	private static final boolean LATE_JOIN = !"false".equals(System.getProperty("polarium.lateJoin"));

	/** The same answer all through a frame (ShaderPacks decides once, at its start). */
	public static boolean lateJoin() {
		return LATE_JOIN && !ShaderPacks.paused();
	}

	/**
	 * Whether the level's entities go through here rather than the game's own
	 * code: while states are made on the helpers, and for as long as a helper
	 * given up on is still stuck (its entities are left out meanwhile).
	 */
	public static boolean enabled() {
		return STATES.active();
	}

	/** How many entities the last frame drew (for the benchmark and the debug screen). */
	public static int lastDrawn() {
		return STATES.lastDrawn;
	}

	/**
	 * Whether states may be made on the helpers at all, decided once: not if
	 * turned off, not with a mod known to keep shared state while states are
	 * made ({@link SharedStateMods}), not with any other mod's mixin on the
	 * way or {@value ExtractHooks#LIGHT_STATE} entrypoint ({@link ExtractHooks}),
	 * and not with another mod's items or blocks (their code runs for held
	 * items, armor and the blocks under a shadow). Anything unexpected while
	 * finding out means no.
	 */
	private static boolean allowed() {
		try {
			return decideAllowed();
		} catch (Throwable e) {
			LOG.warn("Polarium: entity render states made on the render thread (whether other mods' code is safe on several threads"
					+ " couldn't be checked)", e);
			return false;
		}
	}

	private static boolean decideAllowed() {
		if ("false".equals(System.getProperty("polarium.parallelExtract"))) {
			return false;
		}
		if (SharedStateMods.any(id -> FabricLoader.getInstance().isModLoaded(id))) {
			LOG.info("Polarium: entity render states made on the render thread (a mod that keeps shared state while they're made is installed)");
			return false;
		}
		List<ExtractHooks.Hook> hooks = ExtractHooks.applied();
		List<String> why = new ArrayList<>(ExtractHooks.blockers(hooks, ParallelExtract::vouched));
		List<String> providers = new ArrayList<>();
		FabricLoader.getInstance().getEntrypointContainers(ExtractHooks.LIGHT_STATE, Object.class)
				.forEach(c -> providers.add(c.getProvider().getMetadata().getId()));
		why.addAll(ExtractHooks.lightStateBlockers(providers, ParallelExtract::vouched));
		why.addAll(moddedContent());
		if (!why.isEmpty()) {
			LOG.info("Polarium: entity render states made on the render thread: other mods' code runs while they're made, which may not be safe on"
					+ " several threads at once: {}{}", String.join(", ", why.subList(0, Math.min(5, why.size()))),
					why.size() > 5 ? " and " + (why.size() - 5) + " more" : "");
			return false;
		}
		Set<String> names = new HashSet<>();
		for (ExtractHooks.Hook hook : hooks) {
			names.add(hook.mixin());
		}
		seen = names;
		return true;
	}

	/** Whether a mod that may ({@link ExtractHooks#MAY_VOUCH}) says its hooks are safe on any thread. */
	private static boolean vouched(String mod) {
		return FabricLoader.getInstance().getModContainer(mod)
				.map(container -> container.getMetadata().getCustomValue(ExtractHooks.VOUCH_KEY))
				.map(value -> value.getType() == net.fabricmc.loader.api.metadata.CustomValue.CvType.BOOLEAN && value.getAsBoolean())
				.orElse(false);
	}

	/** Other mods' item and block classes (registered by the time the game shows its first frame). */
	private static List<String> moddedContent() {
		List<String> out = new ArrayList<>();
		try {
			for (Item item : BuiltInRegistries.ITEM) {
				if (!item.getClass().getName().startsWith("net.minecraft.")) {
					out.add("item " + item.getClass().getName());
					break;
				}
			}
			for (Block block : BuiltInRegistries.BLOCK) {
				if (!block.getClass().getName().startsWith("net.minecraft.")) {
					out.add("block " + block.getClass().getName());
					break;
				}
			}
		} catch (RuntimeException e) {
			out.add("the item and block registries can't be read");
		}
		return out;
	}

	private static void announce() {
		if (!announced) {
			announced = true;
			LOG.info("Polarium: entity render states made on several threads");
		}
	}

	/**
	 * Which of {@code entities} are visible, and which have a trusted renderer
	 * ({@code trusted}, filled in here). Trusted ones are tested on several
	 * threads (the test reads the entity, the camera and the frustum); the rest
	 * on this thread, in order.
	 */
	public static boolean[] visible(List<Entity> entities, EntityRenderDispatcher dispatcher, Visibility test, boolean[] trusted) {
		return STATES.visible(entities, dispatcher::getRenderer, test::visible, trusted);
	}

	/**
	 * Every visible entity's render state, added to {@code output} in order
	 * ({@code trusted}: per entity, from {@link #visible}; {@code partials}:
	 * per entity). With many entities, those with trusted renderers are made
	 * on the helpers while this thread goes on with the rest of the frame's
	 * extraction, and added by {@link #finish}.
	 */
	public static void extract(List<Entity> entities, EntityRenderDispatcher dispatcher, float[] partials, boolean[] trusted, Extractor extractor,
			List<EntityRenderState> output) {
		if (entities.size() >= EntityStates.PARALLEL_MIN && STATES.parallel()) {
			announce();
		}
		STATES.extract(entities, dispatcher::getRenderer, trusted, (entity, i, helper) -> extractor.extract(entity, partials[i]), output);
	}

	/**
	 * The level's entities' render states, added to {@code output} in the
	 * game's order. On the helpers, in one go per entity: whether its
	 * renderer is trusted, whether it's visible and shown, and its state;
	 * meanwhile this thread goes on with the rest of the frame's extraction
	 * (blocks, particles, sky, the HUD). {@link #finish} waits for them, then
	 * does the untrusted ones here, in order.
	 */
	public static void extractLevel(List<Entity> entities, EntityRenderDispatcher dispatcher, Visibility test, Shown shown, Partial partial,
			Extractor extractor, List<EntityRenderState> output) {
		if (entities.size() >= EntityStates.PARALLEL_MIN && STATES.parallel()) {
			announce();
		}
		STATES.extractLevel(entities, dispatcher::getRenderer, entity -> test.visible(entity) && shown.shown(entity), (entity, i, helper) -> {
			EntityRenderState state = made(entity, partial, extractor);
			//#if MC >= 26.2
			if (helper) {
				com.arcticlauncher.polarium.gpu.Crowd.precheck(state, dispatcher);
			}
			//#endif
			return state;
		}, output);
	}

	/** As the game does for an entity it shows: one in its first tick has no previous position yet. */
	private static EntityRenderState made(Entity entity, Partial partial, Extractor extractor) {
		if (entity.tickCount == 0) {
			entity.xOld = entity.getX();
			entity.yOld = entity.getY();
			entity.zOld = entity.getZ();
		}
		return extractor.extract(entity, partial.of(entity));
	}

	/** The entity states {@link #extract} or {@link #extractLevel} left on the helpers, waited for and added to the frame (if any are left). */
	public static void finish() {
		STATES.finish();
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
