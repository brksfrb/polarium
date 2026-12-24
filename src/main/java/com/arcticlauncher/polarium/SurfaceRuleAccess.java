//#if MC >= 1.21.11 && MC < 26.3
package com.arcticlauncher.polarium;

import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.jspecify.annotations.Nullable;

/** Zero-allocation indexed dispatch over {@code SurfaceRules.SurfaceRule} lists. */
public abstract class SurfaceRuleAccess extends SurfaceRules {
	private SurfaceRuleAccess() {}

	public static @Nullable BlockState applyAll(List<?> rules, int x, int y, int z) {
		for (int i = 0, n = rules.size(); i < n; i++) {
			BlockState state = ((SurfaceRule) rules.get(i)).tryApply(x, y, z);
			if (state != null) {
				return state;
			}
		}
		return null;
	}
}
//#endif
