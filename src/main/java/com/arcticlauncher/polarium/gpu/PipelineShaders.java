//#if MC >= 26.3
package com.arcticlauncher.polarium.gpu;

//#if MC >= 26.4
import com.mojang.blaze3d.pipeline.ShaderSource;
//#else
import com.mojang.renderpearl.api.pipeline.ShaderSource;
//#endif
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** The pipeline cache keeps its native includes alive until all background compiles finish. */
public interface PipelineShaders {
	<T> CompletableFuture<T> polarium$compile(Function<ShaderSource, CompletableFuture<T>> start);
}
//#endif
