//#if MC >= 26.2
package com.arcticlauncher.polarium;

import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * Identity-keyed layout cache for world text ({@link TextFeatureRenderer},
 * notably signs and hanging signs). {@code SignText#getRenderMessages} reuses
 * the same {@link FormattedCharSequence} instances across frames while a sign
 * is unchanged, so a fixed-size 2-way associative table avoids re-running
 * {@code Font.prepareText} and allocating hundreds of MB of glyph instances
 * every frame without holding unbounded references. Obfuscated text is never
 * cached. Cleared on font reload via {@link #clear()}. Render thread only.
 */
public final class SignTextCache {
	private static final int SETS = 1024;
	private static final int MASK = SETS - 1;
	private static final int SLOTS = SETS * 2;
	private static final Entry[] TABLE = new Entry[SLOTS];
	private static int generation;
	/** Reusable single-element probe for obfuscated text (never stored in TABLE). */
	private static final Entry SCRATCH = new Entry();

	public static final class Entry {
		@Nullable FormattedCharSequence seq;
		float x;
		float y;
		int color;
		boolean dropShadow;
		int backgroundColor;
		int outlineColor;
		int generation;
		public Font.@Nullable PreparedText main;
		public Font.@Nullable PreparedText outline;
		long lastUse;

		boolean matches(FormattedCharSequence seq, float x, float y, int color, boolean dropShadow, int bg, int outline, int gen) {
			return this.generation == gen && this.seq == seq && this.x == x && this.y == y && this.color == color
					&& this.dropShadow == dropShadow && this.backgroundColor == bg && this.outlineColor == outline;
		}
	}

	private static long clock;

	private SignTextCache() {}

	/** Look up or lay out {@code submit}. Returned entry is valid until the next call for obfuscated text. */
	public static Entry get(Font font, TextFeatureRenderer.Submit submit) {
		FormattedCharSequence seq = submit.string();
		float x = submit.x();
		float y = submit.y();
		int color = submit.color();
		boolean dropShadow = submit.dropShadow();
		int bg = submit.backgroundColor();
		int outlineColor = submit.outlineColor();
		int gen = generation;
		int h = System.identityHashCode(seq) ^ (Float.floatToIntBits(y) * 31) ^ (Float.floatToIntBits(x) * 17) ^ (color * 13) ^ (outlineColor * 7);
		int base = (mix(h) & MASK) << 1;

		Entry e0 = TABLE[base];
		if (e0 != null && e0.matches(seq, x, y, color, dropShadow, bg, outlineColor, gen)) {
			e0.lastUse = ++clock;
			return e0;
		}
		Entry e1 = TABLE[base + 1];
		if (e1 != null && e1.matches(seq, x, y, color, dropShadow, bg, outlineColor, gen)) {
			e1.lastUse = ++clock;
			return e1;
		}

		// Obfuscated text animates every frame: never cache.
		if (isObfuscated(seq)) {
			fill(SCRATCH, font, seq, x, y, color, dropShadow, bg, outlineColor, -1);
			return SCRATCH;
		}

		Entry target;
		if (e0 == null || e0.generation != gen) {
			target = e0 != null ? e0 : (TABLE[base] = new Entry());
		} else if (e1 == null || e1.generation != gen) {
			target = e1 != null ? e1 : (TABLE[base + 1] = new Entry());
		} else {
			target = e0.lastUse <= e1.lastUse ? e0 : e1;
		}
		fill(target, font, seq, x, y, color, dropShadow, bg, outlineColor, gen);
		target.lastUse = ++clock;
		return target;
	}

	private static void fill(Entry entry, Font font, FormattedCharSequence seq, float x, float y, int color,
			boolean dropShadow, int bg, int outlineColor, int gen) {
		entry.seq = seq;
		entry.x = x;
		entry.y = y;
		entry.color = color;
		entry.dropShadow = dropShadow;
		entry.backgroundColor = bg;
		entry.outlineColor = outlineColor;
		entry.generation = gen;
		if (outlineColor == 0) {
			entry.outline = null;
			entry.main = font.prepareText(seq, x, y, color, dropShadow, false, bg);
		} else {
			entry.outline = font.prepare8xTextOutline(seq, x, y, outlineColor);
			entry.main = font.prepareText(seq, x, y, color, false, false, 0);
		}
	}

	private static boolean isObfuscated(FormattedCharSequence seq) {
		return !seq.accept((index, style, codePoint) -> !style.isObfuscated());
	}

	private static int mix(int h) {
		h ^= (h >>> 16);
		h *= 0x7feb352d;
		h ^= (h >>> 15);
		return h;
	}

	/** Fonts reloaded or options changed: drop all cached sign text layouts. */
	public static void clear() {
		generation++;
		for (int i = 0; i < TABLE.length; i++) {
			Entry e = TABLE[i];
			if (e != null) {
				e.seq = null;
				e.main = null;
				e.outline = null;
			}
		}
	}
}
//#endif
