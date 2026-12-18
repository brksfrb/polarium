//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.TntThrottle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caps synchronous nearby chunk-section rebuilds on the render thread per frame.
 * Normal block breaking/placing (1–2 sections) stays instant; massive TNT
 * crater updates (dozens of nearby sections per frame) spill onto the
 * background async chunk workers instead of stalling FPS.
 */
@Mixin(LevelRenderer.class)
abstract class LevelRendererChunkCompileMixin {
	@Unique
	private int polarium$syncCompiled;
	@Unique
	private long polarium$syncNanos;

	@Inject(method = "compileSections", at = @At("HEAD"))
	private void polarium$resetSyncBudget(CameraRenderState camera, CallbackInfo ci) {
		polarium$syncCompiled = 0;
		polarium$syncNanos = 0L;
	}

	@WrapOperation(method = "compileSections",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"))
	private void polarium$budgetSyncCompile(SectionRenderDispatcher.RenderSection section, RenderSectionRegion region,
			Operation<Void> original) {
		if (TntThrottle.ON
				&& (polarium$syncCompiled >= TntThrottle.MAX_SYNC_SECTION_COMPILES
						|| polarium$syncNanos >= TntThrottle.MAX_SYNC_COMPILE_NANOS)) {
			section.compileAsync(region);
			return;
		}
		long start = System.nanoTime();
		original.call(section, region);
		polarium$syncNanos += System.nanoTime() - start;
		polarium$syncCompiled++;
	}
}
//#endif
