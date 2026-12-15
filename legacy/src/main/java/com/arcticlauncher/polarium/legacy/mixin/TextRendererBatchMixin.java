package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.util.Identifier;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Batches standard-font text rendering in 1.8.9 {@link TextRenderer#draw(String, boolean)}:
 * <ul>
 *   <li>Binds {@code fontTexture} once per string instead of once per character.</li>
 *   <li>Emits all consecutive normal/bold/italic glyphs in a single {@code GL_QUADS}
 *       draw instead of opening/closing {@code GL_TRIANGLE_STRIP} per character.</li>
 *   <li>Replaces O(256) {@code String.indexOf} with an O(1) lookup table and
 *       eliminates {@code text.toLowerCase(Locale.ENGLISH)} on color codes.</li>
 * </ul>
 * Falls back transparently to vanilla for unicode/RTL/obfuscated/underline/strikethrough.
 */
@Mixin(TextRenderer.class)
abstract class TextRendererBatchMixin {
	@Unique
	private static final String POLARIUM$GLYPHS =
			"\u00c0\u00c1\u00c2\u00c8\u00ca\u00cb\u00cd\u00d3\u00d4\u00d5\u00da\u00df\u00e3\u00f5\u011f\u0130\u0131\u0152\u0153\u015e\u015f\u0174\u0175\u017e\u0207\u0000\u0000\u0000\u0000\u0000\u0000\u0000"
			+ " !\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_`abcdefghijklmnopqrstuvwxyz{|}~\u0000"
			+ "\u00c7\u00fc\u00e9\u00e2\u00e4\u00e0\u00e5\u00e7\u00ea\u00eb\u00e8\u00ef\u00ee\u00ec\u00c4\u00c5\u00c9\u00e6\u00c6\u00f4\u00f6\u00f2\u00fb\u00f9\u00ff\u00d6\u00dc\u00f8\u00a3\u00d8\u00d7\u0192"
			+ "\u00e1\u00ed\u00f3\u00fa\u00f1\u00d1\u00aa\u00ba\u00bf\u00ae\u00ac\u00bd\u00bc\u00a1\u00ab\u00bb"
			+ "\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255d\u255c\u255b\u2510"
			+ "\u2514\u2534\u252c\u251c\u2500\u253c\u255e\u255f\u255a\u2554\u2569\u2566\u2560\u2550\u256c\u2567"
			+ "\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256b\u256a\u2518\u250c\u2588\u2584\u258c\u2590\u2580"
			+ "\u03b1\u03b2\u0393\u03c0\u03a3\u03c3\u03bc\u03c4\u03a6\u0398\u03a9\u03b4\u221e\u2205\u2208\u2229"
			+ "\u2261\u00b1\u2265\u2264\u2320\u2321\u00f7\u2248\u00b0\u2219\u00b7\u221a\u207f\u00b2\u25a0\u0000";

	@Unique
	private static final int[] POLARIUM$ASCII_INDEX = new int[128];

	static {
		for (int i = 0; i < 128; i++) {
			POLARIUM$ASCII_INDEX[i] = -1;
		}
		for (int i = 0; i < POLARIUM$GLYPHS.length(); i++) {
			char c = POLARIUM$GLYPHS.charAt(i);
			if (c > 0 && c < 128) {
				POLARIUM$ASCII_INDEX[c] = i;
			}
		}
	}

	@Shadow
	private int[] characterWidths;
	@Shadow
	private int[] colorCodes;
	@Shadow
	@Final
	private Identifier fontTexture;
	@Shadow
	@Final
	private TextureManager textureManager;
	@Shadow
	private float x;
	@Shadow
	private float y;
	@Shadow
	private boolean unicode;
	@Shadow
	private boolean rightToLeft;
	@Shadow
	private float red;
	@Shadow
	private float green;
	@Shadow
	private float blue;
	@Shadow
	private float alpha;
	@Shadow
	private int color;
	@Shadow
	private boolean obfuscated;
	@Shadow
	private boolean bold;
	@Shadow
	private boolean italic;
	@Shadow
	private boolean underline;
	@Shadow
	private boolean strikethrough;

	@Unique
	private static int polarium$formatCode(char c) {
		if (c >= 'A' && c <= 'Z') {
			c = (char) (c + 32);
		}
		if (c >= '0' && c <= '9') return c - '0';
		if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
		switch (c) {
			case 'k': return 16;
			case 'l': return 17;
			case 'm': return 18;
			case 'n': return 19;
			case 'o': return 20;
			case 'r': return 21;
			default: return -1;
		}
	}

	@Unique
	private static boolean polarium$canFastBatch(String text) {
		int len = text.length();
		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				int code = polarium$formatCode(text.charAt(i + 1));
				// Bail to vanilla for obfuscated (k), strikethrough (m), underline (n)
				if (code == 16 || code == 18 || code == 19) {
					return false;
				}
				i++;
				continue;
			}
			if (c >= 128 || (c != ' ' && POLARIUM$ASCII_INDEX[c] < 0)) {
				return false;
			}
		}
		return true;
	}

	@Inject(method = "draw(Ljava/lang/String;Z)V", at = @At("HEAD"), cancellable = true)
	private void polarium$batchedDraw(String text, boolean shadow, CallbackInfo ci) {
		if (!Flags.TEXT || this.unicode || this.rightToLeft || this.obfuscated || this.underline || this.strikethrough) {
			return;
		}
		int len = text.length();
		if (len == 0 || !polarium$canFastBatch(text)) {
			return;
		}
		this.textureManager.bindTexture(this.fontTexture);
		int[] widths = this.characterWidths;
		boolean inBatch = false;
		float curX = this.x;
		float curY = this.y;

		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				int code = polarium$formatCode(text.charAt(i + 1));
				if (code < 16) {
					this.obfuscated = false;
					this.bold = false;
					this.strikethrough = false;
					this.underline = false;
					this.italic = false;
					if (code < 0) {
						code = 15;
					}
					if (shadow) {
						code += 16;
					}
					int rgb = this.colorCodes[code];
					this.color = rgb;
					if (inBatch) {
						GL11.glEnd();
						inBatch = false;
					}
					GlStateManager.color((rgb >> 16) / 255.0f, (rgb >> 8 & 255) / 255.0f, (rgb & 255) / 255.0f, this.alpha);
				} else if (code == 17) {
					this.bold = true;
				} else if (code == 20) {
					this.italic = true;
				} else if (code == 21) {
					this.obfuscated = false;
					this.bold = false;
					this.strikethrough = false;
					this.underline = false;
					this.italic = false;
					if (inBatch) {
						GL11.glEnd();
						inBatch = false;
					}
					GlStateManager.color(this.red, this.green, this.blue, this.alpha);
				}
				i++;
				continue;
			}

			if (c == ' ') {
				curX += this.bold ? 5.0f : 4.0f;
				continue;
			}
			int idx = POLARIUM$ASCII_INDEX[c];
			int w = widths[idx];
			float f = (float) w - 0.01f;
			float col = (float) ((idx % 16) * 8);
			float row = (float) ((idx / 16) * 8);
			float u0 = col / 128.0f;
			float u1 = (col + f - 1.0f) / 128.0f;
			float v0 = row / 128.0f;
			float v1 = (row + 7.99f) / 128.0f;
			float k = this.italic ? 1.0f : 0.0f;

			if (!inBatch) {
				GL11.glBegin(GL11.GL_QUADS);
				inBatch = true;
			}
			float x0 = curX;
			float x1 = curX + f - 1.0f;
			GL11.glTexCoord2f(u0, v0);
			GL11.glVertex3f(x0 + k, curY, 0.0f);
			GL11.glTexCoord2f(u0, v1);
			GL11.glVertex3f(x0 - k, curY + 7.99f, 0.0f);
			GL11.glTexCoord2f(u1, v1);
			GL11.glVertex3f(x1 - k, curY + 7.99f, 0.0f);
			GL11.glTexCoord2f(u1, v0);
			GL11.glVertex3f(x1 + k, curY, 0.0f);

			if (this.bold) {
				float bx0 = curX + (shadow ? 0.0f : 1.0f);
				float by = curY + (shadow ? -1.0f : 0.0f);
				// Vanilla bold draws a second copy shifted by +1.0 (or +1.0 after shadow -1 offset)
				if (shadow) {
					bx0 = curX;
					by = curY;
				}
				bx0 = curX + 1.0f;
				float bx1 = bx0 + f - 1.0f;
				GL11.glTexCoord2f(u0, v0);
				GL11.glVertex3f(bx0 + k, curY, 0.0f);
				GL11.glTexCoord2f(u0, v1);
				GL11.glVertex3f(bx0 - k, curY + 7.99f, 0.0f);
				GL11.glTexCoord2f(u1, v1);
				GL11.glVertex3f(bx1 - k, curY + 7.99f, 0.0f);
				GL11.glTexCoord2f(u1, v0);
				GL11.glVertex3f(bx1 + k, curY, 0.0f);
				curX += (float) w + 1.0f;
			} else {
				curX += (float) w;
			}
		}

		if (inBatch) {
			GL11.glEnd();
		}
		this.x = curX;
		ci.cancel();
	}
}
