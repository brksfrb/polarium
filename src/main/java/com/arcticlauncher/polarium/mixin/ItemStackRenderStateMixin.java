//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Caches single-layer {@link ItemStackRenderState#getModelBoundingBox()} by
 * {@code (extentsSupplier, itemTransform, leftHand)} when {@code localTransform}
 * is identity (the common case for dropped items and held weapons), avoiding
 * re-visiting every quad vertex on every dropped item every frame.
 */
@Mixin(ItemStackRenderState.class)
abstract class ItemStackRenderStateMixin {
	@Shadow
	private int activeLayerCount;

	@Shadow
	private ItemStackRenderState.LayerRenderState[] layers;

	@Shadow
	ItemDisplayContext displayContext;

	@Shadow
	private @Nullable AABB cachedModelBoundingBox;

	@Unique
	private static final boolean POLARIUM$CACHE_AABB = !"false".equals(System.getProperty("polarium.itemBoundsCache"));

	@Unique
	private static final int POLARIUM$MAX_ENTRIES = 1024;

	@Unique
	private static final Map<BoxKey, AABB> POLARIUM$BOXES = new HashMap<>(128);

	@Unique
	private static final BoxKey POLARIUM$PROBE = new BoxKey();

	@Unique
	private static final class BoxKey {
		Supplier<Vector3fc[]> extents;
		ItemTransform transform;
		boolean leftHand;
		int hash;

		void set(Supplier<Vector3fc[]> extents, ItemTransform transform, boolean leftHand) {
			this.extents = extents;
			this.transform = transform;
			this.leftHand = leftHand;
			this.hash = (System.identityHashCode(extents) * 31 + System.identityHashCode(transform)) * 31 + (leftHand ? 1 : 0);
		}

		BoxKey copy() {
			BoxKey k = new BoxKey();
			k.extents = this.extents;
			k.transform = this.transform;
			k.leftHand = this.leftHand;
			k.hash = this.hash;
			return k;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof BoxKey k && k.extents == extents && k.transform == transform && k.leftHand == leftHand;
		}
	}

	@WrapMethod(method = "getModelBoundingBox")
	private AABB polarium$cachedModelBoundingBox(Operation<AABB> original) {
		AABB existing = this.cachedModelBoundingBox;
		if (existing != null || !POLARIUM$CACHE_AABB || this.activeLayerCount != 1) {
			return existing != null ? existing : original.call();
		}
		ItemLayerRenderStateAccess layer = (ItemLayerRenderStateAccess) (Object) this.layers[0];
		Matrix4f local = layer.polarium$localTransform();
		if ((local.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) {
			return original.call();
		}
		Supplier<Vector3fc[]> extents = layer.polarium$extents();
		ItemTransform transform = layer.polarium$itemTransform();
		if (extents == null || transform == null) {
			return original.call();
		}
		boolean leftHand = this.displayContext != null && this.displayContext.leftHand();
		POLARIUM$PROBE.set(extents, transform, leftHand);
		AABB cached = POLARIUM$BOXES.get(POLARIUM$PROBE);
		if (cached != null) {
			this.cachedModelBoundingBox = cached;
			return cached;
		}
		AABB computed = original.call();
		if (POLARIUM$BOXES.size() >= POLARIUM$MAX_ENTRIES) {
			POLARIUM$BOXES.clear();
		}
		POLARIUM$BOXES.put(POLARIUM$PROBE.copy(), computed);
		return computed;
	}
}
//#endif
