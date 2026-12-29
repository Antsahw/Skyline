# Handoff to Claude Code (2026-12-24)

Read with CLAUDE.md. Branch `multiversion`; last commits b2bb34c79e and the one after it, not pushed.

## Rules
- Never push to iaxivers'/horizon-rust. Don't push at all unless Anthony asks.
- Short answers. Say what is and isn't compiled or tested.
- Generic fixes over mod-specific hacks. Leave 1.12 as is.
- Commit as Anthony, explicit paths only (the index holds his own staged files).
- Implement pending fixes first, then build the game once.

## Run
`./run-skyline.sh` (`SKIP_BUILD=1` only runs, `WORLD=` picks the world).
The client has `--control-socket PATH`: line commands such as `chat /...`, `tp X Y Z`,
`look YAW PITCH`, `give ITEM N`, `hotbar N`, `mouse right click`, `screenshot FILE`, `status`.

## Tests
    export HORIZON_NEO_MODS=<folder with create-1.21.1-6.0.10.jar> HORIZON_RUNTIME_CDS=0
    cargo test -p horizon-jvm-remote --test neoforge121 -- --test-threads 1
    cargo test -p horizon-jvm-remote --test world121 -- --test-threads 1
Without HORIZON_NEO_MODS the Create tests pass without testing anything.
NeoForge platform jar: `bash tools/java_bridge/build121neo.sh`.

## State on 2026-12-26, 09:00 (after the night's work, docs/skyline-roadmap.md section 14)
The list below is done. Nothing is committed. What was found in the night: docs/java-bridge-121.md ("Found by placing and clicking",
"Found by looking at a picture of each") and the end of docs/java-bridge-120.md. Test scripts: target/skyline-test/scratch-keep/README.txt.
1.7.10 (LOTR, Electrical Age): docs/roadmap-1710.md, "2026-12-26".
Known and open:
- REI on Fabric 1.21.1 shows its list only with its option `newFastEntryRendering` off.
- Immersive Engineering's conveyor and feedthrough items (Forge 1.20.1) have no picture; Amendments' tool hook on Fabric 1.20.1 neither.
- The pack uses about 11 GB (Java 6, the game 4 to 5) and loads in 7 to 9 minutes when mods or the bridge changed, about 70 s after that.
- With Terralith in a pack the biomes of Biomes O' Plenty, Biomes We've Gone, Regions Unexplored and Nature's Spirit don't show.

## Done: make Create 1.21.1 playable (Anthony's report, 13:40)
1. Large water wheel placed with /setblock is invisible.
   Likely cause (read from code, not yet fixed): `render_block_entities` and `render_block_in_world`
   in crates/horizon-jvm-remote/src/mirror121.rs drop the returned actions. A block entity made
   during a draw is marked as sent by Mirror121.finish and never reaches Horizon, so it never
   ticks or draws. `drawn::placed` also records only states drawn by code.
   The last commit hides the still model, so such a block now shows nothing.
2. Creative motor: no way to set its value. In Java you hold right-click on the box on its side;
   that screen is client-side and Skyline probably doesn't run it (unconfirmed).
3. Motor not turning a large cogwheel. Not reproduced: motor, shaft, gearbox, shaft, large cog
   turned in the cloud. Ask for the exact layout or rebuild it in game.

## Not checked
Clicks inside Create screens; sliding door animation; other sliding doors; large water wheel
powered by water. 3D block previews in screens are left blank on purpose.

## Later
- 1.20.1 Forge addons with 1.21.1 Create. Test jar in horizon-java-bridge/addons-1.20.1/
  (Extended Cogwheels, keep 1.20.1). Anthony has not chosen: adapter (recommended) or converter.
- SeedGen Vulkanite after its release, if the licence allows.
