package com.arcticlauncher.polarium.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.buffers.GpuFence;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrameFencesTest {
	static final class FakeFence implements GpuFence {
		boolean done;
		boolean closed;
		long lastTimeout = -1;

		@Override
		public void close() {
			closed = true;
		}

		@Override
		public boolean awaitCompletion(long timeoutNanos) {
			lastTimeout = timeoutNanos;
			return done;
		}
	}

	@Test
	void singlePassReusesBaseRingWithoutSpillingOrBlocking() {
		List<FakeFence> created = new ArrayList<>();
		FrameFences fences = new FrameFences(3, 6, () -> {
			FakeFence f = new FakeFence();
			created.add(f);
			return f;
		});
		assertEquals(0, fences.acquire());
		fences.mark(0);
		assertEquals(1, fences.acquire());
		fences.mark(1);
		assertEquals(2, fences.acquire());
		fences.mark(2);
		// Frame 0 finishes before frame 3 starts (normal 2-frames-in-flight cadence).
		created.get(0).done = true;
		assertEquals(0, fences.acquire());
		assertEquals(0L, created.get(0).lastTimeout, "must poll non-blockingly");
		assertTrue(created.get(0).closed);
	}

	@Test
	void multiPassFrameSpillsInsteadOfBlocking() {
		List<FakeFence> created = new ArrayList<>();
		FrameFences fences = new FrameFences(3, 6, () -> {
			FakeFence f = new FakeFence();
			created.add(f);
			return f;
		});
		// 6 in-flight passes: uses all 6 slots without returning negative or blocking.
		for (int i = 0; i < 6; i++) {
			int slot = fences.acquire();
			assertEquals(i, slot);
			fences.mark(slot);
		}
		// 7th in-flight pass: signals orphan (~0) immediately rather than waiting.
		int overflow = fences.acquire();
		assertTrue(overflow < 0);
		assertEquals(0, ~overflow);
		assertTrue(created.get(0).closed);
	}
}
