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
	private static final java.util.List<net.minecraft.entity.player.OtherClientPlayerEntity> pvpPlayers = new java.util.ArrayList<net.minecraft.entity.player.OtherClientPlayerEntity>();
	private static boolean pvpSpawned;
	private static boolean pvpBuilt;
	private static long lastPvpTickNanos;
	private static int pvpTickCount;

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


	private static net.minecraft.item.ItemStack ench189(net.minecraft.item.Item item, net.minecraft.enchantment.Enchantment ench) {
		net.minecraft.item.ItemStack st = new net.minecraft.item.ItemStack(item);
		if (ench != null) {
			st.addEnchantment(ench, 4);
		}
		return st;
	}

	private static void buildPvp(MinecraftClient client) {
		net.minecraft.server.integrated.IntegratedServer srv = client.getServer();
		if (srv == null) return;
		srv.submit(() -> {
			runCmd(client, "/gamerule doDaylightCycle false");
			runCmd(client, "/time set 6000");
			runCmd(client, "/weather clear 100000");
			runCmd(client, "/fill -16 108 -18 16 108 16 minecraft:stonebrick");
			runCmd(client, "/fill -9 108 -9 9 108 9 minecraft:obsidian");
			runCmd(client, "/fill -16 109 -18 16 120 16 minecraft:air");
			runCmd(client, "/fill -16 109 16 16 112 16 minecraft:stonebrick");
			runCmd(client, "/fill -16 109 -18 -16 112 16 minecraft:stonebrick");
			runCmd(client, "/fill 16 109 -18 16 112 16 minecraft:stonebrick");
			// 15-line animated PvP sidebar scoreboard + belowName HP + teams
			runCmd(client, "/scoreboard objectives add pvp_sb dummy BEDWARS_PVP");
			runCmd(client, "/scoreboard objectives setdisplay sidebar pvp_sb");
			String[] lines = {
				"polarium.gg", "Mode:_Ranked", "Map:_Arena", "Players:_64/64",
				"Kills:_14", "Deaths:_2", "Streak:_9", "Combo:_4_Hits",
				"Red:_ALIVE", "Blue:_ALIVE", "Green:_ALIVE", "Yellow:_ALIVE",
				"Event:_SuddenDeath", "Time:_04:20", "TPS:_20.0"
			};
			for (int i = 0; i < lines.length; i++) {
				runCmd(client, "/scoreboard players set " + lines[i] + " pvp_sb " + (lines.length - i));
			}
			runCmd(client, "/scoreboard objectives add pvp_hp dummy HP");
			runCmd(client, "/scoreboard objectives setdisplay belowName pvp_hp");
			runCmd(client, "/scoreboard teams add pvp_red");
			runCmd(client, "/scoreboard teams option pvp_red color red");
			runCmd(client, "/scoreboard teams add pvp_blue");
			runCmd(client, "/scoreboard teams option pvp_blue color aqua");
			for (int i = 0; i < 64; i++) {
				String fn = "Fighter" + i;
				runCmd(client, "/scoreboard teams join " + ((i & 1) == 0 ? "pvp_red " : "pvp_blue ") + fn);
				runCmd(client, "/scoreboard players set " + fn + " pvp_hp " + (12 + (i % 9)));
			}
			// 16 floating hologram armor stands (typical Hypixel / Bedwars / Practice server headers)
			for (int i = 0; i < 16; i++) {
				double hx = -10.5 + (i % 4) * 7.0;
				double hz = -6.0 + (i / 4) * 6.0;
				runCmd(client, "/summon ArmorStand " + hx + " 112.5 " + hz
						+ " {Invisible:1b,NoGravity:1b,CustomNameVisible:1b,CustomName:\"Arena Zone " + (i + 1) + " - 20 HP\"}");
			}
			runCmd(client, "/tp @p 0 114 -16");
		});
	}

	private static void spawnPvpClientEntities(MinecraftClient client) {
		if (client.world == null) return;
		pvpPlayers.clear();
		// Give local player enchanted diamond sword in hotbar
		client.player.inventory.setInvStack(0, ench189(net.minecraft.item.Items.DIAMOND_SWORD, net.minecraft.enchantment.Enchantment.SHARPNESS));
		client.player.inventory.setInvStack(1, new net.minecraft.item.ItemStack(net.minecraft.item.Items.ENDER_PEARL, 16));
		client.player.inventory.setInvStack(2, new net.minecraft.item.ItemStack(net.minecraft.item.Items.GOLDEN_APPLE, 32));
		int cols = 8;
		for (int i = 0; i < 64; i++) {
			java.util.UUID id = java.util.UUID.nameUUIDFromBytes(("polarium-189-pvp-" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8));
			net.minecraft.entity.player.OtherClientPlayerEntity p = new net.minecraft.entity.player.OtherClientPlayerEntity(
					client.world, new com.mojang.authlib.GameProfile(id, "Fighter" + i));
			double px = ((i % cols) - (cols - 1) * 0.5) * 2.8;
			double pz = -8.0 + (i / cols) * 2.8;
			float pyaw = ((i & 1) == 0) ? 90f : -90f;
			p.updatePositionAndAngles(px, 109.0, pz, pyaw, 0f);
			boolean diamond = (i % 3 != 0);
			p.inventory.armor[3] = ench189(diamond ? net.minecraft.item.Items.DIAMOND_HELMET : net.minecraft.item.Items.IRON_HELMET, net.minecraft.enchantment.Enchantment.PROTECTION);
			p.inventory.armor[2] = ench189(diamond ? net.minecraft.item.Items.DIAMOND_CHESTPLATE : net.minecraft.item.Items.IRON_CHESTPLATE, net.minecraft.enchantment.Enchantment.PROTECTION);
			p.inventory.armor[1] = ench189(diamond ? net.minecraft.item.Items.DIAMOND_LEGGINGS : net.minecraft.item.Items.IRON_LEGGINGS, net.minecraft.enchantment.Enchantment.PROTECTION);
			p.inventory.armor[0] = ench189(diamond ? net.minecraft.item.Items.DIAMOND_BOOTS : net.minecraft.item.Items.IRON_BOOTS, net.minecraft.enchantment.Enchantment.PROTECTION);
			p.inventory.main[0] = ench189((i % 4 == 0) ? net.minecraft.item.Items.BOW : net.minecraft.item.Items.DIAMOND_SWORD, net.minecraft.enchantment.Enchantment.SHARPNESS);
			p.inventory.selectedSlot = 0;
			client.world.addEntity(4_000_000 + i, p);
			pvpPlayers.add(p);
		}
		// 80 dropped loot items (half enchanted)
		net.minecraft.item.Item[] loot = {
			net.minecraft.item.Items.DIAMOND_SWORD, net.minecraft.item.Items.GOLDEN_APPLE,
			net.minecraft.item.Items.ENDER_PEARL, net.minecraft.item.Items.DIAMOND_CHESTPLATE,
			net.minecraft.item.Items.DIAMOND_HELMET, net.minecraft.item.Items.BOW,
			net.minecraft.item.Items.ARROW, net.minecraft.item.Items.POTION
		};
		for (int i = 0; i < 80; i++) {
			double ix = -11.5 + (i % 10) * 2.5 + ((i & 1) * 0.3);
			double iz = -9.5 + (i / 10) * 2.7;
			net.minecraft.item.ItemStack st = ench189(loot[i % loot.length], (i & 1) == 0 ? net.minecraft.enchantment.Enchantment.SHARPNESS : null);
			net.minecraft.entity.ItemEntity drop = new net.minecraft.entity.ItemEntity(client.world, ix, 109.4, iz, st);
			drop.velocityX = 0;
			drop.velocityY = 0;
			drop.velocityZ = 0;
			client.world.addEntity(4_100_000 + i, drop);
		}
		// 24 arrows in arena
		for (int i = 0; i < 24; i++) {
			double ax = -11.0 + (i % 6) * 4.4;
			double az = -7.0 + (i / 6) * 4.8;
			net.minecraft.entity.projectile.AbstractArrowEntity arr = new net.minecraft.entity.projectile.AbstractArrowEntity(client.world, ax, 109.2, az);
			client.world.addEntity(4_200_000 + i, arr);
		}
	}

	private static void tickPvp(MinecraftClient client, int t) {
		if (client.world == null) return;
		int cols = 8;
		for (int i = 0; i < pvpPlayers.size(); i++) {
			net.minecraft.entity.player.OtherClientPlayerEntity p = pvpPlayers.get(i);
			double bx = ((i % cols) - (cols - 1) * 0.5) * 2.8;
			double bz = -8.0 + (i / cols) * 2.8;
			double a = t * 0.16 + i * 0.7;
			double nx = bx + Math.cos(a) * 0.6;
			double nz = bz + Math.sin(a) * 0.6;
			double ny = 109.0 + Math.max(0.0, Math.sin(t * 0.25 + i)) * 0.65;
			float pyaw = (float) Math.toDegrees(Math.atan2(-Math.cos(a), Math.sin(a)));
			p.updateTrackedPositionAndAngles(nx, ny, nz, pyaw, 0f, 3, false);
			p.headYaw = pyaw;
			p.setSprinting(true);
			if ((t + i) % 8 == 0) {
				p.swingHand();
			}
			if ((t + i) % 20 == 0) {
				p.hurtTime = 8;
			}
			// Spawn combat particles every tick (~1000-1400 live)
			if (((t + i) & 1) == 0) {
				double ox = ((i * 17 + t * 13) % 11 - 5) * 0.08;
				double oz = ((i * 23 + t * 7) % 11 - 5) * 0.08;
				switch ((t + i) % 6) {
					case 0: client.world.addParticle(net.minecraft.client.particle.ParticleType.CRIT, nx, ny + 1.2, nz, ox, 0.22, oz); break;
					case 1: client.world.addParticle(net.minecraft.client.particle.ParticleType.CRIT_MAGIC, nx, ny + 1.2, nz, ox, 0.2, oz); break;
					case 2: client.world.addParticle(net.minecraft.client.particle.ParticleType.MOB_SPELL, nx, ny + 1.0, nz, 0.9, 0.2, 0.2); break;
					case 3: client.world.addParticle(net.minecraft.client.particle.ParticleType.FIRE, nx, ny + 1.1, nz, ox * 0.4, 0.06, oz * 0.4); break;
					case 4: client.world.addParticle(net.minecraft.client.particle.ParticleType.SMOKE, nx, ny + 1.3, nz, ox * 0.3, 0.07, oz * 0.3); break;
					default: client.world.addParticle(net.minecraft.client.particle.ParticleType.EXPLOSION, nx, ny + 1.1, nz, ox * 0.3, 0.05, oz * 0.3); break;
				}
			}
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
		client.options.hudHidden = !HAND && !"pvp".equals(MODE);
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
						runCmd(client, "pvp".equals(MODE) ? "tp @p 0 114 -16" : ("base".equals(MODE) ? "tp @p 0 111 -14" : ("fly".equals(MODE) ? "tp @p 0 105 0" : "tp @p 0 110 0")));
					});
				}
				teleported = now;
			}
			if ("base".equals(MODE) && !pvpBuilt && teleported > 0 && now - teleported >= 4_000_000_000L) {
				pvpBuilt = true;
				buildBase(client);
			} else if ("pvp".equals(MODE) && !pvpBuilt && teleported > 0 && now - teleported >= 4_000_000_000L) {
				pvpBuilt = true;
				buildPvp(client);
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
		if ("pvp".equals(MODE)) {
			if (!pvpSpawned) {
				pvpSpawned = true;
				spawnPvpClientEntities(client);
			}
			if (now - lastPvpTickNanos >= 50_000_000L) {
				lastPvpTickNanos = now;
				tickPvp(client, pvpTickCount++);
			}
			boolean shotFreeze = !SHOT.isEmpty() && phase == 2 && frame >= WARMUP_FRAMES - 40;
			yaw = shotFreeze ? 0f : (float) (Math.sin(frame * 0.004) * 20.0);
			pitch = 20f;
		} else if ("base".equals(MODE)) {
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
		if ("base".equals(MODE) || "pvp".equals(MODE) || (!SHOT.isEmpty() && phase == 2 && frame >= WARMUP_FRAMES - 60) || (FREEZE && phase >= 2)) {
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
