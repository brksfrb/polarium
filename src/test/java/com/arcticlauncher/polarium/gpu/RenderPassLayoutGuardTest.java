package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/**
 * The guard against the game's real 26.4 render pass layouts (RenderPearl subpasses). Reflection,
 * because the test sources build for 26.2 and 26.3 too, which have no subpasses: skipped there.
 */
class RenderPassLayoutGuardTest {
	private static Class<?> layoutClass() {
		try {
			return Class.forName("com.mojang.renderpearl.api.pipeline.RenderPassLayout");
		} catch (ClassNotFoundException e) {
			return null;
		}
	}

	/** RenderPassLayout.simple(name, RGBA8_UNORM, depthFormat).subpass(0), as TaCZ would make its own. */
	private static Object subpass(Class<?> layout, String name, String depthFormat) throws Exception {
		Class<?> format = Class.forName("com.mojang.renderpearl.api.GpuFormat");
		Object color = format.getField("RGBA8_UNORM").get(null);
		Object formats = Array.newInstance(format, 1);
		Array.set(formats, 0, format.getField(depthFormat).get(null));
		Method simple = layout.getMethod("simple", String.class, format, formats.getClass());
		Object made = simple.invoke(null, name, color, formats);
		return layout.getMethod("subpass", int.class).invoke(made, 0);
	}

	private static Object colorDepth(Class<?> layout) throws Exception {
		Object colorDepth = Class.forName("net.minecraft.client.renderer.RenderPassLayouts").getField("COLOR_DEPTH").get(null);
		return layout.getMethod("subpass", int.class).invoke(colorDepth, 0);
	}

	@Test
	void taczsHandStencilPassIsNotOneTheTwinsFit() throws Exception {
		Class<?> layout = layoutClass();
		assumeTrue(layout != null && hasSubpasses(layout), "no RenderPearl subpasses before 26.4");
		Object game = colorDepth(layout);
		Object tacz = subpass(layout, "TaCZ hand stencil", "D32_FLOAT_S8_UINT");
		// RenderPearl's own check (FrontendRenderPass.setPipeline) is Subpass.equals: this pair threw.
		assertFalse(PassGuard.sameSubpass(game, tacz));
		assertFalse(PassGuard.isKnown(tacz, new Object[] {game}));
	}

	@Test
	void aModsOwnLayoutWithTheGamesAttachmentsStillFits() throws Exception {
		Class<?> layout = layoutClass();
		assumeTrue(layout != null && hasSubpasses(layout), "no RenderPearl subpasses before 26.4");
		Object game = colorDepth(layout);
		Object same = subpass(layout, "Some mod's color + depth", "D32_FLOAT");
		assertTrue(PassGuard.sameSubpass(game, same));
		assertTrue(PassGuard.isKnown(same, new Object[] {game}));
	}

	@Test
	void polariumKnowsTheGamesOwnSubpassesOnly() throws Exception {
		Class<?> layout = layoutClass();
		assumeTrue(layout != null && hasSubpasses(layout), "no RenderPearl subpasses before 26.4");
		Class<?> subpassClass = Class.forName("com.mojang.renderpearl.api.pipeline.RenderPassLayout$Subpass");
		Method known = InstancedPipelines.class.getDeclaredMethod("knownSubpass", subpassClass);
		known.setAccessible(true);
		assertEquals(true, known.invoke(null, colorDepth(layout)));
		Object colorOnly = Class.forName("net.minecraft.client.renderer.RenderPassLayouts").getField("COLOR_ONLY").get(null);
		assertEquals(true, known.invoke(null, layout.getMethod("subpass", int.class).invoke(colorOnly, 0)));
		for (Object stage : Class.forName("net.minecraft.client.renderer.oit.OitStage").getEnumConstants()) {
			assertEquals(true, known.invoke(null, stage.getClass().getMethod("subpass").invoke(stage)));
		}
		assertEquals(false, known.invoke(null, subpass(layout, "TaCZ hand stencil", "D32_FLOAT_S8_UINT")));
	}

	private static boolean hasSubpasses(Class<?> layout) {
		try {
			layout.getMethod("subpass", int.class);
			return true;
		} catch (NoSuchMethodException e) {
			return false;
		}
	}
}
