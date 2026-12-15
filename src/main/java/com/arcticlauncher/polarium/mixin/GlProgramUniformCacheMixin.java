//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.Uniform;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Single-entry identity cache on {@link GlProgram#getUniform(String)}: during
 * {@code GlCommandEncoder.executeDrawMultiple}, terrain rendering queries the
 * literal {@code "ChunkSection"} uniform thousands of times per frame against
 * the same immutable program.
 */
@Mixin(GlProgram.class)
abstract class GlProgramUniformCacheMixin {
	@Unique
	private @Nullable String polarium$lastName;

	@Unique
	private @Nullable Uniform polarium$lastUniform;

	@Inject(method = "getUniform", at = @At("HEAD"), cancellable = true)
	private void polarium$cachedGet(String name, CallbackInfoReturnable<Uniform> cir) {
		if (name == polarium$lastName) {
			cir.setReturnValue(polarium$lastUniform);
		}
	}

	@Inject(method = "getUniform", at = @At("RETURN"))
	private void polarium$cachePut(String name, CallbackInfoReturnable<Uniform> cir) {
		polarium$lastName = name;
		polarium$lastUniform = cir.getReturnValue();
	}
}
//#endif
