//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Replaces per-particle {@code new Quaternionf} + 4x {@code new Vector3f} +
 * 4x full quaternion rotations in {@link QuadParticleRenderState#renderRotatedQuad}
 * with direct computation of the two rotated quad basis vectors (right and up)
 * in scalar floats, matching JOML's {@code Vector3f.rotate(Quaternionfc)}
 * bit-for-bit with zero heap allocations.
 */
@Mixin(QuadParticleRenderState.class)
abstract class QuadParticleRenderStateMixin {
	@Unique
	private static final boolean POLARIUM$FAST_PARTICLES = !"false".equals(System.getProperty("polarium.fastParticles"));

	@WrapMethod(method = "renderRotatedQuad")
	private void polarium$fastQuad(VertexConsumer vc, float x, float y, float z,
			float qx, float qy, float qz, float qw, float scale,
			float u0, float u1, float v0, float v1, int color, int light,
			Operation<Void> original) {
		if (!POLARIUM$FAST_PARTICLES) {
			original.call(vc, x, y, z, qx, qy, qz, qw, scale, u0, u1, v0, v1, color, light);
			return;
		}
		float xx = qx * qx;
		float yy = qy * qy;
		float zz = qz * qz;
		float ww = qw * qw;
		float xy = qx * qy;
		float xz = qx * qz;
		float yz = qy * qz;
		float wx = qw * qx;
		float wy = qw * qy;
		float wz = qw * qz;
		// Column 0 of R(q) scaled: rotated (1, 0, 0) * scale
		float rx = (ww + xx - yy - zz) * scale;
		float ry = 2.0f * (xy + wz) * scale;
		float rz = 2.0f * (xz - wy) * scale;
		// Column 1 of R(q) scaled: rotated (0, 1, 0) * scale
		float ux = 2.0f * (xy - wz) * scale;
		float uy = (ww - xx + yy - zz) * scale;
		float uz = 2.0f * (yz + wx) * scale;

		// Corners: (1,-1) (u1,v1), (1,1) (u1,v0), (-1,1) (u0,v0), (-1,-1) (u0,v1)
		vc.addVertex(x + rx - ux, y + ry - uy, z + rz - uz).setUv(u1, v1).setColor(color).setLight(light);
		vc.addVertex(x + rx + ux, y + ry + uy, z + rz + uz).setUv(u1, v0).setColor(color).setLight(light);
		vc.addVertex(x - rx + ux, y - ry + uy, z - rz + uz).setUv(u0, v0).setColor(color).setLight(light);
		vc.addVertex(x - rx - ux, y - ry - uy, z - rz - uz).setUv(u0, v1).setColor(color).setLight(light);
	}
}
//#endif
