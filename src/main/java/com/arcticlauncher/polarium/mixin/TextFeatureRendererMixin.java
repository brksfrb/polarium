//#if MC >= 26.2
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
 * Caches world text layouts (signs, hanging signs, and on 26.3+ player
 * nametags / below_name HP bars / text displays) via {@link SignTextCache}
 * and pools their glyphs onto the GPU via {@link GpuText}.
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
			//#if MC >= 26.3
			if (!(submit.content() instanceof TextFeatureRenderer.Content.Text text)) {
				fallback.add(submit);
				continue;
			}
			if (text.string() == net.minecraft.util.FormattedCharSequence.EMPTY && text.backgroundColor() == 0) {
				continue;
			}
			SignTextCache.Entry entry = SignTextCache.get(font, text);
			int outlineColor = text.outlineColor();
			//#else
			if (submit.string() == net.minecraft.util.FormattedCharSequence.EMPTY && submit.backgroundColor() == 0) {
				continue;
			}
			SignTextCache.Entry entry = SignTextCache.get(font, submit);
			int outlineColor = submit.outlineColor();
			//#endif
			if (outlineColor == 0) {
				if (entry.main instanceof GlyphRuns.Holder
						&& polarium$gpu.capture(entry.main, submit.displayMode(), submit.pose(), submit.lightCoords())) {
					continue;
				}
				fallback.add(submit);
			} else {
				// Both or neither: an outline taken alone was drawn again by the game with the main text.
				boolean both = entry.outline instanceof GlyphRuns.Holder && entry.main instanceof GlyphRuns.Holder
						&& polarium$gpu.captureBoth(entry.outline, Font.DisplayMode.NORMAL, entry.main, Font.DisplayMode.POLYGON_OFFSET,
								submit.pose(), submit.lightCoords());
				if (!both) {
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
