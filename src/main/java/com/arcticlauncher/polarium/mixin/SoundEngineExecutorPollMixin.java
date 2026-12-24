package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.SoundTasks;
import java.util.Queue;
import net.minecraft.client.sounds.SoundEngineExecutor;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Crash #1211: the sound thread's {@code pollTask} peeks, then removes; a sound reload clearing the queue in
 * between made {@code remove()} throw NoSuchElementException on the "Sound engine" thread. Only the sound engine's
 * executor takes the safe path ({@link SoundTasks#poll}); every other event loop (render and server thread) runs
 * vanilla's code unchanged. The 1.21.11 and 1.16.5 builds are pack-ZIP-only backports without client mixins, so
 * this one is not part of them (see packOnly in build.gradle).
 */
@Mixin(BlockableEventLoop.class)
abstract class SoundEngineExecutorPollMixin<R extends Runnable> {
	@Shadow
	@Final
	private Queue<R> pendingRunnables;

	@Shadow
	protected abstract boolean shouldRunAllTasks();

	@Shadow
	protected abstract void throwDelayedException();

	@Shadow
	protected abstract boolean shouldRun(R task);

	@Shadow
	protected abstract void doRunTask(R task);

	@Inject(method = "pollTask", at = @At("HEAD"), cancellable = true)
	private void polarium$racefreeSoundPoll(CallbackInfoReturnable<Boolean> cir) {
		if (!(((Object) this) instanceof SoundEngineExecutor)) {
			return;
		}
		this.throwDelayedException();
		cir.setReturnValue(SoundTasks.poll(this.pendingRunnables, this.shouldRunAllTasks(), this::shouldRun, this::doRunTask));
	}
}
