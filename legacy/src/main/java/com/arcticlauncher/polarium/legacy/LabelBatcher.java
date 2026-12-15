package com.arcticlauncher.polarium.legacy;

import com.mojang.blaze3d.platform.GLX;
import com.mojang.blaze3d.platform.GlStateManager;
import java.util.Arrays;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import org.lwjgl.opengl.GL11;

/**
 * Queues non-sneaking entity nametags and ArmorStand holograms during
 * {@code WorldRenderer.renderEntities} and flushes all of them in 3 batched
 * {@link Tessellator#draw()} calls (all background plates, all see-through
 * text, all depth-tested text) instead of 3 draws + ~20 GL state/matrix calls
 * per label.
 */
public final class LabelBatcher {
	private static final int[] ASCII_INDEX = new int[128];
	private static final float LABEL_SCALE = 0.016666668f * 1.6f;

	static {
		for (int i = 0; i < 128; i++) ASCII_INDEX[i] = -1;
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
			if (c > 0 && c < 128) ASCII_INDEX[c] = i;
		}
	}

	private static boolean active;
	private static int count;
	private static TextRenderer font;
	private static double[] xs = new double[256];
	private static double[] ys = new double[256];
	private static double[] zs = new double[256];
	private static String[] texts = new String[256];
	private static int[] halfWidths = new int[256];
	private static int[] yOffs = new int[256];

	private LabelBatcher() {
	}

	public static void begin() {
		active = Flags.LABEL_BATCH;
		count = 0;
		font = null;
	}

	public static boolean isActive() {
		return active;
	}

	private static int formatCode(char c) {
		if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
		if (c >= '0' && c <= '9') return c - '0';
		if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
		switch (c) {
			case 'k': return 16; case 'l': return 17; case 'm': return 18;
			case 'n': return 19; case 'o': return 20; case 'r': return 21;
			default: return -1;
		}
	}

	public static boolean canBatch(TextRenderer tr, String text) {
		if (tr == null || ArcticCompat.smoothFontOn() || tr.unicode || tr.rightToLeft || text == null || text.isEmpty()) return false;
		int len = text.length();
		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				int code = formatCode(text.charAt(i + 1));
				if (code == 16 || code == 18 || code == 19) return false;
				i++;
				continue;
			}
			if (c >= 128 || (c != ' ' && ASCII_INDEX[c] < 0)) return false;
		}
		return true;
	}

	public static void queue(TextRenderer tr, double x, double y, double z, String text) {
		if (count == xs.length) {
			int cap = xs.length << 1;
			xs = Arrays.copyOf(xs, cap);
			ys = Arrays.copyOf(ys, cap);
			zs = Arrays.copyOf(zs, cap);
			texts = Arrays.copyOf(texts, cap);
			halfWidths = Arrays.copyOf(halfWidths, cap);
			yOffs = Arrays.copyOf(yOffs, cap);
		}
		int idx = count++;
		font = tr;
		xs[idx] = x;
		ys[idx] = y;
		zs[idx] = z;
		texts[idx] = text;
		halfWidths[idx] = tr.getStringWidth(text) / 2;
		yOffs[idx] = "deadmau5".equals(text) ? -10 : 0;
	}

	private static void emitString(BufferBuilder buf, int[] widths, int[] colorCodes,
			double bx, double by, double bz,
			double rx, double ry, double rz,
			double dx, double dy, double dz,
			String text, float startX, float startY, int alpha) {
		int r = 255, g = 255, b = 255;
		boolean bold = false;
		boolean italic = false;
		float curX = startX;
		float curY = startY;
		int len = text.length();
		for (int i = 0; i < len; i++) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				int code = formatCode(text.charAt(i + 1));
				if (code < 16) {
					bold = false;
					italic = false;
					if (code < 0) code = 15;
					int rgb = colorCodes[code];
					r = (rgb >> 16) & 255;
					g = (rgb >> 8) & 255;
					b = rgb & 255;
				} else if (code == 17) {
					bold = true;
				} else if (code == 20) {
					italic = true;
				} else if (code == 21) {
					bold = false;
					italic = false;
					r = 255; g = 255; b = 255;
				}
				i++;
				continue;
			}
			if (c == ' ') {
				curX += bold ? 5.0f : 4.0f;
				continue;
			}
			int gi = ASCII_INDEX[c];
			int w = widths[gi];
			float f = (float) w - 0.01f;
			float col = (float) ((gi % 16) * 8);
			float row = (float) ((gi / 16) * 8);
			float u0 = col / 128.0f;
			float u1 = (col + f - 1.0f) / 128.0f;
			float v0 = row / 128.0f;
			float v1 = (row + 7.99f) / 128.0f;
			float k = italic ? 1.0f : 0.0f;
			emitGlyph(buf, bx, by, bz, rx, ry, rz, dx, dy, dz,
					curX, curX + f - 1.0f, curY, curY + 7.99f, k, u0, v0, u1, v1, r, g, b, alpha);
			if (bold) {
				float bx0 = curX + 1.0f;
				emitGlyph(buf, bx, by, bz, rx, ry, rz, dx, dy, dz,
						bx0, bx0 + f - 1.0f, curY, curY + 7.99f, k, u0, v0, u1, v1, r, g, b, alpha);
				curX += (float) w + 1.0f;
			} else {
				curX += (float) w;
			}
		}
	}

	private static void emitGlyph(BufferBuilder buf,
			double bx, double by, double bz,
			double rx, double ry, double rz,
			double dx, double dy, double dz,
			float x0, float x1, float y0, float y1, float k,
			float u0, float v0, float u1, float v1,
			int r, int g, int b, int a) {
		double lx0t = x0 + k, lx0b = x0 - k, lx1b = x1 - k, lx1t = x1 + k;
		buf.vertex(bx + lx0t * rx + y0 * dx, by + lx0t * ry + y0 * dy, bz + lx0t * rz + y0 * dz)
				.texture(u0, v0).color(r, g, b, a).next();
		buf.vertex(bx + lx0b * rx + y1 * dx, by + lx0b * ry + y1 * dy, bz + lx0b * rz + y1 * dz)
				.texture(u0, v1).color(r, g, b, a).next();
		buf.vertex(bx + lx1b * rx + y1 * dx, by + lx1b * ry + y1 * dy, bz + lx1b * rz + y1 * dz)
				.texture(u1, v1).color(r, g, b, a).next();
		buf.vertex(bx + lx1t * rx + y0 * dx, by + lx1t * ry + y0 * dy, bz + lx1t * rz + y0 * dz)
				.texture(u1, v0).color(r, g, b, a).next();
	}

	public static void flush(EntityRenderDispatcher dispatcher) {
		active = false;
		int n = count;
		count = 0;
		if (n == 0 || font == null) return;
		TextRenderer tr = font;
		font = null;

		double yawRad = Math.toRadians(dispatcher.yaw);
		double pitchRad = Math.toRadians(dispatcher.pitch);
		double cy = Math.cos(yawRad), sy = Math.sin(yawRad);
		double cp = Math.cos(pitchRad), sp = Math.sin(pitchRad);

		// Exact basis of Ry(-yaw) * Rx(pitch) * S(-s, -s, s)
		double s = LABEL_SCALE;
		double rx = -s * cy, ry = 0.0, rz = -s * sy;
		double dx = s * sp * sy, dy = -s * cp, dz = -s * sp * cy;

		Tessellator tess = Tessellator.getInstance();
		BufferBuilder buf = tess.getBuffer();

		GL11.glNormal3f(0.0f, 1.0f, 0.0f);
		GLX.gl13MultiTexCoord2f(GLX.lightmapTextureUnit, 240.0f, 240.0f);
		GlStateManager.disableLighting();
		GlStateManager.depthMask(false);
		GlStateManager.disableDepthTest();
		GlStateManager.enableBlend();
		GlStateManager.blendFuncSeparate(770, 771, 1, 0);

		// Pass 1: all background plates in 1 draw call
		GlStateManager.disableTexture();
		buf.begin(7, VertexFormats.POSITION_COLOR);
		for (int i = 0; i < n; i++) {
			double bx = xs[i], by = ys[i], bz = zs[i];
			double x0 = -halfWidths[i] - 1;
			double x1 = halfWidths[i] + 1;
			double y0 = -1 + yOffs[i];
			double y1 = 8 + yOffs[i];
			buf.vertex(bx + x0 * rx + y0 * dx, by + x0 * ry + y0 * dy, bz + x0 * rz + y0 * dz).color(0, 0, 0, 64).next();
			buf.vertex(bx + x0 * rx + y1 * dx, by + x0 * ry + y1 * dy, bz + x0 * rz + y1 * dz).color(0, 0, 0, 64).next();
			buf.vertex(bx + x1 * rx + y1 * dx, by + x1 * ry + y1 * dy, bz + x1 * rz + y1 * dz).color(0, 0, 0, 64).next();
			buf.vertex(bx + x1 * rx + y0 * dx, by + x1 * ry + y0 * dy, bz + x1 * rz + y0 * dz).color(0, 0, 0, 64).next();
		}
		tess.draw();
		GlStateManager.enableTexture();

		int[] widths = tr.characterWidths;
		int[] colorCodes = tr.colorCodes;
		tr.textureManager.bindTexture(tr.fontTexture);

		// Pass 2: all see-through text in 1 draw call
		buf.begin(7, VertexFormats.POSITION_TEXTURE_COLOR);
		for (int i = 0; i < n; i++) {
			emitString(buf, widths, colorCodes, xs[i], ys[i], zs[i], rx, ry, rz, dx, dy, dz,
					texts[i], (float) (-halfWidths[i]), (float) yOffs[i], 32);
		}
		tess.draw();

		// Pass 3: all depth-tested text in 1 draw call
		GlStateManager.enableDepthTest();
		GlStateManager.depthMask(true);
		buf.begin(7, VertexFormats.POSITION_TEXTURE_COLOR);
		for (int i = 0; i < n; i++) {
			emitString(buf, widths, colorCodes, xs[i], ys[i], zs[i], rx, ry, rz, dx, dy, dz,
					texts[i], (float) (-halfWidths[i]), (float) yOffs[i], 255);
			texts[i] = null;
		}
		tess.draw();

		GlStateManager.enableLighting();
		GlStateManager.disableBlend();
		GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
	}
}
