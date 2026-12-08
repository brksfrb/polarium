package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.ParallelTicks;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

/**
 * An entity keeps the block it stands in from the first time it's asked until it moves to another
 * block. While players tick in parallel ({@link ParallelTicks}), a player looking for someone to
 * push asks the players near it whether they can be pushed, which asks each for that block (is it a
 * ladder?): on another thread than the one ticking that player. Filling in the kept block from there
 * could put back the block the player has just left, or hand out the empty slot between the other
 * thread's clearing and filling it (a crash that turned parallel ticks off for the session). Asked
 * from another thread, the block is looked up and not kept; the entity's own thread keeps it as ever.
 */
@Mixin(Entity.class)
abstract class EntityInBlockStateMixin {
	//#if MC >= 1.20.5
	@WrapMethod(method = "getInBlockState")
	//#else
	@WrapMethod(method = "getFeetBlockState")
	//#endif
	private BlockState polarium$keptByItsOwnThread(Operation<BlockState> kept) {
		Entity self = (Entity) (Object) this;
		return ParallelTicks.foreign(self) ? self.level().getBlockState(self.blockPosition()) : kept.call();
	}
}
