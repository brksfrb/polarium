package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.TntThrottle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Strides per-tick smoke particles on {@link PrimedTnt} when >128 TNT are
 * active simultaneously (see {@link TntThrottle}). Avoids allocating tens of
 * thousands of immediately-evicted smoke particles (and deferred parallel-tick
 * closures) every tick while keeping 100% identical TNT physics and visuals.
 */
@Mixin(PrimedTnt.class)
abstract class PrimedTntSmokeMixin {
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
