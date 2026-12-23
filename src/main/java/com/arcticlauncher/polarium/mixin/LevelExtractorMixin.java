//#if MC >= 26.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.ParallelExtract;
import com.arcticlauncher.polarium.gpu.GpuFallingBlocks;
import com.arcticlauncher.polarium.gpu.GpuTnt;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The game's {@code extractVisibleEntities}, with the per-entity work spread
 * over threads: which entities are visible, then their render states, are
 * worked out on several threads (only for renderers known to be safe, see
 * {@link ParallelExtract}); everything with side effects stays on this
 * thread, and states are added in the game's order. Also routes visible
 * {@link PrimedTnt} straight to {@link GpuTnt} on both paths (zero cap, one
 * instanced GPU draw call).
 */
@Mixin(value = LevelExtractor.class, priority = 1500)
abstract class LevelExtractorMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	@Final
	private LevelRenderer levelRenderer;

	@Shadow
	private ClientLevel level;

	@org.spongepowered.asm.mixin.Unique
	private final List<Entity> polarium$entities = new ArrayList<>();

	//#if MC >= 26.3
	@Shadow
	public abstract boolean isEntityVisible(Entity entity, Frustum frustum, double camX, double camY, double camZ, float partialTicks,
			long chunkFadeDuration);
	//#else
	@Shadow
	public abstract boolean isEntityVisible(Entity entity, Frustum frustum, double camX, double camY, double camZ);
	//#endif

	@Shadow
	protected abstract EntityRenderState extractEntity(Entity entity, float partialTicks);

	@Inject(method = "extractVisibleEntities", at = @At("HEAD"), cancellable = true)
	private void polarium$parallel(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
		Vec3 cameraPos = camera.position();
		double camX = cameraPos.x();
		double camY = cameraPos.y();
		double camZ = cameraPos.z();
		float running = deltaTracker.getGameTimeDeltaPartialTick(true);
		EntityRenderDispatcher dispatcher = this.levelRenderer.entityRenderDispatcher();
		GpuTnt.beginFrame(camX, camY, camZ, running, dispatcher);
		GpuFallingBlocks.beginFrame(camX, camY, camZ, running, dispatcher);
		com.arcticlauncher.polarium.gpu.GpuChests.beginFrame(camX, camY, camZ, frustum);
		if (!ParallelExtract.enabled()) {
			return;
		}
		com.arcticlauncher.polarium.Timeline.start(com.arcticlauncher.polarium.Timeline.Step.EXTRACT_ENTITIES);
		TickRateManager tickRateManager = this.minecraft.level.tickRateManager();
		Entity.setViewScale(
				Math.clamp(this.minecraft.options.getEffectiveRenderDistance() / 8.0, 1.0, 2.5) * this.minecraft.options.entityDistanceScaling().get());
		List<Entity> all = this.polarium$entities;
		all.clear();
		for (Entity entity : this.level.entitiesForRendering()) {
			all.add(entity);
		}
		com.arcticlauncher.polarium.Workers.load(all.size());
		// The same for every entity but those the tick rate freezes.
		float frozen = deltaTracker.getGameTimeDeltaPartialTick(false);
		Entity cameraEntity = camera.entity();
		boolean detached = camera.isDetached();
		boolean sleeping = cameraEntity instanceof LivingEntity living && living.isSleeping();
		//#if MC >= 26.3
		// 26.3 checks each entity at its own partial tick, and lets a section's fade-in decide too.
		long chunkFadeDuration = net.minecraft.util.Util.toMillis(this.minecraft.options.chunkSectionFadeInTime().get());
		ParallelExtract.extractLevel(all, dispatcher,
				e -> this.isEntityVisible(e, frustum, camX, camY, camZ, tickRateManager.isEntityFrozen(e) ? frozen : running, chunkFadeDuration)
						&& !(e.getClass() == PrimedTnt.class && GpuTnt.tryCollect((PrimedTnt) e))
						&& !(e.getClass() == FallingBlockEntity.class && GpuFallingBlocks.tryCollect((FallingBlockEntity) e)),
		//#else
		ParallelExtract.extractLevel(all, dispatcher,
				e -> this.isEntityVisible(e, frustum, camX, camY, camZ)
						&& !(e.getClass() == PrimedTnt.class && GpuTnt.tryCollect((PrimedTnt) e))
						&& !(e.getClass() == FallingBlockEntity.class && GpuFallingBlocks.tryCollect((FallingBlockEntity) e)),
		//#endif
				// The game's camera rules: not the camera's own entity in first person (unless asleep), no other local player.
				e -> (e != cameraEntity || detached || sleeping) && (!(e instanceof LocalPlayer) || cameraEntity == e),
				e -> tickRateManager.isEntityFrozen(e) ? frozen : running, this::extractEntity, output.entityRenderStates);
		// For the debug screen's entity count (the states land later; last frame's count).
		output.lastEntityRenderStateCount = ParallelExtract.lastDrawn();
		com.arcticlauncher.polarium.Timeline.end(com.arcticlauncher.polarium.Timeline.Step.EXTRACT_ENTITIES);
		ci.cancel();
	}

	/** When ParallelExtract is off (e.g. with Sodium/Fabric API), still route visible PrimedTnt directly to GpuTnt. */
	//#if MC >= 26.3
	@WrapOperation(method = "extractVisibleEntities",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"))
	private boolean polarium$takeTnt263(LevelExtractor self, Entity entity, Frustum frustum, double camX, double camY, double camZ,
			float partialTicks, long chunkFadeDuration, Operation<Boolean> original) {
		if (!original.call(self, entity, frustum, camX, camY, camZ, partialTicks, chunkFadeDuration)) {
			return false;
		}
		return !(entity.getClass() == PrimedTnt.class && GpuTnt.tryCollect((PrimedTnt) entity))
				&& !(entity.getClass() == FallingBlockEntity.class && GpuFallingBlocks.tryCollect((FallingBlockEntity) entity));
	}
	//#else
	@WrapOperation(method = "extractVisibleEntities",
			at = @At(value = "INVOKE",
					target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z"))
	private boolean polarium$takeTnt(LevelExtractor self, Entity entity, Frustum frustum, double camX, double camY, double camZ,
			Operation<Boolean> original) {
		if (!original.call(self, entity, frustum, camX, camY, camZ)) {
			return false;
		}
		return !(entity.getClass() == PrimedTnt.class && GpuTnt.tryCollect((PrimedTnt) entity))
				&& !(entity.getClass() == FallingBlockEntity.class && GpuFallingBlocks.tryCollect((FallingBlockEntity) entity));
	}
	//#endif
}
//#endif
