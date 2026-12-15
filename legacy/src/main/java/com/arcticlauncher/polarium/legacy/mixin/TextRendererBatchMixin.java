package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ArcticCompat;
import com.arcticlauncher.polarium.legacy.Flags;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextRenderer.class)
abstract class TextRendererBatchMixin {
	@Unique
	private static final int[] POLARIUM$ASCII_INDEX = new int[128];

	static {
		for (int i = 0; i < 128; i++) POLARIUM$ASCII_INDEX[i] = -1;
		String table = "\u00c0\u00c1\u00c2\u00c8\u00ca\u00cb\u00cd\u00d3\u00d4\u00d5\u00da\u00df\u00e3\u00f5\u011f\u0130"
				+ "\u0131\u0152\u0153\u015e\u015f\u0174\u0175\u017e\u0207\u0000\u0000\u0000\u0000\u0000\u0000\u0000"
				+ " !\"#$%&'()*+,-./"
				+ "0123456789:;<=>?"
				+ "@ABCDEFGHIJKLMNO"
				+ "PQRSTUVWXYZ[\\]^_"
				+ "`abcdefghijklmno"
				+ "pqrstuvwxyz{|}~\u0000";
		for (int i = 0; i < table.length(); i++) {
			char c = table.charAt(i);
			if (c > 0 && c < 128) POLARIUM$ASCII_INDEX[c] = i;
		}
	}

	@Shadow private int[] characterWidths;
	@Shadow private int[] colorCodes;
	@Shadow @Final private Identifier fontTexture;
	@Shadow @Final private TextureManager textureManager;
	@Shadow private float x;
	@Shadow private float y;
	@Shadow private boolean unicode;
	@Shadow private boolean rightToLeft;
	@Shadow private float red;
	@Shadow private float green;
	@Shadow private float blue;
	@Shadow private float alpha;
	@Shadow private int color;
	@Shadow private boolean obfuscated;
	@Shadow private boolean bold;
	@Shadow private boolean italic;
	@Shadow private boolean underline;
	@Shadow private boolean strikethrough;

	@Unique
	private static int polarium$formatCode(char c) {
		if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
		if (c >= '0' && c <= '9') return c - '0';
		if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
		switch (c) {
			case 'k': return 16; case 'l': return 17; case 'm': return 18;
			case 'n': return 19; case 'o': return 20; case 'r': return 21;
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
				if (code == 16 || code == 18 || code == 19) return false;
				i++;
				continue;
			}
			if (c >= 128 || (c != ' ' && POLARIUM$ASCII_INDEX[c] < 0)) return false;
		}
		return true;
	}

	@Inject(method = "draw(Ljava/lang/String;Z)V", at = @At("HEAD"), cancellable = true)
	private void polarium$batchedDraw(String text, boolean shadow, CallbackInfo ci) {
		if (!Flags.TEXT || ArcticCompat.smoothFontOn() || this.unicode || this.rightToLeft || this.obfuscated || this.underline || this.strikethrough) return;
		int len = text.length();
		if (len == 0 || !polarium$canFastBatch(text)) return;
		this.textureManager.bindTexture(this.fontTexture);
		int[] widths = this.characterWidths;
		float curX = this.x;
		float curY = this.y;
		int r = (int) (this.red * 255.0f) & 255;
		int g = (int) (this.green * 255.0f) & 255;
		int b = (int) (this.blue * 255.0f) & 255;
		int a = (int) (this.alpha * 255.0f) & 255;
		boolean colorChanged = false;
		Tessellator tess = Tessellator.getInstance();
		BufferBuilder buf = tess.getBuffer();
		boolean started = false;

		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				int code = polarium$formatCode(text.charAt(i + 1));
				if (code < 16) {
					this.obfuscated = false; this.bold = false; this.strikethrough = false;
					this.underline = false; this.italic = false;
					if (code < 0) code = 15;
					if (shadow) code += 16;
					int rgb = this.colorCodes[code];
					this.color = rgb;
					r = (rgb >> 16) & 255; g = (rgb >> 8) & 255; b = rgb & 255;
					colorChanged = true;
				} else if (code == 17) {
					this.bold = true;
				} else if (code == 20) {
					this.italic = true;
				} else if (code == 21) {
					this.obfuscated = false; this.bold = false; this.strikethrough = false;
					this.underline = false; this.italic = false;
					r = (int) (this.red * 255.0f) & 255;
					g = (int) (this.green * 255.0f) & 255;
					b = (int) (this.blue * 255.0f) & 255;
					colorChanged = true;
				}
				i++;
				continue;
			}
			if (c == ' ') { curX += this.bold ? 5.0f : 4.0f; continue; }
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
			if (!started) {
				buf.begin(7, VertexFormats.POSITION_TEXTURE_COLOR);
				started = true;
			}
			float x0 = curX, x1 = curX + f - 1.0f;
			buf.vertex(x0 + k, curY, 0.0).texture(u0, v0).color(r, g, b, a).next();
			buf.vertex(x0 - k, curY + 7.99, 0.0).texture(u0, v1).color(r, g, b, a).next();
			buf.vertex(x1 - k, curY + 7.99, 0.0).texture(u1, v1).color(r, g, b, a).next();
			buf.vertex(x1 + k, curY, 0.0).texture(u1, v0).color(r, g, b, a).next();
			if (this.bold) {
				float bx0 = curX + 1.0f, bx1 = bx0 + f - 1.0f;
				buf.vertex(bx0 + k, curY, 0.0).texture(u0, v0).color(r, g, b, a).next();
				buf.vertex(bx0 - k, curY + 7.99, 0.0).texture(u0, v1).color(r, g, b, a).next();
				buf.vertex(bx1 - k, curY + 7.99, 0.0).texture(u1, v1).color(r, g, b, a).next();
				buf.vertex(bx1 + k, curY, 0.0).texture(u1, v0).color(r, g, b, a).next();
				curX += (float) w + 1.0f;
			} else {
				curX += (float) w;
			}
		}
		if (started) tess.draw();
		if (colorChanged) GlStateManager.color(r / 255.0f, g / 255.0f, b / 255.0f, this.alpha);
		this.x = curX;
		ci.cancel();
	}
}
