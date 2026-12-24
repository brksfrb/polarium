//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Client-side sleeping chest lid ticker.
 *
 * <p>In vanilla, every placed chest and ender chest registers a client-side
 * {@code BlockEntityTicker} that runs {@code lidAnimateTick} 20 times/sec even
 * when completely closed. In a mega-storage room with tens of thousands of
 * chests, {@code Level.tickBlockEntities} spends several milliseconds every
 * 50ms ticking idle lids, causing severe 1% low FPS drops.
 *
 * <p>Instead, closed vanilla chests register no client ticker and only wake
 * when {@code triggerEvent(1, openCount)} fires; once their lid finishes
 * closing ({@code openness == 0 && oOpenness == 0 && !shouldBeOpen}), they go
 * back to sleep. Disable with {@code -Dpolarium.sleepChests=false}.
 */
public final class ActiveChestLids {
	private static final boolean ON = !"false".equals(System.getProperty("polarium.sleepChests"));
	private static final IdentityHashMap<BlockEntity, Boolean> ACTIVE = new IdentityHashMap<>();
	private static @Nullable ClientLevel lastLevel;

	private ActiveChestLids() {}

	public static boolean enabled() {
		return ON;
	}

	public static boolean isEmpty() {
		return ACTIVE.isEmpty();
	}

	public static boolean isActive(BlockEntity be) {
		return !ACTIVE.isEmpty() && ACTIVE.containsKey(be);
	}

	public static void wake(BlockEntity be, boolean shouldBeOpen) {
		if (!ON) {
			return;
		}
		if (shouldBeOpen || ACTIVE.containsKey(be)) {
			ACTIVE.put(be, Boolean.valueOf(shouldBeOpen));
		}
	}

	public static void clear() {
		ACTIVE.clear();
		lastLevel = null;
	}

	public static void tick(ClientLevel level) {
		if (!ON) {
			return;
		}
		if (level != lastLevel) {
			ACTIVE.clear();
			lastLevel = level;
			return;
		}
		if (ACTIVE.isEmpty()) {
			return;
		}
		Iterator<Map.Entry<BlockEntity, Boolean>> it = ACTIVE.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<BlockEntity, Boolean> entry = it.next();
			BlockEntity be = entry.getKey();
			if (be.isRemoved() || be.getLevel() != level) {
				it.remove();
				continue;
			}
			if (be instanceof ChestBlockEntity chest) {
				ChestBlockEntity.lidAnimateTick(level, be.getBlockPos(), be.getBlockState(), chest);
			} else if (be instanceof EnderChestBlockEntity ender) {
				EnderChestBlockEntity.lidAnimateTick(level, be.getBlockPos(), be.getBlockState(), ender);
			} else {
				it.remove();
				continue;
			}
			if (!entry.getValue().booleanValue() && be instanceof LidBlockEntity lid
					&& lid.getOpenNess(0.0f) == 0.0f && lid.getOpenNess(1.0f) == 0.0f) {
				it.remove();
			}
		}
	}
}
//#endif
