package com.arcticlauncher.polarium.legacy;

/**
 * Off switches for every optimisation (-Dpolarium.<name>=false), so one jar gives before/after numbers.
 * Default is on; verification checks are off unless asked for (-Dpolarium.<name>.verify=true).
 */
public final class Flags {
	public static final boolean TERRAIN = on("terrain");
	public static final boolean TERRAIN_VERIFY = Boolean.getBoolean("polarium.terrain.verify");
	public static final boolean REGIONS = on("regions");
	public static final boolean CLOUDS = on("clouds");
	public static final boolean ENTITIES = on("entities");
	public static final boolean OPEN_FACES = on("openfaces");
	public static final boolean LOOK = on("look");
	public static final boolean PACK_URLS = on("packurls");
	public static final boolean HELD_KEYS = on("heldkeys");
	public static final boolean MESHER = on("mesher");
	public static final boolean CHUNK_CACHE = on("chunkCache");
	public static final boolean BIOME_COLORS = on("biomeColors");
	public static final boolean OCCLUSION = on("occlusion");
	public static final boolean LIGHT_ALLOC = on("lightAlloc");
	public static final boolean TEXT = on("text");
	public static final boolean LOOP = on("loop");
	public static final boolean ITEM_CACHE = on("itemCache");
	public static final boolean ARMOR = on("armor");
	public static final boolean LABELS = on("labels");
	public static final boolean ENTITY_LIGHT = on("entityLight");
	public static final boolean ARMOR_BATCH = on("armorBatch");
	public static final boolean SHADOW_BATCH = on("shadowBatch");
	public static final boolean LABEL_BATCH = on("labelBatch");
	public static final boolean GL_ERRORS = Boolean.getBoolean("polarium.glErrors");

	private Flags() {
	}

	private static boolean on(String name) {
		return !"false".equalsIgnoreCase(System.getProperty("polarium." + name));
	}

	public static String describe() {
		return "terrain=" + TERRAIN
				+ " regions=" + REGIONS
				+ " clouds=" + CLOUDS
				+ " entities=" + ENTITIES
				+ " openfaces=" + OPEN_FACES
				+ " mesher=" + MESHER
				+ " chunkCache=" + CHUNK_CACHE
				+ " biomeColors=" + BIOME_COLORS
				+ " occlusion=" + OCCLUSION
				+ " lightAlloc=" + LIGHT_ALLOC
				+ " text=" + TEXT + " loop=" + LOOP
				+ " itemCache=" + ITEM_CACHE
				+ " armor=" + ARMOR
				+ " labels=" + LABELS
				+ " entityLight=" + ENTITY_LIGHT
				+ " armorBatch=" + ARMOR_BATCH
				+ " shadowBatch=" + SHADOW_BATCH
				+ " labelBatch=" + LABEL_BATCH;
	}
}
