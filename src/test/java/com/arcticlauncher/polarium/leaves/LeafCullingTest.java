package com.arcticlauncher.polarium.leaves;

import static com.arcticlauncher.polarium.leaves.LeafCulling.LEAF;
import static com.arcticlauncher.polarium.leaves.LeafCulling.OPAQUE;
import static com.arcticlauncher.polarium.leaves.LeafCulling.OPEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class LeafCullingTest {
	/** A little world: everything not set is open (air). */
	private static final class World implements LeafCulling.Blocks {
		final Map<Long, Integer> blocks = new HashMap<>();
		int reads;

		World set(int kind, int x, int y, int z) {
			this.blocks.put(key(x, y, z), kind);
			return this;
		}

		/** A solid cube of leaves from (0,0,0) to (size-1,...). */
		World leafCube(int size) {
			for (int x = 0; x < size; x++) {
				for (int y = 0; y < size; y++) {
					for (int z = 0; z < size; z++) {
						set(LEAF, x, y, z);
					}
				}
			}
			return this;
		}

		@Override
		public int kindAt(int x, int y, int z) {
			this.reads++;
			return this.blocks.getOrDefault(key(x, y, z), OPEN);
		}

		static long key(int x, int y, int z) {
			return ((long) (x + 1000) << 40) | ((long) (y + 1000) << 20) | (z + 1000);
		}
	}

	private static boolean hidden(World w, int depth, int x, int y, int z, int dx, int dy, int dz) {
		return LeafCulling.hidden(w, x, y, z, dx, dy, dz, depth);
	}

	@Test
	void depthOneCullsEveryFaceBetweenTwoLeaves() {
		World w = new World().set(LEAF, 0, 0, 0).set(LEAF, 1, 0, 0);
		assertTrue(hidden(w, 1, 0, 0, 0, 1, 0, 0));
		assertTrue(hidden(w, 1, 1, 0, 0, -1, 0, 0));
	}

	@Test
	void depthTwoKeepsTheOuterTwoLayers() {
		// A row of 6 leaves along x: x=0..5. Faces pointing +x between neighbours.
		World w = new World();
		for (int x = 0; x < 6; x++) {
			w.set(LEAF, x, 0, 0);
		}
		// Face of x=0 towards +x: nothing behind it (x=-1 is air): outer layer, drawn.
		assertFalse(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		// x=1: one leaf behind it (x=0): hidden at depth 2.
		assertTrue(hidden(w, 2, 1, 0, 0, 1, 0, 0));
		assertTrue(hidden(w, 2, 4, 0, 0, 1, 0, 0));
		// x=5 has no leaf neighbour at +x: never touched.
		assertFalse(hidden(w, 2, 5, 0, 0, 1, 0, 0));
	}

	@Test
	void eachDepthNeedsThatManyLeavesBehindTheFace() {
		for (int depth = 1; depth <= 4; depth++) {
			for (int behind = 0; behind <= 5; behind++) {
				World w = new World();
				// leaves at x = -behind .. 1 : A is x=0, B is x=1, "behind" leaves at x=-1..-behind
				for (int x = -behind; x <= 1; x++) {
					w.set(LEAF, x, 0, 0);
				}
				assertEquals(behind >= depth - 1, hidden(w, depth, 0, 0, 0, 1, 0, 0), "depth " + depth + " behind " + behind);
			}
		}
	}

	@Test
	void works_in_every_direction() {
		int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
		World w = new World().leafCube(9);
		for (int[] d : dirs) {
			// Centre block: 4 leaves behind it and the neighbour in front.
			assertTrue(hidden(w, 4, 4, 4, 4, d[0], d[1], d[2]), "centre " + d[0] + d[1] + d[2]);
			// A face of the cube's outside layer: the neighbour is air.
			int x = 4 + 4 * d[0], y = 4 + 4 * d[1], z = 4 + 4 * d[2];
			assertFalse(hidden(w, 1, x, y, z, d[0], d[1], d[2]), "outside " + d[0] + d[1] + d[2]);
		}
	}

	@Test
	void interiorOfABigCanopyIsCulledOutsideShellIsKept() {
		World w = new World().leafCube(9);
		int shell = 0;
		int culled = 0;
		for (int x = 0; x < 9; x++) {
			for (int y = 0; y < 9; y++) {
				for (int z = 0; z < 9; z++) {
					boolean outer = x == 0 || y == 0 || z == 0 || x == 8 || y == 8 || z == 8;
					// +x face of every block
					if (x < 8) {
						boolean h = hidden(w, 2, x, y, z, 1, 0, 0);
						// Blocks on the x=0 layer have nothing behind them along x: kept at depth 2.
						assertEquals(x != 0, h, x + "," + y + "," + z);
						culled += h ? 1 : 0;
					}
					shell += outer ? 1 : 0;
				}
			}
		}
		assertTrue(culled > 0 && shell > 0);
	}

	@Test
	void faceTowardsAirOrANonLeafIsNeverCulled() {
		World w = new World().leafCube(5);
		// +x face of x=4 faces air.
		assertFalse(hidden(w, 1, 4, 2, 2, 1, 0, 0));
		// A non-leaf opaque block in front.
		w.set(OPAQUE, 5, 2, 2);
		assertFalse(hidden(w, 1, 4, 2, 2, 1, 0, 0));
		assertFalse(hidden(w, 4, 4, 2, 2, 1, 0, 0));
		// A non-leaf see-through block (glass, slab: OPEN) in front.
		w.set(OPEN, 5, 3, 3);
		assertFalse(hidden(w, 1, 4, 3, 3, 1, 0, 0));
	}

	@Test
	void theBlockWhoseFaceItIsMustBeALeaf() {
		World w = new World().set(OPAQUE, 0, 0, 0).set(LEAF, 1, 0, 0);
		assertFalse(hidden(w, 1, 0, 0, 0, 1, 0, 0));
		World air = new World().set(LEAF, 1, 0, 0);
		assertFalse(hidden(air, 1, 0, 0, 0, 1, 0, 0));
	}

	@Test
	void opaqueCubesBehindTheFaceHideIt() {
		// log(-1) leaf(0) leaf(1): at depth 2 the log counts like a leaf.
		World w = new World().set(OPAQUE, -1, 0, 0).set(LEAF, 0, 0, 0).set(LEAF, 1, 0, 0);
		assertTrue(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		// depth 3 needs a second block behind: air at -2
		assertFalse(hidden(w, 3, 0, 0, 0, 1, 0, 0));
		w.set(OPAQUE, -2, 0, 0);
		assertTrue(hidden(w, 3, 0, 0, 0, 1, 0, 0));
	}

	@Test
	void airOrSeeThroughBehindTheFaceKeepsIt() {
		World w = new World().set(LEAF, 0, 0, 0).set(LEAF, 1, 0, 0);
		// air behind A
		assertFalse(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		// a non-leaf, non-opaque block (OPEN) behind A is the same as air
		w.set(OPEN, -1, 0, 0);
		assertFalse(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		// Leaf behind: now hidden
		w.set(LEAF, -1, 0, 0);
		assertTrue(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		// A hole further back only matters at depth 3
		w.set(OPEN, -2, 0, 0);
		assertTrue(hidden(w, 2, 0, 0, 0, 1, 0, 0));
		assertFalse(hidden(w, 3, 0, 0, 0, 1, 0, 0));
	}

	@Test
	void positionsTheLookupCantReadCountAsOpen() {
		// Unloaded space answers OPEN: the face is drawn, nothing throws.
		LeafCulling.Blocks edge = (x, y, z) -> x >= 0 ? LEAF : OPEN;
		assertFalse(LeafCulling.hidden(edge, 0, 0, 0, 1, 0, 0, 2));
		assertTrue(LeafCulling.hidden(edge, 1, 0, 0, 1, 0, 0, 2));
	}

	@Test
	void fastLeavesAndOtherSkippedFacesStaySkipped() {
		World w = new World().leafCube(9);
		// The game already skips the face (Fast leaves): never drawn again.
		assertFalse(LeafCulling.draws(false, w, 0, 4, 4, 1, 0, 0, 2));
		assertFalse(LeafCulling.draws(false, w, 4, 4, 4, 1, 0, 0, 1));
		// The game draws it (Fancy): drawn on the outer layer, skipped deep inside.
		assertTrue(LeafCulling.draws(true, w, 0, 4, 4, 1, 0, 0, 2));
		assertFalse(LeafCulling.draws(true, w, 4, 4, 4, 1, 0, 0, 2));
		// Outside face drawn.
		assertTrue(LeafCulling.draws(true, w, 8, 4, 4, 1, 0, 0, 1));
	}

	@Test
	void aSkippedFaceNeedsNoLookups() {
		World w = new World();
		assertFalse(LeafCulling.draws(false, w, 0, 0, 0, 1, 0, 0, 3));
		assertEquals(0, w.reads);
	}

	@Test
	void walkStopsAtTheFirstOpenBlock() {
		World w = new World().set(LEAF, 0, 0, 0).set(LEAF, 1, 0, 0);
		LeafCulling.hidden(w, 0, 0, 0, 1, 0, 0, 4);
		// neighbour, A, then air behind A: three reads at most
		assertTrue(w.reads <= 3, "reads " + w.reads);
	}

	@Test
	void depthIsClampedToOneToFour() {
		assertEquals(1, LeafCulling.clampDepth(0));
		assertEquals(1, LeafCulling.clampDepth(-7));
		assertEquals(1, LeafCulling.clampDepth(Integer.MIN_VALUE));
		assertEquals(4, LeafCulling.clampDepth(5));
		assertEquals(4, LeafCulling.clampDepth(Integer.MAX_VALUE));
		for (int d = 1; d <= 4; d++) {
			assertEquals(d, LeafCulling.clampDepth(d));
		}
		// An out of range depth in the rule behaves as the clamped one.
		World w = new World();
		for (int x = -9; x <= 1; x++) {
			w.set(LEAF, x, 0, 0);
		}
		assertTrue(LeafCulling.hidden(w, 0, 0, 0, 1, 0, 0, 100));
		World four = new World();
		for (int x = -2; x <= 1; x++) {
			four.set(LEAF, x, 0, 0);
		}
		// depth 100 is depth 4: needs 3 behind A, and has only 2.
		assertFalse(LeafCulling.hidden(four, 0, 0, 0, 1, 0, 0, 100));
		assertTrue(LeafCulling.hidden(four, 0, 0, 0, 1, 0, 0, 3));
		// depth 0 or negative is depth 1.
		assertTrue(LeafCulling.hidden(new World().set(LEAF, 0, 0, 0).set(LEAF, 1, 0, 0), 0, 0, 0, 1, 0, 0, -3));
	}

	@Test
	void parsesDepthSafely() {
		assertEquals(2, LeafCulling.parseDepth(null));
		assertEquals(2, LeafCulling.parseDepth(""));
		assertEquals(2, LeafCulling.parseDepth("banana"));
		assertEquals(2, LeafCulling.parseDepth("NaN"));
		assertEquals(1, LeafCulling.parseDepth("1"));
		assertEquals(3, LeafCulling.parseDepth(" 3 "));
		assertEquals(4, LeafCulling.parseDepth("4"));
		assertEquals(4, LeafCulling.parseDepth("17"));
		assertEquals(4, LeafCulling.parseDepth("99999999999999999999"));
		assertEquals(1, LeafCulling.parseDepth("0"));
		assertEquals(1, LeafCulling.parseDepth("-5"));
		assertEquals(3, LeafCulling.parseDepth("3.0"));
		assertEquals(4, LeafCulling.parseDepth("Infinity"));
		assertEquals(1, LeafCulling.parseDepth("-Infinity"));
	}

	@Test
	void toggleIsOnUnlessSwitchedOffOrPolariumIsOff() {
		assertTrue(LeafSettings.switchedOn(null, null));
		assertTrue(LeafSettings.switchedOn("true", "false"));
		assertTrue(LeafSettings.switchedOn("garbage", null));
		assertFalse(LeafSettings.switchedOn("false", null));
		assertFalse(LeafSettings.switchedOn(" FALSE ", null));
		assertFalse(LeafSettings.switchedOn(null, "true"));
		assertFalse(LeafSettings.switchedOn("true", "true"));
	}

	@Test
	void otherLeafCullingModsAreFound() {
		assertEquals(null, LeafSettings.conflict(id -> false));
		assertEquals(null, LeafSettings.conflict(id -> id.equals("sodium") || id.equals("lithium")));
		Predicate<String> moreCulling = id -> id.equals("moreculling");
		assertEquals("moreculling", LeafSettings.conflict(moreCulling));
		assertEquals("cull-less-leaves", LeafSettings.conflict(id -> id.equals("cull-less-leaves")));
	}
}
