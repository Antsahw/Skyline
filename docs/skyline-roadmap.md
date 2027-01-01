# Skyline: roadmap, and what was seen

## To do

- [x] **The player is told when a mods' JVM fails or dies, and why** (2027-01-01): a screen over the title, a chat line in a
      world, each with a button to the log (`horizon_jvm_remote::trouble`, `java_trouble.rs`). Test:
      `scratch-keep/trouble_all.py`. Not covered: the 26.3 mods, which still end the game when they can't start.
- [x] **Memory by the number of mods** (2027-01-01): 3 GB, and more from a hundred jars on; one that runs out is started again
      with twice as much (`heap.rs`).
- [x] **What 1.21.1 has and 1.20.1 doesn't** (begun 2027-01-01). Done, the same on Forge and Fabric as on NeoForge 1.21.1:
      machines see and push the players (fans), blocks let one player through (crushing wheels), only changed machines are drawn
      again, blocks known between calls, changes told now and then: 1,200 Create shafts took 19 ms a tick, now 7. Then the loader's
      events (damage, mining speed, 32 kinds: 29 heard on Forge with `told.py`; Fabric's ten all heard, `told_fab.py`), loot modifiers, the mods' own particles, and the
      blocks and items 26.3 renamed (`short_grass` is `grass` to them). Items held in use and the
      crafting event work (`shapes_fab.py`, `told.py`); a block whose shape changes without its mod saying so is followed. The
      free camera and the lag tool too. Tests in `scratch-keep/`: `create_moves.py`, `create_tps.py`, `create_still.py`, `create_keep.py`.
- [x] **What mods' machines show by themselves** (2027-01-01, 1.20.1 and 1.21.1): the client's tick of those within 16 blocks of a
      player runs, a millisecond a tick at most, and its particles and sounds reach Horizon (a cooking pot's steam, `steam.py`);
      before, both were dropped. 1.21.1 has blocks' ambient effects too now (`animateTick`: a lit stove's flames).
- [x] **1.7.10: Horizon's blocks and the mods' beside them** (2027-01-01): redstone, hoppers, bone meal, fuel, tooltips, 15 kinds of
      events ([java-bridge-1710.md](java-bridge-1710.md), phase 57, with what is left).
- [x] **A log for each version's mods** (2027-01-01): `logs/forge-1.7.10.log`, `logs/neoforge-1.21.1.log`..., the last run's as
      `-previous.log`; `latest.log` keeps the game's own. `HORIZON_JAVA_LOG=all` writes them there too.
- [x] **Villagers trade the mods' items, and the mods' own professions exist** (2027-01-01, 1.21.1 and 1.20.1): found by comparing what
      487 jars listen to with what the bridge tells (`events_used.py`); [java-bridge-121.md](java-bridge-121.md), last section.
- [ ] **The loaders' own test mods, read with the report of what is lost** (Anthony, 2027-01-01): NeoForge's, Forge's and Fabric's test
      mods in the game (`target/skyline-test/{nftest,fgtest,ftest}`), then `tools/java_bridge/dropped.py` on each: they listen to
      nearly every event, so what never comes shows. First for the pickup of items (`ItemEntityPickupEvent.Pre`, `EntityItemPickupEvent`),
      then players' data kept through death (`PlayerEvent.Clone`) and tools that change blocks (`BlockToolModificationEvent`).
      `scratch-keep/events_used.py` says which events the mods here use and the bridge never names.
- [ ] **Parallel Tick** is in the game's settings again (Performance), off by default. It is right (`HORIZON_PARALLEL_TICK=verify`,
      `scratch-keep/par.py`) and does little: nothing with 400 animals, a tenth with 900 dropped items.
- [x] **Mobs' own ticks side by side: measured, left out** (2027-01-01, `scratch-keep/crowd.py`). On one thread 3,000 cows take
      22 ms, 1,500 zombies 10, 1,000 villagers 14: a world has to hold thousands before it would help. The code
      (`creatures/mob_islands.rs`, feature `upstream-parallel-mobs`) compiles and nothing calls it.
- [ ] **Upstream, without its 26.4**: 84 commits taken 2027-01-01 (speed, memory, shader API) as they are, 15 shader ones fitted by hand.
      `scratch-keep/fits.py` and `chain.py` say what fits, `is264.py` what may carry 26.4 in, `picks.sh` and `shake.py` put them on a
      branch and take out what doesn't compile. Left out on purpose: idle hoppers that sleep (#24869: the mods' machines wake none),
      changes to how worlds are saved. Shader commits left out because they build on
      code we lack: #29538 (flat indices shrink), Clear View, the pack authors' vertex hooks, the loading screen. Eight of the
      renderer's tests fail with and without the picks: two of made HDR frames, three of ray tracing, unused language keys, the emote
      key's move, the forced ring.

Written 2026-12-24, after Create 1.21.1's trains, contraptions and machines worked in the game.
Hours are agent time, builds and test runs included, estimated from that round. In order: what loses
items first, then Create, then the other mods. **Done when** is what must be seen in the game or in
a test, not in the code.

Fixes stay generic. Each block ends with its tests run, this page ticked and
[java-bridge-121.md](java-bridge-121.md) updated.

Anthony, 2026-12-24: work through it without asking, choose and write the choice down (**Choices**,
below), pass what is stuck, no commit and no push. Mods may be fetched from Modrinth to test with.

## 1. Commit what works
- Not done: no commits for now. Everything is in the working tree.

## 2. Traveler's Backpack loses items (1 h)
- [x] Opened from the hand: what was put in was lost, what was taken out doubled. Two causes: the stack
      its screen works on was only kept when used in the air, not facing a block; and stacks were told
      apart by their components' printed names, which a backpack's keeps as its contents change. Test:
      `neoforge_backpack_in_the_hand_keeps_what_is_put_in`. Still to see in the game.
- [x] An empty backpack used in the air opens; stacks inside show as themselves. Seen: 20 stacks in, 5 out, two restarts.
- **Done when** 20 stacks moved in and out, closed, reopened and after a restart are all there, once.

## 3. Create 1.21.1, the rest (2 h)
Each is a small scene in the test world:
- [x] **Moving**: rope pulley, gantry, windmill
- [x] Elevator pulley (two floors, called by redstone), minecart contraption (assembled, driven, taken apart), a pig and a dropped item riding a rope pulley's lift down and up
- [x] **Items**: funnel, chute, crushing wheels, fan washing, deployer, saw, mechanical arm from depot to depot, packager
- [x] Tunnel, fan smelting, a belt through a press into a chest (ingots in, sheets out)
- [x] Packages: packed from a chest, along a belt, unpacked into another, names kept
- [x] **Trains**: two carriages between stations by a schedule, a curve, a slope, a red signal waited at, taken apart and
      built again, all there after a restart. Two trains on one line: the second waits at the signal
- [x] **Tools**: schematic saved, placed and printed by a cannon, wrench wheel
- [x] Linked controller, clipboard (screen, copy, paste), filters; on Forge 1.20.1 too
- [x] `/setblock` with block data on a mod's block (a motor's speed), on 1.21.1 and 1.20.1
- **Done when** iron ore goes in at one end of a line and sheets come out in a chest at the other,
  and a train takes them to a second station by itself.

## 4. Speed (1.25 h)
- [x] A scene made by a script at 102, 510 and 1,479 turning shafts (none moving items yet);
      server tick time and fps written down for each
- [x] The most expensive call fixed first (suspects: block entities as text on each read, client
      copies, HUD and world drawing every tick)

| Turning shafts | Tick before | Tick after | Frames |
|---|---|---|---|
| 0 | 3.4 ms | 3.9 ms | 120 |
| 102 | 10.6 ms | 5.9 ms | 120 |
| 510 | 36.2 ms | 12.8 ms | 120 |
| 1,479 | 95.7 ms | 22.7 ms, then 20.8 | 120 |
| 8 belts, 280 items a second | | 14.2 ms | 120 |
| 16 belts, 595 items a second | | 23.7 ms | 120 |

- Next, if belts matter more: a belt's first block is drawn up to four times each time (with the clock at 0 and 1, at the
  tick's start, and as it is) to tell what turns from what moves; and its meshes go as text. About 1.4 ms a belt.
- **Done when** 500 machines stay under 50 ms a tick at the usual fps, or the limit is known and
  written here.

## 5. The Fabric 1.21.1 mods (1.75 h)
The client half got new parts today, tested on NeoForge only.
- [x] Clicks: Fabric's client events (`UseBlockCallback`, `AttackBlockCallback`, `ClientPreAttackCallback`) reach the mods; written, no mod
      here uses them, so not seen
- [x] **Tech Reborn**: generator, cable, furnace, the industrial blast furnace (built, heated, powered, smelting; whole after a restart)
- [x] **Supplementaries**: jar, way sign, globe, safe, clock, faucet, bellows, slingshot, the pulley's screen. Not yet: a rope wound by a crank
- [x] **Farmer's Delight**: cooking pot, cutting board, food eaten. Not yet: skillet; comfort and nourishment bars
- [x] **Waystones**: placed, screen, list, the warp, the list after a restart
- [x] **Terralith** (Fabric 1.21.1): its biomes and land generate; worlds made before have a seam where new chunks begin
- [x] **Jade** on mod blocks (its panel has its background now). Not yet: world previews
- **Done when** each has a row in the table below that says what was seen.

## 6. The same on 1.20.1 (1.5 h)
- [x] Ported: things landing on blocks, standing on contraptions, seats, world data kept, block data given by a
      command, a mod's block going when Horizon takes it
- [x] A click's client part, on Forge and Fabric. Not ported: screens told as they close, client copies of entities
- [x] Forge, with Create: basin, mixer, piston, pulley, seat
- [x] Fabric with Create: linked controller, filter, clipboard. Not tried on 1.20.1: trains
- [x] Epic Knights (armour, sword, shield) and Medieval Decoration drawn
- [x] Camps Castles & Carriages' camps and castles generate
- [x] Waystones (Forge): placed, named, the warp, over a restart
- Needs Anthony: Cloth Config 11.0.99 or newer in `mods-java-1.20.1/`; Fabric refuses to start without. With 11.1.165 the set starts.

## 7. Vanilla entities mods spawn (0.75 h)
- [x] Arrows, TNT, minecarts, lightning and mobs reach Horizon (test `neoforge_vanilla_entities_go_to_horizon`; not seen from a mod in the game)
- **Done when** a potato cannon hits, and a mod's minecart rides.

## 8. Closing (0.5 h)
- [x] All bridge suites: 1.20.1 (6), Fabric 1.21.1 (3 and 4), NeoForge 1.21.1 (13, with six mods together), the child JVM (5)
- [x] Rustfmt on the files that were formatted before, clippy: nothing new in the changed lines. (The tree itself has 36
      style warnings in this toolchain, and `horizon-jvm`'s build script uses a deprecated rustls call.)
- [x] All of Anthony's mod folders at once (26.3, both 1.20.1, both 1.21.1, 1.7.10): 14 s to a world from the cache, 7.9 ms
      a tick, about 6 GB. The first start, which converts them all, crashed; fixed (`-Xss6m`, [java-bridge.md](java-bridge.md)).
- Known failure, the same with the last commit's Java: `forge1710.rs`, "LOTR's portal takes the player to
      Middle-earth". The dimension itself opens (`execute in forge1710:middle_earth run tp`).

## 9. Electrical Age 1.7.10 (added)
- [x] First run in the game: place, draw, screens, text boxes, a source lighting a lamp (which lights the world), battery, fuel
      generator and Grid Switch drawn
- [x] The macerator grinding ore, the multimeter's reading in the chat, all of it there after a restart
- [x] A solar panel (grounded) feeding a cable at 14.8 V, the coal furnace burning and heating
- [x] A 50 V turbine between a furnace (heat on its left) and a dissipator (on its right), charging a battery at 6 to 8 A.
      Without something using the power it bursts after some 15 s, as the mod means it to
- [x] A signal switch opening and closing a relay (25 V, 50 V), a wind turbine (59 V)
- [x] Its items have their names ("50V Turbine", not "Transparent Node 257"): the name asked of the wrong method, for
      any mod whose item has two that look alike
- [x] Parts are drawn at once, and the loading screen waits for their code (clicks were lost until it was up)
- [x] A DC-DC converter with 4 and 8 windings and a core: 20 V in, 40 V out
- [x] A part taken away right after the world opened worked and was drawn on for good (for any 1.7.10 mod's tiles)
- [x] The water turbine in a stream: 59 V (water around the mods' machines is told to the runtime)
- [x] The signal processor: `(A+B+C)*2` gave 2 V for 1 V and 4 V for 2 V (needs its 3 redstone)
- **Done when** a small base (generator, cable, battery, lamp, macerator) works and is there after a restart.

## 10. LOTR 1.7.10 (added): a look
- [x] Starts, Middle-earth opens (`forge1710:middle_earth`), screens, mobs, the alignment bar and compass. Its turns take
      35 to 45 ms of a 50 ms tick while it generates or changes blocks.

If time runs short, cut from the end of 7, then 5. Never 2.

## Choices
- One loader's fault is fixed for its whole group: what NeoForge lacked is checked on Forge 1.20.1 and both Fabrics.
- 26.3 and 1.7.10 are only touched where shared code changed.
- Test games live in `target/skyline-test/` (not in git): the temporary folder's quota was too small.
- Mods fetched to test with (Mekanism, AE2, Immersive Engineering, Sophisticated Storage) stay out of Anthony's own mod folders.
- A crushed item leaves Create's wheels sideways, not down: Horizon pushes an item out of a block it is in.
- (2026-12-25, away) The loaders' tests before Electrical Age: one fix there helps every mod.
- A test that asks what Horizon does itself (pistons, water, a crafter, respawning) counts as "not ours",
  with the reason beside it, rather than building vanilla's half a second time.
- Commands run as on a single-player world (`INTEGRATED`): a mod's command for dedicated servers only isn't there.
- Who is an operator is Horizon's to say: a mod's `/op` of its own changes nothing.
- Chunks a mod keeps loaded go through `/forceload`'s store, so they are listed and saved there.

## Left out on purpose
- 1.20.1 add-ons on 1.21.1 Create, and SGVK's terrain: each is its own project.
- Several players: one stand-in client serves them all. Untested, a block of its own.

## What was seen

| Mod | Version | Works | Broken | Not tried |
|---|---|---|---|---|
| Create | NeoForge 1.21.1 | shafts, belts, pipes, press, mixer, basin, drill, saw, crushing wheels, fan, deployer, arm, packager, funnel, chute, bearing, windmill, piston, pulley, gantry, glue, seats, goggles, Ponder, trains with signals, mobs and items on a lift | | the rest of section 3 |
| Mekanism | NeoForge 1.21.1 | cable, energy cube, enrichment chamber working, screens | | everything larger |
| Applied Energistics 2, Immersive Engineering | NeoForge 1.21.1 | blocks, drive and crate screens | | networks, the larger multiblocks (coke oven and blast furnace are formed and open) |
| Sophisticated Storage | NeoForge 1.21.1 | chest, barrels, screens | tanks as items | upgrades |
| LOTR | Forge 1.7.10 | ovens, forge, brewing barrel, mobs, Middle-earth, quests, banners | | held keys |
| Electrical Age | Forge 1.7.10 | source, cables, lamp, battery, screens, macerator, furnace and turbine, wind turbine, relay, switch, DC-DC converter, water turbine, signal processor | | |
| Epic Knights, Medieval Decoration | Fabric 1.20.1 | armour, sword, shield, barrels | | their recipes, horses' armour |
| Create | 1.20.1, Forge | basin, mixer, piston, pulley, seat, glue, shafts, pipes, tank, blaze burner, water wheel, belts, **a train** (laid, named, built, driven by a schedule, there after a restart), Ponder, arm from depot to depot | | |
| Traveler's Backpack | NeoForge 1.21.1 | placed, from the hand, in the air, over a restart | | upgrades, tanks |
| Farmer's Delight | Fabric 1.21.1 | cooking pot, cutting board, stew eaten | | skillet, the 1.20.1 one in today's build |
| Tech Reborn | Fabric 1.21.1 | generator, cable, electric furnace, the industrial blast furnace, over a restart | | other multiblocks |
| Supplementaries | Fabric 1.21.1 | jar with water, way sign, globe, safe, clock, faucet, bellows, slingshot, the pulley's screen, its rope lowered and raised by a crank | | |
| Waystones | Fabric 1.21.1 | placing, naming, the list, the warp, over a restart | | the warp into another dimension |
| Terralith | Fabric 1.21.1 | highlands, volcanic peaks, Yellowstone; 4.8 ms a tick | | every feature reads now; the frozen caves not looked at |
| Camps Castles & Carriages | Fabric 1.20.1 | camps, castles | | the Nether's |
| DimSwap | NeoForge 1.21.1 | inventory, experience, ender chest swapped between dimension groups and back | | its commands, Curios |
| Jade, AppleSkin | Fabric 1.21.1 | Jade's panel, name, icon and energy; AppleSkin's exhaustion bar | | Jade's world previews |

## Open finds

- (Fixed) Items a mod gives as a player joins arrive once the mod's notes on the player were read (`PlayerWatch12x.joining`):
  Alex's Mobs' book (1.20.1), Ars Nouveau's (1.21.1), once each over a restart. The notes are kept when a player leaves, too.
- `/place template` knows no mod's structure files (tried with Immersive Engineering's as a datapack).
- Jars differ between `horizon-client` builds: `loadPlayers` changed its shape, build both together.
- `fabric:registry_contains` and `fabric:tags_populated` on anything but items, outside recipes: such a file is left out.

## 11. The loaders' own test mods (added)
Fabric API's `-testmod` jars (maven, one per version); NeoForge's and Forge's are source only.
- [x] Fabric 1.21.1 starts: 38 test mods, no problems. Found and fixed: the order of data packs (vanilla's
      hid what mods change of it), optional packs all on, a mod's own data registries, joining and
      leaving told to neither the client half nor (leaving) the server's, receivers of one connection,
      answers from the client half, colours of a biome in the HUD, `isHandlingTick`, commands of
      dedicated servers, one listener's assertion stopping the tick.
- [x] As they should be: `ClientTagTest` (the tags are loaded before the client starts here), the empty
      synced registry (all real ones arrive).
- [x] Its automatic tests (`fabric-gametest`: `tests/gametests121.rs`, `gametests120.rs`): 62 of 68 on
      1.21.1, 36 of 41 on 1.20.1; the rest aren't ours, each with its reason there. Found and fixed: every
      dimension was the Overworld's kind on 1.21.1, chunks kept loaded, a level nobody has been to,
      a block entity's own state after a change, and on 1.20.1 the server's structures, commands and
      services (fake players).
- [ ] The test mods to look at in the game (screens, models, particles)
- [x] NeoForge 1.21.1 (`tests/` of its repository, `testframework` from its maven): over 100 mods start with
      nothing lost or failed; 128 of its 158 automatic tests pass (`neoforges_own_game_tests_pass`), the
      rest ask for vanilla's own blocks or a player nobody ticks, each with its reason. Found and fixed:
      who may do what (the operator's level, NeoForge's permissions), players a mod makes, capabilities
      remembered of a block that is gone, blocks placed by an item telling the mods, game events, packets
      handed on for ever, the client half told of tags and recipes.
- [x] Forge 1.20.1 (`src/test`): some 130 mods start; it has 4 automatic tests, not run (22 files don't
      compile against the remapped game: left out)
- [ ] Fabric 1.20.1's set in the game
- [x] What a mod attaches to a chunk or to a whole dimension (attachments, capabilities, `ChunkDataEvent`) is kept over a
      restart, on all four loaders; a chunk's was lost in play too, once 256 others were seen (`ChunkNotes12x`,
      `Loader12x.levelData`)
- [x] A mod's server stops and starts as another world opens, and stops as the game ends: mods that read or write
      their data then (`ServerStarted`, `ServerStopping`) had no world, or the one before
- Not covered: Cardinal Components on chunks and levels (its own store, not looked at)

## 12. Big machines (added)
- [x] Immersive Engineering 1.21.1: metal press, crusher, squeezer, diesel generator and arc furnace form with the hammer and are
      drawn. A crusher run: 12 iron ore gave 24 dust.
- [x] Mekanism 1.21.1: induction matrix and dynamic tank form, digital miner's and crusher's screens. Not yet: mining, a
      reactor.
- [x] AE2 1.21.1: a network with drive, cables and crafting terminal: items stored, listed as they change, crafted from, and
      kept over a restart. Not yet: autocrafting, buses. What it took, each for any mod:
      - `isPositionTicking` said no everywhere, so no network started (1.20.1 too);
      - **what only a block entity holds wasn't saved** unless its block or its chunk changed too: `set_block_entity_120` marks
        the chunk (1.20.1, 1.21.1 and 26.3 all had it; test `java_mods_120/saved_tests.rs`);
      - an open menu's own tick (`broadcastChanges`) never ran (1.20.1 too);
      - shapes that hang on the block entity (`java_mods_121/shapes.rs`), models whose data the block entity gives, their
        tints, textures only the mod's `atlases/blocks.json` names, GUI sprites drawn by pixel in the atlas;
      - a block entity made again leaves as with its chunk, so a network doesn't go on with the old one.
- [x] LOTR quests, whole: a hobbit's offer (the "!"), its screen, accepting, the tracker, the kill counted, standing gained; a banner stands.
      `/summon` data reaches 1.7.10 mobs and what `/fill` and `/setblock` put in Middle-earth reaches the mod.
- [x] Multiplayer, 1.21.1 NeoForge (AE2, Mekanism, Immersive Engineering): a dedicated server on this machine alone and two
      players. Both see the network, its models, their outlines; what one stores shows in the other's open terminal. Blocks
      drawn by code reached no joined player before (`java_mods_120/drawn_sent.rs`, 1.20.1 and 1.21.1). Create too: wheels turn, a door opened is open for both. Not yet: the
      other versions, players in different dimensions, a world opened to LAN.
- [x] Traveler's Backpack's tanks: the upgrade, 1000 mB of water in. A menu that lays its slots out anew on a click has its
      screen made again (`AbstractContainerScreenMixin`, 1.21.1).

- [x] Multiplayer on 1.20.1 Forge (Create, Mekanism): wheels turn for both, a machine's screen, a shared door.

- [x] AE2 autocrafting (16 planks ordered: amount, plan, start), import and export bus. A click that opens another menu keeps
      the window (`Screens12x.input`); slots only a screen adds have a place in the menu's lists (`ContainerMenuSlotsMixin`).
- [x] Text and items a mod draws scaled (AE2's counts, Mekanism's panels) go with their pose (`Graphics12x.placed`).
- [x] Multiplayer on 1.7.10 (Electrical Age): what the mods draw goes to joined players (`java_mods_1710/sent.rs`). The mods
      know one player: the turn is of who has a screen open, whose stacks theirs holds is kept (`HOLDER`). One such screen at
      a time on a server: another player's closes it.
- [x] Mekanism Generators 1.21.1: the fission reactor forms, its screen. Not yet: running it.
- [x] Traveler's Backpack's furnace, crafting, pickup and magnet upgrades. Work of the server half that moves a menu's slots has
      the screen laid out again (`Screens121.laidOut`; 1.21.1 only).

Left: players in different dimensions, a world opened to LAN, a running reactor, Jade's preview, big modpacks and long play;
more mods not tried at all.

## 13. A player's own modpack (added)

280 jars for NeoForge 1.21.1, made for Sinytra Connector (17 of them Fabric mods). They go to both runtimes without Connector.

- [x] one folder for every mod (`mods/`, or `mods-unsorted/` where `mods/` is something else): 279 of 280 sorted right, the
      last is a part of C2ME that is left out anyway
- [x] renderer and engine mods left out by themselves, with the reason in the log
- [x] a mod's packets sent through the client's own connection arrive; a player's connection has every channel the mods registered
- [x] what mods add at the end of a level's constructor is run on both halves (YUNG's sandstorms), with a level's stem and storage
- [x] the world's seed is the mods' too (it was 0 for all of them), and a level has noises and structure placement for them
- [x] mods whose version is no version here (`1.4.0+beta+1.21.1`, `25.02.13-1.21-neoforge`) were left out whole
- [x] a mod was refused whole where a biome change of it began with one of vanilla's features (`additionalredstone`)
- [x] two mods that order the same features differently stopped every world with natural terrain; the order is broken there now
- [x] biomes laid out with TerraBlender (`Regions121`, `Regions120`, `regions.rs`): Biomes O' Plenty's and Biomes We've Gone's
      found and seen on 1.21.1; not tried in the game on 1.20.1
- [x] biomes laid out with Lithostitched (`lithostitched.rs`), 1.21.1: Regions Unexplored's and Nature's Spirit's found
- [ ] wover (Better End, Better Nether) misses what it collects as a server's registries load; its blocks work

Test runs with `--control` load their textures before any renderer and planned for 16 384 of them; an ordinary start asks the
GPU (32 768). `HORIZON_MORE_SPRITE_ARRAYS=1` makes a test run do the same. The pack has some 24 000.
Runs with `--test-terrain` see nothing of world generation: try a pack without it too.

## 14. The long run of 2026-12-25 to 26, alone (until 09:00)

Nobody to ask: a choice is made and written under "Choices"; what is stuck is noted and left. Nothing is committed or pushed.
The times are limits, not estimates: when one is up, what is left of it is written down and the next begins. In this order,
as the first ones are what stops the player's own pack (section 13) from being played. Stuck for half an hour: noted, and on to
the next. Done early: more mods, and what breaks in them. The player's own worlds are not touched.

1. **The pack's world and speed** (2.5 h)
   - [x] a tick no longer waits behind a mod's feature while land is generated: at rest 21 ms, exploring 13 to 17 ms, the slowest
     of a hundred 26 to 43 ms (were 1,550). In the world 28 s after loading (was over 6 minutes); jumped to new land, the chunk
     stood in after 6 s, 7x7 after 26 s, 13x13 after 52 s
   - [x] no plants on water or in the air; the pack's land looked at from the ground and from above (Terralith's: with it the four
     biome mods' biomes don't show, as in Minecraft; those were looked at by themselves)
   - [x] the Nether and the End: their mods' biomes and features seen in both
   - [x] save, quit, open again: the same land, 63 mods' blocks with what they hold, a chest of nine mods' items, the inventory
     and a named cow
   - [x] memory after half an hour
2. **The pack's mods, tried** (2.5 h)
   - [x] a block of each mod looked at: pictures of all 1,234 of the pack and 791 of a Fabric 1.20.1 set, and what drew wrong fixed
     (chiseled bookshelves, beehives, wall lanterns, heads, pedestals, anvils, villager and piglin items, Every Compat, Botania, Modern
     Industrialization)
   - [x] every kind of block of the pack that holds something, placed and clicked: 1,234 kinds. Left: Traveler's Backpack and Epic Knights'
     pavises placed by `/setblock` (they are set up as one places them by hand), ComputerCraft's monitor complaining once as another
     takes its place
   - [x] recipe viewers beside the inventory, a chest and machines (JEI, EMI; REI but for its list): new, on all four loaders
   - [x] mobs: all 94 of the pack's spawned, drawn, walking, hit, dead with its drops (`trymob.py`; with Fabric and NeoForge mods together
     NeoForge's had one id, no look and no answer to `/summon`: mended)
   - [x] what the checker (`dropped.py`) says after all that: of the pack one failure (Skin Overrides asks the client for the player's
     account as one joins; mended) and one packet a skin mod's own server half sends that its client half here doesn't listen to
   - [x] wover's state (Better End, Better Nether), spectrelib's config on joining, the sandstorm's client half
3. **The same on 1.20.1** (1.5 h)
   - [x] TerraBlender's biomes seen in the game (Forge): Biomes O' Plenty, Biomes We've Gone, Regions Unexplored, all three in one
     world, nothing growing on water. Terralith alone too (with it TerraBlender's biomes don't show, as in Minecraft)
   - [ ] reading around in cubes and keeping what is far, as 1.21.1 does (written and in use; its gain not measured)
4. **Tests** (1.5 h)
   - [x] the nine of `horizon-port-pack` that failed before this run: two were the code (1.21.1's food lost its effects; an
     item placing an unknown block was carried), seven tests asked for what the code no longer means to do
   - [x] every suite once on the final code, one after another (the client's needs 16 GB to compile: nothing beside it)
   - [x] the loaders' own test mods again (section 11)
5. **More mods** (2 h)
   - [x] a third set, on Fabric 1.20.1 (28 jars: Botania, Modern Industrialization, Tech Reborn, Every Compat, Supplementaries, Biomes O'
     Plenty, Handcrafted, Chipped, Waystones, Traveler's Backpack...): 791 kinds. No machine of Modern Industrialization or Tech Reborn
     opened, Every Compat had no models, recipes or loot: mended. The same on Fabric 1.21.1 (Every Compat, Easy Anvils: `fmoon`)
   - [x] `pop` finished: Refined Storage, ComputerCraft, Powah, Pipez, Iron Furnaces, JEI: 172 kinds placed and clicked. No
     computer and no Refined Storage screen opened, and JEI listed nothing: mended (`java-bridge-121.md`)
   - [x] a second pack of popular mods of other kinds, on NeoForge 1.21.1 (38 jars: Industrial Foregoing, Immersive Engineering,
     Ars Nouveau, Occultism, Productive Bees, RFTools, Integrated Dynamics, Apotheosis, Silent Gear, Actually Additions...) and
     on Fabric 1.21.1 (26 jars: Tech Reborn, Spectrum, Supplementaries, Adorn, Traveler's Backpack...): every kind of block that
     holds something placed and clicked (`trymod.py`), 461 and 393 kinds. What failed is mended
   - [x] two players: not on the pack itself (two of it need 28 GB here) but on Fabric and NeoForge mods side by side: a guest joins,
     sees both loaders' mobs. It showed `/tp` of a player through the mods' side adding the place to where they stood; mended
6. **Closing** (0.5 h)
   - [x] docs, the scratch tools kept (`target/skyline-test/scratch-keep/README.txt`), this list true

Choices made on the way: heights for mods come from Horizon's generator and not from Java's (they differ in places, and the
land is Horizon's); a mod's web lookup is cut off after 2 to 3 s; mobs' reads are up to five ticks old; mods' own threads read
blocks up to a second old. Traveler's Backpack placed by `/setblock` doesn't open: it has no backpack then, in Minecraft too.

Left for a person: committing (`prof/` is in the index and refused by `check_public_tree.py`), and SGVK, a project of its own.


### Xaero's maps of 1.21.1 (2026-12-28, not started)

They draw with OpenGL into textures of their own (`MinimapFBORenderer`, `ImprovedFramebuffer`), which the bridge stops (`GlStateManagerMixin`), and a
HUD frame of theirs gives no operations. What is there: NeoForge's hidden client starts with a real context and loads their shaders before it parks
(`MinecraftParkMixin`), and the client level gives whole chunks (`ClientChunkCacheMixin`). What is needed: the context current on the thread that draws while
such a layer runs, with the stopped calls let through; the loaded client's window and main target on the bridge's own `Minecraft`; Xaero's session, which starts
at the client's login; the picture read back and sent as a HUD image; then the world map's screen the same way.
Checked: their 26.3 versions in `mods-java/` draw both maps beside 1.21.1 mods, but see the 1.21.1 mods' blocks as air (`HorizonChunks.fill`).

### Joining a world with the 1.21.1 pack (2026-12-28): 18.1 s to 7.2 s from "resources loaded" to the first frame

- The mods' data folders are opened once (`java_mods_120::opened`): a pack opened anew had another identity, so `vanillagen::shared_data_with` loaded
  the worldgen bundle at each question. It says in the log why it loads again ("worldgen data loaded again: ...").
- `datapack::worldgen_files` keeps the last read of the packs' files until the world is open.
- The launch world's preload asks what the opening asks: the packed biomes, the saved regions and stem, the live features.
- `SyncData::load_over` reads only the tags of registries whose entries changed; the mod list's jars are read once (`jar_mods`).
- Measure: `scratch-keep/join.sh` (HORIZON_STARTUP_TRACE) and `tr.py`. Left: 28 s more before the resources when the mods' files aren't in memory
  (the content cache's many small files), 1.1 s of render pipelines, 1.2 s `server.open_world`.
