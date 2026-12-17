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

	/** The game's active pipeline cache, as InstancedPipelines.checkCache sees it: a resource reload makes a new one. */
	static final PassGuard.CacheEpoch EPOCH = new PassGuard.CacheEpoch();

	static {
		EPOCH.update(new Object());
	}

	/** A resource reload: the game's pipeline cache is replaced, and every pipeline in the old one freed. */
	static void reload(Twin... twins) {
		for (Twin twin : twins) {
			twin.own.closed = true;
			for (Compiled made : twin.made) {
				made.closed = true;
			}
			twin.own = new Compiled(twin.name, twin.madeFor);
		}
		assertTrue(EPOCH.update(new Object()));
	}

	/**
	 * A twin like InstancedPipelines.Twin, over the same {@link PassGuard.TwinState} it keeps: made for
	 * one subpass (its own async compile), and compiled for any other subpass on first use there, like
	 * the game's PipelineCache.get.
	 */
	static final class Twin implements PassGuard.Compiler<Subpass, Compiled> {
		final String name;
		final Subpass madeFor;
		Compiled own;
		/** Its own async compile finished. */
		boolean ownReady = true;
		final List<Subpass> compiledFor = new ArrayList<>();
		final List<Compiled> made = new ArrayList<>();
		/** Subpasses it can't be compiled for. */
		final List<Subpass> cannot = new ArrayList<>();
		final PassGuard.TwinState<Subpass, Compiled> state;

		Twin(String name, Subpass madeFor) {
			this.name = name;
			this.madeFor = madeFor;
			this.own = new Compiled(name, madeFor);
			this.state = new PassGuard.TwinState<>(madeFor, () -> ownReady && !own.closed ? own : null, this);
		}

		/** Its transparency stages' twins, in OitStage order (InstancedPipelines.Twin#alsoNeeds). */
		Twin stages(Twin... stages) {
			List<PassGuard.TwinState<Subpass, Compiled>> states = new ArrayList<>();
			for (Twin stage : stages) {
				states.add(stage.state);
			}
			state.stages(states);
			return this;
		}

		PassGuard.Variants<Subpass, Compiled> variants() {
			return state.variants();
		}

		@Override
		public @Nullable Compiled compile(Subpass subpass) {
			compiledFor.add(subpass);
			if (cannot.contains(subpass)) {
				return null;
			}
			Compiled compiled = new Compiled(name, subpass);
			made.add(compiled);
			return compiled;
		}

		@Override
		public boolean isClosed(Compiled compiled) {
			return compiled.closed;
		}

		/** InstancedPipelines.compiledFor outside a transparency stage. */
		@Nullable Compiled forSubpass(Subpass active) {
			return PassGuard.compiledFor(state, -1, active, EPOCH.get());
		}

		/** InstancedPipelines.Twin#ready (its compile and its stages' being done aside): may it be captured now? */
		boolean capturable() {
			return !state.givenBack(EPOCH.get());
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

	/** The OitStage ordinals (DEPTH_BOUNDS, TRANSMITTANCE, ACCUMULATE) and their subpasses. */
	static final int DEPTH_BOUNDS = 0;
	static final int TRANSMITTANCE = 1;
	static final int ACCUMULATE = 2;
	static final Subpass[] OIT_STAGE_SUBPASSES = {new Subpass("OIT", 0), new Subpass("OIT", 1), new Subpass("OIT", 2)};

	/** PassGuard.Target over the fake pass, like GpuBatches.Drawer / GpuText.Drawer over the real one. */
	static final class Drawer implements PassGuard.Target<Batch, Compiled> {
		final FakePass pass;
		/** The group's transparency stage (OitStage ordinal), or -1. */
		final int stage;
		final List<String> drawn = new ArrayList<>();
		final List<Compiled> drawnWith = new ArrayList<>();
		final List<String> unfit = new ArrayList<>();
		int givenBack;

		Drawer(FakePass pass) {
			this(pass, -1);
		}

		Drawer(FakePass pass, int stage) {
			this.pass = pass;
			this.stage = stage;
		}

		@Override
		public boolean empty(Batch batch) {
			return batch.instances() == 0;
		}

		@Override
		public @Nullable Compiled compiled(Batch batch) {
			// InstancedPipelines.compiledFor
			return PassGuard.compiledFor(batch.twin().state, stage, pass.active, EPOCH.get());
		}

		@Override
		public boolean fits(Batch batch, Compiled compiled) {
			return PassGuard.sameSubpass(compiled.subpass, pass.active);
		}

		@Override
		public void unfit(Batch batch) {
			unfit.add(batch.name());
			// InstancedPipelines.unfit
			if (PassGuard.unfit(batch.twin().state, stage, EPOCH.get())) {
				givenBack++;
			}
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
			drawnWith.add(compiled);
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
		assertTrue(twin.variants().failed(TACZ_HAND_STENCIL));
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
		assertEquals(1, item.variants().size());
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
		assertFalse(seeThrough.variants().failed(COLOR_DEPTH));
	}

	/**
	 * A frame's captured batches (what prepareFrame left for its groups): whatever the context (the pass
	 * isn't known yet), each submit whose twin may be captured (InstancedPipelines.Twin#ready over the
	 * same TwinState), every other one left to the game ({@link #GAME}).
	 */
	private static List<Batch> capture(Object context, Batch... batches) {
		List<Batch> captured = new ArrayList<>();
		for (Batch batch : batches) {
			if (batch.twin().capturable()) {
				captured.add(batch);
			} else {
				GAME.add(batch.name());
			}
		}
		return captured;
	}

	/** Submits the game kept (drew its own way) in the frame so far. */
	private static final List<String> GAME = new ArrayList<>();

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
		assertEquals(1, twin.variants().size(), "the slot is reused");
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
		twin.variants().clear();
		assertEquals(0, twin.variants().size());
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

	// ---- Which twin a batch draws with (PassGuard.compiledFor / stageTwin / unfit, as InstancedPipelines uses them) ----

	/**
	 * Improved Transparency: 26.4 draws the oitTranslucent phase (name tags, texts, translucent models)
	 * once per OitStage (DEPTH_BOUNDS, TRANSMITTANCE, ACCUMULATE), each in its stage's subpass with the
	 * stage's own pipeline. A batch there draws with its stage twin, never with the base twin (whose
	 * blending and outputs are the plain translucent ones: wrong in every stage).
	 */
	@Test
	void aStageGroupDrawsWithItsStageTwinNeverTheBaseTwin() {
		Twin[] stages = new Twin[3];
		for (int i = 0; i < 3; i++) {
			stages[i] = new Twin("text_stage" + i, OIT_STAGE_SUBPASSES[i]);
		}
		Twin text = new Twin("text", COLOR_DEPTH).stages(stages);
		for (int stage = 0; stage < 3; stage++) {
			FakePass pass = new FakePass(OIT_STAGE_SUBPASSES[stage]);
			Drawer drawer = new Drawer(pass, stage);
			assertEquals(0, PassGuard.drawGroup(List.of(new Batch("tag", text)), drawer));
			assertEquals(List.of(stages[stage].own), drawer.drawnWith, "stage " + stage + " draws with its stage twin");
			assertDoesNotThrow(pass::vanillaDrawAndClose);
		}
		assertEquals(List.of(), text.compiledFor, "the base twin is never compiled for a stage subpass");
		assertSame(stages[TRANSMITTANCE].state, PassGuard.stageTwin(text.state, TRANSMITTANCE));
		assertSame(text.state, PassGuard.stageTwin(text.state, -1));
	}

	/**
	 * A batch of a twin without stage twins (0.33.x's name tags: no readyWithOit) in a stage group: not
	 * drawn with the base twin (even though the base twin is compiled and would "fit" an equal subpass),
	 * and given back to the game, which then draws those tags with its own stage pipelines.
	 */
	@Test
	void aStageGroupNeverFallsBackToTheBaseTwin() {
		GAME.clear();
		// The worst case: the base twin's own subpass equals the stage's, so it would even be settable.
		Twin text = new Twin("text", OIT_STAGE_SUBPASSES[ACCUMULATE]);
		assertNull(PassGuard.stageTwin(text.state, ACCUMULATE));
		assertNull(PassGuard.compiledFor(text.state, ACCUMULATE, OIT_STAGE_SUBPASSES[ACCUMULATE], EPOCH.get()));

		FakePass pass = new FakePass(OIT_STAGE_SUBPASSES[ACCUMULATE]);
		Drawer drawer = new Drawer(pass, ACCUMULATE);
		assertEquals(1, PassGuard.drawGroup(capture("world", new Batch("tag", text)), drawer));
		assertEquals(0, pass.pipelinesSet, "the base twin is never set in a transparency stage");
		assertEquals(List.of(), text.compiledFor);
		assertEquals(1, drawer.givenBack);
		assertDoesNotThrow(pass::vanillaDrawAndClose);

		// The next frame the game keeps the tag, and draws it in every stage its own way.
		assertEquals(List.of(), capture("world", new Batch("tag", text)));
		assertEquals(List.of("tag"), GAME);
	}

	@Test
	void aStageTwinThatCantCompileGivesBackTheBaseTwinToo() {
		Twin accumulate = new Twin("text_accumulate", OIT_STAGE_SUBPASSES[ACCUMULATE]);
		accumulate.ownReady = false;
		accumulate.cannot.add(OIT_STAGE_SUBPASSES[ACCUMULATE]);
		Twin text = new Twin("text", COLOR_DEPTH).stages(new Twin("d", OIT_STAGE_SUBPASSES[0]), new Twin("t", OIT_STAGE_SUBPASSES[1]), accumulate);
		Drawer drawer = new Drawer(new FakePass(OIT_STAGE_SUBPASSES[ACCUMULATE]), ACCUMULATE);
		assertEquals(1, PassGuard.drawGroup(List.of(new Batch("tag", text)), drawer));
		assertTrue(accumulate.state.broken(EPOCH.get()));
		assertTrue(text.state.broken(EPOCH.get()));
		assertFalse(text.capturable(), "the whole render type goes back to the game (all its stages)");
		assertEquals(1, drawer.givenBack);
		assertFalse(PassGuard.unfit(text.state, ACCUMULATE, EPOCH.get()), "said once per cache epoch");
	}

	@Test
	void ownCompileInItsSubpassVariantInAnotherAndSyncCompileWhileTheOwnIsPending() {
		Twin twin = new Twin("item", COLOR_DEPTH);
		assertSame(twin.own, twin.forSubpass(COLOR_DEPTH));
		assertEquals(List.of(), twin.compiledFor);
		Compiled hand = twin.forSubpass(TACZ_HAND_STENCIL);
		assertEquals(TACZ_HAND_STENCIL, hand.subpass);
		// Its own compile not finished (yet, or again after a reload) while a captured batch draws:
		// compiled for the subpass now, as the game's PipelineCache.get does, rather than dropped.
		Twin pending = new Twin("item2", COLOR_DEPTH);
		pending.ownReady = false;
		Compiled now = pending.forSubpass(COLOR_DEPTH);
		assertEquals(COLOR_DEPTH, now.subpass);
		assertEquals(List.of(COLOR_DEPTH), pending.compiledFor);
	}

	// ---- A resource reload clears what was learned with the old cache ----

	@Test
	void aReloadClearsAFailedSubpassAndTheGivenBackTwin() {
		GAME.clear();
		Twin cutout = new Twin("entity_cutout", COLOR_DEPTH);
		cutout.cannot.add(TACZ_HAND_STENCIL);

		// Frame 1: captured, can't be compiled for TaCZ's pass: skipped (see PassGuard) and given back.
		Drawer drawer = new Drawer(new FakePass(TACZ_HAND_STENCIL));
		assertEquals(1, PassGuard.drawGroup(capture("hand", new Batch("arm", cutout)), drawer));
		assertEquals(1, drawer.givenBack);
		assertTrue(cutout.variants().failed(TACZ_HAND_STENCIL));
		// Frame 2: the game draws the arm.
		assertEquals(List.of(), capture("hand", new Batch("arm", cutout)));
		assertEquals(List.of("arm"), GAME);

		// A resource reload (new shaders, a new pipeline cache): tried again, and now it compiles.
		cutout.cannot.clear();
		reload(cutout);
		assertTrue(cutout.capturable(), "no longer given back");
		List<Batch> hand = capture("hand", new Batch("arm", cutout));
		assertEquals(List.of("arm"), execute(TACZ_HAND_STENCIL, hand));
		assertFalse(cutout.variants().failed(TACZ_HAND_STENCIL));
		assertEquals(List.of(TACZ_HAND_STENCIL, TACZ_HAND_STENCIL), cutout.compiledFor, "compiled again after the reload");
	}

	@Test
	void aReloadDropsCompilesMadeWithTheOldCache() {
		Twin item = new Twin("item", COLOR_DEPTH);
		Compiled before = item.forSubpass(TACZ_HAND_STENCIL);
		reload(item);
		Compiled after = item.forSubpass(TACZ_HAND_STENCIL);
		assertNotSame(before, after);
		assertFalse(after.closed);
		assertSame(item.own, item.forSubpass(COLOR_DEPTH), "its own compile again, made with the new cache");
	}

	@Test
	void theCacheEpochOnlyMovesWhenTheCacheIsReplaced() {
		PassGuard.CacheEpoch epoch = new PassGuard.CacheEpoch();
		Object first = new Object();
		assertFalse(epoch.update(first), "the first cache seen isn't a reload");
		int at = epoch.get();
		assertFalse(epoch.update(first));
		assertFalse(epoch.update(null), "no cache yet / any more: nothing learned changes");
		assertEquals(at, epoch.get());
		assertTrue(epoch.update(new Object()));
		assertEquals(at + 1, epoch.get());
	}

	// ---- The foreign-pass log line ----

	@Test
	void aForeignLayoutIsNotedOnceByEqualityAndTheSetIsBounded() {
		PassGuard.Seen seen = new PassGuard.Seen(2);
		assertTrue(seen.firstTime(TACZ_HAND_STENCIL));
		assertTrue(seen.firstTime(new Subpass("other", 0)));
		for (int frame = 0; frame < 100; frame++) {
			// A new, equal Subpass object every frame, alternating between two mods' layouts: neither repeats.
			assertFalse(seen.firstTime(new Subpass("RGBA8+D32S8", 0)), "frame " + frame);
			assertFalse(seen.firstTime(new Subpass("other", 0)), "frame " + frame);
		}
		assertFalse(seen.firstTime(new Subpass("third", 0)), "full: nothing more is noted (bounded)");
		assertFalse(seen.firstTime(null));
	}
}
