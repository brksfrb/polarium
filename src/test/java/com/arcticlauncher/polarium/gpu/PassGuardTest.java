package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Crash group 1058/1055 (26.4, TaCZ): Polarium set a pipeline compiled for 'Color + Depth' in TaCZ's
 * 'hand stencil' pass. RenderPearl threw, the batch's debug group stayed open, and closing the pass
 * killed the frame ("Render pass had debug groups left open!"). These tests run the draw rules
 * against a pass that checks what RenderPearl's FrontendRenderPass checks, over the call sequences
 * 26.4 really makes (GameRenderer, LevelRenderer, GuiRenderer, PictureInPictureRenderer): models are
 * captured when a frame is prepared, before any pass is open, and must be drawn in whatever pass the
 * frame then gets, exactly once.
 */
class PassGuardTest {
	/** A subpass: equal by layout key and index, like RenderPassLayout.Subpass (not by identity). */
	record Subpass(String layoutKey, int index) {}

	static final Subpass COLOR_DEPTH = new Subpass("RGBA8+D32", 0);
	static final Subpass COLOR_ONLY = new Subpass("RGBA8", 0);
	static final Subpass WATER_MASK = new Subpass("D32", 0);
	static final Subpass TACZ_HAND_STENCIL = new Subpass("RGBA8+D32S8", 0);

	/** A compiled pipeline: what it was compiled for, and whether a resource reload freed it. */
	static final class Compiled {
		final String twin;
		final Subpass subpass;
		boolean closed;

		Compiled(String twin, Subpass subpass) {
			this.twin = twin;
			this.subpass = subpass;
		}
	}

	/**
	 * A twin like InstancedPipelines.Twin: made for one subpass (its own async compile), and compiled
	 * for any other subpass on first use there, like the game's PipelineCache.get.
	 */
	static final class Twin implements PassGuard.Compiler<Subpass, Compiled> {
		final String name;
		final Subpass madeFor;
		final Compiled own;
		final PassGuard.Variants<Subpass, Compiled> variants = new PassGuard.Variants<>();
		final List<Subpass> compiledFor = new ArrayList<>();
		/** Subpasses the game couldn't compile this pipeline for either. */
		final List<Subpass> cannot = new ArrayList<>();

		Twin(String name, Subpass madeFor) {
			this.name = name;
			this.madeFor = madeFor;
			this.own = new Compiled(name, madeFor);
		}

		@Override
		public @Nullable Compiled compile(Subpass subpass) {
			compiledFor.add(subpass);
			if (cannot.contains(subpass)) {
				return null;
			}
			return new Compiled(name, subpass);
		}

		@Override
		public boolean isClosed(Compiled compiled) {
			return compiled.closed;
		}

		/** InstancedPipelines.compiledFor. */
		@Nullable Compiled forSubpass(Subpass active) {
			Compiled mine = PassGuard.sameSubpass(madeFor, active) && !own.closed ? own : null;
			return PassGuard.pick(mine, active, variants, this);
		}
	}

	/** FrontendRenderPass's bookkeeping: debug group depth, subpass check in setPipeline, check on close. */
	static final class FakePass {
		final Subpass active;
		int debugGroups;
		int pipelinesSet;
		int draws;
		boolean closed;
		final List<Supplier<String>> labels = new ArrayList<>();

		FakePass(Subpass active) {
			this.active = active;
		}

		void pushDebugGroup(Supplier<String> label) {
			labels.add(label);
			debugGroups++;
		}

		void popDebugGroup() {
			if (debugGroups == 0) {
				throw new IllegalStateException("Can't pop more debug groups than was pushed!");
			}
			debugGroups--;
		}

		void setPipeline(Compiled compiled) {
			if (!compiled.subpass.equals(active)) {
				throw new IllegalArgumentException("Pipeline was compiled for Subpass " + compiled.subpass
						+ " which is not compatible with active Subpass " + active);
			}
			pipelinesSet++;
		}

		void draw() {
			draws++;
		}

		/** What the game does with its pass after Polarium's batches: its own draw, then close. */
		void vanillaDrawAndClose() {
			pushDebugGroup(() -> "vanilla");
			setPipeline(new Compiled("vanilla", active));
			draw();
			popDebugGroup();
			if (debugGroups != 0) {
				throw new IllegalStateException("Render pass had debug groups left open!");
			}
			closed = true;
		}
	}

	/** A captured batch: its twin, how many models (instances) it holds, and whether its draw throws. */
	record Batch(String name, Twin twin, int instances, boolean throwsInDraw) {
		Batch(String name, Twin twin) {
			this(name, twin, 1, false);
		}
	}

	/** PassGuard.Target over the fake pass, like GpuBatches.Drawer / GpuText.Drawer over the real one. */
	static final class Drawer implements PassGuard.Target<Batch, Compiled> {
		final FakePass pass;
		final List<String> drawn = new ArrayList<>();
		final List<String> unfit = new ArrayList<>();

		Drawer(FakePass pass) {
			this.pass = pass;
		}

		@Override
		public boolean empty(Batch batch) {
			return batch.instances() == 0;
		}

		@Override
		public @Nullable Compiled compiled(Batch batch) {
			return batch.twin().forSubpass(pass.active);
		}

		@Override
		public boolean fits(Batch batch, Compiled compiled) {
			return PassGuard.sameSubpass(compiled.subpass, pass.active);
		}

		@Override
		public void unfit(Batch batch) {
			unfit.add(batch.name());
		}

		@Override
		public void open(Batch batch) {
			pass.pushDebugGroup(PassGuard.debugLabel(batch.name()));
		}

		@Override
		public void draw(Batch batch, Compiled compiled) {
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

	/** Draws one group into a new pass of {@code subpass} the way 26.4 does, closing it; what was drawn. */
	static List<String> execute(Subpass subpass, List<Batch> group) {
		FakePass pass = new FakePass(subpass);
		Drawer drawer = new Drawer(pass);
		assertEquals(0, PassGuard.drawGroup(group, drawer), "every captured batch is drawn in " + subpass);
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
		return drawer.drawn;
	}

	// ---- The crash itself and exception safety ----

	/** The 0.33.1 drawInto, step for step: push, setPipeline, draw, pop, with nothing in between to catch. */
	static void drawLikeBefore(FakePass pass, List<Batch> batches) {
		for (Batch batch : batches) {
			pass.pushDebugGroup(() -> batch.name());
			pass.setPipeline(batch.twin().own);
			pass.draw();
			pass.popDebugGroup();
		}
	}

	@Test
	void theOldDrawLeftTheDebugGroupOpenInTaczsPass() {
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		List<Batch> batches = List.of(new Batch("arm", new Twin("entity_cutout", COLOR_DEPTH)));
		assertThrows(IllegalArgumentException.class, () -> drawLikeBefore(pass, batches));
		assertEquals(1, pass.debugGroups);
		IllegalStateException crash = assertThrows(IllegalStateException.class, pass::vanillaDrawAndClose);
		assertEquals("Render pass had debug groups left open!", crash.getMessage());
	}

	@Test
	void inTaczsPassEveryBatchDrawsWithItsTwinCompiledForThatPass() {
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		Twin item = new Twin("item", COLOR_DEPTH);
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		Drawer drawer = new Drawer(pass);

		assertEquals(0, assertDoesNotThrow(() -> PassGuard.drawGroup(List.of(new Batch("arm", cutout), new Batch("gun", item)), drawer)));

		assertEquals(List.of("arm", "gun"), drawer.drawn);
		assertEquals(2, pass.pipelinesSet, "set only pipelines compiled for the hand stencil subpass");
		assertEquals(List.of(TACZ_HAND_STENCIL), cutout.compiledFor);
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
	}

	@Test
	void aThrowingDrawStillClosesItsDebugGroup() {
		Twin twin = new Twin("entity_cutout", COLOR_DEPTH);
		FakePass pass = new FakePass(COLOR_DEPTH);
		Drawer drawer = new Drawer(pass);
		List<Batch> batches = List.of(new Batch("a", twin), new Batch("broken", twin, 1, true), new Batch("c", twin));

		IllegalStateException e = assertThrows(IllegalStateException.class, () -> PassGuard.drawGroup(batches, drawer));

		assertEquals("draw failed: broken", e.getMessage(), "the draw's own exception, not one from closing its group");
		assertEquals(0, pass.debugGroups, "pushes and pops balanced");
		assertEquals(List.of("a"), drawer.drawn);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
		assertTrue(pass.closed);
	}

	@Test
	void aThrowingDrawInAForeignPassStillClosesItsDebugGroup() {
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		Drawer drawer = new Drawer(pass);
		List<Batch> batches = List.of(new Batch("broken", new Twin("item", COLOR_DEPTH), 1, true));
		assertThrows(IllegalStateException.class, () -> PassGuard.drawGroup(batches, drawer));
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);
	}

	@Test
	void aSubpassThePipelineCantBeCompiledForSetsNothingAndStaysBalanced() {
		Twin twin = new Twin("entity_cutout", COLOR_DEPTH);
		twin.cannot.add(TACZ_HAND_STENCIL);
		FakePass pass = new FakePass(TACZ_HAND_STENCIL);
		Drawer drawer = new Drawer(pass);

		assertEquals(1, PassGuard.drawGroup(List.of(new Batch("arm", twin)), drawer));
		assertEquals(List.of("arm"), drawer.unfit, "reported (InstancedPipelines.unfit hands the render type back to the game)");
		assertEquals(0, pass.pipelinesSet);
		assertEquals(0, pass.debugGroups);
		assertDoesNotThrow(pass::vanillaDrawAndClose);

		// Not tried again every frame.
		PassGuard.drawGroup(List.of(new Batch("arm", twin)), new Drawer(new FakePass(TACZ_HAND_STENCIL)));
		assertEquals(1, twin.compiledFor.size());
		assertTrue(twin.variants.failed(TACZ_HAND_STENCIL));
	}

	@Test
	void emptyBatchesArePassedOver() {
		FakePass pass = new FakePass(COLOR_DEPTH);
		Drawer drawer = new Drawer(pass);
		assertEquals(0, PassGuard.drawGroup(List.of(new Batch("none", new Twin("text", COLOR_DEPTH), 0, false)), drawer));
		assertEquals(List.of(), drawer.unfit);
		assertEquals(0, pass.debugGroups);
	}

	// ---- The real 26.4 call sequences ----

	/**
	 * GameRenderer.renderItemInHand and render3dHud both prepareFrame(handAndScreenSubmitNodeStorage),
	 * every frame: the hand's models are drawn in TaCZ's hand stencil pass (when TaCZ holds a gun),
	 * then the screen's (render3dHud) in COLOR_DEPTH. The hand's gun and arm must be drawn every
	 * frame. (Before: the storage's context flipped between skip and capture each frame, and a
	 * captured hand frame then drew nothing in TaCZ's pass: the gun vanished.)
	 */
	@Test
	void handAndScreenShareAStorageAndTheHandDrawsInTaczsPassEveryFrame() {
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		Twin item = new Twin("item", COLOR_DEPTH);
		Twin glint = new Twin("glint", COLOR_DEPTH);
		Object storage = new Object();
		for (int frame = 0; frame < 120; frame++) {
			boolean taczHoldsAGun = frame % 7 != 3; // and sometimes not: the game's own pass
			// renderItemInHand: prepare (capture), then draw in TaCZ's pass or COLOR_DEPTH.
			List<Batch> hand = capture(storage, new Batch("arm", cutout), new Batch("gun", item), new Batch("gunGlint", glint));
			assertEquals(List.of("arm", "gun", "gunGlint"), execute(taczHoldsAGun ? TACZ_HAND_STENCIL : COLOR_DEPTH, hand), "frame " + frame);
			// render3dHud: the same storage prepared again, drawn in COLOR_DEPTH.
			List<Batch> screen = capture(storage, new Batch("hudItem", item));
			assertEquals(List.of("hudItem"), execute(COLOR_DEPTH, screen), "frame " + frame);
		}
		// Compiled once for TaCZ's pass, then reused (nothing per frame).
		assertEquals(List.of(TACZ_HAND_STENCIL), cutout.compiledFor);
		assertEquals(List.of(TACZ_HAND_STENCIL), item.compiledFor);
		assertEquals(1, item.variants.size());
	}

	/**
	 * The world frame with a boat in view: LevelRenderer.executeWaterMask draws the boat's water mask
	 * in RenderPassLayouts.WATER_MASK. The world's models (crowd players' stand-ins, items, tags) keep
	 * drawing on the GPU path every frame. (Before: WATER_MASK counted as foreign, the world context
	 * was skipped, and crowd players taken at submit time vanished.)
	 */
	@Test
	void aBoatsWaterMaskPassLeavesTheWorldOnTheGpuPath() {
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		Twin item = new Twin("item", COLOR_DEPTH);
		Twin tag = new Twin("text", COLOR_DEPTH);
		Object world = new Object();
		for (int frame = 0; frame < 60; frame++) {
			List<Batch> solid = capture(world, new Batch("crowdStandIns", cutout, 500, false), new Batch("droppedItems", item));
			List<Batch> waterMask = capture(world); // the boat's water mask: the game's, nothing of Polarium's
			List<Batch> tags = capture(world, new Batch("nameTags", tag));
			assertEquals(List.of("crowdStandIns", "droppedItems"), execute(COLOR_DEPTH, solid), "frame " + frame);
			assertEquals(List.of(), execute(WATER_MASK, waterMask));
			assertEquals(List.of("nameTags"), execute(COLOR_DEPTH, tags), "frame " + frame);
		}
		assertEquals(List.of(), cutout.compiledFor, "nothing to compile: the world only ever used the twins' own subpass");
	}

	/**
	 * More frame contexts than the old 4 slots: the world, the hand / screen, GuiItemAtlas and one per
	 * PictureInPictureRenderer (player in the inventory, entity previews, a book's ...), each its own
	 * storage, some in TaCZ's pass. Every one draws all its models every frame.
	 */
	@Test
	void manyContextsWithPictureInPictureViewsAllDrawEveryFrame() {
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		Twin item = new Twin("item", COLOR_DEPTH);
		Map<String, Subpass> contexts = new HashMap<>();
		contexts.put("world", COLOR_DEPTH);
		contexts.put("hand", TACZ_HAND_STENCIL);
		contexts.put("screen", COLOR_DEPTH);
		contexts.put("guiItemAtlas", COLOR_DEPTH);
		for (int i = 0; i < 4; i++) {
			contexts.put("pip" + i, COLOR_DEPTH);
		}
		for (int frame = 0; frame < 50; frame++) {
			for (Map.Entry<String, Subpass> context : contexts.entrySet()) {
				List<Batch> group = capture(context.getKey(), new Batch(context.getKey() + ":model", cutout), new Batch(context.getKey() + ":item", item));
				assertEquals(List.of(context.getKey() + ":model", context.getKey() + ":item"), execute(context.getValue(), group),
						context.getKey() + " frame " + frame);
			}
		}
	}

	/**
	 * Crowd stand-ins are taken when the level's entities are submitted (Crowd.beginFrame: the GPU path
	 * is on), long before their pass is known. Whatever pass the world then gets, the stand-ins are
	 * drawn: there is no later "not capturing" decision that could drop them.
	 */
	@Test
	void crowdStandInsTakenAtSubmitAreDrawnInAnyPass() {
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		Twin item = new Twin("item", COLOR_DEPTH);
		Twin tag = new Twin("text_see_through", COLOR_ONLY);
		Subpass[] passes = {COLOR_DEPTH, TACZ_HAND_STENCIL, new Subpass("some mod's world layout", 0), COLOR_DEPTH};
		for (int frame = 0; frame < 40; frame++) {
			Subpass subpass = passes[frame % passes.length];
			List<Batch> group = capture("world", new Batch("players", cutout, 2000, false), new Batch("heldItems", item, 2000, false),
					new Batch("tags", tag, 2000, false));
			assertEquals(List.of("players", "heldItems", "tags"), execute(subpass, group), "frame " + frame + " in " + subpass);
		}
	}

	/**
	 * renderAllFeatures (hand, screen, PiP, item atlas) runs executeSeeThrough inside a COLOR_DEPTH
	 * pass; the world draws see-through tags in COLOR_ONLY. A see-through tag in the GUI / hand draws
	 * there, and the world's see-through tags keep drawing with their own twin. (Before: one GUI tag
	 * rejected the see-through twin for the session.)
	 */
	@Test
	void seeThroughTextInColorDepthPassesDrawsAndRejectsNothing() {
		Twin seeThrough = new Twin("text_see_through", COLOR_ONLY);
		for (int frame = 0; frame < 30; frame++) {
			assertEquals(List.of("guiTag"), execute(COLOR_DEPTH, capture("screen", new Batch("guiTag", seeThrough))), "frame " + frame);
			assertEquals(List.of("worldTag"), execute(COLOR_ONLY, capture("world", new Batch("worldTag", seeThrough))), "frame " + frame);
		}
		assertEquals(List.of(COLOR_DEPTH), seeThrough.compiledFor, "compiled for COLOR_DEPTH once; COLOR_ONLY is its own");
		assertFalse(seeThrough.variants.failed(COLOR_DEPTH));
	}

	/** A frame's captured batches (what prepareFrame left for its groups): captured whatever the context. */
	private static List<Batch> capture(Object context, Batch... batches) {
		return List.of(batches);
	}

	// ---- Variants ----

	@Test
	void variantsAreCompiledOnceAndReusedWithoutAllocating() {
		Twin twin = new Twin("item", COLOR_DEPTH);
		Compiled first = twin.forSubpass(TACZ_HAND_STENCIL);
		for (int i = 0; i < 1000; i++) {
			assertSame(first, twin.forSubpass(new Subpass("RGBA8+D32S8", 0)), "equal, not identical, subpass finds it");
		}
		assertSame(twin.own, twin.forSubpass(COLOR_DEPTH), "its own subpass: its own compile");
		assertEquals(1, twin.compiledFor.size());
	}

	@Test
	void aVariantFreedByAResourceReloadIsCompiledAgain() {
		Twin twin = new Twin("item", COLOR_DEPTH);
		Compiled first = twin.forSubpass(TACZ_HAND_STENCIL);
		first.closed = true;
		Compiled again = twin.forSubpass(TACZ_HAND_STENCIL);
		assertNotSame(first, again);
		assertFalse(again.closed);
		assertEquals(1, twin.variants.size(), "the slot is reused");
	}

	@Test
	void theOwnCompileFreedFallsBackToTheGamesCacheForItsSubpass() {
		Twin twin = new Twin("item", COLOR_DEPTH);
		twin.own.closed = true; // a reload between capture and draw
		Compiled compiled = twin.forSubpass(COLOR_DEPTH);
		assertFalse(compiled.closed);
		assertEquals(List.of(COLOR_DEPTH), twin.compiledFor);
	}

	@Test
	void variantsCanBeCleared() {
		Twin twin = new Twin("item", COLOR_DEPTH);
		twin.forSubpass(TACZ_HAND_STENCIL);
		twin.forSubpass(COLOR_ONLY);
		twin.variants.clear();
		assertEquals(0, twin.variants.size());
		twin.forSubpass(TACZ_HAND_STENCIL);
		assertEquals(3, twin.compiledFor.size());
	}

	@Test
	void aCompilerThatThrowsCountsAsCantCompile() {
		PassGuard.Variants<Subpass, Compiled> variants = new PassGuard.Variants<>();
		PassGuard.Compiler<Subpass, Compiled> throwing = new PassGuard.Compiler<>() {
			@Override
			public Compiled compile(Subpass subpass) {
				throw new IllegalStateException("no");
			}

			@Override
			public boolean isClosed(Compiled compiled) {
				return false;
			}
		};
		assertNull(variants.get(TACZ_HAND_STENCIL, throwing));
		assertTrue(variants.failed(TACZ_HAND_STENCIL));
	}

	// ---- Small rules ----

	@Test
	void subpassesMatchByEqualityNotIdentity() {
		Object[] known = {COLOR_DEPTH, COLOR_ONLY};
		assertTrue(PassGuard.isKnown(new Subpass("RGBA8+D32", 0), known));
		assertFalse(PassGuard.isKnown(TACZ_HAND_STENCIL, known));
		assertFalse(PassGuard.isKnown(new Subpass("RGBA8+D32", 1), known));
		assertFalse(PassGuard.isKnown(null, known));
		assertTrue(PassGuard.sameSubpass(COLOR_DEPTH, new Subpass("RGBA8+D32", 0)));
		assertFalse(PassGuard.sameSubpass(COLOR_DEPTH, TACZ_HAND_STENCIL));
		assertFalse(PassGuard.sameSubpass(null, COLOR_DEPTH));
	}

	/**
	 * The pass reads a debug group's name whenever it likes (later, when it records the group): each
	 * push names its own batch. (Before: one shared supplier read a field the next batch overwrote.)
	 */
	@Test
	void eachDebugGroupKeepsItsOwnName() {
		Twin twin = new Twin("entity_cutout", COLOR_DEPTH);
		FakePass pass = new FakePass(COLOR_DEPTH);
		PassGuard.drawGroup(List.of(new Batch("first", twin), new Batch("second", twin), new Batch("third", twin)), new Drawer(pass));
		List<String> names = new ArrayList<>();
		for (Supplier<String> label : pass.labels) {
			names.add(label.get()); // read only now, after every push
		}
		assertEquals(List.of("Polarium instanced first", "Polarium instanced second", "Polarium instanced third"), names);
		assertSame(PassGuard.debugLabel("first"), PassGuard.debugLabel("first"), "made once per render type");
	}
}
