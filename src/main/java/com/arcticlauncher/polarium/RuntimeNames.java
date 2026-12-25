package com.arcticlauncher.polarium;

/**
 * Names of the game's methods as the running game has them, for the few
 * places that look one up by name. 26.1 and later ship unobfuscated, so it's
 * the Mojang name; 1.21.11 runs under intermediary names (and under Mojang
 * names in a development run), so the intermediary name is mapped through
 * Fabric Loader. Class literals and mixin targets are remapped when the jar
 * is built; strings aren't, which is why these are needed.
 */
public final class RuntimeNames {
	private RuntimeNames() {}

	/**
	 * @param mojang the Mojang name (26.1 and later)
	 * @param owner the intermediary class that declares it ({@code net.minecraft.class_1297})
	 * @param intermediary the intermediary method name ({@code method_30948})
	 * @param descriptor its descriptor in intermediary names
	 */
	public static String method(String mojang, String owner, String intermediary, String descriptor) {
		//#if MC >= 26.1
		return mojang;
		//#else
		try {
			return net.fabricmc.loader.api.FabricLoader.getInstance().getMappingResolver().mapMethodName("intermediary", owner, intermediary, descriptor);
		} catch (RuntimeException | LinkageError e) {
			return intermediary;
		}
		//#endif
	}
}
