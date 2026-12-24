package com.arcticlauncher.polarium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Other mods' mixins on the way to an entity's state: any keeps states on the render thread, but hooks that only draw. */
class ExtractHooksTest {
	private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	private static final String WRAP = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";
	private static final String WRAP_METHOD = "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;";
	private static final String MODIFY_ARG = "Lorg/spongepowered/asm/mixin/injection/ModifyArg;";
	private static final String LIVING = "net.minecraft.client.renderer.entity.LivingEntityRenderer";
	private static final Predicate<String> NOBODY_VOUCHES = mod -> false;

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

	private static ClassNode mixin(String name, MethodNode... methods) {
		ClassNode node = new ClassNode();
		node.name = name.replace('.', '/');
		node.methods.addAll(List.of(methods));
		return node;
	}

	private static ExtractHooks.Hook hook(String mod, String target, ClassNode node) {
		return new ExtractHooks.Hook(mod, node == null ? "com.example.mixin.Unreadable" : node.name.replace('/', '.'), target, node);
	}

	private static String judge(String mod, String target, ClassNode node) {
		return ExtractHooks.judge(hook(mod, target, node), NOBODY_VOUCHES);
	}

	@Test
	void thePathIsTheWholeGameButCheckedPackages() {
		for (String c : List.of(LIVING, "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
				"net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer", "net.minecraft.client.renderer.entity.state.AvatarRenderState",
				"net.minecraft.client.renderer.extract.LevelExtractor", "net.minecraft.client.renderer.LevelRenderer",
				"net.minecraft.client.renderer.LevelRenderer$1", "net.minecraft.client.renderer.item.ItemModelResolver",
				"net.minecraft.client.renderer.culling.Frustum", "net.minecraft.world.entity.Entity", "net.minecraft.world.entity.LivingEntity",
				"net.minecraft.client.player.AbstractClientPlayer", "net.minecraft.world.item.ItemStack",
				"net.minecraft.client.multiplayer.PlayerInfo", "net.minecraft.client.resources.SkinManager",
				"net.minecraft.world.level.Level", "net.minecraft.client.multiplayer.ClientLevel",
				// What the round 2 review found extraction calls outside the old list.
				"net.minecraft.world.level.chunk.ChunkAccess", "net.minecraft.world.level.BlockGetter", "net.minecraft.world.phys.AABB",
				"net.minecraft.world.scores.Team", "net.minecraft.client.Minecraft", "net.minecraft.client.gui.Hud", "net.minecraft.client.gui.Font",
				"net.minecraft.client.Camera", "net.minecraft.client.Options", "net.minecraft.client.renderer.Lightmap",
				"net.minecraft.client.renderer.PlayerSkinRenderCache", "net.minecraft.client.resources.model.EquipmentAssetManager",
				"net.minecraft.network.chat.Component", "net.minecraft.network.syncher.SynchedEntityData",
				// Reached from extraction although in "server" or "worldgen" packages.
				"net.minecraft.server.level.ServerLevel", "net.minecraft.client.server.IntegratedServer",
				"net.minecraft.world.level.levelgen.LegacyRandomSource", "net.minecraft.world.level.levelgen.Heightmap$Types",
				"net.minecraft.world.level.levelgen.feature.EndPodiumFeature", "net.minecraft.world.level.levelgen.structure.BoundingBox",
				"net.minecraft.world.level.block.entity.BannerPatternLayers", "net.minecraft.world.level.block.entity.SignText",
				// A package the game adds later is in; so are Mojang's libraries.
				"net.minecraft.client.newthing.Whatever", "com.mojang.blaze3d.vertex.PoseStack", "com.mojang.authlib.GameProfile")) {
			assertTrue(ExtractHooks.onPath(c), c);
		}
		for (String c : List.of("net.minecraft.server.commands.TeleportCommand", "net.minecraft.server.dedicated.DedicatedServer",
				"net.minecraft.gametest.framework.GameTestServer", "net.minecraft.world.level.levelgen.placement.PlacedFeature",
				"net.minecraft.client.gui.screens.inventory.InventoryScreen", "net.minecraft.client.sounds.SoundManager",
				"net.minecraft.client.resources.sounds.SimpleSoundInstance", "net.minecraft.network.protocol.game.ClientboundAddEntityPacket",
				"com.example.mod.Thing", "net.fabricmc.fabric.impl.Thing")) {
			assertFalse(ExtractHooks.onPath(c), c);
		}
	}

	@Test
	void otherModsLightStateEntrypointsKeepStatesOnTheRenderThread() {
		assertEquals(List.of(), ExtractHooks.lightStateBlockers(List.of(), NOBODY_VOUCHES));
		assertEquals(List.of(), ExtractHooks.lightStateBlockers(List.of("polarium"), NOBODY_VOUCHES), "Polarium's own");
		assertEquals(List.of("example (polarium:light_state entrypoint)"),
				ExtractHooks.lightStateBlockers(List.of("example", "example", "polarium"), NOBODY_VOUCHES));
		// Arctic only when it vouched; another mod saying so is not enough.
		assertEquals(List.of("arctic (polarium:light_state entrypoint)"), ExtractHooks.lightStateBlockers(List.of("arctic"), NOBODY_VOUCHES));
		assertEquals(List.of(), ExtractHooks.lightStateBlockers(List.of("arctic"), mod -> true));
		assertEquals(List.of("example (polarium:light_state entrypoint)"), ExtractHooks.lightStateBlockers(List.of("example"), mod -> true));
	}

	@Test
	void hooksWhereStatesAreMadeKeepThemOnTheRenderThread() {
		// Health Indicators (crash 952): @Inject(method = "extractRenderState", at = @At("TAIL")) on LivingEntityRenderer.
		assertNotNull(judge("healthindicators", LIVING, mixin("com.example.mixin.LivingMixin",
				method("onExtract", INJECT, "method", List.of("extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V")))));
		for (Object target : List.of("getShadowRadius", "shouldShowName", "Lnet/minecraft/Foo;scale(F)V", "*", "/extract.*/", "extract*", "<init>")) {
			assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M", method("h", WRAP, "method", List.of(target)))), "target " + target);
		}
		// A hook giving its target some other way (@Desc) can't be read.
		assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M",
				method("h", INJECT, "target", List.of(new AnnotationNode("Lorg/spongepowered/asm/mixin/injection/Desc;"))))));
		// An overwrite, or a plain method merged in under a name the game might call.
		assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M", method("extractRenderState", "Lorg/spongepowered/asm/mixin/Overwrite;"))));
		assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M", method("getTextureLocation", null))));
		// A mixin whose class can't be read.
		assertNotNull(judge("example", LIVING, null));
	}

	@Test
	void commonModsHooksOnTheWayAreNotTakenOnTrust() {
		// Fabric API: extractHumanoidRenderState asks whatever ArmorRenderer a mod registered (finding: third-party code).
		assertNotNull(judge("fabric-rendering-v1", "net.minecraft.client.renderer.entity.HumanoidMobRenderer",
				mixin("net.fabricmc.fabric.mixin.client.rendering.HumanoidMobRendererMixin",
						method("shouldRenderDefaultHeadItem", WRAP, "method", List.of("extractHumanoidRenderState")))));
		// Sodium's cull wrap of shouldRender runs in the visibility test.
		assertNotNull(judge("sodium", "net.minecraft.client.renderer.entity.EntityRenderer",
				mixin("net.caffeinemc.mods.sodium.mixin.features.render.entity.cull.EntityRendererMixin",
						method("preShouldRender", WRAP_METHOD, "method", List.of("shouldRender")))));
	}

	@Test
	void constructorHooksCanSwapWhatStatesAreMadeWith() {
		// @ModifyArg in the constructor handing the renderer a mod's model or item resolver.
		assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M", method("swapModel", MODIFY_ARG, "method", List.of("<init>")))));
		// A field initializer setting one of the renderer's own (@Shadow) fields.
		ClassNode shadowWrite = mixin("com.example.mixin.M", init("com/example/mixin/M", "model"));
		FieldNode model = new FieldNode(Opcodes.ACC_PRIVATE, "model", "Ljava/lang/Object;", null, null);
		model.invisibleAnnotations = new ArrayList<>(List.of(new AnnotationNode("Lorg/spongepowered/asm/mixin/Shadow;")));
		shadowWrite.fields.add(model);
		assertNotNull(judge("example", LIVING, shadowWrite));
		// One setting a field the renderer's superclass has (not the mixin's).
		assertNotNull(judge("example", LIVING, mixin("com.example.mixin.M", init("net/minecraft/client/renderer/entity/EntityRenderer", "shadowRadius"))));
		// One setting the mixin's own new field is fine.
		ClassNode own = mixin("com.example.mixin.M", init("com/example/mixin/M", "example$cache"),
				method("onSubmit", INJECT, "method", List.of("submit")));
		own.fields.add(new FieldNode(Opcodes.ACC_PRIVATE, "example$cache", "Ljava/lang/Object;", null, null));
		assertNull(judge("example", LIVING, own));
	}

	/** A mixin constructor that sets {@code owner.field} (as a field initializer does). */
	private static MethodNode init(String owner, String field) {
		MethodNode init = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
		init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		init.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
		init.instructions.add(new FieldInsnNode(Opcodes.PUTFIELD, owner, field, "Ljava/lang/Object;"));
		init.instructions.add(new InsnNode(Opcodes.RETURN));
		return init;
	}

	@Test
	void drawingOnlyHooksOnRenderersAccessorsAndOwnMixinsAreFine() {
		ClassNode draw = mixin("com.example.mixin.Draw",
				method("onSubmit", INJECT, "method", List.of("submit", "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;submitNameDisplay(Lfoo;)V")),
				method("lambda$onSubmit$0", null),
				method("example$unique", "Lorg/spongepowered/asm/mixin/Unique;"),
				method("getModelAccess", "Lorg/spongepowered/asm/mixin/gen/Accessor;", "value", "model"),
				method("renderHand", "Lorg/spongepowered/asm/mixin/Overwrite;"));
		draw.methods.get(1).access |= Opcodes.ACC_SYNTHETIC;
		assertNull(judge("example", LIVING, draw));
		assertNull(judge("example", "net.minecraft.client.renderer.LevelRenderer",
				mixin("com.example.mixin.Outline", method("h", INJECT, "method", List.of("submitBlockOutline")))));
		// Only on renderers: a "render" method of an entity or an item may well be called while a state is made.
		assertNotNull(judge("example", "net.minecraft.world.entity.Entity", mixin("com.example.mixin.E", method("h", INJECT, "method", List.of("renderAtSqrDistance")))));
		assertNotNull(judge("example", "net.minecraft.client.renderer.item.ItemModelResolver", mixin("com.example.mixin.I", method("h", INJECT, "method", List.of("submit")))));
		// Polarium's own, and anything off the way.
		assertNull(judge("polarium", LIVING, mixin("com.arcticlauncher.polarium.mixin.LivingEntityRendererCrowdMixin",
				method("polarium$light", WRAP, "method", List.of("extractRenderState")))));
		assertNull(judge("example", "net.minecraft.client.gui.screens.ChatScreen", mixin("com.example.mixin.G", method("h", INJECT, "method", List.of("extractRenderState")))));
		// The HUD is on the way now (name tags read it).
		assertNotNull(judge("example", "net.minecraft.client.gui.Gui", mixin("com.example.mixin.G", method("h", INJECT, "method", List.of("extractRenderState")))));
	}

	@Test
	void onlyArcticMayVouchAndOnlyWhenItDoes() {
		ClassNode tier = mixin("com.arcticlauncher.mod.mixin.PlayerTierMixin", method("arctic$tier", INJECT, "method", List.of("getNameTag")));
		String target = "net.minecraft.client.renderer.entity.EntityRenderer";
		assertNotNull(ExtractHooks.judge(hook("arctic", target, tier), NOBODY_VOUCHES), "Arctic without the promise");
		assertNull(ExtractHooks.judge(hook("arctic", target, tier), "arctic"::equals));
		ClassNode other = mixin("com.example.mixin.M", method("h", INJECT, "method", List.of("extractRenderState")));
		assertNotNull(ExtractHooks.judge(hook("example", LIVING, other), mod -> true), "another mod's word isn't taken");
	}

	@Test
	void blockersAreListedOnceAndUnknownMeansOff() {
		ClassNode bad = mixin("com.example.mixin.M", method("h", INJECT, "method", List.of("extractRenderState")));
		List<String> why = ExtractHooks.blockers(List.of(hook("example", LIVING, bad), hook("example", LIVING, bad)), NOBODY_VOUCHES);
		assertEquals(List.of("example (com.example.mixin.M on " + LIVING + ")"), why);
		assertTrue(ExtractHooks.blockers(List.of(), NOBODY_VOUCHES).isEmpty());
		assertFalse(ExtractHooks.blockers(null, NOBODY_VOUCHES).isEmpty(), "can't read Mixin's records: off");
	}

	/** Polarium's own mixins, as compiled: a submit-only hook passes, an extraction hook doesn't. */
	@Test
	void realMixinBytecode() throws IOException {
		// These mixins are built for 26.2 and later only (1.21.11 has no GPU drawing).
		org.junit.jupiter.api.Assumptions.assumeTrue(ExtractHooksTest.class.getClassLoader()
				.getResource("com/arcticlauncher/polarium/mixin/LivingEntityRendererCrowdMixin.class") != null);
		assertTrue(ExtractHooks.drawOnly(read("com/arcticlauncher/polarium/mixin/LivingEntityRendererCrowdMixin.class")));
		assertTrue(ExtractHooks.drawOnly(read("com/arcticlauncher/polarium/mixin/ItemInHandLayerMixin.class")));
		assertFalse(ExtractHooks.drawOnly(read("com/arcticlauncher/polarium/mixin/LevelExtractorMixin.class")));
	}

	private static ClassNode read(String resource) throws IOException {
		try (InputStream in = ExtractHooksTest.class.getClassLoader().getResourceAsStream(resource)) {
			assertNotNull(in, resource);
			ClassNode node = new ClassNode();
			new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
			return node;
		}
	}

	/** The Mixin internals read at start are still there in the Mixin Polarium is built against. */
	@Test
	void mixinRecordsAreWhereTheyAreRead() throws ReflectiveOperationException {
		Class<?> classInfo = Class.forName("org.spongepowered.asm.mixin.transformer.ClassInfo", false, getClass().getClassLoader());
		assertEquals(java.util.Map.class, classInfo.getDeclaredField("cache").getType());
		assertTrue(java.lang.reflect.Modifier.isStatic(classInfo.getDeclaredField("cache").getModifiers()));
		assertEquals(java.util.Set.class, classInfo.getDeclaredField("mixins").getType());
	}

	@Test
	void targetNames() {
		assertEquals("extractRenderState", ExtractHooks.targetName("extractRenderState"));
		assertEquals("extractRenderState", ExtractHooks.targetName("extractRenderState(Lnet/minecraft/world/entity/Entity;)V"));
		assertEquals("submit", ExtractHooks.targetName("Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lfoo;)V"));
		assertEquals("getX", ExtractHooks.targetName("Lnet/minecraft/Foo;getX"));
		assertNull(ExtractHooks.targetName("*"));
		assertNull(ExtractHooks.targetName("/^extract/"));
		assertFalse(ExtractHooks.drawing(null));
		assertTrue(ExtractHooks.drawing("submitNameTag"));
		assertFalse(ExtractHooks.drawing("shouldRender"));
		assertFalse(ExtractHooks.drawing("<init>"));
	}
}
