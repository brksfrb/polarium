package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.AsyncNarrator;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.text2speech.Narrator;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.NarratorStatus;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Offloads blocking OS text-to-speech calls in {@link GameNarrator} onto
 * {@link AsyncNarrator} so toggling Narrator never freezes the Render thread.
 */
@Mixin(GameNarrator.class)
abstract class GameNarratorMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	@Final
	private Narrator narrator;

	@Shadow
	protected abstract NarratorStatus getStatus();

	@WrapMethod(method = "narrateMessage")
	private void polarium$asyncSay(String message, boolean interrupt, Operation<Void> original) {
		if (AsyncNarrator.enabled()) {
			AsyncNarrator.say(this.narrator, message, interrupt,
					this.minecraft.options.getFinalSoundSourceVolume(SoundSource.VOICE));
		} else {
			original.call(message, interrupt);
		}
	}

	@WrapMethod(method = "clear")
	private void polarium$asyncClear(Operation<Void> original) {
		if (AsyncNarrator.enabled()) {
			if (this.getStatus() != NarratorStatus.OFF && this.narrator.active()) {
				AsyncNarrator.clear(this.narrator);
			}
		} else {
			original.call();
		}
	}

	@WrapMethod(method = "destroy")
	private void polarium$asyncDestroy(Operation<Void> original) {
		if (AsyncNarrator.enabled()) {
			AsyncNarrator.destroy(this.narrator);
		} else {
			original.call();
		}
	}
}
