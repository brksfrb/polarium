//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.util.ArrayList;
import java.util.List;

/**
 * Which vertex attribute is bound to which location before a program is linked: the game's own rule
 * (GlProgram.link), so a twin linked elsewhere reads its vertex buffers exactly like one the game links.
 */
final class LinkPlan {
	record Binding(int location, String name) {}

	private LinkPlan() {}

	/**
	 * {@code bindings} is one list of element names per vertex buffer binding (null: an unused slot). Locations
	 * count every element in order; a name that repeats the one before it (an element in several parts) is
	 * not bound again, but still takes a location.
	 */
	static List<Binding> bindings(List<? extends List<String>> bindings) {
		List<Binding> result = new ArrayList<>();
		int location = 0;
		String previous = null;
		for (List<String> elements : bindings) {
			if (elements == null) {
				continue;
			}
			for (String name : elements) {
				if (!name.equals(previous)) {
					result.add(new Binding(location, name));
				}
				previous = name;
				location++;
			}
		}
		return result;
	}
}
//#endif
