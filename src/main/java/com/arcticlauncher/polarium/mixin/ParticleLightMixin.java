//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Eliminates per-particle per-frame {@link BlockPos#containing(double, double, double)}
 * allocation inside {@link Particle#getLightCoords(float)} by reusing a
 * thread-local {@link BlockPos.MutableBlockPos}.
 */
@Mixin(Particle.class)
abstract class ParticleLightMixin {
	@Shadow
	@Final
	protected ClientLevel level;
	@Shadow
	protected double x;
	@Shadow
	protected double y;
	@Shadow
	protected double z;

	@Unique
	private static final ThreadLocal<BlockPos.MutableBlockPos> POLARIUM$POS =
			ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

	@WrapMethod(method = "getLightCoords")
	private int polarium$zeroAllocLightCoords(float partialTick, Operation<Integer> original) {
		BlockPos.MutableBlockPos pos = POLARIUM$POS.get().set(Mth.floor(this.x), Mth.floor(this.y), Mth.floor(this.z));
		return this.level.hasChunkAt(pos) ? LightCoordsUtil.getLightCoords(this.level, pos) : 0xF000F0;
	}
}
//#endif
