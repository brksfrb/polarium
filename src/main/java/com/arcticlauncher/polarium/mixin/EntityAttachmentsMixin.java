//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import net.minecraft.world.entity.EntityAttachments;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Rotating an attachment point with x == 0 and z == 0 (such as player/mob name tags)
 * around the Y axis is a no-op; skip the trig and per-frame Vec3 allocation.
 */
@Mixin(EntityAttachments.class)
abstract class EntityAttachmentsMixin {
	@Inject(method = "transformPoint", at = @At("HEAD"), cancellable = true)
	private static void polarium$skipZeroXZ(Vec3 point, float yRot, CallbackInfoReturnable<Vec3> cir) {
		if (point.x == 0.0 && point.z == 0.0) {
			cir.setReturnValue(point);
		}
	}
}
//#endif
