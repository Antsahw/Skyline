# Building, running and testing Skyline

The [README](../README.md) has the short path: build the game, put jars in the folders, play.
This page is the long one — the launcher, all mod sets together, and the tests — for anyone
working *on* the bridges rather than playing with them.

The launcher can play the build you make here, with every mod folder: [section 5](#5-the-launcher).

## What you need

| | |
|---|---|
| Rust | stable, with the repo's toolchain |
| Java | **a JDK 25**, not a runtime — the bridges compile Java; plus a **Java 21 or 17** for the Forge 1.20.1 runtime (`/usr/lib/jvm/…`, or `HORIZON_FORGE_JAVA_HOME`) |
| Python | 3, for the fetch scripts |
| Linux packages | `libasound2-dev libudev-dev` (Fedora: `alsa-lib-devel systemd-devel`, and `java-25-openjdk-devel`) |
| Minecraft | your own copy of Java Edition, played once in the official launcher |
| Disk, RAM | ~30 GB for a full build and the caches; 16 GB of RAM, 32 GB for a big modpack (a JVM for each version with mods, beside the game) |

Point `JAVA_HOME` (or `HORIZON_JAVA_HOME`) at the JDK if it isn't your default.

## 1. Resources from your own install

Nothing in the repository contains Mojang's files, so the first step reads them off your
machine. This is also what the error `manifest.json is missing: prepare with --prepare first`
is asking for:

```sh
cargo run --release -p horizon-prepare -- --prepare      # -> .local/horizon-client/26.3
cargo run --release -p horizon-prepare -- sounds         # optional, not part of --prepare
```

Run `--prepare` again after an upstream sync: a newer game that needs data the old prepare
didn't write stops with `… Missing: re-run horizon-prepare`.

## 2. The older versions' runtimes

### 1.20.1

Each older version's own game jar comes from a Minecraft launcher on this computer that has run it once
(`own_minecraft.py`; another folder: `HORIZON_MINECRAFT_DIRS`). The scripts stop when there is none.

Only needed for 1.20.1 mods. Downloads the Fabric stack, Mojang's libraries and Forge 47.4 into `~/.cache/horizon-120` (`HORIZON_120_CACHE`) — outside the
repository:

```sh
python3 -I tools/java_bridge/fetch120.py                 # client + Fabric
python3 -I tools/java_bridge/fetch120forge.py            # Forge, only for Forge mods
tools/java_bridge/build120.sh                            # the bridge's Fabric jar
tools/java_bridge/build120forge.sh                       # the bridge's Forge jar
```

### 1.21.1 and 1.7.10

Into `~/.cache/horizon-121` and `~/.cache/horizon-1710`. NeoForge needs the Fabric files first:

```sh
python3 -I tools/java_bridge/fetch120.py --runtime fabric121 && tools/java_bridge/build121.sh
python3 -I tools/java_bridge/fetch121neo.py && tools/java_bridge/build121neo.sh
python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh
```

The `build*.sh` scripts compile the bridges' own Java side (`crates/horizon-jvm/java/platform*/`). Don't
run them while a game with those mods runs: it has the jars open.
**Re-run them after any change under `crates/horizon-jvm/java/`** — a Rust-only rebuild will
happily run yesterday's Java and the symptom looks like your fix doing nothing.

## 3. Build the game

The game is the `horizon-client` binary of the **`horizon-game`** package; the bridges are
features of the `horizon-client` library, named through it:

```sh
cargo build --profile fast -p horizon-game --bin horizon-client \
  --features horizon-client/java-mods-dev,horizon-client/java-mods-120,horizon-client/java-mods-121,horizon-client/java-mods-1710
```

`-p horizon-client` alone builds the library and no binary: `target/fast/horizon-client` then
stays an older build. Drop the features of the versions you don't want. `--profile fast` is optimised and links quickly: it is
what to play on. Plain `--release` is slower to link for no gameplay gain; `--debug` is far too
slow to play.

The 26.3 bridge (`horizon-jvm`, JNI) needs a JDK to build. Just Enough Items is part of the game; no
native build is needed for it.

## 4. Mods, all versions at once

Folders in the game folder — where you run the binary, or `--game-dir`:

```
mods-java/                 Fabric 26.3 jars
mods-java-neoforge-1.21.1/ NeoForge 1.21.1 jars
mods-java-fabric-1.21.1/   Fabric 1.21.1 jars
mods-java-1.20.1/          Fabric 1.20.1 jars
mods-java-forge-1.20.1/    Forge 1.20.1 jars
mods-java-1.7.10/          Forge 1.7.10 jars
```

Each folder needs that version's dependencies beside the mod, exactly as a normal install
would: Fabric API for *that* version, plus whatever the mod lists (Fabric Language Kotlin and
so on). Libraries bundled inside a mod's jar are found on their own. A missing or empty folder
means that bridge starts nothing — which is also how you turn one side off without rebuilding.

```sh
./target/fast/horizon-client --resources .local/horizon-client/26.3 --world MyWorld
```

The first start with a new set of jars converts them into content Horizon can load. That takes
a few minutes per side and is cached in `.horizon-cache/mod-content`, keyed by the jars; later
starts reuse it. All bridges' content goes into **one** root, so mods of different
versions can hold blocks in the same world.

Each older version's runtime then boots in the background, and says so:

```
1.20.1 mods: their code isn't running yet (it starts in the background)
1.20.1 mods: their code runs
```

Clicking such a mod's block before that second line does nothing.

### The 26.3 mods without the launcher

Started by hand, a `java-mods` build plays without its 26.3 mods and says to use the launcher.
That is the 26.3 bridge's ownership check (iaxivers'): before it downloads Fabric and runs mods
on your Minecraft jar, the game asks Mojang's services whether the signed-in account owns
Minecraft: Java Edition, and only the launcher can hand it that sign-in.

The older versions' mods ask for less (`gate::older_versions`, `java_mods_120/owner.rs`): the account the launcher
started the game with, whichever launcher, must own the game. The answer is remembered for 30 days in
`~/.cache/horizon-owner/confirmed.json` (no token), so starting by hand or offline works after one start from the
launcher. Dedicated servers and `java-mods-dev` builds aren't asked.

For your own testing, build with `java-mods-dev` instead (everything `java-mods` has, plus a
developer's switch) and turn the switch on:

```sh
HORIZON_JAVA_MODS=1 cargo run --profile fast -p horizon-game --bin horizon-client \
    --features horizon-client/java-mods-dev,horizon-client/java-mods-120,horizon-client/java-mods-121,horizon-client/java-mods-1710 -- \
    --resources .local/horizon-client/26.3 --world MyWorld
```

Never hand out a `java-mods-dev` build: the check is how the fork keeps Mojang's game for its
owners, and release builds don't have the switch at all.

## 5. The launcher

`install.sh` puts the build in Horizon's official launcher, which has the Microsoft sign-in. This repository has no
launcher of its own (it was removed on 2026-12-29: without a registered Microsoft app it couldn't sign anyone in).
What the script relies on:

- The player downloads the launcher; the script only takes the file (`--launcher`, or from Downloads) and uses it
  unchanged. It must not download it: the launcher holds Horizon's Microsoft app ID, and
  [forking.md](forking.md) has the rule. Whether Horizon is fine with this use has not been asked yet.
- The version the README links and `LAUNCHER_VERSION` names is 0.2.113 of 2026-12-22, the nearest still published
  to the Horizon commit Skyline is on (2026-12-19). Another one gets a note. It runs with
  `HORIZON_LAUNCHER_NO_SELF_UPDATE=1` and homes of its own under `~/.local/share/skyline`.
- The game is built with `java-mods`, never `java-mods-dev`.
- The program goes to `/opt/skyline` and its start script to `/usr/local/bin/horizon-launcher`, where other
  launchers look for it; `--user` keeps both in the home folder. `SKYLINE_ROOT=DIR` stands in for `/` to try that part.
- Horizon's newer builds are for a later Minecraft and it offers none for 26.3 any more, so the script makes a
  stand-in version from this checkout, imports the game onto it (`import-build`) and removes the stand-in.
- The prepared files must be in the stand-in before the import: the launcher registers what it imports, and the
  game refuses to start from files that aren't registered.
- The game's arguments go through the instance's wrapper, as that launcher has no field for them.

After an upstream sync, pick the launcher nearest to the new commit and change `LAUNCHER_VERSION` and the README's link.

**In a sandbox around the game** (Pandora's "Sandbox game and Java processes") the launcher's folder and `/dev/null`
may be out of reach. The game then leaves the launcher's leases to the launcher outside (`acquire_standalone`), and
the runtimes' JVMs start with a closed pipe for input. Checked on 2026-12-29 with Pandora 5.2.3's Flatpak: the game, and
Fabric and NeoForge 1.21.1 mods on a dedicated server. `~/.cache/horizon-owner` isn't writable there, so the older
versions' mods ask Mojang at each start.

The 26.3 mods need the launcher to vouch for the account (section 4): the official one can't, so with it only the
older versions' mods run. All of its commands: [launcher-commands.md](launcher-commands.md); iaxivers' own launcher
for 26.3 mods: [java-bridge-beta.md](java-bridge-beta.md).

## 6. Tests

**1.20.1 — boots a real JVM with real jars.** This is the one to run while working on the
1.20.1 bridge:

```sh
HORIZON_120_MODS=/path/to/your/1.20.1/jars \
  cargo test --profile fast -p horizon-jvm-remote --test boot120
```

With no `HORIZON_120_MODS` the mod-specific cases are skipped and you are testing vanilla
behaviour only — a run that passes without your jars has not tested your mod.

**The other runtimes**, the same way: `boot121` (`HORIZON_121_MODS`), `neoforge121` (`HORIZON_NEO_MODS`, a
folder with Create in it), `forge120`, `forge1710` (`HORIZON_1710_MODS`). They take several GB each: one
after another.

**1.20.1 without Rust** — the runtime alone, hidden, writing a report of what loaded:

```sh
tools/java_bridge/run120.sh ~/jars/1.20.1 report.json
```

**26.3 — the regression run**, every scene that once worked, headless, checked by what the game
reports plus its screenshots:

```sh
python3 tools/java_bridge/regress.py --jars ~/hz-test/jars        # all
python3 tools/java_bridge/regress.py --jars ~/hz-test/jars pot    # one case
python3 tools/java_bridge/regress.py --list
```

**Horizon itself**, when you touch anything outside the bridges:

```sh
python3 tools/pr_ready.py --quick
```

**Before publishing anything**, the two guards that keep this repository legal:

```sh
python3 tools/check_public_tree.py                  # no Mojang files
python3 tools/java_bridge/check_no_fabric.py --tree # no Fabric/Mixin/ASM jars
```

## 7. When it misbehaves

- **`HORIZON_120_TRACE=1`** turns on the 1.20.1 and 1.21.1 bridges' tracing in a running game: which clicks
  it routed, what the mods answered, what shape they gave a block.
- **Delete `.horizon-cache/mod-content`** to force the content conversion to run again. A
  half-written cache from a crashed run looks like missing blocks and unknown ids.
- **Drive the game instead of playing it** when you need a repeatable check:
  `horizon-ctl --socket ctl.sock launch --world W --creative --offscreen --resources …`, then
  `state`, `give`, `interact X Y Z FACE`, `look-at X Y Z`, `looking-at`, `break X Y Z`.
  Commands: [horizon-ctl-commands.md](horizon-ctl-commands.md).
- **A fix that does nothing** is usually one of three things: the Java jar wasn't rebuilt
  (step 2), the content cache is stale, or the change is on the server side and never reaches
  the client. All three have cost a day here.

## Syncing with Horizon

Skyline was cut off from Horizon for a while (the first merge, in November 2026, was 10,834
commits and 197 conflicted files). Keep up with `tools/sync_upstream.sh`: it fetches upstream's
`main`, merges it into the `upstream-sync` branch, stops at conflicts, and when the merge is clean
runs the public-tree checks and clippy `-D warnings` for the three feature sets. It never pushes.
Then build the game once (section 3), try a 1.20.1 and a 26.3 mod,
and fast-forward `multiversion`.

What to look for after a merge, because the compiler does not always say:

- **Fragments of a patch far from their place.** A merge resolved with a fuzzy `patch` leaves
  lines at the end of a file or inside another function. Most stop the build; one that still
  compiles is worse. `python3 tools/java_bridge/hook_inventory.py multiversion` compares every
  `java_*` and `java120_*` call with the branch's: none may be fewer.
- **Upstream splitting a file.** `game.rs` was cut into dozens of files; Skyline's changes went
  to the new homes, and `Game`'s fields, `Options` and `Screen` lost nothing.
- **Our dimension types.** A mod's level is `Dim::Extra`; upstream's data-driven dimension types
  know only vanilla's, so `self.dim.vanilla()` stands in wherever upstream reads the dimension.
- **Quads.** Upstream's `ModelQuad` replaced `BakedQuad`; code-drawn models build `ModelQuad`.

## Where to read next

[skyline.md](skyline.md) for what the fork is and how the bridges work ·
[java-bridge.md](java-bridge.md) for the 26.3 side ·
[java-bridge-121.md](java-bridge-121.md), [java-bridge-120.md](java-bridge-120.md) and
[java-bridge-1710.md](java-bridge-1710.md) for the older versions ·
[../NOTICE.md](../NOTICE.md) for who wrote what and what may never be committed.
