package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * {@link EntityStates} (the code behind ParallelExtract.extractLevel,
 * extract, visible and finish) with a helper stuck in an entity: the render
 * thread never hangs, never makes a state with the stuck renderer while the
 * helper is in it (that frame or later), every other entity is made exactly
 * once and in order, the helpers aren't used again, and nothing is kept.
 */
class EntityStatesTest {
	private static final int COUNT = 400;
	private static final long TIMEOUT = TimeUnit.MILLISECONDS.toNanos(200);

	/** Renderers: one a helper gets stuck in, the game's others, and an untrusted one (a mod's). */
	static final class StuckRenderer {}

	static final class OkRenderer {}

	static final class ModRenderer {}

	private static final StuckRenderer STUCK = new StuckRenderer();
	private static final OkRenderer OK = new OkRenderer();
	private static final ModRenderer MOD = new ModRenderer();

	/** Entities by index: every 10th has the stuck renderer, every 7th a mod's; the rest the game's. */
	private static Object renderer(String entity) {
		int i = Integer.parseInt(entity.substring(1));
		return i % 10 == 0 ? STUCK : i % 7 == 0 ? MOD : OK;
	}

	private static final Function<String, Object> RENDERERS = EntityStatesTest::renderer;

	private static List<String> entities() {
		List<String> out = new ArrayList<>();
		for (int i = 0; i < COUNT; i++) {
			out.add("e" + i);
		}
		return out;
	}

	private static final EntityStates.Trust<String> TRUST = new EntityStates.Trust<>() {
		@Override
		public boolean known(String entity, Object renderer) {
			return renderer != MOD;
		}

		@Override
		public boolean decide(String entity, Object renderer) {
			return renderer != MOD;
		}
	};

	private static EntityStates<String, String> states(ExtractGate gate) {
		return new EntityStates<>(gate, TRUST, making -> {}, false);
	}

	/** Makes states, noting who made which; the first helper to make a stuck-renderer entity stays in it until released. */
	private static final class Maker implements EntityStates.Maker<String, String> {
		final Thread caller = Thread.currentThread();
		final Map<String, AtomicInteger> made = new ConcurrentHashMap<>();
		final Map<String, Thread> by = new ConcurrentHashMap<>();
		final AtomicBoolean taken = new AtomicBoolean();
		final CountDownLatch inside = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		volatile String stuckOn;

		@Override
		public String make(String entity, int index, boolean helper) {
			made.computeIfAbsent(entity, e -> new AtomicInteger()).incrementAndGet();
			by.put(entity, Thread.currentThread());
			if (renderer(entity) == STUCK) {
				if (Thread.currentThread() == caller) {
					throw new AssertionError("the render thread made " + entity + " with the stuck renderer");
				}
				if (taken.compareAndSet(false, true)) {
					stuckOn = entity;
					inside.countDown();
					try {
						release.await();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
			}
			return "state " + entity;
		}

		int times(String entity) {
			AtomicInteger n = made.get(entity);
			return n == null ? 0 : n.get();
		}
	}

	private interface Body {
		void run() throws Exception;
	}

	private static void bounded(Body body) {
		assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
			body.run();
			return null;
		});
	}

	private static void awaitFinished(EntityStates<String, String> states) throws InterruptedException {
		long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (states.active() && System.nanoTime() < until) {
			Thread.sleep(5);
		}
		assertFalse(states.active(), "back to the game's own code once the helper came out");
	}

	@Test
	void levelFrameWithAStuckHelper() {
		bounded(EntityStatesTest::levelFrame);
	}

	private static void levelFrame() throws Exception {
		ExtractGate gate = new ExtractGate(true, TIMEOUT);
		EntityStates<String, String> states = states(gate);
		Maker maker = new Maker();
		List<String> entities = entities();
		Workers.load(10_000);
		try {
			List<String> output = new ArrayList<>();
			states.extractLevel(entities, RENDERERS, e -> true, maker, output);
			assertTrue(maker.inside.await(10, TimeUnit.SECONDS), "a helper got stuck");
			long t0 = System.nanoTime();
			states.finish();
			assertTrue(System.nanoTime() - t0 >= TimeUnit.MILLISECONDS.toNanos(150), "waited the time-out");

			assertFalse(gate.enabled(), "helpers off for good");
			assertTrue(states.active(), "still through here while the helper is stuck");
			String stuckOn = maker.stuckOn;
			List<String> expected = new ArrayList<>();
			for (String entity : entities) {
				if (renderer(entity) == STUCK) {
					// Made only if a helper finished it before getting stuck; never by the render thread (the maker checks).
					assertTrue(maker.times(entity) <= 1, entity);
					if (maker.times(entity) == 1 && !entity.equals(stuckOn)) {
						expected.add("state " + entity);
					}
				} else {
					assertEquals(1, maker.times(entity), entity + " made exactly once");
					expected.add("state " + entity);
				}
				if (renderer(entity) == MOD) {
					assertEquals(maker.caller, maker.by.get(entity), "untrusted ones on the render thread");
				}
			}
			assertFalse(output.contains("state " + stuckOn), "the stuck one is left out");
			assertEquals(expected, output, "in order, each once");
			assertEquals(0, states.held(), "no results kept past the frame");

			// Next frame: no helpers; the stuck renderer's entities are still left out while it's in there.
			Maker next = new Maker();
			List<String> nextOutput = new ArrayList<>();
			states.extractLevel(entities, RENDERERS, e -> true, next, nextOutput);
			states.finish();
			for (String entity : entities) {
				if (renderer(entity) == STUCK) {
					assertEquals(0, next.times(entity), entity + " left out while the helper is stuck");
				} else {
					assertEquals(1, next.times(entity));
					assertEquals(next.caller, next.by.get(entity), "on the render thread");
				}
			}
		} finally {
			maker.release.countDown();
		}
		awaitFinished(states);
	}

	@Test
	void failedFrameIsRedoneAndKeepsNothing() {
		bounded(() -> {
			ExtractGate gate = new ExtractGate(true, TimeUnit.SECONDS.toNanos(3));
			EntityStates<String, String> states = states(gate);
			Workers.load(10_000);
			Thread caller = Thread.currentThread();
			AtomicInteger made = new AtomicInteger();
			List<String> output = new ArrayList<>();
			states.extractLevel(entities(), RENDERERS, e -> true, (entity, i, helper) -> {
				if (entity.equals("e398") && Thread.currentThread() != caller) {
					throw new IllegalStateException("boom");
				}
				made.incrementAndGet();
				return "state " + entity;
			}, output);
			states.finish();
			assertFalse(gate.enabled());
			assertFalse(states.active());
			assertEquals(COUNT, output.size(), "the whole frame redone on the render thread");
			assertEquals(0, states.held(), "the helpers' states aren't kept");
		});
	}

	/** 26.1: visibility tested on the helpers times out; the frame's states must then not go to the helpers again. */
	@Test
	void extractAfterVisibilityTimedOut() {
		bounded(EntityStatesTest::visibleThenExtract);
	}

	private static void visibleThenExtract() throws Exception {
		ExtractGate gate = new ExtractGate(true, TIMEOUT);
		EntityStates<String, String> states = states(gate);
		List<String> entities = entities();
		Thread caller = Thread.currentThread();
		CountDownLatch inside = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicBoolean taken = new AtomicBoolean();
		Workers.load(10_000);
		try {
			boolean[] trusted = new boolean[COUNT];
			boolean[] visible = states.visible(entities, RENDERERS, entity -> {
				if (renderer(entity) == STUCK) {
					assertTrue(Thread.currentThread() != caller, "the render thread tested " + entity + " with the stuck renderer");
					if (taken.compareAndSet(false, true)) {
						inside.countDown();
						try {
							release.await();
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
				}
				return true;
			}, trusted);
			assertEquals(0, inside.getCount(), "a helper got stuck");
			assertFalse(gate.enabled());
			List<String> shown = new ArrayList<>();
			boolean[] shownTrusted = new boolean[COUNT];
			for (int i = 0; i < COUNT; i++) {
				if (visible[i]) {
					shownTrusted[shown.size()] = trusted[i];
					shown.add(entities.get(i));
				}
			}
			Maker maker = new Maker();
			List<String> output = new ArrayList<>();
			long t0 = System.nanoTime();
			states.extract(shown, RENDERERS, shownTrusted, maker, output);
			states.finish();
			assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(150), "no second wait for the stuck helper");
			int expected = 0;
			for (String entity : shown) {
				if (renderer(entity) == STUCK) {
					// Tested visible on a helper before the other one got stuck: still not made while it's in there.
					assertEquals(0, maker.times(entity), entity);
				} else {
					assertEquals(maker.caller, maker.by.get(entity), "made on the render thread, not handed to the helpers");
					expected++;
				}
			}
			assertEquals(expected, output.size());
		} finally {
			release.countDown();
		}
		awaitFinished(states);
	}

	/** 26.1: states made on the helpers time out in finish. */
	@Test
	void extractFrameWithAStuckHelper() {
		bounded(EntityStatesTest::extractFrame);
	}

	private static void extractFrame() throws Exception {
		ExtractGate gate = new ExtractGate(true, TIMEOUT);
		EntityStates<String, String> states = states(gate);
		List<String> entities = entities();
		boolean[] trusted = new boolean[COUNT];
		for (int i = 0; i < COUNT; i++) {
			trusted[i] = renderer(entities.get(i)) != MOD;
		}
		Maker maker = new Maker();
		Workers.load(10_000);
		try {
			List<String> output = new ArrayList<>();
			states.extract(entities, RENDERERS, trusted, maker, output);
			assertTrue(maker.inside.await(10, TimeUnit.SECONDS));
			states.finish();
			assertFalse(gate.enabled());
			String stuckOn = maker.stuckOn;
			assertFalse(output.contains("state " + stuckOn));
			for (String entity : entities) {
				if (renderer(entity) != STUCK) {
					assertEquals(1, maker.times(entity), entity);
					assertTrue(output.contains("state " + entity));
				}
			}
		} finally {
			maker.release.countDown();
		}
		awaitFinished(states);
	}

	@Test
	void normalFramesUseTheHelpersAndKeepNothing() {
		bounded(() -> {
			ExtractGate gate = new ExtractGate(true, TimeUnit.SECONDS.toNanos(3));
			EntityStates<String, String> states = states(gate);
			Workers.load(10_000);
			for (int frame = 0; frame < 3; frame++) {
				List<String> output = new ArrayList<>();
				states.extractLevel(entities(), RENDERERS, e -> true, (entity, i, helper) -> "state " + entity, output);
				states.finish();
				assertEquals(entities().stream().map(e -> "state " + e).toList(), output);
				assertEquals(0, states.held());
			}
			assertTrue(gate.enabled());
		});
	}
}
