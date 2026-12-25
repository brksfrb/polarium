//#if MC >= 1.21.11
package com.arcticlauncher.polarium.mixin;

import com.arcticlauncher.polarium.PolariumPools;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reuses a thread-local {@code int[]} buffer inside {@link PalettedContainer#reencodeContents}
 * instead of allocating a fresh 16 KB {@code int[4096]} per saved/loaded chunk section.
 * Callers immediately pack the array into a {@code SimpleBitStorage} and never retain it.
 */
@Mixin(PalettedContainer.class)
abstract class PalettedContainerReencodeMixin {
	@Inject(method = "reencodeContents", at = @At("HEAD"), cancellable = true)
	private static <T> void polarium$pooledReencode(
			BitStorage storage, Palette<T> oldPalette, Palette<T> newPalette, CallbackInfoReturnable<int[]> cir) {
		int[] buf = PolariumPools.borrowReencodeInt(storage.getSize());
		storage.unpack(buf);
		PaletteResize<T> noResize = PaletteResize.noResizeExpected();
		int lastOld = -1;
		int lastNew = -1;
		for (int i = 0, len = buf.length; i < len; i++) {
			int oldId = buf[i];
			if (oldId != lastOld) {
				lastOld = oldId;
				lastNew = newPalette.idFor(oldPalette.valueFor(oldId), noResize);
			}
			buf[i] = lastNew;
		}
		cir.setReturnValue(buf);
	}
}
//#endif
