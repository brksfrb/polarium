package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.systems.ScissorState;
import org.junit.jupiter.api.Test;

class ScissorKeyTest {
	@Test
	void disabledScissorStatesMatchByValue() {
		ScissorState a = new ScissorState();
		ScissorState b = new ScissorState();
		assertTrue(GpuBatches.sameScissor(a, b));
		assertEquals(GpuBatches.scissorKey(a), GpuBatches.scissorKey(b));
	}

	@Test
	void enabledScissorStatesCompareCoordinates() {
		ScissorState a = new ScissorState();
		a.enable(10, 20, 300, 200);
		ScissorState b = new ScissorState();
		b.enable(10, 20, 300, 200);
		ScissorState c = new ScissorState();
		c.enable(10, 20, 300, 201);
		ScissorState d = new ScissorState();

		assertTrue(GpuBatches.sameScissor(a, b));
		assertEquals(GpuBatches.scissorKey(a), GpuBatches.scissorKey(b));
		assertFalse(GpuBatches.sameScissor(a, c));
		assertNotEquals(GpuBatches.scissorKey(a), GpuBatches.scissorKey(c));
		assertFalse(GpuBatches.sameScissor(a, d));
		assertNotEquals(GpuBatches.scissorKey(a), GpuBatches.scissorKey(d));
	}
}
