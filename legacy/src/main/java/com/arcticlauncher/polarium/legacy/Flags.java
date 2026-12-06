package com.arcticlauncher.polarium.legacy;

/** The switches, all on unless a JVM flag says otherwise: -Dpolarium.terrain=false and so on. */
public final class Flags {
	/** The terrain visibility walk without per-chunk garbage. */
	public static final boolean TERRAIN = on("terrain");

	/** Chunk sections drawn region by region (a few large calls instead of four per section). */
	public static final boolean REGIONS = on("regions");

	/** Fancy clouds kept in a display list instead of rebuilt every frame. */
	public static final boolean CLOUDS = on("clouds");

	/** Entities found from the entity list instead of by visiting every visible section. */
	public static final boolean ENTITIES = on("entities");

	/** The camera section's open faces kept until a block changes. */
	public static final boolean OPEN_FACES = on("openfaces");

	/** The player's crosshair target follows the camera between ticks (1.8.9's mouse delay). */
	public static final boolean LOOK = on("look");

	/** Server resource pack addresses that could reach files outside a world's pack are refused. */
	public static final boolean PACK_URLS = on("packurls");

	/** Keys held while a screen closes count as pressed again. */
	public static final boolean HELD_KEYS = on("heldkeys");

	/** Joining a world does not stop for full garbage collections (the game asks for up to three). */
	public static final boolean JOIN_GC = on("joingc");

	/** Opening a singleplayer world continues the moment its server is ready (the game checks every 200 ms). */
	public static final boolean SERVER_WAIT = on("serverwait");

	/** More chunk builder threads than the game's two, by processor count. */
	public static final boolean BUILDERS = on("builders");

	/** In singleplayer the world's owner is sent chunks faster than ten a tick. */
	public static final boolean CHUNK_SEND = on("chunksend");

	/** Sections take their display list ids from a reserved block instead of one glGenLists call each. */
	public static final boolean LIST_IDS = on("listids");

	/** Chunk uploads get a quarter of the real frame time, and queueing sections is not timed. */
	public static final boolean CHUNK_BUDGET = on("chunkbudget");

	/** Check every terrain walk against the game's own (slow; for tests). */
	public static final boolean TERRAIN_VERIFY = "true".equalsIgnoreCase(System.getProperty("polarium.terrain.verify"));

	private Flags() {
	}

	private static boolean on(String name) {
		return !"false".equalsIgnoreCase(System.getProperty("polarium." + name));
	}

	public static String describe() {
		return "terrain=" + TERRAIN + " regions=" + REGIONS + " clouds=" + CLOUDS + " entities=" + ENTITIES + " openfaces=" + OPEN_FACES
				+ " look=" + LOOK + " packurls=" + PACK_URLS + " heldkeys=" + HELD_KEYS
				+ " joingc=" + JOIN_GC + " serverwait=" + SERVER_WAIT + " builders=" + BUILDERS + " chunksend=" + CHUNK_SEND + " listids=" + LIST_IDS + " chunkbudget=" + CHUNK_BUDGET;
	}
}
