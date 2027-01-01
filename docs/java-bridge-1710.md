# Forge 1.7.10 mods in Horizon (LOTR Legacy, Electrical Age): foundation and plan

Started 2026-12-10. Targets, as the user asked:

- **Simply Lord of the Rings** (CurseForge modpack): built on *The Lord of the Rings Mod: Legacy*
  (Mevans/ChildWalrus, 1.7.10 Forge, last update 36.15) plus a few vanilla-friendly tweak mods.
  Middle-earth is a world type, or a portal from a gold ring dropped in fire.
- **Electrical Age (ELN)**, `curseforge.com/minecraft/mc-mods/electrical-age-eln`: the maintained
  fork (age-series / jrddunbr's edition), 1.7.10 Forge 10.13.4.1614, LGPL-3.0.

**Status (2026-12-26):** both mods are played in the game: LOTR's blocks, 420 mobs, screens, quests and
Middle-earth, Electrical Age's machines and cables. The current state is [roadmap-1710.md](roadmap-1710.md);
this page is the design and how it grew, phase by phase. Read [java-bridge.md](java-bridge.md) first:
1.7.10 reuses its shape (a mirror of Horizon's
world on the Java side; Horizon stays the game).

## The answer in short

- **Runtime: Forge 10.13.4.1614 + lwjgl3ify + UniMixins, in its own child JVM.** 1.7.10 wants Java 8
  and LWJGL 2. lwjgl3ify (GTNewHorizons) runs it on modern Java with LWJGL 3: RetroFuturaBootstrap
  replaces launchwrapper, a forgePatches jar fixes FML for Java 9+, and it bumped its supported
  Java to 25 (the bridge's own). It needs UniMixins (the GTNHMixins module); Hodgepodge carries
  Java 17+ fixes for closed-source 1.7.10 mods. Many packs (GTNH, Stars of Stone) already run this way.
- **A child process, as NeoForge 1.21.1 runs** (`horizon-jvm-remote/src/neoforge121.rs`), not
  inside the 26.3 JVM: a second `net.minecraft`, LWJGL and log4j can't share one JVM, and the
  child's protocol (`peer.rs`, `wire.rs`) and its mirror calls already exist. New:
  `Runtime1710` over the same `Peer`, and a platform mod `horizon1710` (a FML `@Mod`).
- **Pre-flattening, like 1.12, but older**: blocks are numeric ids with 4-bit metadata, items are
  ids with damage, NBT has no data version; FML keeps the world's id map in `level.dat`
  (`FML.ItemData`). Horizon's vanilla flattening tables (`horizon-world/src/datafix/`) cover the
  vanilla half; mod blocks get Horizon content ids from the mod's own registry names
  (`modid:name` + meta → a 26.3 state with a `meta` property).
- **Rendering is the hard part**: 1.7.10 mods draw everything with raw GL through `Tessellator`,
  `RenderBlocks`, `ISimpleBlockRenderingHandler`, `IItemRenderer` and TESRs; there are no JSON
  block models. Plan: a hidden real GL context in the child, block and item
  shapes recorded from the Tessellator as quads (the shape is fixed per block+meta for most
  blocks), and dynamic renderers recorded per frame like the 1.21.1 block entity renderers.

## What the two targets need (measured)

`scan1710.py` on `mods-java-1.7.10/` (LOTR Legacy + Electrical Age, 2026-12-10: 2 jars, 5939
classes; reads class files, runs nothing):

```sh
python3 -I tools/java_bridge/scan1710.py mods-java-1.7.10
```

| Need | LOTR Legacy | Electrical Age |
|---|---:|---:|
| Block classes / item classes (items are mostly plain `Item` instances, so fewer classes) | 294 / 60 | 15 / 2 |
| Tile entities / TESRs | 35 / 23 | 12 / 2 |
| Container GUIs (their own `GuiContainer`s) | 48 | 42 |
| Mobs / entity renderers / entity models | 449 / 29 / most of 53 | 1 / 0 |
| `IItemRenderer`s (items drawn by code) | 9 | **127** |
| Biomes / world features / structures / dimensions | **167 / 551 / 2 / 3** (Middle-earth, its chunk generator and biome source, its world type) | 0 / 0 / 0 / 0 (one ore `IWorldGenerator`) |
| Network messages (`IMessage`) | 148 | 7 |
| GL11 calls / Tessellator / RenderBlocks | 204 / 51 / 15 | 152 / 1 / 0 |
| `.obj`/`.b3d` model files | 0 | 150 |
| Own threads | 7 | 7 (the circuit simulator) |
| Coremod | 1 (its manifest names a loading plugin; 2 class transformers) | 0 |
| Energy APIs | none | RF 1, IC2 EU 1 |
| Forge/FML event handlers | 111 handlers of 80 event types between them: ticks (server, client, render, player), world load/save/unload, block break/place, `PlayerInteractEvent`, GUI open/draw, overlay text, key input, sounds, `EntityConstructing` |  |

What this says:

- **LOTR is a world mod first**: 449 mob classes and 167 biomes with 551 world features. Its
  coremod must run under RetroFuturaBootstrap (phase 1 learns that first). Middle-earth (phase 7)
  is most of its work.
- **ELN is a rendering mod first**: 127 items and most of its blocks draw through code with raw
  GL and 150 `.obj` models. So for ELN, phase 4 (recording renderers) matters more than content.
- Both are GUI-heavy (90 container screens): the hidden GL context with frames read back (phase 5)
  serves both.
- Few event types compared with 1.12 packs (80 vs 362): firing them where Horizon fires
  Fabric/NeoForge ones is small.

## Phase 1 status: Forge 1.7.10 boots on Java 21 (2026-12-10)

`fetch1710.py --no-assets` then `run1710.sh` (a normal window; Xvfb + Mesa llvmpipe in the cloud
check): Forge 10.13.4.1614 under lwjgl3ify 3.0.35 (RetroFuturaBootstrap's
`MainStartOnFirstThread`, LWJGL 3.4.2, UniMixins 0.1.23) on OpenJDK 21.

- **LOTR Legacy 36.15 reaches the main menu**: its coremod (`LOTRLoadingPlugin`) and LOTR-UCP's
  patch vanilla classes under RFB without trouble; FML loads 14 mods.
- **Electrical Age 1.24.8 needs the RF API** (`cofh.api.energy.IEnergyHandler`, used
  unconditionally in its pre-init): a pack gets it from CoFHCore/CoFHLib 1.7.10. Without it the
  game stops in pre-init. Add CoFHCore (or CoFHLib) to `mods-java-1.7.10/`.
- Traps found: lwjgl3ify's MultiMC components must be applied in their `order` (its
  `MainStartOnFirstThread`, Forge's guava 17 over vanilla's 15); its component list is complete, so
  Forge's own `version.json` and Mojang's library list aren't read.

**Booted from Rust, hidden (2026-12-11).** `horizon-jvm-remote/src/forge1710.rs` starts the game
in a child JVM from `launch.json`, with `build1710.sh`'s `platform1710.jar` on the class path as a
coremod loaded by name (`-Dfml.coreMods.load=dev.horizonlab.platform1710.Horizon1710Plugin`).
The coremod runs before the window exists: it makes lwjgl3ify's SDL window hidden (its
pre-create event, `SDL.window.create.hidden`) and starts the conversation (`Child.serveInGame`).
`start` waits until FML has made its own `Loader` (asking for it earlier breaks FML: no game
version yet) and reached AVAILABLE, then reports mods, blocks and items (FML's registries:
numeric id and `modid:name`), biomes and entities, all by reflection (FML's jar is obfuscated;
names at run time are MCP classes with SRG members).

`tests/forge1710.rs` with LOTR, Electrical Age and CoFHCore: boots in 34 s (Java 21, Mesa),
17 mods, 875 blocks (693 LOTR's), 1859 items, 513 entities. Biomes: 61, vanilla's array only;
LOTR keeps Middle-earth's in its own list (phase 7).

## Phase 2 status: blocks, items and recipes as content mods (2026-12-11)

`platform1710`'s `Content1710` (a `content` call) lists, once the mods are loaded, every block with its
six face icons per distinct metadata value (names, hardness, resistance, light, `full`/render type)
and every item with its icons, sizes and names, plus all crafting (shaped, shapeless, the ore
versions) and smelting recipes. `horizon-jvm-remote`'s `content1710::build` turns that and the jars
(textures, `.lang`) into one content mod folder per namespace: block model (`cube_all`/`cube`),
blockstate, item model, block declaration (`minecraft:stone` template), self-drop loot, item
declaration, recipes in 26.3's shape, `en_us.json`. Measured with LOTR + Electrical Age: 580
blocks, 896 items, 271 recipes written (the rest of the 1894 name vanilla items not in the small
rename table, or ore-dictionary groups).

Left for later: the 567 blocks that are not full cubes (phase 4), vanilla icon renames (26.3 renamed
many textures), ore dictionary as tags, metadata items beyond the listed variants, loading these
folders into the game (phase 3, with the world mirror). Not yet checked by the game's own content
checker: building `cargo-horizon-mod` is slow, so it waits for the one build after phase 3.

## Phases (each a worker round with a regress test, as before)

0. **Foundation (this round).** This plan; `tools/java_bridge/fetch1710.py` (Mojang 1.7.10,
   Forge 10.13.4.1614 universal and its libraries, lwjgl3ify's component list and
   forgePatches jar, UniMixins; writes `launch.json`); `tools/java_bridge/scan1710.py` (scan_forge's
   reader with 1.7.10's names: `cpw.mods.fml`, `BiomeGenBase`, `ISimpleBlockRenderingHandler`,
   `IItemRenderer`, RF/IC2 energy, no capabilities).
1. **Boot hidden.** `build1710.sh` (the platform mod against an SRG-named compile jar dumped
   once), `horizon-jvm-remote/src/forge1710.rs` starting the child with
   `launch.json`, a hidden window (lwjgl3ify's GLFW, as `NeoWindowHiddenMixin` does for
   NeoForge), the platform mod connecting back and reporting mods, blocks, items, biomes,
   entities. Regress: a fixture mod with one block with metadata and one item.
2. **Content carry-over.** `content1710`: blocks (id + meta → Horizon states with a `meta`
   property), items (+ damage), recipes (shaped/shapeless/smelting, the ore dictionary), loot,
   language files (`.lang`), textures (1.7.10 has per-block icons `IIcon`, registered through
   `registerBlockIcons`: record which icon each side of each meta uses).
3. **The mirror.** The same calls as the 1.20.1/1.21.1 mirrors (place, break, use, tick block
   entities, random ticks, neighbour updates, redstone), on a 1.7.10 `World` facade over
   Horizon's level (block ids and meta translated both ways).
4. **Shapes and renderers.** Block shapes from the Tessellator (`renderBlockByRenderType` into a
   recording Tessellator), item icons, TESRs and entity renderers recorded per frame.
5. **Screens.** `GuiContainer`/`GuiScreen` drawn in the hidden GL context and read back, input
   sent back (the 1.21.1 screens' channel carries the frames).
6. **Electrical Age playable.** Node blocks, its simulator thread ticking against the mirror,
   wires drawn, its GUIs. The milestone: a battery, a wire and a lamp that lights.
7. **Middle-earth.** The world type and the dimension: its chunk generator run in the child for
   Horizon's chunks (as 1.20.1/1.21.1 features are), its biomes, then NPCs, factions and the map.
   The biggest phase by far.

## Risks found so far

- **Closed-source mod quirks on modern Java**: LOTR Legacy is closed source; Hodgepodge's fixes
  exist for some such mods, not necessarily this one. Phase 1 boots it first, before any mirror
  work, to learn this early.
- **Two GL stacks**: Horizon draws with wgpu; the child needs a real GL context of its own (the
  1.21.1 children already run a hidden client, so this is known ground).
- **Middle-earth is a whole world generator**, with a map image deciding biomes: phase 7 is a
  milestone of its own, not a detail.

## Sources

- The Lord of the Rings Mod: Legacy, CurseForge project 423748 (1.7.10, update 36.15).
- Simply Lord of the Rings [LOTR], CurseForge modpack.
- Electrical Age (ELN), age-series/ElectricalAge on GitHub, Modrinth "electrical-age-jrddunbr-edition".
- lwjgl3ify (GTNewHorizons/lwjgl3ify, Modrinth 2.1.15 "bump major java versions to j25"),
  RetroFuturaBootstrap (GTNewHorizons/RetroFuturaBootstrap).

## Phase 5 (runtime side): containers

- The player that clicks is a real `EntityPlayerMP` with a connection that goes nowhere (Netty `EmbeddedChannel` plus FML's `NetworkDispatcher`), so `onBlockActivated` -> `openGui` opens a real Container.
- Runtime calls: `container` (class, window, slots as `[x,y,stack|null]`, cursor), `click`, `give`, `closeContainer`.
- Checked in the cloud test: LOTR alloy forge opens `LOTRContainerAlloyForge` with its slots.
- Client side (written, not yet compiled): `java_mods_1710.rs` turns the container JSON into frames for the game's mod-screen renderer (panel, slots, items, cursor stack); clicks go to `click` (shift = quick move); the player's inventory goes into the runtime player on open (`setSlot`) and comes back on close (`inventory`). Items are mapped through `mapping.json`'s `items` (`name|meta` to Horizon id; FORMAT 3).
- Still open: the mods' own backgrounds and labels (the panel is plain), progress bars and other widgets, vanilla items whose 1.7.10 names differ from 26.3's.

## Phase 6 (runtime side): Electrical Age

- `subItems` call lists an item's creative-tab variants (`Item.getSubItems`): `meta:name;...`. ELN items are placed by these metas (Low Voltage Cable 2052, Lamp Socket 4096, ...).
- Checked: a Low Voltage Cable placed on a stone block becomes `Eln:Eln.SixNode|4` with its `SixNodeEntity` tile (needs a solid support block).
- Still open: how a SixNode is drawn (it uses a tile renderer), wiring a battery, cable and lamp, and the simulator's output.
- Checked: a Voltage Source (192) and two Low Voltage Cables placed in a row, 200 server ticks, no errors. What the simulation computes is not read out yet.


## Roadmap: what common mods need for full support (not edge cases)

Done in the runtime (cloud-tested): blocks with metadata, items, recipes, placing and breaking with drops, right click (`onBlockActivated`), containers with slot clicks, tile entities existing and ticking, the integrated server running the mods' tick/server events.

To do, in order of how many mods hit them:
1. Block shapes: done for the collision boxes (FORMAT 5): every block that is not a full cube gets its `func_149743_a` boxes (stairs 2, fences a post, slabs...), drawn as box elements and used as its shape. Still open: connections (fences/panes joining neighbours, stair corners), doors/beds' two halves, rotation by metadata (blockstate variants), non-box render types (torches, rails, liquids).
2. Items used in hand: durability (`minecraft:max_damage`) and food (`minecraft:food` + `consumable`) carry over now (FORMAT 4); `onItemRightClick` runs now (runtime `rightClick`, cloud-tested on pouches/crossbows; client `java1710_use_item` hooked in `interaction.rs`, uncompiled; it replaces the held stack and opens a screen it opened). Still open: tool mining speed/harvest levels, armour stats, `onItemUse` on blocks from Horizon's side.
3. Tile entities: block items with variants no block metadata stands for (ELN's 224 cables/sockets/machines) are items of their own now (FORMAT 7); blocks drawn by a tile renderer get an iron-block stand-in (FORMAT 8); a mod item used on a block is placed by the runtime (`java1710_use_block`, uncompiled; the clicked block stands in as stone for support). Still open: real tile renderers (cable shapes), tile data sync, block entity GUIs from Horizon's side beyond containers.
4. World generation: runtime `generate(cx,cz)` runs `GameRegistry.generateWorld` (the world type flipped to default meanwhile, as generators like ELN's skip flat worlds; a stone base is laid first) and returns the mods' blocks it made (cloud-tested: ELN ores, ~150-200 per chunk). Client side (uncompiled): `java1710_generate` runs it for the nearest loaded chunk not done yet (kept in `<world>/horizon_1710_generated.txt`) and puts the blocks where Horizon has solid ground. Still open: structures/trees that need Horizon's real terrain, LOTR's own Middle-earth generation (a dimension).
5. Entities and mobs (spawning, AI, drops), then NPCs.
6. Dimensions/world types (LOTR's Middle-earth), then biomes.
7. Config GUI, key bindings, sounds, particles.

## Phase 7 (runtime side): Middle-earth chunks

- Runtime `chunk(dim, cx, cz)`: the dimension's provider generates the chunk (LOTR's Middle-earth is dimension 100) and its blocks come back as `palette#columns` (palette `name|meta;...`; a column is `index:run,...` from y 0, x outer, z inner, columns joined by `|`).
- Cloud-tested: dimension 0 (flat) 4 block kinds, ~0.9 s for the first chunk; dimension 100 (Middle-earth) 6 kinds at chunk 10,10, ~0.3 s. About 8 KB per chunk as text.
- Dimensions: runtime `dimensions` lists what the mods register (LOTR: 100 MiddleEarth, 101 Utumno); `mapping.json` keeps them (FORMAT 6). Client side (uncompiled): each becomes a level `forge1710:<name>` (`native_dimensions.rs`, 0..255 high) with a `ModChunkGenerator` (`native_chunk_generator.rs`, `Dimension1710` in `java_mods_1710.rs`) that asks the runtime for the chunk and writes its blocks: the mods' blocks through `mapping.reverse`, vanilla 1.7.10 terrain blocks through `vanilla_block`. Reach it with `/execute in forge1710:middle_earth run tp @s 0 120 0`.
- Known risks: the tables are installed once at startup, so the dimensions exist only when the 1.7.10 content was made or read before that point; every chunk takes the runtime's lock (about 0.3 s each, one at a time); biomes are one fixed biome, no LOTR structures/NPCs/biome colours yet; the 1.7.10 world's spawn and sky are not read.

## Phase 8: mobs (runtime side tested, client side not compiled)

- Runtime calls: `entities` (`id,name,x,y,z,yaw,pitch,health,width,height;` of the living non-player entities of the world), `spawn(name,x,y,z)` (FML entity name, `lotr.Hobbit`; "" if unknown), `attack(id)` (the player hits it; health after). The forge1710 test spawns Pig, Zombie and `lotr.Hobbit`, ticks, reads them and hits one.
- Client (`java1710_mobs`, every 2 ticks): each runtime mob has a Horizon mob with no AI, no gravity, silent and health 1000 as its stand-in (villager for narrow humanoids, cow for wide, chicken for small, else pig). It follows position and facing; a health drop is forwarded as `attack` and the stand-in is removed when the runtime mob is dead or gone.
- Mobs come from spawn eggs and from natural spawning (phase 32).
- Open: the mods' own models and textures (the stand-ins look like vanilla mobs), mob AI is the mods' (runs in the runtime only where the blocks are mirrored, 8 blocks around the player), drops, damage from the held weapon, mobs in mod dimensions.

## Phase 9: weapons, tools and armour (FORMAT 9, tested in the cloud)

- `Content1710.gear` reads each item's class (sword, pickaxe, axe, shovel, hoe, armour slot), its attack damage (`generic.attackDamage` attribute modifier), ItemTool's efficiency and tier, and ItemArmor's points. 526 items of LOTR/ELN/CoFH have it.
- `content1710.rs` gives such an item the iron item of its class as template (`minecraft:iron_sword` ...) and patches `minecraft:attribute_modifiers`, and for pickaxes, axes and shovels `minecraft:tool` (speed, `#minecraft:mineable/<tool>`, `#minecraft:incorrect_for_<tier>_tool`).
- Armour wears as the template's iron armour (no equipment asset of its own yet; the 1.7.10 armour textures are not converted). Hoes keep the template's rules.

## Content check in the cloud (tests/content1710_check.rs)

Horizon's own content check (`horizon_mod_package::Content::read`) now runs over the content made from the 1.7.10 mods, in seconds, without the game: run `forge1710` once with `HORIZON_1710_CONTENT=/tmp/content1710.json`, then
`HORIZON_1710_CONTENT_FILE=/tmp/content1710.json HORIZON_1710_MODS=<jars> HORIZON_1710_VALIDATE=/tmp/cm cargo test -p horizon-jvm-remote --test content1710_check -- --nocapture`.
It found two real errors the first build would have hit (`occludes` and `resistance` belong in `properties`, as `occludes` and `explosion_resistance`; `max_stack_size` is a top-level item key). LOTR and ELN pass now (FORMAT 10).

## Phase 10: tile entity data saved with the world (runtime side tested, client side not compiled)

- Runtime `tileData(x,y,z)`, `setTileData(x,y,z,hex)` and `tiles()` (every loaded tile entity as `x,y,z=hex;`): the tile's own NBT (`writeToNBT`, gzip, hex). The forge1710 test saves LOTR's alloy forge tile, replaces the block, gives the data back and finds it in `tiles()`.
- Client: every 5 s `java1710_tiles` reads `tiles()` and writes `<world>/horizon_1710_tiles.txt` when something changed; when a mod block is put in the runtime (`java1710_put`) its saved data is given back; a block that is gone from Horizon's world (or broken by the runtime) loses its entry. So chest contents and machine state survive a restart and the 8-block mirror area moving away.
- Open: items dropped when a block with contents is broken, mod entities' data, the circuits of ELN across chunks being unloaded.

## Phase 11: sub-items, spawn eggs, vanilla names (FORMAT 11, tested in the cloud, content check passes)

- Items with sub-items beyond metadata 15 (Electrical Age's `sharedItem`, its 149 components) are listed through `getSubItems`: items 1460 to 4643, recipes 839 to 1246 (ELN's recipes name those sub-items).
- Spawn eggs and structure spawners have no icon of their own: they are items (two tinted layers `spawn_egg` / `spawn_egg_overlay` with the item's colours) named "Spawn <entity>" (LOTR numbers its own creatures: `LOTREntities.getStringFromID`). A spawn egg used on a block spawns the mob in the runtime (`useItem`), and phase 8's stand-in follows it. The forge1710 test spawns a Hobbit with egg 2.
- Recipes name vanilla items by 26.3's names for colours (wool, glass, panes, terracotta, carpet, dye), wood kinds, stone kinds, flowers, fish (`flattened`).

## Phase 12: sounds, drops, mining tags (FORMAT 13, tested in the cloud, content check passes)

- A block's step sound name (`stone`, `wood`, `gravel`...) picks the vanilla block whose sounds it uses (`properties.sounds`).
- A block's drop is what 1.7.10 says (`getItemDropped`, `damageDropped`, `quantityDropped`): an item of the mod's, a vanilla item (with `flattened` names), or nothing (188 blocks, glass and the like); the loot table is written once the items are known.
- Mining: Forge's harvest tool of the block, else a guess from its sound (stone/metal/glass pickaxe, wood axe, gravel/sand/grass/snow shovel), gives `data/minecraft/tags/block/mineable/<tool>.json` in each mod, which the converted tools' `minecraft:tool` rules and vanilla's tools read. Not done: harvest levels of blocks, silk touch and fortune drops.

## Phase 13: right click on the mods' mobs (runtime side tested, client side not compiled)

- Runtime `interact(id)`: the runtime's player right-clicks the entity (`EntityPlayer.interactWith`), so LOTR's traders and pets answer through the mods' own code. A container the click opens (a trade or a chest) is shown by the container screen like a block's.
- Client `java1710_interact` (hooked in `guest_interact` before the vanilla interaction) maps the clicked Horizon stand-in mob to its runtime id. Open: LOTR's NPC dialogue and map screens are client GUIs without a container; they need the GUI-class renderer (phase "client screens").

## Phase 14: the mods' blocks placed by their own code (runtime side tested, client side not compiled)

- `useItem` takes the click's place on the face and the player's yaw and pitch (12 arguments; the 7-argument form stays): the runtime's player looks that way, so `onBlockPlaced`/`getMetadata` give stairs, logs, slabs, doors and beds their real metadata. The forge1710 test places LOTR's pine stairs at four yaws and gets four different metadata.
- Client: `java1710_use_block` now sends every item of the mods' (blocks too) through the runtime, with Horizon's own yaw, pitch and the click's fractional point; the placed block arrives through the tick's change list. A refusal (`false`) falls back to Horizon's native placement. Creative mode keeps the stack.
- Open: the placed block shows one tick late, and the runtime does not know Horizon's vanilla blocks around it (only the clicked block, as stone).

## Phase 15: textures (FORMAT 14, content check passes)

- An item's icon is also looked up on the blocks sheet (block items: 200 ELN items now have theirs), a connected texture's base also as `<name>_base` (`gateRhun_511`), and resource paths are cleaned to lowercase `a-z 0-9 _ - . /` (ELN had `longsuspendedlampsocket(noswing)`).
- 2042 icons are left (LOTR's mugs: liquid and vessel are put together while the game runs); those items show the stick.

## Phase 16: worn armour (FORMAT 15, content check passes)

- `gear.worn` is Forge's `getArmorTexture` (else the material's `textures/models/armor/<name>_<1|2>.png`). Each armour material gets `assets/<ns>/equipment/<domain>_<name>.json` with the two layers (`_1` the body, `_2` the leggings) copied to `textures/entity/equipment/humanoid/` and `humanoid_leggings/`, and `minecraft:equippable` names it: 58 LOTR and 2 ELN materials. Armour whose layers are not found wears the template's iron.

## Phase 17: populated mod dimensions (tested in the cloud)

- `chunk` also loads the three chunks to the south-east, so the dimension's provider populates the chunk (trees, ores, flowers, stalactites, and whatever the mods place in `populate`): LOTR's Middle-earth chunk went from 6 to 19 block kinds. Structures that spill over a chunk edge are cut at it (the chunk is read alone).

## Phase 18: creative tabs (FORMAT 16, content check passes)

- Each block and item reports its 1.7.10 creative tab label (`getCreativeTab`, `getTabLabel`); each mod gets `data/<ns>/horizon/creative_tab/<label>.json` with its items in order (LOTR: 12 tabs, ELN: its own), titled `<NS> <label>`. Items also join the search tab by name.

## Phase 19: ground for the mods' mobs (client side, not compiled)

- The runtime knows only the mods' blocks, so its mobs would fall through the world. Each tick pass, `java1710_ground` mirrors Horizon's solid blocks (a name filter drops grass, flowers, water, snow layers...) in a 5x5 column around every runtime mob as stone in the runtime, and puts air back where they stop being solid (`GROUND` holds the positions).
- Careful in the code: `tick_java1710` holds the `LINK` lock, so the mob functions take the `&Link` and never lock it.

## Phase 20: fences, panes and walls join

Render types 11, 18 and 32 become Horizon's connecting block (`minecraft:chorus_plant` with `connects_to`
`#<ns>:<kind>_joins`): a post model and an arm model per side (`<path>_post`, `<path>_side`, multipart blockstate),
an inventory model with both arms for the item. The client links every state of such a block to the one 1.7.10
block and metadata (`Link::make`). `FORMAT` is 17. Content check passes for LOTR and ELN. Not yet: joining solid
neighbours (only blocks of the same kind), ELN cables' own joins (they are tile-rendered).

## Phase 21: harvest levels

`Content1710.java` reports Forge's `getHarvestLevel(0)` as `level`; blocks of level 1 to 3 go in
`data/minecraft/tags/block/needs_{stone,iron,diamond}_tool.json`, so a wooden pick no longer drops a diamond ore.
`FORMAT` is 18. Not yet: silk touch and fortune drops, per-metadata levels.

## Phase 22: silk touch and structures at chunk edges

Blocks whose drop is not themselves give themselves to a silk touch tool (loot `alternatives` with a
`match_tool` silk_touch condition; `FORMAT` 19). `World1710.chunk` loads the whole 3x3 ring, so populations
from the north and west that spill into a chunk are in it (Middle-earth chunk: 19 to 41 block kinds).
Not yet: fortune bonus drops.

## Phase 23: loot tables in 26.3's shape, fortune

The loot tables were written in 1.21's keys (`functions`, `conditions`, `condition`/`function` names), which
26.3 does not read: pools and entries now have one `condition` and a `modifier` list, each `type`-keyed
(`port-pack/carry.rs::upgrade_loot` is the reference). Ores that drop another item get `apply_bonus` fortune
(`ore_drops`). `FORMAT` 20.

## Phase 24: drink icons

An icon given as a resource path (`textures/items/<name>`) is read under the sheet; a drink in its vessel
(`mugAle_goblet`) is made from `drink_<vessel>.png` (the liquid's place is magenta) and `<drink>_liquid.png`
(`png` crate). Missing icons: 2042 to 5. `FORMAT` 21.

## Phase 25: nearer stand-ins for the mods' mobs

`stand_in` picks the Horizon mob by name (wargs are wolves, horses horses, orcs and trolls zombies, spiders,
bears, camels, rabbits, birds), else by size as before. Their own models, biomes (the engine's chunk interface
has no biome call) and the client-side GUIs of LOTR (NPC dialogue, map) need engine work and are not done.

## Phase 26: Electrical Age cables join

`Eln:Eln.SixNode` (the cable, tile-rendered) becomes a joining cable block (`cable_joins` tag, six arms), so
cables look joined to each other instead of lone iron blocks. It does not read the real connections from the
tile (an approximation). `FORMAT` 22.

## Compiled

`cargo check -p horizon-client --features java-mods-dev,java-mods-120,java-mods-121,java-mods-1710` passes (the
workspace's sources in the cloud; the only errors were two non-const statics in `java_mods_1710.rs`, fixed with
`LazyLock`). Nothing of it has run in the game yet.

## Phase 27: fences, panes and walls join solid blocks

Their `*_joins` tag also lists the mod's full cubes and vanilla's planks, logs, stone, dirt and sand. `FORMAT` 23.

## Phase 28: biomes of the mods' dimensions

`World1710.biomes(dim, qx, qz)` gives the runtime's biome (name, temperature, rainfall) of a chunk's 4x4 quart cell.
The level stem's `biome_source` is a registered source under the level's own id (`java_mods_1710::biome_sources`,
installed by `native_biome_source`): one runtime call per chunk cell (kept), the 1.7.10 biome mapped to one of
16 vanilla biomes by name (Shire, Mirkwood, Forodwaith...), else by climate. Not the mods' own biome colours.

## Phase 29: what the mods say to the player

The runtime player's connection (an `EmbeddedChannel`) is read: `World1710.chat()` returns the `S02PacketChat` lines
since the last call (colour codes dropped), `say` sends one (test). The client asks every 5 ticks and puts the
lines in the game's chat: Electrical Age's probe readings, LOTR NPC speech lines sent as chat. Tested in the cloud
(`say` then `chat`); the client part type-checks.

## Phase 30: drops of the mods' mobs

`World1710.drops()` takes the items lying in the runtime's world (`name,meta,count,x,y,z`) and kills them there. The
client asks every 10 ticks and drops the ones within 48 blocks of the player in Horizon's world; far ones are let go
(structure generation leaves some). Cloud-tested (a killed pig's items arrive); the client part type-checks.

## Startup order fix

The levels the mods register (`installed_dimensions`, `native_biome_source::install`) are asked for in `game.rs` before the
content root is made, so `dimensions()` found no mapping and Middle-earth would not have existed. `content()` is now
made once (`OnceLock`) and `dimensions()` calls it first.

## Phase 31: the mods' own mob models

`World1710.model(id)` walks the renderer's `ModelBase` (the `ModelRenderer` tree: rotation points, angles, boxes, quads)
into a static mesh in the default pose, in render space, with the renderer's texture; `texture(domain, path)` reads it
from the mods' jars as RGBA. The client (`java1710_model`, `java1710_mob_geometry`) makes the stand-in mob invisible and
draws the mesh where it is, turned by 180 - yaw, through the same vertex pass as the 1.20.1 meshes. Both faces are drawn.
Not done: animation (legs, head), armour/overlay layers, the renderer's scale callback, one texture per kind (NPC variants).
Renderers without a model, or textures not in the jars, keep the stand-in.

## Phase 32: natural spawning

Every 5 s, in the dimensions the mods add, `java1710_spawn` picks a spot 20–40 blocks from the player on the surface,
asks `World1710.spawnable` (the biome's creature and monster lists, with weights) and spawns animals by day and
monsters in the dark through `spawn`, up to 12 mods' mobs at a time. Mobs more than 96 blocks away are removed
(`despawn`). The biome lists are the runtime's, so they follow the mods' biomes.

## Phase 33: mob walking frames, torches

`World1710.model` now returns 9 frames per mob: at rest, then 8 of a walk's stride (the model's own
`setRotationAngles` at a limb swing), and the client plays the stride while the mob moves. Torches (render type 2)
are their own post model instead of a box; the wall torches (metadata 1..4) are blocks of their own, leaning from the
side they are on. `FORMAT` 24. Head turning, armour layers and the renderers' scale are still not done.

## Phase 34: doors' upper halves

The runtime samples a door's icon without its world, so the upper half (metadata 8+) came out as the lower half's block.
Each lower variant now has a `<name>_up` block with the `_upper` icon and the lower's shape; the client puts it above a
lower half (`java1710_upper`), and when a lower half turns or opens, the upper one follows. `FORMAT` 25. A door seen only
in a generated chunk also gets the upper half of the lower half below it.

## Phase 35: crops

Crops (render type 6: pipeweed, flax, leek...) were drawn as the flat slab they collide with. They are now the crossing
planes of `minecraft:block/crop` with their stage's icon, and walk-through. `FORMAT` 26.

## Phase 36: their player where Horizon's is, hurt, and their sounds

The runtime's player was never moved: the mods' mobs went for a player at the world's spawn, and nothing of what they did
reached Horizon's player. `World1710.player` now puts it at Horizon's position and look every 5 ticks, and gives back the
damage it took (its health back to full): a mob of theirs near the player (24 blocks) hurts the real player
(`mob_attack`). Their sounds: an `IWorldAccess` hears everything the world plays (`sounds`), and the client plays the
ones with a mod namespace (`lotr:orc.say`) near the player. The content now carries each mod's `sounds.json` (ids lower case,
sound names with their namespace) and the `.ogg` files it names (LOTR 9 MB). `FORMAT` 27. Vanilla sound names
(`mob.pig.say`) are not played: the stand-ins make their own.

## Phase 37 - hidden window, biome colours, world type
- The 1.7.10 child runs with `SDL_VIDEODRIVER=offscreen` on Linux (no window; falls back to the window on failure; `HORIZON_1710_VIDEODRIVER=window` disables).
- Biomes of the game and of Middle-earth are reported with their grass/foliage/water/sky colours and written as `data/<mod>/worldgen/biome/b<id>.json`; the dimension's biome source uses them.
- Each mod dimension gets a `worldgen/world_preset` (world type in create-world) selecting its level.
- Open: One Ring in lava -> portal (needs runtime item entity + dimension travel).

## Phase 38 - One Ring to Middle-earth
- The One Ring (`lotr:gold_ring`) as an item entity in lava (Horizon's) is used up and the player is sent to Middle-earth's spawn (`spawnpoint` call, `execute in ... tp`). LOTR's own portal entity/animation is not used.
- Middle-earth is a world type in create-world (a `worldgen/world_preset`).

## Phase 39 - ring fix, GUI groundwork
- Fix: the One Ring check ran only on ticks it never matched; it now runs every tick (an item in lava burns up within a few ticks).
- Groundwork (not wired into the game): `Gui1710` can open a client screen, read its frame back as an image (works offscreen: main menu captured) and join the client's own player to the runtime's server (`join`). Opening a mod container screen with that player (`guiUse`) crashes the client (S30 window items go into the 45-slot player container); not solved yet.

## Phase 40 - Middle-earth portal
- The One Ring burned in lava opens a portal 2 blocks above the spot (no instant teleport). It is drawn as two spinning bands of LOTR's `misc/portal_writing.png`, full bright, and kept in the world (`horizon_1710_portals.txt`).
- Walking into it (within 1.6 blocks) sends the player to Middle-earth's spawn; a portal back opens 3 blocks beside the arrival, leading back beside the first portal. 3 s cooldown.

## Phase 41 - generic blockers instead of mod-specific code
Phase 40's hardcoded One Ring portal is removed. The bridge now lets the mods' own code do it:
- The bridge's player is logged in to the runtime's server (`playerLoggedIn`) and updated each tick like a joined player (`onUpdateEntity`), pinned to Horizon's position; its chunks load as it moves. Mods' per-player code (player ticks, things looked for near players) runs for it.
- The hidden client counts as singleplayer (`integratedServerIsRunning`), its server is "public" so the menu does not pause it. Mods' client proxies hand things to the server only in singleplayer.
- Horizon's dropped items near the player are item entities in the runtime (`items`): position and burning state follow Horizon's; one the mods' code takes is removed from Horizon.
- Every runtime entity but players, items and orbs is listed (non-living too: portals, projectiles).
- Models are read through the entity's own renderer: a class transformer (`Transformer1710`, coremod sorting index 1001) makes `ModelRenderer.render` record its boxes under the current GL matrix while capturing; any renderer, living or not. The box walk stays as the fallback.
- Dimensions follow both ways (`player` with a dimension): a mod moving the player (a portal) moves Horizon's player to that level; Horizon's player changing level moves the runtime's player (vanilla `Teleporter` is silenced by the transformer during that move).
- Block changes in the mods' own dimensions, in chunks Horizon already has, come back (`changes`).
Verified (forge1710 test): a burning `lotr:item.goldRing` from `items` makes LOTR spawn `lotr.Portal` (its model read through its renderer, `lotr:misc/portal.png`); standing in it, LOTR's tick handler takes the player to dimension 100 and builds its arrival portal there; going back to dim 0 is quiet.

## Phase 42 - the 1.7.10 turn on the integrated server
Single player runs the world on the integrated server thread, whose game has no local player (the window's player is a guest there). Every player-dependent 1.7.10 step (player sync and damage, dropped items, mod blocks near the player, generators, spawning, mobs, sounds, dimension changes) was skipped there. The turn now runs as the first placed guest, in their level (`for_player`); a mod moving the player to another dimension uses `teleport_across`.

## Phase 43 - non-living entities' stand-ins
- `entities` says whether each is living (11th field). A non-living one (a portal, a projectile) stands in as an invisible, silent bat (bats are never pushable: nothing to bump into) and is seen only through its model; no stand-in has a name tag.
- A model that could not be read is tried again 100 ticks later instead of never; a non-living entity's model is read again every 40 ticks (a portal grows and turns).

## Phase 44 - a runtime save per Horizon world; stand-ins not saved
- Each Horizon world has a save of its own in the runtime (`openWorld`, named `<folder>-<hash of its path>`): the runtime's server is stopped (saved) and started on it, and its hidden client goes through a "leaving" screen back to a new main menu as the game's client does when a world is left (mods' client code resets its per-world data then: LOTR reloads its level data). To the mods each Horizon world is another world (LOTR allows one ring portal per world: now one per Horizon world). Horizon's per-world runtime state (known blocks, generated chunks, tile data, stand-ins) is let go on the switch.
- Stand-ins for the runtime's mobs are not written into Horizon's world save (they came back as plain named mobs).
Verified (forge1710): after a portal in one save, `openWorld("world_b")`, a burning ring makes a new LOTR portal there.

## Phase 45 - models with every part and texture their renderer draws
- The capture also records what renderers draw straight through the `Tessellator` (its `draw()` is changed like `ModelRenderer.render`), and follows `TextureManager.bindTexture`: a model is one layer per texture (`texture|frames`, layers joined by \u001e). The client draws every layer with its own sprite; textures are read once.
- Verified: LOTR's portal comes as its gold ring (`lotr:misc/portal.png`, model boxes) and its two bands of writing (`lotr:misc/portal_writing.png`, drawn by the tessellator).

## Phase 46 - models' textures for the game that draws
In single player the integrated server's game reads the models but the window's game draws them: the textures were stored only in the server's game, so nothing was drawn (the LOTR portal existed but was invisible). The textures now go to a process-wide list and every game stores those it lacks at the start of its tick (`java1710_store_images`).

## Phase 47 - fixes from the real game
- `drops` (items lying in the mods' world, sent to Horizon) skipped nothing: Horizon's own items shown to the mods (`items`) were taken as new drops, killed (so the mirror said the mods took them) and dropped again in Horizon, over and over (a thrown ring bouncing and multiplying). Horizon's own items are now left out.
- Engine: the HUD's own-texture images (those too big for an atlas slot, e.g. LOTR's 1920x80 portal writing) were bound with 6 entries against the 7-entry layout (binding 6, the armor glint, added upstream), and wgpu aborted the game. Their groups now have binding 6.

## Phase 48: terrain, plants, leaves, biome names, faster chunks

Real-game findings, fixed in the bridge rather than per mod:

- Blocks the runtime says are not opaque (`opaque` false: leaves, glass) are declared `occludes: false`, so their neighbours draw the faces next to them and the logs behind leaves show.
- A plant (a `BlockBush` class) with a mod's own render id is drawn as a cross, not a cube. A block the biome colours (found by asking its `colorMultiplier` in two biomes: `grass`, `foliage` or one colour) gets `tintindex` faces and an entry for the mesher's tint sources (`tints` in `mapping.json`, `set_mod_tints`).
- Biomes are named by what they are (`lotr:shire`, with a language entry), not `lotr:b3`.
- Vanilla blocks 1.7.10 names differently (wool, terracotta, fences, slabs, saplings, tall plants...) and every same-named one go through the name rules; before, anything not in a short list became air (gaps in the ground).
- Chunks are read from the chunk's own arrays (not 65k reflective calls), converted ahead for the chunks next to the one asked for (no tick of waiting per chunk), and the biomes of the cells around the one asked for are made together.

Content format 30.

## Phase 49: the game's turn goes before the terrain

The runtime is one stream: a chunk call held it for the whole generation, and the game's turn (their mobs, items, spawning, portals) only tries it, so a long run of chunks (view distance 12) starved the turn and no mob was ever shown. The turn now says it is waiting, and the terrain's next call (a chunk, a cell's biomes) lets it go first. `bridge.log` in the 1.7.10 cache keeps the mob and spawn lines.

## Phase 50: the mods' mobs by name (`/summon`)

Each living entity the runtime's `EntityList` has under a mod's prefix (`lotr.Hobbit`) is an entity type of the content (`lotr:hobbit`, a villager's look, its language name from the mod's own), so `/summon`, eggs and the command completion know it (format 31, `entities` in `mapping.json`). A mob of such a type made here is taken out and the runtime's entity of that name is made where it stood; the usual mirror then shows it.

## Phase 51 — dimension mapping, item colours, server pump

- The overworld level is generated from the preset's runtime dimension (Middle-earth, 100), not 0: spawn, block changes, player and portals use `java1710_dimension()`. Fixes vanilla mobs/mod plants living in the wrong world (mobs inside the model, popping plants, `/summon` landing elsewhere).
- Item colours come from the block's `getRenderColor`, else the item's `getColorFromItemStack`.
- `MinecraftServer.run` sleep is replaced by a queue pump, so bridge requests no longer wait for a tick.
- Chunks are prefetched and biomes cached to cut generation lag.

## Phase 52 — spawn in the player's level, native vanilla mobs

- `/summon` of a mod's mob now makes the runtime entity in the level the player is in (it was always dimension 0, so in Middle-earth it was never seen).
- Vanilla creatures of the runtime (Sheep, Pig, Zombie ...) become Horizon's own mobs (real models, AI); the runtime's copy is despawned. Stand-ins of mods' mobs stay invisible until their model is worn, so no villager flashes.
- Diagnostics: `bridge.log` "their code removed X at ..." and `[bridge] block removed in dim ...` (with the block below, light, sky) in the 1.7.10 log, to find why plants pop.

## Phase 53 — ground under the mods' blocks in the runtime

- The runtime's mirror of a mod block (a door, a plant) had nothing under it, so the mod's own code broke it ("cannot stay"): lower door halves and plants vanished and dropped items. The solid ground around a block is now mirrored into the runtime before the block is.
- Mobs near the player only (96 blocks); ground every 6 ticks per mob.
- Test: a bed breaks in one piece in the runtime (the other half goes with the first).

## Phase 54 — what the real game showed (mobs, doors, gates, loot, GUIs)

- Mods' mobs: stand-ins are invisible, never burn in daylight (`fire_immune`, no `burns_in_day`), take a knock-back (the runtime's `addVelocity` when the hit moved them too little); non-living entities (banners) answer `attack` with alive/dead so the proxy follows the runtime.
- Doors: every mod door is a native-style two-block door (`<name>_native`, template `minecraft:oak_door`); structures that place "door birch 2 up/down" use it too (`mapping.doors`).
- Fence gates: per-meta `gate` models (vanilla `template_fence_gate(_open)` turned by facing) and an empty collision shape when open; `use` toggles meta 2 ↔ 10.
- Plants: the clover's model is LOTR's own geometry, read with `World1710.quads(name, meta)` (the mod's `RenderBlocks` drawn into the Tessellator and read back).
- Structures: chests, dispensers and plates are filled from the runtime's tile entities (`contents`); a plate's food is a pinned item on it. The 5x5 chunk ring is loaded around a chunk so structures are not cut at borders.
- Beds: using a bed at night moves the time to the next morning.
- Screens of the mods' own client (LOTR's menu `L`, map `M`): the hidden client draws the screen (`Gui1710.open`), the frame is shown as a dynamic image over the whole GUI; mouse, keys and Escape go back to it (`guiMouse`, `guiKey`, `guiClose`).
- `/locate biome`: the biome cells are asked in 17x17 blocks per trip to the server thread and each biome's text is read once.

## Phase 55 — the mods' own screens, streamed (2026-12-13)

- Block screens (LOTR barrel, oven, chests) and key screens (map `M`, menu `L`) are the hidden client's real screens. `Gui1710.openBlock` makes the viewer ("HorizonView", a server player of the hidden client) use the block with the player's inventory lent to it (`lendInventory`); closing gives it back, and `sync_out` writes it to Horizon.
- Frames: the hidden client draws no world and no HUD (`Transformer1710.skip` on `EntityRenderer.renderWorld` and `GuiIngame.renderGameOverlay`; `Hooks1710.overlay` sets the 2D view instead). It draws into its own framebuffer at the window's size (`Gui1710.own`), cleared see-through. A second pass over white gives each pixel's alpha and true colour, whatever the screen's blending.
- Size: the window that draws the screen says its GUI size and scale (`java1710_window_seen` from `draw_java_screen`). The game acting for the window has no renderer, so its own `gui_size()` is wrong. Frames, the blit and mouse input all use the window's size.
- Frames are polled each turn (`guiLatest`): moves are not waited for, frames are a quarter size while dragging, and unchanged frames are not resent. Frames and closes from the game's turn go to the player's LAN connection (`SCREEN_CONN`). A screen closed in the hidden client (Escape) closes the window's.
- Items: stand-ins pick nothing up (`EntityItemPickupEvent` cancelled). Only a dead mob's drops (`LivingDropsEvent`) and items fallen within 1.5 s of a player action go to Horizon (`World1710.FELL`). A slot the runtime can't take is emptied there.
- Packs: `resourcepacks-java-1.7.10/` is linked into the hidden client's `resourcepacks/` and turned on. Under it is `horizon-vanilla`: Horizon's own vanilla textures under their 1.7.10 names (`vanilla_pack`, rename tables `OLD_ITEMS`/`OLD_BLOCKS`, clock and compass strips).

## Plan: the mods' mobs as proper Horizon mobs (started 2026-12-13)

Today a mod's mob is a Horizon stand-in copied from a zombie: no AI, invisible, wearing the model the runtime draws, with position and health copied from the runtime. Hitbox, health bar, category and egg are the zombie's. The runtime stays the authority for AI, pathing, combat, drops and screens; Horizon gets the real body and events.

1. **Own body in Horizon's content format (done, `horizon-mod-package` + `mod_content/entity_sounds.rs`).** A living `horizon/entity_type` may set `width`, `height`, `eye_height`, `category` and `fire_immune`. These are written into its `entity-types.json` row in place of the template's, so the hitbox, eyes, spawn caps and fire are the mob's own. The format is generic, not bridge-specific.
2. **The exporter reads each mob's body (done, FORMAT 48).** `Content1710.bodies()` makes one of each mod mob without a world and reads its width, height, eye height, max health, armour, category (IMob → monster, water mob, ambient, else creature) and fire immunity. `content1710.rs` writes these into the type, with `minecraft:max_health` and `minecraft:armor`. A mob that can't be made without a world keeps the zombie's body.
3. **Health, death, hits and sounds from the runtime (done, client side not compiled).**
   - The stand-in is invulnerable to Horizon's damage. A player's melee hit goes straight to the runtime (`java1710_hit` → `attack`), with the runtime player's weapon.
   - Its health is the runtime mob's (health bars show it). It flashes red when the runtime's health drops.
   - At 0 health it falls as a dying mob does, with nothing of Horizon's dropped: it is put in `died`, so `mob_died` never runs for it. The runtime's drops come via `FELL`.
   - Its size is the runtime's every update (`size_answer`). It has no gravity of its own.
   - The vanilla sounds the mods' mobs make (`game.neutral.hurt`, `random.bow` …) play under their names now; the mods' own sounds already did.
   - Other damage Horizon deals a stand-in (projectiles, mobs, explosions, magic, `/kill`; not its own fire, water or walls, which its world deals) goes to the runtime's mob (`hurt`), as the player's when the player dealt it. A stand-in never dies of Horizon's damage (`died`): no Horizon loot or experience.
4. **Right click (done).** `guiEntity`: the viewer (the hidden client's player) clicks the mob, holding the lent inventory. A screen it opens (trades, quests, hiring) streams as a block's. A click without a screen returns the items as the click left them (`-`, then `sync_out`). Without the viewer it falls back to the runtime player's `interact`. Damage dealt to the runtime player already reaches Horizon's player (Phase 36).
5. **Spawning and eggs (done).** Eggs are drawn as their game draws them: the egg and its spots tinted with the game's egg list colours, or a mod's own egg list (`<mod>.common.entity.<MOD>Entities`, LOTR's shape). FORMAT 49.
6. **The stand-in's template is the giant (done, FORMAT 51).** `minecraft:giant` is now a living template: a mob with no ways of its own (no goals, conversions, pickups or burning). Each mod mob's type copies it with its own body (all 420 LOTR mobs are measured in a world, the game's or a stand-in one, `Content1710.bodyWorld`). The zombie, with its drowned conversion, reinforcements and pickups, is no longer used.
7. **Riding (done, not compiled).** A click that mounts the viewer instead mounts their player (`ride`), and the acting player rides the stand-in (`start_riding`; its seat is the type's `passenger_attachments`, from `getMountedYOffset`, FORMAT 52). Each turn the rider's keys and look (`m.rider`) go to their player (`steer`: `moveForward`, `moveStrafing`, yaw, a horse's jump), whose mount moves there; the stand-in follows it. Sneaking off here is `unride` there; thrown off there is off here (`java1710_off_mount`). Their player isn't moved to Horizon's while it rides.
8. **Name tags (done).** A stand-in's custom name goes to their mob (`name`), which then stays.
9. **Leads (done).** A stand-in's lead (the player's, a fence knot's) is their mob's (`leash`).
10. **Horizon's mobs in their world (done, not compiled).** Horizon's own vanilla mobs within 48 blocks are ghosts there (`ghosts`, every 4 ticks: made by their `EntityList` name, no AI tasks, moved to Horizon's, not listed back, never hurt). An attack by one of their entities on a ghost is cancelled there and dealt to Horizon's mob (`command_damage_mob`, `MobAttack` from where the attacker stood). Other players aren't ghosts yet.
7. **Spawning (left).** Natural spawning stays the runtime's (LOTR's biome rules). Eggs and `/summon` make the runtime's mob. Eggs get the mob's own colours (LOTR's egg info).

## Phase 56 - Electrical Age in the game (2026-12-25)

- A six node is one block whose state says which faces have a part (`down`, `east`... and `volume`), so
  what it is stood on, clicked and outlined by is what is there. Asked by `sides`, every 5 ticks.
- Block changes are queued and set 4,096 a tick: past 256 they were dropped, and their ore generator
  runs as a player builds.
- Text boxes take typing (lwjgl3ify's `TextFieldHandler.textBuffer`), Enter and backspace.
- A screen is lent the slot in the player's hand, not always the first.
- Each world has a runtime save of its own name, so a world made again under a deleted one's name is new.
- A lamp lights by a block of light in the air before it: `minecraft:light` in Horizon, in the overworld
  as in the mods' dimensions.
- Shift, control and alt held with a click reach their screens (`Hooks1710.keyDown`): a stack moves by shift-click.
- What a mod says to the player goes to that player's chat. It went to the server's half's own, which nobody
  sees since the server has a thread of its own (a multimeter seemed to do nothing).
- Known: for some 20 seconds after joining, while the runtime opens its world, clicks on the mods'
  blocks are lost.

## Phase 57 - Horizon's blocks and the mods' beside them (2027-01-01)

- **Redstone, both ways** (`Machines1710`, `java_mods_1710/machines.rs`). What Horizon's blocks give each side of a block of theirs
  goes to the runtime when it changes (`powers`) and is added to `World.getIndirectPowerLevelTo`'s answer; what theirs give comes
  back (`watch`, `signals`) into the table the newer bridges use. A block counts as a source if it gives any power: Electrical
  Age's never say they do (`canProvidePower`).
- **Hoppers** go through 1.7.10's own hopper code, by side: LOTR's oven takes coal from the side, food from above.
- **Bone meal** by `ItemDye.applyBonemeal`. A click puts a block into their world only when it was not told of it yet: put again, a
  sapling lost its stage at every click, and the off hand's click put it back into the trunk of its tree.
- **The ground** under their blocks is told again when its kind changes (stone made grass), not only when it goes or comes.
- **The hour and weather** of their overworld are Horizon's. 1.7.10 has no `randomTickSpeed`: what grows there keeps vanilla's pace.
- **Furnace fuel** (`FORMAT` 69), and **tooltips** by the newer bridges' way: a mod item's own lines and `ItemTooltipEvent`'s.
- **Events of what Horizon runs itself** (`Events1710`, `java_mods_1710/told.rs`), after the newer mods have heard them: blocks broken
  (a mod may refuse), placed and used, hits, deaths and drops of vanilla mobs, crafting, mining speed, chat, explosions, respawning.
  `Events1710.telling` is set meanwhile: our own handlers leave those alone, or a player is never hurt by a fall.
- **Vanilla items' names** both ways (`content1710::old_item`, `new_item`): oak planks are `planks` there.
- **`logs/skyline-dropped-1710-forge.txt`** (`Dropped1710`, read by `tools/java_bridge/dropped.py`): what was lost or failed, and each
  event mods listen to with how often it came (`UNHEARD`: never). `HORIZON_1710_DEBUG=1` logs what each redstone block gets and gives.
- Tests: `scratch-keep/gap1710.py` (blocks), `told1710.py` (events).
- **Messages a mod sends the bridge's own player** (LOTR's alignment, shield, fast-travel clock) go to the hidden client
  (`Popups1710.handOn`), which shows them on its screens; those sent at the login wait for it. Not those that open a screen.
- **`AnvilUpdateEvent`**: what a mod makes of two stacks comes out of Horizon's anvil, on 1.20.1's Forge and NeoForge 1.21.1 as well
  (`java121_anvil_update`; `scratch-keep/anvil.py`).
- Left: `FillBucketEvent`, `UseHoeEvent`, `ArrowNockEvent`, `EntityInteractEvent` and minecarts of Horizon's own; comparators reading their blocks.

## Working on this bridge (handoff)

- **Repo:** Anthony's PC, `~/Documents/code/rs/bkp/horizon-old-fb-1201/horizon-java-bridge`, branch `multiversion`. Never push to upstream (iaxivers').
- **Commits:**
  - Add files by explicit path: the tree holds unrelated untracked files.
  - Deleting isn't allowed in the connected folder. Before and after a commit, move `.git/HEAD.lock` and `.git/index.lock` aside as `stale-*`, and tell him to `rm .git/stale-*`.
  - Other sessions may edit the same files: stage the file again and diff it before committing over it.
- **Build:** `python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh`, then the game ([skyline-dev.md](skyline-dev.md), 3). He tests in the real game himself.
- **Cloud harness:** `crates/horizon-jvm-remote/tests/forge1710.rs` with `HORIZON_1710_MODS`, under `xvfb-run`. The cloud disk is small: a full client build doesn't fit; `cargo check -p horizon-jvm-remote` does, and its output should be deleted after.
- **Pitfalls found:**
  - The player's window is a LAN guest of the game that runs the turn. Anything sent from the turn must go to the player's connection (`lan_acting`, else `SCREEN_CONN`). The acting game has no renderer, so never use its `gui_size()` or renderer config for the player's window.
  - Worlds of the runtime idle when Horizon's lease (`tick`/`player` calls) is stale or no player is near. `Hooks1710.joining` overrides that during joins and opens.
  - `World1710.here()` is the player's runtime world; `World1710.world` is dim 0.
  - The runtime player and the viewer are stand-ins. Anything their world gives them (pickups, drops) must not reach Horizon unless the player caused it.
  - Rule: mobs that 1.7.10 itself has become native Horizon mobs; mobs a mod adds stay the mod's.
