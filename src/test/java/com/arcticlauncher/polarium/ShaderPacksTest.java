package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The shaders mod's API is found under each of its shapes, and one that can't be asked is an error (a pack then counts as on). */
public class ShaderPacksTest {
	/** Iris 1.7 and later: the interface hands out its instance, and the main class knows the loaded pack. */
	public interface ModernApi {
		boolean[] IN_USE = {false};

		static ModernApi getInstance() {
			return () -> IN_USE[0];
		}

		boolean isShaderPackInUse();
	}

	public static final class ModernMain {
		static Optional<Object> pack = Optional.empty();

		public static Optional<Object> getCurrentPack() {
			return pack;
		}
	}

	/** An early API: no getInstance on the interface, the implementation's INSTANCE instead, and no main class to ask. */
	public interface OldApi {
		boolean isShaderPackInUse();
	}

	public static final class OldImpl implements OldApi {
		public static final OldImpl INSTANCE = new OldImpl();
		static boolean inUse;

		@Override
		public boolean isShaderPackInUse() {
			return inUse;
		}
	}

	public interface BrokenApi {
		static BrokenApi getInstance() {
			return () -> {
				throw new IllegalStateException("not ready");
			};
		}

		boolean isShaderPackInUse();
	}

	private static final String PREFIX = ShaderPacksTest.class.getName() + "$";

	private static ShaderPacks.Probe find(String api, String impl, String main) throws ReflectiveOperationException {
		return ShaderPacks.Probe.find(ShaderPacksTest.class.getClassLoader(), new String[] {"no.such.Api", PREFIX + api},
				new String[] {"no.such.Impl", PREFIX + impl}, new String[] {"no.such.Main", PREFIX + main});
	}

	@Test
	void followsTheApiAsItFlips() throws Throwable {
		ShaderPacks.Probe probe = find("ModernApi", "None", "ModernMain");
		ModernApi.IN_USE[0] = false;
		ModernMain.pack = Optional.empty();
		assertFalse(probe.packOn());
		ModernApi.IN_USE[0] = true;
		assertTrue(probe.packOn());
		ModernApi.IN_USE[0] = false;
		assertFalse(probe.packOn());
	}

	@Test
	void aLoadedPackCountsBeforeItsFirstFrame() throws Throwable {
		ShaderPacks.Probe probe = find("ModernApi", "None", "ModernMain");
		ModernApi.IN_USE[0] = false;
		ModernMain.pack = Optional.of("pack");
		assertTrue(probe.packOn());
		ModernMain.pack = Optional.empty();
		assertFalse(probe.packOn());
	}

	@Test
	void oldApiThroughItsImplementation() throws Throwable {
		ShaderPacks.Probe probe = find("OldApi", "OldImpl", "None");
		OldImpl.inUse = false;
		assertFalse(probe.packOn());
		OldImpl.inUse = true;
		assertTrue(probe.packOn());
	}

	@Test
	void noApiIsAnError() {
		assertThrows(ReflectiveOperationException.class, () -> find("None", "None", "None"));
	}

	@Test
	void anApiThatThrowsIsAnError() throws Throwable {
		ShaderPacks.Probe probe = find("BrokenApi", "None", "None");
		assertThrows(IllegalStateException.class, probe::packOn);
	}

	@Test
	void withoutAShadersModNothingIsPaused() {
		// No Fabric loader here, as with no shaders mod installed: never paused, and asking changes nothing.
		assertFalse(ShaderPacks.installed());
		ShaderPacks.frame();
		assertFalse(ShaderPacks.paused());
		assertFalse(ShaderPacks.pausedNow());
	}
}
