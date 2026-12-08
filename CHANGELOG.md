# Changelog

## Unreleased

Polarium on the most-played older versions. What each one gets is what its
Minecraft can take without changing what is drawn; the README's Versions table
has the summary.

- Minecraft 1.21.11 (Mojang's names, Fabric Loader 0.16.9+, no Fabric API): the
  CPU side, as on 26.1.2 and 26.2. Other players' ticks and entity render
  states on the helper threads, kept states made in full once a tick and
  brought up to each frame, kept name tag texts, scoreboard sidebar lines and
  GUI text, the item model lock, the primed TNT collision skip, and maps in
  item frames not building the item under them. Not on 1.21.11: the GPU path
  (staged uploads, bind groups, submit nodes and prepared render types are
  26.2's), shared item frame models, the name tag distance attributes (1.21.11
  has none) and `-Dpolarium.checkTags`. The game is obfuscated before 26.1, so
  the compatibility checks and the lookups by name map Minecraft's names
  (intermediary) at run time.
- Minecraft 1.21.4 and 1.21.1: the tick side. Other players and primed TNT are
  ticked on the helper threads (their particles, sounds, level events and
  moves between entity sections held back and done in order on the render
  thread), nothing is walked when no attribute changed, an entity's scale is
  kept until its attributes change, primed TNT skips the search for entities
  to bump into when the level has none (left to Moonrise when it is
  installed), `polarium:hello`, and ZIP resource packs and datapacks are
  indexed. Off switches as on 26.x (`-Dpolarium.parallelTicks=false`,
  `-Dpolarium.zipIndex=false`, `-Dpolarium.off=true`).
- Minecraft 1.20.4 and 1.20.1: the same tick side without the two attribute
  shortcuts (scale is not an attribute before 1.20.5, and the game does not
  clear its set of changed attributes there) and without `polarium:hello`
  (custom payloads are not typed before 1.20.5).
- On 1.21.1, 1.20.4 and 1.20.1 two things differ from later versions and are
  handled: every entity's tick notes its steps in the level's one profiler
  (helper threads get the profiler that notes nothing), and the sound of
  drinking takes its pitch from the level's random numbers (a player using an
  item is ticked the game's way).
- Not on 1.21.10 and older, with the reason:
  - Parallel render states, kept states and everything built on them (kept
    name tags, item model lock, maps in item frames): from 1.21.2 to 1.21.8
    each renderer reads an entity into one reused state object and draws it
    at once, entity by entity, so there are no per-entity states to make on
    other threads or to keep between frames; before 1.21.2 there are no
    render states at all.
  - The GPU path: it is made of 26.2's rendering API.
  - Scoreboard sidebar and GUI text caches: they hook the GUI render states
    of 1.21.6 and later.
- Not on 1.16.5 (it keeps ZIP pack and datapack indexing only): its client
  keeps entities in per-chunk lists that every entity's own tick edits when it
  crosses a chunk border, and the level's tick loop is a different one; ticking
  players in parallel there would be a rewrite, not a port.
- Fixed, every version with parallel ticks (26.x too): a player looking for
  someone to push asks the players near it whether they can be pushed, which
  asks each for the block it stands in, a value the entity fills in the first
  time it is asked and clears when it moves on. Asked from another helper
  thread, that could hand out the empty slot (a NullPointerException in
  `onClimbable`, after which parallel ticks stayed off for the session) or put
  back the block the player had just left. Other threads now look the block
  up without keeping it.
- `-Dpolarium.bench=ticks` on the tick-side versions: 2,000 client-side
  players walking across entity sections (some sprinting, some swinging) and
  200 primed TNT, 600 ticks, then one number made from every position, turn
  and animation, which must be the same with `-Dpolarium.parallelTicks=false`
  as without. On 1.21.4, 1.21.1, 1.20.4
  and 1.20.1 a run with parallel ticks off and two with them on ended in the
  same state each (601 parallel batches, no failure), and the level's entity
  tick went from 12-15 ms to 6-7 ms (8 threads, a shared machine without a
  GPU: a check that it works, not a benchmark). 1.21.11 was run with the
  crowd bench (400 client-side players) without errors. The race fix was not
  run on 26.x here (built, mixcheck and unit tests only).
- Minecraft 1.12.2 (Legacy Fabric): the legacy renderer optimizations of the
  1.8.9 build, each with its switch: `terrain` (the visible-section walk on
  flat arrays), `clouds` (fancy clouds from a cached list), `entities`
  (entities found from the entity list), `openfaces` (the camera section's
  flood fill kept until a block changes) and `regions` (one `glCallLists` per
  region and layer). `regions` is for display lists only, and 1.12.2 has VBOs
  on by default, so it does nothing until VBOs are turned off. The 1.8.9 bug
  fixes (`look`, `packurls`, `heldkeys`) stay 1.8.9 only: Minecraft fixed them
  itself by 1.12.2. Checked headless (llvmpipe): all 14 mixins apply, the
  terrain walk's self-check (`-Dpolarium.terrain.verify=true`) found 0
  mismatches in three runs of over 1,500 walks each, and a frozen view with
  every switch on differs from every switch off no more than two runs with
  them off differ from each other (water, clouds and animals move). No speed
  numbers for 1.12.2 yet: the test machine has no GPU.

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
