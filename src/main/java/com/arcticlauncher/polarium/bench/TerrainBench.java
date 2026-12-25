package com.arcticlauncher.polarium.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development benchmark for everyday frame rates, only with
 * {@code -Dpolarium.bench=terrain}: a normal world from a fixed seed, seen
 * with the HUD on, then quits. Modes via {@code -Dpolarium.bench.mode}:
 * <ul>
 *   <li>{@code spin} (default): stationary above the hills turning a full circle.</li>
 *   <li>{@code fly}: flying steadily across chunks while toggling blocks to stress chunk streaming, meshing, lighting, and uploads.</li>
 *   <li>{@code base}: realistic SMP storage hall &amp; base with chests, signs, banners, shulker boxes, beds, item frames, and campfire/torch particles.</li>
 * </ul>
 * Tunables: {@code -Dpolarium.bench.seconds} (measured, default 20),
 * {@code -Dpolarium.bench.rd} (render distance, default 12),
 * {@code -Dpolarium.bench.warmup} (seconds for chunks to load, default 40).
 */
public final class TerrainBench implements ClientModInitializer {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium bench");
	private static final int SECONDS = Integer.getInteger("polarium.bench.seconds", 20);
	private static final int RENDER_DISTANCE = Integer.getInteger("polarium.bench.rd", 12);
	private static final int WARMUP = Integer.getInteger("polarium.bench.warmup", 40);
	private static final String MODE = System.getProperty("polarium.bench.mode", "spin");
	private static final long SEED = 20261004L;
	private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "polarium-terrain-bench");
		t.setDaemon(true);
		return t;
	});
	private static volatile ScheduledFuture<?> flyTask;
	private static volatile ScheduledFuture<?> pvpTask;
	private static final List<net.minecraft.client.player.RemotePlayer> PVP_PLAYERS = new ArrayList<>();
	private static final int PVP_COUNT = Integer.getInteger("polarium.bench.pvpPlayers", 80);

	@Override
	public void onInitializeClient() {
		if (Boolean.getBoolean("polarium.logFps")) {
			// Any run (Polarium on or off): the frame rate once a second, for comparing in the log.
			TIMER.scheduleAtFixedRate(() -> run(() -> LOG.info("fps {}", Minecraft.getInstance().getFps())), 1, 1, TimeUnit.SECONDS);
		}
		if (!"terrain".equals(System.getProperty("polarium.bench"))) {
			return;
		}
		LOG.info("terrain bench: mode={} render distance {}, {}s measured", MODE, RENDER_DISTANCE, SECONDS);
		TIMER.scheduleAtFixedRate(() -> run(() -> {
			if (screen(Minecraft.getInstance()) instanceof PauseScreen) {
				closeScreen(Minecraft.getInstance());
			}
		}), 1, 1, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(TerrainBench::createWorld), 12, TimeUnit.SECONDS);
	}

	private static void run(Runnable task) {
		Minecraft.getInstance().execute(task);
	}

	private static void createWorld() {
		Minecraft mc = Minecraft.getInstance();
		mc.options.framerateLimit().set(260);
		mc.options.enableVsync().set(false);
		mc.options.pauseOnLostFocus = false;
		mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
		mc.options.renderDistance().set(RENDER_DISTANCE);
		String name = "Polarium Bench Terrain " + System.currentTimeMillis();
		//#if MC >= 26.1
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE,
				new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
		//#else
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
				new net.minecraft.world.level.gamerules.GameRules(WorldDataConfiguration.DEFAULT.enabledFeatures()), WorldDataConfiguration.DEFAULT);
		//#endif
		mc.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(SEED, true, false),
				registries -> registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL).value().createWorldDimensions(),
				screen(mc));
		waitForWorld(0);
	}

	private static void waitForWorld(int attempt) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null && mc.player != null && screen(mc) instanceof PauseScreen) {
			closeScreen(mc);
		}
		if (mc.level != null && mc.player != null && screen(mc) == null) {
			LOG.info("terrain bench: in the world after {}s", attempt);
			TIMER.schedule(() -> run(TerrainBench::setUp), 3, TimeUnit.SECONDS);
		} else if (attempt < 180) {
			TIMER.schedule(() -> run(() -> waitForWorld(attempt + 1)), 1, TimeUnit.SECONDS);
		} else {
			LOG.error("terrain bench: FAILED, the world never loaded");
			mc.stop();
		}
	}

	private static void setUp() {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
		String player = mc.player.getGameProfile().name();
		server.execute(() -> {
			var src = server.createCommandSourceStack().withSuppressedOutput();
			var cmds = server.getCommands();
			for (String command : List.of("gamerule advance_time false", "gamerule advance_weather false", "time set noon", "weather clear")) {
				cmds.performPrefixedCommand(src, command);
			}
			if ("pvp".equals(MODE)) {
				cmds.performPrefixedCommand(src, "forceload add -32 -32 32 32");
				cmds.performPrefixedCommand(src, "tp " + player + " 0 128 -18 0 22");
			} else if ("base".equals(MODE)) {
				cmds.performPrefixedCommand(src, "forceload add -32 -32 32 32");
				cmds.performPrefixedCommand(src, "tp " + player + " 0 123 -16 0 14");
				buildBase(cmds, src);
				cmds.performPrefixedCommand(src, "forceload remove all");
			} else if ("fly".equals(MODE)) {
				cmds.performPrefixedCommand(src, "tp " + player + " 0 112 0 -45 18");
			} else {
				cmds.performPrefixedCommand(src, "tp " + player + " 0 120 0 0 15");
			}
			if (!"base".equals(MODE)) {
				var sp = server.getPlayerList().getPlayerByName(player);
				if (sp != null) {
					sp.getAbilities().mayfly = true;
					sp.getAbilities().flying = true;
					sp.onUpdateAbilities();
				}
			}
		});
		mc.player.getAbilities().flying = true;
		mc.player.onUpdateAbilities();
		LOG.info("terrain bench: mode={} warming up {}s", MODE, WARMUP);
		if ("pvp".equals(MODE)) {
			TIMER.schedule(() -> {
				server.execute(() -> {
					var src2 = server.createCommandSourceStack().withSuppressedOutput();
					var cmds2 = server.getCommands();
					buildPvpArena(cmds2, src2, player);
					cmds2.performPrefixedCommand(src2, "forceload remove all");
				});
				run(() -> spawnPvpScene(mc));
			}, 4, TimeUnit.SECONDS);
		}
		TIMER.schedule(() -> run(() -> {
			if ("fly".equals(MODE)) {
				startFlying(mc);
			}
			com.arcticlauncher.polarium.Timeline.beginBenchWindow();
			measure(new ArrayList<>(), SECONDS);
		}), WARMUP, TimeUnit.SECONDS);
	}


	/** Builds a deterministic PvP arena, 15-line sidebar scoreboard, below_name HP objective, teams, and bossbar. */
	private static void buildPvpArena(net.minecraft.commands.Commands cmds, net.minecraft.commands.CommandSourceStack src, String player) {
		cmds.performPrefixedCommand(src, "fill -18 120 -20 18 120 18 stone_bricks");
		cmds.performPrefixedCommand(src, "fill -10 120 -10 10 120 10 obsidian");
		cmds.performPrefixedCommand(src, "fill -18 121 -20 18 134 18 air");
		cmds.performPrefixedCommand(src, "fill -18 121 18 18 124 18 stone_bricks");
		cmds.performPrefixedCommand(src, "fill -18 121 -20 -18 124 18 stone_bricks");
		cmds.performPrefixedCommand(src, "fill 18 121 -20 18 124 18 stone_bricks");
		// 4 corner pillars with torches & obsidian trim
		for (int cx : new int[]{-14, 14}) {
			for (int cz : new int[]{-12, 14}) {
				cmds.performPrefixedCommand(src, "fill " + cx + " 121 " + cz + " " + cx + " 125 " + cz + " polished_blackstone_bricks");
				cmds.performPrefixedCommand(src, "setblock " + cx + " 126 " + cz + " lantern");
			}
		}
		// Give local player PvP hotbar
		cmds.performPrefixedCommand(src, "item replace entity " + player + " hotbar.0 with minecraft:diamond_sword[enchantment_glint_override=true]");
		cmds.performPrefixedCommand(src, "item replace entity " + player + " hotbar.1 with minecraft:ender_pearl 16");
		cmds.performPrefixedCommand(src, "item replace entity " + player + " hotbar.2 with minecraft:golden_apple 32");
		cmds.performPrefixedCommand(src, "item replace entity " + player + " hotbar.3 with minecraft:obsidian 64");
		// 15-line PvP sidebar scoreboard + below_name HP objective
		cmds.performPrefixedCommand(src, "scoreboard objectives add pvp_sb dummy \"BEDWARS PVP\"");
		cmds.performPrefixedCommand(src, "scoreboard objectives setdisplay sidebar pvp_sb");
		String[] lines = {
			"polarium.gg", "Mode_Ranked", "Map_Obsidian", "Players_80/80",
			"Kills_14", "Deaths_2", "Streak_9", "Combo_4_Hits",
			"RedBed_ALIVE", "BlueBed_ALIVE", "GreenBed_ALIVE", "YellowBed_ALIVE",
			"Event_SuddenDeath", "Time_04:20", "TPS_20.0"
		};
		for (int i = 0; i < lines.length; i++) {
			cmds.performPrefixedCommand(src, "scoreboard players set " + lines[i] + " pvp_sb " + (lines.length - i));
		}
		cmds.performPrefixedCommand(src, "scoreboard objectives add pvp_hp dummy \"HP\"");
		cmds.performPrefixedCommand(src, "scoreboard objectives setdisplay below_name pvp_hp");
		cmds.performPrefixedCommand(src, "team add pvp_red \"Red\"");
		cmds.performPrefixedCommand(src, "team modify pvp_red color red");
		cmds.performPrefixedCommand(src, "team modify pvp_red prefix \"[MVP+] \"");
		cmds.performPrefixedCommand(src, "team add pvp_blue \"Blue\"");
		cmds.performPrefixedCommand(src, "team modify pvp_blue color aqua");
		cmds.performPrefixedCommand(src, "team modify pvp_blue prefix \"[PRO] \"");
		for (int i = 0; i < PVP_COUNT; i++) {
			String fighter = "Fighter" + i;
			cmds.performPrefixedCommand(src, "team join " + ((i & 1) == 0 ? "pvp_red " : "pvp_blue ") + fighter);
			cmds.performPrefixedCommand(src, "scoreboard players set " + fighter + " pvp_hp " + (12 + (i % 9)));
		}
		// Live bossbar
		cmds.performPrefixedCommand(src, "bossbar add polarium:pvp \"SUDDEN DEATH - 80 FIGHTERS ALIVE\"");
		cmds.performPrefixedCommand(src, "bossbar set polarium:pvp color red");
		cmds.performPrefixedCommand(src, "bossbar set polarium:pvp value 75");
		cmds.performPrefixedCommand(src, "bossbar set polarium:pvp players @a");
		// 24 stuck arrows in the arena
		for (int i = 0; i < 24; i++) {
			double ax = -12.0 + (i % 6) * 4.8;
			double az = -8.0 + (i / 6) * 5.2;
			cmds.performPrefixedCommand(src, String.format(java.util.Locale.ROOT,
					"summon minecraft:arrow %.2f 121.2 %.2f {pickup:0b,inGround:1b}", ax, az));
		}
	}

	private static net.minecraft.world.item.ItemStack glintStack(net.minecraft.world.item.Item item, boolean glint) {
		net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(item);
		if (glint) {
			stack.set(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
		}
		return stack;
	}

	/** Spawns 80 armored & enchanted fighting RemotePlayers, 80 dropped loot items, and starts 20 Hz combat animations + particles. */
	private static void spawnPvpScene(Minecraft mc) {
		if (mc.level == null) {
			return;
		}
		PVP_PLAYERS.clear();
		// 80 armored & enchanted players in a 10x8 arena formation
		int cols = 10;
		for (int i = 0; i < PVP_COUNT; i++) {
			String name = "Fighter" + i;
			java.util.UUID id = java.util.UUID.nameUUIDFromBytes(("polarium-pvp-" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8));
			net.minecraft.world.entity.player.PlayerSkin def = net.minecraft.client.resources.DefaultPlayerSkin.get(id);
			CrowdBench.registerSkin(id, def);
			net.minecraft.client.player.RemotePlayer p = new net.minecraft.client.player.RemotePlayer(mc.level,
					new com.mojang.authlib.GameProfile(id, name));
			p.setId(4_000_000 + i);
			double px = ((i % cols) - (cols - 1) * 0.5) * 2.6;
			double pz = -8.0 + (i / cols) * 2.8;
			float yaw = ((i & 1) == 0) ? 90f : -90f;
			p.snapTo(px, 121.0, pz, yaw, 0f);
			boolean netherite = (i % 3 == 0);
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, glintStack(
					netherite ? net.minecraft.world.item.Items.NETHERITE_HELMET : net.minecraft.world.item.Items.DIAMOND_HELMET, true));
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, glintStack(
					netherite ? net.minecraft.world.item.Items.NETHERITE_CHESTPLATE : net.minecraft.world.item.Items.DIAMOND_CHESTPLATE, true));
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, glintStack(
					netherite ? net.minecraft.world.item.Items.NETHERITE_LEGGINGS : net.minecraft.world.item.Items.DIAMOND_LEGGINGS, true));
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, glintStack(
					netherite ? net.minecraft.world.item.Items.NETHERITE_BOOTS : net.minecraft.world.item.Items.DIAMOND_BOOTS, true));
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, glintStack(
					(i % 4 == 0) ? net.minecraft.world.item.Items.NETHERITE_AXE : net.minecraft.world.item.Items.DIAMOND_SWORD, true));
			net.minecraft.world.item.Item off = (i % 3 == 0) ? net.minecraft.world.item.Items.SHIELD
					: ((i % 3 == 1) ? net.minecraft.world.item.Items.TOTEM_OF_UNDYING : net.minecraft.world.item.Items.GOLDEN_APPLE);
			p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, glintStack(off, i % 3 == 2));
			mc.level.addEntity(p);
			PVP_PLAYERS.add(p);
		}
		// 80 dropped loot items (half enchanted) scattered across the arena floor
		net.minecraft.world.item.Item[] loot = {
			net.minecraft.world.item.Items.DIAMOND_SWORD, net.minecraft.world.item.Items.GOLDEN_APPLE,
			net.minecraft.world.item.Items.ENDER_PEARL, net.minecraft.world.item.Items.DIAMOND_CHESTPLATE,
			net.minecraft.world.item.Items.NETHERITE_HELMET, net.minecraft.world.item.Items.TOTEM_OF_UNDYING,
			net.minecraft.world.item.Items.ARROW, net.minecraft.world.item.Items.SPLASH_POTION
		};
		for (int i = 0; i < 80; i++) {
			double ix = -13.0 + (i % 10) * 2.9 + ((i & 1) * 0.4);
			double iz = -10.0 + (i / 10) * 2.8;
			net.minecraft.world.entity.item.ItemEntity drop = new net.minecraft.world.entity.item.ItemEntity(
					mc.level, ix, 121.3, iz, glintStack(loot[i % loot.length], (i & 1) == 0));
			drop.setId(4_100_000 + i);
			drop.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
			drop.setNoGravity(true);
			mc.level.addEntity(drop);
		}
		// 20 Hz combat loop: strafing, swinging, hurt flashes, ~1200 live particles, animated scoreboard + bossbar
		final int[] tick = {0};
		pvpTask = TIMER.scheduleAtFixedRate(() -> run(() -> tickPvp(mc, tick[0]++)), 50, 50, TimeUnit.MILLISECONDS);
		LOG.info("terrain bench: spawned PvP scene ({} enchanted players, 80 drops, 24 arrows, scoreboard+bossbar+particles)", PVP_COUNT);
	}

	private static void tickPvp(Minecraft mc, int t) {
		if (mc.level == null) {
			return;
		}
		int cols = 10;
		for (int i = 0; i < PVP_PLAYERS.size(); i++) {
			net.minecraft.client.player.RemotePlayer p = PVP_PLAYERS.get(i);
			if (p.isRemoved()) {
				continue;
			}
			double bx = ((i % cols) - (cols - 1) * 0.5) * 2.6;
			double bz = -8.0 + (i / cols) * 2.8;
			double a = t * 0.16 + i * 0.7;
			double nx = bx + Math.cos(a) * 0.65;
			double nz = bz + Math.sin(a) * 0.65;
			double ny = 121.0 + Math.max(0.0, Math.sin(t * 0.25 + i)) * 0.7;
			float yaw = (float) Math.toDegrees(Math.atan2(-Math.cos(a), Math.sin(a)));
			p.moveOrInterpolateTo(new net.minecraft.world.phys.Vec3(nx, ny, nz), yaw, 0f);
			p.setYHeadRot(yaw);
			p.setSprinting(true);
			if ((t + i) % 8 == 0) {
				//#if MC >= 26.3
				p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
				//#else
				p.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
				//#endif
			}
			if ((t + i) % 20 == 0) {
				p.hurtTime = 8;
			}
			// Spawn deterministic combat particles around every 2nd fighter each tick (~1000-1400 live)
			if (((t + i) & 1) == 0) {
				double ox = ((i * 17 + t * 13) % 11 - 5) * 0.08;
				double oz = ((i * 23 + t * 7) % 11 - 5) * 0.08;
				switch ((t + i) % 6) {
					case 0 -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.CRIT, nx, ny + 1.2, nz, ox, 0.22, oz);
					case 1 -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.ENCHANTED_HIT, nx, ny + 1.2, nz, ox, 0.2, oz);
					case 2 -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.POOF, nx, ny + 0.9, nz, ox * 0.5, 0.08, oz * 0.5);
					case 3 -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.FLAME, nx, ny + 1.1, nz, ox * 0.4, 0.06, oz * 0.4);
					case 4 -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.SMOKE, nx, ny + 1.3, nz, ox * 0.3, 0.07, oz * 0.3);
					default -> mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.SWEEP_ATTACK, nx, ny + 1.1, nz, 0.0, 0.0, 0.0);
				}
			}
		}
		// Animate sidebar scoreboard & bossbar every 250ms (5 ticks)
		if (t % 5 == 0) {
			net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
			if (server != null) {
				int step = t / 5;
				server.execute(() -> {
					var src = server.createCommandSourceStack().withSuppressedOutput();
					var cmds = server.getCommands();
					cmds.performPrefixedCommand(src, "scoreboard players set Combo_4_Hits pvp_sb " + (1 + (step % 15)));
					cmds.performPrefixedCommand(src, "bossbar set polarium:pvp value " + (20 + (step * 7) % 80));
				});
			}
		}
	}

	/** Builds a deterministic SMP storage hall / base at (-14..14, 120..128, -12..18). */
	private static void buildBase(net.minecraft.commands.Commands cmds, net.minecraft.commands.CommandSourceStack src) {
		// Platform floor, low walls, glass windows, water channel
		cmds.performPrefixedCommand(src, "fill -14 120 -18 14 120 18 stone_bricks");
		cmds.performPrefixedCommand(src, "fill -14 121 -18 14 129 18 air");
		cmds.performPrefixedCommand(src, "fill -14 121 18 14 126 18 glass");
		cmds.performPrefixedCommand(src, "fill -14 121 -12 -14 125 18 oak_planks");
		cmds.performPrefixedCommand(src, "fill 14 121 -12 14 125 18 oak_planks");
		cmds.performPrefixedCommand(src, "fill -1 120 -10 1 120 16 water");

		// 120 chests (60 double chests) in 4 aisles x 3 tiers + labeled wall signs on the front
		int[] xs = {-11, -5, 5, 11};
		String[] labels = {"Diamonds", "Iron Ingots", "Redstone", "Oak Logs", "Cobblestone", "Potions", "Enchanted", "Netherite"};
		int signIdx = 0;
		for (int aisle = 0; aisle < xs.length; aisle++) {
			int x = xs[aisle];
			boolean east = x < 0;
			String chestFacing = east ? "east" : "west";
			String signFacing = chestFacing;
			int sx = east ? x + 1 : x - 1;
			for (int row = 0; row < 5; row++) {
				int z0 = -8 + row * 5;
				int z1 = z0 + 1;
				for (int tier = 0; tier < 3; tier++) {
					int y = 121 + tier * 2;
					String t0 = east ? "right" : "left";
					String t1 = east ? "left" : "right";
					cmds.performPrefixedCommand(src, "setblock " + x + " " + y + " " + z0 + " chest[facing=" + chestFacing + ",type=" + t0 + "]");
					cmds.performPrefixedCommand(src, "setblock " + x + " " + y + " " + z1 + " chest[facing=" + chestFacing + ",type=" + t1 + "]");
					if (tier < 2) {
						String lbl = labels[(signIdx++) % labels.length];
						cmds.performPrefixedCommand(src,
								"setblock " + sx + " " + y + " " + z0 + " oak_wall_sign[facing=" + signFacing
										+ "]{front_text:{messages:['\"" + lbl + "\"','\"Row " + (row + 1) + " Tier " + (tier + 1)
										+ "\"','\"Stock: 1728\"','\"Vault " + (aisle + 1) + "\"']}}");
					}
				}
			}
		}

		// 32 banners along upper walls and aisles
		String[] bannerColors = {"red_banner", "blue_banner", "yellow_banner", "green_banner", "purple_banner", "cyan_banner", "orange_banner", "white_banner"};
		for (int i = 0; i < 16; i++) {
			int z = -10 + i * 2;
			cmds.performPrefixedCommand(src, "setblock -13 126 " + z + " " + bannerColors[i % bannerColors.length]);
			cmds.performPrefixedCommand(src, "setblock 13 126 " + z + " " + bannerColors[(i + 3) % bannerColors.length]);
		}

		// 32 shulker boxes stacked on central shelves
		String[] shulkers = {"red_shulker_box", "blue_shulker_box", "lime_shulker_box", "magenta_shulker_box", "cyan_shulker_box", "yellow_shulker_box"};
		for (int i = 0; i < 16; i++) {
			int z = -10 + i;
			cmds.performPrefixedCommand(src, "setblock -3 121 " + z + " " + shulkers[i % shulkers.length]);
			cmds.performPrefixedCommand(src, "setblock 3 121 " + z + " " + shulkers[(i + 2) % shulkers.length]);
		}

		// 20 beds in back gallery + 8 enchanting tables
		for (int i = 0; i < 10; i++) {
			int x = -10 + i * 2;
			cmds.performPrefixedCommand(src, "setblock " + x + " 121 15 red_bed[facing=south,part=foot]");
			cmds.performPrefixedCommand(src, "setblock " + x + " 121 16 red_bed[facing=south,part=head]");
			if (i < 8) {
				cmds.performPrefixedCommand(src, "setblock " + (-7 + i * 2) + " 121 12 enchanting_table");
			}
		}

		// 32 item frames on the side walls holding items
		String[] items = {"diamond_sword", "netherite_pickaxe", "golden_apple", "ender_pearl", "diamond_chestplate", "bow", "emerald", "compass"};
		for (int i = 0; i < 16; i++) {
			int z = -10 + i * 2;
			String item = items[i % items.length];
			cmds.performPrefixedCommand(src, "summon item_frame -13 123 " + z + " {Facing:5b,Fixed:1b,Item:{id:\"minecraft:" + item + "\",count:1}}");
			cmds.performPrefixedCommand(src, "summon item_frame 13 123 " + z + " {Facing:4b,Fixed:1b,Item:{id:\"minecraft:" + item + "\",count:1}}");
		}

		// 16 campfires & 16 torches for steady live smoke + flame particles
		for (int i = 0; i < 8; i++) {
			int z = -9 + i * 3;
			cmds.performPrefixedCommand(src, "setblock -2 121 " + z + " campfire[lit=true]");
			cmds.performPrefixedCommand(src, "setblock 2 121 " + z + " campfire[lit=true]");
			cmds.performPrefixedCommand(src, "setblock -8 121 " + z + " torch");
			cmds.performPrefixedCommand(src, "setblock 8 121 " + z + " torch");
		}
	}

	/** Smoothly flies across chunks at ~18 blocks/s while toggling nearby blocks to force chunk rebuilds & lighting. */
	private static void startFlying(Minecraft mc) {
		net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
		if (server == null || mc.player == null) {
			return;
		}
		String player = mc.player.getGameProfile().name();
		final int[] step = {0};
		flyTask = TIMER.scheduleAtFixedRate(() -> {
			int s = step[0]++;
			double dist = s * 0.9; // 18 blocks/sec at 20 Hz
			double x = dist * 0.7071;
			double z = dist * 0.7071;
			server.execute(() -> {
				var src = server.createCommandSourceStack().withSuppressedOutput();
				var cmds = server.getCommands();
				cmds.performPrefixedCommand(src, String.format(java.util.Locale.ROOT,
						"tp %s %.2f 112.0 %.2f -45 18", player, x, z));
				// Every 5 steps (250ms), toggle a small block + light source ahead to force live SectionCompiler & light rebuilds
				if (s % 5 == 0) {
					int bx = (int) Math.floor(x) + 12;
					int bz = (int) Math.floor(z) + 12;
					String blk = ((s / 5) % 2 == 0) ? "glowstone" : "stone";
					cmds.performPrefixedCommand(src, "fill " + bx + " 104 " + bz + " " + (bx + 2) + " 106 " + (bz + 2) + " " + blk);
				}
			});
		}, 50, 50, TimeUnit.MILLISECONDS);
	}

	private static void measure(List<Integer> samples, int left) {
		Minecraft mc = Minecraft.getInstance();
		if ("pvp".equals(MODE)) {
			float phase = (float) (SECONDS - left) / SECONDS;
			mc.player.setXRot(22f);
			mc.player.setYRot((float) (Math.sin(phase * Math.PI * 2.0) * 20.0));
		} else if ("base".equals(MODE)) {
			// Gentle sweep across the storage hall so chests, signs, banners, frames, and particles stay in view
			float phase = (float) (SECONDS - left) / SECONDS;
			mc.player.setXRot(14f);
			mc.player.setYRot((float) (Math.sin(phase * Math.PI * 2.0) * 32.0));
		} else if ("fly".equals(MODE)) {
			mc.player.setXRot(18f);
			mc.player.setYRot(-45f);
		} else {
			// A full turn over the measured time, looking a little down at the hills.
			mc.player.setXRot(15);
			mc.player.setYRot(360f * (SECONDS - left) / SECONDS);
		}
		mc.player.getAbilities().flying = true;
		if (left < SECONDS) {
			samples.add(mc.getFps());
		}
		if (left > 0) {
			TIMER.schedule(() -> run(() -> measure(samples, left - 1)), 1, TimeUnit.SECONDS);
			return;
		}
		ScheduledFuture<?> task = flyTask;
		if (task != null) {
			task.cancel(false);
			flyTask = null;
		}
		ScheduledFuture<?> pTask = pvpTask;
		if (pTask != null) {
			pTask.cancel(false);
			pvpTask = null;
		}
		String label = "spin".equals(MODE) ? ("terrain-rd" + RENDER_DISTANCE) : ("terrain-" + MODE + "-rd" + RENDER_DISTANCE);
		com.arcticlauncher.polarium.Timeline.endBenchWindow(label);
		double avg = samples.stream().mapToInt(Integer::intValue).average().orElse(0);
		int min = samples.stream().mapToInt(Integer::intValue).min().orElse(0);
		LOG.info(String.format(java.util.Locale.ROOT, "terrain bench: RESULT mode=%s polarium=%s rd=%d fps_avg=%.1f fps_min=%d samples=%s",
				MODE, !Boolean.getBoolean("polarium.off"), RENDER_DISTANCE, avg, min, samples));
		String shot = System.getProperty("polarium.bench.shot");
		if (shot != null && !shot.isEmpty()) {
			mc.player.setYRot(0f);
			mc.player.setXRot("pvp".equals(MODE) ? 22f : ("base".equals(MODE) ? 14f : 15f));
			TIMER.schedule(() -> run(() -> saveShot(mc, shot)), 500, TimeUnit.MILLISECONDS);
			TIMER.schedule(() -> run(mc::stop), 3, TimeUnit.SECONDS);
		} else {
			TIMER.schedule(() -> run(mc::stop), 2, TimeUnit.SECONDS);
		}
	}


	private static void saveShot(Minecraft mc, String path) {
		//#if MC >= 26.2
		com.mojang.blaze3d.pipeline.RenderTarget target = mc.gameRenderer.mainRenderTarget();
		//#else
		com.mojang.blaze3d.pipeline.RenderTarget target = mc.getMainRenderTarget();
		//#endif
		net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
			try (image) {
				image.writeToFile(new java.io.File(path));
				LOG.info("terrain bench: saved screenshot {}", path);
			} catch (java.io.IOException e) {
				LOG.error("terrain bench: couldn't save {}", path, e);
			}
		});
	}

	private static net.minecraft.client.gui.screens.@org.jspecify.annotations.Nullable Screen screen(Minecraft mc) {
		//#if MC >= 26.2
		return mc.gui.screen();
		//#else
		return mc.screen;
		//#endif
	}

	private static void closeScreen(Minecraft mc) {
		//#if MC >= 26.2
		mc.gui.setScreen(null);
		//#else
		mc.setScreen(null);
		//#endif
	}
}
