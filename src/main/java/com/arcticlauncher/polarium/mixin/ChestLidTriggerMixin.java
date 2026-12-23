//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.ActiveChestLids;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin({ChestBlockEntity.class, EnderChestBlockEntity.class})
abstract class ChestLidTriggerMixin {
	@Inject(method = "triggerEvent", at = @At("HEAD"))
	private void polarium$wakeChestLid(int id, int data, CallbackInfoReturnable<Boolean> cir) {
		if (id == 1 && ActiveChestLids.enabled()) {
			ActiveChestLids.wake((BlockEntity) (Object) this, data > 0);
		}
	}
}
//#endif
