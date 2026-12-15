package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates per-block-entity per-frame {@link Vec3#atCenterOf} allocation
 * inside {@link BlockEntityRenderer#shouldRender(BlockEntity, Vec3)} by
 * computing the exact same squared distance check in local primitives.
 */
@Mixin(BlockEntityRenderer.class)
interface BlockEntityCullMixin<T extends BlockEntity> {
	@Shadow
	int getViewDistance();

	@Redirect(method = "shouldRender", require = 0,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;atCenterOf(Lnet/minecraft/core/Vec3i;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 polarium$noAllocCenter(net.minecraft.core.Vec3i pos) {
		// Unused by the redirected closerThan below; return a constant sentinel without allocating.
		return Vec3.ZERO;
	}

	@Redirect(method = "shouldRender", require = 0,
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;closerThan(Lnet/minecraft/core/Position;D)Z"))
	private boolean polarium$closerThanZeroAlloc(Vec3 ignored, net.minecraft.core.Position cameraPos, double distance,
			T blockEntity, Vec3 cam) {
		BlockPos pos = blockEntity.getBlockPos();
		double dx = pos.getX() + 0.5 - cameraPos.x();
		double dy = pos.getY() + 0.5 - cameraPos.y();
		double dz = pos.getZ() + 0.5 - cameraPos.z();
		return dx * dx + dy * dy + dz * dz < distance * distance;
	}
}
