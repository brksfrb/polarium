//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.ActiveChestLids;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.TrappedChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChestBlock.class)
abstract class ChestBlockTickerMixin {
	@Inject(method = "getTicker", at = @At("HEAD"), cancellable = true)
	private <T extends BlockEntity> void polarium$sleepClosedChestTicker(
			Level level, BlockState state, BlockEntityType<T> type,
			CallbackInfoReturnable<@Nullable BlockEntityTicker<T>> cir) {
		if (ActiveChestLids.enabled() && level.isClientSide()) {
			Class<?> cls = this.getClass();
			if (cls == ChestBlock.class || cls == TrappedChestBlock.class) {
				cir.setReturnValue(null);
			}
		}
	}
}
//#endif
