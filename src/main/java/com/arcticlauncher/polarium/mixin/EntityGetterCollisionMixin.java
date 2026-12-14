package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.CollidableEntities;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Short-circuits {@link EntityGetter#getEntityCollisions} on the client level
 * when no loaded entity can be collided with (see {@link CollidableEntities}).
 */
@Mixin(EntityGetter.class)
interface EntityGetterCollisionMixin {
	@Inject(method = "getEntityCollisions", at = @At("HEAD"), cancellable = true, require = 0)
	private void polarium$noneToBumpInto(@Nullable Entity entity, AABB box, CallbackInfoReturnable<List<VoxelShape>> cir) {
		if (CollidableEntities.skips((EntityGetter) this, entity)) {
			cir.setReturnValue(List.of());
		}
	}
}
