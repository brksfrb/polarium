//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates per-particle per-frame {@link BlockPos#containing(double, double, double)}
 * allocation inside {@link Particle#getLightCoords(float)} by reusing a
 * thread-local {@link BlockPos.MutableBlockPos} with zero wrapper allocations.
 */
@Mixin(Particle.class)
abstract class ParticleLightMixin {
	@Unique
	private static final ThreadLocal<BlockPos.MutableBlockPos> POLARIUM$POS =
			ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

	@Redirect(method = "getLightCoords", require = 0,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;containing(DDD)Lnet/minecraft/core/BlockPos;"))
	private BlockPos polarium$reuseLightPos(double x, double y, double z) {
		return POLARIUM$POS.get().set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
	}
}
//#endif
