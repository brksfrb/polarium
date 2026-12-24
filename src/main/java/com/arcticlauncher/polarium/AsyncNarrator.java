package com.arcticlauncher.polarium;

import com.mojang.text2speech.Narrator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Offloads {@link Narrator#say}, {@link Narrator#clear}, and {@link Narrator#destroy}
 * onto a single daemon worker thread so toggling Narrator (or narrating text) never
 * stalls the Render thread on Windows SAPI5 / OS TTS IPC.
 *
 * <p>Preserves strict FIFO order on the single worker thread and drops stale queued
 * utterances whenever an interrupting {@code say(..., true, ...)} or {@code clear()}
 * arrives. Disable with {@code -Dpolarium.asyncNarrator=false}.
 */
public final class AsyncNarrator {
	private static final Logger LOG = LoggerFactory.getLogger("Polarium");
	private static final boolean ON = !"false".equals(System.getProperty("polarium.asyncNarrator"));
	private static final AtomicLong GENERATION = new AtomicLong();
	private static volatile ExecutorService executor;

	private AsyncNarrator() {}

	public static boolean enabled() {
		return ON;
	}

	private static ExecutorService worker() {
		ExecutorService ex = executor;
		if (ex == null || ex.isShutdown()) {
			synchronized (AsyncNarrator.class) {
				ex = executor;
				if (ex == null || ex.isShutdown()) {
					ex = Executors.newSingleThreadExecutor(r -> {
						Thread t = new Thread(r, "Polarium Narrator");
						t.setDaemon(true);
						return t;
					});
					executor = ex;
				}
			}
		}
		return ex;
	}

	public static void say(Narrator narrator, String message, boolean interrupt, float volume) {
		long gen = interrupt ? GENERATION.incrementAndGet() : GENERATION.get();
		worker().execute(() -> {
			if (GENERATION.get() != gen) {
				return;
			}
			try {
				narrator.say(message, interrupt, volume);
			} catch (Throwable t) {
				LOG.debug("Polarium: async narrator say failed", t);
			}
		});
	}

	public static void clear(Narrator narrator) {
		long gen = GENERATION.incrementAndGet();
		worker().execute(() -> {
			if (GENERATION.get() != gen) {
				return;
			}
			try {
				narrator.clear();
			} catch (Throwable t) {
				LOG.debug("Polarium: async narrator clear failed", t);
			}
		});
	}

	public static void destroy(Narrator narrator) {
		GENERATION.incrementAndGet();
		ExecutorService ex = executor;
		if (ex != null && !ex.isShutdown()) {
			ex.execute(() -> {
				try {
					narrator.destroy();
				} catch (Throwable t) {
					LOG.debug("Polarium: async narrator destroy failed", t);
				}
			});
			ex.shutdown();
		} else {
			narrator.destroy();
		}
	}
}
