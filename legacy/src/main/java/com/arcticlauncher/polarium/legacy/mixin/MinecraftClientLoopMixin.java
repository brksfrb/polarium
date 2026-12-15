package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates the per-frame {@link Thread#yield()} in 1.8.9's game loop (which
 * causes scheduler preemption spikes on 2-4 core CPUs while chunks build) and
 * skips per-frame {@code glGetError()} driver round-trips unless
 * {@code -Dpolarium.glErrors=true}.
 */
@Mixin(MinecraftClient.class)
abstract class MinecraftClientLoopMixin {
	@Shadow
	private boolean glErrors;

	@Inject(method = "runGameLoop", at = @At("HEAD"))
	private void polarium$disableGlErrorSync(CallbackInfo ci) {
		if (Flags.LOOP && !Flags.GL_ERRORS && this.glErrors) {
			this.glErrors = false;
		}
	}

	@Redirect(method = "runGameLoop", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;yield()V"))
	private void polarium$skipFrameYield() {
		if (!Flags.LOOP) {
			Thread.yield();
		}
	}
}
