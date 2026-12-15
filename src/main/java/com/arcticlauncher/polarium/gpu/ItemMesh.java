//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

/**
 * An item model's quads of one render type on the GPU, in the item's own
 * space. Each vertex carries its quad's tint layer and light emission, which
 * the shader applies as {@code VertexConsumer.putBakedQuad} does.
 */
final class ItemMesh extends GpuMesh {
	static final Identifier SHADER = Identifier.fromNamespaceAndPath("polarium", "core/item_instanced");
	static final Identifier ENTITY_SHADER = Identifier.fromNamespaceAndPath("polarium", "core/item_entity_instanced");
	static final Identifier GLINT_SHADER = Identifier.fromNamespaceAndPath("polarium", "core/item_glint_instanced");
	/** Tint layers carried per entity; items using a later layer stay on the game's path. */
	static final int TINT_SLOTS = 4;
	/** (overlay, light), the pose's three rows, then the tint colors. */
	static final int TEXELS = 4 + TINT_SLOTS;

	final RenderType renderType;
	private @org.jspecify.annotations.Nullable ItemMesh glintView;

	private ItemMesh(RenderType renderType, GpuBuffer vertices, int vertexCount, Identifier shader, boolean ownsBuffer) {
		super(vertices, vertexCount, TEXELS, shader, ownsBuffer);
		this.renderType = renderType;
	}

	/** Lightweight view of this exact vertex buffer drawn with {@link #GLINT_SHADER} (MC < 26.3 dual-pass foil). */
	ItemMesh glintView() {
		ItemMesh view = this.glintView;
		if (view == null) {
			view = new ItemMesh(renderType, vertices, vertexCount, GLINT_SHADER, false);
			this.glintView = view;
		}
		return view;
	}

	@Override
	long lastUsedFrame() {
		return glintView != null ? Math.max(lastUsedFrame, glintView.lastUsedFrame) : lastUsedFrame;
	}

	private static RenderType quadRenderType(BakedQuad.MaterialInfo material, boolean glint) {
		//#if MC >= 26.3
		return glint ? material.itemGlintRenderType() : material.itemRenderType();
		//#else
		return material.itemRenderType();
		//#endif
	}

	/** One mesh per render type the quads use, in order of first use; empty if a quad can't be drawn this way. */
	static List<ItemMesh> build(BakedQuad[] quads) {
		return build(quads, false);
	}

	static List<ItemMesh> build(BakedQuad[] quads, boolean glint) {
		List<RenderType> types = new ArrayList<>();
		for (BakedQuad quad : quads) {
			BakedQuad.MaterialInfo material = quad.materialInfo();
			if (material.isTinted() && material.tintIndex() >= TINT_SLOTS) {
				return List.of();
			}
			RenderType type = quadRenderType(material, glint);
			if (!types.contains(type)) {
				types.add(type);
			}
		}
		List<ItemMesh> meshes = new ArrayList<>(types.size());
		for (RenderType type : types) {
			meshes.add(build(quads, type, false, SHADER, glint));
		}
		return meshes;
	}

	/** One mesh of all these quads, drawn with {@code type} (a block model's quads: the submit names the render type, not the quads). */
	static ItemMesh buildAs(BakedQuad[] quads, RenderType type, Identifier shader) {
		return build(quads, type, true, shader, false);
	}

	private static ItemMesh build(BakedQuad[] quads, RenderType type, boolean all, Identifier shader, boolean glint) {
		int vertexCount = 0;
		for (BakedQuad quad : quads) {
			if (all || quadRenderType(quad.materialInfo(), glint) == type) {
				vertexCount += BakedQuad.VERTEX_COUNT;
			}
		}
		int stride = ModelMesh.FORMAT.getVertexSize();
		ByteBuffer data = MemoryUtil.memAlloc(Math.max(1, vertexCount) * stride).order(ByteOrder.nativeOrder());
		try {
			for (BakedQuad quad : quads) {
				BakedQuad.MaterialInfo material = quad.materialInfo();
				if (!all && quadRenderType(material, glint) != type) {
					continue;
				}
				Vector3fc normal = quad.direction().getUnitVec3f();
				short tint = (short) (material.isTinted() ? material.tintIndex() : -1);
				for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
					Vector3fc position = quad.position(vertex);
					long uv = quad.packedUV(vertex);
					data.putFloat(position.x()).putFloat(position.y()).putFloat(position.z());
					data.putFloat(UVPair.unpackU(uv)).putFloat(UVPair.unpackV(uv));
					data.putShort(tint).putShort((short) material.lightEmission());
					data.putFloat(normal.x()).putFloat(normal.y()).putFloat(normal.z());
				}
			}
			data.flip();
			GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "Polarium item mesh", GpuBuffer.USAGE_VERTEX, data);
			return new ItemMesh(type, buffer, vertexCount, shader, true);
		} finally {
			MemoryUtil.memFree(data);
		}
	}
}
//#endif
