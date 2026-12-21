package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The attribute locations a twin is linked with are the game's own rule (GlProgram.link). */
class LinkPlanTest {
	@Test
	void locationsCountEveryElementInOrder() {
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(List.of(List.of("Position", "Color", "UV0")));
		assertEquals(List.of(new LinkPlan.Binding(0, "Position"), new LinkPlan.Binding(1, "Color"), new LinkPlan.Binding(2, "UV0")), bindings);
	}

	@Test
	void secondBindingContinuesTheCount() {
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(List.of(List.of("Position", "UV0"), List.of("PolariumPose")));
		assertEquals(new LinkPlan.Binding(2, "PolariumPose"), bindings.get(2));
	}

	@Test
	void unusedSlotsAreSkipped() {
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(Arrays.asList(List.of("Position"), null, List.of("Extra"), null));
		assertEquals(List.of(new LinkPlan.Binding(0, "Position"), new LinkPlan.Binding(1, "Extra")), bindings);
	}

	@Test
	void aRepeatedNameIsBoundOnceButTakesALocation() {
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(List.of(List.of("UV", "UV", "Color")));
		assertEquals(List.of(new LinkPlan.Binding(0, "UV"), new LinkPlan.Binding(2, "Color")), bindings);
	}

	@Test
	void repeatAcrossBindingsIsBoundOnce() {
		List<LinkPlan.Binding> bindings = LinkPlan.bindings(List.of(List.of("Position"), List.of("Position", "Color")));
		assertEquals(List.of(new LinkPlan.Binding(0, "Position"), new LinkPlan.Binding(2, "Color")), bindings);
	}

	@Test
	void nothingToBind() {
		assertTrue(LinkPlan.bindings(Arrays.asList(null, null)).isEmpty());
	}
}
