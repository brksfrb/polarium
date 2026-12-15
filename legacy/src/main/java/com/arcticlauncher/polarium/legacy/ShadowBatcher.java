package com.arcticlauncher.polarium.legacy;

import com.mojang.blaze3d.platform.GLX;
import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import net.minecraft.block.Block;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;

/**
 * Batches all entity ground shadows across the entire world into 1 single
 * {@code glDrawArrays(GL_QUADS)} call with zero per-entity {@link BlockPos}
 * heap allocations.
 */
public final class ShadowBatcher {
	private static final Identifier SHADOW_TEXTURE = new Identifier("textures/misc/shadow.png");
	private static final int INTS_PER_VERT = 6; // 3f pos + 2f uv + 4ub color = 24 bytes

	private static boolean active;
	private static int[] verts = new int[4096 * INTS_PER_VERT];
	private static int intLen;
	private static final BlockPos.Mutable POS = new BlockPos.Mutable(0, 0, 0);
	private static final BlockPos.Mutable DOWN = new BlockPos.Mutable(0, 0, 0);

	private static ByteBuffer uploadBytes = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder());
	private static IntBuffer uploadInts = uploadBytes.asIntBuffer();

	private ShadowBatcher() {
	}

	public static void begin() {
		active = Flags.SHADOW_BATCH;
		intLen = 0;
	}

	public static boolean isActive() {
		return active;
	}

	private static void ensure(int extraInts) {
		int need = intLen + extraInts;
		if (need > verts.length) {
			int cap = verts.length;
			while (cap < need) cap <<= 1;
			verts = Arrays.copyOf(verts, cap);
		}
	}

	public static void queue(World world, Entity entity, double renderX, double renderY, double renderZ,
			float shadowSize, float shadowAlpha, float tickDelta) {
		float radius = shadowSize;
		if (entity instanceof MobEntity) {
			MobEntity mob = (MobEntity) entity;
			radius *= mob.method_2638();
			if (mob.isBaby()) radius *= 0.5f;
		}
		double ex = entity.prevTickX + (entity.x - entity.prevTickX) * (double) tickDelta;
		double ey = entity.prevTickY + (entity.y - entity.prevTickY) * (double) tickDelta;
		double ez = entity.prevTickZ + (entity.z - entity.prevTickZ) * (double) tickDelta;

		int minX = MathHelper.floor(ex - (double) radius);
		int maxX = MathHelper.floor(ex + (double) radius);
		int minY = MathHelper.floor(ey - (double) radius);
		int maxY = MathHelper.floor(ey);
		int minZ = MathHelper.floor(ez - (double) radius);
		int maxZ = MathHelper.floor(ez + (double) radius);

		double offX = renderX - ex;
		double offY = renderY - ey;
		double offZ = renderZ - ez;
		double inv2R = 0.5 / (double) radius;

		for (int bx = minX; bx <= maxX; bx++) {
			for (int bz = minZ; bz <= maxZ; bz++) {
				for (int by = minY; by <= maxY; by++) {
					DOWN.setPosition(bx, by - 1, bz);
					Block block = world.getBlockState(DOWN).getBlock();
					if (block.getBlockType() == -1 || !block.renderAsNormalBlock()) continue;
					POS.setPosition(bx, by, bz);
					if (world.getLightLevelWithNeighbours(POS) <= 3) continue;
					double alpha = ((double) shadowAlpha - (renderY - ((double) by + offY)) * 0.5) * 0.5
							* (double) world.getBrightness(POS);
					if (alpha < 0.0) continue;
					if (alpha > 1.0) alpha = 1.0;

					double x0 = (double) bx + block.getMinX() + offX;
					double x1 = (double) bx + block.getMaxX() + offX;
					double y0 = (double) by + block.getMinY() + offY + 0.015625;
					double z0 = (double) bz + block.getMinZ() + offZ;
					double z1 = (double) bz + block.getMaxZ() + offZ;

					int fx0 = Float.floatToRawIntBits((float) x0);
					int fx1 = Float.floatToRawIntBits((float) x1);
					int fy0 = Float.floatToRawIntBits((float) y0);
					int fz0 = Float.floatToRawIntBits((float) z0);
					int fz1 = Float.floatToRawIntBits((float) z1);
					int u0 = Float.floatToRawIntBits((float) ((renderX - x0) * inv2R + 0.5));
					int u1 = Float.floatToRawIntBits((float) ((renderX - x1) * inv2R + 0.5));
					int v0 = Float.floatToRawIntBits((float) ((renderZ - z0) * inv2R + 0.5));
					int v1 = Float.floatToRawIntBits((float) ((renderZ - z1) * inv2R + 0.5));
					int col = ((((int) (alpha * 255.0)) & 0xFF) << 24) | 0x00FFFFFF;

					ensure(4 * INTS_PER_VERT);
					int[] dst = verts;
					int i = intLen;
					dst[i++] = fx0; dst[i++] = fy0; dst[i++] = fz0; dst[i++] = u0; dst[i++] = v0; dst[i++] = col;
					dst[i++] = fx0; dst[i++] = fy0; dst[i++] = fz1; dst[i++] = u0; dst[i++] = v1; dst[i++] = col;
					dst[i++] = fx1; dst[i++] = fy0; dst[i++] = fz1; dst[i++] = u1; dst[i++] = v1; dst[i++] = col;
					dst[i++] = fx1; dst[i++] = fy0; dst[i++] = fz0; dst[i++] = u1; dst[i++] = v0; dst[i++] = col;
					intLen = i;
				}
			}
		}
	}

	public static void flush(EntityRenderDispatcher dispatcher) {
		active = false;
		int len = intLen;
		intLen = 0;
		if (len == 0) return;

		int bytes = len << 2;
		if (bytes > uploadBytes.capacity()) {
			int cap = uploadBytes.capacity();
			while (cap < bytes) cap <<= 1;
			uploadBytes = ByteBuffer.allocateDirect(cap).order(ByteOrder.nativeOrder());
			uploadInts = uploadBytes.asIntBuffer();
		}
		uploadInts.clear();
		uploadInts.put(verts, 0, len);

		GlStateManager.enableBlend();
		GlStateManager.blendFunc(770, 771);
		dispatcher.textureManager.bindTexture(SHADOW_TEXTURE);
		GlStateManager.depthMask(false);
		GLX.gl13MultiTexCoord2f(GLX.lightmapTextureUnit, 240.0f, 240.0f);

		GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);

		uploadBytes.position(0);
		GL11.glVertexPointer(3, GL11.GL_FLOAT, 24, uploadBytes);
		uploadBytes.position(12);
		GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 24, uploadBytes);
		uploadBytes.position(20);
		GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 24, uploadBytes);

		GL11.glDrawArrays(GL11.GL_QUADS, 0, len / INTS_PER_VERT);

		GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
		GlStateManager.clearColor();
		GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);

		GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
		GlStateManager.disableBlend();
		GlStateManager.depthMask(true);
	}
}
