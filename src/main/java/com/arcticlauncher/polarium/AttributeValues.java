//#if MC >= 1.20.5
package com.arcticlauncher.polarium;

import net.minecraft.world.entity.LivingEntity;

/**
 * A few attributes read for every entity every frame (its scale, how far
 * its name tag shows), kept per entity as values. Looking them up means a
 * map and an attribute object per entity, a frame; with thousands of players
 * that's a noticeable share of making their render states. They hardly ever
 * change: kept values are read again only after the entity's own
 * attributes changed (see {@link #version}).
 */
public final class AttributeValues {
	/** Kept values on an entity (added to LivingEntity by a mixin). */
	public interface Holder2 {
		long polarium$version();

		void polarium$version(long version);

		double polarium$nameDistance();

		double polarium$belowNameDistance();

		void polarium$nameDistances(double name, double belowName);

		long polarium$scaleVersion();

		float polarium$scale();

		void polarium$scale(float scale, long version);
	}

	/** Counts an attribute map's changes (added to AttributeMap by a mixin). */
	public interface Versioned {
		long polarium$version();
	}

	private AttributeValues() {}

	/**
	 * How many times this entity's attributes changed: values kept from
	 * another version are stale. Every change to a value goes through its
	 * map (AttributeInstance.setDirty), so one entity's changes don't make
	 * every other entity's kept values stale.
	 */
	public static long version(LivingEntity entity) {
		Object attributes = entity.getAttributes();
		// Not made yet: a mob's constructor asks for its scale (to size its box) before the
		// entity's own fields exist. -1 matches no kept value, so the game's own answer is used.
		return attributes == null ? -1L : ((Versioned) attributes).polarium$version();
	}
}
//#endif
