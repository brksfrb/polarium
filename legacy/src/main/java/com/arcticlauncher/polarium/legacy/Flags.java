package com.arcticlauncher.polarium.legacy;

/** The switches, all on unless a JVM flag says otherwise: -Dpolarium.terrain=false and so on. */
public final class Flags {
	/** The terrain visibility walk without per-chunk garbage. */
	public static final boolean TERRAIN = on("terrain");

	/** Chunk sections drawn region by region (a few large calls instead of four per section). */
	public static final boolean REGIONS = on("regions");

	/** With "Use VBOs" on: region batches drawn from shared vertex buffers with glMultiDrawArrays (see {@link VboRegions}). */
	public static final boolean VBO_REGIONS = on("vboregions");

	/** Only rebuilds of already built sections next to the camera are done on the render thread, and only about a millisecond of them per frame. */
	public static final boolean ASYNC_NEAR = on("asyncnear");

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

	/** Check every terrain walk against the game's own (slow; for tests). */
	public static final boolean TERRAIN_VERIFY = "true".equalsIgnoreCase(System.getProperty("polarium.terrain.verify"));

	private Flags() {
	}

	private static boolean on(String name) {
		return !"false".equalsIgnoreCase(System.getProperty("polarium." + name));
	}

	public static String describe() {
		return "terrain=" + TERRAIN + " regions=" + REGIONS + " vboregions=" + VBO_REGIONS
				+ " asyncnear=" + ASYNC_NEAR + " clouds=" + CLOUDS + " entities=" + ENTITIES + " openfaces=" + OPEN_FACES
				+ " look=" + LOOK + " packurls=" + PACK_URLS + " heldkeys=" + HELD_KEYS;
	}
}
