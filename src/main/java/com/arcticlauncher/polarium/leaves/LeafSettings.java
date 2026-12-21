package com.arcticlauncher.polarium.leaves;

import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code -Dpolarium.smartLeaves=false} turns smart leaf culling off; {@code -Dpolarium.leafCullingDepth=1..4}
 * (default 2) is how many outer layers of leaves keep their faces. {@code -Dpolarium.off=true} turns it off too.
 */
public final class LeafSettings {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");

	/** Mods that cull leaf faces themselves (Fabric mod ids); with one of them, Polarium leaves leaves alone. */
	static final List<String> OTHER_LEAF_CULLERS = List.of("cull-less-leaves", "cullless-leaves", "cullleaves", "cull-leaves",
			"cull-fewer-leaves", "cullfewerleaves", "moreculling", "more_culling", "leafculling", "leaf-culling", "smartleaves",
			"smart-leaves", "leavesculling", "leaves-culling", "fastleafdecay-culling");

	/** Leaf depth, 1 to 4. */
	public static final int DEPTH = LeafCulling.parseDepth(System.getProperty("polarium.leafCullingDepth"));

	private static volatile @Nullable Boolean active;

	private LeafSettings() {}

	static boolean switchedOn(@Nullable String smartLeaves, @Nullable String off) {
		return !"false".equalsIgnoreCase(trim(smartLeaves)) && !"true".equalsIgnoreCase(trim(off));
	}

	private static @Nullable String trim(@Nullable String value) {
		return value == null ? null : value.trim();
	}

	/** The first of the other leaf-culling mods that {@code loaded} says is present, else null. */
	static @Nullable String conflict(Predicate<String> loaded) {
		for (String id : OTHER_LEAF_CULLERS) {
			if (loaded.test(id)) {
				return id;
			}
		}
		return null;
	}

	/**
	 * Whether the vanilla chunk mesher's leaf faces are culled by Polarium: on unless switched off, another
	 * mod that culls leaves is loaded, or Sodium (which meshes chunks itself) is. Decided and logged once.
	 */
	public static boolean active() {
		Boolean known = active;
		if (known == null) {
			synchronized (LeafSettings.class) {
				known = active;
				if (known == null) {
					known = decide();
					active = known;
				}
			}
		}
		return known;
	}

	private static boolean decide() {
		if (!switchedOn(System.getProperty("polarium.smartLeaves"), System.getProperty("polarium.off"))) {
			return false;
		}
		Predicate<String> loaded = LeafSettings::isModLoaded;
		if (loaded.test("sodium")) {
			LOG.info("Polarium: smart leaf culling is off: Sodium builds the terrain meshes and keeps its own leaf faces");
			return false;
		}
		String other = conflict(loaded);
		if (other != null) {
			LOG.info("Polarium: smart leaf culling is off: {} already culls leaf faces", other);
			return false;
		}
		LOG.info("Polarium: smart leaf culling on (leaf depth {})", DEPTH);
		return true;
	}

	private static boolean isModLoaded(String id) {
		try {
			return FabricLoader.getInstance().isModLoaded(id);
		} catch (Throwable t) {
			return false;
		}
	}
}
