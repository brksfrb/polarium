//#if MC >= 1.21.11 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.SurfaceRuleAccess;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces iterator allocation in {@code SurfaceRules$SequenceRule.tryApply}
 * with an indexed loop (eliminates hundreds of MB of {@code Iterators$ArrayItr}
 * garbage during chunk generation).
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$SequenceRule")
abstract class SurfaceRulesSequenceMixin {
	@Shadow
	@Final
	private List<?> rules;

	@Inject(method = "tryApply", at = @At("HEAD"), cancellable = true)
	private void polarium$indexedTryApply(int x, int y, int z, CallbackInfoReturnable<@Nullable BlockState> cir) {
		cir.setReturnValue(SurfaceRuleAccess.applyAll(this.rules, x, y, z));
	}
}
//#endif
