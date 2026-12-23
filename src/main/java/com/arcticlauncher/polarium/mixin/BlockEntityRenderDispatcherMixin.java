//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.GpuChests;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Routes closed vanilla chests (single, double, trapped, ender, copper, xmas)
 * straight into {@link GpuChests}, bypassing per-chest render state allocation,
 * neighbor combining, light recomputation, and PoseStack submission on both
 * Vanilla and Sodium.
 */
@Mixin(value = BlockEntityRenderDispatcher.class, priority = 500)
abstract class BlockEntityRenderDispatcherMixin {
	@Shadow
	private Vec3 cameraPos;

	@Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
	private <E extends BlockEntity, S extends BlockEntityRenderState> void polarium$takeClosedChest(
			E blockEntity, float partialTick, ModelFeatureRenderer.@Nullable CrumblingOverlay breakProgress,
			boolean ignored, CallbackInfoReturnable<@Nullable S> cir) {
		if (breakProgress == null
				&& GpuChests.tryCollect(blockEntity, partialTick, cameraPos, (BlockEntityRenderDispatcher) (Object) this)) {
			cir.setReturnValue(null);
		}
	}
}
//#endif
