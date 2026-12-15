package com.arcticlauncher.polarium.legacy;

import com.mojang.blaze3d.platform.GLX;
import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.ModelBox;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.model.BiPedModel;
import net.minecraft.client.render.model.ModelPart;
import net.minecraft.client.util.TexturedQuad;
import net.minecraft.client.util.math.TexturePosition;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

/**
 * Cross-entity batcher for armor base layers (grouped by texture) and armor
 * enchantment glint (single shared texture across all players), computed
 * purely in Java camera-relative world space with ZERO {@code glGetFloat}
 * calls (avoiding Mesa {@code glthread} synchronous stalls).
 */
public final class ArmorBatcher {
	private static final Identifier GLINT_TEXTURE = new Identifier("textures/misc/enchanted_item_glint.png");
	private static final int FLOATS_PER_QUAD = 23; // 4*(x,y,z,u,v) + (nx,ny,nz)
	private static final int BASE_INTS_PER_VERT = 7; // 3f pos + 2f uv0 + 2s uv2 + 3b+1 norm = 28 bytes
	private static final int GLINT_INTS_PER_VERT = 5; // 3f pos + 2f uv0 = 20 bytes
	private static final float DEG2RAD = (float) (Math.PI / 180.0);

	private static final IdentityHashMap<ModelPart, PartMesh> MESH_CACHE = new IdentityHashMap<ModelPart, PartMesh>(64);

	// Entity-to-camera-relative-world 3x4 affine transform:
	// E = T(ex, ey, ez) * Ry(180 - bodyYaw) * S(-s, -s, s) * T(0, -1.5078125, 0)
	// Col 0 = (e00, 0, e20), Col 1 = (0, e11, 0), Col 2 = (e02, 0, e22), Col 3 = (etx, ety, etz)
	private static boolean entityReady;
	private static float e00, e20, e11, e02, e22, etx, ety, etz;
	// Unit-length upper 3x3 for normals (without scale s): Col 0 = (-cy, 0, sy), Col 1 = (0, -1, 0), Col 2 = (sy, 0, cy)
	private static float un00, un20, un02, un22;

	private static final class PartMesh {
		final int cuboidCount;
		final int quadCount;
		final float[] data;

		PartMesh(int cuboidCount, int quadCount, float[] data) {
			this.cuboidCount = cuboidCount;
			this.quadCount = quadCount;
			this.data = data;
		}
	}

	private static final class TexBucket {
		final Identifier texture;
		int[] verts = new int[4096 * BASE_INTS_PER_VERT];
		int intLen;

		TexBucket(Identifier texture) {
			this.texture = texture;
		}

		void ensure(int extraInts) {
			int need = intLen + extraInts;
			if (need > verts.length) {
				int cap = verts.length;
				while (cap < need) cap <<= 1;
				verts = Arrays.copyOf(verts, cap);
			}
		}
	}

	private static boolean active;
	private static TexBucket[] buckets = new TexBucket[16];
	private static int bucketCount;
	private static int[] glintVerts = new int[16384 * GLINT_INTS_PER_VERT];
	private static int glintIntLen;

	private static ByteBuffer uploadBytes = ByteBuffer.allocateDirect(512 * 1024).order(ByteOrder.nativeOrder());
	private static IntBuffer uploadInts = uploadBytes.asIntBuffer();
	private static int glintVbo;

	private ArmorBatcher() {
	}

	public static void begin() {
		active = Flags.ARMOR_BATCH;
		entityReady = false;
		for (int i = 0; i < bucketCount; i++) {
			buckets[i].intLen = 0;
		}
		glintIntLen = 0;
	}

	public static boolean isActive() {
		return active;
	}

	public static void setEntityTransform(double x, double y, double z, float bodyYaw, float entityScale) {
		if (!active) return;
		float rad = (180.0f - bodyYaw) * DEG2RAD;
		float cy = MathHelper.cos(rad);
		float sy = MathHelper.sin(rad);
		un00 = -cy; un20 = sy;
		un02 = sy;  un22 = cy;
		e00 = un00 * entityScale; e20 = un20 * entityScale;
		e11 = -entityScale;
		e02 = un02 * entityScale; e22 = un22 * entityScale;
		etx = (float) x;
		ety = (float) (y + (double) entityScale * 1.5078125);
		etz = (float) z;
		entityReady = true;
	}

	public static void clearEntityTransform() {
		entityReady = false;
	}

	public static boolean hasEntityTransform() {
		return active && entityReady;
	}

	private static boolean canBatchPart(ModelPart p) {
		return p == null || p.hide || !p.visible || p.modelList == null || p.modelList.isEmpty();
	}

	public static boolean canBatch(BiPedModel m) {
		return m != null && !m.child && m.getClass() == BiPedModel.class
				&& canBatchPart(m.head) && canBatchPart(m.body)
				&& canBatchPart(m.rightArm) && canBatchPart(m.leftArm)
				&& canBatchPart(m.rightLeg) && canBatchPart(m.leftLeg)
				&& canBatchPart(m.hat);
	}

	private static TexBucket bucketFor(Identifier tex) {
		for (int i = 0; i < bucketCount; i++) {
			TexBucket b = buckets[i];
			if (b.texture == tex || b.texture.equals(tex)) return b;
		}
		if (bucketCount == buckets.length) {
			buckets = Arrays.copyOf(buckets, buckets.length << 1);
		}
		TexBucket b = new TexBucket(tex);
		buckets[bucketCount++] = b;
		return b;
	}

	private static void ensureGlint(int extraInts) {
		int need = glintIntLen + extraInts;
		if (need > glintVerts.length) {
			int cap = glintVerts.length;
			while (cap < need) cap <<= 1;
			glintVerts = Arrays.copyOf(glintVerts, cap);
		}
	}

	private static void ensureUploadBytes(int bytes) {
		if (bytes > uploadBytes.capacity()) {
			int cap = uploadBytes.capacity();
			while (cap < bytes) cap <<= 1;
			uploadBytes = ByteBuffer.allocateDirect(cap).order(ByteOrder.nativeOrder());
			uploadInts = uploadBytes.asIntBuffer();
		}
	}

	private static PartMesh meshOf(ModelPart part) {
		List<ModelBox> cuboids = part.cuboids;
		int count = cuboids == null ? 0 : cuboids.size();
		PartMesh cached = MESH_CACHE.get(part);
		if (cached != null && cached.cuboidCount == count) return cached;
		int totalQuads = 0;
		for (int i = 0; i < count; i++) {
			TexturedQuad[] qs = cuboids.get(i).quads;
			if (qs != null) {
				for (int j = 0; j < qs.length; j++) {
					if (qs[j] != null) totalQuads++;
				}
			}
		}
		float[] data = new float[totalQuads * FLOATS_PER_QUAD];
		int off = 0;
		for (int i = 0; i < count; i++) {
			TexturedQuad[] qs = cuboids.get(i).quads;
			if (qs == null) continue;
			for (int j = 0; j < qs.length; j++) {
				TexturedQuad q = qs[j];
				if (q == null) continue;
				TexturePosition[] pos = q.positions;
				Vec3d v1 = pos[1].position.reverseSubtract(pos[0].position);
				Vec3d v2 = pos[1].position.reverseSubtract(pos[2].position);
				Vec3d n = v2.crossProduct(v1).normalize();
				float nx = (float) n.x;
				float ny = (float) n.y;
				float nz = (float) n.z;
				if (q.field_1507) {
					nx = -nx;
					ny = -ny;
					nz = -nz;
				}
				for (int v = 0; v < 4; v++) {
					TexturePosition tp = pos[v];
					data[off++] = (float) tp.position.x;
					data[off++] = (float) tp.position.y;
					data[off++] = (float) tp.position.z;
					data[off++] = tp.u;
					data[off++] = tp.v;
				}
				data[off++] = nx;
				data[off++] = ny;
				data[off++] = nz;
			}
		}
		PartMesh mesh = new PartMesh(count, totalQuads, data);
		if (MESH_CACHE.size() < 2048) MESH_CACHE.put(part, mesh);
		return mesh;
	}

	/** Queues one armor ModelPart into its texture bucket (and glint bucket in the same pass). */
	public static void queuePart(Identifier tex, ModelPart part, float scale, float sneakY, int packedLightmap, boolean glint) {
		if (part == null || part.hide || !part.visible) return;
		PartMesh mesh = meshOf(part);
		int quads = mesh.quadCount;
		if (quads == 0) return;

		TexBucket bucket = bucketFor(tex);
		bucket.ensure(quads * 4 * BASE_INTS_PER_VERT);
		int[] dst = bucket.verts;
		int di = bucket.intLen;

		int[] gdst = null;
		int gi = 0;
		if (glint) {
			ensureGlint(quads * 4 * GLINT_INTS_PER_VERT);
			gdst = glintVerts;
			gi = glintIntLen;
		}

		float ox = part.offsetX + part.pivotX * scale;
		float oy = part.offsetY + part.pivotY * scale + sneakY;
		float oz = part.offsetZ + part.pivotZ * scale;

		float tx0 = e00 * ox + e02 * oz + etx;
		float ty0 = e11 * oy + ety;
		float tz0 = e20 * ox + e22 * oz + etz;

		float rx = part.posX, ry = part.posY, rz = part.posZ;
		float n00, n01, n02, n10, n11, n12, n20, n21, n22;
		float c00, c01, c02, c10, c11, c12, c20, c21, c22;
		if (rx == 0.0f && ry == 0.0f && rz == 0.0f) {
			n00 = un00; n01 = 0.0f;  n02 = un02;
			n10 = 0.0f; n11 = -1.0f; n12 = 0.0f;
			n20 = un20; n21 = 0.0f;  n22 = un22;
			c00 = e00 * scale; c01 = 0.0f;        c02 = e02 * scale;
			c10 = 0.0f;        c11 = e11 * scale; c12 = 0.0f;
			c20 = e20 * scale; c21 = 0.0f;        c22 = e22 * scale;
		} else {
			float sx = rx == 0.0f ? 0.0f : MathHelper.sin(rx);
			float cx = rx == 0.0f ? 1.0f : MathHelper.cos(rx);
			float sy = ry == 0.0f ? 0.0f : MathHelper.sin(ry);
			float cy = ry == 0.0f ? 1.0f : MathHelper.cos(ry);
			float sz = rz == 0.0f ? 0.0f : MathHelper.sin(rz);
			float cz = rz == 0.0f ? 1.0f : MathHelper.cos(rz);

			float r00 = cz * cy;
			float r01 = cz * sy * sx - sz * cx;
			float r02 = cz * sy * cx + sz * sx;
			float r10 = sz * cy;
			float r11 = sz * sy * sx + cz * cx;
			float r12 = sz * sy * cx - cz * sx;
			float r20 = -sy;
			float r21 = cy * sx;
			float r22 = cy * cx;

			// Unit normal matrix N = Un * R (already orthonormal -> zero sqrt needed!)
			n00 = un00 * r00 + un02 * r20;
			n01 = un00 * r01 + un02 * r21;
			n02 = un00 * r02 + un02 * r22;
			n10 = -r10;
			n11 = -r11;
			n12 = -r12;
			n20 = un20 * r00 + un22 * r20;
			n21 = un20 * r01 + un22 * r21;
			n22 = un20 * r02 + un22 * r22;

			float es = (-e11) * scale;
			c00 = n00 * es; c01 = n01 * es; c02 = n02 * es;
			c10 = n10 * es; c11 = n11 * es; c12 = n12 * es;
			c20 = n20 * es; c21 = n21 * es; c22 = n22 * es;
		}

		float[] data = mesh.data;
		for (int q = 0, i = 0; q < quads; q++, i += FLOATS_PER_QUAD) {
			float lnx = data[i + 20], lny = data[i + 21], lnz = data[i + 22];
			int nx = (int) ((n00 * lnx + n01 * lny + n02 * lnz) * 127.0f);
			int ny = (int) ((n10 * lnx + n11 * lny + n12 * lnz) * 127.0f);
			int nz = (int) ((n20 * lnx + n21 * lny + n22 * lnz) * 127.0f);
			int packedNorm = (nx & 0xFF) | ((ny & 0xFF) << 8) | ((nz & 0xFF) << 16);

			for (int v = 0; v < 20; v += 5) {
				float lx = data[i + v], ly = data[i + v + 1], lz = data[i + v + 2];
				int bx = Float.floatToRawIntBits(c00 * lx + c01 * ly + c02 * lz + tx0);
				int by = Float.floatToRawIntBits(c10 * lx + c11 * ly + c12 * lz + ty0);
				int bz = Float.floatToRawIntBits(c20 * lx + c21 * ly + c22 * lz + tz0);
				int bu = Float.floatToRawIntBits(data[i + v + 3]);
				int bv = Float.floatToRawIntBits(data[i + v + 4]);

				dst[di++] = bx;
				dst[di++] = by;
				dst[di++] = bz;
				dst[di++] = bu;
				dst[di++] = bv;
				dst[di++] = packedLightmap;
				dst[di++] = packedNorm;

				if (glint) {
					gdst[gi++] = bx;
					gdst[gi++] = by;
					gdst[gi++] = bz;
					gdst[gi++] = bu;
					gdst[gi++] = bv;
				}
			}
		}
		bucket.intLen = di;
		if (glint) glintIntLen = gi;
	}

	public static void flush(EntityRenderDispatcher dispatcher) {
		active = false;
		entityReady = false;
		boolean hasBase = false;
		for (int i = 0; i < bucketCount; i++) {
			if (buckets[i].intLen > 0) { hasBase = true; break; }
		}
		if (!hasBase && glintIntLen == 0) return;

		// Keep current camera GL_MODELVIEW_MATRIX intact!
		GlStateManager.disableCull();
		GlStateManager.enableLighting();
		GlStateManager.enableDepthTest();
		GlStateManager.depthMask(true);
		GlStateManager.depthFunc(515);
		GlStateManager.disableBlend();
		GlStateManager.enableAlphaTest();
		GlStateManager.alphaFunc(516, 0.1f);
		GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);

		if (hasBase) {
			GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
			GLX.gl13ClientActiveTexture(GLX.textureUnit);
			GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
			GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
			GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
			GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);

			for (int i = 0; i < bucketCount; i++) {
				TexBucket b = buckets[i];
				int len = b.intLen;
				if (len == 0) continue;
				b.intLen = 0;

				dispatcher.textureManager.bindTexture(b.texture);
				ensureUploadBytes(len << 2);
				uploadInts.clear();
				uploadInts.put(b.verts, 0, len);

				uploadBytes.position(0);
				GL11.glVertexPointer(3, GL11.GL_FLOAT, 28, uploadBytes);
				GLX.gl13ClientActiveTexture(GLX.textureUnit);
				uploadBytes.position(12);
				GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 28, uploadBytes);
				GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
				uploadBytes.position(20);
				GL11.glTexCoordPointer(2, GL11.GL_SHORT, 28, uploadBytes);
				uploadBytes.position(24);
				GL11.glNormalPointer(GL11.GL_BYTE, 28, uploadBytes);

				GL11.glDrawArrays(GL11.GL_QUADS, 0, len / BASE_INTS_PER_VERT);
			}

			GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
			GLX.gl13ClientActiveTexture(GLX.lightmapTextureUnit);
			GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
			GLX.gl13ClientActiveTexture(GLX.textureUnit);
			GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
			GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
		}

		int gLen = glintIntLen;
		glintIntLen = 0;
		if (gLen > 0) {
			int gVerts = gLen / GLINT_INTS_PER_VERT;
			ensureUploadBytes(gLen << 2);
			uploadInts.clear();
			uploadInts.put(glintVerts, 0, gLen);

			dispatcher.textureManager.bindTexture(GLINT_TEXTURE);
			GlStateManager.enableBlend();
			// Exact vanilla GL_EQUAL (514): base and glint share bit-identical vertex positions!
			GlStateManager.depthFunc(514);
			GlStateManager.depthMask(false);
			GlStateManager.disableLighting();
			GlStateManager.blendFunc(768, 1);
			GlStateManager.color(0.38f, 0.19f, 0.608f, 1.0f);

			boolean useVbo = GLX.supportsVbo();
			if (useVbo) {
				if (glintVbo == 0) glintVbo = GLX.gl15GenBuffers();
				uploadBytes.position(0);
				uploadBytes.limit(gLen << 2);
				GLX.gl15BindBuffer(GLX.arrayBuffer, glintVbo);
				GLX.gl15BufferData(GLX.arrayBuffer, uploadBytes, GL15.GL_STREAM_DRAW);
				uploadBytes.limit(uploadBytes.capacity());
				GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
				GLX.gl13ClientActiveTexture(GLX.textureUnit);
				GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
				GL11.glVertexPointer(3, GL11.GL_FLOAT, 20, 0L);
				GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 20, 12L);
			} else {
				GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
				GLX.gl13ClientActiveTexture(GLX.textureUnit);
				GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
				uploadBytes.position(0);
				GL11.glVertexPointer(3, GL11.GL_FLOAT, 20, uploadBytes);
				uploadBytes.position(12);
				GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 20, uploadBytes);
			}

			float f = (float) (MinecraftClient.getTime() % 1000000L) * 0.02f;
			for (int pass = 0; pass < 2; pass++) {
				GlStateManager.matrixMode(5890);
				GlStateManager.loadIdentity();
				GlStateManager.scale(0.33333334f, 0.33333334f, 0.33333334f);
				GlStateManager.rotate(30.0f - (float) pass * 60.0f, 0.0f, 0.0f, 1.0f);
				GlStateManager.translate(0.0f, f * (0.001f + (float) pass * 0.003f) * 20.0f, 0.0f);
				GlStateManager.matrixMode(5888);
				GL11.glDrawArrays(GL11.GL_QUADS, 0, gVerts);
			}

			GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
			GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
			if (useVbo) GLX.gl15BindBuffer(GLX.arrayBuffer, 0);

			GlStateManager.matrixMode(5890);
			GlStateManager.loadIdentity();
			GlStateManager.matrixMode(5888);
			GlStateManager.enableLighting();
			GlStateManager.depthMask(true);
			GlStateManager.depthFunc(515);
			GlStateManager.disableBlend();
			GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
		}

		GlStateManager.enableCull();
	}
}
