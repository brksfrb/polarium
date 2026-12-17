package com.arcticlauncher.polarium;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The thread work of {@link ParallelExtract}, without the game's types
 * ({@code E}: an entity, {@code S}: its render state), so that it can be
 * run in tests: who makes which state, the bounded wait for the helpers, and
 * what's done once a helper is given up on.
 *
 * <p>After a helper is given up on (it's still in some entity's renderer,
 * most likely stuck in another mod's code), until it comes out:
 * <ul>
 * <li>its entity, and every entity with a renderer of the same class, is
 * left out of the frame rather than made on the render thread, so the
 * render thread doesn't race with the helper on that renderer's own state
 * or wait on a lock the helper holds. That is all it guards against: if
 * the helper got stuck because a structure shared more widely (such as one
 * map for every living renderer, as in crashes 952, 957 and 1061) was
 * corrupted by writes from several threads, the render thread can loop in
 * it just the same on the next entity of any class, with no time-out.
 * Nothing done after the fact can prevent that; only keeping such code off
 * the helpers in the first place does ({@link ExtractHooks}). Left-out
 * entities aren't shown in any way but the one warning in the log: with a
 * player's renderer, that is every player for as long as the helper
 * stays stuck, the rest of the session if it never comes out;</li>
 * <li>the helpers aren't used any more ({@link ExtractGate} is off), and the
 * caller keeps going through here rather than the game's own code, so that
 * those entities stay left out in the frames after too.</li>
 * </ul>
 * Once it has come out, the game's own code takes over again.
 *
 * <p>Methods other than the helpers' jobs are for one thread (the render
 * thread).
 */
final class EntityStates<E, S> {
	/** Below this many entities, threads aren't worth waking. */
	static final int PARALLEL_MIN = 48;
	/** A helper's answer for an entity whose renderer isn't trusted (yet): the render thread does it. */
	private static final Object UNTRUSTED = new Object();

	/** Which entities may have their states made on the helpers. */
	interface Trust<E> {
		/** Any thread: the kept answer (no if it hasn't been decided yet). */
		boolean known(E entity, Object renderer);

		/** Render thread: work it out (once) and keep it. */
		boolean decide(E entity, Object renderer);
	}

	/** What the game needs around making states (see ParallelExtract). */
	interface Hooks<E, S> {
		/** On the thread about to make states (true) or done making them (false). */
		void inLevel(boolean making);

		/** With the timeline: whether the state just made was only brought up to date (kept from the last frame). */
		default boolean broughtUp() {
			return false;
		}

		/** For the warning: how to name an entity. */
		default String describe(E entity, Object renderer) {
			return "entity " + entity.getClass().getName() + (renderer == null ? "" : ", renderer " + renderer.getClass().getName());
		}
	}

	/** One entity's state, made (index: its place in the list given; helper: on a helper thread). */
	interface Maker<E, S> {
		S make(E entity, int index, boolean helper);
	}

	/** With -Dpolarium.debugTimeline: visibility tests of short lists, of long lists, and of untrusted entities one by one. */
	static final long[] VISIBLE_CALLS = new long[3];
	/** With the timeline: helper time in the level's extraction jobs, and in their visibility tests and state making. */
	static final LongAdder JOB_NANOS = new LongAdder();
	static final LongAdder VISIBLE_NANOS = new LongAdder();
	static final LongAdder MADE_NANOS = new LongAdder();
	/** With the timeline: helper time in states made in full (not brought up), and how many. */
	static final LongAdder FULL_NANOS = new LongAdder();
	static final LongAdder FULL_COUNT = new LongAdder();

	private final ExtractGate gate;
	private final Trust<E> trust;
	private final Hooks<E, S> hooks;
	private final boolean timed;

	/** Helpers given up on that haven't come out yet. */
	private final List<Stuck> stuck = new ArrayList<>();

	/** A helper given up on: its batch, the entities it was in, and their renderers' classes. */
	private record Stuck(Workers.Started work, Set<Object> entities, Set<Class<?>> renderers) {}

	/** States {@link #extract} left on the helpers, added by {@link #finish}. */
	private record Started<E, S>(Workers.Started work, Claims claims, int[] queue, int queued, List<S> states, List<E> entities,
			Function<E, Object> renderers, Maker<E, S> maker, List<S> output) {}

	private Started<E, S> started;

	/** {@link #extractLevel} at work: everything needed to finish it. */
	private record Level<E, S>(Workers.Started work, List<E> entities, int count, Claims claims, Function<E, Object> renderers,
			Predicate<E> shown, Maker<E, S> maker, List<S> output) {}

	private Level<E, S> level;
	/** Kept from frame to frame; replaced (never reused) after a helper was given up on, as it may still write to it. */
	private Claims levelClaims = new Claims(0);
	private int[] settled = new int[0];
	/** How many entities the last frame drew. */
	volatile int lastDrawn;

	EntityStates(ExtractGate gate, Trust<E> trust, Hooks<E, S> hooks, boolean timed) {
		this.gate = gate;
		this.trust = trust;
		this.hooks = hooks;
		this.timed = timed;
	}

	/** For tests: results the level's claims still hold (none once a frame is finished). */
	int held() {
		return levelClaims.held();
	}

	/** Whether the helpers are used. */
	boolean parallel() {
		return gate.enabled();
	}

	/**
	 * Whether the caller should go through here rather than the game's own
	 * code: while the helpers are used, and while a helper given up on is
	 * still out (see the class comment).
	 */
	boolean active() {
		return gate.enabled() || stillStuck();
	}

	private boolean stillStuck() {
		stuck.removeIf(s -> Workers.finished(s.work));
		return !stuck.isEmpty();
	}

	/** Whether this entity is left out: a helper given up on is still in it, or in a renderer of its class. */
	private boolean leftOut(E entity, Function<E, Object> renderers) {
		if (stuck.isEmpty() || !stillStuck()) {
			return false;
		}
		Object renderer = renderers.apply(entity);
		for (Stuck s : stuck) {
			if (s.entities.contains(entity) || renderer != null && s.renderers.contains(renderer.getClass())) {
				return true;
			}
		}
		return false;
	}

	/** After a time-out: keep the helper's entities (and their renderers) out until it comes out, turn the helpers off, warn once. */
	private void gaveUp(Workers.Started work, String what, List<E> entities, List<Integer> abandoned, Function<E, Object> renderers) {
		Set<Object> those = Collections.newSetFromMap(new IdentityHashMap<>());
		Set<Class<?>> classes = new java.util.HashSet<>();
		List<String> on = new ArrayList<>();
		for (int i : abandoned) {
			E entity = entities.get(i);
			those.add(entity);
			Object renderer = null;
			try {
				renderer = renderers == null ? null : renderers.apply(entity);
			} catch (RuntimeException e) {
				// Then only the entity itself is left out.
			}
			if (renderer != null) {
				classes.add(renderer.getClass());
			}
			if (on.size() < 4) {
				on.add(hooks.describe(entity, renderer));
			}
		}
		List<String> hidden = new ArrayList<>();
		if (!Workers.finished(work)) {
			stuck.add(new Stuck(work, those, classes));
			for (Class<?> c : classes) {
				hidden.add(c.getSimpleName().isEmpty() ? c.getName() : c.getSimpleName());
			}
			java.util.Collections.sort(hidden);
		}
		gate.stuck(work, what, on, hidden);
	}

	/**
	 * Which of {@code entities} are visible ({@code test}), and which may
	 * have their states made on the helpers ({@code trusted}, filled in
	 * here). Trusted ones are tested on the helpers (the test reads the
	 * entity, the camera and the frustum); the rest on this thread, in order.
	 */
	boolean[] visible(List<E> entities, Function<E, Object> renderers, Predicate<E> test, boolean[] trusted) {
		int count = entities.size();
		boolean[] visible = new boolean[count];
		if (count < PARALLEL_MIN || !gate.enabled()) {
			if (timed) {
				VISIBLE_CALLS[0]++;
			}
			boolean parallel = gate.enabled();
			for (int i = 0; i < count; i++) {
				E entity = entities.get(i);
				if (leftOut(entity, renderers)) {
					continue;
				}
				trusted[i] = parallel && trust.decide(entity, renderers.apply(entity));
				visible[i] = test.test(entity);
			}
			return visible;
		}
		if (timed) {
			VISIBLE_CALLS[1]++;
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
					E entity = entities.get(i);
					claims.publish(i, trust.known(entity, renderers.apply(entity)) ? (Object) test.test(entity) : UNTRUSTED);
				}
			});
		}
		Workers.Started work = Workers.start(jobs);
		int outcome = gate.await(work);
		int[] who = settle(claims, count, outcome);
		if (outcome == ExtractGate.TIMED_OUT) {
			gaveUp(work, "testing entity visibility", entities, abandoned(who, count), renderers);
		}
		for (int i = 0; i < count; i++) {
			if (who[i] == Claims.ABANDONED) {
				continue;
			}
			Object result = who[i] == Claims.DONE ? claims.result(i) : null;
			claims.clear(i);
			if (result instanceof Boolean shown) {
				trusted[i] = true;
				visible[i] = shown;
				continue;
			}
			E entity = entities.get(i);
			if (leftOut(entity, renderers)) {
				continue;
			}
			if (result == UNTRUSTED) {
				trust.decide(entity, renderers.apply(entity));
			}
			visible[i] = test.test(entity);
			if (timed) {
				VISIBLE_CALLS[2]++;
			}
		}
		return visible;
	}

	/**
	 * Every entity's state, added to {@code output} in order ({@code trusted}:
	 * per entity, from {@link #visible}). With many entities, the trusted
	 * ones are made on the helpers while this thread goes on with the rest of
	 * the frame's extraction, and added by {@link #finish}.
	 */
	void extract(List<E> entities, Function<E, Object> renderers, boolean[] trusted, Maker<E, S> maker, List<S> output) {
		finish();
		int count = entities.size();
		lastDrawn = count;
		List<S> states = new ArrayList<>(Collections.nCopies(count, (S) null));
		if (count < PARALLEL_MIN || !gate.enabled()) {
			serial(entities, renderers, maker, states, null);
			addAll(states, output);
			return;
		}
		// Untrusted ones first, on this thread, in order.
		int[] queue = new int[count];
		int queued = 0;
		boolean[] here = new boolean[count];
		for (int i = 0; i < count; i++) {
			if (trusted[i]) {
				queue[queued++] = i;
			} else {
				here[i] = true;
			}
		}
		serial(entities, renderers, maker, states, here);
		Claims claims = new Claims(queued);
		int n = queued;
		int parts = Workers.PARTS;
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = n * p / parts;
			int to = n * (p + 1) / parts;
			jobs.add(() -> {
				hooks.inLevel(true);
				try {
					for (int k = from; k < to; k++) {
						if (!claims.claim(k)) {
							continue;
						}
						int i = queue[k];
						S state = maker.make(entities.get(i), i, true);
						claims.publish(k, state);
					}
				} finally {
					hooks.inLevel(false);
				}
			});
		}
		started = new Started<>(Workers.start(jobs), claims, queue, queued, states, entities, renderers, maker, output);
	}

	/** The states {@link #extract} or {@link #extractLevel} left on the helpers, waited for and added (if any are left). */
	void finish() {
		finishLevel();
		Started<E, S> work = started;
		if (work == null) {
			return;
		}
		started = null;
		int outcome = gate.await(work.work);
		int[] who = settle(work.claims, work.queued, outcome);
		if (outcome == ExtractGate.TIMED_OUT) {
			List<Integer> abandoned = new ArrayList<>();
			for (int k = 0; k < work.queued; k++) {
				if (who[k] == Claims.ABANDONED) {
					abandoned.add(work.queue[k]);
				}
			}
			gaveUp(work.work, "making entity render states", work.entities, abandoned, work.renderers);
		}
		hooks.inLevel(true);
		try {
			for (int k = 0; k < work.queued; k++) {
				int i = work.queue[k];
				if (who[k] == Claims.DONE) {
					work.states.set(i, cast(work.claims.result(k)));
					work.claims.clear(k);
				} else if (who[k] == Claims.MINE && !leftOut(work.entities.get(i), work.renderers)) {
					// Not started by a helper (or the helpers failed and the frame is redone here).
					work.states.set(i, work.maker.make(work.entities.get(i), i, false));
				}
			}
		} finally {
			hooks.inLevel(false);
		}
		addAll(work.states, work.output);
	}

	/**
	 * The level's entities' states, added to {@code output} in order. On the
	 * helpers, in one go per entity: whether it's trusted, whether it's
	 * visible and shown, and its state; meanwhile this thread goes on with the
	 * rest of the frame's extraction. {@link #finish} waits for them, then
	 * does the untrusted ones here, in order.
	 */
	void extractLevel(List<E> entities, Function<E, Object> renderers, Predicate<E> shown, Maker<E, S> maker, List<S> output) {
		finish();
		int count = entities.size();
		if (levelClaims.capacity() < count) {
			levelClaims = new Claims(Math.max(count, levelClaims.capacity() * 2));
		}
		Claims claims = levelClaims;
		claims.reset(count);
		if (count < PARALLEL_MIN || !gate.enabled()) {
			// Nothing claimed: finishLevel does every entity here.
			level = new Level<>(null, entities, count, claims, renderers, shown, maker, output);
			finish();
			return;
		}
		int parts = Workers.PARTS;
		List<Runnable> jobs = new ArrayList<>(parts);
		for (int p = 0; p < parts; p++) {
			int from = count * p / parts;
			int to = count * (p + 1) / parts;
			jobs.add(() -> {
				hooks.inLevel(true);
				try {
					long t0 = timed ? System.nanoTime() : 0;
					long tVisible = 0;
					long tMade = 0;
					for (int i = from; i < to; i++) {
						if (!claims.claim(i)) {
							continue;
						}
						E entity = entities.get(i);
						Object renderer = renderers.apply(entity);
						if (!trust.known(entity, renderer)) {
							claims.publish(i, UNTRUSTED);
							continue;
						}
						long a = timed ? System.nanoTime() : 0;
						boolean visible = shown.test(entity);
						long b = timed ? System.nanoTime() : 0;
						tVisible += b - a;
						S state = null;
						if (visible) {
							state = maker.make(entity, i, true);
							if (timed) {
								long took = System.nanoTime() - b;
								tMade += took;
								if (!hooks.broughtUp()) {
									FULL_NANOS.add(took);
									FULL_COUNT.increment();
								}
							}
						}
						claims.publish(i, state);
					}
					if (timed) {
						JOB_NANOS.add(System.nanoTime() - t0);
						VISIBLE_NANOS.add(tVisible);
						MADE_NANOS.add(tMade);
					}
				} finally {
					hooks.inLevel(false);
				}
			});
		}
		level = new Level<>(Workers.start(jobs), entities, count, claims, renderers, shown, maker, output);
	}

	private void finishLevel() {
		Level<E, S> work = level;
		if (work == null) {
			return;
		}
		level = null;
		int count = work.count;
		Claims claims = work.claims;
		int outcome = work.work == null ? ExtractGate.DONE : gate.await(work.work);
		if (outcome == ExtractGate.TIMED_OUT) {
			// A helper may still publish into these claims (it will be refused): never reuse them.
			levelClaims = new Claims(0);
		}
		int[] who = settle(claims, count, outcome);
		if (outcome == ExtractGate.FAILED) {
			// Every helper is done: drop what they made (the frame is redone here, the game's way).
			claims.reset(count);
		}
		if (outcome == ExtractGate.TIMED_OUT) {
			gaveUp(work.work, "making entity render states", work.entities, abandoned(who, count), work.renderers);
		}
		int drawn = 0;
		hooks.inLevel(true);
		try {
			for (int i = 0; i < count; i++) {
				if (who[i] == Claims.ABANDONED) {
					// A helper is still in it: left out, rather than made here at the same time.
					continue;
				}
				Object result = who[i] == Claims.DONE ? claims.result(i) : UNTRUSTED;
				claims.clear(i);
				S state;
				if (result == UNTRUSTED) {
					E entity = work.entities.get(i);
					if (leftOut(entity, work.renderers)) {
						continue;
					}
					if (who[i] == Claims.DONE) {
						// Looked at here once, so next frame a helper knows.
						trust.decide(entity, work.renderers.apply(entity));
					}
					if (timed) {
						VISIBLE_CALLS[2]++;
					}
					state = work.shown.test(entity) ? work.maker.make(entity, i, false) : null;
				} else {
					state = cast(result);
				}
				if (state != null) {
					work.output.add(state);
					drawn++;
				}
			}
		} finally {
			hooks.inLevel(false);
		}
		lastDrawn = drawn;
	}

	/** Who has each item now that the caller stopped waiting; after a failure, all the caller's (every helper is done). */
	private int[] settle(Claims claims, int count, int outcome) {
		if (settled.length < count) {
			settled = new int[Math.max(count, settled.length * 2)];
		}
		int[] who = settled;
		for (int i = 0; i < count; i++) {
			who[i] = outcome == ExtractGate.FAILED ? Claims.MINE : claims.settle(i);
		}
		return who;
	}

	private static List<Integer> abandoned(int[] who, int count) {
		List<Integer> out = new ArrayList<>(0);
		for (int i = 0; i < count; i++) {
			if (who[i] == Claims.ABANDONED) {
				out.add(i);
			}
		}
		return out;
	}

	/** On this thread: every entity, or only those marked in {@code only}; those left out stay null. */
	private void serial(List<E> entities, Function<E, Object> renderers, Maker<E, S> maker, List<S> states, boolean[] only) {
		hooks.inLevel(true);
		try {
			for (int i = 0; i < entities.size(); i++) {
				if ((only == null || only[i]) && !leftOut(entities.get(i), renderers)) {
					states.set(i, maker.make(entities.get(i), i, false));
				}
			}
		} finally {
			hooks.inLevel(false);
		}
	}

	private static <S> void addAll(List<S> states, List<S> output) {
		for (S state : states) {
			// None for an entity left out.
			if (state != null) {
				output.add(state);
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static <S> S cast(Object result) {
		return (S) result;
	}
}
