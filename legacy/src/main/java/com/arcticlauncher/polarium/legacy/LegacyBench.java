package com.arcticlauncher.polarium.legacy;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Arrays;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.world.level.LevelGeneratorType;
import net.minecraft.world.level.LevelInfo;

/**
 * Same scene every run (-Dpolarium.bench=terrain): a fixed seed world, the player hovering at a fixed
 * spot and turning a fixed step each frame, so the terrain walk runs every frame like it does when you
 * play. Warm-up, then a measured stretch; the result goes to polarium-bench.txt in the game folder and
 * the game closes.
 */
public final class LegacyBench {
	private static final String MODE = System.getProperty("polarium.bench", "");
	private static final long SEED = 20261026L;
	private static final int WARMUP_FRAMES = Integer.getInteger("polarium.bench.warmup", 900);
	private static final int MEASURED_FRAMES = Integer.getInteger("polarium.bench.frames", 3000);
	/** Holds the view still through the measured frames too: what a frame costs when nothing moves. */
	private static final boolean FREEZE = Boolean.getBoolean("polarium.bench.freeze");
	private static final boolean HAND = Boolean.getBoolean("polarium.bench.hand");
	private static final String SHOT = System.getProperty("polarium.bench.shot", "");
	private static final float YAW_STEP = 0.6f;
	private static final int RENDER_DISTANCE = Integer.getInteger("polarium.bench.distance", 11);

	private static final long SETTLE_NANOS = 30_000_000_000L;

	private static long teleported;
	private static int phase;
	private static int frame;
	private static long last;
	private static double x;
	private static double y;
	private static double z;
	private static long[] times;
	private static int collected;

	private LegacyBench() {
	}

	public static boolean enabled() {
		return !MODE.isEmpty();
	}

	/** Called at the top of every pass of the game loop. */
	public static void frame(MinecraftClient client) {
		long now = System.nanoTime();
		if (phase == 0) {
			if (client.world == null && client.currentScreen instanceof TitleScreen && ++frame > 120) {
				//#if MC >= 1.12
				LevelInfo info = new LevelInfo(SEED, net.minecraft.world.GameMode.CREATIVE, false, false, LevelGeneratorType.DEFAULT);
				//#else
				LevelInfo info = new LevelInfo(SEED, LevelInfo.GameMode.CREATIVE, false, false, LevelGeneratorType.DEFAULT);
				//#endif
				client.startIntegratedServer("polarium-bench", "polarium-bench", info.enableCommands());
				phase = 1;
				frame = 0;
			}
			return;
		}
		if (client.world == null || client.player == null) {
			return;
		}
		client.options.viewDistance = RENDER_DISTANCE;
		client.options.vsync = false;
		client.options.maxFramerate = 260;
		client.options.hudHidden = !HAND;
		client.options.pauseOnLostFocus = false;
		client.player.abilities.allowFlying = true;
		client.player.abilities.flying = true;
		if (phase == 1) {
			// the spawn point differs run to run, so the server moves the player to one fixed spot
			frame++;
			if (frame == 300) {
				client.player.sendChatMessage("/tp @p 0 110 0");
				teleported = now;
			}
			// the chunks around the new spot need a while to be generated, sent and built
			if (frame < 300 || now - teleported < SETTLE_NANOS || client.player.y < 100) {
				return;
			}
			x = client.player.x;
			y = client.player.y;
			z = client.player.z;
			phase = 2;
			frame = 0;
		}
		float yaw = frame * YAW_STEP;
		boolean still = (!SHOT.isEmpty() && phase == 2 && frame >= WARMUP_FRAMES - 60) || (FREEZE && phase >= 2);
		if (still) {
			// a fixed view, with the previous-frame values equal so nothing is interpolated
			yaw = 123f;
		}
		client.player.updatePositionAndAngles(x, y, z, yaw, 25f);
		if (still) {
			client.player.prevYaw = yaw;
			client.player.prevPitch = 25f;
			client.player.prevX = x;
			client.player.prevY = y;
			client.player.prevZ = z;
			client.player.prevTickX = x;
			client.player.prevTickY = y;
			client.player.prevTickZ = z;
		}
		client.player.velocityX = 0;
		client.player.velocityY = 0;
		client.player.velocityZ = 0;
		frame++;
		if (phase == 2) {
			if (HAND && !SHOT.isEmpty() && frame == 1) {
				client.player.inventory.setInvStack(client.player.inventory.selectedSlot, new net.minecraft.item.ItemStack(net.minecraft.item.Items.DIAMOND_SWORD));
			}
			if (HAND && !SHOT.isEmpty() && frame >= WARMUP_FRAMES - 4 && frame < WARMUP_FRAMES) {
				// consecutive frames of a frozen view: the hand must come out the same each time
				//#if MC >= 1.12
				net.minecraft.client.util.ScreenshotUtils.method_12154(client.runDirectory, SHOT + "-" + (frame - (WARMUP_FRAMES - 4)) + ".png", client.width, client.height, client.getFramebuffer());
				//#else
				net.minecraft.client.util.ScreenshotUtils.saveScreenshot(client.runDirectory, SHOT + "-" + (frame - (WARMUP_FRAMES - 4)) + ".png", client.width, client.height, client.getFramebuffer());
				//#endif
			}
			if (frame >= WARMUP_FRAMES) {
				phase = 3;
				if (!SHOT.isEmpty()) {
					//#if MC >= 1.12
					net.minecraft.client.util.ScreenshotUtils.method_12154(client.runDirectory, SHOT + ".png", client.width, client.height, client.getFramebuffer());
					//#else
					net.minecraft.client.util.ScreenshotUtils.saveScreenshot(client.runDirectory, SHOT + ".png", client.width, client.height, client.getFramebuffer());
					//#endif
				}
				times = new long[MEASURED_FRAMES];
				Phases.startCounting();
				System.out.println("[Polarium] bench measuring");
			}
		} else if (phase == 3) {
			times[collected++] = now - last;
			if (collected == MEASURED_FRAMES) {
				finish(client);
			}
		}
		last = now;
	}

	private static void finish(MinecraftClient client) {
		phase = 4;
		long[] sorted = times.clone();
		Arrays.sort(sorted);
		long total = 0;
		for (long t : times) {
			total += t;
		}
		double avgMs = total / 1e6 / times.length;
		double p99Ms = sorted[(int) (sorted.length * 0.99)] / 1e6;
		double worstMs = sorted[sorted.length - 1] / 1e6;
		String scene = client.worldRenderer.getChunksDebugString() + " / " + client.worldRenderer.getEntitiesDebugString();
		String line = String.format("scene=[%s] flags=%s frames=%d avg=%.2fms (%.1f FPS) p99=%.2fms (%.1f FPS) worst=%.2fms | ms/frame: %s",
				scene, Flags.describe(), times.length, avgMs, 1000 / avgMs, p99Ms, 1000 / p99Ms, worstMs, Phases.report(times.length));
		System.out.println("[Polarium] bench " + line);
		try (PrintWriter out = new PrintWriter(new File(client.runDirectory, "polarium-bench.txt"), "UTF-8")) {
			out.println(line);
		} catch (IOException e) {
			e.printStackTrace();
		}
		client.scheduleStop();
	}
}
