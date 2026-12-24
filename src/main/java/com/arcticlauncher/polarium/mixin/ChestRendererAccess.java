//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.renderer.MultiblockChestResources;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChestRenderer.class)
public interface ChestRendererAccess {
	@Accessor("models")
	MultiblockChestResources<ChestModel> polarium$models();

	@Accessor("sprites")
	SpriteGetter polarium$sprites();

	@Accessor("xmasTextures")
	boolean polarium$xmasTextures();
}
//#endif
