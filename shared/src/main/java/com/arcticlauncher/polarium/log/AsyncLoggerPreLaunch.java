package com.arcticlauncher.polarium.log;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/** Installs the Async Logger as early as Fabric allows, so mod-loading logs are covered too. Must never fail loading. */
public final class AsyncLoggerPreLaunch implements PreLaunchEntrypoint {
	@Override
	public void onPreLaunch() {
		try {
			if (AsyncLogger.isEnabled() && !otherAsyncLoggerModLoaded()) {
				AsyncLogger.install();
			}
		} catch (Throwable ignored) {
			// logging simply stays synchronous
		}
	}

	/** A separate "async logger" mod already does this job; two wrappers would only conflict. */
	private static boolean otherAsyncLoggerModLoaded() {
		try {
			for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
				String id = mod.getMetadata().getId().toLowerCase(java.util.Locale.ROOT);
				if (id.contains("async") && id.contains("log")) {
					return true;
				}
			}
		} catch (Throwable ignored) {
			// unknown: carry on, the appender check still prevents double wrapping
		}
		return false;
	}
}
