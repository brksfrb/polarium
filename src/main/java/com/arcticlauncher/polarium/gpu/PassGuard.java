//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Keeps Polarium's draws into a render pass the game (or another mod) opened safe and complete.
 *
 * From 26.3 the game opens the pass and Polarium draws its batches into it. On 26.4 a compiled
 * pipeline only fits the subpass it was compiled for, and the pass a frame's models end up in is
 * only known once they are drawn: the hand and the screen share one submit storage and are drawn
 * in COLOR_DEPTH or in a pass a mod opened with its own layout (TaCZ's "hand stencil", crash group
 * 1058); the world draws in the game's other layouts too (WATER_MASK, the transparency stages).
 * Polarium's models are captured before any pass is open, so the decision can't be made then.
 * Instead, a batch is drawn with its twin compiled for whatever subpass is active, exactly like
 * the game draws its own render types (PreparedRenderType: RenderSystem.getCompiledPipeline(pipeline,
 * pass.activeSubpass()), compiling on first use): see {@link Variants}. Two parts:
 *
 * <ul>
 * <li>{@link #drawGroup}: each batch is drawn with the pipeline compiled for the active subpass;
 * none is ever set in a subpass it doesn't fit, and each batch's debug group is closed whatever its
 * draw throws, so the game can still close the pass ("Render pass had debug groups left open!"
 * killed the frame before).</li>
 * <li>{@link Variants}: a twin's compiled pipelines by subpass, filled on first use and reused,
 * without allocating once filled.</li>
 * </ul>
 *
 * No Minecraft types, so the rules can be tested without the game. Render thread only.
 */
public final class PassGuard {
	private PassGuard() {}

	/** One group's batches drawn into the game's pass (implemented over the real RenderPass). */
	public interface Target<B, C> {
		/** Whether {@code batch} has nothing to draw this time (no instances): passed over. */
		default boolean empty(B batch) {
			return false;
		}

		/**
		 * The compiled pipeline to draw {@code batch} with in the pass's active subpass (compiled for
		 * it now if it is the first time); null: it can't be drawn in this subpass at all.
		 */
		@Nullable C compiled(B batch);

		/** Whether {@code compiled} can be set in the pass as it is now (its active subpass): the last check before setting it. */
		boolean fits(B batch, C compiled);

		/** {@code batch} couldn't be drawn in this subpass ({@link #compiled} gave nothing, or it didn't fit). */
		void unfit(B batch);

		/** Opens the batch's debug group. */
		void open(B batch);

		/** Sets the pipeline and state and draws {@code batch}. */
		void draw(B batch, C compiled);

		/** Closes the debug group {@link #open} opened. */
		void close();
	}

	/**
	 * Draws {@code batches} into the pass, each with its pipeline for the active subpass; never sets a
	 * pipeline that doesn't fit it, and closes each debug group even when its draw throws. A draw's
	 * exception is rethrown once its group is closed (the pass stays balanced). Allocates nothing.
	 *
	 * @return how many batches couldn't be drawn (see {@link Target#unfit})
	 */
	public static <B, C> int drawGroup(List<B> batches, Target<B, C> target) {
		int unfit = 0;
		for (int i = 0, n = batches.size(); i < n; i++) {
			B batch = batches.get(i);
			if (target.empty(batch)) {
				continue;
			}
			C compiled = target.compiled(batch);
			if (compiled == null || !target.fits(batch, compiled)) {
				unfit++;
				target.unfit(batch);
				continue;
			}
			target.open(batch);
			try {
				target.draw(batch, compiled);
			} finally {
				target.close();
			}
		}
		return unfit;
	}

	/** RenderPearl's own rule (FrontendRenderPass.setPipeline): the subpasses are equal. */
	public static boolean sameSubpass(@Nullable Object compiledFor, @Nullable Object active) {
		return compiledFor == active || (compiledFor != null && compiledFor.equals(active));
	}

	/** Whether {@code active} is one of {@code known} (by equality, like RenderPearl). Allocates nothing. */
	public static boolean isKnown(@Nullable Object active, Object[] known) {
		if (active == null) {
			return false;
		}
		for (Object k : known) {
			if (k == active) {
				return true;
			}
		}
		for (Object k : known) {
			if (k != null && k.equals(active)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The pipeline to draw with in the {@code active} subpass: {@code own} (the twin's own compile, if
	 * {@code active} is the subpass it was made for and it is ready), else the twin compiled for
	 * {@code active} (see {@link Variants}). Null only if it can't be compiled for {@code active}.
	 */
	public static <S, C> @Nullable C pick(@Nullable C own, S active, Variants<S, C> variants, Compiler<S, C> compiler) {
		return own != null ? own : variants.get(active, compiler);
	}

	private static final java.util.concurrent.ConcurrentHashMap<String, java.util.function.Supplier<String>> DEBUG_LABELS =
			new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * The debug group name of a batch of {@code renderType} ("Polarium instanced <render type>"): its
	 * own fixed one (the pass may read it any time later, so nothing shared may change under it),
	 * made once per render type, so pushing it allocates nothing.
	 */
	public static java.util.function.Supplier<String> debugLabel(String renderType) {
		java.util.function.Supplier<String> label = DEBUG_LABELS.get(renderType);
		if (label == null) {
			label = DEBUG_LABELS.computeIfAbsent(renderType, type -> {
				String name = "Polarium instanced " + type;
				return () -> name;
			});
		}
		return label;
	}

	/** Compiles a pipeline for a subpass, the way the game compiles its own on first use in a pass. */
	public interface Compiler<S, C> {
		/** The pipeline compiled for {@code subpass}; null (or an exception) if it can't be. */
		@Nullable C compile(S subpass);

		/** Whether {@code compiled} was freed since (a resource reload clears the game's pipeline cache). */
		boolean isClosed(C compiled);
	}

	/**
	 * One twin's compiled pipelines by subpass. Filled on first use in a subpass (a mod's own layout
	 * like TaCZ's hand stencil, or one of the game's the twin wasn't made for, like COLOR_DEPTH for a
	 * see-through tag in the hand / GUI pass) and then reused: looking one up allocates nothing. A
	 * pipeline freed by a resource reload is compiled again. A subpass it couldn't be compiled for is
	 * remembered, so it isn't tried again every frame. Render thread only.
	 */
	public static final class Variants<S, C> {
		private static final Object FAILED = new Object();
		private static final Object[] NONE = {};

		private Object[] subpasses = NONE;
		private Object[] compiled = NONE;
		private int size;

		/** The pipeline for {@code subpass} (compiled with {@code compiler} if it's the first time), or null if it can't be. */
		@SuppressWarnings("unchecked")
		public @Nullable C get(S subpass, Compiler<S, C> compiler) {
			int slot = find(subpass);
			if (slot >= 0) {
				Object found = compiled[slot];
				if (found == FAILED) {
					return null;
				}
				if (!compiler.isClosed((C) found)) {
					return (C) found;
				}
			}
			C made;
			try {
				made = compiler.compile(subpass);
			} catch (RuntimeException e) {
				made = null;
			}
			if (slot < 0) {
				slot = add(subpass);
			}
			compiled[slot] = made != null ? made : FAILED;
			return made;
		}

		/** Whether {@code subpass} was tried and couldn't be compiled for. */
		public boolean failed(S subpass) {
			int slot = find(subpass);
			return slot >= 0 && compiled[slot] == FAILED;
		}

		/** How many subpasses it has pipelines (or failures) for. */
		public int size() {
			return size;
		}

		/** Forget everything (compiled again on next use). */
		public void clear() {
			java.util.Arrays.fill(subpasses, null);
			java.util.Arrays.fill(compiled, null);
			size = 0;
		}

		private int find(Object subpass) {
			for (int i = 0; i < size; i++) {
				if (subpasses[i] == subpass) {
					return i;
				}
			}
			for (int i = 0; i < size; i++) {
				if (subpasses[i].equals(subpass)) {
					return i;
				}
			}
			return -1;
		}

		private int add(Object subpass) {
			if (size == subpasses.length) {
				int grown = Math.max(4, size * 2);
				subpasses = java.util.Arrays.copyOf(subpasses, grown);
				compiled = java.util.Arrays.copyOf(compiled, grown);
			}
			subpasses[size] = subpass;
			return size++;
		}
	}
}
//#endif
