package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.MixinsOn;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Set;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * {@link EntityRenderer#shouldRender} inflates the entity's culling box by
 * {@code 0.5} on every entity every frame, allocating a fresh {@link AABB}
 * solely to pass its six coordinates to {@link Frustum#isVisible(AABB)}.
 * When using vanilla {@link Frustum} (not a mod subclass such as shader
 * frustums, and when no other mod hooks {@code Frustum.isVisible}), compute
 * the inflated bounds in local primitives and call {@code cubeInFrustum}
 * directly with zero heap allocations. Uses {@code @WrapMethod} so the fast
 * path avoids allocating {@code CallbackInfoReturnable}.
 */
@Mixin(value = EntityRenderer.class, priority = 1100)
abstract class EntityRendererCullMixin<T extends Entity, S extends EntityRenderState> {
	@Shadow
	@Final
	protected EntityRenderDispatcher entityRenderDispatcher;

	@Shadow
	protected abstract boolean affectedByCulling(T entity);

	//#if MC >= 26.4
	@Shadow
	protected abstract AABB getBoundingBoxForCulling(T entity, float partialTick);
	//#else
	@Shadow
	protected abstract AABB getBoundingBoxForCulling(T entity);
	//#endif

	@Unique
	private static final boolean POLARIUM$DIRECT_FRUSTUM = polarium$canCallCubeDirectly();

	@Unique
	private static boolean polarium$canCallCubeDirectly() {
		Set<IMixinInfo> mixins = MixinsOn.of(Frustum.class.getName());
		if (mixins == null) {
			return false;
		}
		Set<String> watched = Set.of("isVisible");
		for (IMixinInfo mixin : mixins) {
			if ("polarium".equals(MixinsOn.mod(mixin))) {
				continue;
			}
			if (!MixinsOn.hooks(mixin, watched).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	//#if MC >= 26.4
	@WrapMethod(method = "shouldRender")
	private boolean polarium$shouldRenderZeroAlloc(T entity, Frustum frustum, double camX, double camY, double camZ,
			float partialTick, Operation<Boolean> original) {
		if (!POLARIUM$DIRECT_FRUSTUM || frustum.getClass() != Frustum.class) {
			boolean visible = original.call(entity, frustum, camX, camY, camZ, partialTick);
			return visible && polarium$allowTnt(entity);
		}
	//#else
	@WrapMethod(method = "shouldRender")
	private boolean polarium$shouldRenderZeroAlloc(T entity, Frustum frustum, double camX, double camY, double camZ,
			Operation<Boolean> original) {
		if (!POLARIUM$DIRECT_FRUSTUM || frustum.getClass() != Frustum.class) {
			boolean visible = original.call(entity, frustum, camX, camY, camZ);
			return visible && polarium$allowTnt(entity);
		}
	//#endif
		if (!entity.shouldRender(camX, camY, camZ)) {
			return false;
		}
		if (!this.affectedByCulling(entity)) {
			return polarium$allowTnt(entity);
		}
		//#if MC >= 26.4
		AABB raw = this.getBoundingBoxForCulling(entity, partialTick);
		//#else
		AABB raw = this.getBoundingBoxForCulling(entity);
		//#endif
		double minX = raw.minX - 0.5;
		double minY = raw.minY - 0.5;
		double minZ = raw.minZ - 0.5;
		double maxX = raw.maxX + 0.5;
		double maxY = raw.maxY + 0.5;
		double maxZ = raw.maxZ + 0.5;
		if (Double.isNaN(minX) || Double.isNaN(minY) || Double.isNaN(minZ)
				|| Double.isNaN(maxX) || Double.isNaN(maxY) || Double.isNaN(maxZ)
				|| (maxX - minX + (maxY - minY) + (maxZ - minZ)) / 3.0 == 0.0) {
			double ex = entity.getX();
			double ey = entity.getY();
			double ez = entity.getZ();
			minX = ex - 2.0;
			minY = ey - 2.0;
			minZ = ez - 2.0;
			maxX = ex + 2.0;
			maxY = ey + 2.0;
			maxZ = ez + 2.0;
		}
		FrustumAccess access = (FrustumAccess) frustum;
		int vis = access.polarium$cubeInFrustum(minX, minY, minZ, maxX, maxY, maxZ);
		if (vis == -2 || vis == -1) {
			return polarium$allowTnt(entity);
		}
		if (entity instanceof Leashable leashable) {
			Entity holder = leashable.getLeashHolder();
			if (holder != null) {
				EntityRenderer holderRenderer = this.entityRenderDispatcher.getRenderer(holder);
				//#if MC >= 26.4
				AABB holderBox = ((EntityRendererCullMixin) (Object) holderRenderer).getBoundingBoxForCulling(holder, partialTick);
				//#else
				AABB holderBox = ((EntityRendererCullMixin) (Object) holderRenderer).getBoundingBoxForCulling(holder);
				//#endif
				if (frustum.isVisible(holderBox)) {
					return true;
				}
				int both = access.polarium$cubeInFrustum(
						Math.min(minX, holderBox.minX), Math.min(minY, holderBox.minY), Math.min(minZ, holderBox.minZ),
						Math.max(maxX, holderBox.maxX), Math.max(maxY, holderBox.maxY), Math.max(maxZ, holderBox.maxZ));
				return both == -2 || both == -1;
			}
		}
		return false;
	}

	@Unique
	private static boolean polarium$allowTnt(Entity entity) {
		if (entity.getClass() == net.minecraft.world.entity.item.PrimedTnt.class) {
			net.minecraft.world.entity.item.PrimedTnt tnt = (net.minecraft.world.entity.item.PrimedTnt) entity;
			return com.arcticlauncher.polarium.TntThrottle.allowTntRender(tnt.getX(), tnt.getY(), tnt.getZ(), tnt.getFuse());
		}
		return true;
	}
}
