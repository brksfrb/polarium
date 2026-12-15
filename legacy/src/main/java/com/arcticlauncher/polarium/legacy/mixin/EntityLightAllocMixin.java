package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LegacyPools;
import net.minecraft.block.Blocks;
import net.minecraft.client.particle.Particle;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
abstract class EntityLightAllocMixin {
	@Shadow public World world;
	@Shadow public double x;
	@Shadow public double y;
	@Shadow public double z;
	@Shadow public boolean noClip;
	@Shadow public boolean onGround;
	@Shadow public boolean horizontalCollision;
	@Shadow public boolean verticalCollision;
	@Shadow public boolean colliding;
	@Shadow public abstract Box getBoundingBox();
	@Shadow public abstract void setBoundingBox(Box box);

	@Redirect(method = {"getLightmapCoordinates(F)I", "getBrightnessAtEyes(F)F"},
			at = @At(value = "NEW", target = "net/minecraft/util/math/BlockPos"))
	private BlockPos polarium$reuseEyePos(double x, double y, double z) {
		if (!Flags.ENTITY_LIGHT) return new BlockPos(x, y, z);
		return LegacyPools.LIGHT_POS.get().setPosition(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z));
	}

	@Inject(method = "move(DDD)V", at = @At("HEAD"), cancellable = true)
	private void polarium$fastParticleAirMove(double dx, double dy, double dz, CallbackInfo ci) {
		if (!Flags.ENTITY_LIGHT || this.noClip || !((Object) this instanceof Particle)) return;
		if (dx == 0.0 && dy == 0.0 && dz == 0.0) return;
		Box bb = this.getBoundingBox();
		double minX = dx < 0.0 ? bb.minX + dx : bb.minX;
		double maxX = dx > 0.0 ? bb.maxX + dx : bb.maxX;
		double minY = dy < 0.0 ? bb.minY + dy : bb.minY;
		double maxY = dy > 0.0 ? bb.maxY + dy : bb.maxY;
		double minZ = dz < 0.0 ? bb.minZ + dz : bb.minZ;
		double maxZ = dz > 0.0 ? bb.maxZ + dz : bb.maxZ;
		int x0 = MathHelper.floor(minX);
		int x1 = MathHelper.floor(maxX);
		int y0 = MathHelper.floor(minY) - 1;
		int y1 = MathHelper.floor(maxY);
		int z0 = MathHelper.floor(minZ);
		int z1 = MathHelper.floor(maxZ);
		if ((x1 - x0) > 2 || (y1 - y0) > 3 || (z1 - z0) > 2) return;
		World w = this.world;
		if (w == null) return;
		BlockPos.Mutable pos = LegacyPools.LIGHT_POS.get();
		for (int bx = x0; bx <= x1; bx++) {
			for (int bz = z0; bz <= z1; bz++) {
				for (int by = y0; by <= y1; by++) {
					pos.setPosition(bx, by, bz);
					if (w.getBlockState(pos).getBlock() != Blocks.AIR) return;
				}
			}
		}
		Box moved = bb.offset(dx, dy, dz);
		this.setBoundingBox(moved);
		this.x = (moved.minX + moved.maxX) * 0.5;
		this.y = moved.minY;
		this.z = (moved.minZ + moved.maxZ) * 0.5;
		this.horizontalCollision = false;
		this.verticalCollision = false;
		this.colliding = false;
		this.onGround = false;
		ci.cancel();
	}
}
