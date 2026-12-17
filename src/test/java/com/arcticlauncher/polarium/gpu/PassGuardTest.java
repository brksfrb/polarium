package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Crash group 1058/1055 (26.4, TaCZ): Polarium set a pipeline compiled for 'Color + Depth' in TaCZ's
 * 'hand stencil' pass. RenderPearl threw, the batch's debug group stayed open, and closing the pass
 * killed the frame ("Render pass had debug groups left open!"). These tests run the draw rules
 * against a pass that checks what RenderPearl's FrontendRenderPass checks.
 */
class PassGuardTest {
	/** A subpass: equal by layout key and index, like RenderPassLayout.Subpass (not by identity). */
	record Subpass(String layoutKey, int index) {}

	static final Subpass COLOR_DEPTH = new Subpass("RGBA8+D32", 0);
	static final Subpass TACZ_HAND_STENCIL = new Subpass("RGBA8+D32S8", 0);

	/** FrontendRenderPass's bookkeeping: debug group depth, subpass check in setPipeline, check on close. */
	static final class FakePass {
		final Subpass active;
		int debugGroups;
		int pipelinesSet;
		int draws;
		boolean closed;

		FakePass(Subpass active) {
			this.active = active;
		}

		void pushDebugGroup() {
			debugGroups++;
		}

		void popDebugGroup() {
			if (debugGroups == 0) {
				throw new IllegalStateException("Can't pop more debug groups than was pushed!");
			}
			debugGroups--;
		}

		void setPipeline(Subpass compiledFor) {
			if (!compiledFor.equals(active)) {
				throw new IllegalArgumentException("Pipeline was compiled for Subpass " + compiledFor + " which is not compatible with active Subpass " + active);
			}
			pipelinesSet++;
		}

		void draw() {
			draws++;
		}

		/** What the game does with its pass after Polarium's batches: its own draw, then close. */
		void vanillaDrawAndClose() {
			pushDebugGroup();
			setPipeline(active);
			draw();
			popDebugGroup();
			if (debugGroups != 0) {
				throw new IllegalStateException("Render pass had debug groups left open!");
			}
			closed = true;
		}
	}

	/** A batch: its pipeline's subpass (null: not compiled yet), and whether its draw throws. */
	record Batch(String name, Subpass compiledFor, boolean throwsInDraw) {}

	/** PassGuard.Target over the fake pass, like GpuBatches.Drawer over the real one. */
	static final class Drawer implements PassGuard.Target<Batch, Subpass> {
		final FakePass pass;
		final List<String> drawn = new ArrayList<>();
		final List<String> misfits = new ArrayList<>();

		Drawer(FakePass pass) {
			this.pass = pass;
		}

		@Override
		public Subpass compiled(Batch batch) {
			return batch.compiledFor();
		}

		@Override
		public boolean fits(Batch batch, Subpass compiled) {
			return PassGuard.sameSubpass(compiled, pass.active);
		}

		@Override
		public void misfit(Batch batch, Subpass compiled) {
			misfits.add(batch.name());
		}

		@Override
		public void open(Batch batch) {
			pass.pushDebugGroup();
		}

		@Override
		public void draw(Batch batch, Subpass compiled) {
			pass.setPipeline(compiled);
			if (batch.throwsInDraw()) {
				throw new IllegalStateException("draw failed: " + batch.name());
			}
			pass.draw();
			drawn.add(batch.name());
		}

		@Override
		public void close() {
			pass.popDebugGroup();
		}
	}

	/** The 0.33.1 drawInto, step for step: push, setPipeline, draw, pop, with nothing in between to catch. */
	static void drawLikeBefore(FakePass pass, List<Batch> batches) {
		for (Batch batch : batches) {
			if (batch.compiledFor() == null) {
				continue;
			}
			pass.pushDebugGroup();
			pass.setPipeline(batch.compiledFor());
			pass.draw();
			pass.popDebugGroup();
		}
	}

	@Test
	void theOldDrawLeftTheDebugGroupOpenInTaczsPass() {
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		List<Batch> batches = List.of(new Batch("arm", COLOR_DEPTH, false));
		assertThrows(IllegalArgumentException.class, () -> drawLikeBefore(pass, batches));
		assertEquals(1, pass.debugGroups);
		IllegalStateException crash = assertThrows(IllegalStateException.class, pass::vanillaDrawAndClose);
		assertEquals("Render pass had debug groups left open!", crash.getMessage());
	}

	@Test
	void foreignSubpassDrawsNothingAndLeavesThePassToTheGame() {
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		Drawer drawer = new Drawer(pass);
		List<Batch> batches = List.of(new Batch("arm", COLOR_DEPTH, false), new Batch("item", COLOR_DEPTH, false));

		int misfits = assertDoesNotThrow(() -> PassGuard.drawGroup(batches, drawer));

		assertEquals(2, misfits);
		assertEquals(List.of("arm", "item"), drawer.misfits);
		assertEquals(0, pass.pipelinesSet, "no pipeline may be set in a pass it wasn't compiled for");
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
		assertTrue(pass.closed);
	}

	@Test
	void matchingSubpassDrawsEveryReadyBatch() {
		FakePass pass = new FakePass(new Subpass("RGBA8+D32", 0)); // equal, not the same object
		Drawer drawer = new Drawer(pass);
		List<Batch> batches = List.of(new Batch("a", COLOR_DEPTH, false), new Batch("compiling", null, false),
				new Batch("b", COLOR_DEPTH, false));

		assertEquals(0, PassGuard.drawGroup(batches, drawer));

		assertEquals(List.of("a", "b"), drawer.drawn);
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
	}

	@Test
	void aThrowingDrawStillClosesItsDebugGroup() {
		FakePass pass = new FakePass(COLOR_DEPTH);
		Drawer drawer = new Drawer(pass);
		List<Batch> batches = List.of(new Batch("a", COLOR_DEPTH, false), new Batch("broken", COLOR_DEPTH, true),
				new Batch("c", COLOR_DEPTH, false));

		IllegalStateException e = assertThrows(IllegalStateException.class, () -> PassGuard.drawGroup(batches, drawer));

		assertEquals("draw failed: broken", e.getMessage(), "the draw's own exception, not one from closing its group");
		assertEquals(0, pass.debugGroups, "pushes and pops balanced");
		assertEquals(List.of("a"), drawer.drawn);
		// The pass isn't poisoned: the game draws the rest of the group and closes it.
		assertDoesNotThrow(pass::vanillaDrawAndClose);
		assertTrue(pass.closed);
	}

	@Test
	void onlyTheBatchesThatDontFitAreSkipped() {
		FakePass pass = new FakePass(COLOR_DEPTH);
		Drawer drawer = new Drawer(pass);
		Subpass colorOnly = new Subpass("RGBA8", 0);
		List<Batch> batches = List.of(new Batch("tag", COLOR_DEPTH, false), new Batch("seeThroughTag", colorOnly, false));

		assertEquals(1, PassGuard.drawGroup(batches, drawer));

		assertEquals(List.of("tag"), drawer.drawn);
		assertEquals(List.of("seeThroughTag"), drawer.misfits);
		assertEquals(0, pass.debugGroups);
	}

	@Test
	void knownSubpassesMatchByEqualityNotIdentity() {
		Object[] known = {COLOR_DEPTH, new Subpass("RGBA8", 0)};
		assertTrue(PassGuard.isKnown(new Subpass("RGBA8+D32", 0), known));
		assertFalse(PassGuard.isKnown(TACZ_HAND_STENCIL, known));
		assertFalse(PassGuard.isKnown(new Subpass("RGBA8+D32", 1), known));
		assertFalse(PassGuard.isKnown(null, known));
		assertTrue(PassGuard.sameSubpass(COLOR_DEPTH, new Subpass("RGBA8+D32", 0)));
		assertFalse(PassGuard.sameSubpass(COLOR_DEPTH, TACZ_HAND_STENCIL));
		assertFalse(PassGuard.sameSubpass(null, COLOR_DEPTH));
	}

	@Test
	void aContextWhosePassWasForeignIsLeftToTheGameUntilItIsTheGamesAgain() {
		PassGuard.Contexts contexts = new PassGuard.Contexts(4);
		Object world = new Object();
		Object hand = new Object();

		// Frame 1: both capture (nothing known yet); the hand's pass turns out to be TaCZ's.
		contexts.begin(world);
		assertTrue(contexts.capturing());
		contexts.observe(true);
		contexts.begin(hand);
		assertTrue(contexts.capturing());
		contexts.observe(false);
		contexts.observe(true);

		// Frame 2: the world keeps the GPU path, the hand goes to the game; still TaCZ's pass.
		contexts.begin(world);
		assertTrue(contexts.capturing());
		contexts.observe(true);
		contexts.begin(hand);
		assertFalse(contexts.capturing());
		contexts.observe(false);

		// Frame 3: still foreign last time: still the game's. This time the pass is the game's own again.
		contexts.begin(hand);
		assertFalse(contexts.capturing());
		contexts.observe(true);

		// Frame 4: the hand is back on the GPU path (not off for good).
		contexts.begin(hand);
		assertTrue(contexts.capturing());
	}

	@Test
	void contextsReuseTheirSlotsWithoutGrowing() {
		PassGuard.Contexts contexts = new PassGuard.Contexts(2);
		Object a = new Object();
		Object b = new Object();
		Object c = new Object();
		contexts.begin(a);
		contexts.observe(false);
		contexts.begin(b);
		contexts.begin(c); // takes a's slot: a starts over
		contexts.begin(a);
		assertTrue(contexts.capturing());
		contexts.clear();
		assertTrue(contexts.capturing());
		contexts.observe(false); // no current context: ignored
		contexts.begin(b);
		assertTrue(contexts.capturing());
	}

	@Test
	void theGameWideContextsStartCapturing() {
		PassGuard.CONTEXTS.clear();
		assertTrue(PassGuard.CONTEXTS.capturing());
	}
}
