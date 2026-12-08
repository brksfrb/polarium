//#if MC < 1.21.11
package com.arcticlauncher.polarium.bench;

import com.arcticlauncher.polarium.ParallelTicks;
import com.mojang.authlib.GameProfile;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development check of the parallel ticks on the versions with the tick side alone, only with
 * {@code -Dpolarium.bench=ticks}: makes a flat creative world, adds client-side players (walking in
 * circles the way movement packets move them, some sprinting, some swinging) and primed TNT, ticks
 * them a fixed number of times, then writes how long the level's entity tick took and a number made
 * from every one of those entities' positions, turns and animation ({@code polarium-bench.txt} in the
 * game folder), and quits. The moves are the same every run, so the number must be the same with
 * {@code -Dpolarium.parallelTicks=false} as without: ticked on several threads, every entity ends up
 * exactly where the game's own tick puts it.
 *
 * Tunables: {@code -Dpolarium.bench.count} (players, default 2000), {@code -Dpolarium.bench.tnt}
 * (default 200), {@code -Dpolarium.bench.ticks} (default 600).
 */
public final class TickBench implements ClientModInitializer {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium bench");
	private static final boolean ON = "ticks".equals(System.getProperty("polarium.bench"));
	private static final int COUNT = Integer.getInteger("polarium.bench.count", 2000);
	private static final int TNT = Integer.getInteger("polarium.bench.tnt", 200);
	private static final int TICKS = Integer.getInteger("polarium.bench.ticks", 600);
	/** Ticks in the world before the crowd is added, and ticks of the crowd before the time counts. */
	private static final int SETTLE_TICKS = 100;
	/** The same world every run. */
	private static final long SEED = 20261208L;
	/** Far enough from the bench's own player that no one bumps into it, near enough to be ticked. */
	private static final double AWAY = 16;
	/** Wide enough that the walkers keep moving from one entity section to the next. */
	private static final double WALK_RADIUS = 6;
	private static final double WALK_STEP = 0.12;
	private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "polarium-bench");
		t.setDaemon(true);
		return t;
	});

	private static final List<RemotePlayer> PLAYERS = new ArrayList<>();
	private static final List<PrimedTnt> BOMBS = new ArrayList<>();
	private static double[] baseX;
	private static double[] baseZ;
	private static double groundY;
	private static int worldTicks;
	/** Ticks since the crowd was added (-1: not yet). */
	private static int tick = -1;
	private static long started;
	private static long measuredNanos;
	private static int measuredTicks;
	private static boolean done;

	@Override
	public void onInitializeClient() {
		if (!ON) {
			return;
		}
		LOG.info("tick bench: {} players, {} TNT, {} ticks", COUNT, TNT, TICKS);
		TIMER.scheduleAtFixedRate(() -> run(() -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc.screen instanceof PauseScreen) {
				mc.setScreen(null);
			}
		}), 1, 1, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(TickBench::createWorld), 12, TimeUnit.SECONDS);
		TIMER.schedule(() -> run(() -> {
			if (!done) {
				LOG.error("tick bench: FAILED, not finished after 8 minutes");
				Minecraft.getInstance().stop();
			}
		}), 8, TimeUnit.MINUTES);
	}

	private static void run(Runnable task) {
		Minecraft.getInstance().execute(task);
	}

	private static void createWorld() {
		Minecraft mc = Minecraft.getInstance();
		mc.options.pauseOnLostFocus = false;
		String name = "Polarium Ticks " + System.currentTimeMillis();
		//#if MC >= 1.21.2
		GameRules rules = new GameRules(WorldDataConfiguration.DEFAULT.enabledFeatures());
		//#else
		GameRules rules = new GameRules();
		//#endif
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT);
		LOG.info("tick bench: creating {}", name);
		//#if MC >= 1.21.2
		mc.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(SEED, false, false),
				registries -> registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
				mc.screen);
		//#elif MC >= 1.20.2
		mc.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(SEED, false, false),
				registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
				mc.screen);
		//#else
		mc.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(SEED, false, false),
				registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions());
		//#endif
	}

	/** The level is about to tick its entities (render thread). */
	public static void tick(ClientLevel level) {
		if (!ON || done) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level != level) {
			return;
		}
		started = System.nanoTime();
		// Looking straight up: the crowd is ticked, not drawn (this measures ticks, and the run has no GPU).
		mc.player.setXRot(-90);
		if (tick < 0) {
			if (++worldTicks >= SETTLE_TICKS && mc.player.onGround()) {
				spawn(mc, level);
				tick = 0;
			}
			return;
		}
		if (tick == TICKS) {
			finish(mc);
			return;
		}
		for (int i = 0; i < PLAYERS.size(); i++) {
			RemotePlayer player = PLAYERS.get(i);
			double angle = tick * WALK_STEP + i;
			double x = baseX[i] + Math.cos(angle) * WALK_RADIUS;
			double z = baseZ[i] + Math.sin(angle) * WALK_RADIUS;
			float yaw = (float) Math.toDegrees(angle) + 180;
			float pitch = (float) (Math.sin(angle * 0.5) * 30);
			//#if MC >= 1.20.2
			player.lerpTo(x, groundY, z, yaw, pitch, 3);
			//#else
			player.lerpTo(x, groundY, z, yaw, pitch, 3, true);
			//#endif
			player.lerpHeadTo(yaw + (float) (Math.sin(angle * 2) * 40), 3);
			if (i % 7 == 0 && tick % 20 == i % 20) {
				player.swing(InteractionHand.MAIN_HAND);
			}
		}
		tick++;
	}

	/** The level ticked its entities (those set aside too). */
	public static void end() {
		if (ON && !done && tick > SETTLE_TICKS) {
			measuredNanos += System.nanoTime() - started;
			measuredTicks++;
		}
	}

	private static void spawn(Minecraft mc, ClientLevel level) {
		groundY = mc.player.getY();
		// From the world's spawn point, not from where this run's player happened to be put near it.
		double centerX = level.getSharedSpawnPos().getX() + AWAY + WALK_RADIUS;
		double centerZ = level.getSharedSpawnPos().getZ();
		int side = (int) Math.ceil(Math.sqrt(COUNT));
		baseX = new double[COUNT];
		baseZ = new double[COUNT];
		for (int i = 0; i < COUNT; i++) {
			baseX[i] = centerX + (i % side) * 0.5;
			baseZ[i] = centerZ + (i / side - side / 2) * 0.5;
			UUID id = UUID.nameUUIDFromBytes(("polarium-tick-" + i).getBytes(StandardCharsets.UTF_8));
			RemotePlayer player = new RemotePlayer(level, new GameProfile(id, "T" + i));
			player.setId(2_000_000 + i);
			player.setPos(baseX[i] + Math.cos(i) * WALK_RADIUS, groundY, baseZ[i] + Math.sin(i) * WALK_RADIUS);
			// The game starts every living entity turned a random way: the same way, so every run turns the same.
			player.setYRot(0);
			player.setXRot(0);
			player.yRotO = 0;
			player.xRotO = 0;
			player.yBodyRot = 0;
			player.yBodyRotO = 0;
			player.yHeadRot = 0;
			player.yHeadRotO = 0;
			player.setSprinting(i % 4 == 0);
			//#if MC >= 1.20.2
			level.addEntity(player);
			//#else
			level.addPlayer(player.getId(), player);
			//#endif
			PLAYERS.add(player);
		}
		for (int i = 0; i < TNT; i++) {
			PrimedTnt tnt = new PrimedTnt(level, centerX + (i % 20) * 0.7, groundY + 6 + i % 9, centerZ - 30 - (i / 20) * 0.7, null);
			// The game gives each a random nudge: none, so every run falls the same.
			tnt.setDeltaMovement(0, 0, 0);
			tnt.setFuse(1_000_000);
			tnt.setId(3_000_000 + i);
			//#if MC >= 1.20.2
			level.addEntity(tnt);
			//#else
			level.putNonPlayerEntity(tnt.getId(), tnt);
			//#endif
			BOMBS.add(tnt);
		}
		LOG.info("tick bench: crowd added");
	}

	private static void finish(Minecraft mc) {
		done = true;
		// One number per kind of thing, so a difference says where to look.
		long place = 0x6A09E667F3BCC908L;
		long turn = place;
		long motion = place;
		long life = place;
		long bombs = place;
		for (RemotePlayer p : PLAYERS) {
			place = mix(place, Double.doubleToLongBits(p.getX()));
			place = mix(place, Double.doubleToLongBits(p.getY()));
			place = mix(place, Double.doubleToLongBits(p.getZ()));
			place = mix(place, Double.doubleToLongBits(p.xo));
			place = mix(place, Double.doubleToLongBits(p.yo));
			place = mix(place, Double.doubleToLongBits(p.zo));
			place = mix(place, Double.doubleToLongBits(p.getDeltaMovement().x));
			place = mix(place, Double.doubleToLongBits(p.getDeltaMovement().y));
			place = mix(place, Double.doubleToLongBits(p.getDeltaMovement().z));
			turn = mix(turn, Float.floatToIntBits(p.getYRot()));
			turn = mix(turn, Float.floatToIntBits(p.getXRot()));
			turn = mix(turn, Float.floatToIntBits(p.yBodyRot));
			turn = mix(turn, Float.floatToIntBits(p.yBodyRotO));
			turn = mix(turn, Float.floatToIntBits(p.yHeadRot));
			turn = mix(turn, Float.floatToIntBits(p.yHeadRotO));
			motion = mix(motion, Float.floatToIntBits(p.walkAnimation.position()));
			motion = mix(motion, Float.floatToIntBits(p.walkAnimation.speed()));
			motion = mix(motion, Float.floatToIntBits(p.attackAnim));
			motion = mix(motion, Float.floatToIntBits(p.bob));
			motion = mix(motion, p.swingTime);
			life = mix(life, p.tickCount);
			life = mix(life, (p.onGround() ? 1 : 0) | (p.isRemoved() ? 2 : 0) | (p.isSprinting() ? 4 : 0));
			life = mix(life, p.getPose().ordinal());
		}
		for (PrimedTnt t : BOMBS) {
			bombs = mix(bombs, Double.doubleToLongBits(t.getX()));
			bombs = mix(bombs, Double.doubleToLongBits(t.getY()));
			bombs = mix(bombs, Double.doubleToLongBits(t.getZ()));
			bombs = mix(bombs, Double.doubleToLongBits(t.getDeltaMovement().y));
			bombs = mix(bombs, t.getFuse());
			bombs = mix(bombs, t.tickCount);
			bombs = mix(bombs, (t.onGround() ? 1 : 0) | (t.isRemoved() ? 2 : 0));
		}
		String state = String.format("%016x/%016x/%016x/%016x/%016x", place, turn, motion, life, bombs);
		String version = FabricLoader.getInstance().getModContainer("minecraft").map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
		String line = String.format(java.util.Locale.ROOT,
				"ticks: minecraft=%s players=%d tnt=%d ticks=%d parallelTicks=%s parallelBatches=%d entityTickMs=%.3f state(place/turn/motion/life/tnt)=%s%n",
				version, PLAYERS.size(), BOMBS.size(), TICKS, System.getProperty("polarium.parallelTicks", "true"), ParallelTicks.batches(),
				measuredTicks == 0 ? 0 : measuredNanos / 1e6 / measuredTicks, state);
		LOG.info("tick bench: {}", line.trim());
		try {
			Files.writeString(new File(mc.gameDirectory, "polarium-bench.txt").toPath(), line, StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			LOG.error("tick bench: can't write the result", e);
		}
		mc.stop();
	}

	private static long mix(long h, long v) {
		h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
		return h * 0xBF58476D1CE4E5B9L;
	}
}
//#endif
