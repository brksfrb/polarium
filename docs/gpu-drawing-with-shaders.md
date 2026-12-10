# GPU drawing with a shader pack on: feasibility

Investigation only (2026-12-10); nothing here is built. Today GPU drawing pauses while a shader
pack is on (`ShaderPacks`). Read: Iris 1.12.3 (MC 26.3) and 1.11.4 (MC 26.2), decompiled.
"Seen" = read in Iris's code; "expected" = inferred, not run.

## What Iris does with entities (seen)

- Every vanilla entity pipeline is mapped to a pack program (`IrisPipelines`, `ShaderKey`):
  gbuffers_entities and variants (translucent, emissive, hand, block entity), one shadow program.
- A pipeline Iris doesn't know, such as Polarium's instanced twins: on 26.3 its draws are **skipped**
  with one warning (`MixinWorldUniforms`: "Skipping … draw: no Iris shader mapping"), so entities
  would vanish; on 26.2 it is drawn with its own vanilla shader outside the pack's gbuffers
  ("Missing program … in override list"), so they'd be unlit and missing from shadows.
- Pack vertex shaders are rewritten (`VanillaTransformer`, `EntityPatcher`): `gl_Vertex`,
  `gl_Normal`, `gl_Color` and the coordinates become inputs `iris_Position`, `iris_Normal`,
  `iris_Color`, `iris_UV0/1/2`; the model-view matrix comes from one uniform block.
- The entity vertex format grows by `iris_Entity` (entity, block entity and item ids),
  `mc_midTexCoord` and `at_tangent`, filled on the CPU per vertex/quad (`MixinBufferBuilder`).
  `entityId` and `entityColor` (hurt flash) are read per vertex, not per draw, so many entities
  in one draw is not ruled out.
- The shadow pass has its own submit storage and feature dispatcher (`ShadowRenderer`): entities
  are extracted and submitted a second time each frame, with the shadow's view and a wider set.
- Public API (`IrisApi.assignPipeline(pipeline, IrisProgram)`, `assignPipelineShadow`) exists in
  both builds, but only picks an existing pack program: the pack's vertex shader still reads one
  position per vertex and one model-view matrix. There is no hook to add instancing to it.
  Iris's old entity batching (`batchedentityrendering`) is gone: nothing to clash with.

## Approach that could work (expected, 26.3 only)

1. Mixin into Iris's pipeline construction: for each entity program (solid, cutout, translucent,
   eyes, shadow) build a second copy whose patched vertex source is rewritten again, with the
   `iris_*` inputs turned into values fetched from Polarium's instance buffer by `gl_InstanceID`
   (26.3 binds extra texel buffers and uniform blocks by name, and passes instanced draws through).
2. Mixin into `WorldRenderPass.overridePipeline` so a twin pipeline resolves to that copy.
3. Meshes gain tangent and mid-texture-coordinate per vertex; instances gain the three entity ids.
4. Polarium's per-frame state (instance buffers, skin atlas, crowd frame) becomes re-entrant for
   the shadow pass; hand, block entities and translucent (OIT) stages stay on the game's path.
5. Any program that fails to patch or compile falls back to the game's drawing for that type.

## Effort

- 26.3, opaque and cutout entities in the main and shadow passes: about 3 to 5 weeks.
- Translucent, emissive, glint, the Vulkan backend, hardening across packs: 2 to 3 more.
- 26.2: 3 to 4 more, close to a second implementation (programs are linked once with fixed
  attribute locations and fixed uniform layouts; Iris rewrote this layer between 1.11 and 1.12).

## Risks

- About six mixins into Iris classes that aren't API; any Iris release can break them, and on
  26.3 the failure is silent (entities not drawn).
- Rewriting arbitrary pack GLSL: geometry or tessellation stages on entities, redeclared inputs,
  old `#version 120` syntax. Entity programs compile twice; looks differ per pack.
- The skin atlas has no normal/specular companions, so it must be off under a pack (more draws).
- The gain is unmeasured: under a pack frames are usually GPU-bound, though the shadow pass
  doubles the entity CPU work Polarium would remove.

## Packs likely to misrender (feature from the source, pack names from general knowledge)

- Normal/specular-mapped entities (labPBR): Complementary with PBR on, BSL with PBR, Kappa, Photon.
- Effects keyed on entity ids (`entities.properties`): Complementary, Bliss, Photon.
- Geometry stages or voxelisation in the shadow pass: Kappa, Rethinking Voxels, path-traced packs.
- Simple packs (Sildur's Vibrant, BSL defaults, MakeUp) are the likeliest to work first.

## Recommendation

Don't build it now. First measure, with a pack on, how much of a crowd's frame is entity CPU work;
if it's small, stop. If it's large: an opt-in, 26.3-only version for opaque and cutout entities with
per-program fallback, tested on four or five packs, and ask Iris for a real hook (a vertex-source
post-processor or per-pipeline program variant); without one, each Iris update can break it.
