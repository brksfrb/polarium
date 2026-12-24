package com.arcticlauncher.polarium.gpu;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Optional zero-dependency bridge to EntityCulling's {@code Cullable} interface
 * on {@link Entity}. Direct GPU fast paths ({@link GpuFallingBlocks}, {@link GpuTnt})
 * bypass {@code LevelExtractor.extractEntity}, where EntityCulling normally clears
 * {@code outOfCamera}. Clearing it here (~2 ns, zero allocations) keeps EntityCulling
 * from skipping client-side gravity/physics ticks on visible falling blocks and TNT.
 */
final class GpuEntityCulling {
	private static final boolean ON_ENTITY;
	private static final @Nullable MethodHandle SET_OUT_OF_CAMERA;

	static {
		Class<?> cls = null;
		MethodHandle setOoc = null;
		try {
			cls = Class.forName("dev.tr7zw.entityculling.access.Cullable");
			setOoc = MethodHandles.publicLookup()
					.findVirtual(cls, "setOutOfCamera", MethodType.methodType(void.class, boolean.class))
					.asType(MethodType.methodType(void.class, Object.class, boolean.class));
		} catch (Throwable ignored) {
			cls = null;
			setOoc = null;
		}
		ON_ENTITY = cls != null && setOoc != null && cls.isAssignableFrom(Entity.class);
		SET_OUT_OF_CAMERA = setOoc;
	}

	private GpuEntityCulling() {}

	static void markVisible(Entity entity) {
		if (!ON_ENTITY) {
			return;
		}
		try {
			SET_OUT_OF_CAMERA.invokeExact((Object) entity, false);
		} catch (Throwable ignored) {
		}
	}
}
