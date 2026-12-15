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

	@Accessor("itemTransform")
	ItemTransform polarium$itemTransform();

	@Accessor("localTransform")
	Matrix4f polarium$localTransform();

	@Accessor("foilType")
	ItemStackRenderState.FoilType polarium$foilType();

	@Accessor("tintLayers")
	@Nullable IntList polarium$tintLayers();

	@Accessor("specialRenderer")
	@Nullable SpecialModelRenderer<Object> polarium$specialRenderer();

	@Accessor("extents")
	java.util.function.Supplier<org.joml.Vector3fc[]> polarium$extents();
}
