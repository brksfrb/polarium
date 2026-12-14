//#if MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * {@link InterpolationHandler#interpolate()} computes the external displacement
 * since the previous tick ({@code entity.position() - previousTickPosition}) and
 * runs {@code level.noCollision(...)} to decide whether to add that delta to the
 * interpolation target. When nothing moved the entity externally (the common
 * case every tick), the delta is {@code (0, 0, 0)} and adding it is a no-op;
 * skipping the check avoids allocating vectors/AABBs and scanning block &amp;
 * entity collisions on every interpolating entity every tick.
 */
@Mixin(InterpolationHandler.class)
abstract class InterpolationSkipMixin {
	@Shadow
	@Final
	private Entity entity;

	@WrapOperation(method = "interpolate", require = 0,
			at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/InterpolationHandler;previousTickPosition:Lnet/minecraft/world/phys/Vec3;", opcode = Opcodes.GETFIELD, ordinal = 0))
	private @Nullable Vec3 polarium$skipZeroDelta(InterpolationHandler self, Operation<Vec3> get) {
		Vec3 prev = get.call(self);
		if (prev != null) {
			Vec3 pos = this.entity.position();
			if (prev.x == pos.x && prev.y == pos.y && prev.z == pos.z) {
				return null;
			}
		}
		return prev;
	}
}

//#endif
