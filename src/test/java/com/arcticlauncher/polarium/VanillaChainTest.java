package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.invoke.MethodHandles;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/** Only the game's own classes, all the way up, with no other mod's merged code that wasn't looked at. */
class VanillaChainTest {
	/** Stand-ins for the game's classes: "vanilla" is this test's VanillaXxx names. */
	static class VanillaRoot {}

	static class VanillaOther extends VanillaRoot {}

	static class VanillaLiving extends VanillaRoot {}

	static class VanillaCow extends VanillaLiving {}

	static class ModRenderer extends VanillaLiving {}

	static class VanillaUnderMod extends ModRenderer {}

	private static final String VANILLA = VanillaChainTest.class.getName() + "$Vanilla";

	/** A class as Mixin leaves it: a handler method marked {@code @MixinMerged} (which only Mixin can put on a method, so the class is written here). */
	private static Class<?> merged(String simpleName, String mixin) {
		String name = VanillaChainTest.class.getName().replace('.', '/') + "$" + simpleName;
		ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
		writer.visit(Opcodes.V17, Opcodes.ACC_SUPER, name, null, Type.getInternalName(VanillaLiving.class), null);
		MethodVisitor init = writer.visitMethod(0, "<init>", "()V", null, null);
		init.visitCode();
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, Type.getInternalName(VanillaLiving.class), "<init>", "()V", false);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();
		MethodVisitor handler = writer.visitMethod(Opcodes.ACC_PRIVATE, "handler$abc000$onExtract", "()V", null, null);
		AnnotationVisitor annotation = handler.visitAnnotation(Type.getDescriptor(MixinMerged.class), true);
		annotation.visit("mixin", mixin);
		annotation.visit("priority", 1000);
		annotation.visitEnd();
		handler.visitCode();
		handler.visitInsn(Opcodes.RETURN);
		handler.visitMaxs(0, 0);
		handler.visitEnd();
		writer.visitEnd();
		try {
			return MethodHandles.lookup().defineClass(writer.toByteArray());
		} catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	private static final Class<?> VANILLA_MERGED = merged("VanillaMerged", "com.example.mixin.HealthMixin");
	private static final Class<?> VANILLA_OWN_MERGED = merged("VanillaOwnMerged", "com.arcticlauncher.polarium.mixin.SomeMixin");

	private static VanillaChain chain(Set<String> seen) {
		return new VanillaChain(VanillaLiving.class, VanillaRoot.class, seen::contains, VANILLA);
	}

	@Test
	void theGamesOwnClassesAreTrustedOnceLookedAt() {
		VanillaChain chain = chain(Set.of());
		assertNull(chain.known(VanillaCow.class), "nothing known before the render thread looks");
		assertTrue(chain.decide(VanillaCow.class));
		assertEquals(Boolean.TRUE, chain.known(VanillaCow.class));
	}

	@Test
	void modClassesAndTheirSubclassesAreNot() {
		VanillaChain chain = chain(Set.of());
		assertFalse(chain.decide(ModRenderer.class));
		assertFalse(chain.decide(VanillaUnderMod.class), "a vanilla-named class above a mod's class");
		assertFalse(chain.decide(VanillaOther.class), "not under the base");
		assertFalse(chain.decide(String.class));
		assertEquals(Boolean.FALSE, chain.known(ModRenderer.class));
	}

	@Test
	void mergedCodeOfAMixinNotLookedAtKeepsOut() {
		assertFalse(chain(Set.of()).decide(VANILLA_MERGED));
		assertTrue(chain(Set.of()).decide(VANILLA_OWN_MERGED));
		assertTrue(chain(Set.of("com.example.mixin.HealthMixin")).decide(VANILLA_MERGED), "looked at (and found fine) at start");
	}
}
