//#if MC >= 1.21.11
package com.arcticlauncher.polarium.mixin;

import java.util.List;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.ItemModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The models a composite item model draws (see ItemModels): an accessor, so it's found under 1.21.11's runtime names too. */
@Mixin(CompositeModel.class)
public interface CompositeModelAccess {
	@Accessor("models")
	List<ItemModel> polarium$models();
}
//#endif
