# Unmodified Fabric 1.21.1 mods on Horizon 26.3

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

Overall: about 91% (2026-11-29). Each milestone's share is a rough count of its items done.

| | What | Done |
|---|---|---|
| M1 | Fabric 1.21.1 boots hidden in its own JVM and reports | 100% |
| M2 | The world mirror: reads, writes, block entities, players, ticks, menus, items, commands, real mods | 100% |
| M3 | Horizon's game hooked to it: content, clicks, random and scheduled ticks, break hooks, commands, items, payloads | 95% |
| M4 | Mods' blocks and items look right: models, block entity renderers, tints | 94% |
| M5 | Entities and mobs, fluids, worldgen, recipes and loot | 95% |
| M6 | Screens: a menu's slots and a mod's screen shown and synced | 99% |
| M7 | NeoForge 1.21.1 as another child | 97% (runs beside Fabric; its loader's systems and Horizon's gameplay as its events; a real pack untested; Traveler's Backpack on hold) |
| M8 | A real pack played end to end; performance; the bugs that shows | 0% |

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
- [ ] not yet: a real NeoForge pack played end to end (Anthony's machine)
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
  - a backpack opened **from the hand**: what is put in or taken out doesn't reach Horizon (taken items come back on reopening: duplicates; put items are lost). Tried: keeping a like stack's object per slot, then pinning the screen's own stack (`HELD_OPEN`) to its slot in `takeInventory`; neither helped in the game. Next: test it in `tests/neoforge121.rs` (open from the hand, shift-click a stack in and out, close, read `slots`), and check whether the backpack's wrapper writes its contents to the stack at all before the screen closes (it may keep them in its own handler until `removed()`), and whether Horizon re-sends the hand from the stale copy between inputs (`screens.rs`, `send_inventory` after `useItem`)
  - carried items still show as paper in its screen while inside (the frame's stacks are the runtime's)
  - an empty backpack used in the air doesn't open (no log of it reached yet)

### M8 (0%) a real pack, performance, Java 25
- [x] the child runs on Java 25 (tested: the real-mods world test passes with `HORIZON_121_JAVA` set to a JDK 25 runtime from PyPI's `jdk4py`; the JDK choice prefers 25, accepts 21+)
- [ ] a real pack end to end and a game test: need Anthony's machine (GPU)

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
level's chunk source holds only its saved-data storage (`SavedData`, in a folder of the run's for
now), so mods' world state works; a hollow `ChunkMap` (with a hollow `WorldGenContext`) is there too. One `SERVER_STARTED` listener of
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
runtime gets Horizon's block states (`States121`). Needs `fetch121.py`'s folder and `build121.sh`'s
platform jar. A right-click on a 1.21.1 mod's block or with its item runs the mods' own `useItemOn` on Horizon's world (`java121_use_block`, after the 1.20.1 hook; the feature turns `java-mods-120` on for the shared world glue); what it set, dropped and did to the held stack lands. Their block entities and Fabric's server tick events run each game tick (`tick_java121`). Not yet: menus shown, payloads to the client half. (The client is type-checked with the feature on by `tools/java_bridge/check_client121.sh`, which stubs the audio and HID system libraries a build container lacks; a real build and a run still need a machine that has them.)
