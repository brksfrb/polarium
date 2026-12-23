//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.gpu.GpuChests;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Routes closed vanilla chests (single, double, trapped, ender, xmas)
 * straight into {@link GpuChests}, bypassing per-chest render state allocation,
 * neighbor combining, light recomputation, and PoseStack submission on both
 * Vanilla and Sodium.
 *
 * <p>Uses {@code @WrapMethod} (zero {@code CallbackInfoReturnable} allocation)
 * at priority 500 so closed chests short-circuit before EntityCulling's
 * per-block-entity AABB frustum check.
 */
@Mixin(value = BlockEntityRenderDispatcher.class, priority = 500)
abstract class BlockEntityRenderDispatcherMixin {
	@WrapMethod(method = "tryExtractRenderState")
	private <E extends BlockEntity, S extends BlockEntityRenderState> @Nullable S polarium$takeClosedChest(
			E blockEntity, float partialTick, ModelFeatureRenderer.@Nullable CrumblingOverlay breakProgress,
			boolean ignored, Operation<@Nullable S> original) {
		if (breakProgress == null
				&& GpuChests.tryCollect(blockEntity, partialTick, (BlockEntityRenderDispatcher) (Object) this)) {
			return null;
		}
		return original.call(blockEntity, partialTick, breakProgress, ignored);
	}
}
//#endif
