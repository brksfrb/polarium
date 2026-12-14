package com.arcticlauncher.polarium;

/**
 * -Dpolarium.debugTimeline=true: where the render thread's frame goes, by
 * Polarium's steps, as milliseconds per frame (waiting for helpers
 * included, which a sampling profiler can't see). Logged every 10 s.
 */
public final class Timeline {
	public static final boolean ON = Boolean.getBoolean("polarium.debugTimeline");
	/** -Dpolarium.bench.frametimes=true: record per-frame durations & GC stats during benchmark windows. */
	public static final boolean BENCH_FRAMETIMES = Boolean.getBoolean("polarium.bench.frametimes");
	/** -Dpolarium.debugReports=true (or the timeline): every 10 s, how many entities took how many draws, and why some didn't. */
	public static final boolean REPORTS = ON || Boolean.getBoolean("polarium.debugReports");

	public enum Step {
		FRAME, RUN_TICK, RENDER_FRAME, GUI_UPDATE, LEVEL_UPDATE, CAMERA_UPDATE, PENDING_TASKS, RUN_TASKS, TICK, PICK, ACQUIRE, BLIT, SUBMIT, PRESENT, TICK_ENTITIES, PARALLEL_TICKS, EXTRACT, EXTRACT_ENTITIES, EXTRACT_JOIN, RENDER, BEFORE_ENTITIES, SUBMIT_ENTITIES, CROWD_BULK, CROWD_END,
		PREPARE_FRAME, PREP_MODELS, PREP_ITEMS, PREP_TAGS, CROWD_LAYOUT, CROWD_COMPUTE, CROWD_UPLOAD, CROWD_DRAWS
	}

	private static final long[] TOTAL = new long[Step.values().length];
	private static final long[] STARTED = new long[Step.values().length];
	private static long frames;
	private static long lastReport = System.nanoTime();

	private Timeline() {}

	public static void start(Step step) {
		if (ON) {
			STARTED[step.ordinal()] = System.nanoTime();
		}
	}

	public static void end(Step step) {
		if (ON && STARTED[step.ordinal()] != 0) {
			TOTAL[step.ordinal()] += System.nanoTime() - STARTED[step.ordinal()];
			STARTED[step.ordinal()] = 0;
		}
	}

	private static boolean benchActive;
	private static long benchLastNs;
	private static long[] benchFrames = new long[32768];
	private static int benchCount;
	private static long benchGcCountStart;
	private static long benchGcMsStart;

	public static void beginBenchWindow() {
		if (!BENCH_FRAMETIMES) {
			return;
		}
		benchCount = 0;
		benchLastNs = 0;
		long[] gc = gcTotals();
		benchGcCountStart = gc[0];
		benchGcMsStart = gc[1];
		benchActive = true;
	}

	public static String endBenchWindow(String label) {
		if (!BENCH_FRAMETIMES || !benchActive) {
			return "";
		}
		benchActive = false;
		int n = benchCount;
		if (n == 0) {
			return "";
		}
		long[] gc = gcTotals();
		long gcCount = gc[0] - benchGcCountStart;
		long gcMs = gc[1] - benchGcMsStart;
		long[] sorted = java.util.Arrays.copyOf(benchFrames, n);
		java.util.Arrays.sort(sorted);
		long totalNs = 0;
		int spikes16 = 0;
		int spikes33 = 0;
		for (long dt : sorted) {
			totalNs += dt;
			if (dt > 16_666_667L) {
				spikes16++;
			}
			if (dt > 33_333_333L) {
				spikes33++;
			}
		}
		double avgMs = (totalNs / 1e6) / n;
		double avgFps = avgMs > 0 ? 1000.0 / avgMs : 0;
		double p50 = sorted[Math.min(n - 1, (int) (n * 0.50))] / 1e6;
		double p95 = sorted[Math.min(n - 1, (int) (n * 0.95))] / 1e6;
		double p99 = sorted[Math.min(n - 1, (int) (n * 0.99))] / 1e6;
		double maxMs = sorted[n - 1] / 1e6;
		int low1Count = Math.max(1, n / 100);
		long low1Ns = 0;
		for (int i = n - low1Count; i < n; i++) {
			low1Ns += sorted[i];
		}
		double low1Ms = (low1Ns / 1e6) / low1Count;
		double low1Fps = low1Ms > 0 ? 1000.0 / low1Ms : 0;
		int low01Count = Math.max(1, n / 1000);
		long low01Ns = 0;
		for (int i = n - low01Count; i < n; i++) {
			low01Ns += sorted[i];
		}
		double low01Ms = (low01Ns / 1e6) / low01Count;
		double low01Fps = low01Ms > 0 ? 1000.0 / low01Ms : 0;
		String summary = String.format(java.util.Locale.ROOT,
				"FRAMETIMES label=%s frames=%d avg_ms=%.3f avg_fps=%.1f p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f low1_fps=%.1f low01_fps=%.1f max_ms=%.3f spikes16=%d spikes33=%d gc_count=%d gc_ms=%d",
				label, n, avgMs, avgFps, p50, p95, p99, low1Fps, low01Fps, maxMs, spikes16, spikes33, gcCount, gcMs);
		org.slf4j.LoggerFactory.getLogger("Polarium bench").info(summary);
		return summary;
	}

	private static long[] gcTotals() {
		long count = 0;
		long ms = 0;
		for (java.lang.management.GarbageCollectorMXBean bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
			long c = bean.getCollectionCount();
			long t = bean.getCollectionTime();
			if (c > 0) count += c;
			if (t > 0) ms += t;
		}
		return new long[] {count, ms};
	}

	/** A frame ended (render thread). */
	public static void frame() {
		if (benchActive) {
			long now = System.nanoTime();
			if (benchLastNs != 0) {
				if (benchCount == benchFrames.length) {
					benchFrames = java.util.Arrays.copyOf(benchFrames, benchFrames.length * 2);
				}
				benchFrames[benchCount++] = now - benchLastNs;
			}
			benchLastNs = now;
		}
		if (!ON) {
			return;
		}
		end(Step.FRAME);
		frames++;
		long now = System.nanoTime();
		if (now - lastReport > 10_000_000_000L && frames > 0) {
			StringBuilder line = new StringBuilder(String.format(java.util.Locale.ROOT, "Polarium timeline (%.0f FPS):", frames / ((now - lastReport) / 1e9)));
			for (Step step : Step.values()) {
				line.append(String.format(java.util.Locale.ROOT, " %s %.2f;", step.name().toLowerCase(java.util.Locale.ROOT), TOTAL[step.ordinal()] / 1e6 / frames));
			}
			//#if MC >= 26.2
			line.append(" states: ").append(LightStates.counts());
			line.append(String.format(java.util.Locale.ROOT, " visible: short %d, long %d, untrusted %d", ParallelExtract.VISIBLE_CALLS[0],
					ParallelExtract.VISIBLE_CALLS[1], ParallelExtract.VISIBLE_CALLS[2]));
			java.util.Arrays.fill(ParallelExtract.VISIBLE_CALLS, 0);
			line.append(String.format(java.util.Locale.ROOT, " helpers (thread-ms per frame): extract jobs %.2f, visible %.2f, made %.2f;",
					ParallelExtract.JOB_NANOS.sumThenReset() / 1e6 / frames, ParallelExtract.VISIBLE_NANOS.sumThenReset() / 1e6 / frames,
					ParallelExtract.MADE_NANOS.sumThenReset() / 1e6 / frames));
			line.append(" bringing up (thread-ms per frame):");
			for (int i = 0; i < LightStates.UP_NAMES.length; i++) {
				line.append(String.format(java.util.Locale.ROOT, " %s %.2f", LightStates.UP_NAMES[i], LightStates.UP_NANOS.getAndSet(i, 0) / 1e6 / frames));
			}
			line.append(String.format(java.util.Locale.ROOT, "; extraction hook %.2f, tick inputs %.2f;", LightStates.HOOK_NANOS.sumThenReset() / 1e6 / frames,
					LightStates.INPUTS_NANOS.sumThenReset() / 1e6 / frames));
			long fullCount = ParallelExtract.FULL_COUNT.sumThenReset();
			line.append(String.format(java.util.Locale.ROOT, " made in full: %.2f thread-ms per frame, %.1f us each;",
					ParallelExtract.FULL_NANOS.sum() / 1e6 / frames, fullCount == 0 ? 0 : ParallelExtract.FULL_NANOS.sumThenReset() / 1e3 / fullCount));
			//#endif
			org.slf4j.LoggerFactory.getLogger("Polarium").info(line.toString());
			java.util.Arrays.fill(TOTAL, 0);
			frames = 0;
			lastReport = now;
		}
		start(Step.FRAME);
	}
}
