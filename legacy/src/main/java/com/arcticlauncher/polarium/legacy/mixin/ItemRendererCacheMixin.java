package com.arcticlauncher.polarium.legacy.mixin;

import com.arcticlauncher.polarium.legacy.Flags;
import com.mojang.blaze3d.platform.GLX;
import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.item.ItemRenderer;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.item.ItemStack;
import net.minecraft.resource.ResourceManager;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Direction;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caches static item {@link BakedModel}s (both untinted base passes and
 * constant-color enchantment glint passes) in GPU-resident VBOs so held
 * weapons, dropped loot piles, and dual-pass enchantment glints draw directly
 * from VRAM without per-frame CPU quad tessellation or redundant state binds.
 */
@Mixin(ItemRenderer.class)
abstract class ItemRendererCacheMixin {
	@Unique
	private static final Direction[] POLARIUM$DIRS = Direction.values();
	@Unique
	private static final int POLARIUM$GLINT_COLOR = -8372020;
	@Unique
	private static final int POLARIUM$MAX_VBOS = 4096;
	@Unique
	private static final int POLARIUM$STRIDE = 28; // VertexFormats.BLOCK_NORMALS

	@Shadow @Final private static Identifier ITEM_GLINT_TEXTURE;
	@Shadow @Final private TextureManager textureManager;

	@Unique
	private final IdentityHashMap<BakedModel, Boolean> polarium$tinted = new IdentityHashMap<BakedModel, Boolean>(128);
	@Unique
	private final IdentityHashMap<BakedModel, long[]> polarium$baseVbos = new IdentityHashMap<BakedModel, long[]>(128);
	@Unique
	private final IdentityHashMap<BakedModel, long[]> polarium$glintVbos = new IdentityHashMap<BakedModel, long[]>(128);

	@Shadow
	private void renderBakedItemQuads(BufferBuilder buffer, List<BakedQuad> quads, int color, ItemStack stack) {
		throw new AssertionError();
	}

	@Unique
	private boolean polarium$isTinted(BakedModel model) {
		Boolean cached = this.polarium$tinted.get(model);
		if (cached != null) return cached.booleanValue();
		boolean tinted = false;
		for (Direction dir : POLARIUM$DIRS) {
			List<BakedQuad> quads = model.getByDirection(dir);
			for (int i = 0, n = quads.size(); i < n; i++) {
				if (quads.get(i).hasColor()) { tinted = true; break; }
			}
			if (tinted) break;
		}
		if (!tinted) {
			List<BakedQuad> quads = model.getQuads();
			for (int i = 0, n = quads.size(); i < n; i++) {
				if (quads.get(i).hasColor()) { tinted = true; break; }
			}
		}
		this.polarium$tinted.put(model, tinted ? Boolean.TRUE : Boolean.FALSE);
		return tinted;
	}

	@Unique
	private long[] polarium$uploadVbo(BakedModel model, int color, ItemStack stack) {
		Tessellator tess = Tessellator.getInstance();
		BufferBuilder buf = tess.getBuffer();
		buf.begin(7, VertexFormats.BLOCK_NORMALS);
		for (Direction dir : POLARIUM$DIRS) {
			this.renderBakedItemQuads(buf, model.getByDirection(dir), color, stack);
		}
		this.renderBakedItemQuads(buf, model.getQuads(), color, stack);
		buf.end();
		int vertexCount = buf.getVertexCount();
		if (vertexCount <= 0) {
			buf.reset();
			return new long[] { 0L, 0L };
		}
		ByteBuffer bb = buf.getByteBuffer();
		bb.position(0);
		bb.limit(vertexCount * POLARIUM$STRIDE);
		int vbo = GLX.gl15GenBuffers();
		GLX.gl15BindBuffer(GLX.arrayBuffer, vbo);
		GLX.gl15BufferData(GLX.arrayBuffer, bb, GL15.GL_STATIC_DRAW);
		GLX.gl15BindBuffer(GLX.arrayBuffer, 0);
		buf.reset();
		return new long[] { vbo, vertexCount };
	}

	@Unique
	private static void polarium$bindVboPointers(int vbo) {
		GLX.gl15BindBuffer(GLX.arrayBuffer, vbo);
		GL11.glVertexPointer(3, GL11.GL_FLOAT, POLARIUM$STRIDE, 0L);
		GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
		GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, POLARIUM$STRIDE, 12L);
		GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glTexCoordPointer(2, GL11.GL_FLOAT, POLARIUM$STRIDE, 16L);
		GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GL11.glNormalPointer(GL11.GL_BYTE, POLARIUM$STRIDE, 24L);
		GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);
	}

	@Unique
	private static void polarium$unbindVboPointers() {
		GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
		GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
		GlStateManager.clearColor();
		GLX.gl13ClientActiveTexture(GLX.textureUnit);
		GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
		GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
		GLX.gl15BindBuffer(GLX.arrayBuffer, 0);
	}

	@Unique
	private long[] polarium$getOrUpload(IdentityHashMap<BakedModel, long[]> map, BakedModel model, int color, ItemStack stack) {
		long[] entry = map.get(model);
		if (entry == null) {
			if (this.polarium$baseVbos.size() + this.polarium$glintVbos.size() >= POLARIUM$MAX_VBOS) return null;
			entry = polarium$uploadVbo(model, color, stack);
			map.put(model, entry);
		}
		return entry;
	}

	@Inject(method = "renderGlint(Lnet/minecraft/client/render/model/BakedModel;)V",
			at = @At("HEAD"), cancellable = true)
	private void polarium$singleBindGlint(BakedModel model, CallbackInfo ci) {
		if (!Flags.ITEM_CACHE || model == null || !GLX.supportsVbo()) return;
		long[] entry = polarium$getOrUpload(this.polarium$glintVbos, model, POLARIUM$GLINT_COLOR, null);
		if (entry == null) return;
		int vbo = (int) entry[0];
		int count = (int) entry[1];
		if (vbo == 0 || count <= 0) {
			ci.cancel();
			return;
		}
		GlStateManager.depthMask(false);
		GlStateManager.depthFunc(514);
		GlStateManager.disableLighting();
		GlStateManager.blendFunc(768, 1);
		this.textureManager.bindTexture(ITEM_GLINT_TEXTURE);
		GlStateManager.matrixMode(5890);

		polarium$bindVboPointers(vbo);
		long time = MinecraftClient.getTime();

		GlStateManager.pushMatrix();
		GlStateManager.scale(8.0f, 8.0f, 8.0f);
		float f0 = (float) (time % 3000L) / 3000.0f / 8.0f;
		GlStateManager.translate(f0, 0.0f, 0.0f);
		GlStateManager.rotate(-50.0f, 0.0f, 0.0f, 1.0f);
		GL11.glDrawArrays(GL11.GL_QUADS, 0, count);
		GlStateManager.popMatrix();

		GlStateManager.pushMatrix();
		GlStateManager.scale(8.0f, 8.0f, 8.0f);
		float f1 = (float) (time % 4873L) / 4873.0f / 8.0f;
		GlStateManager.translate(-f1, 0.0f, 0.0f);
		GlStateManager.rotate(10.0f, 0.0f, 0.0f, 1.0f);
		GL11.glDrawArrays(GL11.GL_QUADS, 0, count);
		GlStateManager.popMatrix();

		polarium$unbindVboPointers();

		GlStateManager.matrixMode(5888);
		GlStateManager.blendFunc(770, 771);
		GlStateManager.enableLighting();
		GlStateManager.depthFunc(515);
		GlStateManager.depthMask(true);
		this.textureManager.bindTexture(net.minecraft.client.texture.SpriteAtlasTexture.BLOCK_ATLAS_TEX);
		ci.cancel();
	}

	@Inject(method = "renderBakedItemModel(Lnet/minecraft/client/render/model/BakedModel;ILnet/minecraft/item/ItemStack;)V",
			at = @At("HEAD"), cancellable = true)
	private void polarium$cachedBakedItem(BakedModel model, int color, ItemStack stack, CallbackInfo ci) {
		if (!Flags.ITEM_CACHE || model == null || !GLX.supportsVbo()) return;
		IdentityHashMap<BakedModel, long[]> map;
		if (color == POLARIUM$GLINT_COLOR) {
			map = this.polarium$glintVbos;
		} else if (color == -1 && !polarium$isTinted(model)) {
			map = this.polarium$baseVbos;
		} else {
			return;
		}
		long[] entry = polarium$getOrUpload(map, model, color, color == -1 ? stack : null);
		if (entry == null) return;
		int vbo = (int) entry[0];
		int count = (int) entry[1];
		if (vbo != 0 && count > 0) {
			polarium$bindVboPointers(vbo);
			GL11.glDrawArrays(GL11.GL_QUADS, 0, count);
			polarium$unbindVboPointers();
		}
		ci.cancel();
	}

	@Inject(method = "reload(Lnet/minecraft/resource/ResourceManager;)V", at = @At("HEAD"))
	private void polarium$clearCache(ResourceManager manager, CallbackInfo ci) {
		for (long[] e : this.polarium$baseVbos.values()) {
			if (e[0] != 0) GLX.gl15DeleteBuffers((int) e[0]);
		}
		for (long[] e : this.polarium$glintVbos.values()) {
			if (e[0] != 0) GLX.gl15DeleteBuffers((int) e[0]);
		}
		this.polarium$baseVbos.clear();
		this.polarium$glintVbos.clear();
		this.polarium$tinted.clear();
	}
}
