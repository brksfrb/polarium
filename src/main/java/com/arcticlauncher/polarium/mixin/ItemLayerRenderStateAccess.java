package com.arcticlauncher.polarium.mixin;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.List;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** One layer of an item's render state (see {@link ItemStackRenderStateAccess}). */
@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface ItemLayerRenderStateAccess {
	//#if MC >= 26.3
	@Accessor("quads")
	net.minecraft.client.resources.model.geometry.ItemQuads polarium$quads();
	//#else
	@Accessor("quads")
	List<BakedQuad> polarium$quads();
	//#endif

	//#if MC >= 26.1
	@Accessor("itemTransform")
	//#else
	@Accessor("transform")
	//#endif
	ItemTransform polarium$itemTransform();

	//#if MC >= 26.1
	@Accessor("localTransform")
	Matrix4f polarium$localTransform();
	//#endif

	@Accessor("foilType")
	ItemStackRenderState.FoilType polarium$foilType();

	//#if MC >= 26.1
	@Accessor("tintLayers")
	@Nullable IntList polarium$tintLayers();
	//#else
	@Accessor("tintLayers")
	int @Nullable [] polarium$tintLayers();
	//#endif

	@Accessor("specialRenderer")
	@Nullable SpecialModelRenderer<Object> polarium$specialRenderer();

	@Accessor("extents")
	java.util.function.Supplier<org.joml.Vector3fc[]> polarium$extents();
}
