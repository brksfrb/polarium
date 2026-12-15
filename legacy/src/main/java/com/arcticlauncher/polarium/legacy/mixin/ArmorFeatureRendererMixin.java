package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.ArcticCompat;
import com.arcticlauncher.polarium.legacy.ArmorBatcher;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import com.arcticlauncher.polarium.legacy.Flags;
import com.mojang.blaze3d.platform.GlStateManager;
import java.util.EnumMap;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.feature.ArmorFeatureRenderer;
import net.minecraft.client.render.entity.model.BiPedModel;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ArmorFeatureRenderer.class)
abstract class ArmorFeatureRendererMixin<T extends EntityModel> {
	@Unique
	private static final EnumMap<ArmorItem.Material, Identifier[]> POLARIUM$TEXTURES =
			new EnumMap<ArmorItem.Material, Identifier[]>(ArmorItem.Material.class);

	static {
		for (ArmorItem.Material mat : ArmorItem.Material.values()) {
			String name = mat.getName();
			POLARIUM$TEXTURES.put(mat, new Identifier[] {
					new Identifier("textures/models/armor/" + name + "_layer_1.png"),
					new Identifier("textures/models/armor/" + name + "_layer_2.png"),
					new Identifier("textures/models/armor/" + name + "_layer_1_overlay.png"),
					new Identifier("textures/models/armor/" + name + "_layer_2_overlay.png")
			});
		}
	}

	@Shadow @Final protected static Identifier GLINT_TEXTURE;
	@Shadow protected T secondLayer;
	@Shadow protected T firstLayer;
	@Shadow @Final private LivingEntityRenderer<?> renderer;
	@Shadow private boolean ignoreGlint;
	@Shadow public abstract boolean combineTextures();

	@Shadow public abstract ItemStack getSlot(LivingEntity entity, int slot);
	@Shadow private void renderFeature(LivingEntity entity, float a, float b, float c, float d, float e, float f, float g, int slot) {
		throw new AssertionError();
	}

	@Unique
	private static Identifier polarium$armorTexture(ArmorItem item, boolean secondLayer, String overlay) {
		Identifier[] arr = POLARIUM$TEXTURES.get(item.getMaterial());
		if (arr == null) return null;
		int idx = (secondLayer ? 1 : 0) + (overlay != null && "overlay".equals(overlay) ? 2 : 0);
		if (overlay != null && !"overlay".equals(overlay)) return null;
		return arr[idx];
	}

	@Inject(method = "getArmorTexture(Lnet/minecraft/item/ArmorItem;ZLjava/lang/String;)Lnet/minecraft/util/Identifier;",
			at = @At("HEAD"), cancellable = true)
	private void polarium$cachedArmorTexture(ArmorItem item, boolean secondLayer, String overlay,
			CallbackInfoReturnable<Identifier> cir) {
		if (!Flags.ARMOR || item == null) return;
		Identifier id = polarium$armorTexture(item, secondLayer, overlay);
		if (id != null) cir.setReturnValue(id);
	}

	@Unique
	private static void polarium$setFirstLayerVisibility(BiPedModel m, boolean head, boolean chest, boolean boots) {
		m.setVisible(false);
		if (head) { m.head.visible = true; m.hat.visible = true; }
		if (chest) { m.body.visible = true; m.rightArm.visible = true; m.leftArm.visible = true; }
		if (boots) { m.rightLeg.visible = true; m.leftLeg.visible = true; }
	}

	@Inject(method = "render(Lnet/minecraft/entity/LivingEntity;FFFFFFF)V", at = @At("HEAD"), cancellable = true)
	private void polarium$fastRenderArmor(LivingEntity entity, float limbAngle, float limbDistance,
			float tickDelta, float age, float headYaw, float headPitch, float scale, CallbackInfo ci) {
		if (!Flags.ARMOR) return;
		ItemStack s4 = this.getSlot(entity, 4);
		ItemStack s3 = this.getSlot(entity, 3);
		ItemStack s2 = this.getSlot(entity, 2);
		ItemStack s1 = this.getSlot(entity, 1);
		if (s4 == null && s3 == null && s2 == null && s1 == null) {
			ci.cancel();
			return;
		}
		ArmorItem a4 = (s4 != null && s4.getItem() instanceof ArmorItem) ? (ArmorItem) s4.getItem() : null;
		ArmorItem a3 = (s3 != null && s3.getItem() instanceof ArmorItem) ? (ArmorItem) s3.getItem() : null;
		ArmorItem a2 = (s2 != null && s2.getItem() instanceof ArmorItem) ? (ArmorItem) s2.getItem() : null;
		ArmorItem a1 = (s1 != null && s1.getItem() instanceof ArmorItem) ? (ArmorItem) s1.getItem() : null;
		if (a4 == null && a3 == null && a2 == null && a1 == null) {
			ci.cancel();
			return;
		}
		if (!(this.firstLayer instanceof BiPedModel) || !(this.secondLayer instanceof BiPedModel)) return;
		BiPedModel first = (BiPedModel) this.firstLayer;
		BiPedModel second = (BiPedModel) this.secondLayer;

		boolean l4 = a4 != null && a4.getMaterial() == ArmorItem.Material.LEATHER;
		boolean l3 = a3 != null && a3.getMaterial() == ArmorItem.Material.LEATHER;
		boolean l2 = a2 != null && a2.getMaterial() == ArmorItem.Material.LEATHER;
		boolean l1 = a1 != null && a1.getMaterial() == ArmorItem.Material.LEATHER;

		// Respect Arctic Client's Armor Hider (local player) and Mob Size (non-players).
		boolean arcticSkipBatch = ArcticCompat.isArcticPresent()
				&& (entity == MinecraftClient.getInstance().player
						|| (!(entity instanceof PlayerEntity) && ArcticCompat.mobSizeOn()));
		// Cross-entity batched fast path for non-leather armor + glint inside renderEntities
		if (!arcticSkipBatch && Flags.ARMOR_BATCH && ArmorBatcher.hasEntityTransform() && !this.combineTextures()
				&& ArmorBatcher.canBatch(first) && ArmorBatcher.canBatch(second)) {
			EntityModel parent = this.renderer.getModel();
			boolean hasFirst = (a4 != null && !l4) || (a3 != null && !l3) || (a1 != null && !l1);
			boolean hasSecond = (a2 != null && !l2);
			if (hasFirst || hasSecond) {
				int lm = entity.isOnFire() ? 15728880 : entity.getLightmapCoordinates(tickDelta);
				float sneakY = entity.isSneaking() ? 0.2f : 0.0f;
				if (hasFirst) {
					first.copy(parent);
					first.animateModel(entity, limbAngle, limbDistance, tickDelta);
					first.setAngles(limbAngle, limbDistance, age, headYaw, headPitch, scale, entity);
					first.setVisible(true);
					if (a4 != null && !l4) {
						Identifier tex = polarium$armorTexture(a4, false, null);
						boolean g = !this.ignoreGlint && s4.hasEnchantmentGlint();
						ArmorBatcher.queuePart(tex, first.head, scale, sneakY, lm, g);
						ArmorBatcher.queuePart(tex, first.hat, scale, sneakY, lm, g);
					}
					if (a3 != null && !l3) {
						Identifier tex = polarium$armorTexture(a3, false, null);
						boolean g = !this.ignoreGlint && s3.hasEnchantmentGlint();
						ArmorBatcher.queuePart(tex, first.body, scale, sneakY, lm, g);
						ArmorBatcher.queuePart(tex, first.rightArm, scale, sneakY, lm, g);
						ArmorBatcher.queuePart(tex, first.leftArm, scale, sneakY, lm, g);
					}
					if (a1 != null && !l1) {
						Identifier tex = polarium$armorTexture(a1, false, null);
						boolean g = !this.ignoreGlint && s1.hasEnchantmentGlint();
						ArmorBatcher.queuePart(tex, first.rightLeg, scale, sneakY, lm, g);
						ArmorBatcher.queuePart(tex, first.leftLeg, scale, sneakY, lm, g);
					}
				}
				if (hasSecond) {
					second.copy(parent);
					second.animateModel(entity, limbAngle, limbDistance, tickDelta);
					second.setAngles(limbAngle, limbDistance, age, headYaw, headPitch, scale, entity);
					second.setVisible(true);
					Identifier tex = polarium$armorTexture(a2, true, null);
					boolean g = !this.ignoreGlint && s2.hasEnchantmentGlint();
					ArmorBatcher.queuePart(tex, second.body, scale, sneakY, lm, g);
					ArmorBatcher.queuePart(tex, second.rightLeg, scale, sneakY, lm, g);
					ArmorBatcher.queuePart(tex, second.leftLeg, scale, sneakY, lm, g);
				}
			}
			// Render any dyed leather pieces immediately via vanilla path
			if (l4) this.renderFeature(entity, limbAngle, limbDistance, tickDelta, age, headYaw, headPitch, scale, 4);
			if (l3) this.renderFeature(entity, limbAngle, limbDistance, tickDelta, age, headYaw, headPitch, scale, 3);
			if (l2) this.renderFeature(entity, limbAngle, limbDistance, tickDelta, age, headYaw, headPitch, scale, 2);
			if (l1) this.renderFeature(entity, limbAngle, limbDistance, tickDelta, age, headYaw, headPitch, scale, 1);
			ci.cancel();
			return;
		}

		// Immediate fallback (e.g. inventory GUI, dyed leather, or -Dpolarium.armorBatch=false)
		if (l4 || l3 || l2 || l1) return;

		EntityModel parent = this.renderer.getModel();
		boolean hasFirst = (a4 != null || a3 != null || a1 != null);
		if (hasFirst) {
			first.copy(parent);
			first.animateModel(entity, limbAngle, limbDistance, tickDelta);
			ArmorItem.Material m4 = a4 != null ? a4.getMaterial() : null;
			ArmorItem.Material m3 = a3 != null ? a3.getMaterial() : null;
			ArmorItem.Material m1 = a1 != null ? a1.getMaterial() : null;
			ArmorItem.Material common = m4 != null ? m4 : (m3 != null ? m3 : m1);
			boolean sameFirst = (m4 == null || m4 == common) && (m3 == null || m3 == common) && (m1 == null || m1 == common);
			if (sameFirst) {
				polarium$setFirstLayerVisibility(first, a4 != null, a3 != null, a1 != null);
				this.renderer.bindTexture(POLARIUM$TEXTURES.get(common)[0]);
				GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
				first.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
			} else {
				if (a4 != null) {
					polarium$setFirstLayerVisibility(first, true, false, false);
					this.renderer.bindTexture(POLARIUM$TEXTURES.get(m4)[0]);
					GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
					first.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
				}
				if (a3 != null) {
					polarium$setFirstLayerVisibility(first, false, true, false);
					this.renderer.bindTexture(POLARIUM$TEXTURES.get(m3)[0]);
					GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
					first.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
				}
				if (a1 != null) {
					polarium$setFirstLayerVisibility(first, false, false, true);
					this.renderer.bindTexture(POLARIUM$TEXTURES.get(m1)[0]);
					GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
					first.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
				}
			}
		}
		if (a2 != null) {
			second.copy(parent);
			second.animateModel(entity, limbAngle, limbDistance, tickDelta);
			second.setVisible(false);
			second.body.visible = true;
			second.rightLeg.visible = true;
			second.leftLeg.visible = true;
			this.renderer.bindTexture(POLARIUM$TEXTURES.get(a2.getMaterial())[1]);
			GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
			second.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
		}
		if (!this.ignoreGlint) {
			boolean g4 = a4 != null && s4.hasEnchantmentGlint();
			boolean g3 = a3 != null && s3.hasEnchantmentGlint();
			boolean g2 = a2 != null && s2.hasEnchantmentGlint();
			boolean g1 = a1 != null && s1.hasEnchantmentGlint();
			if (g4 || g3 || g2 || g1) {
				boolean gFirst = g4 || g3 || g1;
				if (gFirst) polarium$setFirstLayerVisibility(first, g4, g3, g1);
				float f = (float) entity.ticksAlive + tickDelta;
				this.renderer.bindTexture(GLINT_TEXTURE);
				GlStateManager.enableBlend();
				GlStateManager.depthFunc(514);
				GlStateManager.depthMask(false);
				GlStateManager.disableLighting();
				GlStateManager.blendFunc(768, 1);
				GlStateManager.color(0.38f, 0.19f, 0.608f, 1.0f);
				for (int pass = 0; pass < 2; pass++) {
					GlStateManager.matrixMode(5890);
					GlStateManager.loadIdentity();
					GlStateManager.scale(0.33333334f, 0.33333334f, 0.33333334f);
					GlStateManager.rotate(30.0f - (float) pass * 60.0f, 0.0f, 0.0f, 1.0f);
					GlStateManager.translate(0.0f, f * (0.001f + (float) pass * 0.003f) * 20.0f, 0.0f);
					GlStateManager.matrixMode(5888);
					if (gFirst) first.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
					if (g2) second.render(entity, limbAngle, limbDistance, age, headYaw, headPitch, scale);
				}
				GlStateManager.matrixMode(5890);
				GlStateManager.loadIdentity();
				GlStateManager.matrixMode(5888);
				GlStateManager.enableLighting();
				GlStateManager.depthMask(true);
				GlStateManager.depthFunc(515);
				GlStateManager.disableBlend();
				GlStateManager.color(1.0f, 1.0f, 1.0f, 1.0f);
			}
		}
		ci.cancel();
	}
}
