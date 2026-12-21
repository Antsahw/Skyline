# Java bridge performance

Where the bridges' time goes, what was fixed, and what comes next. Nothing here was measured yet: the
fixes come from reading the code; the logs below are for measuring them.

## How to measure

- **1.7.10:** a turn that takes 30 ms or more says where its time went:
  `1.7.10 mods: a slow turn: 84.2 ms (their tick 61.0, mobs 12.3, ...)`. Set `HORIZON_1710_SLOW=<ms>`
  to change the threshold (`HORIZON_1710_SLOW=0` logs every turn).
- **26.3 in-process Java:** `HORIZON_JAVA_PROFILE=1` sums each call site's time every 200 ticks
  (`java_profile.rs`; the Java side's `HorizonProfile` does the same).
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

## Next, in order of what they should win

1. **The calls still waited for:** `breakBlock`, `get`, `spawn`, `riding`, `generate`, `loot`, `tiles`, and the
   clicks' and screens' calls (rare, or every 20–100 ticks).
2. **Batch a turn's calls into one round trip:** a `batch` call taking `name(args)...` and answering each. A
   turn makes about 10–20 calls; each is a pipe round trip plus a hop onto their server thread.
3. **The 1.7.10 turn off the game thread.** The turn reads and writes `Game` (mobs, blocks, items), so it would
   be split: the game thread hands it a snapshot (player, blocks changed, new items) and applies what came back
   on the next tick. Horizon's tick then never waits on the runtime at all. Largest change, largest win.
4. **Terrain and the turn on separate connections.** Chunk generation in Middle-earth holds the one connection;
   the turn skips (mobs freeze) while a run of chunks is made, and a click can wait up to 2 s
   (`lock_interactive`). A second connection for terrain lets both go at once.
5. **Ground sync by change, not by scan.** Each mob reads 150 blocks every 6 ticks (`java1710_ground`) and
   builds a name string for each; a flying thing does it every tick. Keeping it from Horizon's block-change
   events (or a per-chunk version counter) would make it nearly free.
6. **Models for things** (smoke rings, bolts) are captured on their render thread every 40 ticks and on each
   tilt: cache by the thing's kind and pitch bucket.
7. **1.20.1 and 1.21.1:** each tick lists every mod block entity of the level (`tick_java120_block_entities`,
   `tick_java121`) and sends their positions; keeping the list as block entities are added and removed would
   save the walk over all of them.

Not checked here: the 26.3 in-process bridge (it has its own profiler), and the renderer.

## Memory

Up to five JVMs run besides the game (1.7.10, 1.20.1 Forge and Fabric, 1.21.1 Fabric and NeoForge), each
allowed 3 GB.

Done (`child.rs` `pause_options`, for every remote runtime):
- Compact object headers (JDK 25): every object 8 bytes smaller; off with `HORIZON_RUNTIME_COMPACT=0`.
- String deduplication.
- ZGC kept near half its allowed heap (`SoftMaxHeapSize`), free heap given back after 30 s idle.
- `HORIZON_RUNTIME_GC=g1`: G1 that gives free heap back (the least memory, longer pauses).

Next:
1. Start a runtime only when its mods are there, and stop it when no world uses them (one with no mods of
   its own still loads a whole game).
2. Heaps sized by the mods loaded, not 3 GB each.
3. A class-data archive per runtime (`-XX:+AutoCreateSharedArchive`, as the 26.3 JVM has): class data mapped
   from a file instead of built in each process's memory, and faster starts.
4. Fewer JIT and GC threads per runtime (`-XX:CICompilerCount`, `-XX:ConcGCThreads`): five JVMs each sized
   for the whole machine.
5. One runtime for both 1.21.1 loaders, or 1.20.1's Forge and Fabric in one.
