package com.arcticlauncher.polarium;

/**
 * Merges the cells of the loading screen's chunk map into as few rectangles as possible, so the
 * GUI render state gets a handful of fills instead of one per cell (its node search is quadratic
 * in the number of elements: crash 1230, 31 s on the render thread with a huge view distance).
 *
 * <p>Cells are in a square grid of {@code n * n}, {@code color(x, y)} is the cell's opaque color.
 * Neighbouring cells of the same color are joined into horizontal runs, and a run that has the same
 * extent and color in the next row is extended downwards. The rectangles are disjoint and cover
 * exactly the same cells with the same colors, so drawing them gives the same pixels as drawing
 * every cell (so draw order doesn't matter). No game classes, so it can be unit tested.
 */
public final class ChunkMapRuns {
	private ChunkMapRuns() {}

	/** Color of the cell in column {@code x}, row {@code y}. */
	@FunctionalInterface
	public interface Colors {
		int at(int x, int y);
	}

	/** A rectangle of cells: columns {@code x0..x1} and rows {@code y0..y1}, ends exclusive. */
	@FunctionalInterface
	public interface Sink {
		void rect(int x0, int y0, int x1, int y1, int color);
	}

	/** Calls {@code sink} with disjoint rectangles covering every cell of the {@code n * n} grid. */
	public static void merge(int n, Colors colors, Sink sink) {
		if (n <= 0) {
			return;
		}
		// Open rectangles (runs of the row above that may still grow down), sorted by x0.
		int[] px0 = new int[16];
		int[] px1 = new int[16];
		int[] pc = new int[16];
		int[] py0 = new int[16];
		int pn = 0;
		int[] cx0 = new int[16];
		int[] cx1 = new int[16];
		int[] cc = new int[16];
		int[] cy0 = new int[16];
		for (int y = 0; y < n; y++) {
			int cn = 0;
			int p = 0;
			int x = 0;
			while (x < n) {
				int color = colors.at(x, y);
				int start = x;
				do {
					x++;
				} while (x < n && colors.at(x, y) == color);
				// Open rectangles that start left of this run can't continue: close them.
				while (p < pn && px0[p] < start) {
					sink.rect(px0[p], py0[p], px1[p], y, pc[p]);
					p++;
				}
				int top = y;
				if (p < pn && px0[p] == start && px1[p] == x && pc[p] == color) {
					top = py0[p];
					p++;
				}
				if (cn == cx0.length) {
					cx0 = java.util.Arrays.copyOf(cx0, cn * 2);
					cx1 = java.util.Arrays.copyOf(cx1, cn * 2);
					cc = java.util.Arrays.copyOf(cc, cn * 2);
					cy0 = java.util.Arrays.copyOf(cy0, cn * 2);
				}
				cx0[cn] = start;
				cx1[cn] = x;
				cc[cn] = color;
				cy0[cn] = top;
				cn++;
			}
			while (p < pn) {
				sink.rect(px0[p], py0[p], px1[p], y, pc[p]);
				p++;
			}
			int[] t = px0;
			px0 = cx0;
			cx0 = t;
			t = px1;
			px1 = cx1;
			cx1 = t;
			t = pc;
			pc = cc;
			cc = t;
			t = py0;
			py0 = cy0;
			cy0 = t;
			pn = cn;
		}
		for (int p = 0; p < pn; p++) {
			sink.rect(px0[p], py0[p], px1[p], n, pc[p]);
		}
	}
}
