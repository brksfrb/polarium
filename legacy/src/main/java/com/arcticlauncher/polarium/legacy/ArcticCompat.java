package com.arcticlauncher.polarium.legacy;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/**
 * Runtime compatibility checks for Arctic Client's 1.8.9/1.12.2 visual features
 * (Fancy smooth font, Armor Hider, Mob Size) with zero compile-time dependency.
 * Every lookup is resolved once at class load; when Arctic Client is absent
 * all methods collapse to constant-false checks.
 */
public final class ArcticCompat {
	private static final MethodHandle SMOOTH_FONT_ON;
	private static final MethodHandle ARCTIC_CONFIG;
	private static final Field MOB_SIZE_FIELD;
	private static final boolean ARCTIC_PRESENT;

	static {
		MethodHandle smoothOn = null;
		MethodHandle configGetter = null;
		Field mobSize = null;
		boolean present = false;
		MethodHandles.Lookup lookup = MethodHandles.publicLookup();
		try {
			Class<?> smooth = Class.forName("com.arcticlauncher.legacy.LegacySmoothFont");
			smoothOn = lookup.findStatic(smooth, "on", MethodType.methodType(boolean.class));
			present = true;
		} catch (Throwable ignored) {
		}
		try {
			Class<?> client = Class.forName("com.arcticlauncher.client.ArcticClient");
			Class<?> cfg = Class.forName("com.arcticlauncher.client.config.ClientConfig");
			configGetter = lookup.findStatic(client, "config", MethodType.methodType(cfg));
			mobSize = cfg.getField("mobSize");
			present = true;
		} catch (Throwable ignored) {
		}
		SMOOTH_FONT_ON = smoothOn;
		ARCTIC_CONFIG = configGetter;
		MOB_SIZE_FIELD = mobSize;
		ARCTIC_PRESENT = present;
	}

	private ArcticCompat() {}

	/** True while Arctic Client's Fancy smooth font (Inter) is enabled at runtime. */
	public static boolean smoothFontOn() {
		MethodHandle mh = SMOOTH_FONT_ON;
		if (mh == null) return false;
		try {
			return (boolean) mh.invokeExact();
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** True when Arctic Client is loaded alongside Polarium. */
	public static boolean isArcticPresent() {
		return ARCTIC_PRESENT;
	}

	/** True while Arctic Client's Mob Size scaling is enabled at runtime. */
	public static boolean mobSizeOn() {
		MethodHandle mh = ARCTIC_CONFIG;
		Field field = MOB_SIZE_FIELD;
		if (mh == null || field == null) return false;
		try {
			Object cfg = mh.invoke();
			return cfg != null && field.getBoolean(cfg);
		} catch (Throwable ignored) {
			return false;
		}
	}
}
