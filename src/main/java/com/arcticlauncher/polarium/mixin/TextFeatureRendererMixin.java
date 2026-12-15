//#if MC >= 26.2 && MC < 26.3
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.GlyphRuns;
import com.arcticlauncher.polarium.SignTextCache;
import com.arcticlauncher.polarium.gpu.GpuBatchesHolder;
import com.arcticlauncher.polarium.gpu.GpuText;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Caches world text layouts (signs, hanging signs) via {@link SignTextCache}
 * and pools their glyphs onto the GPU via {@link GpuText}, eliminating
 * per-frame CPU font shaping and vertex buffer building in bases with many signs.
 */
@Mixin(TextFeatureRenderer.class)
abstract class TextFeatureRendererMixin implements GpuBatchesHolder {
	@Unique
	private final GpuText polarium$gpu = new GpuText();

	@Unique
	private final List<TextFeatureRenderer.Submit> polarium$fallback = new ArrayList<>();

	@Override
	public GpuText polarium$batches() {
		return polarium$gpu;
	}

	@WrapMethod(method = "buildGroup")
	private void polarium$cachedAndOnGpu(FeatureFrameContext context, List<TextFeatureRenderer.Submit> submits, Operation<Void> original) {
		if (submits.isEmpty()) {
			return;
		}
		Font font = context.font();
		List<TextFeatureRenderer.Submit> fallback = polarium$fallback;
		fallback.clear();
		for (int i = 0, n = submits.size(); i < n; i++) {
			TextFeatureRenderer.Submit submit = submits.get(i);
			if (submit.string() == net.minecraft.util.FormattedCharSequence.EMPTY && submit.backgroundColor() == 0) {
				continue;
			}
			SignTextCache.Entry entry = SignTextCache.get(font, submit);
			if (submit.outlineColor() == 0) {
				if (entry.main instanceof GlyphRuns.Holder
						&& polarium$gpu.capture(entry.main, submit.displayMode(), submit.pose(), submit.lightCoords())) {
					continue;
				}
				fallback.add(submit);
			} else {
				boolean outlineOk = entry.outline instanceof GlyphRuns.Holder
						&& polarium$gpu.capture(entry.outline, Font.DisplayMode.NORMAL, submit.pose(), submit.lightCoords());
				boolean mainOk = outlineOk && entry.main instanceof GlyphRuns.Holder
						&& polarium$gpu.capture(entry.main, Font.DisplayMode.POLYGON_OFFSET, submit.pose(), submit.lightCoords());
				if (!mainOk) {
					// If outline succeeded and main failed, main drawn on CPU still renders after GPU batches (correct order).
					// If outline failed, vanilla draws both outline and main in order.
					fallback.add(submit);
				}
			}
		}
		if (!fallback.isEmpty()) {
			original.call(context, fallback);
			fallback.clear();
		}
	}
}
//#endif
