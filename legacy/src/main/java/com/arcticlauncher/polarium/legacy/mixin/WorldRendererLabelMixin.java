package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ArmorBatcher;
import com.arcticlauncher.polarium.legacy.LabelBatcher;
import com.arcticlauncher.polarium.legacy.ShadowBatcher;
import net.minecraft.client.render.CameraView;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldRenderer.class)
abstract class WorldRendererLabelMixin {
	@Shadow @Final private EntityRenderDispatcher entityRenderDispatcher;

	@Inject(method = "renderEntities(Lnet/minecraft/entity/Entity;Lnet/minecraft/client/render/CameraView;F)V",
			at = @At("HEAD"))
	private void polarium$beginEntityBatches(Entity entity, CameraView camera, float tickDelta, CallbackInfo ci) {
		ArmorBatcher.begin();
		ShadowBatcher.begin();
		LabelBatcher.begin();
	}

	@Inject(method = "renderEntities(Lnet/minecraft/entity/Entity;Lnet/minecraft/client/render/CameraView;F)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;disableLightmap()V"))
	private void polarium$flushEntityBatches(Entity entity, CameraView camera, float tickDelta, CallbackInfo ci) {
		ArmorBatcher.flush(this.entityRenderDispatcher);
		ShadowBatcher.flush(this.entityRenderDispatcher);
		LabelBatcher.flush(this.entityRenderDispatcher);
	}
}
