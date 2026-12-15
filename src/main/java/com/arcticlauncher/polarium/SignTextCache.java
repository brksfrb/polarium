//#if MC >= 26.2
package com.arcticlauncher.polarium;

import java.util.IdentityHashMap;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * Collision-free identity-keyed layout cache for world text
 * ({@link TextFeatureRenderer}, notably signs and hanging signs).
 * {@code SignText#getRenderMessages} reuses the same
 * {@link FormattedCharSequence} instances across frames while a sign is
 * unchanged, so keeping layouts keyed by sequence identity avoids re-running
 * {@code Font.prepareText} and prevents repeated glyph-pool uploads.
 * Obfuscated text is never cached. Bounded to prevent leaks across long
 * sessions and cleared on font reload via {@link #clear()}. Render thread only.
 */
public final class SignTextCache {
	private static final int MAX_ENTRIES = 4096;
	private static final IdentityHashMap<FormattedCharSequence, Entry> CACHE = new IdentityHashMap<>(256);
	/** Reusable single-element probe for obfuscated text (never stored in CACHE). */
	private static final Entry SCRATCH = new Entry();

	public static final class Entry {
		float x;
		float y;
		int color;
		boolean dropShadow;
		int backgroundColor;
		int outlineColor;
		boolean obfuscated;
		public Font.@Nullable PreparedText main;
		public Font.@Nullable PreparedText outline;
		/** Optional second variant if the exact same FormattedCharSequence is rendered at two coordinates/colors. */
		@Nullable Entry next;

		boolean matches(float x, float y, int color, boolean dropShadow, int bg, int outline) {
			return this.x == x && this.y == y && this.color == color
					&& this.dropShadow == dropShadow && this.backgroundColor == bg && this.outlineColor == outline;
		}
	}

	private SignTextCache() {}

	/** Look up or lay out {@code submit}. Returned entry is valid until the next call for obfuscated text. */
	//#if MC >= 26.3
	public static Entry get(Font font, TextFeatureRenderer.Content.Text text) {
		return get(font, text.string(), text.x(), text.y(), text.color(), text.dropShadow(), text.backgroundColor(), text.outlineColor());
	}
	//#else
	public static Entry get(Font font, TextFeatureRenderer.Submit submit) {
		return get(font, submit.string(), submit.x(), submit.y(), submit.color(), submit.dropShadow(), submit.backgroundColor(), submit.outlineColor());
	}
	//#endif

	public static Entry get(Font font, FormattedCharSequence seq, float x, float y, int color,
			boolean dropShadow, int bg, int outlineColor) {

		Entry head = CACHE.get(seq);
		if (head != null) {
			if (head.obfuscated) {
				fill(SCRATCH, font, seq, x, y, color, dropShadow, bg, outlineColor);
				return SCRATCH;
			}
			for (Entry e = head; e != null; e = e.next) {
				if (e.matches(x, y, color, dropShadow, bg, outlineColor)) {
					return e;
				}
			}
			// Same sequence drawn with a different position/color (rare): chain up to 4 variants.
			int chain = 0;
			Entry tail = head;
			while (tail.next != null) {
				tail = tail.next;
				chain++;
			}
			Entry target = chain < 3 ? (tail.next = new Entry()) : tail;
			fill(target, font, seq, x, y, color, dropShadow, bg, outlineColor);
			return target;
		}

		if (CACHE.size() >= MAX_ENTRIES) {
			CACHE.clear();
		}
		if (isObfuscated(seq)) {
			Entry marker = new Entry();
			marker.obfuscated = true;
			CACHE.put(seq, marker);
			fill(SCRATCH, font, seq, x, y, color, dropShadow, bg, outlineColor);
			return SCRATCH;
		}
		Entry entry = new Entry();
		fill(entry, font, seq, x, y, color, dropShadow, bg, outlineColor);
		CACHE.put(seq, entry);
		return entry;
	}

	private static void fill(Entry entry, Font font, FormattedCharSequence seq, float x, float y, int color,
			boolean dropShadow, int bg, int outlineColor) {
		entry.x = x;
		entry.y = y;
		entry.color = color;
		entry.dropShadow = dropShadow;
		entry.backgroundColor = bg;
		entry.outlineColor = outlineColor;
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

	/** Fonts reloaded or options changed: drop all cached sign text layouts. */
	public static void clear() {
		CACHE.clear();
	}
}
//#endif
