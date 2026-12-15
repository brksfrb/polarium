package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ArmorBatcher;
import com.arcticlauncher.polarium.legacy.Flags;
import java.util.WeakHashMap;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.scoreboard.AbstractTeam;
import net.minecraft.scoreboard.Team;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityLabelMixin<T extends LivingEntity> {
	@Shadow protected abstract float method_5769(float prev, float cur, float tickDelta);

	@Unique
	private static final class CachedLabel {
		AbstractTeam team;
		String prefix;
		String suffix;
		String raw;
		String formatted;
	}

	@Unique
	private static final WeakHashMap<LivingEntity, CachedLabel> POLARIUM$LABELS =
			new WeakHashMap<LivingEntity, CachedLabel>(128);

	@Unique
	private static LivingEntity POLARIUM$LAST_ENTITY;

	@Inject(method = "render(Lnet/minecraft/entity/LivingEntity;DDDFF)V", at = @At("HEAD"))
	private void polarium$captureEntityTransform(T entity, double x, double y, double z,
			float yaw, float tickDelta, CallbackInfo ci) {
		if (!ArmorBatcher.isActive()) return;
		if (entity instanceof AbstractClientPlayerEntity
				&& !entity.isSleeping()
				&& entity.deathTime == 0
				&& !entity.hasVehicle()) {
			String name = entity.getTranslationKey();
			if (!"Dinnerbone".equals(name) && !"Grumm".equals(name)) {
				float bodyYaw = this.method_5769(entity.prevBodyYaw, entity.bodyYaw, tickDelta);
				ArmorBatcher.setEntityTransform(x, y, z, bodyYaw, 0.9375f);
				return;
			}
		}
		ArmorBatcher.clearEntityTransform();
	}

	@Inject(method = "render(Lnet/minecraft/entity/LivingEntity;DDDFF)V", at = @At("RETURN"))
	private void polarium$clearEntityTransform(T entity, double x, double y, double z,
			float yaw, float tickDelta, CallbackInfo ci) {
		ArmorBatcher.clearEntityTransform();
	}

	@Redirect(method = "method_10256(Lnet/minecraft/entity/LivingEntity;DDD)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/LivingEntity;getName()Lnet/minecraft/text/Text;"))
	private Text polarium$skipHoverText(LivingEntity entity) {
		if (!Flags.LABELS) return entity.getName();
		if (entity instanceof PlayerEntity || entity instanceof ArmorStandEntity) {
			POLARIUM$LAST_ENTITY = entity;
			return null;
		}
		POLARIUM$LAST_ENTITY = null;
		return entity.getName();
	}

	@Redirect(method = "method_10256(Lnet/minecraft/entity/LivingEntity;DDD)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/text/Text;asFormattedString()Ljava/lang/String;"))
	private String polarium$fastFormattedName(Text text) {
		LivingEntity entity = POLARIUM$LAST_ENTITY;
		if (text != null || entity == null) {
			return text.asFormattedString();
		}
		POLARIUM$LAST_ENTITY = null;
		String raw = entity.getTranslationKey();
		if (!(entity instanceof PlayerEntity)) {
			return raw;
		}
		AbstractTeam team = entity.getScoreboardTeam();
		String prefix = (team instanceof Team) ? ((Team) team).getPrefix() : null;
		String suffix = (team instanceof Team) ? ((Team) team).getSuffix() : null;
		CachedLabel entry = POLARIUM$LABELS.get(entity);
		if (entry != null && entry.team == team && entry.raw.equals(raw)
				&& (entry.prefix == prefix || (entry.prefix != null && entry.prefix.equals(prefix)))
				&& (entry.suffix == suffix || (entry.suffix != null && entry.suffix.equals(suffix)))) {
			return entry.formatted;
		}
		String decorated = Team.decorateName(team, raw);
		if (entry == null) {
			entry = new CachedLabel();
			POLARIUM$LABELS.put(entity, entry);
		}
		entry.team = team;
		entry.prefix = prefix;
		entry.suffix = suffix;
		entry.raw = raw;
		entry.formatted = decorated;
		return decorated;
	}
}
