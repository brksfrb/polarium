//#if MC >= 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.PipelineShaders;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.PipelineCache;
//#if MC >= 26.4
import com.mojang.blaze3d.pipeline.ShaderSource;
//#else
import com.mojang.renderpearl.api.pipeline.ShaderSource;
//#endif
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PipelineCache.class)
abstract class PipelineCacheMixin implements PipelineShaders {
	@Shadow @Final private ShaderSource shaderSource;

	// Both submission and cache replacement run on the render thread. Only completion runs off-thread.
	@Unique
	private CompletableFuture<Void> polarium$readers = CompletableFuture.completedFuture(null);

	@Override
	public <T> CompletableFuture<T> polarium$compile(Function<ShaderSource, CompletableFuture<T>> start) {
		CompletableFuture<T> compile = start.apply(shaderSource);
		polarium$readers = CompletableFuture.allOf(polarium$readers, compile);
		return compile;
	}

	// Let the cache clear its pipelines immediately. Only the native includes need to wait.
	@WrapOperation(method = "close", at = @At(value = "INVOKE",
			//#if MC >= 26.4
			target = "Lcom/mojang/blaze3d/pipeline/ShaderSource;close()V"))
			//#else
			target = "Lcom/mojang/renderpearl/api/pipeline/ShaderSource;close()V"))
			//#endif
	private void polarium$closeAfterCompiles(ShaderSource source, Operation<Void> original) {
		if (polarium$readers.isDone()) {
			original.call(source);
		} else {
			polarium$readers.whenComplete((unused, error) -> original.call(source));
		}
	}
}
//#endif
