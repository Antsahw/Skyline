<h1 align="center">Skyline</h1>

<p align="center"><b>Real Java mods — Fabric, Forge and NeoForge, from 1.7.10 to 26.3 — running inside <a href="https://github.com/horizon-rust/horizon">Horizon</a>, the Rust rewrite of Minecraft: Java Edition 26.3.</b></p>

<p align="center">
  <img src="https://img.shields.io/badge/Fabric-26.3-DBD0B4" alt="Fabric 26.3">
  <img src="https://img.shields.io/badge/NeoForge%20%7C%20Fabric-1.21.1-E0A050" alt="NeoForge and Fabric 1.21.1">
  <img src="https://img.shields.io/badge/Forge%20%7C%20Fabric-1.20.1-8FB8A8" alt="Forge and Fabric 1.20.1">
  <img src="https://img.shields.io/badge/Forge-1.7.10-9A8FB8" alt="Forge 1.7.10">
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

> **Unofficial, opt-in, beta.** Skyline is a fork of [horizon-java-bridge](https://github.com/iaxivers/horizon-java-bridge) by [iaxivers](https://github.com/iaxivers) (Windows support by [martipops](https://github.com/martipops)), which is itself built on [Horizon](https://github.com/horizon-rust/horizon) by Ludovic. **The 26.3 bridge is iaxivers' work; Horizon itself is Ludovic's.** Skyline adds the 1.20.1, 1.21.1 and 1.7.10 bridges on top. Who wrote what: [NOTICE.md](NOTICE.md). Not an official Minecraft product, nor approved by or associated with Mojang or Microsoft. No Minecraft code, assets or data are included: you need your own copy of Java Edition.

Horizon plays Minecraft in Rust. The bridges let it play the **mods people already use**, unchanged: the same jars you'd drop in a normal mods folder. Horizon keeps running the game (world, mobs, redstone, physics, saving, multiplayer, all rendering); the mods' own code runs in a Java VM, and only where a mod changes something. Turned off, it's plain Horizon with no Java at all.

The bridges run side by side in the same game and the same world:

| Mods for | Folder in the game folder | Cargo feature | Runs in | State |
|---|---|---|---|---|
| **26.3** Fabric | `mods-java/` | `java-mods` (`java-mods-dev` from source) | Horizon's own process | beta: 39 of the 60 most-downloaded mods play |
| **1.21.1** NeoForge | `mods-java-neoforge-1.21.1/` | `java-mods-121` | a JVM of its own | a pack of 280 mods with Create is played on it |
| **1.21.1** Fabric | `mods-java-fabric-1.21.1/` | `java-mods-121` | a JVM of its own | Tech Reborn, Supplementaries, Farmer's Delight, Waystones, Terralith and others play |
| **1.20.1** Fabric, Forge | `mods-java-1.20.1/`, `mods-java-forge-1.20.1/` | `java-mods-120` | a JVM each | Create, Botania, Tech Reborn, Mekanism, Epic Knights and others play |
| **1.7.10** Forge | `mods-java-1.7.10/` | `java-mods-1710` | a JVM of its own | two mods tried: The Lord of the Rings Mod: Legacy and Electrical Age |

A version whose folder is empty or missing starts no Java at all.

## Get it

**Skyline has no download yet: it is built from source.** You need your own copy of Minecraft: Java
Edition, with 26.3 played once in the official Minecraft launcher. On Linux:

**1. Download the official Horizon launcher**, which signs you in:
[**Horizon launcher 0.2.113**](https://github.com/horizon-rust/horizon/releases/tag/launcher%400.2.113),
the file `horizon-launcher-linux-x86_64.tar.gz`. Leave it in your Downloads folder. This older version is
the one Skyline was tried with. It is Horizon's own program, not part of Skyline.

**2. Start each older Minecraft you want mods for once** in your Minecraft launcher (the official one,
Pandora, Prism, Modrinth, ATLauncher), without mods: 1.21.1, 1.20.1 or 1.7.10. Skyline takes the game from
there; it does not download the game. Name the ones you want with `--mods`, such as
`./install.sh --mods 1.21.1`; without it, all three are needed.

**3. Install Skyline:**

```sh
git clone https://github.com/Antsahw/Skyline.git && cd Skyline
./install.sh
```

The script builds the game and the runtimes for the older mods, and puts Skyline in the launcher you
downloaded, in a folder of its own (`~/.local/share/skyline`). The launcher is installed for the whole
computer, as the command `horizon-launcher`, which asks for your password (`--user` leaves that out). When
something is missing, it says what to install.

**4. Start Horizon** from the applications menu (the launcher, with Skyline in it), sign in with Microsoft and
press **Play**. The script says
at its end where the mod folders are.

- `--launcher FILE` takes the launcher from somewhere else.
- `--mods 1.21.1` builds only that version's runtimes.
- `--pack FOLDER` also plays a game folder you have, where it is; `--args "--dark-guis"` gives the game its
  arguments. `./install.sh --help` has all.
- The older versions' mods need an account that owns Minecraft: play once from the launcher, signed in and
  online. That is remembered for 30 days, also for playing offline.
- The runtimes download files from Mojang (libraries, name mappings, the 1.21.1 server for NeoForge). Using
  them means agreeing to [Minecraft's EULA](https://aka.ms/MinecraftEULA).
- Run it again after pulling a new Skyline.
- 26.3 Fabric mods don't run this way yet: that launcher can't pass their account check on to the game.

If you only want **26.3 Fabric mods**, iaxivers' project has a ready launcher for Linux and
Windows, on its [`java-mods` release](https://github.com/iaxivers/horizon-java-bridge/releases/tag/java-mods);
its [testers' guide](docs/java-bridge-beta.md) has every step. It doesn't have Skyline's other
bridges.

## Run it from source

### Requirements

| What | Why |
|---|---|
| Minecraft: Java Edition you own, 26.3 played once in the official launcher | Horizon's resources are built from your install |
| [Rust](https://rustup.rs) (stable) | builds the game |
| Java 25 **JDK** (not just a runtime) | runs the mods and builds the bridges' jars |
| Java 21 or 17 | runs the **Forge** 1.20.1 runtime (its ModLauncher can't read newer classes); found in `/usr/lib/jvm/`, or set `HORIZON_FORGE_JAVA_HOME` |
| Python 3 | the fetch scripts |
| Linux: `libasound2-dev`, `libudev-dev` (Debian/Ubuntu names) | audio and controllers |
| ~30 GB of free disk; 16 GB of RAM, 32 GB for a big modpack | the build, the caches, and a JVM for each version with mods |

**1. Build Horizon's resources from your own Minecraft install.** Nothing here ships Mojang's
files, so this step reads them off your machine:

```sh
cargo run --release -p horizon-prepare -- --prepare      # writes .local/horizon-client/26.3
cargo run --release -p horizon-prepare -- sounds         # optional: sounds aren't in --prepare
```

Run `--prepare` again after pulling a new Horizon: when a newer game needs data the old prepare
didn't write, it stops with `… Missing: re-run horizon-prepare`.

**2. Fetch and build the runtimes you want** (none for 26.3 mods). The game itself comes from your own
Minecraft launcher: start that version there once first, without mods. The scripts copy it, and download its
loader and libraries, pinned, into `~/.cache/horizon-120`, `-121` and `-1710`,
outside the repo; the `build*` ones compile the bridge's own Java side:

```sh
# 1.21.1 (the Fabric files are needed for NeoForge too)
python3 -I tools/java_bridge/fetch120.py --runtime fabric121 && tools/java_bridge/build121.sh
python3 -I tools/java_bridge/fetch121neo.py && tools/java_bridge/build121neo.sh

# 1.20.1
python3 -I tools/java_bridge/fetch120.py && tools/java_bridge/build120.sh
python3 -I tools/java_bridge/fetch120forge.py && tools/java_bridge/build120forge.sh   # Forge

# 1.7.10
python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh
```

Re-run the `build*` scripts whenever anything under `crates/horizon-jvm/java/` changes, and build
the game with them: jars and game of different builds may not fit.

**3. Put the mods where each bridge looks.** The folders sit in your game folder: the directory
you run the game from, or whatever you pass to `--game-dir`:

```
mods/ or mods-unsorted/    any of them: sorted into the folders below at start
mods-java/                 Fabric 26.3 jars
mods-java-neoforge-1.21.1/ NeoForge 1.21.1 jars
mods-java-fabric-1.21.1/   Fabric 1.21.1 jars
mods-java-1.20.1/          Fabric 1.20.1 jars
mods-java-forge-1.20.1/    Forge 1.20.1 jars
mods-java-1.7.10/          Forge 1.7.10 jars
```

Put each mod's **dependencies** in beside it, exactly as you would for a normal install: Fabric
API for that version, and anything the mod lists (Fabric Language Kotlin, Architectury, Balm…).
Libraries bundled *inside* a mod's jar are found on their own; you don't unpack anything.
An empty folder, or a missing one, simply means that runtime starts nothing.

**4. Build and play.** The game is the `horizon-client` binary of the `horizon-game` package;
the bridges are features of the `horizon-client` library:

```sh
HORIZON_JAVA_MODS=1 cargo run --profile fast -p horizon-game --bin horizon-client \
  --features horizon-client/java-mods-dev,horizon-client/java-mods-120,horizon-client/java-mods-121,horizon-client/java-mods-1710 -- \
  --resources .local/horizon-client/26.3 --world MyWorld
```

- `java-mods-dev` with `HORIZON_JAVA_MODS=1` runs the 26.3 mods from `mods-java/` (without the
  variable, a source build leaves them to the launcher); the others need no
  variable. Drop the features you don't want (`java-mods-121` and `java-mods-1710` include
  `java-mods-120`); with none, it is plain Horizon.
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
cached in `.horizon-cache/mod-content`; later starts with the same jars reuse it. The mods' own
code boots in the background, and the game says so for each version:

```
1.20.1 mods: their code isn't running yet (it starts in the background)
1.20.1 mods: their code runs
```

Clicks on those mods' blocks do nothing until the second line appears. The conversion
redoes itself when the jars change, or when a new Skyline changes its format.

- `--dark-guis` makes every window dark, the mods' too; `--old-exploits` brings back string and
  tripwire duplication as up to 1.21.1. `horizon-client --help` lists every option.
- `HORIZON_MORE_SPRITE_ARRAYS=1` makes room for the textures of a very big pack, and
  `HORIZON_RUNTIME_HEAP=6G` sets the memory of each mod JVM.

The long version, with the tests and what to do when a fix seems to do nothing, is
**[docs/skyline-dev.md](docs/skyline-dev.md)**.

**When something goes wrong.** `HORIZON_120_TRACE=1` turns on the tracing of the 1.20.1 and 1.21.1 bridges: what
it routed, what the mods answered, what shape they gave a block; `HORIZON_120_TIMING=1` prints
how long the game waits on the runtimes. `HORIZON_PROFILE=$PWD/prof` records a profile of the
run (add `HORIZON_GPU_PASS_DETAIL=1` for the GPU's passes), read with `horizon-perf`. Delete
`.horizon-cache/mod-content` to force the conversion to run again. Report a bug with the mod
list and the full log.


## What works

What was seen working with 1.21.1, 1.20.1 and 1.7.10 mods, mod by mod, is the table in [docs/skyline-roadmap.md](docs/skyline-roadmap.md#what-was-seen).

**With 26.3 mods:** of the 60 most-downloaded, **39 work**, 4 renderer replacements are left out on purpose (Horizon has its own renderer), 16 play with one feature missing and 1 stops the game ([the survey](docs/java-bridge-survey.md)). An 81-jar pack (166 mods) plays on a real PC.

| Area | Status |
|---|---|
| Loading | ✅ 81- to 107-jar packs start (up to 265 mods, 20,000+ recipes); content made once per set of jars, Java's classes cached between runs |
| Blocks, items, recipes, creative tabs | ✅ placed mod blocks show at once; a modpack's bundled resource packs are picked up |
| Machines and their screens | ✅ Farmer's Delight (pot, stove, cutting board, meals), Tom's Storage, Energized Power, CC: Tweaked, XNet, BuildCraft; Horizon's hoppers and droppers fill and empty mod blocks |
| Mods' fluids | ✅ drawn with their own textures, flow by the mod's own code |
| JEI, REI, Jade, AppleSkin, tooltips | ✅ JEI's and REI's lists, search and recipes, per player. Horizon's own Just Enough Items is built in too, and lists every bridge's items |
| Maps | ✅ Xaero's Minimap and World Map, XaeroPlus, JourneyMap, VoxelMap, MiniHUD |
| Mod mobs | ✅ Naturalist, Friends & Foes, Mutant Monsters, GeckoLib mobs; they fight Horizon's mobs and players both ways |
| Mod worldgen | ✅ Biomes O' Plenty, Terralith, Towns and Towers, Dungeons and Taverns, mods' own structure types and template overrides (The Sift); Tectonic's far terrain; skyblock and one-block worlds; mods' own dimensions (The Sift, Every Mining Dimension) |
| Mods that change vanilla behaviour (mixins) | ✅ Veinminer, Right Click Harvest, Carry On, Serene Seasons, Clumps |
| Player look | ✅ 3D Skin Layers |
| Multiplayer with mods | ✅ LAN and dedicated servers: each player's own maps, recipe viewers and mod settings |
| 26.3 mods in a launcher | ✅ with iaxivers' launcher: a **Fabric 26.3 mods (beta)** switch per instance and a **Java mods** tab (add, remove, which mods failed last game); fetches Java 25 after the Microsoft sign-in |
| Renderer replacements (Sodium, Iris) | ➖ not needed: Horizon has its own renderer, so they have nothing to replace |
| Known not working yet | 🐛 Flashback's recording, Chat Heads' heads, Litematica's overlay in the world; on LAN, the host's own REI list (each player running their mods' client, `HORIZON_JAVA_OWN_CLIENT=1`, is still opt-in). TACZ's guns fire and draw, still rough. Testers track mods on [their Trello](https://trello.com/b/2uhi4jkj) |
| Windows | ✅ builds and plays on Windows 11 (Windows support by [martipops](https://github.com/martipops)); macOS untested |


## How it works

- **Horizon owns the game.** Rust runs the world, ticks, mobs, physics, saving, networking and every frame.
- **Java runs only the mods.** A JVM loads the version's real loader, the mods and their mixins against that version's real Minecraft classes, and handles only what a mod changes; the result goes back into Horizon's world. Mods' screens and drawings are captured and drawn by Horizon's renderer.
- **Generic.** Fixes are made for every mod, not for one. In the 26.3 bridge a test fails if a mod's package name appears in its code; the older versions' bridges have a few hooks into Create's libraries and GraphLib.
- **Off by default.** A cargo feature for each version, and for 26.3 iaxivers' launcher has a switch per instance. Off, or with no jars, means no Java and no cost.

Details for developers: **[docs/java-bridge.md](docs/java-bridge.md)** (where everything is, the tick flow, 26.3 traps, the test tools). One-page overview: [docs/java-bridge-pitch.md](docs/java-bridge-pitch.md). Performance numbers: [docs/java-bridge-perf.md](docs/java-bridge-perf.md). NeoForge 26.3 is a prototype ([plan](docs/java-bridge-neoforge.md)).

**Tests:** `python3 tools/java_bridge/regress.py --jars <jars>` plays every scene that once worked, headless, with screenshots.

## The older versions

Mods for 1.21.1, 1.20.1 and 1.7.10 each run in a JVM of their own: that version's real client, its
real loader and the mods' own jars. The server, level and player list they reach through are hollow,
redirected to Horizon. A mod believes it is at home in its version while its world is Horizon's 26.3
one, with block states, items and NBT translated both ways.

- **1.21.1** (NeoForge, Fabric): blocks, items, machines, screens, mobs, fluids, networking, HUD,
  keys, recipes, dimensions, biomes and structures. Create runs whole factories and trains. Not yet:
  Xaero's maps, and mods that build their biomes with wover (Better End, Better Nether: their blocks
  work). [docs/java-bridge-121.md](docs/java-bridge-121.md)
- **1.20.1** (Fabric, Forge): the same parts, a little less tried.
  [docs/java-bridge-120.md](docs/java-bridge-120.md),
  [docs/java-bridge-120-forge.md](docs/java-bridge-120-forge.md)
- **1.7.10** (Forge): blocks, machines, screens, mobs, quests and Middle-earth of the two mods it was
  made with. Other 1.7.10 mods are untried. [docs/java-bridge-1710.md](docs/java-bridge-1710.md)

What the fork is for and how the bridges fit together is in **[docs/skyline.md](docs/skyline.md)**.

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
  other versions' bridges are built on too. It is being brought into Horizon's main repository:
  [design note (#10216)](https://github.com/horizon-rust/horizon/pull/10216).

Skyline adds the 1.20.1, 1.21.1 and 1.7.10 bridges. Who wrote which part, and the licences of everything the
bridges load: [NOTICE.md](NOTICE.md).

## Licence

LGPL-3.0-or-later, like Horizon since it moved from MIT ([LICENSE](LICENSE); the GPL text
it builds on is in [LICENSES/](LICENSES)). Code that came under MIT keeps its notice. Mods keep their own licences and are never included: you bring the jars you downloaded.
No Minecraft code, assets or data are in this repository, and none may be added.
