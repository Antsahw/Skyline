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
pub(in crate::game) fn content(_base: &Path) -> Vec<PathBuf> {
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
        if let Err(e) = runtime.call_with("set", &[x, y, z, Str(name.clone()), I32(*meta as i32)]) {
            log::warn!("1.7.10 mods: a block of theirs at {pos:?} was not put: {e}");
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
        // What is not there any more.
        let mut kept = Vec::with_capacity(known.len());
        for (pos, state) in known.drain(..) {
            if self.world.block(pos[0], pos[1], pos[2]) == state {
                kept.push((pos, state));
            } else if self.world.loaded(pos[0], pos[2]) {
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
            let here = self.world.block(x, y, z);
            // Horizon's own blocks stay: only the mods' blocks and air are the runtime's to change.
            if here != want && (want == link.air && link.to_runtime.contains_key(&here) || link.to_runtime.contains_key(&want)) {
                let _ = self.world.set(x, y, z, want);
                known.retain(|(q, _)| *q != [x, y, z]);
                if want != link.air {
                    known.push(([x, y, z], want));
                }
            }
        }
    }

    /// A right click on one of the mods' blocks: their code's `onBlockActivated`. Some(swing)
    /// when it used the click.
    pub(in crate::game) fn java1710_use_block(&mut self, pos: [i32; 3], face: i32, _point: [f64; 3], _off_hand: bool) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::I32;
        if self.remote.is_some() {
            return None;
        }
        let state = self.world.block(pos[0], pos[1], pos[2]);
        let mut guard = RUNTIME.try_lock().ok()?;
        let runtime = guard.as_mut()?;
        let link_guard = LINK.lock().unwrap_or_else(|e| e.into_inner());
        let link = link_guard.as_ref()?;
        link.to_runtime.get(&state)?;
        Self::java1710_put(runtime, link, pos, state);
        let [x, y, z] = ints(pos);
        let used = runtime.call_with("use", &[x, y, z, I32(face)]).ok()?;
        (used == "true").then_some(true)
    }
}
