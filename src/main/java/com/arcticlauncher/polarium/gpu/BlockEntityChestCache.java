//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/** Per-BlockEntity cached static chest metadata and light (added to BlockEntity by a mixin). */
public interface BlockEntityChestCache {
	@Nullable BlockState polarium$chestState();
	void polarium$chestState(@Nullable BlockState state);

	int polarium$chestMeta();
	void polarium$chestMeta(int meta);

	int polarium$chestLight();
	void polarium$chestLight(int light);

	int polarium$chestLightTick();
	void polarium$chestLightTick(int tick);

	@Nullable BlockEntity polarium$chestPartner();
	void polarium$chestPartner(@Nullable BlockEntity partner);
}
//#endif
