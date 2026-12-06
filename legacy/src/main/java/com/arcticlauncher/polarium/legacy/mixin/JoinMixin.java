package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.server.integrated.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Two waits on the way into a world that do nothing for the player.
 *
 * <p>Priority above the default: the Arctic Client redirects the same collection call in connect() (optional
 * on its side), and of two redirects of one call the higher priority is the one applied.
 */
@Mixin(value = MinecraftClient.class, priority = 1100)
abstract class JoinMixin {
	@Shadow
	private IntegratedServer server;

	@Shadow
	public ClientWorld world;

	@Unique
	private boolean polarium$leavingWorld;

	@Inject(method = "connect(Lnet/minecraft/client/world/ClientWorld;Ljava/lang/String;)V", at = @At("HEAD"))
	private void polarium$noteWorld(ClientWorld next, String message, CallbackInfo ci) {
		polarium$leavingWorld = next == null && world != null;
	}

	/**
	 * The game asks for a full garbage collection whenever a world is set or cleared: three on the way into
	 * a singleplayer world, two into a server from the menu, two per move between a network's servers. Each
	 * stops every thread, for longer the more the heap holds. Only leaving a world for the menus still
	 * collects (nothing is on screen to stall, and the old world goes at once); a new world is left to the
	 * collector's own schedule.
	 */
	@Redirect(method = "connect(Lnet/minecraft/client/world/ClientWorld;Ljava/lang/String;)V",
			at = @At(value = "INVOKE", target = "Ljava/lang/System;gc()V"), require = 0)
	private void polarium$collectOnlyWhenLeaving() {
		if (!Flags.JOIN_GC || polarium$leavingWorld) {
			System.gc();
		}
	}

	@Redirect(method = "startIntegratedServer", at = @At(value = "INVOKE", target = "Ljava/lang/System;gc()V"))
	private void polarium$noCollectionBeforeServer() {
		if (!Flags.JOIN_GC) {
			System.gc();
		}
	}

	/**
	 * While the singleplayer server prepares, the game sleeps 200 ms between looks at it. Same sleep and
	 * the same redraw rhythm of the loading screen, but it ends as soon as the server is ready.
	 */
	@Redirect(method = "startIntegratedServer", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V"))
	private void polarium$sleepUntilReady(long millis) throws InterruptedException {
		IntegratedServer waitingFor = server;
		if (!Flags.SERVER_WAIT || waitingFor == null) {
			Thread.sleep(millis);
			return;
		}
		long end = System.nanoTime() + millis * 1_000_000L;
		while (!waitingFor.isLoading() && System.nanoTime() < end) {
			Thread.sleep(5L);
		}
	}
}
