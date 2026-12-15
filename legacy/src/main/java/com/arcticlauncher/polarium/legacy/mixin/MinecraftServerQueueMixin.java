package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListenableFutureTask;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Util;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces vanilla 1.8.9's blocking {@code synchronized (this.queue)} task
 * execution in {@link MinecraftServer} (which held the monitor while running
 * every queued server task, stalling callers like the client thread for
 * 50-100ms) with a lock-free {@link ConcurrentLinkedQueue}.
 */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerQueueMixin {
	@Shadow
	@Final
	private static Logger LOGGER;

	@Shadow
	public abstract boolean isOnThread();

	@Shadow
	public abstract boolean isStopped();

	@Unique
	private final ConcurrentLinkedQueue<FutureTask<?>> polarium$lockFreeQueue = new ConcurrentLinkedQueue<FutureTask<?>>();

	@Inject(method = "method_10815", at = @At("HEAD"), cancellable = true)
	private <V> void polarium$enqueueLockFree(Callable<V> callable, CallbackInfoReturnable<ListenableFuture<V>> cir) {
		if (!Flags.LOOP) {
			return;
		}
		if (!this.isOnThread() && !this.isStopped()) {
			ListenableFutureTask<V> task = ListenableFutureTask.create(callable);
			this.polarium$lockFreeQueue.add(task);
			cir.setReturnValue(task);
		}
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void polarium$drainLockFree(CallbackInfo ci) {
		FutureTask<?> task;
		while ((task = this.polarium$lockFreeQueue.poll()) != null) {
			Util.executeTask(task, LOGGER);
		}
	}
}
