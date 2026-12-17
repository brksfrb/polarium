//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Keeps Polarium's draws into a render pass the game (or another mod) opened safe.
 *
 * From 26.3 the game opens the pass and Polarium draws its batches into it. On 26.4 a compiled
 * pipeline only fits the subpass it was compiled for, and mods open passes of their own layout
 * (TaCZ's "hand stencil" around the first-person hand, crash group 1058): setting a pipeline
 * there throws. Two parts:
 *
 * <ul>
 * <li>{@link #drawGroup}: a batch whose pipeline doesn't fit the active subpass isn't drawn, and
 * each batch's debug group is closed whatever its draw throws, so the game can still close the
 * pass ("Render pass had debug groups left open!" killed the frame before).</li>
 * <li>The frame contexts (the game's submit storages: the world, the hand): a context whose pass
 * was foreign last time isn't taken onto the GPU at all, so the game draws those models itself,
 * in whatever pass it is given. Only that context: the world keeps the GPU path, and the hand gets
 * it back once its pass is the game's again.</li>
 * </ul>
 *
 * No Minecraft types, so the rules can be tested without the game. Render thread only.
 */
public final class PassGuard {
	private PassGuard() {}

	/** One group's batches drawn into the game's pass (implemented over the real RenderPass). */
	public interface Target<B, C> {
		/** The compiled pipeline to draw {@code batch} with; null: not ready, skip it. */
		@Nullable C compiled(B batch);

		/** Whether {@code compiled} ({@code batch}'s pipeline) can be set in the pass as it is now (its active subpass). */
		boolean fits(B batch, C compiled);

		/** {@code batch} wasn't drawn: its pipeline doesn't fit the active subpass. */
		void misfit(B batch, C compiled);

		/** Opens the batch's debug group. */
		void open(B batch);

		/** Sets the pipeline and state and draws {@code batch}. */
		void draw(B batch, C compiled);

		/** Closes the debug group {@link #open} opened. */
		void close();
	}

	/**
	 * Draws {@code batches} into the pass: skips those not ready or not fitting the active subpass
	 * (nothing is set on the pass for them), and closes each debug group even when its draw throws.
	 * A draw's exception is rethrown once its group is closed (the pass stays balanced). Allocates nothing.
	 *
	 * @return how many batches were skipped for not fitting the subpass
	 */
	public static <B, C> int drawGroup(List<B> batches, Target<B, C> target) {
		int misfits = 0;
		for (int i = 0, n = batches.size(); i < n; i++) {
			B batch = batches.get(i);
			C compiled = target.compiled(batch);
			if (compiled == null) {
				continue;
			}
			if (!target.fits(batch, compiled)) {
				misfits++;
				target.misfit(batch, compiled);
				continue;
			}
			target.open(batch);
			try {
				target.draw(batch, compiled);
			} finally {
				target.close();
			}
		}
		return misfits;
	}

	/** RenderPearl's own rule (FrontendRenderPass.setPipeline): the subpasses are equal. */
	public static boolean sameSubpass(@Nullable Object compiledFor, @Nullable Object active) {
		return compiledFor == active || (compiledFor != null && compiledFor.equals(active));
	}

	/** Whether {@code active} is one of {@code known} (the game's subpasses Polarium compiles for). Allocates nothing. */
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

	/** The frame contexts, for the game's own use. */
	public static final Contexts CONTEXTS = new Contexts(4);

	/**
	 * Which of the game's frame contexts (submit storages) last drew into a pass Polarium can't draw
	 * in. A frame is prepared ({@link #begin}) before its pass is opened, so what its pass was like
	 * the last time decides whether models are taken onto the GPU ({@link #capturing}); while its
	 * groups draw, {@link #observe} records what the pass is like now. A handful of slots by
	 * identity, reused oldest first: no allocation.
	 */
	public static final class Contexts {
		private final Object[] keys;
		/** The pass was foreign last time: don't capture this time. */
		private final boolean[] skip;
		/** A foreign pass seen since this context's frame began. */
		private final boolean[] seen;
		private int current = -1;
		private int next;

		public Contexts(int slots) {
			keys = new Object[slots];
			skip = new boolean[slots];
			seen = new boolean[slots];
		}

		/** The game starts preparing a frame of {@code context}. */
		public void begin(Object context) {
			int slot = -1;
			for (int i = 0; i < keys.length; i++) {
				if (keys[i] == context) {
					slot = i;
					break;
				}
			}
			if (slot < 0) {
				slot = next;
				next = (next + 1) % keys.length;
				keys[slot] = context;
				skip[slot] = false;
				seen[slot] = false;
			} else {
				skip[slot] = seen[slot];
				seen[slot] = false;
			}
			current = slot;
		}

		/** Whether models of the frame being prepared may go onto the GPU. */
		public boolean capturing() {
			return current < 0 || !skip[current];
		}

		/** A group of the current context draws into a pass Polarium can ({@code known}) or can't draw in. */
		public void observe(boolean known) {
			if (!known && current >= 0) {
				seen[current] = true;
			}
		}

		/** Forget every context (a resource reload, leaving the world). */
		public void clear() {
			java.util.Arrays.fill(keys, null);
			java.util.Arrays.fill(skip, false);
			java.util.Arrays.fill(seen, false);
			current = -1;
			next = 0;
		}
	}
}
//#endif
