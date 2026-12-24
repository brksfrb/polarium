package com.arcticlauncher.polarium.bench;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
 * Development benchmark, only with {@code -Dpolarium.bench=crowd}: makes a
 * flat creative world, fills it with a crowd of mannequins (armor, two held
 * items, visible name tags, like a big PvP arena), looks down at all of them
 * from above, measures the frame rate for a while, saves a screenshot and the
 * numbers ({@code polarium-bench.txt} in the game folder), then quits. The
 * same run with and without Polarium gives comparable numbers with no one at
 * the keyboard.
 *
 * Tunables: {@code -Dpolarium.bench.count} (entities, default 1000),
 * {@code -Dpolarium.bench.seconds} (measured, default 20).
 */
public final class CrowdBench implements ClientModInitializer {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium bench");
	private static final int COUNT = Integer.getInteger("polarium.bench.count", 1000);
	/**
	 * How many different skins the crowd wears (generated: Steve in other
	 * colors). Real servers have nearly one per player; 1 (all the same) is
	 * the old bench.
	 */
	private static final int SKINS = Math.max(1, Integer.getInteger("polarium.bench.skins", 1));
	/**
	 * -Dpolarium.bench.kind=players: the crowd is players (as a server sends
	 * them: client-side players walking about, moved the way movement packets
	 * move them), not mannequins. Their ticking is what a real crowd costs.
	 */
	private static final boolean PLAYERS = "players".equals(System.getProperty("polarium.bench.kind"));
	/**
	 * -Dpolarium.bench.kind=tnt: the crowd is primed TNT (client side, fuses cycling so some are always
	 * flashing and pulsing), a block pile as in a TNT-spam fight.
	 */
	private static final boolean TNT = "tnt".equals(System.getProperty("polarium.bench.kind"));
	/** -Dpolarium.bench.fuse=N: every TNT starts with this fuse (a long one: none burns out during the run). */
	private static final int TNT_FUSE = Integer.getInteger("polarium.bench.fuse", 0);
	private static final List<net.minecraft.world.entity.item.PrimedTnt> TNT_CROWD = new ArrayList<>();
	/** Filled once (render thread) before the players exist; only read after. */
	private static final java.util.Map<java.util.UUID, net.minecraft.world.entity.player.PlayerSkin> PLAYER_SKINS = new java.util.HashMap<>();
	private static final List<net.minecraft.client.player.RemotePlayer> PLAYER_CROWD = new ArrayList<>();
	/** How far each bench player walks from its spot (blocks), and how fast it goes round (radians a step). */
	private static final double WALK_RADIUS = 0.6;
	private static final double WALK_STEP = 0.12;
	private static int walkTick;

	/** A bench player's skin (null: not a bench player). */
	public static net.minecraft.world.entity.player.@org.jspecify.annotations.Nullable PlayerSkin skinOf(java.util.UUID id) {
		return PLAYER_SKINS.isEmpty() ? null : PLAYER_SKINS.get(id);
	}

	public static void registerSkin(java.util.UUID id, net.minecraft.world.entity.player.PlayerSkin skin) {
		PLAYER_SKINS.put(id, skin);
	}

	/** -Dpolarium.bench.compass=true: every tenth bench player, and the bench's own hotbar, hold a spinning (recovery) compass. */
	private static final boolean COMPASS = Boolean.getBoolean("polarium.bench.compass");
	/** With compasses: every how many-th bench player holds one (-Dpolarium.bench.compassEvery, default 10). */
	private static final int COMPASS_EVERY = Integer.getInteger("polarium.bench.compassEvery", 10);
	/** -Dpolarium.bench.armor=false: bare mannequins (to look at the skins). */
	private static final boolean ARMOR = !"false".equals(System.getProperty("polarium.bench.armor"));
	/** -Dpolarium.bench.profile=true: also record the game's own profile (F3+L) while measuring. */
	private static final boolean PROFILE = Boolean.getBoolean("polarium.bench.profile");
	private static final int SECONDS = Integer.getInteger("polarium.bench.seconds", 20);
	private static final int WARMUP_SECONDS = 15;
	/** Ground level of the default flat world. */
	private static final int GROUND = -60;
	/** -Dpolarium.bench.wall=true: a stone wall across part of the close look, to check name tags seen through walls. */
	private static final boolean WALL = Boolean.getBoolean("polarium.bench.wall");
	/** -Dpolarium.bench.inventory=true: the close look with the inventory open (screenshots in a row, as with the wall). */
	private static final boolean INVENTORY = Boolean.getBoolean("polarium.bench.inventory");
	/** With the wall: how many screenshots in a row (40 ms apart). */
	private static final int FLICKER_SHOTS = Integer.getInteger("polarium.bench.shots", 2);
	/** Bigger crowds stand closer, so all of them stay within entity tracking and drawing range. */
	private static final double SPACING = TNT ? 0.5 : COUNT > 1000 ? 1.0 : 1.5;
	/** 34 blocks up for 1,000; a little higher for bigger crowds (but within range of the farthest). */
	private static final int CAMERA_HEIGHT = Math.min(44, Math.max(34, (int) Math.ceil(Math.sqrt(COUNT) * SPACING * 0.55)));
	private static final int SUMMONS_PER_TICK = 40;
	private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "polarium-bench");
		t.setDaemon(true);
		return t;
	});

	@Override
	public void onInitializeClient() {
		if (!"crowd".equals(System.getProperty("polarium.bench"))) {
			return;
		}
		LOG.info("crowd bench: {} entities, {}s measured", COUNT, SECONDS);
		// The window may lose focus while no one is watching: keep the pause menu away.
		TIMER.scheduleAtFixedRate(() -> run(() -> {
			if (screen(Minecraft.getInstance()) instanceof PauseScreen) {
				closeScreen(Minecraft.getInstance());
			}
		}), 1, 1, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(CrowdBench::createWorld), 12, TimeUnit.SECONDS);
	}

	private static void run(Runnable task) {
		Minecraft.getInstance().execute(task);
	}

	private static void createWorld() {
		Minecraft mc = Minecraft.getInstance();
		mc.options.framerateLimit().set(260);
		mc.options.enableVsync().set(false);
		// The bench runs while people use the PC: a window without focus mustn't pause the game.
		mc.options.pauseOnLostFocus = false;
		mc.options.renderDistance().set(8);
		String name = "Polarium Bench " + System.currentTimeMillis();
		//#if MC >= 26.1
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE,
				new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
		//#else
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
				new net.minecraft.world.level.gamerules.GameRules(WorldDataConfiguration.DEFAULT.enabledFeatures()), WorldDataConfiguration.DEFAULT);
		//#endif
		LOG.info("crowd bench: creating {}", name);
		mc.createWorldOpenFlows().createFreshLevel(name, settings, WorldOptions.defaultWithRandomSeed(),
				registries -> registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
				screen(mc));
		waitForWorld(0);
	}

	private static void waitForWorld(int attempt) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null && mc.player != null && screen(mc) instanceof PauseScreen) {
			closeScreen(mc);
		}
		if (mc.level != null && mc.player != null && screen(mc) == null) {
			LOG.info("crowd bench: in the world after {}s", attempt);
			TIMER.schedule(() -> run(CrowdBench::setUp), 5, TimeUnit.SECONDS);
		} else if (attempt < 180) {
			TIMER.schedule(() -> run(() -> waitForWorld(attempt + 1)), 1, TimeUnit.SECONDS);
		} else {
			LOG.error("crowd bench: FAILED, the world never loaded");
			Minecraft.getInstance().stop();
		}
	}

	private static void setUp() {
		if (SKINS > 1) {
			makeSkins();
		}
		int side = (int) Math.ceil(Math.sqrt(COUNT));
		double offset = (side - 1) * SPACING / 2;
		List<String> commands = new ArrayList<>();
		commands.add("gamerule advance_time false");
		commands.add("gamerule advance_weather false");
		commands.add("time set noon");
		commands.add("setblock 0 " + (GROUND + CAMERA_HEIGHT - 1) + " 0 minecraft:glass");
		for (int i = 0; i < (PLAYERS || TNT ? 0 : COUNT); i++) {
			double x = (i % side) * SPACING - offset;
			double z = (i / side) * SPACING - offset;
			commands.add(String.format(java.util.Locale.ROOT,
					"summon minecraft:mannequin %.2f %d %.2f {Rotation:[%df,0f],CustomName:\"Bench %d\",CustomNameVisible:1b,"
							+ "equipment:{head:{id:\"minecraft:iron_helmet\"},chest:{id:\"minecraft:iron_chestplate\"},"
							+ "legs:{id:\"minecraft:iron_leggings\"},feet:{id:\"minecraft:iron_boots\"},"
							+ "mainhand:{id:\"minecraft:iron_sword\"},offhand:{id:\"minecraft:golden_apple\"}}}",
					x, GROUND, z, (i * 37) % 360, i + 1).replace("CustomNameVisible:1b,", "CustomNameVisible:1b," + skin(i))
					.replaceAll(ARMOR ? "^$" : "head:\\{[^}]*\\},chest:\\{[^}]*\\},legs:\\{[^}]*\\},feet:\\{[^}]*\\},", ""));
		}
		commands.add("tp " + Minecraft.getInstance().player.getGameProfile().name() + " 0 " + (GROUND + CAMERA_HEIGHT) + " 0 0 90");
		if (PLAYERS) {
			spawnPlayers(side, offset);
		}
		if (TNT) {
			spawnTnt(side, offset);
		}
		sendInBatches(commands, 0);
	}

	/** The crowd as client-side primed TNT, standing on the ground in a tight grid. */
	private static void spawnTnt(int side, double offset) {
		Minecraft mc = Minecraft.getInstance();
		for (int i = 0; i < COUNT; i++) {
			double x = (i % side) * SPACING - offset;
			double z = (i / side) * SPACING - offset;
			net.minecraft.world.entity.item.PrimedTnt tnt = new net.minecraft.world.entity.item.PrimedTnt(mc.level, x, GROUND, z, null);
			tnt.setId(3_000_000 + i);
			tnt.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
			tnt.setFuse(TNT_FUSE > 0 ? TNT_FUSE : 1 + (i * 7) % 80);
			mc.level.addEntity(tnt);
			TNT_CROWD.add(tnt);
		}
		LOG.info("crowd bench: {} primed TNT", COUNT);
		// Fuses burn down from 80 (some start part way), flash and pulse, and run out; the gone ones are replaced.
		TIMER.scheduleAtFixedRate(() -> run(CrowdBench::cycleFuses), 50, 50, TimeUnit.MILLISECONDS);
	}

	private static int nextTntId = 3_000_000 + COUNT;

	/** Fuses run out as in a fight; a TNT that is gone is replaced by a new one in its place, so the crowd stays the same size. */
	private static void cycleFuses() {
		walkTick++;
		Minecraft mc = Minecraft.getInstance();
		int side = (int) Math.ceil(Math.sqrt(COUNT));
		double offset = (side - 1) * SPACING / 2;
		for (int i = 0; i < TNT_CROWD.size(); i++) {
			if (TNT_CROWD.get(i).isRemoved()) {
				double x = (i % side) * SPACING - offset;
				double z = (i / side) * SPACING - offset;
				net.minecraft.world.entity.item.PrimedTnt tnt = new net.minecraft.world.entity.item.PrimedTnt(mc.level, x, GROUND, z, null);
				tnt.setId(nextTntId++);
				tnt.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
				tnt.setFuse(TNT_FUSE > 0 ? TNT_FUSE : 80);
				mc.level.addEntity(tnt);
				TNT_CROWD.set(i, tnt);
			}
		}
	}

	/** The crowd as client-side players, each with its own skin, armor and items, walking in small circles. */
	private static void spawnPlayers(int side, double offset) {
		Minecraft mc = Minecraft.getInstance();
		for (int i = 0; i < COUNT; i++) {
			java.util.UUID id = java.util.UUID.nameUUIDFromBytes(("polarium-bench-" + i).getBytes(StandardCharsets.UTF_8));
			net.minecraft.client.player.RemotePlayer player = new net.minecraft.client.player.RemotePlayer(mc.level,
					new com.mojang.authlib.GameProfile(id, "Bench" + i));
			player.setId(2_000_000 + i);
			double x = (i % side) * SPACING - offset;
			double z = (i / side) * SPACING - offset;
			player.snapTo(x, GROUND, z, (i * 37) % 360, 0);
			if (ARMOR) {
				player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_HELMET));
				player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_CHESTPLATE));
				player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_LEGGINGS));
				player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_BOOTS));
			}
			player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD));
			player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, new net.minecraft.world.item.ItemStack(
					COMPASS && i % COMPASS_EVERY == 0 ? net.minecraft.world.item.Items.RECOVERY_COMPASS : net.minecraft.world.item.Items.GOLDEN_APPLE));
			if (SKINS > 1) {
				net.minecraft.resources.Identifier texture = net.minecraft.resources.Identifier.fromNamespaceAndPath("polarium",
						"textures/bench/skin_" + (i % SKINS) + ".png");
				PLAYER_SKINS.put(id, net.minecraft.world.entity.player.PlayerSkin.insecure(
						new net.minecraft.core.ClientAsset.ResourceTexture(texture, texture), null, null,
						net.minecraft.world.entity.player.PlayerModelType.WIDE));
			}
			mc.level.addEntity(player);
			PLAYER_CROWD.add(player);
		}
		LOG.info("crowd bench: {} players", COUNT);
		if (COMPASS) {
			// A spinning compass in the hotbar too (no death yet): the HUD works it out while the crowd's are made.
			net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
			String name = mc.player.getGameProfile().name();
			server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
					"item replace entity " + name + " hotbar.0 with minecraft:recovery_compass"));
		}
		// Movement as a server sends it: every 50 ms, a new position for each player, interpolated by the client.
		TIMER.scheduleAtFixedRate(() -> run(CrowdBench::walk), 50, 50, TimeUnit.MILLISECONDS);
	}

	/** -Dpolarium.bench.uneven=true: movement arrives unevenly, as a real server's packets do (some late, some two at once). */
	private static final boolean UNEVEN = Boolean.getBoolean("polarium.bench.uneven");
	private static final java.util.Random RANDOM = new java.util.Random(1);
	/** -Dpolarium.bench.active=true: bench players also jump, sprint and look about. */
	private static final boolean ACTIVE = Boolean.getBoolean("polarium.bench.active");
	private static int[] steps;

	/** Set for the close look: the crowd stands still, so frames can be compared (to catch flicker). */
	private static volatile boolean frozen;

	private static boolean settled;

	private static void walk() {
		if (steps == null) {
			steps = new int[PLAYER_CROWD.size()];
		}
		if (frozen) {
			if (settled) {
				return;
			}
			// Everyone to the same place every run (so runs can be compared), then still.
			settled = true;
			java.util.Arrays.fill(steps, 0);
		} else {
			walkTick++;
		}
		for (int i = 0; i < PLAYER_CROWD.size(); i++) {
			net.minecraft.client.player.RemotePlayer player = PLAYER_CROWD.get(i);
			if (player.isRemoved()) {
				continue;
			}
			if (!frozen) {
				int roll = UNEVEN ? RANDOM.nextInt(4) : 1;
				if (roll == 0) {
					continue;
				}
				steps[i] += roll == 3 ? 2 : 1;
			}
			int side = (int) Math.ceil(Math.sqrt(COUNT));
			double offset = (side - 1) * SPACING / 2;
			double angle = steps[i] * WALK_STEP + i;
			double x = (i % side) * SPACING - offset + Math.cos(angle) * WALK_RADIUS;
			double z = (i / side) * SPACING - offset + Math.sin(angle) * WALK_RADIUS;
			float yaw = (float) Math.toDegrees(angle) + 180;
			double y = GROUND;
			float headYaw = yaw;
			float pitch = 0;
			if (ACTIVE) {
				// Jumping now and then, sprinting, looking about (as players and bots do).
				int phase = (steps[i] + i) % 24;
				if (phase < 6) {
					y += Math.sin(phase / 6.0 * Math.PI) * 1.2;
				}
				// Set only when they change, as a server's packets do.
				boolean sprinting = phase % 12 < 6;
				if (player.isSprinting() != sprinting) {
					player.setSprinting(sprinting);
				}
				headYaw = yaw + (float) (Math.sin(steps[i] * 0.7 + i) * 60);
				// Crouching, swinging and looking up and down too.
				boolean crouching = phase >= 16 && phase < 20;
				if (player.isShiftKeyDown() != crouching) {
					player.setShiftKeyDown(crouching);
					player.setPose(crouching ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.STANDING);
				}
				if (phase == 8 || phase == 14) {
					net.minecraft.world.InteractionHand hand = phase == 8 ? net.minecraft.world.InteractionHand.MAIN_HAND : net.minecraft.world.InteractionHand.OFF_HAND;
					//#if MC >= 26.3
					player.swing(hand, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
					//#else
					player.swing(hand);
					//#endif
				}
				pitch = (float) (Math.sin(steps[i] * 0.3 + i) * 50);
			}
			player.moveOrInterpolateTo(new net.minecraft.world.phys.Vec3(x, y, z), yaw, pitch);
			//#if MC >= 26.4
			player.lerpHeadTo(headYaw);
			//#else
			player.lerpHeadTo(headYaw, 3);
			//#endif
		}
	}

	/**
	 * -Dpolarium.bench.showcase=true: pictures for the mod's page instead of a
	 * measurement: a 1600x900 window, no HUD or chat (name tags stay), late
	 * afternoon, a few views of the crowd, each with its frame rate and the
	 * crowd's size drawn in the corner (BenchFpsMixin) and logged.
	 */
	private static final boolean SHOWCASE = Boolean.getBoolean("polarium.bench.showcase");
	private static volatile String showcaseLabel;

	/** What the showcase draws under the frame rate, once it's set up (else null). */
	public static @org.jspecify.annotations.Nullable String showcaseLabel() {
		return showcaseLabel;
	}

	private static void showcase() {
		Minecraft mc = Minecraft.getInstance();
		mc.getWindow().setWindowed(1600, 900);
		// No frame rate limit while no one touches the game (the default caps it after a while).
		mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
		//#if MC >= 26.2
		if (!mc.gui.hud.isHidden()) {
			mc.gui.hud.toggle();
		}
		//#else
		mc.options.hideGui = true;
		//#endif
		mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
		mc.options.fov().set(70);
		boolean off = Boolean.getBoolean("polarium.off");
		showcaseLabel = String.format(java.util.Locale.ROOT, "%,d players", COUNT) + (off ? " - without Polarium" : " - Polarium");
		net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
		String name = mc.player.getGameProfile().name();
		for (String command : List.of("time set 11000", "weather clear")) {
			server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
		}
		mc.player.getAbilities().flying = true;
		server.execute(() -> {
			net.minecraft.server.level.ServerPlayer self = server.getPlayerList().getPlayers().get(0);
			self.getAbilities().flying = true;
			self.onUpdateAbilities();
		});
		int side = (int) Math.ceil(Math.sqrt(COUNT));
		double half = (side - 1) * SPACING / 2;
		// Views: from above a corner across the crowd, from its edge at eye level, and high over one side.
		List<double[]> views = List.of(new double[] {-half - 6, GROUND + 14, -half - 6, -45, 28},
				new double[] {-half - 1.5, GROUND, -half - 1.5, -45, 2}, new double[] {0, GROUND + 28, -half - 14, 0, 42});
		showcaseView(views, 0, name, server);
	}

	private static void showcaseView(List<double[]> views, int index, String name, net.minecraft.client.server.IntegratedServer server) {
		Minecraft mc = Minecraft.getInstance();
		if (index >= views.size()) {
			TIMER.schedule(() -> run(mc::stop), 1, TimeUnit.SECONDS);
			return;
		}
		double[] v = views.get(index);
		server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
				String.format(java.util.Locale.ROOT, "tp %s %.2f %.2f %.2f %.1f %.1f", name, v[0], v[1], v[2], v[3], v[4])));
		TIMER.schedule(() -> run(() -> {
			mc.player.setYRot((float) v[3]);
			mc.player.setXRot((float) v[4]);
		}), 1500, TimeUnit.MILLISECONDS);
		// A few seconds to settle (chunks, frame rate counted over a second), then the shot.
		TIMER.schedule(() -> run(() -> {
			LOG.info("crowd bench: SHOWCASE view {} fps={}", index, mc.getFps());
			// Straight to a file of its own (the game's screenshot key tells other mods, which show notices).
			File dir = new File(mc.gameDirectory, "showcase");
			dir.mkdirs();
			String file = String.format(java.util.Locale.ROOT, "%d-%s-view%d.png", COUNT,
					Boolean.getBoolean("polarium.off") ? "without" : "polarium", index);
			//#if MC >= 26.2
			com.mojang.blaze3d.pipeline.RenderTarget target = mc.gameRenderer.mainRenderTarget();
			//#else
			com.mojang.blaze3d.pipeline.RenderTarget target = mc.getMainRenderTarget();
			//#endif
			net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
				try (image) {
					image.writeToFile(new File(dir, file));
				} catch (IOException e) {
					LOG.error("crowd bench: couldn't save {}", file, e);
				}
			});
		}), 7, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(() -> showcaseView(views, index + 1, name, server)), 8, TimeUnit.SECONDS);
	}

	/** The mannequin's skin (one of {@link #SKINS}), as its profile's texture. */
	private static String skin(int i) {
		return SKINS > 1 ? "profile:{texture:\"polarium:bench/skin_" + (i % SKINS) + "\"}," : "";
	}

	/** {@link #SKINS} versions of Steve's skin, each in its own color, as textures the mannequins can wear. */
	private static void makeSkins() {
		Minecraft mc = Minecraft.getInstance();
		try (java.io.InputStream in = mc.getResourceManager()
				.open(net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/player/wide/steve.png"))) {
			com.mojang.blaze3d.platform.NativeImage steve = com.mojang.blaze3d.platform.NativeImage.read(in);
			for (int n = 0; n < SKINS; n++) {
				com.mojang.blaze3d.platform.NativeImage skin = new com.mojang.blaze3d.platform.NativeImage(steve.getWidth(), steve.getHeight(), true);
				int tint = java.awt.Color.HSBtoRGB((n * 0.618034f) % 1f, 0.5f, 1f);
				for (int y = 0; y < steve.getHeight(); y++) {
					for (int x = 0; x < steve.getWidth(); x++) {
						int c = steve.getPixel(x, y);
						int r = ((c >> 16) & 0xFF) * ((tint >> 16) & 0xFF) / 255;
						int g = ((c >> 8) & 0xFF) * ((tint >> 8) & 0xFF) / 255;
						int b = (c & 0xFF) * (tint & 0xFF) / 255;
						skin.setPixel(x, y, (c & 0xFF000000) | (r << 16) | (g << 8) | b);
					}
				}
				final int number = n;
				//#if MC >= 26.4
				try (skin) {
					var texture = net.minecraft.client.renderer.texture.TextureResources.from2dImage(() -> "Polarium bench skin " + number, skin);
					mc.getTextureManager().registerProvider(
							net.minecraft.resources.Identifier.fromNamespaceAndPath("polarium", "textures/bench/skin_" + n + ".png"),
							new net.minecraft.client.renderer.texture.ExternalTextureProvider(texture));
				}
				//#else
				mc.getTextureManager().register(
						net.minecraft.resources.Identifier.fromNamespaceAndPath("polarium", "textures/bench/skin_" + n + ".png"),
						new net.minecraft.client.renderer.texture.DynamicTexture(() -> "Polarium bench skin " + number, skin));
				//#endif
			}
			steve.close();
			LOG.info("crowd bench: {} skins", SKINS);
		} catch (IOException | RuntimeException e) {
			LOG.error("crowd bench: couldn't make skins", e);
		}
	}

	private static void sendInBatches(List<String> commands, int from) {
		// Straight on the singleplayer server (as the server, so with every
		// permission): chat commands are cut off at 256 characters.
		net.minecraft.client.server.IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
		int to = Math.min(commands.size(), from + SUMMONS_PER_TICK);
		List<String> batch = commands.subList(from, to);
		server.execute(() -> {
			for (String command : batch) {
				server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
			}
		});
		if (to < commands.size()) {
			TIMER.schedule(() -> run(() -> sendInBatches(commands, to)), 60, TimeUnit.MILLISECONDS);
		} else {
			LOG.info("crowd bench: {} commands sent; warming up {}s", commands.size(), WARMUP_SECONDS);
			TIMER.schedule(() -> run(() -> {
				if (PROFILE) {
					// The game's own profiler (F3+L): ten seconds of where frame time goes, in debug/profiling.
					Minecraft.getInstance().debugClientMetricsStart(message -> LOG.info("crowd bench: profile {}", message.getString()));
				}
				if (SHOWCASE) {
					showcase();
				} else {
					com.arcticlauncher.polarium.Timeline.beginBenchWindow();
					measure(new ArrayList<>(), SECONDS);
				}
			}), WARMUP_SECONDS, TimeUnit.SECONDS);
		}
	}

	private static void measure(List<Integer> samples, int left) {
		Minecraft mc = Minecraft.getInstance();
		// Keep looking straight down at the crowd.
		mc.player.setXRot(90);
		mc.player.setYRot(0);
		if (left > 0) {
			samples.add(mc.getFps());
			TIMER.schedule(() -> run(() -> measure(samples, left - 1)), 1, TimeUnit.SECONDS);
			return;
		}
		finish(samples);
	}

	private static void finish(List<Integer> samples) {
		com.arcticlauncher.polarium.Timeline.endBenchWindow("crowd-" + COUNT + "p-" + SKINS + "s");
		Minecraft mc = Minecraft.getInstance();
		double average = samples.stream().mapToInt(Integer::intValue).average().orElse(0);
		int min = samples.stream().mapToInt(Integer::intValue).min().orElse(0);
		int max = samples.stream().mapToInt(Integer::intValue).max().orElse(0);
		String polarium = FabricLoader.getInstance().getModContainer("polarium")
				.map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
		String label = System.getProperty("polarium.bench.label", "");
		String line = String.format(java.util.Locale.ROOT,
				"%s polarium=%s label=%s skins=" + SKINS + " entities=%d drawn=%d fps_avg=%.1f fps_min=%d fps_max=%d samples=%s%n",
				java.time.LocalDateTime.now().withNano(0), polarium, label, mc.level.getEntityCount(), com.arcticlauncher.polarium.ParallelExtract.lastDrawn(), average, min, max, samples);
		LOG.info("crowd bench: RESULT {}", line.trim());
		try {
			Files.writeString(new File(mc.gameDirectory, "polarium-bench.txt").toPath(), line, StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			LOG.error("crowd bench: couldn't save the result", e);
		}
		screenshot(mc);
		// A close look too, at an angle, to check how entities and name tags are drawn.
		String player = mc.player.getGameProfile().name();
		net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
		server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
				"tp " + player + " -6 " + (GROUND + 5) + " -6 -45 30"));
		if (WALL || INVENTORY) {
			frozen = true;
		}
		if (WALL) {
			// Hovering where it's put (not dropping into the crowd), and no chat over the shots.
			mc.player.getAbilities().flying = true;
			server.execute(() -> {
				net.minecraft.server.level.ServerPlayer self = server.getPlayerList().getPlayers().get(0);
				self.getAbilities().flying = true;
				self.onUpdateAbilities();
			});
			mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
			server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
					"fill -3 " + GROUND + " -3 -3 " + (GROUND + 7) + " 8 minecraft:stone"));
		}
		TIMER.schedule(() -> run(() -> {
			mc.player.setXRot(30);
			mc.player.setYRot(-45);
			if (INVENTORY) {
				// The inventory over the crowd: it draws the player in a picture of its own besides the world.
				//#if MC >= 26.2
				mc.gui.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
				//#else
				mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
				//#endif
			}
		}), 2, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(() -> screenshot(mc)), 5, TimeUnit.SECONDS);
		if (WALL || INVENTORY) {
			// A run of frames, to catch anything that flickers.
			for (int i = 1; i <= FLICKER_SHOTS; i++) {
				TIMER.schedule(() -> run(() -> screenshot(mc)), 5000 + i * 40L, TimeUnit.MILLISECONDS);
			}
		}
		TIMER.schedule(() -> run(mc::stop), 8 + FLICKER_SHOTS * 40 / 1000, TimeUnit.SECONDS);
	}

	// ---- What differs between Minecraft versions ----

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

	private static void screenshot(Minecraft mc) {
		//#if MC >= 26.2
		Screenshot.grab(mc, false);
		//#else
		Screenshot.grab(mc.gameDirectory, mc.getMainRenderTarget(), message -> {});
		//#endif
	}
}
