//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.buffers.GpuBuffer;
import net.minecraft.resources.Identifier;

/** A shape kept on the GPU, drawn once per entity from per-entity instance data. */
abstract class GpuMesh {
	final GpuBuffer vertices;
	final com.mojang.blaze3d.buffers.GpuBufferSlice vertexSlice;
	final int vertexCount;
	/** Texels each entity takes in the instance buffer (the same for every entity of this mesh). */
	final int texelsPerInstance;
	/** The vertex shader that reads this mesh and its instance data. */
	final Identifier vertexShader;
	final boolean ownsBuffer;
	long lastUsedFrame;

	GpuMesh(GpuBuffer vertices, int vertexCount, int texelsPerInstance, Identifier vertexShader) {
		this(vertices, vertexCount, texelsPerInstance, vertexShader, true);
	}

	GpuMesh(GpuBuffer vertices, int vertexCount, int texelsPerInstance, Identifier vertexShader, boolean ownsBuffer) {
		this.vertices = vertices;
		this.vertexSlice = vertices.slice();
		this.vertexCount = vertexCount;
		this.texelsPerInstance = texelsPerInstance;
		this.vertexShader = vertexShader;
		this.ownsBuffer = ownsBuffer;
	}

	long lastUsedFrame() {
		return lastUsedFrame;
	}

	void close() {
		if (ownsBuffer) {
			vertices.close();
		}
	}
}
//#endif
