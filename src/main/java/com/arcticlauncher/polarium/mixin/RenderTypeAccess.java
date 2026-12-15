//#if MC >= 26.4
package com.arcticlauncher.polarium.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Inspect a type without preparing textures or writing transforms on an extraction thread. */
@Mixin(RenderType.class)
public interface RenderTypeAccess {
	@Accessor("nonOitPipeline")
	RenderPipeline polarium$pipeline();

	@Accessor("state")
	RenderSetup polarium$state();
}
//#endif
