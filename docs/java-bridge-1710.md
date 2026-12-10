# Forge 1.7.10 mods in Horizon (LOTR Legacy, Electrical Age): foundation and plan

Started 2026-12-10. Targets, as the user asked:

- **Simply Lord of the Rings** (CurseForge modpack): built on *The Lord of the Rings Mod: Legacy*
  (Mevans/ChildWalrus, 1.7.10 Forge, last update 36.15) plus a few vanilla-friendly tweak mods.
  Middle-earth is a world type, or a portal from a gold ring dropped in fire.
- **Electrical Age (ELN)**, `curseforge.com/minecraft/mc-mods/electrical-age-eln`: the maintained
  fork (age-series / jrddunbr's edition), 1.7.10 Forge 10.13.4.1614, LGPL-3.0.

Nothing here runs yet. Read [java-bridge.md](java-bridge.md) and the 1.12 plan
([java-bridge-112.md](java-bridge-112.md)) first: 1.7.10 reuses their shape (a mirror of Horizon's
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
  (`modid:name` + meta → a 26.3 state with a `meta` property, as the 1.12 plan does).
- **Rendering is the hard part**: 1.7.10 mods draw everything with raw GL through `Tessellator`,
  `RenderBlocks`, `ISimpleBlockRenderingHandler`, `IItemRenderer` and TESRs; there are no JSON
  block models. Plan: the 1.12 route, a hidden real GL context in the child, block and item
  shapes recorded from the Tessellator as quads (the shape is fixed per block+meta for most
  blocks), and dynamic renderers recorded per frame like the 1.21.1 block entity renderers.

## What the two targets need (expected; measure with the scanner)

Run the scanner on the pack's `mods/` folder (reads class files, runs nothing):

```sh
python3 -I tools/java_bridge/scan1710.py ~/path/to/SimplyLOTR/mods --tsv /tmp/lotr.tsv
python3 -I tools/java_bridge/scan1710.py ~/path/to/ELN/mods --tsv /tmp/eln.tsv
```

Until it has run, these are expectations from what the mods are, not counts:

| Need | LOTR Legacy | Electrical Age |
|---|---|---|
| Blocks/items, crafting tables of its own | hundreds of each; faction crafting tables | many, mostly multi-function "six-node"/"transparent node" blocks |
| Tile entities | many (ovens, forges, chests, beacons, plates) | nearly every block; simulation state per node |
| A dimension of its own | **Middle-earth**: own `WorldProvider`, `WorldChunkManager`, ~100 biomes from a fixed map image, roads, waypoints | no |
| Entities | a very large NPC set (factions, traders, hired units, mounts), banners | few |
| Player data | alignment per faction, fellowships, waypoints, mini-quests (`WorldSavedData`, per-player files) | none to speak of |
| Rendering | custom entity models, armour, banners, TESRs, a map screen | `.obj` models with its own loader, animated TESRs, wires drawn per side |
| Own threads | few | **the circuit simulator** runs on its own; its results go to blocks |
| Coremods / ASM | likely (check `coremod_manifest`) | check |
| Networking | `SimpleNetworkWrapper` packets for GUIs, alignment, map | packets for every GUI and node state |

## Phases (each a worker round with a regress test, as before)

0. **Foundation (this round).** This plan; `tools/java_bridge/fetch1710.py` (Mojang 1.7.10,
   Forge 10.13.4.1614 universal and its libraries, lwjgl3ify's component list and
   forgePatches jar, UniMixins; writes `launch.json`); `tools/java_bridge/scan1710.py` (scan112's
   reader with 1.7.10's names: `cpw.mods.fml`, `BiomeGenBase`, `ISimpleBlockRenderingHandler`,
   `IItemRenderer`, RF/IC2 energy, no capabilities).
1. **Boot hidden.** `build1710.sh` (the platform mod against an SRG-named compile jar dumped
   once, as `build112.sh` does), `horizon-jvm-remote/src/forge1710.rs` starting the child with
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
   sent back (the 1.12 plan's route; the 1.21.1 screens' channel carries the frames).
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
