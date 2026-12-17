package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import java.lang.invoke.MethodHandles;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/** The allowlist: only the game's own renderers, untouched by other mods' mixins where states are made. */
class RendererTrustTest {
	/** Stand-ins for the game's classes: "vanilla" is this test's VanillaXxx names. */
	static class VanillaRoot {}

	static class VanillaOther extends VanillaRoot {}

	static class VanillaLiving extends VanillaRoot {}

	static class VanillaCow extends VanillaLiving {}

	static class VanillaZombie extends VanillaLiving {}

	static class ModRenderer extends VanillaLiving {}

	static class VanillaUnderMod extends ModRenderer {}

	/**
	 * A renderer as Mixin leaves it: a handler method marked {@code @MixinMerged} (which only Mixin can put on a
	 * method, so the class is written here).
	 */
	private static Class<?> merged(String simpleName, String mixin) {
		String name = RendererTrustTest.class.getName().replace('.', '/') + "$" + simpleName;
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
	private static final String SODIUM = "net.caffeinemc.mods.sodium.mixin.features.render.entity.cull.EntityRendererMixin";
	private static final Class<?> VANILLA_REVIEWED_MERGED = merged("VanillaReviewedMerged", SODIUM);

	private static final String VANILLA = RendererTrustTest.class.getName() + "$Vanilla";

	private final Map<Class<?>, List<RendererTrust.Applied.Mixin>> mixins = new HashMap<>();
	private final AtomicInteger lookups = new AtomicInteger();
	private boolean mixinInfoMissing;

	private RendererTrust trust() {
		return new RendererTrust(VanillaLiving.class, VanillaRoot.class, RendererTrust.of(type -> {
			lookups.incrementAndGet();
			return mixinInfoMissing ? null : mixins.getOrDefault(type, List.of());
		}), VANILLA);
	}

	private static MethodNode method(String name, String annotation, Object... values) {
		MethodNode method = new MethodNode(Opcodes.ACC_PRIVATE, name, "()V", null, null);
		if (annotation != null) {
			AnnotationNode node = new AnnotationNode(annotation);
			if (values.length > 0) {
				node.values = new ArrayList<>(List.of(values));
			}
			method.invisibleAnnotations = new ArrayList<>(List.of(node));
		}
		return method;
	}

	private static RendererTrust.Applied.Mixin mixin(String name, MethodNode... methods) {
		ClassNode node = new ClassNode();
		node.name = name.replace('.', '/');
		node.methods.addAll(List.of(methods));
		return new RendererTrust.Applied.Mixin(name, node);
	}

	private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	private static final String WRAP = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";

	@Test
	void vanillaRendererWithoutMixinsIsTrusted() {
		RendererTrust trust = trust();
		assertNull(trust.known(VanillaCow.class), "nothing known before the render thread looks");
		assertTrue(trust.decide(VanillaCow.class));
		assertEquals(Boolean.TRUE, trust.known(VanillaCow.class));
	}

	@Test
	void modRenderersAndTheirSubclassesAreNot() {
		RendererTrust trust = trust();
		assertFalse(trust.decide(ModRenderer.class));
		assertFalse(trust.decide(VanillaUnderMod.class), "a vanilla-named class above a mod's renderer");
		assertFalse(trust.decide(VanillaOther.class), "not a living-entity renderer");
		assertFalse(trust.decide(String.class));
	}

	@Test
	void anotherModsHookOnExtractRenderStateKeepsEverySubclassOut() {
		// Health Indicators: @Inject(method = "extractRenderState", at = @At("TAIL")) on LivingEntityRenderer.
		mixins.put(VanillaLiving.class, List.of(mixin("com.example.mixin.EntityRendererMixin",
				method("onExtract", INJECT, "method", List.of("extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V")))));
		RendererTrust trust = trust();
		assertFalse(trust.decide(VanillaCow.class));
		assertFalse(trust.decide(VanillaZombie.class));
		assertEquals(Boolean.FALSE, trust.known(VanillaCow.class));
	}

	@Test
	void hookOnAnythingButDrawingKeepsOut() {
		for (Object target : List.of("getShadowRadius", "shouldShowName", "Lnet/minecraft/Foo;scale(F)V", "*", "/extract.*/", "extract*")) {
			mixins.put(VanillaCow.class, List.of(mixin("com.example.mixin.M", method("h", WRAP, "method", List.of(target)))));
			assertFalse(trust().decide(VanillaCow.class), "target " + target);
		}
		// A hook giving its target some other way (@Desc) can't be read.
		mixins.put(VanillaCow.class, List.of(mixin("com.example.mixin.M", method("h", INJECT, "target", List.of(new AnnotationNode("Lorg/spongepowered/asm/mixin/injection/Desc;"))))));
		assertFalse(trust().decide(VanillaCow.class));
		// An overwrite, or a plain method merged in under a name the game might call.
		mixins.put(VanillaCow.class, List.of(mixin("com.example.mixin.M", method("extractRenderState", "Lorg/spongepowered/asm/mixin/Overwrite;"))));
		assertFalse(trust().decide(VanillaCow.class));
		mixins.put(VanillaCow.class, List.of(mixin("com.example.mixin.M", method("getTextureLocation", null))));
		assertFalse(trust().decide(VanillaCow.class));
		// A mixin whose class can't be read.
		mixins.put(VanillaCow.class, List.of(new RendererTrust.Applied.Mixin("com.example.mixin.M", null)));
		assertFalse(trust().decide(VanillaCow.class));
	}

	@Test
	void drawingOnlyHooksAccessorsAndOwnMixinsAreFine() {
		mixins.put(VanillaLiving.class, List.of(
				mixin("com.example.mixin.Draw",
						method("onSubmit", INJECT, "method", List.of("submit", "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;submitNameDisplay(Lfoo;)V")),
						method("<init>", null),
						method("lambda$onSubmit$0", null),
						method("polarium$unique", "Lorg/spongepowered/asm/mixin/Unique;"),
						method("getModelAccess", "Lorg/spongepowered/asm/mixin/gen/Accessor;", "value", "model"),
						method("renderHand", "Lorg/spongepowered/asm/mixin/Overwrite;")),
				mixin("com.arcticlauncher.polarium.mixin.LivingEntityRendererCrowdMixin",
						method("polarium$light", WRAP, "method", List.of("extractRenderState")))));
		mixins.get(VanillaLiving.class).get(0).node().methods.get(2).access |= Opcodes.ACC_SYNTHETIC;
		assertTrue(trust().decide(VanillaCow.class));
	}

	@Test
	void mergedMethodsDecideWhenMixinInfoIsOutOfReach() {
		mixinInfoMissing = true;
		assertFalse(trust().decide(VANILLA_MERGED));
		assertTrue(trust().decide(VANILLA_OWN_MERGED));
		assertTrue(trust().decide(VanillaCow.class));
		mixinInfoMissing = false;
		// Merged code from another mod that no listed mixin accounts for: kept out.
		assertFalse(trust().decide(VANILLA_MERGED));
		assertTrue(RendererTrust.foreignMerged(VANILLA_MERGED));
		assertFalse(RendererTrust.foreignMerged(VANILLA_OWN_MERGED));
	}

	@Test
	void reviewedMixinsOfCommonModsDontKeepOut() {
		// Sodium's shouldRender wrap, Fabric API's armor look-up in extractRenderState: read, found safe.
		mixins.put(VanillaRoot.class, List.of(mixin(SODIUM, method("preShouldRender", "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;", "method",
				List.of("shouldRender")))));
		mixins.put(VanillaLiving.class, List.of(mixin("net.fabricmc.fabric.mixin.client.rendering.LivingEntityRendererMixin",
				method("toggleDefaultHeadItem", WRAP, "method", List.of("extractRenderState")))));
		assertTrue(trust().decide(VanillaCow.class));
		mixins.put(VANILLA_REVIEWED_MERGED, List.of(mixin(SODIUM, method("preShouldRender", WRAP, "method", List.of("shouldRender")))));
		assertTrue(trust().decide(VANILLA_REVIEWED_MERGED));
		mixinInfoMissing = true;
		assertTrue(trust().decide(VANILLA_REVIEWED_MERGED));
		// Any other mod next to them still keeps out.
		mixinInfoMissing = false;
		mixins.put(VanillaCow.class, List.of(mixin("com.example.mixin.Other", method("h", INJECT, "method", List.of("extractRenderState")))));
		assertFalse(trust().decide(VanillaCow.class));
	}

	@Test
	void eachClassIsLookedAtOnce() {
		RendererTrust trust = trust();
		trust.decide(VanillaCow.class);
		int after = lookups.get();
		for (int i = 0; i < 100; i++) {
			trust.decide(VanillaCow.class);
			trust.known(VanillaCow.class);
		}
		assertEquals(after, lookups.get());
		assertEquals(3, after, "Cow, Living, Root");
	}

	@Test
	void targetNames() {
		assertEquals("extractRenderState", RendererTrust.targetName("extractRenderState"));
		assertEquals("extractRenderState", RendererTrust.targetName("extractRenderState(Lnet/minecraft/world/entity/Entity;)V"));
		assertEquals("submit", RendererTrust.targetName("Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lfoo;)V"));
		assertEquals("getX", RendererTrust.targetName("Lnet/minecraft/Foo;getX"));
		assertNull(RendererTrust.targetName("*"));
		assertNull(RendererTrust.targetName("/^extract/"));
		assertFalse(RendererTrust.drawing(null));
		assertTrue(RendererTrust.drawing("submitNameTag"));
		assertFalse(RendererTrust.drawing("shouldRender"));
	}
}
