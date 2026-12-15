//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fast-paths {@link Particle#move(double, double, double)} when every block
 * overlapped by the swept bounding box is air (95%+ of airborne combat
 * particles), skipping {@code Entity.collideBoundingBox}, {@code BlockCollisions},
 * and {@code Shapes.create} allocations entirely.
 */
@Mixin(Particle.class)
abstract class ParticleMoveMixin {
	@Shadow
	@Final
	protected ClientLevel level;

	@Shadow
	protected boolean hasPhysics;

	@Shadow
	private boolean stoppedByCollision;

	@Shadow
	protected boolean onGround;

	@Shadow
	public abstract AABB getBoundingBox();

	@Shadow
	public abstract void setBoundingBox(AABB box);

	@Shadow
	protected abstract void setLocationFromBoundingbox();

	@Unique
	private static final boolean POLARIUM$FAST_PARTICLES = !"false".equals(System.getProperty("polarium.fastParticles"));

	@Unique
	private static final BlockPos.MutableBlockPos POLARIUM$POS = new BlockPos.MutableBlockPos();

	@Inject(method = "move", at = @At("HEAD"), cancellable = true)
	private void polarium$fastAirMove(double xd, double yd, double zd, CallbackInfo ci) {
		if (!POLARIUM$FAST_PARTICLES || this.stoppedByCollision || !this.hasPhysics) {
			return;
		}
		if (xd == 0.0 && yd == 0.0 && zd == 0.0) {
			return;
		}
		double distSq = xd * xd + yd * yd + zd * zd;
		if (distSq >= 10000.0) {
			return;
		}
		AABB bb = this.getBoundingBox();
		double minX = xd < 0.0 ? bb.minX + xd : bb.minX;
		double maxX = xd > 0.0 ? bb.maxX + xd : bb.maxX;
		double minY = yd < 0.0 ? bb.minY + yd : bb.minY;
		double maxY = yd > 0.0 ? bb.maxY + yd : bb.maxY;
		double minZ = zd < 0.0 ? bb.minZ + zd : bb.minZ;
		double maxZ = zd > 0.0 ? bb.maxZ + zd : bb.maxZ;
		int x0 = Mth.floor(minX - 1.0E-7);
		int x1 = Mth.floor(maxX + 1.0E-7);
		int y0 = Mth.floor(minY - 1.0E-7) - 1; // -1 covers 1.5-block fences/walls below
		int y1 = Mth.floor(maxY + 1.0E-7);
		int z0 = Mth.floor(minZ - 1.0E-7);
		int z1 = Mth.floor(maxZ + 1.0E-7);
		// Only fast-path small swept volumes (normal particle steps are 1-2 blocks)
		if ((x1 - x0) > 2 || (y1 - y0) > 3 || (z1 - z0) > 2) {
			return;
		}
		BlockPos.MutableBlockPos pos = POLARIUM$POS;
		ClientLevel lvl = this.level;
		for (int bx = x0; bx <= x1; bx++) {
			for (int bz = z0; bz <= z1; bz++) {
				for (int by = y0; by <= y1; by++) {
					pos.set(bx, by, bz);
					if (!lvl.getBlockState(pos).isAir()) {
						return;
					}
				}
			}
		}
		this.setBoundingBox(bb.move(xd, yd, zd));
		this.setLocationFromBoundingbox();
		this.onGround = false;
		ci.cancel();
	}
}
//#endif
