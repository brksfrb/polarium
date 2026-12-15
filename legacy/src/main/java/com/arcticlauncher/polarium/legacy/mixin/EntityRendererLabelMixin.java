package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.arcticlauncher.polarium.legacy.LabelBatcher;
import com.arcticlauncher.polarium.legacy.ShadowBatcher;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
abstract class EntityRendererLabelMixin<T extends Entity> {
	@Shadow @Final protected EntityRenderDispatcher dispatcher;
	@Shadow protected float shadowSize;

	@Shadow public abstract TextRenderer getFontRenderer();

	@Inject(method = "renderLabelIfPresent(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDDI)V",
			at = @At("HEAD"), cancellable = true)
	private void polarium$queueLabel(T entity, String text, double x, double y, double z, int maxDistance, CallbackInfo ci) {
		if (!Flags.LABEL_BATCH || !LabelBatcher.isActive()) return;
		double distSq = entity.squaredDistanceTo(this.dispatcher.field_11098);
		if (distSq > (double) (maxDistance * maxDistance)) {
			ci.cancel();
			return;
		}
		TextRenderer tr = this.getFontRenderer();
		if (!LabelBatcher.canBatch(tr, text)) return;
		LabelBatcher.queue(tr, x, y + (double) entity.height + 0.5, z, text);
		ci.cancel();
	}

	@Inject(method = "renderShadow(Lnet/minecraft/entity/Entity;DDDFF)V",
			at = @At("HEAD"), cancellable = true)
	private void polarium$queueShadow(Entity entity, double x, double y, double z,
			float shadowAlpha, float tickDelta, CallbackInfo ci) {
		if (!Flags.SHADOW_BATCH || !ShadowBatcher.isActive()) return;
		ShadowBatcher.queue(this.dispatcher.world, entity, x, y, z, this.shadowSize, shadowAlpha, tickDelta);
		ci.cancel();
	}
}
