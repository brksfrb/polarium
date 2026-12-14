//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Direct access to block/sky light probes so LightStates avoids allocating Vec3 + BlockPos per player per frame. */
@Mixin(EntityRenderer.class)
public interface EntityRendererLightCoordsAccess {
	@Invoker("getBlockLightLevel")
	int polarium$getBlockLightLevel(Entity entity, BlockPos pos);

	@Invoker("getSkyLightLevel")
	int polarium$getSkyLightLevel(Entity entity, BlockPos pos);
}
//#endif
