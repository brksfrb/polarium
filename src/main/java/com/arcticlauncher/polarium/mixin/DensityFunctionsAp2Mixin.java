//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.PolariumPools;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pools the temporary {@code double[]} allocated by {@code DensityFunctions$Ap2.fillArray}
 * for {@code ADD} nodes using a reentrant thread-local stack (eliminates
 * >500 MB/15s of worldgen garbage during flying / chunk streaming).
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$Ap2")
abstract class DensityFunctionsAp2Mixin {
	@Shadow
	@Final
	private DensityFunctions.TwoArgumentSimpleFunction.Type type;

	@Shadow
	@Final
	private DensityFunction argument1;

	@Shadow
	@Final
	private DensityFunction argument2;

	@Inject(method = "fillArray", at = @At("HEAD"), cancellable = true)
	private void polarium$pooledAddFill(double[] array, DensityFunction.ContextProvider context, CallbackInfo ci) {
		if (this.type == DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
			this.argument1.fillArray(array, context);
			double[] tmp = PolariumPools.borrowDouble(array.length);
			try {
				this.argument2.fillArray(tmp, context);
				for (int i = 0, len = array.length; i < len; i++) {
					array[i] += tmp[i];
				}
			} finally {
				PolariumPools.releaseDouble();
			}
			ci.cancel();
		}
	}
}
//#endif
