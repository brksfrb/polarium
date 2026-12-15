package com.arcticlauncher.polarium.legacy;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.world.level.LevelGeneratorType;
import net.minecraft.world.level.LevelInfo;
import org.lwjgl.opengl.Display;

/**
 * Deterministic headless benchmark for 1.8.9 (-Dpolarium.bench=terrain|fly|base):
 * fixed seed world, warm-up, measured window with frame-time percentiles (avg,
 * p50, p95, p99, 1% low, 0.1% low, worst, spikes>16.7ms), GC stats, and phase
 * breakdown. Results go to stdout and polarium-bench.txt.
 */
public final class LegacyBench {
	private static final String MODE = System.getProperty("polarium.bench", "");
	private static final long SEED = 20261026L;
	private static final int WARMUP_FRAMES = Integer.getInteger("polarium.bench.warmup", 900);
	private static final int MEASURED_FRAMES = Integer.getInteger("polarium.bench.frames", 3000);
	private static final boolean FREEZE = Boolean.getBoolean("polarium.bench.freeze");
	private static final boolean HAND = Boolean.getBoolean("polarium.bench.hand");
	private static final boolean USE_VBO = Boolean.getBoolean("polarium.bench.vbo");
	private static final String SHOT = System.getProperty("polarium.bench.shot", "");
	private static final float YAW_STEP = 0.6f;
	private static final int RENDER_DISTANCE = Integer.getInteger("polarium.bench.distance", 11);

	private static final long SETTLE_NANOS = 25_000_000_000L;

	private static long teleported;
	private static int phase;
	private static int frame;
	private static long last;
	private static double x;
	private static double y;
	private static double z;
	private static long[] times;
	private static int collected;
	private static long gcCountStart;
	private static long gcTimeStart;
	private static boolean vsyncDisabled;
	private static int flyStep;

	private LegacyBench() {
	}

	public static boolean enabled() {
		return !MODE.isEmpty();
	}

	private static long[] gcSnapshot() {
		long c = 0, t = 0;
		for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
			long bc = b.getCollectionCount();
			long bt = b.getCollectionTime();
			if (bc > 0) c += bc;
			if (bt > 0) t += bt;
		}
		return new long[]{c, t};
	}

	private static void runCmd(MinecraftClient client, String cmd) {
		net.minecraft.server.integrated.IntegratedServer srv = client.getServer();
		if (srv != null) {
			srv.getCommandManager().execute(srv, cmd.startsWith("/") ? cmd.substring(1) : cmd);
		}
	}

	private static void buildBase(MinecraftClient client) {
		net.minecraft.server.integrated.IntegratedServer srv = client.getServer();
		if (srv == null) return;
		srv.submit(() -> {
			runCmd(client, "/gamerule doDaylightCycle false");
			runCmd(client, "/time set 6000");
			runCmd(client, "/weather clear 100000");
			runCmd(client, "/fill -12 108 -16 12 108 16 minecraft:stonebrick");
			runCmd(client, "/fill -12 109 -16 12 117 16 minecraft:air");
			runCmd(client, "/fill -12 109 16 12 114 16 minecraft:glass");
			runCmd(client, "/fill -12 109 -12 -12 113 16 minecraft:planks");
			runCmd(client, "/fill 12 109 -12 12 113 16 minecraft:planks");
			runCmd(client, "/fill -1 108 -8 1 108 14 minecraft:water");
			int[] xs = {-10, -5, 5, 10};
			for (int ai = 0; ai < xs.length; ai++) {
				int bx = xs[ai];
				int meta = bx < 0 ? 5 : 4;
				int sx = bx < 0 ? bx + 1 : bx - 1;
				for (int row = 0; row < 5; row++) {
					int bz = -8 + row * 5;
					for (int tier = 0; tier < 2; tier++) {
						int by = 109 + tier * 2;
						runCmd(client, "/setblock " + bx + " " + by + " " + bz + " minecraft:chest " + meta);
						runCmd(client, "/setblock " + bx + " " + by + " " + (bz + 1) + " minecraft:chest " + meta);
						runCmd(client, "/setblock " + sx + " " + by + " " + bz + " minecraft:wall_sign " + meta
								+ " replace {Text1:\"\\\"Vault " + (ai + 1) + "\\\"\",Text2:\"\\\"Row " + (row + 1)
								+ "\\\"\",Text3:\"\\\"Tier " + (tier + 1) + "\\\"\",Text4:\"\\\"1728 items\\\"\"}");
					}
				}
			}
			for (int i = 0; i < 12; i++) {
				int bz = -8 + i * 2;
				runCmd(client, "/setblock -11 114 " + bz + " minecraft:standing_banner 4 replace {Base:" + (i % 16) + "}");
				runCmd(client, "/setblock 11 114 " + bz + " minecraft:standing_banner 12 replace {Base:" + ((i + 5) % 16) + "}");
			}
			for (int i = 0; i < 8; i++) {
				int bz = -6 + i * 3;
				runCmd(client, "/setblock -3 109 " + bz + " minecraft:torch 5");
				runCmd(client, "/setblock 3 109 " + bz + " minecraft:torch 5");
			}
			// 64 armor stands + 32 villagers to stress 1.8.9 entity & tile-entity rendering together
			for (int i = 0; i < 8; i++) {
				for (int j = 0; j < 4; j++) {
					int ez = -6 + i * 3;
					runCmd(client, "/summon ArmorStand " + (-7 - j * 0.8) + " 109 " + ez + " {NoGravity:1b,ShowArms:1b}");
					runCmd(client, "/summon ArmorStand " + (7 + j * 0.8) + " 109 " + ez + " {NoGravity:1b,ShowArms:1b}");
				}
				runCmd(client, "/summon Villager -2.5 109 " + (-6 + i * 3) + " {NoAI:1b}");
				runCmd(client, "/summon Villager 2.5 109 " + (-6 + i * 3) + " {NoAI:1b}");
				runCmd(client, "/summon Zombie -4 109 " + (-6 + i * 3) + " {NoAI:1b}");
				runCmd(client, "/summon Skeleton 4 109 " + (-6 + i * 3) + " {NoAI:1b}");
			}
			runCmd(client, "/tp @p 0 111 -14");
		});
	}

	/** Called at the top of every pass of the game loop. */
	public static void frame(MinecraftClient client) {
		long now = System.nanoTime();
		if (!vsyncDisabled) {
			vsyncDisabled = true;
			try {
				Display.setVSyncEnabled(false);
			} catch (Throwable ignored) {
			}
		}
		if (phase == 0) {
			if (client.world == null && client.currentScreen instanceof TitleScreen && ++frame > 40) {
				client.options.vsync = false;
				client.options.maxFramerate = 260;
				client.options.pauseOnLostFocus = false;
				client.options.vbo = USE_VBO;
				String worldName = "polarium-bench-" + MODE + "-" + System.currentTimeMillis();
				LevelInfo info = new LevelInfo(SEED, LevelInfo.GameMode.CREATIVE, false, false, LevelGeneratorType.DEFAULT);
				client.startIntegratedServer(worldName, worldName, info.enableCommands());
				phase = 1;
				frame = 0;
			}
			return;
		}
		if (client.world == null || client.player == null) {
			return;
		}
		if (client.currentScreen != null) {
			client.setScreen(null);
		}
		client.options.viewDistance = RENDER_DISTANCE;
		client.options.vsync = false;
		client.options.maxFramerate = 260;
		client.options.vbo = USE_VBO;
		client.options.hudHidden = !HAND;
		client.options.pauseOnLostFocus = false;
		client.player.abilities.allowFlying = true;
		client.player.abilities.flying = true;
		if (phase == 1) {
			frame++;
			if (frame == 30) {
				net.minecraft.server.integrated.IntegratedServer srv = client.getServer();
				if (srv != null) {
					srv.submit(() -> {
						runCmd(client, "gamerule doDaylightCycle false");
						runCmd(client, "time set 6000");
						runCmd(client, "weather clear 100000");
						runCmd(client, "base".equals(MODE) ? "tp @p 0 111 -14" : ("fly".equals(MODE) ? "tp @p 0 105 0" : "tp @p 0 110 0"));
					});
				}
				teleported = now;
			}
			if ("base".equals(MODE) && frame == 150) {
				buildBase(client);
			}
			double targetY = "fly".equals(MODE) ? 100 : 105;
			if (frame < 160 || now - teleported < SETTLE_NANOS || client.player.y < targetY) {
				return;
			}
			x = client.player.x;
			y = client.player.y;
			z = client.player.z;
			phase = 2;
			frame = 0;
		}

		float yaw;
		float pitch;
		if ("base".equals(MODE)) {
			yaw = 0f;
			pitch = 14f;
		} else if ("fly".equals(MODE)) {
			yaw = 0f;
			pitch = 18f;
			if (phase == 3) {
				double dtSec = last > 0 ? Math.min(0.1, (now - last) / 1e9) : 0.0;
				z += 14.0 * dtSec;
				flyStep++;
				if ((flyStep & 31) == 0) {
					final int bx = (int) Math.floor(x);
					final int by = (int) Math.floor(y) - 4;
					final int bz = (int) Math.floor(z) + 12;
					final String blk = ((flyStep >> 4) & 1) == 0 ? "minecraft:stone" : "minecraft:air";
					net.minecraft.server.integrated.IntegratedServer srv = client.getServer();
					if (srv != null) {
						srv.submit(() -> runCmd(client, "/fill " + (bx - 2) + " " + by + " " + bz + " " + (bx + 2) + " " + (by + 2) + " " + (bz + 2) + " " + blk));
					}
				}
			}
		} else {
			yaw = frame * YAW_STEP;
			pitch = 25f;
			boolean still = (!SHOT.isEmpty() && phase == 2 && frame >= WARMUP_FRAMES - 60) || (FREEZE && phase >= 2);
			if (still) {
				yaw = 123f;
			}
		}

		client.player.updatePositionAndAngles(x, y, z, yaw, pitch);
		if ("base".equals(MODE) || (!SHOT.isEmpty() && phase == 2 && frame >= WARMUP_FRAMES - 60) || (FREEZE && phase >= 2)) {
			client.player.prevYaw = yaw;
			client.player.prevPitch = pitch;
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
			if (frame >= WARMUP_FRAMES) {
				phase = 3;
				if (!SHOT.isEmpty()) {
					net.minecraft.client.util.ScreenshotUtils.saveScreenshot(client.runDirectory, SHOT + ".png", client.width, client.height, client.getFramebuffer());
					now = System.nanoTime();
				}
				times = new long[MEASURED_FRAMES];
				long[] gc0 = gcSnapshot();
				gcCountStart = gc0[0];
				gcTimeStart = gc0[1];
				Phases.startCounting();
				System.out.println("[Polarium] bench measuring mode=" + MODE + " vbo=" + USE_VBO);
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
		long[] gc1 = gcSnapshot();
		long gcCount = gc1[0] - gcCountStart;
		long gcMs = gc1[1] - gcTimeStart;
		long[] sorted = times.clone();
		Arrays.sort(sorted);
		long total = 0;
		int spikes16 = 0, spikes33 = 0;
		for (long t : times) {
			total += t;
			if (t >= 16_666_667L) spikes16++;
			if (t >= 33_333_333L) spikes33++;
		}
		int n = sorted.length;
		double avgMs = total / 1e6 / n;
		double p50Ms = sorted[n / 2] / 1e6;
		double p95Ms = sorted[(int) (n * 0.95)] / 1e6;
		double p99Ms = sorted[(int) (n * 0.99)] / 1e6;
		double worstMs = sorted[n - 1] / 1e6;
		int low1N = Math.max(1, n / 100);
		long low1Sum = 0;
		for (int i = n - low1N; i < n; i++) low1Sum += sorted[i];
		double low1Fps = 1e9 / ((double) low1Sum / low1N);
		int low01N = Math.max(1, n / 1000);
		long low01Sum = 0;
		for (int i = n - low01N; i < n; i++) low01Sum += sorted[i];
		double low01Fps = 1e9 / ((double) low01Sum / low01N);
		String scene = client.worldRenderer.getChunksDebugString() + " / " + client.worldRenderer.getEntitiesDebugString();
		String line = String.format(
				"mode=%s vbo=%s scene=[%s] flags=%s frames=%d avg=%.3fms (%.1f FPS) p50=%.3fms p95=%.3fms p99=%.3fms low1=%.1f low01=%.1f worst=%.3fms spikes16=%d spikes33=%d gc=%d/%dms | ms/frame: %s",
				MODE, USE_VBO, scene, Flags.describe(), n, avgMs, 1000 / avgMs, p50Ms, p95Ms, p99Ms,
				low1Fps, low01Fps, worstMs, spikes16, spikes33, gcCount, gcMs, Phases.report(n));
		System.out.println("[Polarium] bench " + line);
		try (PrintWriter out = new PrintWriter(new File(client.runDirectory, "polarium-bench.txt"), "UTF-8")) {
			out.println(line);
		} catch (IOException e) {
			e.printStackTrace();
		}
		client.scheduleStop();
	}
}
