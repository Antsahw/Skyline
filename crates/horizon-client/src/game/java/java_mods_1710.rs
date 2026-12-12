// game-module-cfg: feature = "java-mods-1710"
//! Forge 1.7.10 mods (docs/java-bridge-1710.md, phase 2 and 3): when `mods-java-1.7.10/` beside
//! `options.txt` holds jars, their blocks, items and recipes become content mods the game loads like
//! any other. The jars run unmodified in a JVM of their own (horizon-jvm-remote's `forge1710`),
//! which says what they register (`content1710`); the result is cached under the jars' stamp, and
//! the JVM is stopped once it is made.
//!
//! Needs, on this machine, `fetch1710.py`'s folder (`HORIZON_1710_CACHE`, default
//! `~/.cache/horizon-1710`) and `build1710.sh`'s platform jar in it. Without them the game says
//! which command to run and starts without the 1.7.10 mods.
//!
//! Not yet: their code running in Horizon's world (the world mirror, phase 3's second half), shapes
//! beyond full cubes (phase 4), screens (phase 5).

use horizon_jvm_remote::{content1710, forge1710};
use horizon_world::registry::BlockStateId;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// The running Forge 1.7.10 with the mods' world (once it is up).
static RUNTIME: Mutex<Option<forge1710::Runtime1710>> = Mutex::new(None);

/// A portal the One Ring opened: in level `dim` at `at`, to level `to` (Middle-earth's spawn), or, for the portal back,
/// to the place `back` names.
#[derive(Clone)]
struct Portal {
    dim: String,
    at: [f64; 3],
    to: String,
    back: Option<(String, [f64; 3])>,
}
static PORTALS: Mutex<Vec<Portal>> = Mutex::new(Vec::new());
static PORTALS_OF: Mutex<Option<PathBuf>> = Mutex::new(None);
static PORTAL_SPRITE: Mutex<Option<String>> = Mutex::new(None);

/// The blocks mapped between Horizon's states and 1.7.10's `registry name|metadata`.
static MAPPING: Mutex<Option<content1710::Mapping>> = Mutex::new(None);

/// Horizon's states of the mods' blocks, as the registry has them (made on the first tick).
struct Link {
    /// Horizon's state to the 1.7.10 block and metadata.
    to_runtime: HashMap<BlockStateId, (String, i64)>,
    /// `registry name|metadata` to Horizon's state.
    to_horizon: HashMap<String, BlockStateId>,
    air: BlockStateId,
}
static LINK: Mutex<Option<Link>> = Mutex::new(None);

/// The chunks their generators have run for in this world (read from the world folder's file on first use).
static GENERATED: Mutex<Option<std::collections::HashSet<(i32, i32)>>> = Mutex::new(None);

/// The mods' tile entities' data (chest contents, machines) by position, as the runtime saved it (hex NBT);
/// kept in the world folder's `horizon_1710_tiles.txt` and given back when the block is put in the
/// runtime again.
static TILES: Mutex<Option<HashMap<[i32; 3], String>>> = Mutex::new(None);
/// Positions where the runtime has a stone standing in for one of Horizon's solid blocks (so its mobs stand on the ground).
static GROUND: std::sync::LazyLock<Mutex<std::collections::HashSet<[i32; 3]>>> = std::sync::LazyLock::new(Default::default);
/// The runtime's mob id to the Horizon mob standing in for it.
/// A mob's own model: its texture (the name it was stored under as an image) and its quads, `x, y, z, u, v, nx, ny, nz`
/// per vertex in render space (facing south, feet at 0).
struct MobModel {
    sprite: String,
    /// Frame 0 at rest, then the frames of a walk's stride.
    frames: Vec<Vec<[f32; 8]>>,
}

/// The models by what the mob is called (none: its renderer or texture could not be read), and which stand-in wears which.
static MODELS: std::sync::LazyLock<Mutex<HashMap<String, Option<Arc<MobModel>>>>> = std::sync::LazyLock::new(Default::default);
static WEARING: std::sync::LazyLock<Mutex<HashMap<u32, Arc<MobModel>>>> = std::sync::LazyLock::new(Default::default);

static PROXIES: std::sync::LazyLock<Mutex<HashMap<i32, u32>>> = std::sync::LazyLock::new(Default::default);
/// The mods' blocks the runtime's world has been told of, by position.
static KNOWN: Mutex<Vec<([i32; 3], BlockStateId)>> = Mutex::new(Vec::new());

/// The folder of the 1.7.10 mods, beside `options.txt`.
pub(in crate::game) const DIR: &str = "mods-java-1.7.10";

fn jars(dir: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    out.sort();
    out
}

/// The content mods made from the jars in `mods-java-1.7.10/`: read back from the cache when the
/// jars are the ones they were made from, else made now with a Forge 1.7.10 that is stopped after.
/// Empty when there are no jars or the 1.7.10 install is missing.
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    // Made once: the levels the mods register are asked for at startup, before the content root, and both need it.
    static MADE: std::sync::OnceLock<Vec<PathBuf>> = std::sync::OnceLock::new();
    MADE.get_or_init(|| make_content(base)).clone()
}

fn make_content(_base: &Path) -> Vec<PathBuf> {
    let dir = super::Game::options_path().with_file_name(DIR);
    let found = jars(&dir);
    if found.is_empty() {
        return Vec::new();
    }
    log::info!("1.7.10 mods: {} jar(s)", found.len());
    let install = forge1710::default_install();
    let platform = install.join("horizon/platform1710.jar");
    if !install.join("launch.json").exists() || !platform.exists() {
        log::warn!(
            "1.7.10 mods: no {} or no {} (run tools/java_bridge/fetch1710.py --no-assets, then build1710.sh); they are left out",
            install.display(),
            platform.display()
        );
        return Vec::new();
    }
    let home = super::mods::horizon_cache().join("java-1710");
    let config = move || forge1710::Forge1710 {
        java: forge1710::find_java(),
        install: forge1710::default_install(),
        game_dir: super::mods::horizon_cache().join("java-1710").join("game"),
        platform: forge1710::default_install().join("horizon/platform1710.jar"),
        mods: jars(&super::Game::options_path().with_file_name(DIR)),
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(|line: &str| log::info!("{line}")),
    };
    let cache = home.join("content");
    match content1710::make(&config(), &cache, &|l| log::info!("{l}")) {
        Ok((folders, runtime)) => {
            log::info!("1.7.10 mods: {} content mod(s)", folders.len());
            *MAPPING.lock().unwrap_or_else(|e| e.into_inner()) = content1710::Mapping::read(&cache);
            {
                let m = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
                match m.as_ref() {
                    Some(m) => println!(
                        "1.7.10 mods: levels {:?}; {} biome(s) with their own data",
                        m.dimensions.iter().map(|(id, name)| format!("{id}={LEVEL_NAMESPACE}:{}", content1710::clean(LEVEL_NAMESPACE, name))).collect::<Vec<_>>(),
                        m.biomes.len()
                    ),
                    None => println!("1.7.10 mods: no mapping was read from {}", cache.display()),
                }
            }
            match runtime {
                Some(runtime) => *RUNTIME.lock().unwrap_or_else(|e| e.into_inner()) = Some(runtime),
                // From the cache: their code runs beside the game's start.
                None => {
                    let started = std::thread::Builder::new().name("1.7.10 runtime start".into()).spawn(move || {
                        match forge1710::start(&config()).and_then(|(mut runtime, _)| runtime.call("world").map(|_| runtime)) {
                            Ok(runtime) => {
                                log::info!("1.7.10 mods: the runtime is up");
                                *RUNTIME.lock().unwrap_or_else(|e| e.into_inner()) = Some(runtime);
                            }
                            Err(e) => log::warn!("1.7.10 mods: their code doesn't run: {e}"),
                        }
                    });
                    if let Err(e) = started {
                        log::warn!("1.7.10 mods: their code doesn't run: {e}");
                    }
                }
            }
            folders
        }
        Err(e) => {
            log::warn!("1.7.10 mods: their content was not made: {e}");
            Vec::new()
        }
    }
}

impl Link {
    fn make(registry: &horizon_world::registry::BlockRegistry) -> Option<Link> {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).clone()?;
        let parse = |name: &str| super::render_control::parse_state(registry, name).ok();
        let mut to_runtime = HashMap::new();
        for (new, (name, meta)) in &mapping.forward {
            if let Some(state) = parse(new) {
                to_runtime.insert(state, (name.clone(), *meta));
            }
        }
        let mut to_horizon = HashMap::new();
        for (key, new) in &mapping.reverse {
            if let Some(state) = parse(new) {
                to_horizon.insert(key.clone(), state);
            }
        }
        for (new, (name, meta)) in &mapping.forward {
            if let Some(state) = parse(new) {
                to_horizon.insert(format!("{name}|{meta}"), state);
            }
        }
        // A block that joins its neighbours (a fence, a pane) has a state per connection: all of them are the
        // same 1.7.10 block and metadata.
        let by_block: HashMap<String, (String, i64)> =
            to_runtime.iter().filter_map(|(state, v)| registry.state(*state).map(|s| (s.name.to_string(), v.clone()))).collect();
        for id in 0..registry.len() as u32 {
            let id = BlockStateId(id);
            if to_runtime.contains_key(&id) {
                continue;
            }
            if let Some(v) = registry.state(id).and_then(|s| by_block.get(s.name.as_str())) {
                to_runtime.insert(id, v.clone());
            }
        }
        Some(Link { to_runtime, to_horizon, air: parse("minecraft:air")? })
    }
}

fn ints(args: [i32; 3]) -> [horizon_jvm_remote::wire::Value; 3] {
    use horizon_jvm_remote::wire::Value::I32;
    [I32(args[0]), I32(args[1]), I32(args[2])]
}

impl super::Game<'_> {
    /// Tells the runtime's world of a block of the mods' that is at `pos` now.
    fn java1710_put(runtime: &mut forge1710::Runtime1710, link: &Link, pos: [i32; 3], state: BlockStateId) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        let Some((name, meta)) = link.to_runtime.get(&state) else {
            return;
        };
        let [x, y, z] = ints(pos);
        if let Err(e) = runtime.call_with("set", &[x.clone(), y.clone(), z.clone(), Str(name.clone()), I32(*meta as i32)]) {
            log::warn!("1.7.10 mods: a block of theirs at {pos:?} was not put: {e}");
            return;
        }
        let saved = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|t| t.get(&pos).cloned());
        if let Some(data) = saved {
            let _ = runtime.call_with("setTileData", &[x, y, z, Str(data)]);
        }
    }

    /// Keeps the mods' world and Horizon's level together: what Horizon placed or broke of the
    /// mods' blocks near the player is told to the runtime, the runtime's ticks run, and what its
    /// code changed comes back as Horizon's blocks.
    pub(in crate::game) fn tick_java1710(&mut self) {
        use horizon_jvm_remote::wire::Value::I32;
        if self.remote.is_some() {
            return;
        }
        // The One Ring in lava: every tick (an item in lava burns up within a few), whether or not the runtime is up yet.
        self.java1710_ring();
        self.java1710_portal_tick();
        let Ok(mut guard) = RUNTIME.try_lock() else {
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        let registry = self.pack.assets.registry;
        let mut link_guard = LINK.lock().unwrap_or_else(|e| e.into_inner());
        if link_guard.is_none() {
            *link_guard = Link::make(registry);
        }
        let Some(link) = link_guard.as_ref() else {
            return;
        };
        let mut known = KNOWN.lock().unwrap_or_else(|e| e.into_inner());
        Self::java1710_tiles_load((!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_tiles.txt")).as_deref());
        // What is not there any more.
        let mut kept = Vec::with_capacity(known.len());
        for (pos, state) in known.drain(..) {
            if self.world.block(pos[0], pos[1], pos[2]) == state {
                kept.push((pos, state));
            } else if self.world.loaded(pos[0], pos[2]) {
                if let Some(t) = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                    t.remove(&pos);
                }
                let [x, y, z] = ints(pos);
                let _ = runtime.call_with("set", &[x, y, z, horizon_jvm_remote::wire::Value::Str("minecraft:air".into()), I32(0)]);
            } else {
                kept.push((pos, state));
            }
        }
        *known = kept;
        // What is new, near the player.
        if self.world.game_time % 5 == 0
            && let Some(p) = self.player.as_ref()
        {
            let c = [p.position.x.floor() as i32, p.position.y.floor() as i32, p.position.z.floor() as i32];
            let mut added = Vec::new();
            for x in c[0] - 8..=c[0] + 8 {
                for z in c[2] - 8..=c[2] + 8 {
                    if !self.world.loaded(x, z) {
                        continue;
                    }
                    for y in c[1] - 6..=c[1] + 6 {
                        let state = self.world.block(x, y, z);
                        if link.to_runtime.contains_key(&state) && !known.iter().any(|(q, s)| *q == [x, y, z] && *s == state) {
                            added.push(([x, y, z], state));
                        }
                    }
                }
            }
            for (pos, state) in added.into_iter().take(512) {
                Self::java1710_put(runtime, link, pos, state);
                known.retain(|(q, _)| *q != pos);
                known.push((pos, state));
            }
        }
        // Their world generators, a chunk at a time near the player.
        if self.world.game_time % 20 == 7
            && let Some(p) = self.player.as_ref()
        {
            let here = [(p.position.x.floor() as i32) >> 4, (p.position.z.floor() as i32) >> 4];
            self.java1710_generate(runtime, link, here);
        }
        // Their tile entities' data, kept with the world.
        if self.world.game_time % 100 == 53 {
            self.java1710_tiles(runtime);
        }
        // Their world's player where Horizon's is: their mobs go for it, and the sounds near it are heard.
        if self.world.game_time % 5 == 2 {
            self.java1710_player(runtime);
        }
        // What their code said to the player (a probe's reading, a trader's words): the game's chat.
        if self.world.game_time % 5 == 1
            && let Ok(said) = runtime.call_with("chat", &[])
        {
            for line in said.lines().filter(|l| !l.is_empty()) {
                self.chat_line(horizon_client::text::Text::literal(line));
            }
        }
        // What lies in their world (a killed mob's drops): dropped in Horizon's, near the player; far ones are let go.
        if self.world.game_time % 10 == 3
            && let Ok(lying) = runtime.call_with("drops", &[])
        {
            let near = self.player.as_ref().map(|p| [p.position.x, p.position.z]);
            for entry in lying.split(';').filter(|e| !e.is_empty()) {
                let f: Vec<&str> = entry.split(',').collect();
                let [name, meta, count, x, y, z] = f[..] else {
                    continue;
                };
                let (Ok(meta), Ok(count), Ok(x), Ok(y), Ok(z)) =
                    (meta.parse::<i64>(), count.parse::<i64>(), x.parse::<f64>(), y.parse::<f64>(), z.parse::<f64>())
                else {
                    continue;
                };
                if near.is_none_or(|[px, pz]| (x - px).abs() > 48.0 || (z - pz).abs() > 48.0) {
                    continue;
                }
                if let Some(stack) = horizon_stack(name, meta, count) {
                    let _ = self.spawn_item_own(stack, [x, y, z], 10);
                }
            }
        }
        // New mobs where their biomes spawn them.
        if self.world.game_time % 100 == 37 {
            self.java1710_spawn(runtime);
        }
        // Their mobs.
        if self.world.game_time % 2 == 0 {
            self.java1710_mobs(runtime, link);
        }
        // Their code's turn, and what it changed.
        let dirty = match runtime.call_with("tick", &[I32(1)]) {
            Ok(d) => d,
            Err(e) => {
                log::warn!("1.7.10 mods: their tick failed: {e}");
                return;
            }
        };
        for entry in dirty.split(';').filter(|e| !e.is_empty()).take(256) {
            let Some((at, now)) = entry.split_once('=') else {
                continue;
            };
            let parts: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = parts[..] else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            let want = if now.starts_with("minecraft:air|") {
                Some(link.air)
            } else {
                link.to_horizon.get(now).copied()
            };
            let Some(want) = want else {
                continue;
            };
            // A door's upper half: the upper block of the lower half's shape (`<lower>_up`).
            let want = if now.rsplit('|').next().and_then(|m| m.parse::<i32>().ok()).is_some_and(|m| m & 8 != 0) {
                Self::java1710_upper(self.pack.assets.registry, self.world.block(x, y - 1, z)).unwrap_or(want)
            } else {
                want
            };
            let here = self.world.block(x, y, z);
            // Horizon's own blocks stay: only the mods' blocks and air are the runtime's to change.
            if here != want && (want == link.air && link.to_runtime.contains_key(&here) || link.to_runtime.contains_key(&want)) {
                let _ = self.world.set(x, y, z, want);
                if want == link.air && let Some(t) = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                    t.remove(&[x, y, z]);
                }
                known.retain(|(q, _)| *q != [x, y, z]);
                if want != link.air {
                    known.push(([x, y, z], want));
                }
                // A door's lower half changed (turned, opened): its upper half follows.
                let above = self.world.block(x, y + 1, z);
                if let (Some(up), Some(name)) = (
                    Self::java1710_upper(self.pack.assets.registry, want),
                    self.pack.assets.registry.state(above).map(|s| s.name.to_string()),
                ) && name.ends_with("_up")
                    && up != above
                {
                    let _ = self.world.set(x, y + 1, z, up);
                    known.retain(|(q, _)| *q != [x, y + 1, z]);
                    known.push(([x, y + 1, z], up));
                }
            }
        }
    }

    /// The upper half's block for a door's lower half (the block named like it with `_up`), if there is one.
    fn java1710_upper(registry: &horizon_world::registry::BlockRegistry, lower: BlockStateId) -> Option<BlockStateId> {
        let name = registry.state(lower)?.name.to_string();
        if name.ends_with("_up") {
            return None;
        }
        super::render_control::parse_state(registry, &format!("{name}_up")).ok()
    }

    /// A right click on one of the mods' mobs (a trader, a pet): the runtime's player clicks it, and a screen
    /// the click opened is shown. `Some` when the mod used the click.
    pub(in crate::game) fn java1710_interact(&mut self, mob: i32) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::I32;
        if self.remote.is_some() {
            return None;
        }
        let runtime_id = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|(_, m)| **m as i32 == mob).map(|(k, _)| *k)?;
        let mut guard = RUNTIME.try_lock().ok()?;
        let runtime = guard.as_mut()?;
        self.java1710_sync_in(runtime);
        let used = runtime.call_with("interact", &[I32(runtime_id)]).ok()? == "true";
        let mut opened = false;
        if let Ok(container) = runtime.call_with("container", &[])
            && serde_json::from_str::<serde_json::Value>(&container)
                .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
        {
            self.java1710_show(&container);
            opened = true;
        }
        (used || opened).then_some(true)
    }

    /// Reads every tile entity's data from the runtime and writes the file when it changed.
    fn java1710_tiles(&mut self, runtime: &mut forge1710::Runtime1710) {
        let file = (!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_tiles.txt"));
        Self::java1710_tiles_load(file.as_deref());
        let mut tiles = TILES.lock().unwrap_or_else(|e| e.into_inner());
        let Some(kept) = tiles.as_mut() else {
            return;
        };
        let Ok(now) = runtime.call_with("tiles", &[]) else {
            return;
        };
        let mut changed = false;
        for entry in now.split(';').filter(|e| !e.is_empty()) {
            if let Some((pos, data)) = Self::java1710_tile_line(entry)
                && kept.get(&pos) != Some(&data)
            {
                kept.insert(pos, data);
                changed = true;
            }
        }
        if changed && let Some(file) = file {
            let text: String = kept
                .iter()
                .map(|(p, d)| format!("{},{},{}={d}\n", p[0], p[1], p[2]))
                .collect();
            if let Err(e) = std::fs::write(&file, text) {
                log::warn!("1.7.10 mods: {} was not written: {e}", file.display());
            }
        }
    }

    /// Reads the world's tile data the first time.
    fn java1710_tiles_load(file: Option<&Path>) {
        let mut tiles = TILES.lock().unwrap_or_else(|e| e.into_inner());
        if tiles.is_none() {
            let text = file.and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
            *tiles = Some(text.lines().filter_map(Self::java1710_tile_line).collect());
        }
    }

    /// `x,y,z=hex` as a position and its data.
    fn java1710_tile_line(line: &str) -> Option<([i32; 3], String)> {
        let (at, data) = line.split_once('=')?;
        let p: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
        let [x, y, z] = p[..] else {
            return None;
        };
        (!data.is_empty()).then(|| ([x, y, z], data.to_string()))
    }

    /// Mirrors Horizon's solid blocks around a runtime mob as stone into the runtime, so it walks on the ground
    /// Horizon has (the runtime knows only the mods' blocks); what is not solid there any more is air again.
    fn java1710_ground(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link, at: [i32; 3]) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        let mut ground = GROUND.lock().unwrap_or_else(|e| e.into_inner());
        for x in at[0] - 2..=at[0] + 2 {
            for z in at[2] - 2..=at[2] + 2 {
                if !self.world.loaded(x, z) {
                    continue;
                }
                for y in at[1] - 3..=at[1] + 2 {
                    let state = self.world.block(x, y, z);
                    if link.to_runtime.contains_key(&state) {
                        continue;
                    }
                    let full = self.res.facts().get(state).name.to_string();
                    let name = full.strip_prefix("minecraft:").unwrap_or(&full);
                    // What a mob walks through: air, fluids, plants, snow layers, small things.
                    const SOFT: [&str; 16] = [
                        "air", "cave_air", "void_air", "water", "lava", "short_grass", "tall_grass", "fern", "large_fern", "snow", "fire",
                        "soul_fire", "torch", "wall_torch", "dead_bush", "sugar_cane",
                    ];
                    const SOFT_PARTS: [&str; 22] = [
                        "flower", "poppy", "dandelion", "tulip", "orchid", "allium", "bluet", "daisy", "sapling", "vine", "rail", "sign",
                        "button", "lever", "carpet", "mushroom", "seagrass", "kelp", "bush", "web", "pressure_plate", "crop",
                    ];
                    let solid = state != link.air && !SOFT.contains(&name) && !SOFT_PARTS.iter().any(|n| name.contains(n));
                    let here = ground.contains(&[x, y, z]);
                    if solid != here {
                        let block = if solid { "minecraft:stone" } else { "minecraft:air" };
                        if runtime.call_with("set", &[I32(x), I32(y), I32(z), Str(block.into()), I32(0)]).is_ok() {
                            if solid {
                                ground.insert([x, y, z]);
                            } else {
                                ground.remove(&[x, y, z]);
                            }
                        }
                    }
                }
            }
        }
    }

    /// The mods' mobs live in the runtime; each has a Horizon mob without AI as its stand-in, which
    /// follows its position and facing, goes when it dies, and whose hurts are forwarded to it.
    /// (The stand-in's looks are a villager, cow, pig or chicken by the mob's size; their own models
    /// are the next step.)
    fn java1710_mobs(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link) {
        use horizon_core::geometry::Vec3;
        use horizon_jvm_remote::wire::Value::I32;
        const FULL: f32 = 1000.0;
        let Ok(list) = runtime.call_with("entities", &[]) else {
            return;
        };
        let mut proxies = PROXIES.lock().unwrap_or_else(|e| e.into_inner());
        let mut seen = Vec::new();
        for entry in list.split(';').filter(|e| !e.is_empty()) {
            let f: Vec<&str> = entry.split(',').collect();
            if f.len() < 10 {
                continue;
            }
            let Ok(id) = f[0].parse::<i32>() else {
                continue;
            };
            let v: Vec<f64> = f[2..].iter().filter_map(|n| n.parse().ok()).collect();
            if v.len() < 8 {
                continue;
            }
            seen.push(id);
            self.java1710_ground(runtime, link, [v[0].floor() as i32, v[1].floor() as i32, v[2].floor() as i32]);
            let at = Vec3::new(v[0], v[1], v[2]);
            let mine = match proxies.get(&id).copied() {
                Some(mob) => mob,
                None => {
                    let kind = stand_in(f[1], v[6], v[7]);
                    let Some(mob) = self.spawn_mob_raw(kind, [v[0], v[1], v[2]], true) else {
                        continue;
                    };
                    if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mob) {
                        m.no_ai = true;
                        m.silent = true;
                        m.health = FULL;
                        m.custom_name = Some(f[1].trim_start_matches("lotr.").to_string());
                    }
                    proxies.insert(id, mob);
                    mob
                }
            };
            if !WEARING.lock().unwrap_or_else(|e| e.into_inner()).contains_key(&mine)
                && let Some(model) = self.java1710_model(runtime, id, f[1])
            {
                if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mine) {
                    m.invisible = true;
                }
                WEARING.lock().unwrap_or_else(|e| e.into_inner()).insert(mine, model);
            }
            let mut hurt = false;
            if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mine) {
                m.previous = m.position;
                m.position = at;
                m.velocity = Vec3::new(0.0, 0.0, 0.0);
                let yaw = v[3] as f32;
                m.yaw = yaw;
                m.body_yaw = yaw;
                m.head_yaw = yaw;
                m.head_pitch = v[4] as f32;
                m.no_gravity = true;
                if m.health < FULL - 0.01 {
                    hurt = true;
                    m.health = FULL;
                }
            }
            if hurt {
                match runtime.call_with("attack", &[I32(id)]).ok().and_then(|h| h.parse::<f32>().ok()) {
                    Some(h) if h > 0.0 => {}
                    _ => {
                        self.remove_mob_now(mine, true);
                        proxies.remove(&id);
                    }
                }
            }
        }
        // Gone from the runtime: dead.
        WEARING.lock().unwrap_or_else(|e| e.into_inner()).retain(|mob, _| proxies.values().any(|p| p == mob));
        let gone: Vec<i32> = proxies.keys().copied().filter(|k| !seen.contains(k)).collect();
        for id in gone {
            if let Some(mob) = proxies.remove(&id) {
                self.remove_mob_now(mob, true);
            }
        }
    }

    /// Natural spawning: now and then a mob their biome spawns (animals by day, monsters in the dark) a little way from the
    /// player, in the dimensions the mods add (Horizon's own overworld has its mobs), up to a few at a time.
    fn java1710_spawn(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::{F64, I32, Str};
        static SEED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0x9E37_79B9_7F4A_7C15);
        let time = self.world.game_time as u64;
        let mut next = || {
            let mut x = SEED.load(std::sync::atomic::Ordering::Relaxed) ^ time;
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            SEED.store(x, std::sync::atomic::Ordering::Relaxed);
            x
        };
        let Some((px, py, pz)) = self.player.as_ref().map(|p| (p.position.x, p.position.y, p.position.z)) else {
            return;
        };
        let level = self.dim.id().to_string();
        let Some(dim) = dimensions().into_iter().find(|(l, _)| *l == level).map(|(_, d)| d) else {
            return;
        };
        // Left far behind: let go.
        let far: Vec<(i32, u32)> = PROXIES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter_map(|(&id, &mob)| {
                let m = self.mobs.iter().find(|m| m.id == mob)?;
                ((m.position.x - px).powi(2) + (m.position.z - pz).powi(2) > 96.0 * 96.0).then_some((id, mob))
            })
            .collect();
        for (id, mob) in far {
            let _ = runtime.call_with("despawn", &[I32(id)]);
            self.remove_mob_now(mob, true);
            PROXIES.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        }
        if PROXIES.lock().unwrap_or_else(|e| e.into_inner()).len() >= 12 {
            return;
        }
        let angle = (next() % 3600) as f64 / 3600.0 * std::f64::consts::TAU;
        let distance = 20.0 + (next() % 20) as f64;
        let x = (px + angle.cos() * distance).floor() as i32;
        let z = (pz + angle.sin() * distance).floor() as i32;
        if !self.world.loaded(x, z) {
            return;
        }
        let top = py.floor() as i32 + 16;
        let Some(y) = (top - 32..=top).rev().find(|&y| self.world.block(x, y, z).0 != 0 && self.world.block(x, y + 1, z).0 == 0 && self.world.block(x, y + 2, z).0 == 0) else {
            return;
        };
        let light = self.world.light(x, y + 1, z);
        let dark = (light >> 4).max(light & 15) <= 7;
        let Ok(list) = runtime.call_with("spawnable", &[I32(dim), I32(x), I32(z)]) else {
            return;
        };
        let wanted = if dark { 'm' } else { 'c' };
        let choices: Vec<(&str, u64)> = list
            .split(';')
            .filter_map(|e| {
                let f: Vec<&str> = e.split('|').collect();
                (f.len() == 3 && f[0].starts_with(wanted)).then(|| (f[1], f[2].parse().unwrap_or(1)))
            })
            .collect();
        let total: u64 = choices.iter().map(|c| c.1).sum();
        if total == 0 {
            return;
        }
        let mut roll = next() % total;
        for (name, weight) in choices {
            if roll < weight {
                let _ = runtime.call_with("spawn", &[Str(name.into()), F64(x as f64 + 0.5), F64(y as f64 + 1.0), F64(z as f64 + 0.5)]);
                return;
            }
            roll -= weight;
        }
    }

    /// The runtime's player takes Horizon's place and look; what its mobs did to it hurts Horizon's, and the sounds their code
    /// played near it (the mods' own) are played here.
    /// The One Ring thrown into lava opens the way to Middle-earth (LOTR's portal entity does that in 1.7.10: the ring,
    /// an item entity of Horizon's, is watched here): it is used up and the player goes to Middle-earth's spawn.
    fn java1710_ring(&mut self) {
        static SEEN: Mutex<Vec<(u32, [f64; 3])>> = Mutex::new(Vec::new());
        if self.player.is_none() {
            return;
        }
        let Some(player) = self.player.as_ref().map(|p| [p.position.x, p.position.y, p.position.z]) else {
            return;
        };
        let lava_near = |game: &Self, at: [f64; 3]| -> bool {
            let p = [at[0].floor() as i32, at[1].floor() as i32, at[2].floor() as i32];
            (-1..=1).any(|dy| {
                let y = p[1] + dy;
                game.world.is_loaded_at(p[0], y, p[2])
                    && matches!(game.res.facts().get(game.world.block(p[0], y, p[2])).fluid, crate::blocks::Fluid::Lava)
            })
        };
        // The rings now, and the ones that were here last tick and are not any more (an item in lava is gone within
        // a tick or two): those that vanished in or by lava, away from the player (not picked up), are the thrown one.
        let now: Vec<(u32, [f64; 3])> = self
            .dropped
            .iter()
            .filter(|i| i.stack.item.starts_with("lotr:gold_ring"))
            .map(|i| (i.id, [i.position.x, i.position.y, i.position.z]))
            .collect();
        let mut hit = now.iter().find(|(_, at)| lava_near(self, *at)).map(|(id, _)| *id);
        let gone: Vec<(u32, [f64; 3])> = SEEN
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter(|(id, _)| !now.iter().any(|(n, _)| n == id))
            .copied()
            .collect();
        *SEEN.lock().unwrap_or_else(|e| e.into_inner()) = now;
        let burned = gone.iter().any(|(_, at)| {
            let far = (at[0] - player[0]).hypot(at[2] - player[2]) > 2.0 || (at[1] - player[1]).abs() > 3.0;
            far && lava_near(self, *at)
        });
        if hit.is_none() && !burned {
            return;
        }
        let Some(level) = dimensions().into_iter().find(|(l, _)| l.ends_with("middle_earth")) else {
            return;
        };
        if self.dim.id() == level.0 {
            return;
        }
        // The portal opens where the ring burned (LOTR's LOTREntityPortal), a little above the fire.
        let at = gone
            .iter()
            .chain(self.dropped.iter().filter(|i| Some(i.id) == hit).map(|i| (i.id, [i.position.x, i.position.y, i.position.z])).collect::<Vec<_>>().iter())
            .map(|(_, at)| *at)
            .next()
            .unwrap_or(player);
        if let Some(id) = hit.take() {
            self.dropped.retain(|i| i.id != id);
        }
        SEEN.lock().unwrap_or_else(|e| e.into_inner()).clear();
        let here = self.dim.id().to_string();
        let mut portals = self.java1710_portals();
        portals.push(Portal { dim: here, at: [at[0].floor() + 0.5, at[1].floor() + 2.0, at[2].floor() + 0.5], to: level.0.clone(), back: None });
        self.java1710_save_portals(&portals);
        drop(portals);
        self.chat_line(horizon_client::text::Text::literal("The One Ring is taken by the fire... a portal to Middle-earth opens."));
    }

    /// The portals the One Ring opened in this world (kept in `horizon_1710_portals.txt`).
    fn java1710_portals(&self) -> std::sync::MutexGuard<'static, Vec<Portal>> {
        let mut portals = PORTALS.lock().unwrap_or_else(|e| e.into_inner());
        let file = self.world_root.join("horizon_1710_portals.txt");
        if PORTALS_OF.lock().unwrap_or_else(|e| e.into_inner()).as_deref() != Some(file.as_path()) {
            *PORTALS_OF.lock().unwrap_or_else(|e| e.into_inner()) = Some(file.clone());
            *portals = std::fs::read_to_string(&file)
                .unwrap_or_default()
                .lines()
                .filter_map(|l| {
                    let f: Vec<&str> = l.split(' ').collect();
                    let n = |i: usize| f.get(i).and_then(|v| v.parse::<f64>().ok());
                    let back = (f.len() >= 9).then(|| Some((f[5].to_string(), [n(6)?, n(7)?, n(8)?]))).flatten();
                    Some(Portal { dim: f.first()?.to_string(), at: [n(1)?, n(2)?, n(3)?], to: f.get(4)?.to_string(), back })
                })
                .collect();
        }
        portals
    }

    fn java1710_save_portals(&self, portals: &[Portal]) {
        if self.world_root.as_os_str().is_empty() {
            return;
        }
        let text: String = portals
            .iter()
            .map(|p| {
                let back = p.back.as_ref().map_or(String::new(), |(d, a)| format!(" {d} {} {} {}", a[0], a[1], a[2]));
                format!("{} {} {} {} {}{back}\n", p.dim, p.at[0], p.at[1], p.at[2], p.to)
            })
            .collect();
        let _ = std::fs::write(self.world_root.join("horizon_1710_portals.txt"), text);
    }

    /// A player in a portal goes through: to Middle-earth's spawn (where a portal back opens, beside the arrival), or
    /// back to the portal it came from. The texture of the portals is read from the mod once.
    fn java1710_portal_tick(&mut self) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        static LAST: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
        let Some(player) = self.player.as_ref().map(|p| [p.position.x, p.position.y, p.position.z]) else {
            return;
        };
        let here = self.dim.id().to_string();
        let inside = {
            let portals = self.java1710_portals();
            if portals.is_empty() {
                return;
            }
            portals
                .iter()
                .position(|p| p.dim == here && (p.at[0] - player[0]).hypot(p.at[2] - player[2]) < 1.6 && player[1] > p.at[1] - 3.0 && player[1] < p.at[1] + 1.0)
        };
        // The texture: LOTR's portal writing, through the runtime once it is up.
        if PORTAL_SPRITE.lock().unwrap_or_else(|e| e.into_inner()).is_none()
            && let Ok(mut guard) = RUNTIME.try_lock()
            && let Some(runtime) = guard.as_mut()
            && let Ok(image) = runtime.call_with("texture", &[Str("lotr".into()), Str("misc/portal_writing.png".into())])
        {
            let mut parts = image.splitn(3, ',');
            if let (Some(Ok(w)), Some(Ok(h)), Some(rgba)) = (parts.next().map(str::parse::<u32>), parts.next().map(str::parse::<u32>), parts.next()) {
                let sprite = "forge1710:lotr:misc/portal_writing.png".to_string();
                self.store_java_image(&serde_json::json!({"name": sprite, "width": w, "height": h, "rgba": rgba}));
                *PORTAL_SPRITE.lock().unwrap_or_else(|e| e.into_inner()) = Some(sprite);
            }
        }
        let now = self.world.game_time as u64;
        let Some(i) = inside else {
            return;
        };
        if now.saturating_sub(LAST.load(std::sync::atomic::Ordering::Relaxed)) < 60 {
            return;
        }
        let (to, back, from_at) = {
            let portals = self.java1710_portals();
            (portals[i].to.clone(), portals[i].back.clone(), portals[i].at)
        };
        let target = match back {
            Some((_, at)) => Some(at),
            None => {
                let level = dimensions().into_iter().find(|(l, _)| *l == to);
                match (level, RUNTIME.try_lock()) {
                    (Some((_, dim)), Ok(mut guard)) => guard.as_mut().and_then(|r| r.call_with("spawnpoint", &[I32(dim)]).ok()).and_then(|t| {
                        let v: Vec<f64> = t.split(',').filter_map(|n| n.parse().ok()).collect();
                        (v.len() == 3).then_some([v[0] + 0.5, v[1], v[2] + 0.5])
                    }),
                    _ => None,
                }
            }
        };
        let Some(target) = target else {
            return;
        };
        LAST.store(now, std::sync::atomic::Ordering::Relaxed);
        // The way back: a portal beside where one arrives, to the portal one came through (once per portal).
        {
            let mut portals = self.java1710_portals();
            let returning = portals.iter().any(|p| p.dim == to && p.back.as_ref().is_some_and(|(d, a)| *d == here && *a == from_at));
            if portals[i].back.is_none() && !returning {
                portals.push(Portal { dim: to.clone(), at: [target[0] + 3.0, target[1] + 2.0, target[2]], to: here.clone(), back: Some((here.clone(), [from_at[0] + 3.0, from_at[1] - 2.0, from_at[2]])) });
                self.java1710_save_portals(&portals);
            }
        }
        self.run_command_quietly(&format!("execute in {to} run tp @s {} {} {}", target[0], target[1], target[2]));
    }

    fn java1710_player(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::F64;
        let Some(([x, y, z], yaw, pitch)) = self.player.as_ref().map(|p| ([p.position.x, p.position.y, p.position.z], self.yaw, self.pitch)) else {
            return;
        };
        let near_mob = {
            let proxies = PROXIES.lock().unwrap_or_else(|e| e.into_inner());
            self.mobs.iter().any(|m| proxies.values().any(|id| *id == m.id) && (m.position.x - x).abs() < 24.0 && (m.position.z - z).abs() < 24.0)
        };
        if let Ok(taken) = runtime.call_with("player", &[F64(x), F64(y), F64(z), F64(f64::from(yaw)), F64(f64::from(pitch))])
            && let Ok(damage) = taken.parse::<f32>()
            && damage > 0.0
            && near_mob
        {
            self.hurt_player_by("minecraft:mob_attack", damage);
        }
        let Ok(heard) = runtime.call_with("sounds", &[]) else {
            return;
        };
        let dimension = self.dim.id();
        for entry in heard.split(';').filter(|e| !e.is_empty()) {
            let f: Vec<&str> = entry.split(',').collect();
            let [name, sx, sy, sz, volume, pitch] = f[..] else {
                continue;
            };
            // The mods' own sounds only: the vanilla ones are Horizon's to play (a stand-in makes them itself).
            if !name.contains(':') || name.starts_with("minecraft:") {
                continue;
            }
            let (Ok(sx), Ok(sy), Ok(sz), Ok(volume), Ok(pitch)) = (sx.parse::<f64>(), sy.parse::<f64>(), sz.parse::<f64>(), volume.parse::<f32>(), pitch.parse::<f32>()) else {
                continue;
            };
            if (sx - x).abs() > 48.0 || (sz - z).abs() > 48.0 {
                continue;
            }
            self.creatures.lan_sounds.push(super::creatures::NativeSound {
                dimension,
                sound: name.to_lowercase(),
                at: [sx, sy, sz],
                source: 6,
                volume,
                pitch,
                seed: self.lan.as_ref().map_or(0, |h| h.hub.next_sound_seed()),
                except: None,
                entity: None,
            });
        }
    }

    /// The model of the mob `id` (called `name`), read from the runtime once per kind: its renderer's model as a mesh and
    /// its texture as an image of this game's. None when the renderer is not one that has a model.
    fn java1710_model(&mut self, runtime: &mut forge1710::Runtime1710, id: i32, name: &str) -> Option<Arc<MobModel>> {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        if let Some(known) = MODELS.lock().unwrap_or_else(|e| e.into_inner()).get(name) {
            return known.clone();
        }
        let made = (|| {
            let text = runtime.call_with("model", &[I32(id)]).ok()?;
            let (texture, quads) = text.split_once('|')?;
            let (domain, path) = texture.split_once(':')?;
            let image = runtime.call_with("texture", &[Str(domain.into()), Str(path.into())]).ok()?;
            let mut parts = image.splitn(3, ',');
            let (w, h, rgba) = (parts.next()?.parse::<u32>().ok()?, parts.next()?.parse::<u32>().ok()?, parts.next()?);
            let sprite = format!("forge1710:{domain}:{path}");
            let frames: Vec<Vec<[f32; 8]>> = quads
                .split('#')
                .map(|frame| {
                    frame
                        .split(';')
                        .filter(|v| !v.is_empty())
                        .filter_map(|v| {
                            let n: Vec<f32> = v.split(',').filter_map(|c| c.parse().ok()).collect();
                            (n.len() == 8).then(|| std::array::from_fn(|i| n[i]))
                        })
                        .collect()
                })
                .collect();
            if frames.iter().any(|f| f.is_empty() || f.len() % 4 != 0) {
                return None;
            }
            self.store_java_image(&serde_json::json!({"name": sprite, "width": w, "height": h, "rgba": rgba}));
            Some(Arc::new(MobModel { sprite, frames }))
        })();
        MODELS.lock().unwrap_or_else(|e| e.into_inner()).insert(name.to_string(), made.clone());
        made
    }

    /// The mods' mobs' own models, drawn where their stand-ins are (which are invisible).
    pub(in crate::game) fn java1710_mob_geometry(&self, camera: glam::DVec3, alpha: f64, out: &mut Vec<horizon_client::mesher::Vertex>) {
        self.java1710_portal_geometry(camera, alpha, out);
        let wearing = WEARING.lock().unwrap_or_else(|e| e.into_inner());
        if wearing.is_empty() {
            return;
        }
        for m in &self.mobs {
            let Some(model) = wearing.get(&m.id) else {
                continue;
            };
            let Some(r) = self.java_sprite(&model.sprite) else {
                continue;
            };
            let at = glam::DVec3::new(
                m.previous.x + (m.position.x - m.previous.x) * alpha,
                m.previous.y + (m.position.y - m.previous.y) * alpha,
                m.previous.z + (m.position.z - m.previous.z) * alpha,
            );
            let light = self.world.light(at.x.floor() as i32, (at.y + 0.5).floor() as i32, at.z.floor() as i32);
            let packed = (u32::from(light >> 4) * 16) | ((u32::from(light & 15) * 16) << 8);
            // RendererLivingEntity: rotated by 180 - yaw about the vertical.
            let turn = glam::Mat4::from_translation((at - camera).as_vec3()) * glam::Mat4::from_rotation_y((180.0 - m.body_yaw).to_radians());
            // Walking (moved since the last tick): a frame of the stride; else at rest.
            let moving = (m.position.x - m.previous.x).abs() + (m.position.z - m.previous.z).abs() > 0.004;
            let frame = if moving && model.frames.len() > 1 { 1 + (self.world.game_time as usize / 2) % (model.frames.len() - 1) } else { 0 };
            for v in &model.frames[frame] {
                let n = turn.transform_vector3(glam::Vec3::new(v[5], v[6], v[7])).normalize_or_zero();
                let n = [n.x, n.y, n.z].map(|c| (c.clamp(-1.0, 1.0) * 127.0) as i8);
                out.push(horizon_client::mesher::Vertex {
                    pos: turn.transform_point3(glam::Vec3::new(v[0], v[1], v[2])).to_array(),
                    uv: [r.u0 + (r.u1 - r.u0) * v[3], r.v0 + (r.v1 - r.v0) * v[4]],
                    layer: 0,
                    color: 0xFFFF_FFFF,
                    light: packed,
                    normal: [n[0], n[1], n[2], -127],
                    glint_uv: [0.0, 0.0],
                });
            }
        }
    }

    /// The portals: a spinning ring of LOTR's portal writing, two bands (one turning each way), drawn from both sides.
    fn java1710_portal_geometry(&self, camera: glam::DVec3, alpha: f64, out: &mut Vec<horizon_client::mesher::Vertex>) {
        let Some(sprite) = PORTAL_SPRITE.lock().unwrap_or_else(|e| e.into_inner()).clone() else {
            return;
        };
        let Some(r) = self.java_sprite(&sprite) else {
            return;
        };
        let here = self.dim.id();
        let portals: Vec<[f64; 3]> = PORTALS.lock().unwrap_or_else(|e| e.into_inner()).iter().filter(|p| p.dim == here).map(|p| p.at).collect();
        let time = self.world.game_time as f32 + alpha as f32;
        const SIDES: usize = 32;
        for at in portals {
            let centre = (glam::DVec3::from_array(at) - camera).as_vec3();
            for (band, (radius, height, y, speed)) in [(1.5f32, 0.5f32, 0.0f32, 2.0f32), (1.2, 0.35, 0.05, -3.0)].into_iter().enumerate() {
                let spin = (time * speed).to_radians();
                for k in 0..SIDES {
                    let a0 = spin + k as f32 / SIDES as f32 * std::f32::consts::TAU;
                    let a1 = spin + (k + 1) as f32 / SIDES as f32 * std::f32::consts::TAU;
                    let p = |a: f32, dy: f32| centre + glam::Vec3::new(a.cos() * radius, y + dy, a.sin() * radius);
                    // The writing strip goes once round the band (the second band shows its other half).
                    let _ = band;
                    let (u0, u1) = (k as f32 / SIDES as f32, (k + 1) as f32 / SIDES as f32);
                    let quad = [(p(a0, 0.0), u0, 1.0), (p(a1, 0.0), u1, 1.0), (p(a1, height), u1, 0.0), (p(a0, height), u0, 0.0)];
                    let mid = (a0 + a1) * 0.5;
                    for outward in [true, false] {
                        let n = if outward { glam::Vec3::new(mid.cos(), 0.0, mid.sin()) } else { -glam::Vec3::new(mid.cos(), 0.0, mid.sin()) };
                        let n = [n.x, n.y, n.z].map(|c| (c * 127.0) as i8);
                        let order: [usize; 4] = if outward { [0, 3, 2, 1] } else { [0, 1, 2, 3] };
                        for i in order {
                            let (pos, uu, vv) = quad[i];
                            out.push(horizon_client::mesher::Vertex {
                                pos: pos.to_array(),
                                uv: [r.u0 + (r.u1 - r.u0) * uu, r.v0 + (r.v1 - r.v0) * vv],
                                layer: 0,
                                color: 0xFFFF_FFFF,
                                light: 240 | (240 << 8),
                                normal: [n[0], n[1], n[2], -127],
                                glint_uv: [0.0, 0.0],
                            });
                        }
                    }
                }
            }
        }
    }

    /// Runs the mods' world generators for the nearest loaded chunk (and its neighbour to the
    /// south-east, where a generator spills over) not done yet in this world, and puts their blocks
    /// in Horizon's terrain where it is solid (ores replace stone, not caves).
    fn java1710_generate(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link, here: [i32; 2]) {
        use horizon_jvm_remote::wire::Value::I32;
        let file = (!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_generated.txt"));
        let mut done = GENERATED.lock().unwrap_or_else(|e| e.into_inner());
        if done.is_none() {
            let text = file.as_ref().and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
            *done = Some(
                text.lines()
                    .filter_map(|l| {
                        let (a, b) = l.split_once(',')?;
                        Some((a.parse().ok()?, b.parse().ok()?))
                    })
                    .collect(),
            );
        }
        let done = done.as_mut().expect("set above");
        let mut next = None;
        'search: for r in 0..=2i32 {
            for dx in -r..=r {
                for dz in -r..=r {
                    let (cx, cz) = (here[0] + dx, here[1] + dz);
                    if done.contains(&(cx, cz)) {
                        continue;
                    }
                    // Both chunks the generators touch have to be there.
                    if (0..=1).all(|a| (0..=1).all(|b| self.world.loaded((cx + a) * 16, (cz + b) * 16))) {
                        next = Some((cx, cz));
                        break 'search;
                    }
                }
            }
        }
        let Some((cx, cz)) = next else {
            return;
        };
        done.insert((cx, cz));
        if let Some(f) = &file
            && let Ok(mut out) = std::fs::OpenOptions::new().create(true).append(true).open(f)
        {
            use std::io::Write;
            let _ = writeln!(out, "{cx},{cz}");
        }
        let blocks = match runtime.call_with("generate", &[I32(cx), I32(cz)]) {
            Ok(b) => b,
            Err(e) => {
                log::warn!("1.7.10 mods: their generators failed at chunk {cx},{cz}: {e}");
                return;
            }
        };
        let mut placed = 0;
        for entry in blocks.split(';').filter(|e| !e.is_empty()) {
            let Some((at, now)) = entry.split_once('=') else {
                continue;
            };
            let parts: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = parts[..] else {
                continue;
            };
            let Some(want) = link.to_horizon.get(now).copied() else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            let existing = self.world.block(x, y, z);
            // Only where Horizon has solid ground of its own: not air, fluids or the mods' blocks.
            if existing == link.air || link.to_runtime.contains_key(&existing) || existing == want {
                continue;
            }
            if self.world.set(x, y, z, want).is_ok() {
                placed += 1;
            }
        }
        if placed > 0 {
            log::info!("1.7.10 mods: their generators put {placed} block(s) in chunk {cx},{cz}");
        }
    }

    /// A right click in the air with one of the mods' items (`Item.onItemRightClick`): Some(swing)
    /// when it changed the stack or opened a screen, None to leave the click to the game (food).
    pub(in crate::game) fn java1710_use_item(&mut self, off_hand: bool) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        if self.remote.is_some() {
            return None;
        }
        let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned())?;
        let (name, meta) = runtime_item(&held.item).filter(|(n, _)| !n.starts_with("minecraft:"))?;
        let count = held.count as i32;
        let mut guard = RUNTIME.try_lock().ok()?;
        let runtime = guard.as_mut()?;
        let after = runtime.call_with("rightClick", &[Str(name.clone()), I32(meta), I32(count)]).ok()?;
        let mut used = false;
        // A screen it opened (a pouch): the runtime's container.
        if let Ok(container) = runtime.call_with("container", &[])
            && serde_json::from_str::<serde_json::Value>(&container)
                .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
        {
            self.java1710_sync_in(runtime);
            let container = runtime.call_with("container", &[]).unwrap_or(container);
            self.java1710_show(&container);
            used = true;
        }
        let parts: Vec<&str> = after.splitn(3, ',').collect();
        let now = match parts[..] {
            [n, m, c] => (n.to_string(), m.parse::<i32>().ok()?, c.parse::<i32>().ok()?),
            _ => (String::new(), 0, 0),
        };
        if now != (name.clone(), meta, count) {
            let replaced = if now.2 <= 0 {
                None
            } else {
                horizon_stack(&now.0, now.1 as i64, now.2 as i64)
            };
            self.with_hand(hand, |g| *g.held_mut() = replaced);
            used = true;
        }
        used.then_some(true)
    }

    /// A right click on one of the mods' blocks: their code's `onBlockActivated`. Some(swing)
    /// when it used the click.
    pub(in crate::game) fn java1710_use_block(&mut self, pos: [i32; 3], face: i32, point: [f64; 3], off_hand: bool) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::{F64, I32, Str};
        if self.remote.is_some() {
            return None;
        }
        let state = self.world.block(pos[0], pos[1], pos[2]);
        let mut guard = RUNTIME.try_lock().ok()?;
        let runtime = guard.as_mut()?;
        let link_guard = LINK.lock().unwrap_or_else(|e| e.into_inner());
        let link = link_guard.as_ref()?;
        let [x, y, z] = ints(pos);
        let is_mod = link.to_runtime.contains_key(&state);
        if is_mod {
            Self::java1710_put(runtime, link, pos, state);
            if runtime.call_with("use", &[x.clone(), y.clone(), z.clone(), I32(face)]).ok().as_deref() == Some("true") {
                // A screen the click opened: the mods' container.
                if let Ok(container) = runtime.call_with("container", &[])
                    && serde_json::from_str::<serde_json::Value>(&container)
                        .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
                {
                    // The player's own items go into the runtime's player first: the container's
                    // player slots show them.
                    self.java1710_sync_in(runtime);
                    let container = runtime.call_with("container", &[]).unwrap_or(container);
                    self.java1710_show(&container);
                }
                return Some(true);
            }
        }
        // An item of the mods' (a block, a cable, a tool) used on the block: the runtime's own code places or
        // uses it, as the player looks (stairs and logs face by it) and where the click was.
        let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned())?;
        let (name, meta) = runtime_item(&held.item).filter(|(n, _)| !n.starts_with("minecraft:"))?;
        // The block clicked stands in the runtime as solid ground when it is not one of the mods'.
        if !is_mod && state != link.air {
            let _ = runtime.call_with("set", &[x.clone(), y.clone(), z.clone(), Str("minecraft:stone".into()), I32(0)]);
        }
        let (yaw, pitch) = self.player.as_ref().map_or((0.0, 0.0), |p| (p.yaw, p.pitch));
        let frac = |v: f64, base: i32| (v - f64::from(base)).clamp(0.0, 1.0);
        let count = held.count as i32;
        let after = runtime
            .call_with(
                "useItem",
                &[
                    x,
                    y,
                    z,
                    I32(face),
                    Str(name),
                    I32(meta),
                    I32(count),
                    F64(frac(point[0], pos[0])),
                    F64(frac(point[1], pos[1])),
                    F64(frac(point[2], pos[2])),
                    F64(f64::from(yaw)),
                    F64(f64::from(pitch)),
                ],
            )
            .ok()?;
        if after == "false" {
            return None;
        }
        let left: i32 = after.parse().ok()?;
        if left != count && self.mode != horizon_client::command::args::GameMode::Creative {
            let replaced = (left > 0).then(|| {
                let mut stack = held.clone();
                stack.count = left as u32;
                stack
            });
            self.with_hand(hand, |g| *g.held_mut() = replaced);
        }
        Some(true)
    }
}

/// The 1.7.10 container screen open now: its slots as the runtime last said, and where the panel is.
static OPEN: Mutex<Option<Open>> = Mutex::new(None);

/// The inventory slots that went into the runtime's player (the rest are Horizon's alone).
static SYNCED: Mutex<Vec<bool>> = Mutex::new(Vec::new());

struct Open {
    /// Slot positions in the panel, in the container's order.
    slots: Vec<(i32, i32)>,
    left: i32,
    top: i32,
}

/// The panel's width (vanilla's inventory screens: 176).
const PANEL_W: i32 = 176;

/// A stack of the runtime's (`[name, meta, count]`) as the item operation's SNBT.
fn stack_snbt(stack: &serde_json::Value) -> Option<String> {
    let name = stack.get(0)?.as_str()?;
    let meta = stack.get(1).and_then(serde_json::Value::as_i64).unwrap_or(0);
    let count = stack.get(2).and_then(serde_json::Value::as_i64).unwrap_or(1).max(1);
    let id = {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        let items = mapping.as_ref().map(|m| &m.items);
        items
            .and_then(|m| m.get(&format!("{name}|{meta}")).or_else(|| m.get(&format!("{name}|0"))))
            .cloned()
            .unwrap_or_else(|| name.to_string())
    };
    Some(format!("{{id:\"{id}\",count:{count}}}"))
}

/// Horizon's item id to the 1.7.10 `(name, meta)`, from the mapping's items.
fn runtime_item(id: &str) -> Option<(String, i32)> {
    let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(m) = mapping.as_ref()
        && let Some((key, _)) = m.items.iter().find(|(_, v)| v.as_str() == id)
    {
        let (name, meta) = key.rsplit_once('|')?;
        return Some((name.to_string(), meta.parse().ok()?));
    }
    id.starts_with("minecraft:").then(|| (id.to_string(), 0))
}

/// The 1.7.10 stack back as a Horizon stack.
fn horizon_stack(name: &str, meta: i64, count: i64) -> Option<horizon_items::items::ItemStack> {
    let id = {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        mapping
            .as_ref()
            .and_then(|m| m.items.get(&format!("{name}|{meta}")).or_else(|| m.items.get(&format!("{name}|0"))))
            .cloned()
            .or_else(|| name.starts_with("minecraft:").then(|| name.to_string()))?
    };
    let (tag, _) = horizon_core::nbt::parse_snbt(&format!("{{id:\"{id}\",count:{count}}}")).ok()?;
    horizon_items::item_nbt::item_from_nbt(&tag)
}

impl super::Game<'_> {
    /// Puts the player's inventory stacks the runtime knows into its player (the rest stay out of
    /// its reach), remembering which slots went.
    fn java1710_sync_in(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        let mut synced = vec![false; 36];
        for slot in 0..36usize {
            let stack = self.inventory.get(slot).and_then(|s| s.as_ref());
            let known = stack.and_then(|s| runtime_item(&s.item).map(|(n, m)| (n, m, s.count as i32)));
            let call = match known {
                Some((name, meta, count)) => {
                    synced[slot] = true;
                    runtime.call_with("setSlot", &[I32(slot as i32), Str(name), I32(meta), I32(count)])
                }
                None => runtime.call_with("setSlot", &[I32(slot as i32), Str(String::new()), I32(0), I32(0)]),
            };
            if call.as_deref() == Ok("false") {
                // The runtime has no such item: it stays Horizon's.
                synced[slot] = false;
            }
        }
        *SYNCED.lock().unwrap_or_else(|e| e.into_inner()) = synced;
    }

    /// Takes the runtime player's inventory back into the player's: the slots that went in, and
    /// the empty ones the screen's moves put something in.
    fn java1710_sync_out(&mut self, runtime: &mut forge1710::Runtime1710) {
        let Ok(inv) = runtime.call_with("inventory", &[]) else {
            return;
        };
        let synced = SYNCED.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let mut now: Vec<Option<horizon_items::items::ItemStack>> = vec![None; 36];
        for entry in inv.split(';').filter(|e| !e.is_empty()) {
            let parts: Vec<&str> = entry.splitn(4, ',').collect();
            let [slot, name, meta, count] = parts[..] else {
                continue;
            };
            let (Ok(slot), Ok(meta), Ok(count)) = (slot.parse::<usize>(), meta.parse::<i64>(), count.parse::<i64>()) else {
                continue;
            };
            if slot < 36 {
                now[slot] = horizon_stack(name, meta, count);
            }
        }
        for (slot, stack) in now.into_iter().enumerate() {
            let Some(here) = self.inventory.get_mut(slot) else {
                continue;
            };
            if synced.get(slot).copied().unwrap_or(false) || (here.is_none() && stack.is_some()) {
                *here = stack;
            }
        }
    }

    /// Whether a 1.7.10 container screen is the open one.
    pub(in crate::game) fn java1710_screen_open() -> bool {
        OPEN.lock().unwrap_or_else(|e| e.into_inner()).is_some()
    }

    /// Shows the container the runtime said (`{"class","window","slots":[[x,y,stack|null]],"cursor"}`)
    /// as a mod screen: a panel, the slots, their items, and the stack on the cursor.
    fn java1710_show(&mut self, container: &str) {
        use serde_json::{Value, json};
        let Ok(v) = serde_json::from_str::<Value>(container) else {
            return;
        };
        // Window 0 is the player's own inventory: no screen of a mod's.
        if v.get("window").and_then(Value::as_i64).unwrap_or(0) == 0 {
            return;
        }
        let Some(list) = v.get("slots").and_then(Value::as_array) else {
            return;
        };
        if list.is_empty() {
            return;
        }
        let (gw, gh) = {
            let (w, h) = self.gui_size();
            (w as i32, h as i32)
        };
        let bottom = list.iter().filter_map(|s| s.get(1)?.as_i64()).max().unwrap_or(0) as i32;
        let height = bottom + 16 + 8;
        let (left, top) = ((gw - PANEL_W) / 2, (gh - height) / 2);
        let mut ops = vec![
            json!({"op": "fill", "x0": left - 1, "y0": top - 1, "x1": left + PANEL_W + 1, "y1": top + height + 1, "color": 0xFF000000u32 as i64}),
            json!({"op": "fill", "x0": left, "y0": top, "x1": left + PANEL_W, "y1": top + height, "color": 0xFFC6C6C6u32 as i64}),
        ];
        let mut slots = Vec::new();
        let mut items = Vec::new();
        for slot in list {
            let x = slot.get(0).and_then(Value::as_i64).unwrap_or(0) as i32;
            let y = slot.get(1).and_then(Value::as_i64).unwrap_or(0) as i32;
            slots.push((x, y));
            let (sx, sy) = (left + x, top + y);
            ops.push(json!({"op": "fill", "x0": sx - 1, "y0": sy - 1, "x1": sx + 17, "y1": sy + 17, "color": 0xFF373737u32 as i64}));
            ops.push(json!({"op": "fill", "x0": sx, "y0": sy, "x1": sx + 16, "y1": sy + 16, "color": 0xFF8B8B8Bu32 as i64}));
            if let Some(stack) = slot.get(2).filter(|s| !s.is_null())
                && let Some(snbt) = stack_snbt(stack)
            {
                let count = stack.get(2).and_then(Value::as_i64).unwrap_or(1);
                items.push(json!({"op": "item", "x": sx, "y": sy, "item": snbt}));
                if count > 1 {
                    items.push(json!({"op": "decorations", "x": sx, "y": sy, "item": snbt, "count": count.to_string()}));
                }
            }
        }
        ops.extend(items);
        if let Some(cursor) = v.get("cursor").filter(|c| !c.is_null())
            && let Some(snbt) = stack_snbt(cursor)
        {
            ops.push(json!({"op": "item", "x": 0, "y": 0, "item": snbt, "carried": true}));
        }
        *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = Some(Open { slots, left, top });
        let frame = json!({"window": super::java_screen::CLIENT_WINDOW, "ops": ops});
        self.remote_java_screen(frame.to_string().as_bytes());
    }

    /// Input to the open 1.7.10 container screen (`send_java_screen_input` while it is shown):
    /// a click on a slot is the runtime's `click`; closing releases the container.
    pub(in crate::game) fn java1710_screen_input(&mut self, input: &serde_json::Value) {
        use horizon_jvm_remote::wire::Value::I32;
        let kind = input.get("kind").and_then(serde_json::Value::as_str).unwrap_or_default();
        let Ok(mut guard) = RUNTIME.lock() else {
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        match kind {
            "close" => {
                self.java1710_sync_out(runtime);
                *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = None;
                let _ = runtime.call_with("closeContainer", &[]);
            }
            "press" => {
                let at = |key: &str| input.get(key).and_then(serde_json::Value::as_i64).unwrap_or(-1000) as i32;
                let (x, y) = (at("x"), at("y"));
                let right = input.get("button").and_then(serde_json::Value::as_i64) == Some(3);
                let shift = input.get("mods").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0;
                let hit = {
                    let open = OPEN.lock().unwrap_or_else(|e| e.into_inner());
                    open.as_ref().and_then(|o| {
                        o.slots.iter().position(|(sx, sy)| {
                            (o.left + sx..o.left + sx + 16).contains(&x) && (o.top + sy..o.top + sy + 16).contains(&y)
                        })
                    })
                };
                let Some(slot) = hit else {
                    return;
                };
                // ClickType: 0 pick up, 1 quick move (shift).
                let mode = if shift { 1 } else { 0 };
                match runtime.call_with("click", &[I32(slot as i32), I32(right as i32), I32(mode)]) {
                    Ok(container) => self.java1710_show(&container),
                    Err(e) => log::warn!("1.7.10 mods: a click on a slot failed: {e}"),
                }
            }
            _ => {}
        }
    }
}

// ---- The mods' dimensions (LOTR's Middle-earth): their chunks are the runtime's. ----

use horizon_world::worldgen::mod_generators::{ChunkAccess, ModChunkGenerator};

/// The levels the mods register: Horizon's level id and the runtime's dimension id (empty until
/// their content was made or read back).
pub(in crate::game) fn dimensions() -> Vec<(String, i32)> {
    // The levels are registered before the content root is made: make the content (once) for them.
    let _ = content(Path::new(""));
    let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
    mapping
        .as_ref()
        .map(|m| {
            m.dimensions
                .iter()
                .map(|(id, name)| (format!("{LEVEL_NAMESPACE}:{}", content1710::clean(LEVEL_NAMESPACE, name)), *id))
                .collect()
        })
        .unwrap_or_default()
}

/// The namespace of the levels the 1.7.10 mods' dimensions become.
pub(in crate::game) const LEVEL_NAMESPACE: &str = "forge1710";

/// The chunk generators of those levels, by level id, for the engine's table.
pub(in crate::game) fn chunk_generators() -> Vec<(String, std::sync::Arc<dyn ModChunkGenerator>)> {
    dimensions()
        .into_iter()
        .map(|(level, dimension)| (level, std::sync::Arc::new(Dimension1710 { dimension }) as std::sync::Arc<dyn ModChunkGenerator>))
        .collect()
}

/// A dimension of the runtime, as terrain: the chunk its provider generates.
struct Dimension1710 {
    dimension: i32,
}

/// The Horizon mob that stands in for a runtime mob: by what it is called, else by its size (a person is a
/// villager, a big beast a cow, a small one a chicken).
fn stand_in(name: &str, width: f64, height: f64) -> &'static str {
    let n = name.to_lowercase();
    let has = |words: &[&str]| words.iter().any(|w| n.contains(w));
    if has(&["warg", "wolf", "hound"]) {
        "minecraft:wolf"
    } else if has(&["horse", "pony", "mearas", "rohirric"]) {
        "minecraft:horse"
    } else if has(&["spider", "mirkwood"]) {
        "minecraft:spider"
    } else if has(&["bear"]) {
        "minecraft:polar_bear"
    } else if has(&["camel"]) {
        "minecraft:camel"
    } else if has(&["bird", "crebain", "swan", "seagull", "duck"]) {
        "minecraft:chicken"
    } else if has(&["rabbit", "hare"]) {
        "minecraft:rabbit"
    } else if has(&["deer", "elk", "gemsbok"]) {
        "minecraft:sheep"
    } else if has(&["orc", "uruk", "goblin", "troll", "morgul", "wight", "barrow", "ghost"]) {
        "minecraft:zombie"
    } else if has(&["skeleton"]) {
        "minecraft:skeleton"
    } else if height >= 1.0 && width < 0.8 {
        "minecraft:villager"
    } else if width >= 1.2 {
        "minecraft:cow"
    } else if height < 0.7 {
        "minecraft:chicken"
    } else {
        "minecraft:pig"
    }
}

/// 1.7.10's vanilla blocks under the names the game has them by (what the terrain is made of).
fn vanilla_block(name: &str, meta: i64) -> &'static str {
    match (name, meta) {
        ("minecraft:grass", _) => "grass_block",
        ("minecraft:dirt", 1) => "coarse_dirt",
        ("minecraft:dirt", 2) => "podzol",
        ("minecraft:flowing_water", _) | ("minecraft:water", _) => "water",
        ("minecraft:flowing_lava", _) | ("minecraft:lava", _) => "lava",
        ("minecraft:sand", 1) => "red_sand",
        ("minecraft:stone", 1) | ("minecraft:stone", 2) => "granite",
        ("minecraft:stone", 3) | ("minecraft:stone", 4) => "diorite",
        ("minecraft:stone", 5) | ("minecraft:stone", 6) => "andesite",
        ("minecraft:snow", _) => "snow_block",
        ("minecraft:snow_layer", _) => "snow",
        ("minecraft:log", m) | ("minecraft:log2", m) => match (name, m & 3) {
            ("minecraft:log", 0) => "oak_log",
            ("minecraft:log", 1) => "spruce_log",
            ("minecraft:log", 2) => "birch_log",
            ("minecraft:log", _) => "jungle_log",
            (_, 0) => "acacia_log",
            _ => "dark_oak_log",
        },
        ("minecraft:leaves", m) | ("minecraft:leaves2", m) => match (name, m & 3) {
            ("minecraft:leaves", 0) => "oak_leaves",
            ("minecraft:leaves", 1) => "spruce_leaves",
            ("minecraft:leaves", 2) => "birch_leaves",
            ("minecraft:leaves", _) => "jungle_leaves",
            (_, 0) => "acacia_leaves",
            _ => "dark_oak_leaves",
        },
        ("minecraft:tallgrass", 2) => "fern",
        ("minecraft:tallgrass", _) => "short_grass",
        ("minecraft:planks", 1) => "spruce_planks",
        ("minecraft:planks", 2) => "birch_planks",
        ("minecraft:planks", 3) => "jungle_planks",
        ("minecraft:planks", _) => "oak_planks",
        ("minecraft:stonebrick", _) => "stone_bricks",
        ("minecraft:mossy_cobblestone", _) => "mossy_cobblestone",
        ("minecraft:red_flower", _) => "poppy",
        ("minecraft:yellow_flower", _) => "dandelion",
        ("minecraft:deadbush", _) => "dead_bush",
        ("minecraft:reeds", _) => "sugar_cane",
        ("minecraft:clay", _) => "clay",
        ("minecraft:ice", _) => "ice",
        _ => match name.strip_prefix("minecraft:") {
            // Same name in both: stone, bedrock, gravel, sandstone, cobblestone, air, ores...
            Some("air") => "air",
            Some("stone") => "stone",
            Some("bedrock") => "bedrock",
            Some("sand") => "sand",
            Some("gravel") => "gravel",
            Some("sandstone") => "sandstone",
            Some("cobblestone") => "cobblestone",
            Some("coal_ore") => "coal_ore",
            Some("iron_ore") => "iron_ore",
            Some("gold_ore") => "gold_ore",
            Some("diamond_ore") => "diamond_ore",
            Some("lapis_ore") => "lapis_ore",
            Some("redstone_ore") => "redstone_ore",
            Some("obsidian") => "obsidian",
            Some("packed_ice") => "packed_ice",
            Some("mycelium") => "mycelium",
            Some("netherrack") => "netherrack",
            _ => "air",
        },
    }
}

impl ModChunkGenerator for Dimension1710 {
    fn build_terrain(&self, chunk: &mut dyn ChunkAccess) {
        use horizon_jvm_remote::wire::Value::I32;
        let pos = chunk.pos();
        let min_y = chunk.min_y();
        // Their code may still be starting beside the game's: this chunk waits for it.
        let data = {
            let mut waited = 0;
            loop {
                let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(runtime) = guard.as_mut() {
                    break runtime.call_with("chunk", &[I32(self.dimension), I32(pos.x), I32(pos.z)]);
                }
                drop(guard);
                waited += 1;
                if waited > 600 {
                    log::warn!("1.7.10 mods: their runtime is not up; a chunk of dimension {} stays empty", self.dimension);
                    return;
                }
                std::thread::sleep(Duration::from_millis(200));
            }
        };
        let data = match data {
            Ok(d) => d,
            Err(e) => {
                log::warn!("1.7.10 mods: chunk {} {} of dimension {}: {e}", pos.x, pos.z, self.dimension);
                return;
            }
        };
        let Some((palette, columns)) = data.split_once('#') else {
            return;
        };
        let reverse = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|m| m.reverse.clone()).unwrap_or_default();
        let ups: std::collections::HashSet<String> = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|m| m.forward.keys().filter(|n| n.ends_with("_up")).cloned().collect()).unwrap_or_default();
        // The palette's blocks by name, for a door's upper half to be put on its lower one.
        let names: Vec<String> = palette
            .split(';')
            .map(|key| reverse.get(key).cloned().unwrap_or_default())
            .collect();
        let states: Vec<Option<BlockStateId>> = palette
            .split(';')
            .map(|key| {
                let (name, meta) = key.rsplit_once('|').unwrap_or((key, "0"));
                let meta: i64 = meta.parse().unwrap_or(0);
                let block = match reverse.get(key) {
                    Some(modded) => modded.clone(),
                    None if name.starts_with("minecraft:") => vanilla_block(name, meta).to_string(),
                    None => return None,
                };
                (block != "air").then(|| chunk.state(&block))
            })
            .collect();
        for (column, runs) in columns.split('|').enumerate() {
            let (x, z) = ((column / 16) as i32, (column % 16) as i32);
            let mut y = 0;
            let mut below: Option<usize> = None;
            for run in runs.split(',') {
                let Some((index, count)) = run.split_once(':') else {
                    continue;
                };
                let (Ok(index), Ok(count)) = (index.parse::<usize>(), count.parse::<i32>()) else {
                    continue;
                };
                let mut state = states.get(index).copied().flatten();
                // A door's upper half over its lower one: the upper block of that shape.
                if let (Some(low), Some(up)) = (below, names.get(index))
                    && up.ends_with("_up")
                    && let Some(lower) = names.get(low)
                    && !lower.ends_with("_up")
                    && ups.contains(&format!("{lower}_up"))
                {
                    state = Some(chunk.state(&format!("{lower}_up")));
                }
                if let Some(state) = state {
                    for dy in 0..count {
                        chunk.set_block([pos.x * 16 + x, min_y + y + dy, pos.z * 16 + z], state);
                    }
                }
                below = Some(index);
                y += count;
            }
        }
    }
}

// ---- The mods' dimensions' biomes: the runtime's biome provider, as Horizon's biome source. ----

use horizon_world::worldgen::mod_biome_sources::ModBiomeSource;

/// The vanilla biomes a 1.7.10 biome becomes, in the order `Biomes1710::possible_biomes` lists them.
const BIOMES: [&str; 16] = [
    "minecraft:plains",
    "minecraft:forest",
    "minecraft:desert",
    "minecraft:taiga",
    "minecraft:snowy_plains",
    "minecraft:swamp",
    "minecraft:savanna",
    "minecraft:jungle",
    "minecraft:river",
    "minecraft:ocean",
    "minecraft:badlands",
    "minecraft:birch_forest",
    "minecraft:windswept_hills",
    "minecraft:beach",
    "minecraft:snowy_taiga",
    "minecraft:dark_forest",
];

/// The biomes of the 4x4 quart columns of a chunk's quart cell, by dimension and the quart cell's origin.
static BIOME_CACHE: std::sync::LazyLock<Mutex<HashMap<(i32, i32, i32), [u16; 16]>>> = std::sync::LazyLock::new(Default::default);

/// A 1.7.10 biome (its name, temperature and rainfall) as an index into [`BIOMES`]: by what it is called, else by climate.
fn biome_index(name: &str, temperature: f64, rainfall: f64) -> u16 {
    let n = name.to_lowercase();
    let has = |words: &[&str]| words.iter().any(|w| n.contains(w));
    if has(&["ocean", "sea"]) {
        9
    } else if has(&["river", "lake", "water"]) {
        8
    } else if has(&["beach", "shore"]) {
        13
    } else if has(&["swamp", "marsh", "mere", "fen", "bog", "mire"]) {
        5
    } else if has(&["desert", "dune"]) {
        2
    } else if has(&["badlands", "mesa"]) {
        10
    } else if has(&["jungle", "tauredain", "rainforest"]) {
        7
    } else if has(&["savanna", "harondor", "harad"]) {
        6
    } else if has(&["ice", "snow", "forodwaith", "frozen", "glacier"]) {
        4
    } else if has(&["forochel", "taiga"]) {
        if temperature < 0.2 { 14 } else { 3 }
    } else if has(&["mirkwood", "dark", "fangorn", "dol guldur", "dolguldur"]) {
        15
    } else if has(&["birch", "lothlorien", "lorien", "wood", "forest", "eryn"]) {
        if has(&["birch", "lothlorien", "lorien"]) { 11 } else { 1 }
    } else if has(&["mountain", "hill", "ered", "misty", "peak", "alps", "ridge", "downs", "wold"]) {
        12
    } else if has(&["shire", "plain", "field", "rohan", "gondor", "anorien", "dale", "meadow", "pasture", "land"]) {
        0
    } else if temperature < 0.15 {
        4
    } else if temperature < 0.3 {
        3
    } else if temperature > 1.5 && rainfall < 0.2 {
        2
    } else if rainfall > 0.6 {
        1
    } else {
        0
    }
}

/// A dimension of the runtime as a biome source: one runtime call per chunk's quart cell, kept.
struct Biomes1710 {
    dimension: i32,
    names: Vec<String>,
    /// The runtime's biome id to its place in `names` (after the 16 vanilla ones): the biomes of the content, with their colours.
    own: HashMap<i32, u16>,
}

impl ModBiomeSource for Biomes1710 {
    fn possible_biomes(&self) -> &[String] {
        &self.names
    }
    fn noise_biome(&self, quart: [i32; 3], _seed: i64) -> u16 {
        use horizon_jvm_remote::wire::Value::I32;
        let (origin_x, origin_z) = (quart[0].div_euclid(4) * 4, quart[2].div_euclid(4) * 4);
        let key = (self.dimension, origin_x, origin_z);
        let slot = (quart[0] - origin_x) as usize * 4 + (quart[2] - origin_z) as usize;
        if let Some(found) = BIOME_CACHE.lock().unwrap_or_else(|e| e.into_inner()).get(&key) {
            return found[slot];
        }
        // Not asked yet: the runtime says the whole cell, and its code may still be starting (plains until it is up).
        let said = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let Some(runtime) = guard.as_mut() else {
                return 0;
            };
            runtime.call_with("biomes", &[I32(self.dimension), I32(origin_x), I32(origin_z)])
        };
        let Ok(said) = said else {
            return 0;
        };
        let mut cell = [0u16; 16];
        for (i, entry) in said.split(';').take(16).enumerate() {
            let mut parts = entry.split('|');
            let name = parts.next().unwrap_or_default();
            let temperature = parts.next().and_then(|t| t.parse().ok()).unwrap_or(0.5);
            let rainfall = parts.next().and_then(|t| t.parse().ok()).unwrap_or(0.5);
            let id: Option<i32> = parts.next().and_then(|t| t.parse().ok());
            cell[i] = id.and_then(|id| self.own.get(&id).copied()).unwrap_or_else(|| biome_index(name, temperature, rainfall));
        }
        BIOME_CACHE.lock().unwrap_or_else(|e| e.into_inner()).insert(key, cell);
        cell[slot]
    }
}

/// The biome sources of the mods' dimensions, by the id their level stems name (the level's own id).
pub(in crate::game) fn biome_sources() -> Vec<(String, std::sync::Arc<dyn ModBiomeSource>)> {
    dimensions()
        .into_iter()
        .map(|(level, dimension)| {
            let mut names: Vec<String> = BIOMES.iter().map(|b| (*b).to_string()).collect();
            let mut own = HashMap::new();
            let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
            for (id, biome) in mapping.as_ref().map(|m| m.biomes.clone()).unwrap_or_default() {
                own.insert(id, names.len() as u16);
                names.push(biome);
            }
            (level, std::sync::Arc::new(Biomes1710 { dimension, names, own }) as std::sync::Arc<dyn ModBiomeSource>)
        })
        .collect()
}
