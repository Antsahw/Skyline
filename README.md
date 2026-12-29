<h1 align="center">Skyline</h1>

<p align="center"><b>Real Fabric mods — 26.3 <i>and</i> 1.20.1 — running inside <a href="https://github.com/horizon-rust/horizon">Horizon</a>, the Rust rewrite of Minecraft: Java Edition 26.3.</b></p>

<p align="center">
  <img src="https://img.shields.io/badge/Fabric-26.3-DBD0B4" alt="Fabric 26.3">
  <img src="https://img.shields.io/badge/Fabric-1.20.1-8FB8A8" alt="Fabric 1.20.1">
  <img src="https://img.shields.io/badge/status-beta-F0795A" alt="Beta">
  <img src="https://img.shields.io/badge/platform-Linux%20%7C%20Windows-2A2470" alt="Linux and Windows">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-LGPL--3.0-3B2F7E" alt="LGPL-3.0 license"></a>
</p>

<p align="center">
  <a href="#run-it-from-source"><b>Run it</b></a> ·
  <a href="#what-works"><b>What works</b></a> ·
  <a href="#how-it-works"><b>How it works</b></a> ·
  <a href="docs/skyline-dev.md"><b>Build &amp; test</b></a> ·
  <a href="docs/skyline.md"><b>Architecture &amp; goals</b></a> ·
  <a href="NOTICE.md"><b>Credits &amp; licences</b></a>
</p>

> **Unofficial, opt-in, beta.** Skyline is a fork of [horizon-java-bridge](https://github.com/iaxivers/horizon-java-bridge) by [iaxivers](https://github.com/iaxivers) (Windows support by [martipops](https://github.com/martipops)), which is itself built on [Horizon](https://github.com/horizon-rust/horizon) by Ludovic. **The 26.3 bridge is iaxivers' work; Horizon itself is Ludovic's.** Skyline adds the 1.20.1 bridge on top. Who wrote what: [NOTICE.md](NOTICE.md). Not an official Minecraft product, nor approved by or associated with Mojang or Microsoft. No Minecraft code, assets or data are included: you need your own copy of Java Edition.

Horizon plays Minecraft in Rust. The bridges let it play the **mods people already use**, unchanged: the same Fabric jars you'd drop in a normal mods folder. Horizon keeps running the game (world, mobs, redstone, physics, saving, multiplayer, all rendering); the mods' own code runs in a Java VM, and only where a mod changes something. Turned off, it's plain Horizon with no Java at all.

Three bridges, side by side in the same game:

| | Mods for 26.3 | Mods for 1.20.1 | Mods for 1.21.1 |
|---|---|---|---|
| Folder | `mods-java/` | `mods-java-1.20.1/` (Fabric), `mods-java-forge-1.20.1/` (Forge) | `mods-java-fabric-1.21.1/` (Fabric), `mods-java-neoforge-1.21.1/` (NeoForge) |
| Feature | `java-mods` (`java-mods-dev` from source) | `java-mods-120` | `java-mods-121` (includes `java-mods-120`) |
| Runs in | Horizon's own process | a JVM of its own | a JVM of its own |
| State | beta, 39 of the top 60 mods play | early: blocks, items, screens, networking, mobs | early, about 80%: blocks, items, menus and screens, mobs, networking, HUD, keys, recipes; no mod worldgen yet |

## Get it

You need a Microsoft account that owns Minecraft: Java Edition, and Minecraft 26.3 played once in the official launcher. Playing with mods works only through the launcher, after sign-in: there's no offline way, and nothing for the mods is downloaded before you sign in.

1. **Download the launcher** from the [`java-mods` release](https://github.com/iaxivers/horizon-java-bridge/releases/tag/java-mods): `horizon-launcher-linux-x86_64.tar.gz` or `horizon-launcher-windows-x64.zip`. It never updates itself into the main Horizon launcher.
2. **Start it, sign in,** install a Horizon version and let it prepare from your Minecraft 26.3.
3. **Turn on "Fabric mods"** on Home, next to **Play** (also in Play's **⋯** menu). The launcher downloads the Fabric mods build of the game (signed, checked like the game itself) and Java 25 if you have none.
4. **Add Fabric 26.3 jars** in the **Java mods** tab and press **Play**. The first start with new mods takes a few minutes.

Found a bug? Post it with a screenshot or video, your mod list and `logs/latest.log` (in your game folder). The [testers' guide](docs/java-bridge-beta.md) has every step.

<details>
<summary>Build from source instead</summary>

This builds the 26.3 bridge against the launcher, from iaxivers' repository. For Skyline with
both versions, see [Run it from source](#run-it-from-source) below.

```sh
git clone -b java-bridge https://github.com/iaxivers/horizon-java-bridge && cd horizon-java-bridge
cargo build --profile fast -p horizon-client --features horizon-client/java-mods
cd launcher && cargo build --release    # Fedora needs libxkbcommon-x11-devel
horizon-launcher java-mods use-build ../target/fast/horizon-client
```

Then steps 2–4 above. Start a self-built launcher with `HORIZON_LAUNCHER_NO_SELF_UPDATE=1`.
</details>

## Run it from source

The launcher above is the easy path for 26.3 mods. This is the developer path, and the only way
to run **1.20.1** mods (Fabric and Forge) today.

### Requirements

| What | Why |
|---|---|
| Minecraft: Java Edition you own, 26.3 played once in the official launcher | Horizon's resources are built from your install |
| [Rust](https://rustup.rs) (stable) | builds the game |
| Java 25 **JDK** (not just a runtime) | runs the 26.3 mods and the Fabric 1.20.1 runtime, builds the bridge's jars |
| Java 21 or 17 | runs the **Forge** 1.20.1 runtime (its ModLauncher can't read newer classes); found in `/usr/lib/jvm/`, or set `HORIZON_FORGE_JAVA_HOME` |
| Python 3 | the fetch scripts |
| Linux: `libasound2-dev`, `libudev-dev` (Debian/Ubuntu names) | audio and controllers |
| ~30 GB of free disk, 16 GB of RAM recommended | the build, the caches and three JVMs |

**1. Build Horizon's resources from your own Minecraft install.** Nothing here ships Mojang's
files, so this step reads them off your machine:

```sh
cargo run --release -p horizon-prepare -- --prepare      # writes .local/horizon-client/26.3
cargo run --release -p horizon-prepare -- sounds         # optional: sounds aren't in --prepare
```

Run `--prepare` again after pulling a new Horizon: when a newer game needs data the old prepare
didn't write, it stops with `… Missing: re-run horizon-prepare`.

**2. Fetch and build the 1.20.1 runtimes** (skip if you only want 26.3 mods). This downloads
Mojang's 1.20.1 client, the Fabric stack and Forge 47.4, hash-pinned, into `~/.cache/horizon-120`,
outside the repo:

```sh
python3 -I tools/java_bridge/fetch120.py                 # 1.20.1 client + Fabric
python3 -I tools/java_bridge/fetch120forge.py            # Forge 1.20.1 (only for Forge mods)
tools/java_bridge/build120.sh                            # the bridge's Fabric 1.20.1 jar
tools/java_bridge/build120forge.sh                       # the bridge's Forge 1.20.1 jar
```

Re-run both `build120*.sh` whenever anything under `crates/horizon-jvm/java/` changes.

**3. Put the mods where each bridge looks.** The folders sit in your game folder: the directory
you run the game from, or whatever you pass to `--game-dir`:

```
mods/ or mods-unsorted/    any of them: sorted into the folders below at start
mods-java/                 Fabric 26.3 jars
mods-java-1.20.1/          Fabric 1.20.1 jars
mods-java-forge-1.20.1/    Forge 1.20.1 jars
```

Put each mod's **dependencies** in beside it, exactly as you would for a normal install: Fabric
API for that version, and anything the mod lists (Fabric Language Kotlin, Architectury, Balm…).
Libraries bundled *inside* a mod's jar are found on their own; you don't unpack anything.
An empty folder, or a missing one, simply means that runtime starts nothing.

**4. Build and play.** The game is the `horizon-client` binary of the `horizon-game` package;
the bridges are features of the `horizon-client` library:

```sh
HORIZON_JAVA_MODS=1 cargo run --profile fast -p horizon-game --bin horizon-client \
  --features horizon-client/java-mods-dev,horizon-client/java-mods-120 -- \
  --resources .local/horizon-client/26.3 --world MyWorld
```

- `java-mods-dev` with `HORIZON_JAVA_MODS=1` runs the 26.3 mods from `mods-java/` (without the
  variable, a source build leaves them to the launcher); `java-mods-120` runs both 1.20.1 ones.
  Drop either feature if you only want one side; with neither, it is plain Horizon.
- `--profile fast` is optimised and quick to link; it's what to play on. `--release` is slower
  to build and a little faster.
- Building only `-p horizon-client` builds the library, not the game: run through
  `-p horizon-game` as above, or `./target/fast/horizon-client` after a `cargo build` of it.

**Laptops with two GPUs (Linux).** Vulkan already asks for the fast GPU; if it still picks the
integrated one, start it with NVIDIA's offload variables (or `prime-run`):

```sh
__NV_PRIME_RENDER_OFFLOAD=1 __VK_LAYER_NV_optimus=NVIDIA_only __GLX_VENDOR_LIBRARY_NAME=nvidia \
  HORIZON_JAVA_MODS=1 cargo run --profile fast -p horizon-game --bin horizon-client …
```

The 1.20.1 runtimes' own OpenGL is kept on the display's GPU (`HORIZON_JAVA_SAME_GPU=1` puts it
on the game's). On NVIDIA with Wayland, Horizon waits for each window image to come back
before drawing, which avoids a driver crash while recording the screen but costs frames with
VSync off: `HORIZON_ACQUIRE_FENCE=0` turns that wait off.

**What to expect on the first start.** Each bridge converts your jars into content Horizon can
load — blocks, items, models, recipes — once per set of jars. That takes a few minutes and is
cached in `.horizon-cache/mod-content`; later starts with the same jars reuse it. The 1.20.1
runtime then boots in the background, and the game says so:

```
1.20.1 mods: their code isn't running yet (it starts in the background)
1.20.1 mods: their code runs
```

Clicks on a 1.20.1 mod's blocks do nothing until that second line appears. The conversion
redoes itself when the jars change, or when a new Skyline changes its format.

The long version of all of this — building the launcher, running both bridges' tests, and what
to do when a fix seems to do nothing — is in **[docs/skyline-dev.md](docs/skyline-dev.md)**.
Note the launcher is 26.3 only: 1.20.1 mods are run from source, as above.

**When something goes wrong.** `HORIZON_120_TRACE=1` turns on the 1.20.1 bridge's tracing: what
it routed, what the mods answered, what shape they gave a block; `HORIZON_120_TIMING=1` prints
how long the game waits on the runtimes. `HORIZON_PROFILE=$PWD/prof` records a profile of the
run (add `HORIZON_GPU_PASS_DETAIL=1` for the GPU's passes), read with `horizon-perf`. Delete
`.horizon-cache/mod-content` to force the conversion to run again. Report a bug with the mod
list and the full log.


## What works

Of the 60 most-downloaded Fabric 26.3 mods, **39 work**, 4 renderer replacements are left out on purpose (Horizon has its own renderer), 16 play with one feature missing and 1 stops the game ([the survey](docs/java-bridge-survey.md)). An 81-jar pack (166 mods) plays on a real PC.

| Area | Status |
|---|---|
| Loading | ✅ 81- to 107-jar packs start (up to 265 mods, 20,000+ recipes); content made once per set of jars, Java's classes cached between runs |
| Blocks, items, recipes, creative tabs | ✅ placed mod blocks show at once; a modpack's bundled resource packs are picked up |
| Machines and their screens | ✅ Farmer's Delight (pot, stove, cutting board, meals), Tom's Storage, Energized Power, CC: Tweaked, XNet, BuildCraft; Horizon's hoppers and droppers fill and empty mod blocks |
| Create | 🚧 motors, shafts, presses, mixers, saws, burners and depots draw and work; value boxes, the toolbox, goggles' overlays, the mechanical arm's points, chain conveyors; items thrown into depots, millstones, crushers and fans; lava with Create's fluids. Not yet: train stations reliably, Ponder, contraptions' collisions |
| Mods' fluids | ✅ drawn with their own textures, flow by the mod's own code |
| JEI, REI, Jade, AppleSkin, tooltips | ✅ JEI's and REI's lists, search and recipes, per player |
| Maps | ✅ Xaero's Minimap and World Map, XaeroPlus, JourneyMap, VoxelMap, MiniHUD |
| Mod mobs | ✅ Naturalist, Friends & Foes, Mutant Monsters, GeckoLib mobs; they fight Horizon's mobs and players both ways |
| Mod worldgen | ✅ Biomes O' Plenty, Terralith, Towns and Towers, Dungeons and Taverns, mods' own structure types and template overrides (The Sift); Tectonic's far terrain; skyblock and one-block worlds; mods' own dimensions (The Sift, Every Mining Dimension) |
| Mods that change vanilla behaviour (mixins) | ✅ Veinminer, Right Click Harvest, Carry On, Serene Seasons, Clumps |
| Player look | ✅ 3D Skin Layers |
| Multiplayer with mods | ✅ LAN and dedicated servers: each player's own maps, recipe viewers and mod settings |
| The launcher | ✅ the only way to play: a **Fabric 26.3 mods (beta)** switch per instance and a **Java mods** tab (add, remove, which mods failed last game); fetches Java 25 after the Microsoft sign-in |
| Renderer replacements (Sodium, Iris) | ➖ not needed: Horizon has its own renderer, so they have nothing to replace |
| Known not working yet | 🐛 Flashback's recording, Chat Heads' heads, Litematica's overlay in the world; on LAN, the host's own REI list (each player running their mods' client, `HORIZON_JAVA_OWN_CLIENT=1`, is still opt-in). TACZ's guns fire and draw, still rough. Testers track mods on [their Trello](https://trello.com/b/2uhi4jkj) |
| Windows | ✅ builds and plays on Windows 11 (Windows support by [martipops](https://github.com/martipops)); macOS untested |


## How it works

- **Horizon owns the game.** Rust runs the world, ticks, mobs, physics, saving, networking and every frame.
- **Java runs only the mods.** A JVM in Horizon's process loads Fabric Loader, the mods and their mixins against the real 26.3 classes from your own install, and handles only what a mod changes; the result goes back into Horizon's world. Mods' screens and drawings are captured and drawn by Horizon's renderer.
- **Generic, no mod-specific code.** Nothing in the bridge targets one mod's internals; a test fails if a mod's package name appears in its code. Every bug fixed is fixed for every mod.
- **Off by default.** A cargo feature plus a per-instance launcher switch. Off means no Java, no downloads, no cost.

Details for developers: **[docs/java-bridge.md](docs/java-bridge.md)** (where everything is, the tick flow, 26.3 traps, the test tools). One-page overview: [docs/java-bridge-pitch.md](docs/java-bridge-pitch.md). Performance numbers: [docs/java-bridge-perf.md](docs/java-bridge-perf.md). Coming next: NeoForge 26.3 ([plan](docs/java-bridge-neoforge.md)).

**Tests:** `python3 tools/java_bridge/regress.py --jars <jars>` plays every scene that once worked, headless, with screenshots.

## Mods for 1.21.1

The 1.21.1 bridge is the 1.20.1 one's sibling, for the version most current Fabric mods target:
Mojang's real 1.21.1 jar, Fabric Loader and Fabric API run the mods' jars in a JVM of their own,
over a hollow server and client that Horizon fills in. Fetch it with
`python3 -I tools/java_bridge/fetch120.py --runtime fabric121` and build it with
`tools/java_bridge/build121.sh`; then put Fabric 1.21.1 jars (and Fabric API) in
`mods-java-fabric-1.21.1/`. Working with the real Farmer's Delight, Tech Reborn, Supplementaries,
Waystones and others: their blocks, items (with their own models, and ones their code draws),
block entities and renderers, menus and screens, mobs, networking, HUD, key bindings, commands and
the recipes viewers show. Not yet: their worldgen features and structures, fluids and pistons
moving their blocks, remote players' packets, NeoForge. The plan and status, milestone by
milestone, is **[docs/java-bridge-121.md](docs/java-bridge-121.md)**; it has not yet been played
on a machine with a GPU.

## Mods for 1.20.1

The 1.20.1 bridge is younger and more honest about it. A real 1.20.1 client, a real Fabric
Loader and the mods' own jars run in a JVM of their own; the server, level and player list they
reach through are hollow, redirected to Horizon. A mod believes it is at home in 1.20.1 while
its world is Horizon's 26.3 one, with block states, items and NBT translated both ways.

Working: mod blocks place and break, respond to right-clicks with the mod's own code, keep their
block entity state across saves, tick, drop items with their enchantments and names intact, and
take the shape their own code gives them; their screens, networking, mobs and worldgen are in
too (the status, phase by phase, is in the document below).

The detail, phase by phase, is in **[docs/java-bridge-120.md](docs/java-bridge-120.md)**; what
the fork is for and how both bridges fit together is in **[docs/skyline.md](docs/skyline.md)**.

---

# Credits

Skyline stands on two projects, and both deserve the name:

- **[Horizon](https://github.com/horizon-rust/horizon)** by Ludovic — Minecraft: Java Edition
  26.3 rewritten in Rust, checked against the Java game by hundreds of differential harnesses.
  Everything that plays the game is Horizon's own work; its docs, roadmap and status live in
  [its repository](https://github.com/horizon-rust/horizon) and on
  [playhorizon.dev](https://playhorizon.dev). For plain Horizon without mods, use
  [its own launcher](https://playhorizon.dev).
- **[horizon-java-bridge](https://github.com/iaxivers/horizon-java-bridge)** by
  [iaxivers](https://github.com/iaxivers), with Windows support by
  [martipops](https://github.com/martipops) — the 26.3 Java mod bridge, and the mirror idea the
  1.20.1 side is built on too. It is being brought into Horizon's main repository:
  [design note (#10216)](https://github.com/horizon-rust/horizon/pull/10216).

Skyline adds the 1.20.1 bridge. Who wrote which part, and the licences of everything the
bridges load: [NOTICE.md](NOTICE.md).

## Licence

LGPL-3.0-or-later, like Horizon since it moved from MIT ([LICENSE](LICENSE); the GPL text
it builds on is in [LICENSES/](LICENSES)). Code that came under MIT keeps its notice. Mods keep their own licences and are never included: you bring the jars you downloaded.
No Minecraft code, assets or data are in this repository, and none may be added.
