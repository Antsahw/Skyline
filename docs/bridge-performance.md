# Java bridge performance

Where the bridges' time goes, what was fixed, and what comes next. The first fixes here came from
reading the code, unmeasured; measured numbers are in [skyline-roadmap.md](skyline-roadmap.md) (4) and
[java-bridge-121.md](java-bridge-121.md#a-real-create-factory-2026-12-26).

## How to measure

- **1.7.10:** a turn that takes 30 ms or more says where its time went:
  `1.7.10 mods: a slow turn: 84.2 ms (their tick 61.0, mobs 12.3, ...)`. Set `HORIZON_1710_SLOW=<ms>`
  to change the threshold (`HORIZON_1710_SLOW=0` logs every turn).
- **26.3 in-process Java:** `HORIZON_JAVA_PROFILE=1` sums each call site's time every 200 ticks
  (`java_profile.rs`; the Java side's `HorizonProfile` does the same).
- **Every bridge, in the game's own spike capture:** each Java bridge's part of a tick is a span of its own
  (`tick_java1710`, `tick_java121`, `tick_java120_mobs`, ...), so the game's slow-tick reports (`HORIZON_SPIKES`)
  name which bridge took the time.
- **GC:** `HORIZON_RUNTIME_GC=g1|parallel|serial|default` changes the runtimes' collector (ZGC by default),
  to compare.

## Why 1.7.10 had lag spikes

Horizon's game thread runs the 1.7.10 turn inside its own tick and waits on every call to the runtime.

1. **Every call to their server thread waited for that thread's tick to end.** The runtime's server ticks on
   its own; requests were served only in the wait between two ticks. A call made mid-tick (a LOTR tick with
   100+ NPCs, a chunk save, a GC) held Horizon's tick until theirs ended.
2. **Each request cost a millisecond or more of polling** (`Thread.sleep(1)` between looks at the queue), and a
   turn makes a dozen or more: 10–25 ms of a 50 ms tick.
3. **The near-player scan of their blocks was O(area × known).** Every 5 ticks, 17×17×13 places were each
   checked against a list of every block of theirs ever seen (`known.iter().any`). In Middle-earth, where
   all blocks are theirs and the list grew with every walk, this was tens of millions of comparisons every
   5 ticks: a spike every quarter second that grew the longer you played.
4. **The runtimes ran G1 at default settings** (aims at 200 ms pauses); a GC pause there is a pause in
   Horizon's tick.

## Fixed

| What | Where |
|---|---|
| Requests wake the server thread at once (a blocking queue), no polling | `World1710.pump` |
| Requests that came during their tick are answered at its end, not after the next tick's start | `World1710.Ticks` |
| The entity list (every tick, the biggest call) is a snapshot made at each tick's end: read without waiting | `World1710.entities` |
| Their blocks are a map by place, pruned beyond 96 blocks from the player | `KNOWN`, `tick_java1710_turn` |
| All remote runtimes (1.7.10, 1.20.1 Forge/Fabric, 1.21.1 Fabric/NeoForge) run ZGC (pauses of about 1 ms) | `child.rs` `pause_options` |
| 1.21.1: block entities' owner read from the block's name, not a full state string built for each one every tick | `tick_java121` |
| A slow turn's breakdown in the log | `Spans` in `java_mods_1710.rs` |
| Mob and thing models drawn off the call (a helper thread waits for their render thread's frame; Horizon asks again until ready). The "mobs" spikes of 100–400 ms | `modelAsk` |
| Mobs' looks, drops and dimension changes made at their tick's end; the player's move and the ghosts' moves sent without waiting (their answers a call late) | `lookOf`, `drops`, `changes`, `playerLater`, `ghostsLater` |

## Roadmap

Each objective: what it saves, and its state (`[x]` done, `[-]` looked at and left, with why, `[ ]` to do). Done ones are built blind (not compiled here) until a build says
otherwise.

### Phase 1: nothing in a turn waits for their tick (done)
- [x] Blocking request queue, requests served at tick end too.
- [x] Snapshots at their tick's end: entities, looks, drops, dimension changes.
- [x] Not waited for: player and ghost moves, models (helper thread).

### Phase 2: the turn's own work (Horizon's side)
- [x] **O1** Their-blocks check without rebuilding the map each tick: only changed places touched, a quarter of the
  map looked at each tick, far ones let go every 5 s. (Middle-earth: up to 100k places rehashed every tick.)
- [x] **O2** Ground for a mob sent again only when it moved to another block (or every 3 s), not every 6 ticks.
- [x] **O3** Flying things' models by kind and tilt (10° steps): a bolt's model drawn once a tilt, not each arrow.
- [x] **O4** `batch`: several calls in one round trip (`Runtime1710.call_many`); the player's look goes with their tick's call.

- [x] **O1b** Horizon's item id to theirs by a map made once (`runtime_item` searched the mapping's thousands of
  items for each dropped item and worn piece, each tick).

- [x] **J1** Their side: fields and methods found by name once per class (`Content1710.member`). Each look walked up
  the classes with an exception thrown for each class without it: an LOTR NPC's position was five exceptions, for
  every field of every entity, every tick, on their server thread.

### Phase 2b: the mobs' part (from the first slow-turn logs: 30–300 ms a turn in "mobs")
- [x] **M1** A slow turn's line says its calls to the runtime and where the mobs' part went (entities, ground,
  stand-ins, looks and models, moves, hurts).
- [x] **M2** A mob without a model yet asks for it every 10th tick, not every tick (a call or two each).
- [x] **M3** A mob's look never waited for: "?" until their tick's end has made it; its model waits for it.
- [x] **M4** The other players' ghosts sent by `async` (a call made on a thread of the runtime's own).

- [x] **M5** Their client joining their world for the HUD (seconds: the 2–10 s "hud, keys" turns) made by `async`,
  looked for every 10 ticks (`joined`), never waited for.
- [x] **M6** Their save for a world opened off the call (`openWorldAsk`): the turn waits a tick at a time, chunks are
  asked again, until it is open (it was a 2 s freeze at the start).

### Phase 2c: chunk generation in their dimensions (Middle-earth)
- [x] **C1** A chunk asked for and asked again (`chunkAsk`), the runtime's connection held for each ask only: the
  game's turn no longer skips (mobs freeze) while their server makes a run of chunks.
- [x] **C2** Made a chunk at a time between their ticks, in a queue of their own (`CHUNK_WORK`): after every request,
  only when 15 ms or more are left before their next tick (or one every half second), at most 24 waiting. (First made
  in the requests' queue: a run of chunks held every request behind it for seconds, a save among them.)
- [x] **C3** The mapping's names copied once for all chunks, not for each chunk (thousands of names a chunk).
- [x] **C4** Chunks made ahead away from the player (two beyond, with the four around each). Several chunks in one
  ask is not needed: each ask is short now.
- [-] **C5** The chunk's text as bytes: not done. It is run-length coded already (a run a column: a few hundred
  bytes), read on a worker thread; bytes would save microseconds a chunk.
- [-] **C6** Their chunks made on more than their server thread: not done. 1.7.10's generation and population touch
  the world's shared state (the chunk map, LOTR's structure and road data, Forge's events) without locks; a second
  thread would corrupt worlds. What could be done instead: a second runtime process for terrain only (memory: a
  whole game more).

### Phase 2d: 1.20.1 and 1.21.1
- [x] **N1** Mod-block checks by the block's name, not a state string written out for each (random ticks: 72 a tick,
  hoppers, owners, block renders, block entities).
- [x] **N2** The mobs' message written straight from the kept entries (megabytes a tick were copied twice).
- [x] **N3** A mob's meshes sent to the players' games only when they changed (a hash of them; `"k":1` keeps the
  last), not every tick for every mob (megabytes a tick, parsed by each game).
- [x] **N3b** The mob meshes are binary end to end: `renderEntitiesBin` (`Render120.renderBinary`,
  `Render121.renderEntitiesBinary`: f32 vertices, no number formatting) instead of JSON; Horizon keeps each mob's
  bytes untouched (`split_looks`), and the players' games get the JSON heads, a 0, then the changed meshes'
  bytes (`"mb":[offset,length]`, read by `decode_meshes`). Old JSON (`"m"`) is still read. Still open, if mobs
  stay in the spike reports: parts once and only their rotations per tick (the renderers would have to be
  posed generically, which GeckoLib and custom renderers make hard).
- [x] **N4** Far mobs drawn every few ticks (it was so already: `Render120`).

### Phase 3: memory and start-up
- [x] **O5** A class-data archive per runtime (`-XX:+AutoCreateSharedArchive`), keyed by its class path.
- [-] **O6** Fewer JIT compiler threads per runtime: left as it is (fewer compilers make every runtime slow to warm up; to try by measuring).

### Phase 4: structural (needs measuring first)
- [-] **O7** The 1.7.10 turn off the game thread: the game hands it a snapshot, applies its answer next tick. With
  phase 1, little of the turn waits on the runtime any more; worth it only if the slow-turn log still shows "their
  tick" or the mobs' calls. Not to be done blind: it moves every part of the turn.
- [-] **O8** Terrain (chunk generation in their dimensions) on its own connection, so the turn never skips. Not needed
  now: a chunk's ask is short (C1), and the turn goes before the terrain's asks (`TURN_WANTS`). Needs the
  child to take a second connection (the launcher's protocol): to do with a build at hand. Meanwhile a chunk's
  call waits less (phase 1), so it holds the connection for less.
- [x] **O9** A runtime starts only when its mods are there (it already did). Heaps stay capped at 3 GB: a smaller
  cap risks running out of memory in a big world (Create contraptions); ZGC keeps the heap near half of it anyway.
- [x] **O10** 1.20.1/1.21.1 block entities: left as a walk each tick. Measured by reading: a walk over the block
  entities' map with a namespace check each is microseconds; the cost was the string built for each (gone, N1).

## Memory

Up to five JVMs run besides the game (1.7.10, 1.20.1 Forge and Fabric, 1.21.1 Fabric and NeoForge), each
allowed 3 GB.

Done (`child.rs` `pause_options`, for every remote runtime):
- Compact object headers (JDK 25): every object 8 bytes smaller; off with `HORIZON_RUNTIME_COMPACT=0`.
- String deduplication.
- ZGC kept near half its allowed heap (`SoftMaxHeapSize`), free heap given back after 30 s idle.
- `HORIZON_RUNTIME_GC=g1`: G1 that gives free heap back (the least memory, longer pauses).

- The in-game 26.3 JVM has compact object headers too (`horizon-jvm`).

### Where the RAM goes with every runtime up

Counted from the code, not measured yet (R1 is for that):
- Heaps: five children at `-Xmx3G` each, so up to 15 GB of allowed heap. The 26.3 JVM inside the game has no
  `-Xmx`, so the JVM's default applies (a quarter of the machine's RAM).
- Off the heap, per JVM: metaspace (a modded game's classes: 200–600 MB), the code cache (up to 240 MB),
  thread stacks, GC data (ZGC needs more headroom than G1), and glibc malloc arenas. With many threads, the
  arenas alone can add hundreds of MB of RSS per process.
- 1.7.10 also opens a real hidden GL display (its screens draw through it, `Gui1710`). Its stitched texture
  atlas with mipmaps sits in the heap and in the driver's memory.
- Every child loads a whole Minecraft client plus its integrated server, even with only a few mods.
- Each child sizes its JIT, GC and fork-join pools for the whole machine: five JVMs, each acting as if alone.

### Phase 5: RAM with every runtime up

- [x] **R1** Measure first. With `HORIZON_MEM=1`, every 30 s log each runtime's RSS and PSS (from
  `/proc/<pid>/smaps_rollup`; PSS shows what the shared class archives save). Also log heap used and
  committed, metaspace and code cache, from a `memory` call: `MemoryMXBean` and the memory pools. Once per
  run, write a class histogram (`jcmd <pid> GC.class_histogram`) of the largest runtime, to find mods'
  caches.
  Done: `Memory.java` in each runtime (`[horizon-mem]` lines with `HORIZON_MEM=1`, the live heap to a file), and `child.rs` `watch_resident` (RSS/PSS/swap every 30 s). The class histogram: by hand, `jcmd <pid> GC.class_histogram`.
- [x] **R2** One RAM budget instead of 3 GB each. The budget is the machine's total RAM minus the game and
  2 GB of headroom, split by need. Keep each runtime's measured peak heap (R1) next to its cache and start
  it with about 1.5× that next time; before any measurement, size by its mod count. A small `-Xms`.
  `HORIZON_RUNTIME_HEAP` overrides it.
  Done: `child.rs` `sized_heap`: 3x the live heap measured last run (at least 1.5 GB), at most half of the RAM beside 4 GB for the game; the given 3 GB until a first measurement.
- [x] **R3** Choose the GC by the budget: G1 that gives memory back (already there as `g1`) when RAM is
  tight, ZGC when there is room. ZGC needs more headroom to keep its pauses short, so five ZGC heaps cost
  the most.
  Done: G1 by default under 16 GB of RAM (`HORIZON_RUNTIME_GC` still chooses).
- [x] **R4** `MALLOC_ARENA_MAX=2` in each child's environment. glibc gives each thread up to 8× cores
  arenas, which in a JVM with many threads is RSS that nothing uses. This is a well-known JVM RSS fix and
  is free.
  Done (`child.rs`).
- [x] **R5** Size each child for its share of the machine: `-XX:ActiveProcessorCount` (for example
  cores / number of runtimes, at least 2). That limits GC workers, JIT threads and the common pool at once,
  so there are fewer stacks and less GC data, and the five JVMs stop fighting over the cores. Also
  `-XX:ReservedCodeCacheSize=128m` (a runtime runs far less code than a client that draws).
  Done: `-XX:ActiveProcessorCount` = half the cores, 2 to 4 (`HORIZON_RUNTIME_CPUS`). The code cache is left: its 240 MB is only reserved, what is used is what counts.
- [-] **R6** One JDK for every child (`find_java` per loader can pick different ones). The JDK's own
  class archive is then mapped once and shared across all of them; with different JDKs each maps its own.
  Not done: the loaders need different Javas (Forge 1.20.1 17-21, 1.7.10 the newest for compact headers); the `HORIZON_*JAVA_HOME` variables set to one JDK do it by hand where the mods allow.
- [-] **R7** Start late. When 1.7.10's content cache is current, open the 1.7.10 runtime with the world
  that uses it, not at the game's start. The same goes for 1.20.1/1.21.1 when the opened world has none of
  their content. Stop a runtime when the world closes and the next one doesn't need it.
  Not done: the runtimes already start only when their mods are there, beside the game's start (in the background). Starting at a world's open would put their whole load (minutes for a big pack) into joining it; stopping one when no world needs it is left until the RSS lines (R1) show it matters.
- [x] **R8** 1.7.10's hidden game: `mipmapLevels:0` and the smallest settings in its `options.txt` (the
  atlas about a third smaller, nothing drawn needs mipmaps). Also check whether its sound system and music
  are loaded (heap and threads for nothing).
  Done: `mipmapLevels:0`, no anisotropic filtering, sound at 0 in its `options.txt` (`forge1710.rs`); its sound engine was already silenced (`Transformer1710.silent`).
- [x] **R9** If the kernel runs out of memory, let it kill a runtime rather than the game: write
  `oom_score_adj` (for example 500) for each child. The bridge then reports the runtime lost instead of
  the whole game vanishing.
  Done: `oom_score_adj` 500 (`HORIZON_RUNTIME_OOM_SCORE`).
- [-] **R10** The game's own 26.3 JVM gets its share of the budget too (an `-Xmx` from R2, not a quarter
  of RAM).
  Not done: that JVM is in the game's process (no environment of its own), and its G1 already gives back what it doesn't use; a cap would only risk the 26.3 mods running out.
- [-] **R11** (large, last) Fewer runtimes: both 1.21.1 loaders in one, or 1.20.1 Forge and Fabric in one
  (as Sinytra Connector does). Each runtime saved is a whole game less, but it is risky for mod
  compatibility.
  Not done: risky for mod compatibility; for when R1 shows a whole runtime is too much.

### Phase 6: more speed (ideas from what is left)

- [-] **S1** 1.20.1/1.21.1 mobs still wait in the game's tick: `tickEntities` and `renderEntitiesBin` are
  blocking calls under the runtime lock. Pipeline them as 1.7.10's are: ask at the end of a tick, collect at
  the next one (one tick of delay, which the window's interpolation hides).
  Not done: during their tick the runtimes read Horizon's blocks through calls back (`World120`), served on the game's thread; a tick that runs while the game moves on would need those reads answered from elsewhere (a block copy on their side). The mob reads are already kept for a few ticks (`MOB_READS`), and S3 takes a round trip off.
- [-] **S2** Tick the runtimes in parallel. `tick_java120_mobs` goes through the loaders, then 1.21.1, one
  after another; they are separate processes, so the calls can run together and a tick costs the slowest
  one, not the sum.
  Not done for the same reason: their calls back read the game's world, which isn't shared between threads.
- [x] **S3** `call_many` batching for 1.20.1/1.21.1, as 1.7.10 has (several pipe round trips a tick
  become one).
  Done for 1.20.1: `tickEntitiesAndLooks` (tick and looks in one call). 1.21.1 is left: with two 1.21.1 runtimes their answers are merged, and the looks' ids would need the second one's offset.
- [x] **S4** Mesh vertices as f16 (positions relative to the mob, UVs, normals as bytes): half of N3b's
  size again.
  Done: places and UVs as 16-bit steps of the mesh's largest, normals as bytes (18 bytes a vertex).
- [-] **S5** Draw only the mobs in a player's view cone (`Render120`/`Render121`), not every one within
  range: about half of them on average.
  Not done: Horizon doesn't tell the runtimes where players look (`PlayerHere` is uuid, name, place), so it needs that first; a mob outside the view would then keep its last look, sent with `"k":1`.
- [-] **S6** Shared memory (memfd) for bulk answers (meshes, chunks, entity snapshots) instead of copying
  them through the pipe: for when R1/the spike reports show pipe time.
  Not done: for when R1/the spike reports show pipe time; S3, S4 and N3b cut the bytes first.
- [x] **S7** 1.7.10 entity snapshots as changes only (moved, new, gone) instead of every entity every
  tick.
  Done another way: the snapshot is still whole (Horizon needs every entity to know which are gone), but written without `String.format` (thousands of Formatters a tick on their server thread, `World1710.fixed`).
- [x] **S8** Start all runtimes at once if they are started one after another today (startup time, check
  first).
  Already so: each runtime starts on a thread of its own beside the game, and the two 1.20.1 loaders' content is made side by side.
- [x] **S9** (found while doing S3) Each call into a 1.20.1/1.21.1 runtime ended by saving every block entity it
  held to NBT text, to compare with Horizon's copy. Now only those that called `setChanged` (a mixin), and all of
  them every 20th call for a mod that changes one silently.
- [x] **S10** (found too) Each call from Horizon listed the runtime's methods again (`getMethods` copies them
  all): now listed once (`ClassValue`), in Boot120/Boot121 and the Forge/NeoForge runtimes.

### From the 12:23 run's log (all four runtimes, 9 GB, slow Middle-earth chunks)

- [x] **F1** 1.7.10's integrated server kept view distance 12 (its hidden client's default: 625 chunks, a row of 25 made
  in one tick at each chunk crossed, seconds in Middle-earth). Now 8 (`renderDistance:8` in its `options.txt`).
- [x] **F2** Horizon's polls (`grounds`, `spawnable`, `contents`, `changes`, `tiles`, `chat`, `drops`, `hanging`) waited
  for such a tick ("spawning 8577 ms"). Now answered "busy" when their server thread is 30 ms into a tick, or taken
  back after 40 ms not begun (`World1710.MAY_SKIP`), and asked again later; a chest's loot waits for a later turn.
- [x] **F3** ZGC on a 16 GB laptop (15.3 GB reported was over R3's line), with no compressed pointers: G1 now under
  32 GB.
- [x] **F4** `fetch1710.py` rewrote lwjgl3ify's patches jar each run: 1.7.10's class archive never matched. Now written
  only when it differs; and no archive at all for a runtime with its own system class loader (1.7.10's: the JVM
  archives none of its classes), which was only dumped again at every exit.
- [x] **F5** A platform jar older than `tickEntitiesAndLooks`/`renderEntitiesBin` (the run command rebuilds only
  1.7.10's): asked the old way, JSON made binary in Horizon, with a warning to rebuild.
- [x] **G1** 1.7.10 screens lagged: each changed frame was the whole window's pixels (1080p: 8 MB, base64 in JSON,
  through the runtime's pipe and the window's channel). Now at the gui scale's pixels (what screens draw is pixel art
  at that scale; `HORIZON_1710_FULL_GUI=1` for full size) and zlib'd (`"rgbaz"`): a few hundred KB or less.
- [x] **G2** Closing a screen waited for their render thread (3 s at most) and, for a block's or a mob's screen, for
  their server thread (20 s at most; seconds while it made chunks): a close that timed out left the screen open there
  (Gandalf's could not be left). Both are queued now, not waited for.
