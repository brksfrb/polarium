package com.arcticlauncher.polarium.legacy;

/** What a chunk section keeps for {@link VboRegions}: its range per layer. */
public interface SectionSlots {
	VboRegions.Slot[] polarium$slots();

	/** The section was deleted (an upload that was already queued must not take a range). */
	boolean polarium$deleted();
}
