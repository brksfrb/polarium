//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.ShaderPacks;
import com.arcticlauncher.polarium.gpu.GpuBatches;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A notice when entity models are on the game's renderer, so a player
 * doesn't wonder why crowds are still slow: once the game has loaded, with a
 * mod installed that keeps them there for good (an entity model mod); and
 * whenever a shader pack comes on, which pauses GPU drawing until it's off
 * (a shaders mod with no pack on changes nothing, so says nothing).
 */
@Mixin(Minecraft.class)
abstract class StepAsideNoticeMixin {
	@Unique
	private static final SystemToast.SystemToastId POLARIUM$NOTICE = new SystemToast.SystemToastId(12_000L);
	/** A pack switched off and on again within this long isn't news again. */
	@Unique
	private static final long POLARIUM$QUIET_NANOS = 60_000_000_000L;
	@Unique
	private static boolean polarium$shown;
	@Unique
	private static boolean polarium$offForGood;
	@Unique
	private static int polarium$pausesSeen;
	@Unique
	private static long polarium$pauseShownAt;
	@Unique
	private static boolean polarium$pauseShown;
	@Unique
	private static boolean polarium$wasPaused;

	@Inject(method = "runTick", at = @At("HEAD"))
	private void polarium$notice(boolean advance, CallbackInfo ci) {
		Minecraft mc = (Minecraft) (Object) this;
		if (!mc.isGameLoadFinished()) {
			return;
		}
		if (!polarium$shown) {
			polarium$shown = true;
			String mod = GpuBatches.steppedAsideFor();
			polarium$offForGood = mod != null;
			if (mod != null) {
				org.slf4j.LoggerFactory.getLogger("Polarium").info("Polarium: notice shown (GPU drawing off for {})", mod);
				SystemToast.add(mc.gui.toastManager(), POLARIUM$NOTICE, Component.literal("Polarium: GPU drawing is off"),
						Component.literal(mod + " is installed, so players are drawn the usual way and big crowds stay slow. Polarium's other speed-ups still work."));
			}
		}
		if (polarium$offForGood || !ShaderPacks.installed()) {
			return;
		}
		int pauses = ShaderPacks.pauses();
		if (pauses != polarium$pausesSeen) {
			polarium$pausesSeen = pauses;
			long now = System.nanoTime();
			if (ShaderPacks.paused() && (!polarium$pauseShown || now - polarium$pauseShownAt > POLARIUM$QUIET_NANOS)) {
				polarium$pauseShown = true;
				polarium$pauseShownAt = now;
				if (ShaderPacks.cantAsk()) {
					// The shaders mod couldn't be asked about its pack: as with any mod Polarium steps aside for.
					String name = ShaderPacks.modName();
					org.slf4j.LoggerFactory.getLogger("Polarium").info("Polarium: notice shown (GPU drawing off for {})", name);
					SystemToast.addOrUpdate(mc.gui.toastManager(), POLARIUM$NOTICE, Component.literal("Polarium: GPU drawing is off"),
							Component.literal(name + " is installed, so players are drawn the usual way and big crowds stay slow. Polarium's other speed-ups still work."));
				} else {
					org.slf4j.LoggerFactory.getLogger("Polarium").info("Polarium: notice shown (GPU drawing paused while a shader pack is on)");
					// One notice at a time: a second one replaces the first rather than queueing behind it.
					SystemToast.addOrUpdate(mc.gui.toastManager(), POLARIUM$NOTICE, Component.literal("Polarium: GPU drawing is paused"),
							Component.literal("A shader pack is on, so players are drawn the usual way and big crowds stay slow. GPU drawing returns when the shader pack is off. Polarium's other speed-ups still work."));
				}
			}
		}
		boolean paused = ShaderPacks.paused();
		if (polarium$wasPaused && !paused && polarium$pauseShown) {
			// The pack is off again: the notice no longer applies.
			SystemToast.forceHide(mc.gui.toastManager(), POLARIUM$NOTICE);
		}
		polarium$wasPaused = paused;
	}
}
//#endif
