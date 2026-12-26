package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.ChunkMapRuns;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
//#if MC < 26.4
import net.minecraft.client.Minecraft;
//#endif
import net.minecraft.client.gui.GuiGraphicsExtractor;
//#if MC < 26.4
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
//#endif
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The loading screen's chunk map adds one fill per chunk to the GUI render state, whose node search
 * is quadratic in the number of elements: with a big view distance (e.g. C2ME's uncapped one) the
 * render thread hung for ~31 s (crash 1230). Joins the cells into a few rectangles of the same
 * pixels instead. Only for cells that touch (gap 0, what the loading screen uses); the debug
 * overlay's map with gaps is left to the game. Cancelling at HEAD (not wrapping each fill) lets
 * other mods' injections at HEAD run first and keeps working if another mod replaced the loop.
 */
@Mixin(LevelLoadingScreen.class)
abstract class LevelLoadingScreenMapMixin {
	@Shadow
	@Final
	private static Object2IntMap<ChunkStatus> COLORS;

	//#if MC >= 26.4
	@Inject(
			method = "extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;Z)V",
			at = @At("HEAD"), cancellable = true, require = 1)
	private static void polarium$batchChunkMap(GuiGraphicsExtractor graphics, int centerX, int centerY, int cellSize, int gap,
			ChunkLoadStatusView view, boolean showCenter, CallbackInfo ci) {
		if (polarium$batch(graphics, centerX, centerY, cellSize, gap, view, showCenter)) {
			ci.cancel();
		}
	}
	//#else
	@Inject(
			method = "extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V",
			at = @At("HEAD"), cancellable = true, require = 1)
	private static void polarium$batchChunkMap(GuiGraphicsExtractor graphics, int centerX, int centerY, int cellSize, int gap,
			ChunkLoadStatusView view, CallbackInfo ci) {
		boolean showCenter = Minecraft.getInstance().debugEntries.isCurrentlyEnabled(DebugScreenEntries.VISUALIZE_CHUNKS_ON_SERVER);
		if (polarium$batch(graphics, centerX, centerY, cellSize, gap, view, showCenter)) {
			ci.cancel();
		}
	}
	//#endif

	/** Draws like the game does, with merged fills; false (nothing drawn) when the game should do it. */
	private static boolean polarium$batch(GuiGraphicsExtractor graphics, int centerX, int centerY, int cellSize, int gap,
			ChunkLoadStatusView view, boolean showCenter) {
		if (gap != 0 || cellSize <= 0) {
			return false;
		}
		int radius = view.radius();
		if (radius < 0 || radius > 4096) {
			return false;
		}
		int n = radius * 2 + 1;
		int step = cellSize;
		int total = n * step - gap;
		int left = centerX - total / 2;
		int top = centerY - total / 2;
		if (showCenter) {
			int half = step / 2 + 1;
			graphics.fill(centerX - half, centerY - half, centerX + half, centerY + half, -65536);
		}
		Object2IntMap<ChunkStatus> colors = COLORS;
		ChunkMapRuns.merge(n, (x, y) -> ARGB.opaque(colors.getInt(view.get(x, y))),
				(x0, y0, x1, y1, color) -> graphics.fill(left + x0 * step, top + y0 * step, left + x1 * step, top + y1 * step, color));
		return true;
	}
}
