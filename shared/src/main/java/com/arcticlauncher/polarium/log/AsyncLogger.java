package com.arcticlauncher.polarium.log;

/**
 * Async Logger: moves Log4j2 appender work (console, latest.log, ...) off the game thread.
 *
 * <p>This facade names no Log4j type, so loading it costs nothing when the feature is off and cannot
 * fail on a setup without Log4j core. Everything that touches Log4j lives in {@link AsyncLogCore}.
 * Java 8 compatible (shared by every target); no mixins, no network.
 *
 * <p>Off switch: {@code -Dpolarium.asyncLogger=false} (default on), or {@code -Dpolarium.off=true} for all of Polarium.
 */
public final class AsyncLogger {
	public static final String PROPERTY = "polarium.asyncLogger";

	private static AutoCloseable installation;

	private AsyncLogger() {
	}

	public static boolean isEnabled() {
		return !"false".equalsIgnoreCase(System.getProperty(PROPERTY)) && !Boolean.getBoolean("polarium.off");
	}

	/** Installs on the active Log4j context unless disabled. Never throws; true if this call installed it. */
	public static boolean install() {
		if (!isEnabled()) {
			return false;
		}
		return installOn(null);
	}

	/**
	 * Installs on the given Log4j core LoggerContext (null = the active one), ignoring the property.
	 * Idempotent; a no-op on any unexpected Log4j setup. Never throws.
	 */
	public static synchronized boolean installOn(Object loggerContext) {
		if (installation != null) {
			return false;
		}
		try {
			AutoCloseable handle = AsyncLogCore.install(loggerContext, AsyncLogCore.configuredCapacity(), true);
			installation = handle;
			return handle != null;
		} catch (Throwable t) { // LinkageError (no / odd Log4j) included: logging stays exactly as it was
			return false;
		}
	}

	public static synchronized boolean isInstalled() {
		return installation != null;
	}

	/** Drains the queue and restores the original appenders. Safe to call any number of times. */
	public static synchronized void shutdown() {
		AutoCloseable handle = installation;
		installation = null;
		if (handle != null) {
			try {
				handle.close();
			} catch (Throwable ignored) {
				// nothing sensible left to do
			}
		}
	}
}
