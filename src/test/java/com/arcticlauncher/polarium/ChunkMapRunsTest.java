package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

public class ChunkMapRunsTest {
	/** Paints the rectangles; every cell must be painted exactly once. */
	private static int[][] paint(int n, ChunkMapRuns.Colors colors, int[] rectCount) {
		int[][] out = new int[n][n];
		ChunkMapRuns.merge(n, colors, (x0, y0, x1, y1, color) -> {
			rectCount[0]++;
			assertTrue(x0 < x1 && y0 < y1 && x0 >= 0 && y0 >= 0 && x1 <= n && y1 <= n);
			for (int x = x0; x < x1; x++) {
				for (int y = y0; y < y1; y++) {
					assertEquals(0, out[x][y], "cell painted twice");
					out[x][y] = color;
				}
			}
		});
		return out;
	}

	private static void assertSame(int n, ChunkMapRuns.Colors colors) {
		int[][] out = paint(n, colors, new int[1]);
		for (int x = 0; x < n; x++) {
			for (int y = 0; y < n; y++) {
				assertEquals(colors.at(x, y), out[x][y], "cell " + x + "," + y);
			}
		}
	}

	@Test
	void randomGridsAreCoveredExactly() {
		Random random = new Random(1230);
		for (int round = 0; round < 300; round++) {
			int n = 1 + random.nextInt(20);
			int palette = 1 + random.nextInt(4);
			int[][] grid = new int[n][n];
			for (int[] column : grid) {
				for (int y = 0; y < n; y++) {
					column[y] = 0xFF000000 | (1 + random.nextInt(palette));
				}
			}
			assertSame(n, (x, y) -> grid[x][y]);
		}
	}

	@Test
	void sameColorIsOneRectangle() {
		int[] count = new int[1];
		paint(129, (x, y) -> 0xFF112233, count);
		assertEquals(1, count[0]);
	}

	@Test
	void concentricRingsStayFewForHugeViewDistance() {
		// Like a loading map: square rings of status colors around the center.
		int n = 1025;
		int c = n / 2;
		ChunkMapRuns.Colors rings = (x, y) -> 0xFF000000 | Math.min(11, Math.max(Math.abs(x - c), Math.abs(y - c)) / 45);
		int[] count = new int[1];
		int[][] out = paint(n, rings, count);
		assertTrue(count[0] < 100, "rectangles: " + count[0]);
		for (int x = 0; x < n; x += 7) {
			for (int y = 0; y < n; y += 5) {
				assertEquals(rings.at(x, y), out[x][y]);
			}
		}
	}

	@Test
	void emptyGridDrawsNothing() {
		int[] count = new int[1];
		ChunkMapRuns.merge(0, (x, y) -> 1, (a, b, c, d, e) -> count[0]++);
		assertEquals(0, count[0]);
	}
}
