//#if MC < 1.21.2
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.ParallelTicks;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Before 1.21.2 every entity's tick notes its steps in the level's one profiler, which (while a
 * profile is being taken: the F3 pie chart, F3+L) keeps its place in a list only one thread may
 * change. Players ticked on the helper threads ({@link ParallelTicks}) get the profiler that notes
 * nothing; their time shows up under the tick of the level's entities as a whole. From 1.21.2 on the
 * game's profiler is one per thread.
 */
@Mixin(Level.class)
abstract class LevelProfilerMixin {
	@WrapMethod(method = "getProfiler")
	private ProfilerFiller polarium$noneOnHelpers(Operation<ProfilerFiller> profiler) {
		return ParallelTicks.deferring() ? InactiveProfiler.INSTANCE : profiler.call();
	}
}
//#endif
