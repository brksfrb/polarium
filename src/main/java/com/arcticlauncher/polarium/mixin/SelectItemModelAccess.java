//#if MC >= 1.21.11
package com.arcticlauncher.polarium.mixin;

import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.client.renderer.item.properties.select.SelectItemModelProperty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a select item model chooses by, and between (see ItemModels): accessors, so they're found under 1.21.11's runtime names too. */
@Mixin(SelectItemModel.class)
public interface SelectItemModelAccess {
	@Accessor("property")
	SelectItemModelProperty<?> polarium$property();

	@Accessor("models")
	SelectItemModel.ModelSelector<?> polarium$models();
}
//#endif
