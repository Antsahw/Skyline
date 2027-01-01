# Unmodified Fabric and NeoForge 1.21.1 mods on Horizon 26.3

Plan and status of the bridge's 1.21.1 runtime. It is the 1.20.1 runtime's sibling
([java-bridge-120.md](java-bridge-120.md): read its "idea", "one JVM per runtime" and
"transport" sections first, all of them hold here): a child JVM with **Mojang's real 1.21.1
jar + Fabric Loader + Fabric API 1.21.1**, hollow client and levels, the mods' Mixins applied
exactly as written. Only world state is translated, never the mods' code.

1.21.1 is the version most current mods target, and it is **closer to Horizon's 26.3 than 1.20.1
is**: item data components, codec-based data, data-driven registries and the new payload
networking already exist in it. The 26.3 side (`java/platform/`, ~75 mixins of prior art) is
the first place to look for how to do something; the 1.20.1 side shows how to do it from a
child process.

## What differs from 1.20.1

| | 1.20.1 | 1.21.1 |
|---|---|---|
| Java | 17 | 21 or newer. The child runs on **25 when a JDK 25 is installed** (`boot121::java()`: `HORIZON_121_JAVA`, `HORIZON_JAVA_HOME`, `JAVA_HOME`, else the best under `/usr/lib/jvm`: 25, then the newest of 21-24); `run121.sh` picks the same. `--release 17` bridge classes run on all |
| Item data | NBT on the stack | data components (1.20.5): durability, food, tool, rarity are an item's *default components* (`Item.components()`) |
| Networking | `FriendlyByteBuf` packets | `CustomPacketPayload` + `StreamCodec` |
| `Minecraft.user` | `User(String, String, ...)` | `User(String, UUID, ...)` |
| Resource packs | `DownloadedPackSource(File)` | `...resources.server.DownloadedPackSource(Minecraft, Path, UserData)`; packs' folders checked by a `DirectoryValidator` |
| Registries | biomes, dimension types by code | data-driven: enchantments, damage types, jukebox songs... |
| Loader of the big packs | Fabric, Forge | Fabric, **NeoForge** (Forge 1.21.1 exists but few packs use it) |

## Pins

`research-lock.json` → `fabric121`, apart from `fabric120` and the 26.3 side, so any of them
can move alone: Mojang's version JSON by SHA-1, the same Fabric Loader as 1.20.1, the
1.21.1 intermediary mappings, Fabric API **0.116.18+1.21.1**, Mod Menu **11.0.5**.

```sh
python3 -I tools/java_bridge/fetch120.py --runtime fabric121   # ~100 MB into ~/.cache/horizon-121
tools/java_bridge/run121.sh [MODS_DIR] [report.json]           # standalone: boot + report + summary
cargo test -p horizon-jvm-remote --test boot121 -- --nocapture # the same boot through Rust and the socket
HORIZON_121_MODS=~/mods-1.21.1 cargo test -p horizon-jvm-remote --test boot121 -- --nocapture
```

Code: `java/dev/horizonlab/bridge/r121/` (Java, JDK types only), `crates/horizon-jvm-remote/src/boot121.rs`.
`r121` started as a copy of `r120`; what is the same in both (`Json`, `MiniJson`, `Api`, most of
`Names`) should move to a shared package once a third runtime (NeoForge) needs it.

## Milestones

The shares are rough counts from 2026-11-29. Since then a player's pack of 280 NeoForge mods with a
large Create factory is played on it (below, and [skyline-roadmap.md](skyline-roadmap.md)).

| | What | Done |
|---|---|---|
| M1 | Fabric 1.21.1 boots hidden in its own JVM and reports | 100% |
| M2 | The world mirror: reads, writes, block entities, players, ticks, menus, items, commands, real mods | 100% |
| M3 | Horizon's game hooked to it: content, clicks, random and scheduled ticks, break hooks, commands, items, payloads | 95% |
| M4 | Mods' blocks and items look right: models, block entity renderers, tints | 94% |
| M5 | Entities and mobs, fluids, worldgen, recipes and loot | 95% |
| M6 | Screens: a menu's slots and a mod's screen shown and synced | 99% |
| M7 | NeoForge 1.21.1 as another child | 97% (runs beside Fabric; its loader's systems and Horizon's gameplay as its events) |
| M8 | A real pack played end to end; performance; the bugs that shows | going on: [A real Create factory](#a-real-create-factory-2026-12-26) |

### M2 (100%)
- [x] carry-over of content, block/block entity mirror, server and data packs, players, game-mode use
- [x] block/block entity ticks, menus and clicks, item and xp drops, payload networking, lifecycle events
- [x] block states Horizon lacks (both ways)
- [x] mob entities in the mirror (M5), and Horizon's own entities as their code finds them in a box (`HorizonEntities121`: its mobs and dropped items as kept stand-ins at their place with their health or stack; what the code did to them, removed, a stack taken or shrunk, hurt, moved, goes back: `EntityChange`). A stand-in doesn't die in the mirror: Horizon's mob takes the hit. Tested with commands on a box (`damage`, `tp`, `kill`)
- [x] redstone and neighbour updates (2026-12-10): the mods' sources (`signalSources`: 426 states with Create) and what their blocks give each side (`blockSignals`), asked when their code sets a block or Horizon's redstone reads one nobody asked about, kept in the table the 1.20.1 glue keeps (`java_mods_121/redstone.rs`; a powered redstone contact gives 15); Horizon's neighbour updates beside their blocks reach `updateShape` and `neighborChanged` (`neighbours`); fluids as M5 has them
- [x] sounds and particles the mods' code plays (the lever's click reaches Horizon's `play_sound`)
- [x] commands: the game's and the mods' run as a player in Horizon's world (`command_in_world`: result, what it said, what it did); their names and tree (`command_names`, `command_tree`) for Horizon's command tree; a hollow chunk cache answers `hasChunk`
- [x] advancements and scoreboard: a mirror player's advancements are real (the server's listeners, so a mod's own trigger finds them; never saved) and a criterion met is granted in Horizon's (`PlayerAdvancementsMixin`, `grant_advancement_by_id`); objectives added and scores set by their code are done to Horizon's scoreboard as its commands (`ServerScoreboardMixin`)
- [x] every `SERVER_STARTED` listener of the 12-mod pack runs: the server has a dedicated server's properties (defaults) and its world storage (the mirror's)

### M3 (95%)
- [x] feature `java-mods-121`, content from the cache or made, runtime kept
- [x] right-click on a mod's block or item (`java121_use_block`), and a mod's item used at nothing (`java121_use_item`, `useItem`: a backpack opens from a right-click in the air); after a click or use their code took, and after their screen closes, the player's game is sent its inventory as it is (it had predicted the item's own use: a backpack gone from the hand that was still there)
- [x] ticking the mods' block entities and the server tick events from the game loop (`tick_java121`)
- [x] block break: Fabric's `PlayerBlockBreakEvents.AFTER` (`java121_after_break`)
- [x] items and block entities cross in 1.21.1's form: drops read at data version 3955 and brought up (`stack_from_121`); vanilla block entities go to the mods as 26.3 writes them, not 1.20.1's (`Level121`; component names 26.3 renamed are not mapped back yet)
- [x] recipes of vanilla types carry as 26.3 reads them (the mods' own recipe types need their runtime: M5)
- [x] a mod block's own going before Horizon removes it (`playerWillDestroy`, `onRemove`: a container drops what it holds; `java121_before_break`); placing runs through the mods' own `useItemOn`
- [x] explosions take the mods' blocks by their own code (loot with the blast radius, wasExploded)
- [x] pistons and fluids and the mods' blocks: blocks with a block entity are not pushable (Horizon's rule: only blocks whose native part says so are carried), others move as any block does and drop by their loot table; a mod's block Horizon replaces any other way (a piston's head, a fluid, a block set) has its own `onRemove` run at the next tick with the block entity Horizon held (`removed`, `java_mods_121/redstone.rs`: a cooking pot's carrots drop), not twice after a player's break, an explosion or their own code's change
- [x] random ticks of the mods' blocks near the player at vanilla's density (`tick_java121_random`; a wheat plant grows in the mirror test, reading Horizon's light through `Light121`)
- [x] scheduled block and fluid ticks the mods ask for (`scheduleTick`): kept in the runtime (`Ticks121`), run when due on each `server_tick_in_world(world, game_time)` (a button's release in the mirror test); a mod block's `onPlace` runs when its code places it. Saved with the level (`data/skyline/ticks121.json`) and restored on the first tick in it
- [x] payloads: the runtime's packets reach the mods' client half in the child JVM (ClientPlayNetworking receivers); Horizon's own client packets to the runtime already worked
- [x] payloads a mod's client half sends back (`ClientPlayNetworking.send` is a mixin: encoded with the C2S codec, run through the server half's receiver on the next tick; tested with the hello121 fixture)
- [ ] a real remote client's packets (other players' client halves): their client half is the host's (one headless client stands in for every player, as the 1.20.1 glue does); a guest's own Horizon runs no runtime of its own to give them to
- [x] commands in the client: a player's line for a mod's command runs in the runtime as them, the tree is merged into Horizon's (`KEY_121`), what it said goes to their chat (shared with the 1.20.1 glue)
- [ ] a game test of the whole path (needs a machine that builds the client)

### M4 (94%) rendering: block/item models from the jars' assets, block entity renderers, colour tints
- [x] every jar's assets and data carried as a content folder by the port pack, with the real mods (Farmer's Delight 1872 files, Tech Reborn 8194, Supplementaries 5049, Waystones 576; `real_mods_content_is_carried_with_its_assets`)
- [x] the mods' block tints (`Tints121`: Fabric's ColorProviderRegistry providers asked in a marker world: waystones' dyed portstones, a jar's water) written to the content cache and given to the mesher (`remember_tints`); 35 items tinted from their item colour providers
- [x] biome changes (Fabric BiomeModifications to NeoForge biome modifiers; 24 from the real mods)
- [x] spawn eggs drawn as 1.21.1 draws them (1 from the real mods); loot pools the mods add in code (121 from the real mods)
- [x] the client's block models bake (70553 with the real mods, 3 s) and the states drawn by code are found (4992: Supplementaries' blackboard, signs, ropes); blocks with a block entity are drawn by Indigo into quads for the mesher (`Models121`, `java_mods_121/drawn.rs`)
- [x] items drawn by code (`Render121.drawItems`: ItemRenderer over the baked models, 23 of 27 from the real mods, as flat-element models via the 1.20.1 carry-over) and block entity renderers (`Render121.renderBlockEntities`, 47 mod renderers made; client glue `java_mods_121/block_renders.rs`, channel `horizon:java121_block_renders`)
- [x] all 27 of the real mods' code-drawn items draw (stand-in sprites carry their textures' pixels, a model manager with stand-in atlases, a texture manager that keeps nothing, no GL calls: `TextureUtilMixin`, `DynamicTextureMixin`, `TextureManagerMixin`); 18 of 18 mod entity renderers are made
- [x] code-drawn blocks without a block entity render through the same path (tested alone in a world: 14 kinds drawn by code, 0 fail, 10 give quads; the other 4 are empty without their block entity or neighbours)
- [x] block entity renderers draw real block entities (tested alone in a world: globe, wind vane, clock, flag, bellows and cannon of Supplementaries give geometry; of 14 tried, the others have no renderer or nothing to show empty)
- [ ] looks right in the game: needs a GPU machine (Anthony's laptop) to check
### M5 (95%) entities and mobs (types known), fluids, features and structures, recipes, loot tables
- [x] the mods' entity types listed (18 from the real mods); a mirror level holds the mods' entities (`Entities121`): they spawn as /summon makes them (finalizeSpawn), tick through their own code on Horizon's blocks (collisions read the level, the broadcasts and raids are stubbed), and are told as numbers (position, rotation, box, health). Tested: 18 spawn from the real mods, they fall and tick
- [x] the mods' entities drawn by their own renderers (`Render121.renderEntities`: 13 of 15 from the real mods draw), `/summon` of their types, and the server half's tick sends them with the 1.20.1 mobs' message (`java_mods_121/mobs.rs`), which the window draws
- [x] a player's attack or use on a mod's mob runs the game's own `attack` / `interactOn` in the runtime (`entityAction`, `java121_entity_action`; tested: a hat stand breaks), its drops land as items
- [x] the mobs are saved with the level (`entities121.json`) and brought back before its first tick (tested: 14 saved, 15 back with passengers)
- [x] natural spawns of the mods' types where Horizon's spawner picks them from a biome's list (`spawnNatural`: the type's and the mob's own checks; 1 of 18 took on the test's flat spot)
- [x] chunk-generation spawns of the mods' types (`spawnGenerated`, `java121_spawn_generated`: surface, placement, rules, chunk-generation `finalizeSpawn`; 1 type took on the test's flat spot, as the natural spawns); spawn eggs on the ground (a mirror level's local difficulty without a chunk, and a stand-in chunk for code that asks for one outright: a plunderer egg made a plunderer)
- [x] Horizon's players are present in the mirror level while the mobs tick (`ServerLevel.players`: checkDespawn, goals that look for a player)
- [x] the mods' mobs' renderers (18 of 18 renderers are made, 15 of 15 living entities draw, model layers included); projectiles: the cannonball and rope arrow live and tick; the three not alive after 5 ticks (`falling_ash`, `pearl_marker`, `slingshot_projectile`) remove themselves when spawned bare (no owner, block or target), as their code says
- [x] the mods' recipes of their own types listed for the recipe viewers (`Recipes121`: 1755 from the real mods, with station, time, experience, container; `java_mods_121::tick_java121` adds them beside the 1.20.1 runtimes')
- [x] the mods' placed features: listed (`modFeatures`: 43 from the real mods), placed by the mods' code on the chunks Horizon decorates (`Worldgen121.place`, `Generator121`, heights and biomes asked of Horizon, ore veins through `MirrorSection121`; 10 of 43 place on flat overworld ground, the rest are for other dimensions or need terrain) and wired into Horizon's generator (`install_121`); not yet seen in a real world
- [x] the mods' structures start and place through Horizon's generator (types, placement types, start, place)
- [x] the mods' fluids flow by their own code (Horizon's water leaves them; ticks scheduled on change) and draw with their own sprites
### M6 (99%) menus shown (slot sync, clicks back), mods' screens, tooltips
- [x] a recorder for `GuiGraphics` (`Graphics121`, `GuiGraphicsMixin`): fill, gradient, blit, GUI sprites (whole and part), text, items, decorations, tooltips, scissor
- [x] a headless client (allocated `Minecraft`, measuring font, default options, no GL, no narrator)
- [x] the screen of the player's open menu from `MenuScreens`' registry (vanilla's and the mods'), drawn per frame; tested with the stonecutter
- [x] input: press, release, drag, move, scroll, key, char, close; a slot click runs on the server's menu; the 36 inventory slots go both ways (tested: shift-click into the stonecutter)
- [x] the client shows it (`java_mods_121/screens.rs`, sharing the 1.20.1 glue's input translation and the 26.3 drawing code)
- [x] nine-sliced and tiled GUI sprites follow their .mcmeta (`Graphics121.sprite`); tinted blits carry their tint, and fills and blits drawn under `RenderSystem`'s shader colour carry it too (`Graphics121.shaded`)
- [x] a real mod's screen checked in a frame: Farmer's Delight's cooking pot (its texture, the recipe book button, the empty-bowl slot sprite, labels); the recipe book itself is inert (no client player/recipe book here)
- [x] a menu's block entity stays the same object while its menu is open (RebornCore's `stillValid` compares it)
- [x] client resource reload: vanilla and the mods' client packs in a resource manager, the mods' Fabric reload listeners run (13 with the real mods), GUI sprites as named stand-ins; Tech Reborn's iron furnace screen draws with RebornCore's theme (its machine ticks first: Fabric's block-entity load event is fired too)
- [x] the mods' HUD: Fabric's `HudRenderCallback` runs each tick with the player's numbers (a client player stand-in sharing the mirror player's fields), its drawing joins the 1.20.1 mods' frame to the player's game (`Hud121`, `java_mods_121::hud_ops`); with the real mods the callbacks run clean and draw nothing until a target/overlay is active
- [x] key bindings: the mods' Fabric key mappings (`Keys121`, `KeyMappingAccess`) are listed (7 with the real mods) and told to the player's game with the 1.20.1 ones; a press sets and clicks the mapping, then each server tick a client tick runs for that player (Fabric's `ClientTickEvents`), so a mod's key reaches its server half
- [x] screens a mod opens itself (`Minecraft.setScreen` from a payload receiver or a key tick: `MinecraftScreenMixin`, `Screens121.setFree`): shown on that player's game, drawn and given input like a menu's, Escape closes; tested with a fixture panel. Mod Menu's screen opens with the command `/modmenu` (registered when Mod Menu is among the mods; tested: it draws its list and buttons with the real mods), and Cloth Config's config screens open from its buttons through the same path (not clicked through in a test yet)
- [x] the mods' client half (`Client121`): once a tick for each player their client tick runs with a client level that reads the mirror's (`LevelMixin`, `ClientLevelMixin`), the player's own armour and hands, what the crosshair is on, the camera and the keys held. What it does to the world is dropped, as a client's prediction is; the payloads it sends its server half, its particles and its sounds go out
- [x] what mods draw in the world on no block or entity (`World121`: Create's value boxes, placement ghosts, selections): NeoForge's `RenderLevelStageEvent` runs and every buffer drawn is read back, by its render type (`RenderTypeMixin`) or the shader's texture (`BufferUploaderMixin`). It leaves in the HUD frame as the operation `world` and goes to that player alone on `horizon:java121_view` (`java_mods_121/view.rs`).
- [x] text drawn with the font past `GuiGraphics` (`FontMixin`: tooltip components, Create's goggles panel), and `RenderGuiLayerEvent` around the game's own layers
- [x] tooltips of the mods' items and the lines tooltip mods add, asked again with Shift, Control or Alt held (`Mirror121.tooltip`, `java_mods_120/tooltips.rs`; 1.20.1's take the keys too)
- [x] a click gives the held stack back whole when its components changed (`Mirror121.heldAfter`; a belt remembers its first shaft), and item cooldowns run out (nothing ticks the mirror's players)
- [x] dust particles with their colour and size; other particles with settings of a mod's own are still left out
- [x] a player's clicks, buttons, wheel and keys reach the mods' client half before the game does anything with them (`Input121`, `java_mods_121/input.rs`): NeoForge's `InputEvent.InteractionKeyMappingTriggered`, then the client's own `RightClickBlock`/`LeftClickBlock`, `MouseButton`, `MouseScrollingEvent` and `Key`. A click a mod takes goes nowhere else; asked once a click, however many packets it makes. A wheel turn it takes puts the hotbar back. The payloads that half sends run at once in the server half with the player's inventory, and what they change in it comes back (`receivePacket`'s last argument)
- [x] a mod that kept `Minecraft.getInstance()` from start-up holds NeoForge's own client, not the stand-in: `Client121.loaded` keeps that one's level, player, target and screen as the stand-in's, they share one `Options` (a second set of key mappings hid the mods'), and the stand-in's missing fields are filled from it. **A handler that does nothing and logs nothing: check which client it holds.** Create's value boxes work by their own code since, and `Create121` only stands in where the client half hears no clicks
- [x] a client level's block entity is one object from tick to tick (`ClientBlockEntities121.current`), as a client's is
- [x] a mod's key held over a stack in a screen (Ponder's W): the window says when it starts and ends (`tooltipkey`), and the tooltip is asked for each tick with the key down (`tooltipHeld`)
- [x] what a mod's screen draws that is no upright rectangle (Ponder's scenes): the operation `mesh` (`ScreenMesh121`), its quads sorted far to near by the window. A screen that pauses the world still gets its frames
- [x] players on the mods' entities (seats): `Riders121`, `java_mods_121/riding.rs`, seated each tick from the keys they hold; off by sneaking
- [x] what mods say to a player (chat, over the hotbar) from either half
- [x] a mod's particles with settings of their own: made, ticked and drawn by the mod's code with what it draws in the world (`Particles121`), where the loader has a client (NeoForge)
- [x] Fabric's `WorldRenderEvents` run for `World121` too
- [x] Horizon's items, mobs and players on or in the mods' blocks: told each tick as `Entity.move` tells a block (`HorizonEntities121.touch`: `updateEntityAfterFallOn`, `stepOn`, `entityInside`), before the blocks tick, and watched through that tick (`ticking`), as a belt moves who is on it there. A basin takes what is dropped in it, a belt carries. A player's move goes to their game as a `carry`
- [x] the mods' moving blocks are solid to the player (`Solids121`: each block of an entity that has `getContraption().getBlocks()` and `toGlobalVector`, or the box of one that `canBeCollidedWith`): the game collides with the boxes and moves with the one stood on (`riding.rs`, `carried`). Mobs and dropped items don't collide with them yet
- [x] the client's part of a right-click on the mods' blocks and with their items (`Input121.use`), where many open their screen; a mod's refusal (`InteractionResult.FAIL`) ends the click
- [x] a mod's own screen is told as it closes or is replaced (`Screen.removed`), where many save what was set in it
- [x] blocks a command puts down are told they came (`blocksPlaced`: `onPlace`), also those placed in a world's first seconds
- [x] the client's own copies of the mods' entities (`ClientEntities121`), for what only the client's tick readies or looks for (a train's carriage, a contraption's seats and controls). Drawn only when the server's object draws nothing
- [x] what mods keep in a world (`SavedData`: train networks) is read from and saved to the world's `data/skyline/mods121/<loader>/<dimension>/`
- [x] a runtime with Sodium in it stays up (its hook in the loaded client's last frames asked the stand-in for a profiler). Far-terrain mods that generate and draw through Minecraft's own (SGVK) load and find nothing to do: the mirror's generator is a stand-in (`Generator121`) and the loaded client draws no frames

### One folder for every mod

Jars put into `mods/` beside `options.txt` are sorted at start into the folder their loader and Minecraft version have
(`horizon-jvm-remote`'s `sort_mods.rs`, called once before any runtime's jars are listed), 1.7.10's and 26.3's too. Where a
`mods/` already holds something that is no jar (this repository's does), the folder is `mods-unsorted/`. Jars are moved, never
over another; the log says where each went, and which stayed because it is for nothing Skyline runs.

- A jar says it itself: `neoforge.mods.toml`, `mods.toml`, `fabric.mod.json`, or 1.7.10's `mcmod.info`, and the Minecraft
  range in it. Kotlin for Forge and others that only wrap jars: what is in them.
- Many of 1.21.1's NeoForge mods say `[1.21,1.21.1)`, which leaves 1.21.1 out; they are taken for it.
- One that takes several of our versions (`>=1.20`, none at all) goes by its file's name, else where most of the others go.
- A jar with Connector's `connector:placeholder` sign is the Fabric mod it holds.

### Mods left out at start

`engine_mods.rs` leaves out what replaces the renderer or the engine (Sodium, Iris, C2ME, Lithium, Connector...), what adds to
those, and (Neo)Forge mods that need one that isn't there, which would stop the whole loader. The jars stay where they are;
the log names each with its reason.

### M7 (97%) the NeoForge child (`mods-java-neoforge-1.21.1/`), its own platform jar
- [x] NeoForge's own systems Horizon's gameplay reaches (2026-12-09; tested in `tests/neoforge121.rs` with Traveler's Backpack, Create and Farmer's Delight, in the game untested):
  - hoppers and droppers into and out of a 1.21.1 mod's block, both loaders (`Loader121.hopperInsert`/`hopperExtract`: NeoForge's item handler capability, Fabric's Transfer API, a plain Container else; `java_mods_121/hoppers.rs`): a hopper takes out of and feeds a placed backpack
  - global loot modifiers on Horizon's loot (`Mirror121.modifyLoot`, `java_mods_121/loot.rs`): a block broken, a mob's death, a container filled pass through NeoForge's `modifyLoot` (58 of Farmer's Delight's: its foods in a dungeon chest, straw from grass cut with a knife)
  - fuel and compost values of the mods' items as 26.3's `cooking_fuel` and `compostable` components: the runtime's (Fabric's FuelRegistry and composter map, NeoForge's `getBurnTime`) and the jars' `furnace_fuels`/`compostables` data maps (63 from Create and Farmer's Delight)
  - events for what Horizon runs itself (`java_mods_121/events.rs`): a mob's death and drops (NeoForge's LivingDeathEvent and LivingDropsEvent, Fabric's ALLOW_DEATH/AFTER_DEATH), a crafted, smelted or picked up stack (ItemCraftedEvent, ItemSmeltedEvent, ItemEntityPickupEvent.Post), a tamed animal (AnimalTameEvent, which may cancel it), a vanilla block broken (BlockEvent.BreakEvent after the break, to both runtimes)
  - NeoForge's gameplay events in general (2026-12-10, `NeoEvents121`, `Event121`, `java_mods_121/events.rs`): one channel (`Mirror121.event`, a name and JSON both ways, chained through both runtimes so one mod's change is what the next hears) and a startup question of which events have listeners (`Mirror121.listened`, NeoForge's bus read by reflection) so Horizon tells only those. 30 events, each made and posted in `tests/neoforge121.rs` (Create listens to 15 of them): LivingIncomingDamageEvent, LivingDamageEvent.Pre/Post (amount, cancel, invulnerability), AttackEntityEvent, PlayerInteractEvent.EntityInteract/RightClickBlock/LeftClickBlock/RightClickItem (cancel, result, useBlock/useItem), BlockEvent.EntityPlaceEvent, CropGrowEvent.Pre/Post, BonemealEvent, ExplosionEvent.Start/Detonate (the blocks left), PlayerXpEvent.XpChange, LivingExperienceDropEvent, ServerChatEvent (cancel, text), PlayerLoggedOut/Respawn/ChangedDimension, PlayerTickEvent, EntityJoinLevelEvent, FinalizeSpawnEvent, PlayerEvent.BreakSpeed/HarvestCheck, ItemTossEvent, LivingJumpEvent. Hits, crop growth and spawns come mid-tick: told without the world (`event_detached`), their world changes applied at the next tick
  - LivingHealEvent, LivingFallEvent, FarmlandTrampleEvent and a mob's LivingJumpEvent through Horizon's engine hooks (`entry.rs`), told detached; a 1.21.1 mod's own block's clicks stay in their runtime (not told twice)
  - Fabric API's side of the same channel (`FabricEvents121`, handlers read from `ArrayBackedEvent`): ALLOW_DAMAGE, AFTER_DAMAGE, AttackEntityCallback, UseEntityCallback, UseBlockCallback, AttackBlockCallback, UseItemCallback, AFTER_RESPAWN, LEAVE, AFTER_PLAYER_CHANGE_WORLD, ENTITY_LOAD; tested in `tests/world121.rs` (Farmer's Delight, Tech Reborn, Jade and others listen to 6 of them)
  - an EntityPlaceEvent's snapshot is the replaced block and its level reads the placed one (`Mirror121.seen`); Horizon's mobs are kept stand-ins by id (`Event121.standIn`: what a mod keeps on one stays), at the mob's place with its health and name; a mob's heal or trample is told with its type (`events.rs`' mob table, kept while a mod listens)
  - entity ticks (EntityTickEvent.Pre/Post for Horizon's mobs, one call a tick, told after they ticked: a cancel can't stop it) and chunk loads and unloads (ChunkEvent.Load/Unload, Fabric's CHUNK_LOAD/UNLOAD; batched to the level's next tick, an empty stand-in chunk at the place)
  - a Fabric handler that fails doesn't keep the others from hearing it (`FabricEvents121.each`); collections mods' mixins add to a level are made on the mirror's (Fabric API's `loadedChunks`); the creative tabs' registry level is made under Fabric's names too (it failed: a field looked up by Mojang's name)
  - fluid and energy capabilities: nothing on Horizon's side moves fluids or energy between blocks (no pipes, cables or tanks of its own); a bucket on a mod's tank is the mod's own click, run in their runtime
  - items drawn by code that look at the client's player (Create's linked controller, worldshaper) draw with a stand-in: 53 of 53
  - stacks go to the mods with their components (a backpack's contents)
- [x] a real NeoForge pack played (280 mods, 2026-12-25 on)
- [x] NeoForge 1.21.1 (21.1.268) installs with `tools/java_bridge/fetch121neo.py` into the cache (installer from maven.neoforged.net; when Mojang's mappings host is out of reach the names come from Fabric's file and the installer's processors run here); patched client and server jars built; a dedicated server starts under it (ModLauncher, Mixin 0.8.7, mojmap names, so `platform121`'s named jar fits without a remap)
- [x] a NeoForge child (`neoforge121::start`): NeoForge's client started as a launcher starts it (`fetch121neo.py` writes `neoforge/launch.json`), the platform as a NeoForge mod (`build121neo.sh`'s `platform121-neoforge.jar`: `NeoMod121`, `NeoRuntime121`) hides the window once the client has loaded and connects back; `start`/`report` give the mods and the registries in Report121's names. Tested (`tests/neoforge121.rs`, Xvfb, Java 21): vanilla boots in 24 s (1060 blocks, 1333 items, 130 entity types, as Fabric's); with Create 6.0.10 and Farmer's Delight 1.3.4 in 28 s (7 mods, 1835 blocks, 2217 items, 140 entity types)
- [x] a pack that can't load (a missing dependency) fails at once with NeoForge's reason (`child::Config::gives_up`: its crash report line), not after the timeout behind a hidden error screen; Forge 1.20.1's child too
- [x] the game's side, one 1.21.1 runtime at a time: with no jars in `mods-java-fabric-1.21.1/`, the client runs `mods-java-neoforge-1.21.1/`'s in NeoForge's child (`java_mods_121::Loader121`; its content cache in `java-121-neoforge`, carried as a NeoForge instance: `tests/neoforge121.rs` carries Create's and Farmer's Delight's assets); the Mods page lists them
- [x] both 1.21.1 runtimes at once, written, not run in the game: `Runtime121::join` puts NeoForge's child beside Fabric's; a call goes to the runtime that owns what it names (a namespace in its arguments, or `for_id` for a clicked, broken or exploded block; a command by the commands only one has; a menu by the runtime that opened it), answers that list things are merged (names once, counts added, JSON merged), ticks run in both, entity ids of the second carry `ENTITY_OFFSET` and its structure handles a bit. The game starts each loader's runtime from its own folder and cache (`java-121-fabric`, `java-121-neoforge`) and joins them when both are up (`java_mods_121::join_booted`). Untested with real mods in both: a `give` or `/summon` of the second's items goes to the first runtime (commands both have are the first's)
- [x] NeoForge's jar-in-jar mods (Create's Ponder and Flywheel in `META-INF/jarjar/`) are written out as mods of their own when they name a `modId` in `neoforge.mods.toml`/`mods.toml` (`content120::forge_named`, tested), so their assets are carried too
- [x] the platform as a NeoForge mod: the same sources as Fabric's, the loader behind `Loader121` (`FabricLoader121` holds what was Fabric API's: events, mod packs, reload listeners, model plugins and Indigo, fluid handlers, keys, HUD, payloads; `NeoLoader121` posts NeoForge's events on its bus, loads its server configs, takes its mod packs from `ResourcePackLoader`, its data registries, biome modifiers, fluid types, GUI layers, key mappings and payload registrations, and the resources and models its client loaded). NeoForge's client is real until it has loaded: then it parks (`MinecraftParkMixin`) and the GL mixins stop GL from then on (`Loader121.headless`). An allocated object gets NeoForge's patched-in fields made (`Mirror121.loaderFields`: `ServerLevel.capListenerHolder`); a mirror player's listener answers NeoForge's channel questions (`NeoPacketListenerMixin`)
- [x] the same mirror calls as Fabric's (`tests/neoforge121.rs`, with Create 6.0.10 and Farmer's Delight 1.3.4): blocks placed and read, a lever's click with its sound, commands, random and scheduled ticks, server ticks with the mods' listeners (Create's), Create's casing and depot placed by their own code, Farmer's Delight's cooking pot with its block entity, its menu and its own screen drawn, its stove ticking; the content facts (`create,farmersdelight`)
- [x] NeoForge's per-position models (ModelData, connected textures) drawn by code: `NeoLoader121.drawnByCode` picks the models that answer `getModelData` themselves, `renderModel` gives their quads at the position for every render type and side. Not run with real mods yet. No event after a break: NeoForge has none (its `BreakEvent` comes before, and Horizon sends that one), so nothing is faked
- [x] run in the game with Traveler's Backpack beside the Fabric mods (both runtimes joined). Fixed on the way: NeoForge's patched collections on a mirror level (`ServerLevel.capturedBlockSnapshots`, `dragonParts`); creative tabs read with the mods' configs loaded and a registry level for the client; a held item's menu isn't closed by its own still-held check; Shift reaches a held item's use (a backpack places only then); client receivers get a client player; screens get a window the size Horizon shows (a backpack's rows come from it); items drawn by code on NeoForge's own atlas keep each quad's sprite (`Render121`'s capture reads it from `putBulkData`). Tested in `tests/neoforge121.rs` (`neoforge_backpack_opens_and_places`: opens, draws its screen, places with its block entity, the block draws 96 quads; the cactus backpack's item model has its own texture; 51 of 53 code-drawn items draw)
- [x] the content carry-over of its mods (blocks, items, recipes) and the runtime's mirror, as M2-M5 for Fabric: the same `content121::build` and mirror calls (tested with Create and Farmer's Delight)
- [ ] **Traveler's Backpack: on hold (2026-12-10).** Done: a full backpack places through its mod (`use_block` reads the stack's top-level id), draws and drops its contents when placed; foreign items (another runtime's, 26.3's) go in as carried paper (`Foreign121`) and come out as themselves; no ghost block on the client (no placement prediction for 1.21.1 items); JEI search typing. Still missing, as the user found in the game:
  - (fixed 2026-12-25, tested) a backpack opened **from the hand** lost what was put in and doubled what was taken out: `useBlock` didn't pin the stack its screen works on (`HELD_OPEN`), as `useItem` did, and `Mirror121.key` told stacks apart by `getComponentsPatch()`'s text, where a mod's component may print as its name alone. The player's `selected` is Horizon's now too
  - carried items still show as paper in its screen while inside (the frame's stacks are the runtime's)
  - (fixed) an empty backpack used in the air didn't open

### M8 a real pack, performance, Java 25
- [x] the child runs on Java 25 (tested: the real-mods world test passes with `HORIZON_121_JAVA` set to a JDK 25 runtime from PyPI's `jdk4py`; the JDK choice prefers 25, accepts 21+)
- [x] a real pack in the game (GPU): the sections from 2026-12-25 on

## M1 status: Fabric 1.21.1 boots hidden in its own JVM (2026-11-28)

**Runs:** Horizon's side (`boot121::start`) starts the child, `Boot121` starts Fabric Loader
**0.20.1** with its own Minecraft provider (it remaps Mojang's jar to intermediary on the
first boot, cached in `.fabric/remappedJars`), loads Fabric API, bootstraps the registries,
makes a headless client and runs every mod's `main` and `client` entrypoints one by one. A mod
that fails is recorded and the others still run.

| Run (2-core cloud box, Java 21) | Start | Mods | Blocks / items / entity types | Entrypoints failed |
|---|---:|---:|---:|---:|
| Vanilla + Fabric API + Mod Menu | 16 s | 54 | 1060 / 1333 / 130 | 0 of 25 |

The report matches facts of vanilla 1.21.1 known independently: a diamond sword has 1561
durability (read from its default components), ender pearls stack to 16, oak stairs have 80
states, glowstone has light 15, there are 64 biomes, and the crafter (1.20.3) and the trial
chambers' trial spawner and vault (1.21) exist. `tests/boot121.rs` asserts these.

**What 1.21.1 needed that 1.20.1 did not** (the places the copy of `r120` broke):
- `Item.getMaxStackSize()`/`getMaxDamage()` are gone: read `Item.components()`.
- `User` takes a `UUID`; `ClientPackSource` and `FolderRepositorySource` take a
  `DirectoryValidator`; `DownloadedPackSource` needs the launch's user data.

**Not done / not verified:**
- Only that one pack (12 mods) has been booted; its mods' client code (screens, renderers) is
  not exercised: there is no window.
- Only the boot and report exist. No mirror, no content, no screens, no networking: the
  runtime answers `start`, `report`, `facts` (needs the platform jar, not built) and `ping`.
- No `platform121` mod (the 1.21.1 counterpart of `platform120`) and no `build121.sh`.
- Java 17 is not supported for this runtime (1.21.1 needs 21); `boot121::start` says so.
- The Rust side reuses `boot120`'s types (`Fabric120`, `Runtime120`); they should be renamed
  to something version-neutral when the shared parts move.

## M2 status: the content facts (2026-11-28)

`platform121` (`java/platform121/`, built by `tools/java_bridge/build121.sh` against Mojang's
1.21.1 jar remapped to Mojang's names, then back to intermediary, as `build120.sh` does) holds
`Content121`: the oracle facts `horizon-port-pack`'s carry-over reads, in the schema
`Content120` writes. **Blocks** are read as 1.20.1's are. **Items** are 1.21.1's advantage: an
item's numbers are its *default data components* (`Item.components()`), so each is encoded with
its own codec (`TypedDataComponent.encodeValue`) instead of being rebuilt from getters.
Vanilla's diamond sword comes out with `max_damage` 1561 and its attack-damage and speed
modifiers, the golden apple with its food effects, a pickaxe with its `tool` rules.

- **Trap:** a `tool` component's block sets are `HolderSet`s of the *built-in* registries. Encoded
  against `VanillaRegistries.createLookup()` they are "not valid in current registry set"; the
  codec has to be driven with `RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)`
  (dynamic registries, e.g. enchantments, fall back to the lookup). The test checks 0 skipped.
- `tests/boot121.rs` boots vanilla through Rust and the socket, writes the facts and checks the
  values above (`-Dhorizon.facts.vanilla_items=true` adds vanilla's items so a mod-free run has
  something to check).
- **Tags** (`Tags121`, vanilla's `TagLoader` over the data packs a server opens, plus Fabric API's
  mod packs), **creative tabs** (`CreativeModeTabs.tryRebuildTabContents` over `Registries121`'s
  merged lookup: built-in registries first, vanilla's dynamic ones after, de-duplicated or the
  merge throws on `loot_condition_type`) and **mob effects** are in the facts.
- **On the real pack** (12 mods: Farmer's Delight, Tech Reborn, Waystones, Supplementaries +
  Moonlight, Jade, AppleSkin, Balm, Cloth Config, Mod Menu...; 2026-11-28, Java 21): 72 mods
  boot with 0 failed entrypoints in 23 s; the facts hold 731 mod blocks, 1136 mod items
  (0 skipped components; Supplementaries' own `supplementaries:charges` component encodes too),
  465 block and 869 item tags (`c:ingots` has 26 members, Tech Reborn's among them), and 3
  creative tabs (Farmer's Delight 184 items, Tech Reborn 644, Waystones 51).
- **Not in the facts yet:** villager trades, armour layers. **Not done at all:** the Rust
  carry-over for 1.21.1 jars (`content121.rs`), the world mirror.

## M2 groundwork (read from the jars, nothing run)

A pack of 12 common 1.21.1 Fabric mods (Waystones, Balm, Farmer's Delight Refabricated,
Supplementaries + Moonlight, Tech Reborn + RebornCore, Jade, AppleSkin, Cloth Config, Mod Menu,
Placeholder API) was read statically:

- **Datapack folders are singular** in 1.21.1 (`recipe/`, `loot_table/`, `advancement/`, tags under
  `tags/<kind>/`); 1.20.1 used `recipes/`, `loot_tables/`. `horizon-port-pack`'s `jar.rs` already
  counts both spellings, and `legacy120.rs` is the 1.20.1 -> 26.3 renaming step. A 1.21.1
  carry-over needs only the formats that changed after 1.21.1, so it should be thinner than
  `legacy120`; not yet written.
- **Every mod here has a `main` and a `client` entrypoint** and 1 to 2 Mixin configs; Tech Reborn
  alone ships ~2600 recipes. Most also declare optional JEI/REI/EMI/Jade entrypoints, which the
  runtime ignores unless that API is present.
- **Needed next:** the 1.21.1 carry-over, then the world mirror.

## What common mods need (roadmap, 1.21.1)

What a pack of common mods (Create-likes, tech, food, storage, worldgen) asks of the bridge,
in the order that unlocks the most mods per unit of work. Core features first; a mod's own
bugs after.

1. **Boot a real pack** (M2 start). Dependency ranges, mixin failures against hollow
   classes (`Constructed121`: replaying constructor injections), mod libraries.
2. **Content: blocks and items.** Blocks with properties, items with default components,
   creative tabs, tags, recipes (1.21's recipe JSON differs from 1.20.1's; not yet
   checked against what `content120` reads), loot tables. Converted once into Horizon content mods,
   as `content120` does.
3. **Item components across the wire.** 1.20.5's `ItemStackComponentizationFix` is for
   1.20.1 → 26.3; for 1.21.1 → 26.3 the components are *already* components, so most of them
   cross by registry name. Mods' own component types need a codec round trip through Horizon.
4. **World mirror and ticking.** Chunk-section mirror pushed as deltas (not per-block reads),
   block entities as opaque NBT, mod blocks that tick, shapes per position.
5. **Networking.** Mods' `CustomPacketPayload`s (Fabric API's `PayloadTypeRegistry`) to and
   from Horizon's players; the largest user-visible gap after content.
6. **Menus and screens.** `AbstractContainerMenu` sync and the screens' drawing, as
   `Screens120` records it.
7. **Rendering.** Block and item models, block entity renderers, entity renderers.
8. **Entities, worldgen, fluids.** Data-driven features and structures; the mods' biome
   modifications.
9. **NeoForge 1.21.1** as another child (`java-bridge-neoforge.md` is the 26.3 prototype's
   plan): the largest mod ecosystem for this version. Its loader's source is never read.


## M2 progress: carry-over (content121)

`horizon_jvm_remote::content121::build` mirrors `content120`: imports the jars, inventories them,
has the running 1.21.1 runtime write the facts (platform121 `Content121`), then carries each jar
into a Horizon content mod folder (creative tabs, effects, foods, trades from the facts).
Run: `cargo run -p horizon-jvm-remote --example content121 -- MODS RESOURCES OUT`
(RESOURCES may be a missing path: then the 26.3 vanilla matching is skipped).

Real 12-mod pack (Farmer's Delight, TechReborn, Waystones, Supplementaries, Jade, ...):
1791 blocks, 1136 items, 40+ carried folders with models, textures, blockstates, recipes
and Horizon data. Not yet: the calls the 1.20.1 side asks the running game for (loot pools,
tints, spawn eggs, runtime packs, worldgen), villager trades, and the world mirror.

## M2 progress: the world mirror (first slice)

platform121's `Mirror121` makes a hollow `ServerLevel` (no server, no chunks) whose blocks are
Horizon's: `LevelMixin` sends `getBlockState`, `getFluidState`, `setBlock` and `isLoaded` to it
(reads ask Horizon, writes become `setBlock` events, a call reads its own writes), and cancels
neighbour updates (Horizon's to run). Tested through the game's own `Level.setBlock`.
Block entities too: one object per position per call, loaded from Horizon's NBT with the game's own
`BlockEntity.loadStatic`, made with the block as a chunk makes them, and sent back at the call's end
when a mod changed them (tested with a chest). A hollow server (`Server121`) gives
levels the registries as vanilla's WorldLoader makes them (worldgen and dimensions from the data packs,
mods' included), the reloadable data (recipes, loot, tags bound, advancements) and `registryAccess()`.
A mirror player (a real `ServerPlayer` on the hollow server, no connection) uses items on
blocks through vanilla's own game mode (`useBlock`; tested with a lever). Block entities tick with their
blocks' own tickers (`tickBlockEntities`; a furnace with ore and coal lights itself). Scheduled and random block ticks
(`tickBlocks`; a lit lamp switches off). A click that opens a menu reports its type and title
(a chest: `minecraft:generic_9x3`), for Horizon's screen. Clicks inside the open menu run through vanilla's `clicked` (a shift-click moves a chest's diamonds out). Items a mod drops (`addFreshEntity`) and experience become `spawnItem`/`spawnXp` events for Horizon (the stack as the game saves it, components included). Next: mob entities,
then M3 (networking, rendering).

## M2 progress: Horizon's side of the mirror

`mirror121.rs`: while the runtime runs a call in the world it asks Horizon for the blocks and block
entities it reads (`World120`, the same trait as 1.20.1's) and tells it what the mods did, returned
as an `Outcome` (blocks set, block entities changed, items and experience dropped).
`place_in_world`, `use_block_in_world` (with the menu it opened) and `tick_block_entities_in_world`
are tested against a fake world (`tests/world121.rs`): a click on Horizon's lever comes back as a
`setBlock ... powered=true`. Still to do on Horizon's side: converting 26.3's state names to
1.21.1's and back, and calling these from the game loop.

### Real mods in the mirror (checked)

`HORIZON_121_MODS=/tmp/mods121 cargo test -p horizon-jvm-remote --test world121 real_mods`: with the
12-mod pack, Farmer's Delight's cooking pot places with its block entity (sent to Horizon), its click
opens the mod's own menu (`farmersdelight:cooking_pot`), and Tech Reborn's iron furnace and Farmer's
Delight's stove tick. The mods' own data registries (Fabric API `DynamicRegistries`, e.g.
Moonlight's map markers) are loaded with the data packs.

## M3 progress: payload networking

`Packets121`: what a mod sends a mirror player through Fabric API (`ServerPlayNetworking.send`) is
taken as a `packet` event (channel id, payload bytes as the mod's codec writes them) in
`Outcome::packets` for Horizon to deliver to the real client; what the client half sends
(`receive_packet_in_world`) is decoded with the mod's C2S codec and handed to its registered
receiver. Tested with the `hello121` fixture (built by `build121_mod.sh`, which now compiles
against the Fabric API networking modules): an echo payload goes both ways. Next: Horizon's client
half sending/receiving these on 1.21.1's channels, menus' slot sync, rendering.

Fabric's lifecycle events fire as a server's would: `SERVER_STARTING` when the server is made, `LOAD`
for each level and `SERVER_STARTED` after the first, `ServerPlayConnectionEvents.JOIN` when a player
first appears (the fixture's welcome packet), and `serverTick` fires the start/end tick events of
the server and its levels (`server_tick_in_world`). A listener that throws is said and skipped. A
level's chunk source holds only its saved-data storage (`SavedData`, in the open world's own
folder), so mods' world state works; a hollow `ChunkMap` (with a hollow `WorldGenContext`) is there too. One `SERVER_STARTED` listener of
the 12-mod pack still reaches for the chunk generator (world generation, Horizon's); it is said and
skipped.

State names between the games: a 1.21.1 mod's block state that Horizon (26.3) lacks is read as its
block's default state (or air for a block it lacks) in the child, and written back as the block alone
(or dropped, said once) by `States121` (`Runtime121::set_states`, from the prepared `facts.json`).

## M3 progress: Horizon's client (first slice)

Feature `java-mods-121` (`game/java/java_mods_121.rs`): Fabric 1.21.1 jars in `mods-java-fabric-1.21.1/`
beside `options.txt` (NeoForge's will be `mods-java-neoforge-1.21.1/`; the loader is in the name) become
content mods like the 1.20.1 ones: from the cache when the jars are the ones it was made from (the
runtime then boots beside the game's start), else made with the runtime, which then stays up. The
runtime gets Horizon's block states (`States121`). Needs `fetch120.py --runtime fabric121`'s folder and `build121.sh`'s
platform jar. A right-click on a 1.21.1 mod's block or with its item runs the mods' own `useItemOn` on Horizon's world (`java121_use_block`, after the 1.20.1 hook; the feature turns `java-mods-120` on for the shared world glue); what it set, dropped and did to the held stack lands. Their block entities and Fabric's server tick events run each game tick (`tick_java121`). Not yet: menus shown, payloads to the client half. (The client is type-checked with the feature on by `tools/java_bridge/check_client121.sh`, which stubs the audio and HID system libraries a build container lacks; a real build and a run still need a machine that has them.)

## What Mekanism and Sophisticated Storage needed (2026-12-25)

None of it is about those mods alone:

- **The side is the thread's group.** NeoForge and Forge tell the client from the server by it
  (`EffectiveSide`), and one thread is both here. `Mirror121.half(client)` moves the thread between
  `SidedThreadGroups` as it switches `clientHalf`; `Mirror120` does the same. Before, Mekanism's
  cable networks were filed as the client's copies: they filled and gave nothing.
- **A block entity that comes in invalidates its position's capabilities** (`blockEntityLoaded`), as
  `clearRemoved` does. A neighbour that asked too early never asked again.
- **A block entity whose class has its own `setChanged`** isn't heard by the mixin on vanilla's:
  `Mirror121.quiet` finds those by class, and `finish` looks at them after every call.
- **`ChunkMap` has an empty `PlayerMap`** and empty maps, not nulls: mods ask who watches a chunk before they send.
- **The server has a `StructureTemplateManager`.**
- **The stand-in client is filled from the loaded one (`Client121.filled`) before a model or a renderer
  draws**: a model may ask for the item renderer as it gives its quads.
- Pictures outside `textures/` are carried there too (`mekanism:gui/base.png`), and names with gaps
  (`"%s%sBarrel"`) without them (port-pack `carry.rs`).

## The night of 2026-12-25: what more mods asked for

- **A tick asks once.** `Mirror121.ahead` fetches every machine's state and data in one question
  (`blocksAhead`), and a call that looks around reads in 4x4x4 cubes (`blockStates`); a machine
  Horizon's copy of which is what this side last told is neither parsed nor saved again (`Told`).
  1,479 turning shafts: 96 ms a tick before, 23 after; 510: 36 and 13. Frames stayed at 120 a second.
- **A block may count as air and be a mod's** (what is between Create's crushing wheels). Only
  `Blocks.AIR` itself stands for "another runtime's block"; `isAir()` is never the test.
- **What a mod sends through its own block goes through** though Horizon's one shape for all would hold
  it (`HorizonEntities121.onlyHorizonStops`); what a mod noted on an item it dropped
  (`getPersistentData`) is noted on that item's stand-in (`born`, `remember`).
- **`sendBlockUpdated` counts as a change**, as `setChanged` does. The same block in another state keeps
  its block entity, read before the write.
- **The same stack is the same object** while nothing about it changed (`sameStack`): Create's arm
  forgets its targets when the held stack is another object.
- **Foods** tell how they are eaten (`consume`), and a use that takes time is left to Horizon.
- **Fabric**: `ServerPlayNetworking.canSend` answers by the registered payloads; the mods'
  translations are loaded (their screens measure names); a resource pack a mod only offers is off.
- **Atlases other than the blocks' are slots too** (`Sprites121.atlas`): a mod's chest was drawn from
  the blocks' atlas.
- The stand-in client has a light texture and the overlay's parts (Jade).
- A stack-shaped entry whose id is of a mod here is that mod's own, not a foreign stack (`Foreign121.ours`).
- **1.21.1's code never reads the world through the 1.20.1 level's `block_state`.** That one gives
  stand-ins for what 1.20.1 lacks, and with 1.20.1 mods beside them every 1.21.1 mod's block read
  as stone to its own mod: no block entity from a command, and machines drawn as stone cubes.
- **Mobs and items stand on the mods' moving blocks** (`Solids121` gives the boxes near them too; the server
  half holds them: `riding.rs` `held`). Blocks that begin to move turn into an entity in the same tick, so any
  tick in which a mod changed blocks asks for its entities at once (`blocks_changed`), not at the next idle look:
  a pig fell through a lift in the half second before.
- **A cart that carries a mod's entity lives on the Java side** (`HorizonEntities121.kept`), where that entity can
  ride it, and is Horizon's again once it carries none (`released`). Horizon's carts are told of the mods' rails
  (`Loader121.cartPassed`), may roll on any block with vanilla's rails tag and a `shape`, and pass through one that
  only stops others (`minecart_moves.rs` `PastRails`). A cart that carries something (a rider, a chest's things) looks
  occupied to them (`HorizonEntities12x.taken`): a rail pushes it, nothing is built onto it, and it can't be taken
  away, as the stand-in has none of what it carries. The same on 1.20.1.
- **Vanilla moved 137 entity pictures between 1.21.1 and 26.3** (128 or so from 1.20.1): a mod that draws with one
  drew nothing. The content build copies them from the player's own old jar under the mod's namespace
  (`content120::old_entity_pictures`), never under `minecraft`: the content check turns the whole mod away for that.
- **The mods' key bindings are on Horizon's Controls page** for 1.20.1 and 1.21.1 too (`KEY_MAPPINGS_OLD`); the game
  tells the chosen keys before the first press after a change (`{"kind":"bind","chosen":{..}}`), and
  `Keys121.chosen` puts them on the mappings. Create's wrench wheel has no key until the player sets one.
- **A texture that repeats** (coordinates past 1) runs into its neighbours in an atlas: such quads are cut into one
  per repeat (`mobs.rs` `tiled`). Screens' shaped drawing takes triangle strips and fans too (radial menus).
- Create's trains: controls face forward and the driver (a blaze burner) sits on their front; a line's end stations
  face outward; a train that turns back needs controls and a driver at both ends.
- **A block entity taken from the level hears it** (`Mirror121.going`: `setRemoved`, as `LevelChunk.removeBlockEntity`
  tells it). It never did: Create's shafts turned on until its own three-second check, and a mod's network kept a
  machine that was gone. `removed` uses the live object, which the mod's other blocks know, not a copy from NBT.
- **Vanilla's block entities are one object while their block stands**, and are read again before each tick
  (`vanillas`, both versions): Create keeps the chest its funnel once looked up, by its item handler. With a new
  object each time, what it put in arrived up to half a minute late (1.21.1) or not at all (1.20.1).
- **Stacks are whole after a trip through an older version** (`java_mods_120/stacks.rs`): what it can't say of one is
  sealed in the stack's custom data (`horizon_was`) and put back on return. A chest beside any 1.20.1 machine lost its
  enchanted books' lore, potions' effects and shulker boxes' contents; on 1.21.1 names and lore.
- A mod's screen that opens while a button is held: every key goes up then (`java_binds_let_go`), as
  `Minecraft.setScreen` does. The release went to the screen, and the mods saw the button held for good.
- **What a block entity shows clients alone** (`ClientBlockEntities121.data`, both versions): its client copy was made
  anew only when its *saved* data changed. A station's "its train can be taken apart" is only in the update tag, so its
  button stayed dead. A block entity that tells of a change (`sendBlockUpdated`, or straight through
  `ServerChunkCache.blockChanged`, which is Create's way) has its update tag looked at again.
- **Keys a mod lets go of** (`LetGo121`, `KeyMapping.setDown(false)` in the client tick): the player doesn't walk on them
  (`JavaView::without_taken`), though the server still hears them. A linked controller's W walked its player away.
- **The client half's use** starts with the item's say before the block (`onItemUseFirst`), and its `LeftClickBlock` ends
  nothing: the server's own event does. It was skipped for the mods' own blocks (Create's clipboard broke what it was
  to paste to).
- **A moving platform that becomes blocks again** does so on the grid, up to a block above or below: who stood on it is
  put on those (`java121_put_on_blocks`), or falls through them from inside.
- Drawing: a block's meshes are told as `=` while they are as last told; a render type's texture name is remembered; the
  HUD's frame is text once. Eight belts carrying items took Java 23 ms a tick, now 10.
- A redstone link placed by `/setblock` as a receiver has no link of its own in the real game either: give it data
  (`{Transmitter:0b}`). A one-sided signal makes its track one-way, and a station is entered from one side.
- **What mods keep on a player** (`PlayerNotes121`, `PlayerNotes120`): all that is in what the player saves and isn't
  vanilla's, so it holds however a mod or library keeps it (attachments, capabilities, Balm's own part). It was
  NeoForge's attachments alone; on Fabric nothing, on 1.20.1 nothing at all (now `players-<loader>.dat` beside the mods'
  world data). A world saved before, with attachments alone, still loads (`horizon_notes` marks the new form).
- **A block entity hears it is ready** (`blockEntityReady`: Forge's `onLoad`, Balm's `OnLoadHandler`) at once when it is loaded,
  and after the call that placed it when it is new, as `setPlacedBy` comes between in the real game. 1.20.1 never told any.
- **Teleports**: `Mirror121.teleported`, as 1.20.1's; Horizon moves whichever player it is, in the level they are in.
  A teleport may ask for its chunk first (`getChunkFuture`): answered at once.
- **The world's mod data is open before any mod's block entity loads** (`Mirror121.openFirst`, both versions; Horizon says which
  world by `World120::mods_data`). A HUD that looked at a waystone before the first tick opened it made the waystone take
  itself for a new one and save that over what it was. What was loaded for another world is dropped as one opens.
- A screen the server half closes with what a click told it closes at once (`screenInput`).
- 1.20.1: a packet's receiver runs in the half it is for (`Mirror120.in`). Create's funnel, told in the server's to flap, told
  itself again without end, and the machines of that tick stood still.
- Fabric 1.21.1's client half hears clicks too (`UseBlockCallback`, `AttackBlockCallback`, `ClientPreAttackCallback`).

### The client half's start, and items held in use (same day, later; also in the 1.20.1 child)

- **Client started**: Fabric's `CLIENT_STARTED` is told once, before anything needs the client half
  (`Client121.started()`, `Hud120.started()`), each listener by itself so one failing doesn't stop
  the rest. Balm sets up its client packet handlers there; without it Jade never got waystones' names.
- **A packet to the client half** is handled in the client's level with the client's player
  (`Mirror121.clientPacket`), not the server's.
- **`isDedicatedServer` is false** (`DedicatedServerMixin`): the child has a client half too.
- **Closing a screen**: a mod's screen calling `player.closeContainer()` closes Horizon's
  (`Screens121.closeAsked`).
- **Held and released items** (bows, crossbows, slingshots): `useItem` answers "still using";
  Horizon counts the ticks (`java_mods_121/holding.rs`) and calls `useHeld` each tick and on release.
  Food and drink stay Horizon's. Their own client is told as the use begins and ends (`LivingEntity`'s flags,
  `java121_tell_using`) and then slows them down and holds the item up, as the content cache says each is
  (`held_uses.json`). A use key moved off the mouse isn't seen being let go.
- **Stacks inside a stack's custom data** (1.20.1's `ChargedProjectiles`) are rewritten to the older
  format too (`stack_to_120`).

### Joining a level, and what mods ask of the client (same day, evening; 1.20.1 too)

- **`clearRemoved`** is called as a block entity joins its mirror level (`joins`), as
  `LevelChunk.setBlockEntity` does, and `setRemoved` as its block goes. Tech Reborn's casings sign
  up with their multiblock there.
- **Packets see the open screen**: a client receiver runs with `Minecraft.screen` as the screen the
  player has open, made first if no frame drew it yet (`Screens12x.shown`). Mods send their menus'
  numbers themselves (RebornCore's heat bar).
- **A menu's screen opened by a packet is ignored** (`Screens121.setFree`): Fabric's `open_screen`
  makes a second menu on the client's copy of the block, and what was put into it was lost.
- **GLFW asked directly** (`Glfw12x`): `glfwGetMouseButton`/`glfwGetKey` answer from the player's
  input, every other function about a window does nothing. LWJGL refused the null window and the
  mod's screen closed.
- **Vanilla's bars run for what mods inject into them** (`FabricLoader121.hud`, `GuiAccess`): the hotbar,
  hearts and food are drawn into a recorder that keeps only the mods' operations
  (`Graphics121.modsOnly`), as 1.20.1's. AppleSkin's and Farmer's Delight's hunger are such.
- **The player's effects and exhaustion** are in the state both versions' runtimes get.
- **OpenGL called by a mod itself** does nothing (`Gl12x`): with no context LWJGL ended the JVM. It also
  puts back Java's whole table of JNI functions, of which LWJGL 3.3 copies too few on Java 24 and later.

### What was dropped: the report

`Dropped12x.note(kind, what, why)` counts what the mods sent or did that went nowhere, and the game's
`logs/skyline-dropped-<version>-<loader>.txt` has it. LOST: meant to arrive. FAILED: it threw, or the
bridge said so in the log. EXPECTED: Horizon does it itself. Read it, with the bridge's warnings:

```sh
tools/java_bridge/dropped.py <game folder> [--all]
```

Note a new kind wherever the bridge returns early on something a mod did.

### The loaders' own tests

```sh
HORIZON_121_GAMETESTS=<Fabric API, its -testmod and fabric-gametest-api jars> \
  cargo test -p horizon-jvm-remote --test gametests121 -- --nocapture      # gametests120: HORIZON_120_GAMETESTS
HORIZON_NEO_GAMETESTS=<testframework and the built neotests jar> \
  cargo test -p horizon-jvm-remote --test neoforge121 neoforges_own -- --nocapture
```

`HORIZON_GAMETEST=<part of a name>` runs a few. `GameTests12x` puts each test 64 blocks from the last in a
mirror with no Horizon behind it and ticks it there. Any mod's game tests run so.

### A world's life, as the mods see it (all four loaders)

- **Their server stops and starts as a world opens**, and stops as the game ends (`Mirror12x.openWorldData`,
  `atEnd`): mods read and write their data then. The start at boot, before any world, is one more, of an empty world.
- **What they attach to a chunk or a level** is kept in the world's folder: chunks in `skyline_chunks.dat`
  (`ChunkNotes12x`), levels by the loader's own SavedData (`Loader12x.levelData`: a mirror's constructor never ran).
- **A code-drawn item is asked through its model's overrides** (`ItemRenderer.getModel`): Immersive Engineering's
  tools are another model for each stack.

### What mods do to a player (1.20.1 and 1.21.1)

- **Health, food, experience, effects, air, a push, damage, items**, from anywhere in the mods' code (a machine, an
  entity, an event): `PlayerWatch12x` compares the mirror's player with what Horizon last gave, as each call ends, and
  tells the difference (`playerChanged`); `player_changes.rs` does it to Horizon's player at the next tick. Damage goes
  through Horizon's own (armour, shield, totem, death). Before this none of it arrived.
- **The bridge's own writes** to a mirror player must end in `PlayerWatch12x.given`, or they count as a mod's.
- **Items** are only compared in calls that don't answer with the slots themselves (events, ticks: `withItems`).
- **`travel` and `changedDimension`** (1.21.1) carry the whole player with the ender chest and mode, and set the slots
  as the mods leave them: DimSwap saves the inventory at the first and puts another in its place at the second. The
  arrival is only told to a runtime that heard the departure (`LEFT` in `events.rs`): one that missed it (busy, not up)
  would take an inventory it never kept. 1.20.1 the same (`Mirror120.playerTravels`).
- **Block events** (`Level.blockEvent`: a pulley's rope, a bell, a lid) run at the level's next tick, on the server's
  block and then on a player's client copy (`BlockEvents12x`). Vanilla's blocks' are Horizon's, and so are points of
  interest (`onBlockStateChange` does nothing here).
- **What a Forge 1.20.1 client answers its server** is handled in the server's half (`ForgeLoader120.fromClient`): sent
  while a client's code ran, it was given the client's copies of block entities (Create's arm lost its targets).

### What a pack of 280 mods showed (2026-12-25, night; 1.20.1 too unless said)

- **Terrain heights off the conversation thread** (`Generator121.getBaseHeight`) come from vanilla's own generator over the
  world's seed and noises (`Noises121`). Each height copies the noise tree; `Density121` makes shared parts of it be copied
  once and looks up only the nodes the copy replaces. The heights are the same (compared over 20,000 of them), in half the time.
- **A mob's reads** are kept five ticks (`MOB_READS`), in cubes, and Horizon's entities around are asked by 16-block cells for
  the length of the tick (`HorizonEntities121.cells`).
- **A web lookup** a mod makes with no limit of its own ends after 2 s to connect and 3 s to read (`child.rs`,
  `network_options`): Java's default is for ever, and mods look up supporters on the game's thread as a player joins.
- **`WorldStem`** is made as vanilla's loader does before the levels: WorldWeaver learns the world's registries there.
- **Fields a mixin adds with a value** (`FieldInits121`): the mixin's constructor is followed for objects made without theirs.
- **`Minecraft.isLocalServer`** is true while the client half takes a packet: both halves are one program, and a config that
  came across is not to be put over the server's own (SpectreLib, NeoForge's configs).
- **Per-tick events** wait 25 ms for the runtime, not a click's 1.5 s; whatever waited over 200 ms is in the log with its place
  in the code ("the game waited").

- **Whole sections** (`section`): a call that reads a fourth cube of a 16x16x16 section gets the rest of it at once, its states
  as a list and two bytes each. Land with the pack came five times as fast, together with the next one.
- **Generator threads take turns** (`worker_lock` holds `WORKERS` too): one that didn't was taken for the game by the others,
  who then left the runtime alone for 3 ms after each of its calls; it stood idle most of the time.
- **Bare heights from Horizon's generator** (`baseHeight`), asked by a mod's own threads through `Peer.aside`: a question on the
  side while Horizon waits for an answer from Java. Null when it can't be asked, and Java works the height out itself.
- **Off the conversation thread** (`OffThread121`): mods that find paths on threads of their own read whole sections, up to a
  second old; what they set, and what blocks hold, stays with Horizon's thread.
- **Biomes and structures of the live level** (`biome`, `structuresAt`): `Level` answered the first only while generating, so
  every mod stood in plains. `Structures121` is each level's `StructureManager`.
- **A block entity is at its place before it is told it came** (`load`): a mod that looks itself up there had it loaded again,
  for ever, and running out of stack inside an answer broke the connection (`Peer.room` now runs out before the question).
- **`Level121Ref`** passes on every question a generator's world answers. A method missing in such a wrapper gets the trait's
  own answer without a word: when one is added to `World120`, look at all its wrappers.

- **Entity ids** (`boot121::FIRST_ENTITY`, `ENTITY_OFFSET`): 1.20.1 Fabric `0x7b…`, Forge `0x7c…`, 1.21.1 Fabric `0x7d…`, NeoForge
  `0x7e…`, the 26.3 bridge from `0x7fff_0000`; 16 million each. With Fabric and NeoForge side by side the second's used to
  overflow: every NeoForge mob had one id, none was drawn (`renderEntitiesBin` went to Fabric alone) and `/summon` said no.
- **One listener that fails** as Fabric's client resources load is its own failure (`Resources121.Alone`): it used to take every
  other mod's with it. `ParticleEngine121` is the particle engine a Fabric client that never started doesn't have.
- **`LogicalSidedProvider`** knows the mirror's server and client: work a NeoForge mod hands over for the next tick is run.

### Found by placing and clicking every block that holds something (`trymod.py`, 2026-12-26)

- **The client's own menu** (`ClientMenus121`, `ClientMenus120`). One menu, the server's, serves both halves, and nearly every
  screen is content with it. One whose code keeps something on the client's copy alone isn't: ComputerCraft's terminal, every
  screen of Refined Storage (`ServerProperty` where `ClientProperty` is asked for). When a screen can't be made from the server's
  menu, the client's is made as its type makes it (`Loader121.clientMenu`: NeoForge's and Forge's data writer, Fabric's
  `ExtendedScreenHandlerType`), its slots, numbers and carried stack are brought up to the server's before each frame, clicks go
  to the server's, and it is what the client's player has open, so packets find it.
- **A screen is drawn, ticked and given its input through the loader** (`Loader121.drawScreen`, `screenTick`, `screenInput`,
  `screenOpening`, `screenClosing`; `Loader120` the same): NeoForge's and Forge's `ScreenEvent`s, Fabric's `ScreenEvents`,
  `ScreenMouseEvents` and `ScreenKeyboardEvents`, with `Minecraft.screen` the one it is about. Nothing drew beside a machine's
  screen on 1.20.1 before, and nowhere could it be clicked or typed in. `renderWithTooltip` is the entry, so widgets' own
  tooltips show.
- **A mod's own screen over a menu** (JEI's recipes over a machine) is what shows; closed, the machine's comes back
  (`Screens121.back`, `Screens120.back`, `CLIENT_OVER`).
- **Beside Horizon's own inventory** (`Overlay121`, `Overlay120`, `java_mods_120/overlay.rs`): as the 26.3 bridge does it. A container
  screen that draws nothing itself is open while Horizon's inventory is; the first runtime whose mods draw anything has it.
  26.3 mods, when there are any, keep it for themselves. `HORIZON_SCREEN_DUMP=1` logs every input a screen is given.
- **An atlas a mod stitches itself** (`Sprites12x.stitched`, `drawnAt`): each quad drawn from it is traced to its own picture.
- **The one with empty hands** who holds an item for its picture is nobody (`Mirror12x.nobody`): it used to join, and every mod
  heard of a player before there was a world.
- **Inputs go through the game's own mouse and keyboard handlers** (`Inputs121`, `Inputs120`): `MouseHandler.onPress` and `onScroll`,
  `KeyboardHandler.keyPress` and `charTyped`, with `Minecraft.screen` set. EMI, REI and all of Architectury's mods hook in there,
  and both loaders fire their screen events from there. Drags and moves still go through `Loader121.screenInput`. Should the
  handlers fail, it says so once and falls back to that for good.
- **Listeners on the login packets** (`Constructed121.heard`): what mods put into the client's handling of the recipes and the tags is
  called as a player joins, head first, end last (EMI and REI start on it). Names are looked up in each mixin's reference map.
- **Around a call the bridge makes itself** (`Constructed121.around`): what mods put before and after `Screen.renderWithTooltip` in
  the game renderer is called around our own drawing of a screen (Architectury: REI is drawn there).
- **The client's world and connection stay between calls** once a player is in (`Client121.inLevel`), as in the game: EMI and REI read
  their recipes on threads of their own. They go when the last player leaves.
- **Buffers kept on the graphics card** (`VertexBuffers121`): what is put in one is kept, and drawing it records its vertices under the
  matrix given (EMI's list). Render types may set up the light and overlay textures, which are none here.
- **Items drawn straight with the item renderer** in a screen (`ItemRendererMixin`) are recorded as items (REI's lists).
- **What moves items into the inventory's own crafting grid** (JEI's `+`): the grid goes with every input and comes back as slots 100 to
  103 (`with_craft`, `lan_set_craft_grid`). Without it the items were lost.
- **A crash report some mod makes and keeps to itself** is in the log with `HORIZON_SCREEN_DUMP=1`, and `horizon-holders.txt` in the
  runtime's game folder lists the mods' blocks that hold something.
- **Chunk tickets** (`Tickets121`, `Tickets120`): vanilla's region tickets and the loader's own form of them. One that lasts keeps its
  chunks loaded in Horizon until its last owner lets go. Before, NeoForge's failed (no distance manager), and with it the block.
- **A sprite's metadata** (`Sprites121.pixels`): how it stretches (JEI's panels ask on every screen) and the size of one frame.
- **Where a GUI sprite's picture is** (`Sprites121.guiFile`): `gui/sprites/`, or where a mod's `atlases/gui.json` says (single files
  and folders; ComputerCraft's borders).
- **What a joined client's connection has** (`Client121.connection`): the features that are on (without them no creative tab holds an
  item, and JEI's list was empty), scoreboard, brewing, the players, the dimensions.
- **The middle of the client's constructor** (`Constructed121.clientBegins`): injections there that ask for nothing are run once
  the mods' client halves have started, before any model is read (Fusion's model types on Fabric).
- **`LevelRenderer.setSectionDirty`** does nothing where there are no sections (Iron Chests' packet).
- **A teleport's place is absolute** whatever its relative flags say: they are for the client's packet.

Found by looking at a picture of each of the pack's 1,234 kinds of blocks (nothing of it was in the log):

- **Only a model that is a mod's own code is asked of Java** (`NeoLoader121.drawnByCode`). The default of `getModelData` is in NeoForge's
  extension of `BakedModel`, so every block with a block entity counted; those whose block entity is Horizon's (chiseled bookshelves,
  beehives) drew nothing. Multipart and weighted models go by their parts.
- **Packs mods make as they run** (`Made121`, `Made120`: Moonlight's, Puzzles Lib's, ARRP's) go into the working copies of the jars
  before the content is made, assets and data, where the jar has no such file.
  On Fabric mods add such packs to the client's repository and to a new world's (`AddedPacks121`), and fill them as the client's resources
  reload and in `WorldLoader.load`: both are begun once for that. Every Compat makes over 30,000 files this way.
- **A block wearing another's model by code** (`Borrowed121`; Easy Anvils, Easy Magic: stone in their files) is told by comparing what is
  baked with what its file names, and gets the other block's entry in its block state file.
- **What 26.3 renamed or dropped** (`content120::old_block_files`): `block/purpur_pillar`, `block/quartz_pillar`, `block/chain`, the
  beehive's model... are kept beside a mod's own and the mods' models turned to them; what code draws by the old name finds them too.
- **`_head`, `_skull` and `_banner` are vanilla's only by vanilla's names** (`containers.rs`): a mod's head had an empty vanilla skull in
  place of its block entity. One whose type is vanilla's is kept as the mod's (`save::java_mods_own`) and drawn by vanilla's renderer in Java.
- **A block with no block state file that only code draws** gets an empty model, or it was stone (Epic Knights' pavises).
- **Tilted quads of items drawn by code** are elements turned by `x`, `y` and `z` (`content120/code.rs`); they were left out, and an item
  all of them (a piglin) had no picture.
- **An item whose model is code alone, without any file** (`Render121.onlyInCode`; on Fabric 1.20.1 every machine of Modern
  Industrialization, Tech Reborn's cells) is drawn as the others are and gets a model file and an item definition, held as its code says.
  So is one whose file only names a `loader` (ComputerCraft's turtles, Supplementaries' flute), as it looks in a slot (`Loader121.inSlot`).
- **A picture a mod's renderer draws with that isn't packed is said once** ("the picture ... isn't known"). A mod's `model/`, `misc/`, `map/`
  and `effect/` folders are packed now (Botania's avatar, bellows and brewery).
- **Fabric's older name for a block entity's render data** (`AttachedView121`): models cast the world to `RenderAttachedBlockView`
  (Modern Industrialization's pipes and hatches).
- **Items drawn by code have a client's world** as their pictures are made (Easy Villagers' villagers).

Recipe viewers tried beside the survival and creative inventory, a chest and a machine: JEI (NeoForge 1.21.1, Forge 1.20.1), EMI (Fabric
1.21.1 and 1.20.1), all with search, recipe pages and back. REI (Fabric 1.21.1): search bar and buttons, but its list stays empty until its
option `newFastEntryRendering` is off; why its fast way draws nothing isn't known yet.

## Where a block stands (shapes, models, saving)

- **Shapes** that hang on the block entity or the neighbours (AE2's cables): `java_mods_121/shapes.rs` asks every third tick
  for the mods' block entities within 9 blocks of a player; `Mirror121.blockShapes` answers only what changed.
- **Models drawn by code**: `NeoLoader121.drawnByCode` (a model with `getModelData`, or a mod's own whose block entity gives
  the data). The game's own window takes them in the process, joined players over `java_mods_120/drawn_sent.rs`.
- **Saving**: a block entity set by a mod marks its chunk (`set_block_entity_120`); `World::set` with the same block doesn't.
- `horizon-client` and the platform jars go together: `blockShapes` and `loadPlayers` changed their shape on 2026-12-25.

## A real Create factory (2026-12-26)

A player's own 1.21.1 world, thousands of machines loaded: 335 ms a tick at first, 48 to 52 ms on 2026-12-27 with its
230 mod creatures and contraptions in it (vanilla's budget is 50). What it took, and what to keep in mind:

- **Measure first.** `HORIZON_RUNTIME_TIMES=1` prints every ten seconds what each call into the runtimes took and what
  each question they asked back took (`peer.rs`, `times`). `tools`-side scripts are in `target/skyline-test/scratch-keep`
  (`round4.sh`, `prof2.sh`: a JFR profile by command; `tl.py`: own time by span of a `horizon-ctl trace`).
- **What a runtime knows of the world is kept between calls** (`Mirror121.Sections`). Each call asks once what changed
  since ("changed"), by the change counters of Horizon's chunks and block entities.
- **Within a call the last answers are in a flat table** (`SURE_*`), dropped by `unsure()`. Anything new that writes
  `WRITES`, `READS` or `ENTITIES` must call it.
- **What a machine's own tick changed is told late** (`later`, up to 40 ticks) and before a save (`tellWaiting`). So
  `/data get block` may show a machine as it was up to two seconds ago.
- **Two runtimes joined**: calls about positions go only to the runtime whose blocks they are (`Runtime121::split_by`).
- **Machines tick only within the simulation distance**, as vanilla's.
- **Behind, the server draws less often** (`Game::java_draws_every`).
- **`isLoaded` must be true to the world** (`Mirror121.chunkLoaded`). Always "yes" made Create discard a contraption far
  from the player: its glue and blocks weren't there. It is asked by every pipe each tick, so 64 chunks are remembered a call.
- **Creatures look around through cells**: the mods' own by 8 blocks (`Entities121.near`), Horizon's by columns of 32
  (`HorizonEntities121.in`), a question a column a tick. Light is kept half a second, biomes ten.
- **A creature is drawn as often as it is looked at** (`Render121.stands`); between, a length of -1 says "as before"
  (`split_looks`). Behind, those over 32 blocks from every player tick every second time (`Entities121.behind`).
- **Large turning meshes are posed on the GPU** (`SkinJob::MESH`), not with a shader pack on (`packs_read_entities`).

- **A message that says "as before" (-1) passes `Runtime121` too**: `looks_offset` renumbers the second runtime's
  entities, and took -1 for a length: all entities after it, contraptions among them, were drawn no more (2026-12-28).
- **What a block does to the player's place is a move with collisions** (`java121_belt`). Added to the position, it put
  them into the wall beside a belt; the server took them back, and 26.3 answers a click meanwhile with "build.tooHigh".
- **A render type's culling is kept** (`Render121.FRONT_ONLY`): models lay the inside of a thin wall where its outside is.
- **Shader packs see at most as many sprite arrays as the terrain** (`bound_terrain`, `block_sample`): 16 of 2,048.

**The mods' entities of a world Java saved** (contraptions, glue, creatures) lie in its chunks as Horizon found them.
`java121_from_chunks` hands them to the runtime once, and first writes each to `data/skyline/from_java.snbt` in the world.
From then on they are saved with the runtime's.

What the player's own game does in Java, and the bridge therefore has to do itself:

- A block that sets a player's motion without `hurtMarked` (a fan) relies on the client doing the same.
  `HorizonEntities121.players` sends the difference as a push. The players are among the entities a level finds in a box.
- Belts move the player on the client, twenty times a second: when the server is late, one step stands for several.
- A texture that slides with Create's clock is found by drawing the block at several times (`Render121.scrolling`) and
  slid every frame by the game (`"s"` of a mesh, `block_renders.rs`), as turning parts are (`"r"`).

The mods' settings are the game folder's `config` (`shared_config.rs`): at a start the player's files go to the runtime,
what the mods' screens changed there comes back, and of a file changed on both sides the player's stands. `fml.toml` and
`flywheel-client.toml` stay each side's own.

**Tests of `horizon-client-render --lib` that fail on the last commit too** (dd6fd2b8f7, checked 2026-12-26, on this
machine): five of `cache_behavior_tests`, two of `frame_gen::hdr_tests`, three of `native_post::kept::trace_tests`,
`every_horizon_id_in_en_us_is_one_the_code_names`, `the_emote_key_moves_from_options_txt_to_the_extras_file`,
`a_forced_chunks_ring_is_ranked_around_it`, `prepared_vanilla_edition`. `tests/neoforge121.rs` needs `HORIZON_NEO_MODS`
(a folder with Create in it), or its first test fails.

## Villager trades and the mods' own professions (2027-01-01, 1.20.1 too)

- **The facts' `trades`** (`Content121.trades`): each listing of `VillagerTrades`' tables asked for its offer once, after the loader's
  own event for them (`Loader12x.collectTrades`: Forge and NeoForge tell `VillagerTradesEvent` only as a server starts). By what is
  traded, not by the listing's class: mods use vanilla's classes. Left out: offers with data on their items, and those that ask for a
  villager or a level (maps). A random listing keeps the offer it gave.
- **`professions`** (Immersive Engineering's engineer, Tech Reborn's metallurgist): job blocks, work sound, a trade set a level
  (`content120::professions`, `professions.json` in the content). `java_professions.rs` hands them to Horizon's own declarations; one the
  game could not take is left out there, as Horizon refuses the whole world for a bad one. Not carried: the items they ask for.
  Names: Horizon looks for `entity.minecraft.villager.<mod>:<name>`, added to the mods' language files.
- **The world's tables lacked every content mod's trades**: a server thread's pack holds the game's own data only. `Trades::adopt_missing`,
  as for recipes, items and tags.
- Test: `scratch-keep/trades.py`.
