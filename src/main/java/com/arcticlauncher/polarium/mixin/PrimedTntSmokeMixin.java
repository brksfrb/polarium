package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.TntThrottle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Throttles client-side {@link PrimedTnt#tick} during massive multiplayer TNT
 * explosions (see {@link TntThrottle}):
 * <ul>
 *   <li>When >2,048 primed TNT are active on the client, excess TNT run a
 *       minimal fuse-only client tick instead of full block collision and
 *       section-move physics (the server remains authoritative for physics).</li>
 *   <li>When >128 primed TNT are active, per-tick smoke puffs are strided.</li>
 * </ul>
 */
@Mixin(PrimedTnt.class)
abstract class PrimedTntSmokeMixin {
	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void polarium$lightweightTntTick(CallbackInfo ci) {
		PrimedTnt self = (PrimedTnt) (Object) this;
		if (self.level().isClientSide() && !TntThrottle.allowTntFullTick(self.getId())) {
			int next = self.getFuse() - 1;
			self.setFuse(next);
			if (next <= 0) {
				self.discard();
			}
			ci.cancel();
		}
	}

	@WrapOperation(method = "tick",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
	private void polarium$strideTntSmoke(Level level, ParticleOptions particle,
			double x, double y, double z, double xd, double yd, double zd, Operation<Void> original) {
		PrimedTnt self = (PrimedTnt) (Object) this;
		if (TntThrottle.allowTntSmoke(self.getId(), self.tickCount)) {
			original.call(level, particle, x, y, z, xd, yd, zd);
		}
	}
}
