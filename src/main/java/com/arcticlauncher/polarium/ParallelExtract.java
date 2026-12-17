package com.arcticlauncher.polarium;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entity render states made on several threads. Making one mostly reads the
 * entity (position, pose, equipment) into a fresh state object, so entities
 * can be done at once, as long as their renderer keeps nothing of its own
 * while doing it. Only an allowlist is made on the helpers: Minecraft's own
 * living-entity renderers that no other mod has put code in (see
 * {@link RendererTrust}); any other entity is done on the render thread, as
 * the game does. Mods that change entity models per entity (EMF, Figura)
 * keep their own state elsewhere, so with them installed Polarium steps
 * aside (see {@link SharedStateMods}).
 *
 * The render thread never waits for the helpers forever: if one of them is
 * still on an entity after {@link #TIMEOUT_NANOS} (another mod's code stuck
 * in a loop or a lock, crash 1061), what no helper started is done on the
 * render thread, the stuck entity is left out of that frame (its helper may
 * still be in it; see {@link Claims}), one warning with the helper's stack
 * is logged, and parallel extraction stays off.
 *
 * If a parallel frame ever fails, it's redone the game's way and parallel
 * extraction stays off. Turn it off with -Dpolarium.parallelExtract=false.
 */
public final class ParallelExtract {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	/** Below this many visible entities, threads aren't worth waking. */
	private static final int PARALLEL_MIN = 48;
	/**
	 * How long the render thread waits for helpers still making states once
	 * it has done its own share (-Dpolarium.extractTimeoutMs). A frame's
	 * whole extraction takes milliseconds even with thousands of entities;
	 * this is only reached when a helper is stuck.
	 */
	static final long TIMEOUT_NANOS = Math.max(1L, Long.getLong("polarium.extractTimeoutMs", 3000L)) * 1_000_000L;
	private static final RendererTrust TRUST = new RendererTrust(LivingEntityRenderer.class, EntityRenderer.class, RendererTrust.MIXIN);
	/** A helper's answer for an entity whose renderer isn't trusted (yet): the render thread does it. */
	private static final Object UNTRUSTED = new Object();
	/**
	 * Not with a mod that keeps shared things of its own while a state is made
	 * (see {@link SharedStateMods}). Entity Texture Features alone only notes
	 * which entity a state is of (checked: 7.2), safe on any thread.
	 */
	private static final ExtractGate GATE = new ExtractGate(!"false".equals(System.getProperty("polarium.parallelExtract"))
			&& !SharedStateMods.any(id -> FabricLoader.getInstance().isModLoaded(id)), TIMEOUT_NANOS);
	private static boolean announced;
	/** How many entities the last frame drew (for the benchmark). */
	public static volatile int lastDrawn;

	/** The game's own visibility test for one entity. */
	public interface Visibility {
		boolean visible(Entity entity);
	}

	/**
	 * Which of {@code entities} are visible, and which have a trusted renderer
	 * ({@code trusted}, filled in here). Trusted ones are tested on several
	 * threads (the test reads the entity, the camera and the frustum); the rest
	 * on this thread, in order.
	 */
	public static boolean[] visible(List<Entity> entities, EntityRenderDispatcher dispatcher, Visibility test, boolean[] trusted) {
		int count = entities.size();
		boolean[] visible = new boolean[count];
		if (Timeline.ON) {
			VISIBLE_CALLS[count < PARALLEL_MIN ? 0 : 1]++;
		}
		if (count < PARALLEL_MIN) {
			for (int i = 0; i < count; i++) {
				trusted[i] = decide(dispatcher.getRenderer(entities.get(i)));
				visible[i] = test.visible(entities.get(i));
			}
			return visible;
		}
		Claims claims = new Claims(count);
		int parts = Workers.PARTS;
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = count * p / parts;
			int to = count * (p + 1) / parts;
			jobs.add(() -> {
				for (int i = from; i < to; i++) {
					if (!claims.claim(i)) {
						continue;
					}
					Entity entity = entities.get(i);
					claims.publish(i, trusted(dispatcher.getRenderer(entity)) ? (Object) test.visible(entity) : UNTRUSTED);
				}
			});
		}
		Workers.Started work = Workers.start(jobs);
		int outcome = await(work);
		List<Integer> abandoned = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			int who = outcome == FAILED ? Claims.MINE : claims.settle(i);
			Object result = who == Claims.DONE ? claims.result(i) : null;
			if (who == Claims.ABANDONED) {
				// A helper is still in it: left out this frame.
				abandoned.add(i);
				continue;
			}
			if (result instanceof Boolean shown) {
				trusted[i] = true;
				visible[i] = shown;
				continue;
			}
			Entity entity = entities.get(i);
			if (result == UNTRUSTED) {
				decide(dispatcher.getRenderer(entity));
			}
			visible[i] = test.visible(entity);
			if (Timeline.ON) {
				VISIBLE_CALLS[2]++;
			}
		}
		if (outcome == TIMED_OUT) {
			stuck(work, "testing entity visibility", entities, abandoned, dispatcher);
		}
		return visible;
	}

	/** With -Dpolarium.debugTimeline: visibility tests of short lists, of long lists, and of untrusted entities one by one. */
	public static final long[] VISIBLE_CALLS = new long[3];
	/** With the timeline: helper time in the level's extraction jobs, and in their visibility tests and state making. */
	public static final java.util.concurrent.atomic.LongAdder JOB_NANOS = new java.util.concurrent.atomic.LongAdder();
	public static final java.util.concurrent.atomic.LongAdder VISIBLE_NANOS = new java.util.concurrent.atomic.LongAdder();
	public static final java.util.concurrent.atomic.LongAdder MADE_NANOS = new java.util.concurrent.atomic.LongAdder();
	/** With the timeline: helper time in states made in full (not brought up), and how many. */
	public static final java.util.concurrent.atomic.LongAdder FULL_NANOS = new java.util.concurrent.atomic.LongAdder();
	public static final java.util.concurrent.atomic.LongAdder FULL_COUNT = new java.util.concurrent.atomic.LongAdder();

	/** The game's own per-entity extraction (with whatever other mods add to it). */
	public interface Extractor {
		EntityRenderState extract(Entity entity, float partialTicks);
	}

	private ParallelExtract() {}

	/**
	 * Whether the helpers' states are waited for only where the game first
	 * reads them (LevelRenderer.submitEntities), so the render thread sets
	 * up the rest of the frame meanwhile. Not with a shaders mod: its shadow
	 * pass reads them before. Off with -Dpolarium.lateJoin=false.
	 */
	private static final boolean LATE_JOIN = !"false".equals(System.getProperty("polarium.lateJoin")) && !loaded("iris", "oculus");

	public static boolean lateJoin() {
		return LATE_JOIN;
	}

	public static boolean enabled() {
		return GATE.enabled();
	}

	/** States being made on the helpers, added to the frame by {@link #finish}. */
	private record Started(Workers.Started work, Claims claims, List<Integer> queue, EntityRenderState[] states, List<Entity> entities,
			float[] partials, Extractor extractor, boolean[] parallel, List<EntityRenderState> output) {}

	private static Started started;

	/** Which entities the frame shows, besides being visible: the game's camera rules (see LevelExtractorMixin). */
	public interface Shown {
		boolean shown(Entity entity);
	}

	/** An entity's partial tick this frame (frozen entities have their own). */
	public interface Partial {
		float of(Entity entity);
	}

	/** {@link #extractLevel} at work: everything needed to finish it. */
	private record Level(Workers.Started work, List<Entity> entities, int count, Claims claims, EntityRenderDispatcher dispatcher,
			Visibility test, Shown shown, Partial partial, Extractor extractor, List<EntityRenderState> output) {}

	private static Level level;
	/** Kept from frame to frame; replaced (never reused) after a helper was given up on, as it may still write to it. */
	private static Claims levelClaims = new Claims(0);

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
		finish();
		int count = entities.size();
		if (levelClaims.capacity() < count) {
			levelClaims = new Claims(Math.max(count, levelClaims.capacity() * 2));
		}
		Claims claims = levelClaims;
		claims.reset(count);
		if (count < PARALLEL_MIN) {
			// Nothing claimed: finishLevel does every entity here.
			level = new Level(null, entities, count, claims, dispatcher, test, shown, partial, extractor, output);
			finish();
			return;
		}
		if (!announced) {
			announced = true;
			LOG.info("Polarium: entity render states made on several threads");
		}
		int parts = Workers.PARTS;
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = count * p / parts;
			int to = count * (p + 1) / parts;
			jobs.add(() -> {
				KeptStates.inLevel(true);
				try {
					boolean timed = Timeline.ON;
					long t0 = timed ? System.nanoTime() : 0;
					long tVisible = 0;
					long tMade = 0;
					for (int i = from; i < to; i++) {
						if (!claims.claim(i)) {
							continue;
						}
						Entity entity = entities.get(i);
						if (!trusted(dispatcher.getRenderer(entity))) {
							claims.publish(i, UNTRUSTED);
							continue;
						}
						long a = timed ? System.nanoTime() : 0;
						boolean visible = test.visible(entity) && shown.shown(entity);
						long b = timed ? System.nanoTime() : 0;
						tVisible += b - a;
						EntityRenderState state = null;
						if (visible) {
							state = made(entity, partial, extractor);
							if (timed) {
								long took = System.nanoTime() - b;
								tMade += took;
								//#if MC >= 26.2
								if (!LightStates.broughtUp()) {
									FULL_NANOS.add(took);
									FULL_COUNT.increment();
								}
								//#endif
							}
							//#if MC >= 26.2
							com.arcticlauncher.polarium.gpu.Crowd.precheck(state, dispatcher);
							//#endif
						}
						claims.publish(i, state);
					}
					if (timed) {
						JOB_NANOS.add(System.nanoTime() - t0);
						VISIBLE_NANOS.add(tVisible);
						MADE_NANOS.add(tMade);
					}
				} finally {
					KeptStates.inLevel(false);
				}
			});
		}
		level = new Level(Workers.start(jobs), entities, count, claims, dispatcher, test, shown, partial, extractor, output);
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

	private static void finishLevel() {
		Level work = level;
		if (work == null) {
			return;
		}
		level = null;
		int count = work.count;
		Claims claims = work.claims;
		int outcome = work.work == null ? DONE : await(work.work);
		if (outcome == TIMED_OUT) {
			// A helper may still publish into these claims (it will be refused): never reuse them.
			levelClaims = new Claims(0);
		}
		List<Integer> abandoned = new ArrayList<>(0);
		int drawn = 0;
		KeptStates.inLevel(true);
		try {
			for (int i = 0; i < count; i++) {
				// After a failure every helper is done: the whole frame is redone here, the game's way.
				int who = outcome == FAILED ? Claims.MINE : claims.settle(i);
				EntityRenderState state;
				if (who == Claims.ABANDONED) {
					// A helper is still in it: left out this frame, rather than made here at the same time.
					abandoned.add(i);
					continue;
				}
				Object result = who == Claims.DONE ? claims.result(i) : UNTRUSTED;
				if (who == Claims.DONE) {
					claims.clear(i);
				}
				if (result == UNTRUSTED) {
					Entity entity = work.entities.get(i);
					if (who == Claims.DONE) {
						// Looked at here once, so next frame a helper knows.
						decide(work.dispatcher.getRenderer(entity));
					}
					if (Timeline.ON) {
						VISIBLE_CALLS[2]++;
					}
					state = work.test.visible(entity) && work.shown.shown(entity) ? made(entity, work.partial, work.extractor) : null;
				} else {
					state = (EntityRenderState) result;
				}
				if (state != null) {
					work.output.add(state);
					drawn++;
				}
			}
		} finally {
			KeptStates.inLevel(false);
		}
		lastDrawn = drawn;
		if (outcome == TIMED_OUT) {
			stuck(work.work, "making entity render states", work.entities, abandoned, work.dispatcher);
		}
	}

	/**
	 * Every visible entity's render state, added to {@code output} in order
	 * ({@code trusted}: per entity, from {@link #visible}). With many
	 * entities, those with trusted renderers are made on the helpers while
	 * this thread goes on with the rest of the frame's extraction (blocks,
	 * particles, sky, the HUD), and added by {@link #finish}: nothing reads
	 * the level's entity states before the frame is drawn.
	 */
	public static void extract(List<Entity> entities, float[] partials, boolean[] trusted, Extractor extractor, List<EntityRenderState> output) {
		finish();
		int count = entities.size();
		lastDrawn = count;
		EntityRenderState[] states = new EntityRenderState[count];
		if (count < PARALLEL_MIN) {
			serialInLevel(entities, partials, extractor, states, null);
			addAll(states, output);
			return;
		}
		if (!announced) {
			announced = true;
			LOG.info("Polarium: entity render states made on several threads");
		}
		// Untrusted renderers first, on this thread, in order.
		boolean[] parallel = new boolean[count];
		List<Integer> queue = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			if (trusted[i]) {
				parallel[i] = true;
				queue.add(i);
			}
		}
		boolean[] untrusted = new boolean[count];
		for (int i = 0; i < count; i++) {
			untrusted[i] = !parallel[i];
		}
		serialInLevel(entities, partials, extractor, states, untrusted);
		Claims claims = new Claims(queue.size());
		int parts = Workers.PARTS;
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = queue.size() * p / parts;
			int to = queue.size() * (p + 1) / parts;
			jobs.add(() -> {
				KeptStates.inLevel(true);
				try {
					for (int k = from; k < to; k++) {
						if (!claims.claim(k)) {
							continue;
						}
						int i = queue.get(k);
						EntityRenderState state = extractor.extract(entities.get(i), partials[i]);
						//#if MC >= 26.2
						com.arcticlauncher.polarium.gpu.Crowd.precheck(state);
						//#endif
						claims.publish(k, state);
					}
				} finally {
					KeptStates.inLevel(false);
				}
			});
		}
		started = new Started(Workers.start(jobs), claims, queue, states, entities, partials, extractor, parallel, output);
	}

	/** The entity states {@link #extract} or {@link #extractLevel} left on the helpers, waited for and added to the frame (if any are left). */
	public static void finish() {
		finishLevel();
		Started work = started;
		if (work == null) {
			return;
		}
		started = null;
		int outcome = await(work.work);
		if (outcome == FAILED) {
			serialInLevel(work.entities, work.partials, work.extractor, work.states, work.parallel);
		} else {
			List<Integer> abandoned = new ArrayList<>();
			KeptStates.inLevel(true);
			try {
				for (int k = 0; k < work.queue.size(); k++) {
					int i = work.queue.get(k);
					switch (work.claims.settle(k)) {
						case Claims.DONE -> work.states[i] = (EntityRenderState) work.claims.result(k);
						case Claims.MINE -> work.states[i] = work.extractor.extract(work.entities.get(i), work.partials[i]);
						default -> abandoned.add(i);
					}
				}
			} finally {
				KeptStates.inLevel(false);
			}
			if (outcome == TIMED_OUT) {
				stuck(work.work, "making entity render states", work.entities, abandoned, null);
			}
		}
		addAll(work.states, work.output);
	}

	private static void addAll(EntityRenderState[] states, List<EntityRenderState> output) {
		for (EntityRenderState state : states) {
			// None only for an entity left to a stuck helper.
			if (state != null) {
				output.add(state);
			}
		}
	}

	private static void serialInLevel(List<Entity> entities, float[] partials, Extractor extractor, EntityRenderState[] states, boolean[] only) {
		KeptStates.inLevel(true);
		try {
			serial(entities, partials, extractor, states, only);
		} finally {
			KeptStates.inLevel(false);
		}
	}

	/** On this thread: every entity, or only those marked in {@code only}. */
	private static void serial(List<Entity> entities, float[] partials, Extractor extractor, EntityRenderState[] states,
			boolean[] only) {
		for (int i = 0; i < entities.size(); i++) {
			if (only == null || only[i]) {
				states[i] = extractor.extract(entities.get(i), partials[i]);
			}
		}
	}

	private static final int DONE = ExtractGate.DONE;
	private static final int FAILED = ExtractGate.FAILED;
	private static final int TIMED_OUT = ExtractGate.TIMED_OUT;

	private static int await(Workers.Started work) {
		return GATE.await(work);
	}

	/** After a helper was given up on: parallel extraction off for good, and one warning saying where it was stuck. */
	private static void stuck(Workers.Started work, String what, List<Entity> entities, List<Integer> abandoned, EntityRenderDispatcher dispatcher) {
		List<String> on = new ArrayList<>();
		for (int n = 0; n < abandoned.size() && n < 4; n++) {
			Entity entity = entities.get(abandoned.get(n));
			String renderer = "";
			if (dispatcher != null) {
				try {
					renderer = ", renderer " + dispatcher.getRenderer(entity).getClass().getName();
				} catch (RuntimeException e) {
					// Only for the message.
				}
			}
			on.add("entity " + entity.getClass().getName() + renderer);
		}
		GATE.stuck(work, what, on);
	}

	/** Helper threads: the kept answer for this renderer's class (not looked at yet: no, the render thread does it and looks). */
	private static boolean trusted(EntityRenderer<?, ?> renderer) {
		Boolean known = TRUST.known(renderer.getClass());
		return known != null && known;
	}

	/** Render thread: whether this renderer may make states on the helpers (see {@link RendererTrust}). */
	private static boolean decide(EntityRenderer<?, ?> renderer) {
		return TRUST.decide(renderer.getClass());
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
