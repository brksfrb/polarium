package com.arcticlauncher.polarium;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Whether entity render states are made on the helpers, and the render
 * thread's bounded wait for them: a failure or a helper stuck past the
 * time-out turns it off for the rest of the session (see
 * {@link ParallelExtract}).
 */
final class ExtractGate {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	static final int DONE = 0;
	static final int FAILED = 1;
	static final int TIMED_OUT = 2;

	final long timeoutNanos;
	private volatile boolean enabled;
	private boolean warned;

	ExtractGate(boolean enabled, long timeoutNanos) {
		this.enabled = enabled;
		this.timeoutNanos = timeoutNanos;
	}

	boolean enabled() {
		return enabled;
	}

	/** Wait for the helpers, at most the time-out: {@link #DONE}, {@link #FAILED} (logged; off from now on) or {@link #TIMED_OUT}. */
	int await(Workers.Started work) {
		try {
			return Workers.join(work, timeoutNanos) ? DONE : TIMED_OUT;
		} catch (RuntimeException | Error e) {
			enabled = false;
			LOG.error("Polarium: making entity render states on several threads failed; back to one thread from now on", e);
			return FAILED;
		}
	}

	/**
	 * After {@link #TIMED_OUT}: off from now on, and the first time only, one
	 * warning saying what was stuck ({@code on}: the entities the helpers
	 * were still on), which renderers' entities are hidden until the helper
	 * comes back ({@code hidden}: renderer class names), and the stuck
	 * helpers' stacks. That warning is the only notice: nothing is shown in
	 * the game. Returns the warning logged, or null if one was already.
	 */
	String stuck(Workers.Started work, String what, List<String> on, List<String> hidden) {
		enabled = false;
		if (warned) {
			return null;
		}
		warned = true;
		StringBuilder message = new StringBuilder();
		message.append("Polarium: ").append(what).append(" on helper threads took over ").append(timeoutNanos / 1_000_000)
				.append(" ms (a helper is stuck, most likely in another mod's code); the frame was finished on the render thread")
				.append(" and entity render states are made there from now on (crash 1061).");
		if (!hidden.isEmpty()) {
			message.append(" Until that helper comes back, every entity drawn by ").append(String.join(", ", hidden)).append(" is hidden");
			if (hidden.contains("AvatarRenderer")) {
				message.append(" (that includes all players, and yourself in third person)");
			}
			message.append("; if it never comes back they stay hidden for the rest of the session: restart the game to see them again.");
		}
		for (String entity : on) {
			message.append("\n  stuck on ").append(entity);
		}
		for (Thread thread : Workers.stuck(work)) {
			message.append("\n  thread \"").append(thread.getName()).append("\" ").append(thread.getState());
			for (StackTraceElement frame : thread.getStackTrace()) {
				message.append("\n    at ").append(frame);
			}
		}
		String text = message.toString();
		LOG.warn(text);
		return text;
	}
}
