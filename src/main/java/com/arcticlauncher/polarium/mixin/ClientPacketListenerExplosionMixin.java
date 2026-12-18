package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.TntThrottle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Throttles explosion audio/visual floods from {@code ClientboundExplodePacket}
 * during massive multiplayer TNT detonations while always preserving player
 * knockback (see {@link TntThrottle}).
 */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerExplosionMixin {
	//#if MC >= 26.4
	@WrapOperation(method = "lambda$handleExplosion$0",
	//#else
	@WrapOperation(method = "handleExplosion",
	//#endif
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/multiplayer/ClientLevel;playLocalSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"))
	private void polarium$throttleExplosionSound(ClientLevel level, double x, double y, double z,
			SoundEvent sound, SoundSource source, float volume, float pitch, boolean distanceDelay,
			Operation<Void> original) {
		if (TntThrottle.allowExplosionSound(x, y, z)) {
			original.call(level, x, y, z, sound, source, volume, pitch, distanceDelay);
		}
	}

	//#if MC >= 26.4
	@WrapOperation(method = "lambda$handleExplosion$1",
	//#else
	@WrapOperation(method = "handleExplosion",
	//#endif
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/multiplayer/ClientLevel;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
	private void polarium$throttleExplosionParticle(ClientLevel level, ParticleOptions particle,
			double x, double y, double z, double xd, double yd, double zd, Operation<Void> original) {
		if (TntThrottle.allowExplosionParticle(x, y, z)) {
			original.call(level, particle, x, y, z, xd, yd, zd);
		}
	}

	@WrapOperation(method = "handleExplosion",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/multiplayer/ClientLevel;trackExplosionEffects(Lnet/minecraft/world/phys/Vec3;FILnet/minecraft/util/random/WeightedList;)V"))
	private void polarium$throttleExplosionTrack(ClientLevel level, Vec3 center, float radius, int blockCount,
			WeightedList<ExplosionParticleInfo> blockParticles, Operation<Void> original) {
		if (TntThrottle.allowExplosionTrack()) {
			original.call(level, center, radius, blockCount, blockParticles);
		}
	}
}
