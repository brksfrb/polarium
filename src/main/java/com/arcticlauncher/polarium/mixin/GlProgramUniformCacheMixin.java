//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.Uniform;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Single-entry identity cache on {@link GlProgram#getUniform(String)}: during
 * {@code GlCommandEncoder.executeDrawMultiple}, terrain rendering queries the
 * literal {@code "ChunkSection"} uniform thousands of times per frame against
 * the same immutable program. Uses {@code @WrapMethod} for zero allocations on
 * the cache-hit path.
 */
@Mixin(GlProgram.class)
abstract class GlProgramUniformCacheMixin {
	@Unique
	private @Nullable String polarium$lastName;

	@Unique
	private @Nullable Uniform polarium$lastUniform;

	@WrapMethod(method = "getUniform")
	private @Nullable Uniform polarium$cachedGet(String name, Operation<Uniform> original) {
		if (name == polarium$lastName) {
			return polarium$lastUniform;
		}
		Uniform u = original.call(name);
		polarium$lastName = name;
		polarium$lastUniform = u;
		return u;
	}
}
//#endif
