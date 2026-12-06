# Changelog

## 0.33.0 (1.8.9 only)

- Minecraft 1.8.9 (Legacy Fabric): getting into a world and seeing its terrain is
  faster. Nothing about the world, the picture once loaded or what a server sees
  changes; each item has an off switch. Measured on a Ryzen 9 9950X3D with Java
  8u202, render distance 12, joining 15 s after the title screen, medians of 2 to 3
  runs, old paths off against all on in the same jar. "Terrain drawn" is the time
  from the click until 90 % of the sections that end up visible are on screen.

  | | in game | terrain drawn |
  |---|---|---|
  | Existing singleplayer world, CPU only (no-op GPU, about 2,000 FPS) | 0.91 to 0.59 s | 3.19 to 1.66 s |
  | New singleplayer world, CPU only | 3.10 to 2.63 s | 5.30 to 4.63 s |
  | Vanilla server (view distance 10), CPU only | 0.50 to 0.31 s | 2.44 to 2.31 s |
  | Existing singleplayer world, software renderer (14 to 20 FPS) | 0.94 to 0.67 s | 18.5 to 6.6 s |
  | Vanilla server, software renderer (20 to 55 FPS) | 0.57 to 0.34 s | 27.3 to 5.0 s |

  Frame rate after loading is unchanged (fixed bench scene: 3,227 FPS average off,
  3,247 on). A new world is still mostly the game generating its 625 spawn chunks
  on one thread (2.4 of the 2.6 s), which is left exactly as it is: generating
  fewer, later or in another order changes the world a seed gives.
  - `chunkbudget`: finished sections reach the screen at low frame rates. The game
    gives chunk uploads a quarter of a frame, counted from the start of the frame,
    so the tick, the sky and the terrain walk use it up first; what is left is one
    layer uploaded and one section queued for building per frame. Uploads now get a
    quarter of the frame time the game is really running at, counted from when
    uploading starts and never less than the game's own limit, and queueing
    sections for the builder threads is no longer timed (their queue of 100 bounds
    it). This is most of the 18 to 6.6 s above (alone it gives 7.5 s); at hundreds of FPS the game's own
    limit is the larger one and nothing changes. Off with
    `-Dpolarium.chunkbudget=false`.
  - `chunksend`: in singleplayer the world's owner is sent up to 30 chunks a tick
    instead of 10 (the game's own send step run three times, still ten chunks to a
    packet). Render distance 12 arrived in 2.3 s and now takes 0.8 s. LAN guests
    and real servers are untouched. Off with `-Dpolarium.chunksend=false`;
    `-Dpolarium.chunksend.rounds=N` sets the extra runs per tick (default 2).
  - `joingc`: no full garbage collection on the way into a world (the game asks
    for three going into singleplayer, two into a server from the menu and one or two on
    every move between a network's servers; 0.3 s together here on a 512 MB heap,
    more on a fuller one). Leaving a world for the menus still collects. Takes
    precedence over the Arctic Client's own, narrower version of this. Off with
    `-Dpolarium.joingc=false`.
  - `serverwait`: the "Loading world" screen ends when the singleplayer server is
    ready instead of at the next 200 ms check. Off with `-Dpolarium.serverwait=false`.
  - `builders`: 3 chunk builder threads on 8 logical processors and 4 from 10 up,
    instead of always 2 (one more 10.5 MB buffer set per thread). About 0.5 to 0.9 s of
    the software renderer numbers; next to nothing where uploads or the server
    are the limit. Off with `-Dpolarium.builders=false`;
    `-Dpolarium.builders.threads=N` picks the count (2 to 4).
  - `listids`: sections take their display list ids from blocks of 4,096 instead
    of one glGenLists call each (10,000 calls in one frame at render distance 12).
    The frame that sets a world up went from about 100 ms to 75 ms on Mesa. Off
    with `-Dpolarium.listids=false`.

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
