//#if MC >= 26.2
package com.arcticlauncher.polarium;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font;
import net.minecraft.util.FormattedCharSequence;

/**
 * GUI text laid out into glyphs once and drawn from that while it stays on
 * screen. Uses a reusable probe key so cache hits allocate nothing. Render thread only.
 */
public final class PreparedTexts {
	private PreparedTexts() {}

	/** Off with -Dpolarium.preparedTexts=false. */
	public static final boolean ENABLED = !"false".equals(System.getProperty("polarium.preparedTexts"));

	private static final class Key {
		FormattedCharSequence text;
		Font font;
		int xBits;
		int yBits;
		int color;
		boolean shadow;
		boolean includeEmpty;
		int background;
		int hash;

		Key() {}

		Key(Key src) {
			this.text = src.text;
			this.font = src.font;
			this.xBits = src.xBits;
			this.yBits = src.yBits;
			this.color = src.color;
			this.shadow = src.shadow;
			this.includeEmpty = src.includeEmpty;
			this.background = src.background;
			this.hash = src.hash;
		}

		void set(FormattedCharSequence text, Font font, float x, float y, int color, boolean shadow, boolean includeEmpty, int background) {
			this.text = text;
			this.font = font;
			this.xBits = Float.floatToIntBits(x);
			this.yBits = Float.floatToIntBits(y);
			this.color = color;
			this.shadow = shadow;
			this.includeEmpty = includeEmpty;
			this.background = background;
			this.hash = ((System.identityHashCode(text) * 31 + xBits) * 31 + yBits) * 31 + color;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Key k && k.hash == hash && k.text == text && k.font == font && k.xBits == xBits
					&& k.yBits == yBits && k.color == color && k.shadow == shadow
					&& k.includeEmpty == includeEmpty && k.background == background;
		}

		@Override
		public int hashCode() {
			return hash;
		}
	}

	private static final Key PROBE = new Key();
	private static Map<Key, Font.PreparedText> current = new HashMap<>();
	private static Map<Key, Font.PreparedText> previous = new HashMap<>();

	public static Font.PreparedText prepared(Font font, FormattedCharSequence text, float x, float y, int color, boolean shadow,
			boolean includeEmpty, int background, Supplier<Font.PreparedText> prepare) {
		if (!ENABLED) {
			return prepare.get();
		}
		PROBE.set(text, font, x, y, color, shadow, includeEmpty, background);
		Font.PreparedText kept = current.get(PROBE);
		if (kept != null) {
			return kept;
		}
		kept = previous.remove(PROBE);
		if (kept == null) {
			kept = prepare.get();
			if (!text.accept((position, style, codepoint) -> !style.isObfuscated())) {
				return kept;
			}
		}
		current.put(new Key(PROBE), kept);
		return kept;
	}

	public static void newFrame() {
		Map<Key, Font.PreparedText> old = previous;
		old.clear();
		previous = current;
		current = old;
	}

	public static void clear() {
		current.clear();
		previous.clear();
	}
}
//#endif
