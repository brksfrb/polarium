package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import java.util.Collection;
import java.util.List;
import net.minecraft.util.collection.Weighting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/** Indexed loop over {@link List} in {@link Weighting#pick} to avoid iterator garbage per block model. */
@Mixin(Weighting.class)
abstract class WeightingMixin {
	/** @author Polarium @reason Avoid ArrayList$Itr allocation on every weighted block model lookup. */
	@Overwrite
	public static <T extends Weighting.Weight> T pick(Collection<T> pool, int totalWeight) {
		if (Flags.MESHER && pool instanceof List) {
			List<T> list = (List<T>) pool;
			for (int i = 0, n = list.size(); i < n; i++) {
				T item = list.get(i);
				totalWeight -= item.weight;
				if (totalWeight < 0) {
					return item;
				}
			}
			return null;
		}
		for (T item : pool) {
			totalWeight -= item.weight;
			if (totalWeight < 0) {
				return item;
			}
		}
		return null;
	}
}
