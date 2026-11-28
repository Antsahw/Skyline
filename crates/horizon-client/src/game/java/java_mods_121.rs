// game-module-cfg: feature = "java-mods-121"
//! Fabric 1.21.1 mods (docs/java-bridge-121.md): when `mods-java-fabric-1.21.1/` beside `options.txt` holds
//! jars, their blocks, items and assets become content mods the game loads like any other. The jars
//! run unmodified in a JVM of their own (horizon-jvm-remote's `boot121`), which writes what they
//! register (`content121`); the result is cached under the jars' stamp. The runtime stays up after
//! (or starts beside the game's start when the content came from the cache) for the mods' code to
//! run in Horizon's world (`mirror121`).
//!
//! Needs, on this machine, what Mojang's files make (never shipped): `fetch121.py`'s folder
//! (`HORIZON_121_CACHE`, default `~/.cache/horizon-121`) and `build121.sh`'s platform jar in it.
//! Without them the game says which command to run and starts without the 1.21.1 mods.

use horizon_jvm_remote::boot120::{self, Fabric120, Side};
use horizon_jvm_remote::boot121::{self, Runtime121};
use horizon_jvm_remote::content121;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

/// The folder beside `options.txt` that holds the 1.21.1 Fabric mods.
pub(in crate::game) const DIR: &str = "mods-java-fabric-1.21.1";

/// The running 1.21.1 runtime, once booted.
static RUNTIME: Mutex<Option<Runtime121>> = Mutex::new(None);

/// The namespaces of the 1.21.1 mods' content.
static NAMESPACES: RwLock<Option<HashSet<String>>> = RwLock::new(None);

/// The runtime, once up (None while it boots or when it doesn't run).
pub(in crate::game) fn runtime() -> &'static Mutex<Option<Runtime121>> {
    &RUNTIME
}

/// Whether `id` ("ns:name") belongs to one of the 1.21.1 mods.
pub(in crate::game) fn owns(id: &str) -> bool {
    id.split_once(':').is_some_and(|(ns, _)| {
        NAMESPACES
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .is_some_and(|n| n.contains(ns))
    })
}

fn dir() -> PathBuf {
    super::Game::options_path().with_file_name(DIR)
}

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

/// fetch121.py's folder for 1.21.1.
fn install() -> PathBuf {
    std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .or_else(|| std::env::var_os("USERPROFILE"))
                .map(|h| PathBuf::from(h).join(".cache").join("horizon-121"))
        })
        .unwrap_or_default()
        .join("1.21.1")
}

fn home() -> PathBuf {
    super::mods::horizon_cache().join("java-121-fabric")
}

fn platform_jar() -> PathBuf {
    install().join("horizon/platform121.jar")
}

/// What the content cache is stamped with: the jars and the bridge's platform jar.
fn stamped(jars: &[PathBuf]) -> Vec<PathBuf> {
    let mut all = jars.to_vec();
    all.push(platform_jar());
    all
}

fn start(dir: &Path, home: &Path) -> Result<(Runtime121, String), String> {
    let install = install();
    if !install.join("launch.json").exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/fetch121.py)",
            install.display()
        ));
    }
    let platform = platform_jar();
    if !platform.exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/build121.sh)",
            platform.display()
        ));
    }
    let bridge = home.join("bridge121.jar");
    horizon_jvm_remote::write_bridge120(&bridge)?;
    boot121::start(&Fabric120 {
        java: boot120::find_java(),
        install,
        bridge,
        game_dir: home.join("game"),
        mods: Some(dir.to_path_buf()),
        platform: Some(platform),
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(|line: &str| log::info!("{line}")),
    })
}

fn keep(mut runtime: Runtime121, resources: &Path) {
    match horizon_jvm_remote::states121::States121::from_facts(resources) {
        Ok(states) => runtime.set_states(states),
        Err(e) => log::warn!("1.21.1 mods: Horizon's block states are not known: {e}"),
    }
    log::info!("1.21.1 mods: their code runs");
    if let Some(old) = RUNTIME
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .replace(runtime)
    {
        old.stop();
    }
}

fn remember_namespaces(folders: &[PathBuf]) {
    let names: HashSet<String> = folders
        .iter()
        .filter_map(|f| f.file_name())
        .map(|n| n.to_string_lossy().into_owned())
        .collect();
    *NAMESPACES.write().unwrap_or_else(|e| e.into_inner()) = Some(names);
}

/// The content mods made from the jars in `mods-java-fabric-1.21.1/`, for the game's content root over
/// `base` (the prepared tables): read back from the cache when the jars are the ones they were
/// made from, else made now with the 1.21.1 runtime (which then stays up).
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    let dir = dir();
    let jars = jars(&dir);
    if jars.is_empty() {
        return Vec::new();
    }
    let home = home();
    let cache = home.join("content");
    let resources = base.to_path_buf();
    if let Some(folders) = content121::cached(&stamped(&jars), &cache) {
        log::info!("1.21.1 mods: {} content mod(s) from the cache", folders.len());
        remember_namespaces(&folders);
        // Their code: the runtime boots beside the game's start (clicks pass until it's up).
        let (dir, home) = (dir.clone(), home.clone());
        let started = std::thread::Builder::new()
            .name("1.21.1 runtime start".into())
            .spawn(move || match start(&dir, &home) {
                Ok((runtime, _)) => keep(runtime, &resources),
                Err(e) => log::warn!("1.21.1 mods: their code doesn't run: {e}"),
            });
        if let Err(e) = started {
            log::warn!("1.21.1 mods: their code doesn't run: {e}");
        }
        return folders;
    }
    let started = std::time::Instant::now();
    log::info!(
        "1.21.1 mods: making the content of {} jar(s) (once for this set of mods)",
        jars.len()
    );
    let made = start(&dir, &home).and_then(|(mut runtime, _)| {
        let built = content121::build(&mut runtime, &jars, Some(base), &cache, &|l| {
            log::info!("{l}")
        });
        keep(runtime, base);
        built
    });
    match made {
        Ok(folders) => {
            let _ = std::fs::write(cache.join("stamp"), content121::stamp(&stamped(&jars)));
            log::info!(
                "1.21.1 mods: {} content mod(s) made in {} ms",
                folders.len(),
                started.elapsed().as_millis()
            );
            remember_namespaces(&folders);
            folders
        }
        Err(e) => {
            log::warn!("1.21.1 mods: their content was not made: {e}");
            Vec::new()
        }
    }
}

/// How long a click waits for a busy runtime before it passes (a person is waiting on it).
const BUSY_WAIT: Duration = Duration::from_millis(1500);

/// A click on `pos` with `item`: the 1.21.1 mods' own code runs it (vanilla's useItemOn) on
/// `world`, if the clicked block or the held item is one of theirs. `None` lets the game go on (no
/// 1.21.1 mod involved, the runtime not up yet or busy, or the call failed); else what the click
/// did (`Used121`: result, the held stack after, a menu, the blocks it set), for the caller to apply.
#[allow(clippy::too_many_arguments)]
pub(in crate::game) fn use_block(
    world: &dyn horizon_jvm_remote::mirror120::World120,
    player: (&str, &str),
    dimension: &str,
    pos: [i32; 3],
    clicked: &str,
    item: &str,
    count: i32,
    creative: bool,
) -> Option<horizon_jvm_remote::mirror121::Used121> {
    if !owns(clicked) && !owns(item) {
        return None;
    }
    let until = std::time::Instant::now() + BUSY_WAIT;
    let mut guard = loop {
        match RUNTIME.try_lock() {
            Ok(guard) => break guard,
            Err(std::sync::TryLockError::Poisoned(e)) => break e.into_inner(),
            Err(std::sync::TryLockError::WouldBlock) => {
                if std::time::Instant::now() >= until {
                    log::warn!("1.21.1 mods: their runtime was busy; this click did nothing");
                    return None;
                }
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    };
    let runtime = guard.as_mut()?;
    match runtime.use_block_in_world(world, player, dimension, pos, item, count, creative) {
        Ok(used) => Some(used),
        Err(e) => {
            log::warn!("1.21.1 mods: using {clicked} failed: {e}");
            None
        }
    }
}

impl super::Game<'_> {
    /// The player acting now right-clicks the block at `pos`: when the block or the held item is a
    /// 1.21.1 mod's, the mods' code runs it (vanilla 1.21.1's useItemOn) on this world, and what it
    /// set, dropped and did to the held stack lands here. Some(swing) when it was used; None to
    /// let the game go on. A menu it opens is not shown yet.
    pub(in crate::game) fn java121_use_block(
        &mut self,
        pos: [i32; 3],
        face: i32,
        point: [f64; 3],
        off_hand: bool,
    ) -> Option<bool> {
        let _ = (face, point);
        if self.remote.is_some() {
            // A client of a server: the click reaches the runtime where that server runs it.
            return None;
        }
        let hand = if off_hand {
            super::Hand::Off
        } else {
            super::Hand::Main
        };
        let held = self.with_hand(hand, |g| g.held().cloned());
        let registry = self.pack.assets.registry;
        let clicked = super::java_mods_120::state_name(
            registry,
            self.world.block(pos[0], pos[1], pos[2]),
        );
        let item = held
            .as_ref()
            .map(|h| h.item.to_string())
            .unwrap_or_default();
        let count = held.as_ref().map_or(0, |h| h.count as i32);
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let used = use_block(
            &super::java_mods_120::Level(self),
            (&actor, &name),
            &dimension,
            pos,
            &clicked,
            &item,
            count,
            creative,
        )?;
        let out = &used.outcome;
        self.apply_java120(&dimension, &out.set, &out.block_entities, &out.spawned);
        if let Some((kind, _)) = &used.menu {
            log::info!("1.21.1 mods: their menu {kind} opened (menus are not shown yet)");
        }
        // The held stack as the mods' code left it (worn, used up, turned into another).
        if (used.item.as_str(), used.count) != (item.as_str(), count) {
            self.with_hand(hand, |g| {
                let extra = g.held().and_then(|h| h.extra.clone());
                let damage = g.held().map_or(0, |h| h.damage);
                *g.held_mut() = (used.count > 0 && used.item != "minecraft:air").then(|| {
                    horizon_client::items::ItemStack {
                        item: used.item.as_str().into(),
                        count: used.count as u32,
                        damage,
                        extra: if used.item == item { extra } else { None },
                    }
                });
            });
        }
        // result 2 = SUCCESS (swing), 1 = CONSUME (no swing), 0 = PASS.
        if used.result != 0 {
            return Some(used.result == 2);
        }
        // An empty hand passing on one of their blocks is consumed all the same.
        if owns(&clicked) && held.is_none() {
            return Some(false);
        }
        None
    }
}

impl super::Game<'_> {
    /// One tick of the 1.21.1 mods in the level running now: their block entities' tickers (a
    /// machine works), then Fabric's server tick events; what they did lands here. A runtime busy
    /// with something else misses this tick (a tick is every 50 ms; nobody waits on it).
    pub(in crate::game) fn tick_java121(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let registry = self.pack.assets.registry;
        // Their block entities, which Horizon keeps as `BlockEntity::Mod`, of blocks that are
        // the 1.21.1 mods' own.
        let mut positions: Vec<[i32; 3]> = Vec::new();
        for ((x, y, z), entity) in &self.world.block_entities {
            if matches!(entity, horizon_client::containers::BlockEntity::Mod(_))
                && owns(&super::java_mods_120::state_name(
                    registry,
                    self.world.block(*x, *y, *z),
                ))
            {
                positions.push([*x, *y, *z]);
            }
        }
        let dimension = self.dim.id().to_owned();
        let ticked = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let world = super::java_mods_120::Level(self);
            let mut outcomes = Vec::new();
            if !positions.is_empty() {
                outcomes.push(
                    runtime
                        .tick_block_entities_in_world(&world, &dimension, &positions)
                        .map(|(_, out)| out),
                );
            }
            outcomes.push(runtime.server_tick_in_world(&world));
            outcomes
        };
        for outcome in ticked {
            match outcome {
                Ok(out) => {
                    self.apply_java120(&dimension, &out.set, &out.block_entities, &out.spawned);
                }
                Err(e) => tick_failed_once(&e),
            }
        }
    }
}

/// A failed tick is said once (it would repeat every 50 ms).
fn tick_failed_once(e: &str) {
    static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
        log::warn!("1.21.1 mods: a tick failed: {e}");
    }
}

impl super::Game<'_> {
    /// The player acting now broke the block at `pos` (it was `state`): Fabric's
    /// `PlayerBlockBreakEvents.AFTER` for the 1.21.1 mods that listen; what they did lands here.
    pub(in crate::game) fn java121_after_break(
        &mut self,
        pos: [i32; 3],
        state: horizon_world::registry::BlockStateId,
    ) {
        if self.remote.is_some() {
            return;
        }
        let state = super::java_mods_120::state_name(self.pack.assets.registry, state);
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let broke = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.after_break_in_world(
                &super::java_mods_120::Level(self),
                (&actor, &name),
                &dimension,
                pos,
                &state,
                creative,
            )
        };
        match broke {
            Ok(out) => self.apply_java120(&dimension, &out.set, &out.block_entities, &out.spawned),
            Err(e) => log::warn!("1.21.1 mods: after breaking {state}: {e}"),
        }
    }
}
