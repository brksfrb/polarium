# Changelog

## Unreleased

- **Minecraft 1.21.11: the CPU side, as on 26.1.2** (it was ZIP resource packs and the Async Logger only). Other players, mannequins and primed TNT are ticked on several threads; entity render states are made on the helpers (same safety check as 26.x) with kept states; frustum culling for entities and block entities without allocations; TNT throttling; fewer allocations in collisions, chunk palettes, section visibility and surface rules; biome color caching; smart leaf culling. The GPU path (instanced entities, items, blocks, falling blocks, TNT, name tags, multi-draw terrain) needs 26.2's renderer and isn't on 1.21.11, as on 26.1.2. 1.21.11 runs under intermediary names, so the few places that looked a game method up by name now go through Fabric Loader's mapping resolver, and the item models' fixed-or-not check reads them through accessors instead of reflection (on every version). Under intermediary names Polarium can't tell another mod's draw-only hooks on the entity renderers apart from other hooks, so on 1.21.11 any other mod's mixin in the game's code keeps render states on the render thread. Every mixin was checked against the 1.21.11 jar, both the named one and the built jar's intermediary targets against the intermediary game jar (each injector's method declared on its target class itself), and the game was run headless (crowd, players, TNT and terrain benches in a development run: all 47 mixins applied, no errors; crowd and players benches with the built jar in production mode: no errors).
- Minecraft 26.2 to 26.4: with Iris installed and no shader pack on, GPU
  drawing (entities, items, blocks, name tags, and multi-draw terrain) now stays
  on (before, having Iris installed turned it off for the whole session).
  Turning a shader pack on pauses it from the next frame and turning the pack
  off brings it back, with no restart; the in-game notice only appears while a
  pack is on and says GPU drawing is paused. Iris is asked through its API
  (`isShaderPackInUse`) once a frame; if it can't be asked, entity models stay
  on the game's renderer as before. Nothing changes without Iris. The late join
  of entity states follows the same switch.
- **Async Logger** (all versions, 1.8.9 to 26.4): console and `latest.log` writing moves off the game thread. Polarium wraps the Log4j2 appenders of the root logger (and of loggers with their own appenders and additivity off) in a bounded background queue, installed in the `preLaunch` entrypoint so mod loading is covered. ERROR, FATAL and any event with a stack trace are written to the real appenders before the logging call returns, after everything queued before them, so crash logs are never lost or reordered; the queue is flushed on JVM shutdown. INFO/WARN/DEBUG/TRACE never block the game thread: they are copied and queued, and when the queue is full the line is dropped and counted (a count is printed to stderr on shutdown), never written by the caller. Only the synchronous ERROR/FATAL/stack-trace path waits, and only for an appender that is busy right now. Appenders added to the root logger after install (e.g. by another mod) stay synchronous, and a full Log4j configuration reload drops the wrapping (logging is synchronous again). Trailing queued INFO/WARN lines can be lost if Log4j stops the appenders before Polarium's shutdown drain runs. Does nothing if Log4j's `AsyncAppender`, async loggers or another async logger mod are already in place. Works on Log4j 2.0-beta9 (1.8.9) through 2.24+. Off with `-Dpolarium.asyncLogger=false`; `-Dpolarium.asyncLogger.queueSize=N` (default 4096). No mixins, no network.
- **Smart leaf culling** (Minecraft 26.1.2 to 26.4, Fancy and Fabulous leaves): faces between two leaf blocks are skipped when they're deep inside the foliage (the leaf and the blocks behind it, up to the leaf depth, are all leaves or opaque full cubes), so jungles and mangroves draw much less hidden geometry while the outer layers keep every face. `-Dpolarium.smartLeaves=false` turns it off; `-Dpolarium.leafCullingDepth=1..4` (default 2) sets how many outer layers keep their faces. Fast leaves, faces towards air or other blocks, and everything that isn't a leaf are unchanged. Off (and logged once) with Sodium or Iris, which mesh the terrain themselves, and with another leaf-culling mod.
- Minecraft 26.1.2 to 26.4: no more endless freeze when another mod's code gets stuck while Polarium makes entity render states on its helper threads (crash 1061, also 952, 957 and 1046: the render thread waited in `Workers.join` forever).
- **Parallel entity extraction is now off in most modded packs, on purpose.** States are only made on the helpers when no other mod has a mixin anywhere in the game code that making them may run, checked once at start. That code is taken to be the whole game (`net.minecraft.`, and Mojang's `com.mojang.` libraries) apart from a short list of packages checked against the 26.1.2 to 26.4 game jars not to be reached (dedicated-server code, commands, remote access, game tests, most world generation, screens, sound and network packets), because extraction reaches much further than the renderers (chunks under shadows, teams, the HUD and font, the singleplayer server for the hitbox debug view). Also blocking: another mod's `polarium:light_state` entrypoint (its code would run on the helpers), and another mod's items or blocks. Hooks that only change how entities are drawn (`submit…`/`render…` methods of entity renderers and the level renderer) are still let through. Fabric API, Sodium and Lithium all hook entities, models or the client level, so with any of them installed states are made on the render thread, as the game does without Polarium; the log says which mods' code is in the way. Arctic's own hooks keep shared collections that aren't safe on several threads, so Arctic turns it off too until an Arctic release that fixes them says so (`"polarium:extract_safe": true` in its `fabric.mod.json`; only Arctic's word is taken). Vanilla plus Polarium, and packs with only mods that don't touch that code, still parallelize. Safety over speed: a pack that ran faster with parallel extraction before is slower now, but it can no longer freeze from it.
- When states are made on the helpers, the render thread no longer takes any of their jobs and waits at most 3 seconds (`-Dpolarium.extractTimeoutMs`; once more if the machine was asleep or paused meanwhile). Then it does what no helper started, turns parallel extraction off for the session and logs one warning with the stuck helper's stack. Entities with the stuck helper's renderer are hidden until that helper comes back, and for the rest of the session if it never does; with the player renderer that is every player, yourself included in third person. The log warning says which renderers' entities are hidden and that restarting the game brings them back; nothing is shown in the game. This ends the wait, but it can't rule out every hang: if the helper got stuck because another mod's shared map was broken by writes from several threads (the cause of crashes 952, 957 and 1061), the render thread can still loop in that map on its own afterwards. That's why the start-up check above has to be strict.
- If anything goes wrong while working out whether parallel extraction is safe, it stays off.
- Minecraft 26.2: the instanced twin pipelines are now compiled and linked on their own thread, never on the render thread (player log ARC-J78ZF3, an Intel UHD iGPU on OpenGL 3.3: 26 s inside `glLinkProgram` in `GpuBatches.drawAll`, the game never recovered). **OpenGL:** Polarium makes a hidden 1x1 GLFW window that shares the game's GL context and a daemon thread ("Polarium shader compile") that owns it; shader and program objects are shared between such contexts, so that thread runs `glCompileShader`/`glLinkProgram` with the same sources (read from the device's own shader source on the render thread, defines from the game's `GlslPreprocessor`) and attribute locations the game would use. When the link is done the render thread wraps the program as the game's own `GlProgram` (uniform and bind-group lookups only, no link), builds its `GlRenderPipeline` and puts it in the device's pipeline cache, so `setPipeline` finds it and compiles nothing. The device's caches are only touched on the render thread. Until a twin is ready the game draws those entities its own way; entities are only taken onto the GPU path once their twin is compiled and cached. If the shared context or the thread can't be made, or a link fails or hangs, the twin stays off and the game keeps drawing those entities (a link that runs 10 s is logged once; the game does not wait for it). A resource or shader reload clears the game's pipeline cache (and frees the twins' programs): that is noticed (`GpuDevice.clearPipelineCache` hook), crowd recordings made before are recorded again once per clear, and every twin compiles again on the thread from the reloaded shaders (a compile already running across a reload is discarded if the sources changed). Drawing skips (and logs) any batch whose twin is not in the cache, so a draw can never compile one; terrain multi-draw and name tags follow the same rules. **Vulkan (26.2):** there is no GL context to share, so the game's own compile stays on the render thread but is queued, one per frame at the start of the frame, never inside a render pass; it is not a GL link and is not moved off the thread. 26.1.2 has no GPU entity path; 26.3/26.4 are unchanged.

## 0.34.0

- Minecraft 26.4: no more crash when a mod draws the first-person hand in a render pass of its own (TaCZ's "hand stencil", crash group 1058/1055). Polarium set its instanced pipeline, compiled for the game's "Color + Depth" subpass, in that pass; RenderPearl refused it, the batch's debug group stayed open, and closing the pass killed the frame. Polarium now draws each batch with its pipeline compiled for the pass's active subpass, the way the game draws its own render types: the first time it meets another subpass (a mod's own layout, or the game's "Color + Depth" for a see-through name tag in the hand or a GUI view) it compiles its pipeline for it and keeps it. Nothing Polarium takes onto the GPU is dropped: the first-person gun and arm, crowd players, items and name tags draw in every pass, and no pass turns the GPU path off for the world or for the session.
- Minecraft 26.4: a model whose instanced pipeline can't be compiled for a pass is handed back to the game only until the next resource reload (it was for the whole session), crowd players using it are recorded again at once so the game draws them from the next frame (they stayed invisible for up to 40 seconds), and with Improved Transparency a batch in a transparency stage only ever draws with that stage's pipeline. The batch that hits such a pass is skipped for that one frame and logged: no pipeline exists that could draw it there, and nothing can be uploaded for the game to draw it while the pass is open. The note about drawing into a mod's own render pass is logged once per layout, not every frame.
- Minecraft 26.3 and 26.4: every debug group Polarium opens in the game's pass is closed even when its draw throws, each under its own name, so a failed draw can no longer leave the pass broken, and turning the GPU path off after an error can't throw itself.
- Glowing name tags: the outline and the text go onto the GPU together or not at all (the outline was drawn twice when only the text stayed on the game's way).
- Minecraft 26.4: the terrain fragment shader rewrite is off (it was written for 26.2 and 26.3).
- Also in this release, the performance work on main since 0.33.0: GPU-instanced enchanted gear and glint, faster particles, 26.4 transparency (OIT) and see-through name tags on the GPU path, instanced block-entity sprites and item-frame blocks, cached sign text, multi-draw terrain, and fewer per-frame allocations; on 1.8.9, armor, glint, shadow and name label batching across entities, a cached item mesh path and allocation-free chunk meshing (stepping aside for Arctic Fancy Font, Armor Hider and Mob Size).

## 0.33.1

- Minecraft 26.1.2 to 26.4: the game no longer freezes with Health Indicators installed. That mod keeps every entity's render state in one shared map while the state is made, which only works on one thread; Polarium now makes entity render states on the render thread when it is installed, as it already does with Entity Model Features and Figura.

## 0.33.0

- **Minecraft 26.4.** Instanced entity, item and block draws use the game's
  new pipeline providers and compile in the background for each render
  subpass. Chests and other models that use atlas sprites keep their own
  texture coordinates. The skin atlas and optional map atlas now copy
  textures through RenderPearl. As on 26.3, Minecraft draws name tags and
  items with translucent parts.

## 0.32.1

- Minecraft 26.1.2, 26.2 and 26.3: the game no longer crashes at startup when Moonrise is installed. Moonrise rewrites Entity.collide, so Polarium skips its primed-TNT collision shortcut there instead of failing to load.

## 0.32.0

- Minecraft 26.2 and 26.3: Polarium's instanced versions of the game's entity,
  item, block and name tag pipelines compile in the background instead of the
  game waiting for them. On 26.3 that wait was a join on the shader compile, and
  when the compile stalled (an Intel iGPU, crash 596) the game froze for good.
  Until a pipeline's instanced version has compiled, the game draws those
  entities its own way; one that fails to compile stays on the game's way for
  the session (logged once) instead of switching the whole GPU path off. On
  26.3 the instanced draws no longer go through the pipeline cache lookup that
  waits either (after a resource reload the twins compile again in the
  background).

- Minecraft 1.8.9 (Legacy Fabric): three vanilla bugs players hit all the time
  are fixed, each as Minecraft itself fixed them by 1.12.2 (so only the 1.8.9
  build needs them). Arctic stopped bundling Patcher, which used to cover them;
  the audit of what Patcher did and why only these three were rebuilt is in the
  Polarium/launcher pull requests of 2026-11-26.
  - `look`: the block or entity under the crosshair (what a click hits) follows
    the camera between ticks instead of the head yaw of the last tick (the 1.8
    "mouse delay"). Off with `-Dpolarium.look=false`.
  - `packurls`: a server's resource pack address may only be http, https or a
    singleplayer world's own `level://<world>/resources.zip`; `level://../...`
    and `file:` addresses, which let a server find out which files exist on the
    player's computer, are answered as a failed download. Off with
    `-Dpolarium.packurls=false`.
  - `heldkeys`: keys still held when a screen closes count as pressed again
    (closing the inventory while holding W keeps walking). Not on macOS. Off
    with `-Dpolarium.heldkeys=false`.

- Minecraft 1.8.9 (Legacy Fabric, `legacy/`): world rendering is about 1.4 to
  2.3 times faster at the same picture. Same scene each run (seed 20261026,
  hovering at 0 110 0, turning, render distance 11, VBOs off, about 516 visible
  sections and 108 entities, 6,000 frames, 12900KF + 3080 Ti): all switches off
  5.6 and 6.4 ms a frame (179 and 157 FPS), all on 2.7 and 3.9 ms (365 and 257
  FPS); the 99th percentile went from 12.6 and 15.0 ms to 7.7 and 10.8 ms. The
  machine was not quiet, so read it as a range. Each switch off alone (all
  others on): terrain 4.6 ms, regions 3.0, clouds 3.4, entities 3.2, open faces
  2.8, against 2.7 with everything on. The same view with all off and all on
  differs in 0.7 % of the pixels below the horizon, from moving entities and
  water; clouds are the same shapes at the time they happen to be.
  - `terrain`: the visible-section walk runs on flat arrays with no allocation
    (setup 1.9 to 2.2 ms down to about 0.7). Off with `-Dpolarium.terrain=false`.
  - `regions`: sections are compiled relative to a 128 block region and drawn
    one `glCallLists` per region and layer instead of four GL calls per section.
    Translucent keeps the game's order. Display lists only: with VBOs on it is
    off. Off with `-Dpolarium.regions=false`.
  - `clouds`: fancy clouds are one cached display list instead of about 3,000
    vertices built twice a frame (0.35 ms to under 0.02). Off with
    `-Dpolarium.clouds=false`.
  - `entities`: entities are found from the entity list instead of by visiting
    every visible section, drawn in the game's order. Off with
    `-Dpolarium.entities=false`.
  - `openfaces`: the flood fill of the camera's section is cached until the
    camera block, the chunk or a block changes. A block change the game applies
    without telling the renderer can leave it stale until the next update. Off
    with `-Dpolarium.openfaces=false`.
  - Limits: nothing is dropped or lowered (no distance or detail cuts), so a
    GPU-bound setup gains nothing; the gain is on the render thread. 1.8.9 only.
- Lots of primed TNT: on 26.2 and 26.3, TNT (and other block models drawn
  as entities, falling blocks for one) is drawn on the GPU like held items,
  with the same flash and pulse. Off with `-Dpolarium.blocks=false`.
- Primed TNT is ticked on the helper threads with the other crowd entities
  (the tick that ends a fuse stays on the game's thread). With 10,000 TNT
  in view the client tick dropped from about 1.1 s to about 70 ms a frame.
  Off with `-Dpolarium.parallelTicks=false`.
- Primed TNT no longer goes through every entity near it on each move looking
  for something to bump into (boats, shulkers, minecarts) when the level has
  no such entity: in a pile that search was most of the tick, and it found
  nothing. The answer is the same empty list; any entity that can be bumped
  into brings the full search back.

## 0.31.3

- Fixes a crash when joining servers that spawn mobs in a bundle (SyroMC's shulkers:
  "Network Protocol Error"): a mob still being created has no attributes yet,
  and the game answers scale 1.0 for it, as Polarium now does.

## 0.31.2

- Fixes a crash on 26.3 ("Pose stack not empty") after the crowd path
  failed partway through drawing a player: the poses it had pushed stayed
  on the stack, and the game ended the frame on that. The stack is now put
  back as it was, the crowd path switches itself off as before, and the
  game draws on without it.

## 0.31.1

- Starts next to mods that rewrite the map or item frame drawing (3D Maps,
  for one). The map atlas and the shared item frame models hook into code
  those mods replace; where there is nothing to hook, Polarium now leaves
  maps and item frames to the game instead of stopping it from starting
  ("Critical injection failure ... MapRendererMixin").

## 0.31.0

- **Minecraft 26.3.** 26.3 moved the game's GPU layer to a new API (one
  over OpenGL and Vulkan, shaders compiled to SPIR-V) and opens the render
  passes itself: Polarium's instanced models now draw inside the game's
  passes (transparency stages included), its data goes up before they open,
  and its shaders follow the SPIR-V rules. The new swing animation (a swing
  per hand with its own animation) is worked out the way the game does it.
  Crowd bench, 1,000 players in view (i9-12900KF, RTX 3080 Ti): 33 FPS
  without the GPU path, ~145 FPS with it.
- 26.3 has no name tag renderer of its own any more (name tags are text):
  GPU name tags are off there for now, and tags are drawn the game's way.
  Items with see-through parts go the game's way too (26.3 draws those in
  a later phase of their own).

## 0.30.0

- Item frames are much cheaper, which matters for map billboards (hundreds
  of frames showing maps): every frame used to look its wooden model up
  again each frame, and build the shown item's model even while drawing a
  map. The four frame models (plain or glow, with or without a map) are now
  looked up once and shared, and the item model is skipped when a map is
  drawn. Measured on 350 maps in frames: roughly a third more FPS.
  (26.2 only for now.)

## 0.29.0

- A server can find out Polarium is installed, so it can recommend it
  (or skip a "slow crowds" warning). If the server lists the channel
  `polarium:hello` among its plugin channels, Polarium answers once per
  connection with `{"version":"<its version>"}` (plain UTF-8 JSON, no player
  or computer data). A server that doesn't list the channel never hears
  anything. No Fabric API needed. With Arctic Client installed, Arctic says
  the hello for Polarium (only one mod can read the server's channel list).

## 0.28.1

- Fix: waiting for the GPU before reusing a buffer (new in 0.28.0) could
  wait forever if the GPU never reported a pass done, hanging the game. It
  now waits at most 50 ms, then uses fresh buffers instead.

## 0.28.0

- **Faster everyday frames, not just crowds.** GUI text is cheaper: text
  with no right-to-left characters skips the bidirectional analysis (same
  result, checked against the game's), the scoreboard sidebar's lines are
  kept between frames while they're unchanged, and text drawn again as the
  same text at the same place reuses its laid-out glyphs. In a server lobby:
  about +10% (1,270 to 1,390 FPS on an RTX 3080 Ti, i9-12900KF); limited to
  two slow cores, about +4%.
- A notice in game when a shaders mod (Iris, Oculus) or an entity model mod
  keeps entity models off the GPU, so slow crowds there aren't a mystery.
- Name tags: what decides them (shown, text, score) is worked out once per
  tick; where they hang and the distance, every frame. Checked against the
  game's on every frame.
- Players' capes and flight are only brought up to the frame when shown or
  gliding.
- Mods that pose players only sometimes (emotes) can tell Polarium when
  they do (a `polarium:posing` entrypoint); the rest of the time the GPU
  poses those players. Player Animation Library is recognized.
- GPU buffers are waited on before reuse when a frame draws the crowd more
  than once (the inventory's player preview).

## 0.27.1

- Fix a crash with a spinning compass (no target, another dimension, or a
  recovery compass with no death yet) in the hotbar while other players or
  mobs held one: their states were made on helper threads, and spinning
  compasses share one random source with the HUD's. Item models that change
  by themselves (compass, clock, cooldown, bow, local time, ...) are now
  worked out one at a time on any thread; everything else as before.

## 0.27.0

- **Polonium is now Polarium.** New name, new icon; the mod id is
  `polarium`, its JVM switches are `-Dpolarium.*`, and mods doing their own
  per-frame work register a `polarium:light_state` entrypoint.
- A player's render state carries over ticks where nothing it's made from
  changed (pose, flags, equipment, skin, ...), instead of being made in full
  on every tick: at 5,000 players that was half of the work of making
  states. Checked field by field against states made in full.
- The helper threads' states are waited for only where the game first
  reads them, so the render thread sets up the rest of the frame meanwhile.
- Far-to-near sorts of big crowds (bodies, items, name tags) are about
  three times quicker; the bulk check is made with each render state.
- Fixes: the debug screen's entity count (read 0); a hidden name tag's
  place is cleared as the game does; the 10-second status lines only show
  with `-Dpolarium.debugReports=true`.

## 0.26.0

- Players' bodies are posed on the GPU: each sends its six moving parts
  (head, body, arms, legs) instead of a matrix per part. 5,000 players:
  81 → 92 FPS.
- Works with popular mod sets: Player Animation Library (Emotecraft) and
  Entity Texture Features no longer turn the GPU path and the parallel
  render states off; with them, 3D Skin Layers, Wavey Capes, Not Enough
  Animations and Voice Chat, 1,000 players went from 33 to ~130 FPS.
- Other mods' hooks are now told apart by what they hook: only hooks into
  what Polarium skips turn a feature off (logged with the mod and method).
- Each helper thread looks up its model copies once per job, not per model.
- Polarium has an icon.

## 0.25.0

- A player's render state is made in full once a tick and only brought up
  to the frame between ticks (kept states).
- Render states and visibility worked out in one pass on the helper threads.
