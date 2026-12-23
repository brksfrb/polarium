//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.ActiveChestLids;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ClientLevelChestTickMixin {
	@Inject(method = "tickEntities", at = @At("TAIL"))
	private void polarium$tickActiveChestLids(CallbackInfo ci) {
		ActiveChestLids.tick((ClientLevel) (Object) this);
	}
}
//#endif
