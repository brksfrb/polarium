package com.arcticlauncher.polarium;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Collisions against other entities (during movement, interpolation, and pose
 * checks) search every entity in the nearby sections and test whether it can
 * be collided with (boats, shulkers, happy ghasts). With thousands of players
 * or TNT in a crowd that search dominates the client tick and returns nothing.
 * Only entities whose class overrides {@code canBeCollidedWith} can ever
 * answer yes, and only entities whose class overrides {@code canCollideWith}
 * can collide with anything else. When the client level holds none of the
 * former (tracked on tick start and on entity add), the search is skipped and
 * the answer is the same empty list.
 */
public final class CollidableEntities {
	// Looked up by name: the running game's names (see RuntimeNames).
	private static final String BE_COLLIDED = RuntimeNames.method("canBeCollidedWith", "net.minecraft.class_1297", "method_30948",
			"(Lnet/minecraft/class_1297;)Z");
	private static final String COLLIDE_WITH = RuntimeNames.method("canCollideWith", "net.minecraft.class_1297", "method_30949",
			"(Lnet/minecraft/class_1297;)Z");
	private static final ClassValue<Boolean> OVERRIDES_BE_COLLIDED = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			try {
				return type.getMethod(BE_COLLIDED, Entity.class).getDeclaringClass() != Entity.class;
			} catch (ReflectiveOperationException | LinkageError e) {
				// Can't tell: assume it may.
				return true;
			}
		}
	};
	private static final ClassValue<Boolean> OVERRIDES_COLLIDE_WITH = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			try {
				return type.getMethod(COLLIDE_WITH, Entity.class).getDeclaringClass() != Entity.class;
			} catch (ReflectiveOperationException | LinkageError e) {
				// Can't tell: assume it may.
				return true;
			}
		}
	};
	/** The client level has no entity that can be bumped into (as of the start of this tick / any add since). */
	private static volatile boolean none;

	private CollidableEntities() {}

	/** The level is about to tick its entities. */
	public static void update(Iterable<Entity> entities) {
		for (Entity entity : entities) {
			if (OVERRIDES_BE_COLLIDED.get(entity.getClass())) {
				none = false;
				return;
			}
		}
		none = true;
	}

	/** An entity was added to the client level: clear the empty flag immediately if it may be collidable. */
	public static void onAdded(@Nullable Entity entity) {
		if (none && entity != null && OVERRIDES_BE_COLLIDED.get(entity.getClass())) {
			none = false;
		}
	}

	/** Whether the search for things {@code entity} could bump into can be skipped: it would find nothing. */
	public static boolean skips(Level level, @Nullable Entity entity) {
		return none && level.isClientSide() && (entity == null || !OVERRIDES_COLLIDE_WITH.get(entity.getClass()));
	}

	/** Overload for {@link EntityGetter#getEntityCollisions}. */
	public static boolean skips(EntityGetter getter, @Nullable Entity entity) {
		return none && getter instanceof Level level && level.isClientSide()
				&& (entity == null || !OVERRIDES_COLLIDE_WITH.get(entity.getClass()));
	}
}
