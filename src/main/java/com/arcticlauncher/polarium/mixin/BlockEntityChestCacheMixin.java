//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.BlockEntityChestCache;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockEntity.class)
abstract class BlockEntityChestCacheMixin implements BlockEntityChestCache {
	@Unique private @Nullable BlockState polarium$chestState;
	@Unique private int polarium$chestMeta;
	@Unique private int polarium$chestLight = -1;
	@Unique private int polarium$chestLightTick = Integer.MIN_VALUE;
	@Unique private @Nullable BlockEntity polarium$chestPartner;

	@Override public @Nullable BlockState polarium$chestState() { return polarium$chestState; }
	@Override public void polarium$chestState(@Nullable BlockState state) { polarium$chestState = state; }
	@Override public int polarium$chestMeta() { return polarium$chestMeta; }
	@Override public void polarium$chestMeta(int meta) { polarium$chestMeta = meta; }
	@Override public int polarium$chestLight() { return polarium$chestLight; }
	@Override public void polarium$chestLight(int light) { polarium$chestLight = light; }
	@Override public int polarium$chestLightTick() { return polarium$chestLightTick; }
	@Override public void polarium$chestLightTick(int tick) { polarium$chestLightTick = tick; }
	@Override public @Nullable BlockEntity polarium$chestPartner() { return polarium$chestPartner; }
	@Override public void polarium$chestPartner(@Nullable BlockEntity partner) { polarium$chestPartner = partner; }
}
//#endif
