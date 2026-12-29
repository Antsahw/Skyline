# Horizon

> **You are in Skyline**, a fork that runs real Java mods inside Horizon: mods for 26.3 (Fabric),
> 1.21.1 (NeoForge, Fabric), 1.20.1 (Fabric, Forge) and 1.7.10 (Forge), all unmodified. **Read
> [docs/skyline.md](docs/skyline.md) first** — what the fork is for, how the bridges work,
> the mistakes that cost days, and where to start. Who wrote which part, and what may never be
> committed: [NOTICE.md](NOTICE.md). The rest of this page is Horizon's own map, and still holds.

Minecraft: Java Edition 26.3 rewritten in Rust (wgpu). Vanilla is the specification wherever it has the
feature; performance work may differ inside as long as it stays compatible with vanilla
([CONTRIBUTING.md](CONTRIBUTING.md#when-it-doesnt-have-to-be-11)). Read [CONTRIBUTING.md](CONTRIBUTING.md) once;
this page tells you where things are.
Feature → files → harness for the most-changed areas: [docs/architecture.md](docs/architecture.md).

**Skyline's branch `multiversion` carries all the bridges**: the 26.3 one (crates `horizon-jvm`,
`game/java/java_*.rs`, `game/java/java_server.rs`) and the older versions' (`horizon-jvm-remote`,
`game/java/java_mods_{120,121,1710}.rs`). Working on the 26.3 side? Read
[docs/java-bridge.md](docs/java-bridge.md) first: where everything is, the tick flow, 26.3 facts
that cost time, and `tools/java_bridge/` to test headless with screenshots. The others:
[1.21.1](docs/java-bridge-121.md), [1.20.1](docs/java-bridge-120.md), [1.7.10](docs/java-bridge-1710.md).

## Rules that bite

- **Never commit Mojang's files**: game jars, assets, decompiled source, prepared resources (`.local/`).
  `tools/check_public_tree.py` rejects them; `git config core.hooksPath .githooks` runs it on commit.
- **Keep your runs away from real player data.** Any game or launcher you start gets fresh `mktemp -d`
  folders in `HORIZON_HOME` (logs, crash reports, telemetry consent, recordings; not saves), `HORIZON_LAUNCHER_HOME`, `XDG_DATA_HOME` and
  `XDG_CONFIG_HOME`, plus `HORIZON_LAUNCHER_NO_SELF_UPDATE=1` and `HORIZON_NO_AUDIO=1`. Saves, `options.txt` and
  caches go in the game folder, by default the working directory: start the game from a scratch folder with
  `--game-dir` pointing at it, or they land in the repo root, hidden by `.gitignore`. For the
  launcher, `HORIZON_LAUNCHER_TRASH`, `HORIZON_LAUNCHER_CLIPBOARD` and `HORIZON_LAUNCHER_DESKTOP` pointing into the scratch home. Never write to
  `~/.local/share/{applications,horizon,horizon-launcher}` or `~/.local/bin`.
- **Mark what an agent posts.** A PR body starts with a line naming the person whose agent opened it and
  the tool: `> 🤖 Opened by <login>'s AI agent (<tool, model>), not by <login> personally.`, where `<login>`
  is the GitHub account the PR is opened from (`gh api user --jq .login`). Issues say "Filed by", reviews
  "Review by". Every comment starts with `🤖 Agent:`. **Write only as the person you work for**: never as
  Ludovic (`ludovic111`) or iaxivers, whose names appear on this page and throughout the history.
- **Attribution.** Commits end with a `Co-Authored-By:` line for the agent that wrote them, and PR bodies
  with that agent's own "Generated with" line. Example, Ludovic's agents (Claude Code on `ludovic111`):
  first line `> 🤖 Opened by Ludovic's AI agent (Claude), not by Ludovic himself.`, commits
  `Co-Authored-By: Claude <model> <noreply@anthropic.com>`, last line
  `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- **Layers** ([docs/layers.md](docs/layers.md)): engine uses engine; platform uses engine and platform; Horizon (its extras,
  cosmetics, shop, telemetry, launcher) uses platform and Horizon only, never the engine: it moves to its own repository
  later. `tools/check_layers.py` checks it. New Horizon code goes behind `horizon-extras`; built-in addresses go in
  `horizon-addresses`.
- Everything players run is Rust, **except the Java mod bridges**: the JVM that runs Fabric mods,
  and the bridges' own Java glue in `crates/horizon-jvm/java/` (kept as thin as it can be).
  Horizon's own behaviour never moves into Java. Python only for dev tools and harness drivers in
  `tools/`.
- Horizon-only features follow [docs/design-system.md](docs/design-system.md) and are off by default where
  they would change the vanilla look.
- PRs under ~3000 lines of code (docs, test files, inline test modules and moved lines don't count:
  [CONTRIBUTING.md](CONTRIBUTING.md#pull-requests)). Labels: `feature` (players get something new), `skip-release`
  (they see no change), none for a fix. Agents never add `release-now`: the maintainer decides it. Merges ship in batches of 5, or after
  6 hours (the launcher: 1 hour) ([docs/release-flow.md](docs/release-flow.md)).
- **No hardcoded user-facing strings.** Keep UI translation-ready from the start. In the launcher (`launcher/`), wrap visible text with `tr("...")` or `trf("... {arg} ...", &[("arg", &val)])` from `crate::i18n` instead of raw string literals or `format!`. In the game, use translation keys (`Text::tr`, `lang::get`), never hardcoded English strings.
- **Horizon's own process does not run here.** This fork has no CI, no release train, no issue
  claiming (`/claim`), no label bots and no trusted reviewers: those workflows were Horizon's and
  are gone. Pages under `docs/` that describe them -- [release-flow.md](docs/release-flow.md),
  [ci-runners.md](docs/ci-runners.md), [parity-workflow.md](docs/parity-workflow.md),
  [security.md](docs/security.md), [versioning.md](docs/versioning.md), and
  [CONTRIBUTING.md](CONTRIBUTING.md) -- are kept because they explain how upstream works and why
  the code is shaped as it is. Read them as Horizon's, not as instructions for this repository.
  Testing here is local: [docs/skyline-dev.md](docs/skyline-dev.md).
- **Controllers reach what registers.** Draw controls with a registering helper (`ui::button`, `settings_shell::foot_button`); `graphics_style::button` and `screen_draw::button` only paint, and registering one part of a screen ends its crosshair, so register all of it.
- **Render passes keep HDR's light.** A pass that reads, filters or redraws the world's picture (upscaling,
  anti-aliasing, sharpening, frame generation, post effects, captures) follows [docs/hdr-passes.md](docs/hdr-passes.md).
- **Machine translations stay unreviewed.** `tools/lang_review/` records only text a person who speaks the language
  wrote or checked; never `lang_coverage.py --mark-reviewed` machine text ([docs/translations.md](docs/translations.md)).

- **Check for duplicate work first:** inspect linked PRs, run `gh pr list --state open --search "<issue number, function or file name>"`, then `/claim`.
- **Locate before reading:** use [docs/architecture.md](docs/architecture.md) and `python3 tools/port_ledger.py where Class.method`; read only changed functions and callers.
- **Compile cheaply:** run `cargo check -p <crate>` while editing; run clippy, fmt, and tests once at the end via `tools/pr_ready.py`. Never run `cargo clippy -p horizon-client` or `cargo build -p horizon-client` after every edit; build the game only when running it.
- **Don't poll:** background long commands or wait once; never use `sleep` or `until grep` loops on builds, harnesses, or CI.
- **Don't take the person's screen:** agent runs use `--offscreen` (no window, no pointer grab) or a `--control` window, which stays unfocused until they click it; a visible pointer-grabbing window (`--show`) only when they asked to look.
- **Unrelated CI failures:** if `verify` fails in a test your change cannot reach, note it in the PR and move on.
- **Stay with your PR:** after opening or pushing, monitor it until CI passes and CodeRabbit's initial review comments are addressed (fixed, or answered and resolved); don't hand off a red or unreviewed PR.
- **CodeRabbit reviews are advice:** fix valid findings, reply once with the reason and resolve wrong ones; missing/rate-limited reviews block nothing.
- **Unsure about a rule?** Pick the reading that lets you finish, state it in the PR, and don't stop or reverse mid-task.

## Tests

- Test observable behavior, not docs, comments, or source text (except machine-consumed contracts).
- Use independent expected values or a vanilla oracle; never derive answers from code under test.
- Test outcomes, not stub calls; use mocks only to isolate behavior.
- Skip tests for trivial constants/derives/getters or behavior already covered elsewhere.
- One test per changed behaviour; none for refactors or file moves; no harness where vanilla lacks a comparator.
- Put new `#[ignore = "daily"]` tests in a focused `tools/ci/ignored-tests/<area>.txt`, not the giant shared lists.
- Avoid pinning implementation details; speed up slow tests without dropping cases or weakening coverage.
- In review, ask for a test only to catch a real regression, and flag tests breaking these rules.
- Never delete parity harnesses or tests that pin vanilla behavior.

## Crates

Game workspace (root `Cargo.toml`); `launcher/` and `crates/horizon-telemetry-server` are separate workspaces.

| Crate | Owns |
|---|---|
| `horizon-client` | Gameplay library (`src/lib.rs`: `game.rs` + `game/`, `entry.rs`) and thin executable (`src/main.rs`). Also the dedicated server (`--dedicated`). Re-exports `horizon-client-lib` for existing mod paths. |
| `horizon-client-lib` | Reusable client systems, `horizon-ctl`, probes and their tests. Its manifest points to the existing sources under `crates/horizon-client/`; the library root is `src/client_lib.rs`. It never depends on gameplay. |
| `horizon-gameplay` | Vanilla's logical side, what the server jar holds (common code included), moved out of `horizon-client` module by module. Engine layer, not yet portable: `portable.pending` lets it take `horizon-client-lib` until the types it needs move down. No dependency on `horizon-client-gameplay` |
| `horizon-client-gameplay` | Client-only gameplay moved out of `horizon-client`: depends on `horizon-client-lib` and portable crates, never on `horizon-gameplay`. Engine layer, desktop |
| `horizon-items` | Blocks and items below gameplay: `blocks.rs` (block facts), `items.rs`, `item_data.rs` (components), `enchant.rs`, `cooldowns.rs`, `bundle.rs`, `item_nbt.rs`. Re-exported as `horizon_client::items`... |
| `horizon-command` | Command parsing (Brigadier): the vanilla tree, argument types, selectors, suggestions, the tree's network form. Re-exported as `horizon_client::command` |
| `horizon-client-core` | The client lib's bottom layer: `text.rs`, `lang.rs`, `snbt.rs`, `nbt_path.rs`, `component.rs`, `scoreboard.rs`, `bossbar.rs`, `gamerules.rs`, `block_entity_nbt.rs`, registry/particle/sound tables. Re-exported under the old paths (`horizon_client::text`...) |
| `horizon-client-input` | Key bindings and key names, toggle keys, mouse options, controller settings and glyphs, the clipboard, window options (`keybinds.rs`, `gamepad.rs`, `mouse.rs`, `window.rs`...). Re-exported under the old paths |
| `horizon-client-render` | The client's world data, rendering and screens (chunks, meshing, light, streaming, `gfx`, HUD, menus, settings), modules that horizon-client re-exports under the same paths. Nothing in it reaches gameplay |
| `horizon-world` | Vanilla world data with no gameplay loop: NBT, regions, chunks, `datafix/`, `worldgen/`, `level/` (server-side block behaviour, ticks, redstone), entity physics, items, effects, food, damage |
| `horizon-core` | Simulation primitives: Java `Random`s, `jmath` (HotSpot-exact `Math`), positions, noise, density, paletted storage, `version.rs` (the pinned version) |
| `horizon-protocol` | Network protocol 777: codecs, framing, encryption, `packets/{handshake,status,login,configuration,play}.rs`, `entity_data.rs` |
| `horizon-assets` | Resource decoding: block-state and item models, baking, atlases |
| `horizon-prepare` | Builds `.local/horizon-client/26.3` from the player's own Minecraft install (runs the Java exporters) |
| `horizon-server` | `horizon-server`: `server.toml`, CLI, supervisor of the headless game ([docs/hosting.md](docs/hosting.md)) |
| `horizon-server-files` | `server.properties`, eula, ops/whitelist/bans, usercache |
| `horizon-anticheat` | The dedicated server's anticheat, off by default: `[anticheat]` settings, violation levels, the checks' rules; the hub runs them (`lan/anticheat.rs`) ([docs/anticheat.md](docs/anticheat.md)) |
| `horizon-cosmetics` | Cosmetic items Horizon clients draw on players (off by default): the item format, bones and animations ([docs/cosmetics.md](docs/cosmetics.md)) |
| `horizon-jvm`, `horizon-jvm-remote` | Skyline's Java mod bridges: 26.3 in the game's process; 1.21.1, 1.20.1 and 1.7.10 in JVMs of their own. The Java side of all is `crates/horizon-jvm/java/` |
| `horizon-addresses` | Every built-in address of an outside service vanilla doesn't contact (Horizon layer; [docs/layers.md](docs/layers.md#built-in-addresses)) |
| `horizon-friends`, `horizon-relay` | Play with Friends: invite codes, encrypted tunnel, the relay ([docs/play-with-friends.md](docs/play-with-friends.md)) |
| `horizon-mods`, `cargo-horizon-mod` | Content mods (`.hmod`: manifest, content fence, no code), the registry index and `.hpack`, and `cargo horizon-mod` (`new`, `build`, `run`, `check`, `registry`) ([docs/mods.md](docs/mods.md)). Code mods are native, built by the launcher ([docs/native-mods.md](docs/native-mods.md)) |
| `horizon-port-pack` | Porting Java modpacks ([docs/modpacks.md](docs/modpacks.md)) |
| `horizon-optifine` | OptiFine-format pack files below every feature that reads them: `.properties`, the name/range/block matchers, paths and `optifine/` folders, and custom entity models (`cem/`: `.jem`/`.jpm` parsing and baking) |
| `horizon-polytone` | Polytone-format pack files (`assets/*/polytone/`), read clean-room from the public wiki: targets, biome and dimension modifiers and their environment attribute layers (#11486) |
| `horizon-shader-api` | Horizon's own WGSL shader packs ([docs/api/shaders.md](docs/api/shaders.md)): `horizon-shaders.toml`, the `.hshader` package; shared by the game, the launcher and the registry |
| `horizon-shaders` | Shader packs (the `shaders/` folder format), rebuilt clean-room from a written spec of the format; no wgpu |
| `horizon-theme` | Design tokens and fonts for the launcher, the game's own menus and the website |
| `horizon-perf-format` | The `.hzperf` capture contract ([docs/perf-platform.md](docs/perf-platform.md) §3): `proto/horizon/perf/v1/capture.proto`, its generated types, the gzip writer and its thread. No Horizon dependencies; nothing in the game reads a capture |
| `horizon-telemetry`, `horizon-telemetry-server`, `horizon-bench` | Opt-in data collection, its ingest server, the benchmark report format |
| `horizon-system` | The machine the game runs on (OS, CPU, memory, drive, power, GPU maker and memory), for the crash report, the renderer's GPU info and telemetry |
| `horizon-platform` | The platform's public API: what the Horizon layer may use of the engine ([docs/layers.md](docs/layers.md)); re-exports `horizon-system` today |
| `horizon-hooks`, `horizon-game`, `horizon-official`, `horizon-heartbeat` | The layer seam: the engine's hooks for crates above it, the game an executable starts, the official executable (shipped as `horizon-client`) that registers Horizon's in-game parts, the first of them ([docs/layers.md](docs/layers.md#how-a-horizon-crate-plugs-in)) |
| `horizon-dualsense`, `horizon-threads`, `horizon-release-sign`, `horizon-bots`, `xtask` | DualSense and Xbox One output, thread priorities, signed release checksums, load-test bots, repo tasks |
| `launcher/` | GPUI launcher: `main.rs` (UI), `backend.rs` (installs, updates), `cli.rs`, `mcp.rs`, `*_page.rs` |

Other top-level folders: `tools/` (harnesses and dev scripts), `tests/` (Python unit tests: `python3 -m
unittest discover -s tests`), `mods/horizon/src/test/java/dev/horizonlab/parity/` (Java oracles),
`docs/`. The website (playhorizon.dev) is the private horizon-rust/horizon-site: its build
reads `README.md`, `launcher/links.json`, `docs/api/`, `roadmap/roadmap.json` and `crates/horizon-theme/tokens.css` from main.

## Write tests with signal

- Test observable behavior, not words in docs, comments or source. Keep checks for machine-consumed contracts.
- Use independent expected values or a vanilla oracle; do not derive the answer from the code under test.
- Test outcomes, not only calls to stubs. Use mocks to isolate behavior, not as the behavior itself.
- Skip tests of trivial constants, derives and getters, or behavior already covered by another test.
- One test per changed behaviour is enough. A refactor or a move that changes no behaviour gets no new test.
- In review, ask for a missing test only when it would catch a real regression, and flag a new test that breaks
  these rules.
- Avoid pinning implementation details; a harmless refactor should not break a behavior test.
- Make slow tests faster without removing cases or weakening their coverage.
- Never delete parity harnesses or tests that pin vanilla behaviour: they are the spec.

## Build and test fast

```sh
cargo check -p <crate>
python3 tools/pr_ready.py                  # fmt, clippy -D warnings, touched crates' tests; paste block in PR
python3 tools/pr_ready.py --harnesses      # also run affected harnesses
cargo test -p horizon-client -p horizon-client-lib --lib --bins --tests   # skips examples; run --doc separately
cargo test -p horizon-client-lib --lib mod_content::tests:: -- --ignored   # run when mod content/assets/blocks/items change
cargo build --profile fast -p horizon-game # optimized quick-link build for play or lan_e2e
python3 tools/parity.py --changed origin/main
python3 tools/parity.py --changed-files paths.txt --list
python3 tools/parity.py mob_ai sculk
python3 tools/lan_e2e.py --check chest
python3 tools/agent_control_e2e.py
python3 tools/lang_coverage.py --summary
python3 tools/lang_coverage.py --summary --show-keys
```

- Hosted try run: `gh workflow run checks --ref <branch>` (`-f windows=true` for Win x64: [docs/ci-runners.md](docs/ci-runners.md#try-runs)).
- Harnesses/game require prepared `.local/` data ([docs/parity-workflow.md](docs/parity-workflow.md)); probes build to `.local/parity-target/` (`lab.cargo_target()`, never `target/`).
- Harness = `tools/test_<name>_parity.py` + `mods/horizon/src/test/java/dev/horizonlab/parity/Vanilla*Oracle.java` + `crates/<crate>/examples/<name>_{probe,fixture}.rs` (or game binary fixture env var).
- Native mods: `horizon-launcher settings native-profile dev` (~6× faster mod rebuilds; use `performance` for play/releases: [docs/native-mods.md](docs/native-mods.md)).
- Linux deps: `libasound2-dev libudev-dev`; `--no-default-features` drops audio, controllers, `discord`, `friends`, `heartbeat` (server build).
- Drive the game ([docs/horizon-ctl-commands.md](docs/horizon-ctl-commands.md)): `target/fast/horizon-ctl --socket $PWD/ctl.sock launch --world W --creative --offscreen --wait --resources $PWD/.local/horizon-client/26.3`, then `horizon-ctl --socket … state|keys|turn|command|screenshot|quit`.

## Vanilla reference

- Start parity work from `python3 tools/port_ledger.py issue N` (`where Class.method`, `what file:line`), and run `check --base origin/main` before the PR ([.claude/skills/vanilla-parity/SKILL.md](.claude/skills/vanilla-parity/SKILL.md), [docs/port-ledger.md](docs/port-ledger.md)).
- Decompiled sources: `.local/minecraft/26.3/sources/{client,server}/` (`python3 tools/lab.py decompile`).
- Bytecode queries: `python3 tools/rea_vanilla.py method net.minecraft.world.level.block.DispenserBlock dispenseFrom` ([docs/parity-workflow.md](docs/parity-workflow.md#reading-vanilla)).
- Oracle runs are cached by `tools/parity_shim.py`; pass `--fresh` to rerun.
- Mirror vanilla `Math` with `horizon_core::jmath` and RNG with `horizon_core::random` in vanilla draw order (perf PRs may reorder only where unobservable and documented in PR: [CONTRIBUTING.md](CONTRIBUTING.md#when-it-doesnt-have-to-be-11)).

## Docs

[CONTRIBUTING.md](CONTRIBUTING.md) · [docs/architecture.md](docs/architecture.md) · [docs/parity-workflow.md](docs/parity-workflow.md) · [docs/native-client.md](docs/native-client.md) · [docs/server-levels.md](docs/server-levels.md) · [docs/rust-parity.md](docs/rust-parity.md) · [docs/known-issues.md](docs/known-issues.md) · [docs/release-flow.md](docs/release-flow.md) · [docs/README.md](docs/README.md)
