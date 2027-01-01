// game-module-cfg: feature = "java-mods-121"
//! Fabric 1.21.1 mods (docs/java-bridge-121.md): when `mods-java-fabric-1.21.1/` beside `options.txt` holds
//! jars (or, without them, NeoForge 1.21.1's `mods-java-neoforge-1.21.1/`: the runtime is then
//! NeoForge's own game, horizon-jvm-remote's `neoforge121`, with the same platform calls), their blocks, items and assets become content mods the game loads like any other. The jars
//! run unmodified in a JVM of their own (horizon-jvm-remote's `boot121`), which writes what they
//! register (`content121`); the result is cached under the jars' stamp. The runtime stays up after
//! (or starts beside the game's start when the content came from the cache) for the mods' code to
//! run in Horizon's world (`mirror121`).
//!
//! Needs, on this machine, what Mojang's files make (never shipped): `fetch120.py --runtime fabric121`'s folder
//! (`HORIZON_121_CACHE`, default `~/.cache/horizon-121`) and `build121.sh`'s platform jar in it.
//! Without them the game says which command to run and starts without the 1.21.1 mods.

use horizon_client::spans::time as span;
use horizon_jvm_remote::boot120::{self, Fabric120, Side};
use horizon_jvm_remote::boot121::{self, Runtime121};
use horizon_jvm_remote::content121;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

/// The folder beside `options.txt` that holds the 1.21.1 Fabric mods.
pub(in crate::game) const DIR: &str = "mods-java-fabric-1.21.1";

/// The folder beside `options.txt` that holds the NeoForge 1.21.1 mods.
pub(in crate::game) const NEO_DIR: &str = horizon_jvm_remote::neoforge121::MODS_FOLDER;

/// The loaders the 1.21.1 runtime runs: one runtime each, Fabric's when its folder has jars and
/// NeoForge's when its does, side by side (`Runtime121::join`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Loader121 {
    Fabric,
    NeoForge,
}

/// The runtimes booted and waiting for their sibling: `EXPECTED` loaders have jars, and when that many
/// are up they are joined into `RUNTIME` (Fabric's first, NeoForge's beside it).
static BOOTED: Mutex<Vec<(Loader121, Runtime121)>> = Mutex::new(Vec::new());
static EXPECTED: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
/// The namespaces of NeoForge's mods (the second runtime's).
static NEO_NAMESPACES: std::sync::LazyLock<Mutex<HashSet<String>>> = std::sync::LazyLock::new(|| Mutex::new(HashSet::new()));

/// The running 1.21.1 runtime, once booted.
static RUNTIME: Mutex<Option<Runtime121>> = Mutex::new(None);

/// The world and dimension whose saved scheduled ticks the runtime holds now.
static LOADED_TICKS: Mutex<Option<(std::path::PathBuf, String)>> = Mutex::new(None);

/// The world whose players' mod data the runtime was given, and whether it took it (only then is
/// it saved back: saving after a failed load would drop what the file held).
static LOADED_PLAYERS: Mutex<Option<(std::path::PathBuf, bool)>> = Mutex::new(None);

/// What the 1.21.1 mods keep on the world's players (a worn backpack).
fn players_path(root: &std::path::Path) -> std::path::PathBuf {
    root.join("data/skyline/players121.json")
}

/// The world whose folder the runtime keeps the mods' data in ([`data_path`]).
static LOADED_DATA: Mutex<Option<std::path::PathBuf>> = Mutex::new(None);

/// What the 1.21.1 mods keep in a world itself (`SavedData`), a folder a loader in it.
fn data_path(root: &std::path::Path) -> std::path::PathBuf {
    let root = std::path::absolute(root).unwrap_or_else(|_| root.to_owned());
    root.join("data/skyline/mods121")
}

fn ticks_path(root: &std::path::Path, dimension: &str) -> std::path::PathBuf {
    horizon_client::save::dimension_dir(root, dimension).join("data/skyline/ticks121.json")
}

/// Each player's operations of the last frame, drawn again while the runtime is busy (without
/// them an overlay, a goggles tooltip, blinked).
static LAST_HUD: Mutex<Option<std::collections::HashMap<String, Vec<serde_json::Value>>>> = Mutex::new(None);

/// What the 1.21.1 mods draw on a player's HUD this tick (the operations to add to the 1.20.1
/// mods'), after a tick of their client half for that player; and, as the operation `world`,
/// what they draw in the world itself ([`view`]). None without a runtime.
pub(in crate::game) fn hud_ops(
    game: &mut super::Game<'_>,
    uuid: &str,
    name: &str,
    state: &str,
    size: (i32, i32),
) -> Option<Vec<serde_json::Value>> {
    let last = || {
        LAST_HUD
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .and_then(|l| l.get(uuid).cloned())
    };
    let mut state: serde_json::Value = serde_json::from_str(state).ok()?;
    if let Some(state) = state.as_object_mut() {
        input::remember_keys(uuid, state);
        input::tell_player(game, state);
    }
    let frame = {
        // Waited for a moment, which the chunk workers step aside for: the mods' client tick is in
        // it, and one that is always skipped while terrain generates sees no aim and no keys.
        let Some(mut guard) = lock_runtime_for(TICK_WAIT) else {
            return last();
        };
        let runtime = guard.as_mut()?;
        runtime.hud_frame_in_world(
            &Level121(super::java_mods_120::Level(game)),
            uuid,
            name,
            &state.to_string(),
            size.0,
            size.1,
        )
    };
    let (frame, out) = match frame {
        Ok(frame) => frame,
        Err(e) => {
            static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
            if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
                log::warn!("1.21.1 mods: their HUD can't be drawn: {e}");
            }
            return last();
        }
    };
    // What their client half sent its server half, its particles and sounds.
    let dimension = game.dim.id().to_owned();
    game.apply_java121(&dimension, &out);
    game.java121_run_server_packets();
    let Ok(serde_json::Value::Array(ops)) = serde_json::from_str(&frame) else {
        return None;
    };
    LAST_HUD
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(Default::default)
        .insert(uuid.to_owned(), ops.clone());
    Some(ops)
}

/// The mods' lines for a stack's tooltip (`Runtime121::tooltip_in_world`), or None while the
/// runtime is busy or down.
pub(in crate::game) fn tooltip(game: &mut super::Game<'_>, stack: &str, flags: u8) -> Option<(String, String)> {
    let mut guard = lock_runtime_for(TICK_WAIT)?;
    let runtime = guard.as_mut()?;
    runtime
        .tooltip_in_world(&Level121(super::java_mods_120::Level(game)), stack, flags)
        .map_err(|e| log::warn!("1.21.1 mods: a tooltip failed: {e}"))
        .ok()
}

/// Whether the runtime is up (a busy one is).
pub(in crate::game) fn up() -> bool {
    RUNTIME.try_lock().map_or(true, |r| r.is_some())
}

/// The generator's threads take the runtime one after another: whoever waits here is woken as the one before is done, and
/// only the game's thread is waited out by the clock ([`worker_lock`]).
static WORKERS: std::sync::Mutex<()> = std::sync::Mutex::new(());

thread_local! {
    static WAITED: std::cell::Cell<std::time::Duration> = const { std::cell::Cell::new(std::time::Duration::ZERO) };
}

/// How long this thread has waited for the runtime so far.
pub(in crate::game) fn waited() -> std::time::Duration {
    WAITED.get()
}

fn worker_turn() -> std::sync::MutexGuard<'static, ()> {
    let started = std::time::Instant::now();
    let turn = WORKERS.lock().unwrap_or_else(|e| e.into_inner());
    WAITED.set(WAITED.get() + started.elapsed());
    turn
}

/// How long after a call of the game's a generator thread leaves the runtime to it: a tick makes one call after another,
/// and with a feature let in between each it waited for as many features as it has calls.
const GAMES_TURN: Duration = Duration::from_millis(3);
/// How long a generator thread lets the game go first at most.
const WORKER_PATIENCE: Duration = Duration::from_millis(60);

/// When the game last had the runtime, in microseconds since [`since_start`]'s first use.
static GAME_HAD: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

fn since_start() -> Duration {
    static START: std::sync::OnceLock<std::time::Instant> = std::sync::OnceLock::new();
    START.get_or_init(std::time::Instant::now).elapsed()
}

/// The runtime in a generator thread's hands, and the turn that goes with it.
struct Worker {
    guard: std::sync::MutexGuard<'static, Option<Runtime121>>,
    _turn: std::sync::MutexGuard<'static, ()>,
}

impl std::ops::Deref for Worker {
    type Target = Option<Runtime121>;
    fn deref(&self) -> &Self::Target {
        &self.guard
    }
}

impl std::ops::DerefMut for Worker {
    fn deref_mut(&mut self) -> &mut Self::Target {
        &mut self.guard
    }
}

/// The runtime for a generator thread, once it is its turn. The game's own calls (a machine's tick, a screen, a click) go
/// first; one that takes long is waited for, as a feature that isn't placed is missing from the world for good. Every
/// generator thread comes through here: one that didn't take its turn was taken for the game by the others, who left the
/// runtime alone for [`GAMES_TURN`] after each of its calls.
fn worker_lock() -> Result<Worker, String> {
    use std::sync::atomic::Ordering;
    let turn = worker_turn();
    let started = std::time::Instant::now();
    let out = loop {
        let free = if GAME_WAITING.load(Ordering::Acquire) == 0 { RUNTIME.try_lock().ok() } else { None };
        match free {
            Some(guard) => {
                let since = since_start().saturating_sub(Duration::from_micros(GAME_HAD.load(Ordering::Relaxed)));
                if since >= GAMES_TURN || started.elapsed() >= WORKER_PATIENCE {
                    break Ok(Worker { guard, _turn: turn });
                }
            }
            None => GAME_HAD.store(since_start().as_micros() as u64, Ordering::Relaxed),
        }
        if started.elapsed() > Duration::from_secs(20) {
            break Err("the 1.21.1 runtime is busy".into());
        }
        std::thread::sleep(Duration::from_micros(100));
    };
    WAITED.set(WAITED.get() + started.elapsed());
    out
}

/// A mod's feature placed on the chunks being generated (worldgen threads: the runtime within a
/// moment, else not placed this time).
pub(in crate::game) fn place_feature(
    region: &dyn horizon_jvm_remote::mirror120::World120,
    place: &horizon_jvm_remote::mirror120::PlaceFeature,
) -> Result<(bool, horizon_jvm_remote::mirror121::Outcome), String> {
    let mut guard = worker_lock()?;
    let runtime = guard.as_mut().ok_or("the 1.21.1 runtime is down")?;
    runtime.place_feature_in_world(&Level121Ref(region), place)
}

/// The runtime for a structure of the mods' own (worldgen threads), else an error.
fn runtime_for_worldgen() -> Result<Worker, String> {
    let guard = worker_lock()?;
    if guard.is_some() { Ok(guard) } else { Err("the 1.21.1 runtime is down".into()) }
}

/// Whether a mod's block lasts on that ground (`canSurvive`), by Horizon's state strings.
pub(in crate::game) fn lasts_on(plant: &str, ground: &str) -> Result<bool, String> {
    let mut guard = runtime_for_worldgen()?;
    let runtime = guard.as_mut().ok_or("the 1.21.1 runtime is down")?;
    runtime.lasts_on_in_world(&NoWorld, plant, ground)
}

pub(in crate::game) fn placement_chunk(set: &str, seed: i64, chunk: [i32; 2]) -> Result<bool, String> {
    let mut guard = runtime_for_worldgen()?;
    let runtime = guard.as_mut().ok_or("the 1.21.1 runtime is down")?;
    runtime.placement_chunk_in_world(&NoWorld, set, seed, chunk)
}

pub(in crate::game) fn structure_start(
    region: &dyn horizon_jvm_remote::mirror120::World120,
    dimension: &str,
    structure: &str,
    seed: i64,
    chunk: [i32; 2],
) -> Result<Option<horizon_jvm_remote::mirror120::StructureStart120>, String> {
    let mut guard = runtime_for_worldgen()?;
    let runtime = guard.as_mut().ok_or("the 1.21.1 runtime is down")?;
    runtime.structure_start_in_world(&Level121Ref(region), dimension, structure, seed, chunk)
}

pub(in crate::game) fn structure_place(
    region: &dyn horizon_jvm_remote::mirror120::World120,
    dimension: &str,
    handle: i64,
    seed: i64,
    chunk: [i32; 2],
    step: i32,
) -> Result<(bool, horizon_jvm_remote::mirror121::Outcome), String> {
    let mut guard = runtime_for_worldgen()?;
    let runtime = guard.as_mut().ok_or("the 1.21.1 runtime is down")?;
    runtime.structure_place_in_world(&Level121Ref(region), dimension, handle, seed, chunk, 0, step)
}

/// No world to read (a placement rule asks nothing of it).
struct NoWorld;

impl horizon_jvm_remote::mirror120::World120 for NoWorld {
    fn block_state(&self, _: &str, _: i32, _: i32, _: i32) -> Option<String> {
        None
    }
}

/// The players the mods opened a screen for themselves since the last call.
pub(in crate::game) fn opened_screens(game: &mut super::Game<'_>) -> Vec<String> {
    let Ok(mut guard) = RUNTIME.try_lock() else {
        return Vec::new();
    };
    let Some(runtime) = guard.as_mut() else {
        return Vec::new();
    };
    runtime
        .opened_screens_in_world(&Level121(super::java_mods_120::Level(game)))
        .unwrap_or_default()
}

/// The 1.21.1 mods with a settings screen (id, name). None while they still start or are busy, to be asked again.
pub(in crate::game) fn config_mods(game: &mut super::Game<'_>) -> Option<Vec<(String, String)>> {
    if EXPECTED.load(std::sync::atomic::Ordering::Acquire) == 0 {
        return Some(Vec::new());
    }
    let mut guard = RUNTIME.try_lock().ok()?;
    let mods = guard.as_mut()?.config_mods_in_world(&Level121(super::java_mods_120::Level(game)));
    Some(mods.map_or_else(
        |e| {
            log::warn!("1.21.1 mods: their settings screens can't be listed: {e}");
            Vec::new()
        },
        |mods| mods.into_iter().collect(),
    ))
}

/// The keys (GLFW's codes) the 1.21.1 mods bind; empty while the runtime is busy or down.
/// None while it is busy, to be asked again.
pub(in crate::game) fn mod_keys(game: &mut super::Game<'_>) -> Option<Vec<i32>> {
    let mut guard = RUNTIME.try_lock().ok()?;
    let Some(runtime) = guard.as_mut() else {
        return Some(Vec::new());
    };
    Some(
        runtime
            .mod_keys_in_world(&Level121(super::java_mods_120::Level(game)))
            .map_err(|e| log::warn!("1.21.1 mods: their key bindings can't be read: {e}"))
            .unwrap_or_default(),
    )
}

/// The mods' key bindings for the players' Controls, as JSON.
pub(in crate::game) fn key_mappings() -> Result<String, String> {
    match RUNTIME.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
        Some(runtime) => runtime.call_with("keyMappings", &[]),
        None => Ok("[]".into()),
    }
}

/// The keys a player's Controls set them to (the player's UUID and JSON by the bindings' names).
pub(in crate::game) fn keys_chosen(args: &[horizon_jvm_remote::Value]) {
    if let Some(Some(runtime)) = lock_runtime_for(BUSY_WAIT).as_mut().map(|g| g.as_mut())
        && let Err(e) = runtime.call_with("keysChosen", args)
    {
        log::warn!("1.21.1 mods: the player's keys were not taken: {e}");
    }
}

/// A world given by reference, read through unchanged.
struct Level121Ref<'a>(&'a dyn horizon_jvm_remote::mirror120::World120);

impl horizon_jvm_remote::mirror120::World120 for Level121Ref<'_> {
    fn block_state(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.0.block_state(d, x, y, z)
    }
    fn heights(&self, d: &str, h: &str, chunk: [i32; 2]) -> Option<Vec<i32>> {
        self.0.heights(d, h, chunk)
    }
    fn height(&self, d: &str, h: &str, x: i32, z: i32) -> Option<i32> {
        self.0.height(d, h, x, z)
    }
    fn biome(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.0.biome(d, x, y, z)
    }
    fn state_number(&self, d: &str, x: i32, y: i32, z: i32) -> Option<u32> {
        self.0.state_number(d, x, y, z)
    }
    fn section_numbers(&self, d: &str, corner: [i32; 3], out: &mut [u32; 4096]) -> bool {
        self.0.section_numbers(d, corner, out)
    }
    // (Everything a generator's world answers: what is missing here gets the trait's own answer, without a word.)
    fn base_height(&self, d: &str, h: &str, x: i32, z: i32) -> Option<i32> {
        self.0.base_height(d, h, x, z)
    }
    fn takes_biome(&self, pos: [i32; 3]) -> bool {
        self.0.takes_biome(pos)
    }
    fn world_seed(&self) -> Option<i64> {
        self.0.world_seed()
    }
    fn mods_data(&self) -> Option<String> {
        self.0.mods_data()
    }
    fn block_entity(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.0.block_entity(d, x, y, z)
    }
    fn light(&self, d: &str, x: i32, y: i32, z: i32) -> Option<u8> {
        self.0.light(d, x, y, z)
    }
}

/// A player's key (GLFW's code) pressed or let go, for the 1.21.1 mods' client tick.
pub(in crate::game) fn key_press(game: &mut super::Game<'_>, uuid: &str, name: &str, key: i32, down: bool) {
    // Never dropped: a button whose release is lost stays down.
    let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
        log::warn!("1.21.1 mods: their runtime was busy; a key of {name}'s was lost");
        return;
    };
    let Some(runtime) = guard.as_mut() else {
        return;
    };
    if let Err(e) = runtime.key_press_in_world(&Level121(super::java_mods_120::Level(game)), uuid, name, key, down) {
        log::warn!("1.21.1 mods: a key for {uuid}: {e}");
    }
}

pub(in crate::game) use input::tell_player;
pub(in crate::game) use input::{forget as forget_input, held_over_stacks, hold_over_stack};

impl super::Game<'_> {
    /// How many ticks what the mods only draw waits between turns: one, and more the further the server is behind (up to
    /// four at 160 ms a tick). Machines that run late are worse than a moving part drawn less often.
    pub(in crate::game) fn java_draws_every(&self) -> u64 {
        let times = self.tick_times();
        let mean = times.iter().sum::<u64>() / (times.len() as u64).max(1);
        ((mean + 40_000_000) / 50_000_000).clamp(1, 4)
    }

    /// Whether a block state is one of the 1.21.1 mods' (its runtime's alone to break or use).
    pub(in crate::game) fn java121_owns(&self, state: horizon_world::registry::BlockStateId) -> bool {
        owns_state(self.pack.assets.registry, state)
    }

    /// Before a save writes the chunks: the 1.21.1 mods' machines as they are now.
    pub(in crate::game) fn tell_java121_waiting(&mut self) {
        if self.remote.is_some() || !self.java121_up() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let outcome = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                log::warn!("1.21.1 mods: their runtime was busy; their machines are saved as they were half a second ago");
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.tell_waiting_in_world(&Level121(super::java_mods_120::Level(self)), &dimension)
        };
        match outcome {
            Ok(outcome) => self.apply_java121(&dimension, &outcome),
            Err(e) => log::warn!("1.21.1 mods: their machines before a save: {e}"),
        }
    }

    /// The scheduled ticks the 1.21.1 mods wait on in this level, written with it.
    pub(in crate::game) fn save_java121_ticks(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let held = LOADED_TICKS.lock().unwrap_or_else(|e| e.into_inner());
        if held.as_ref() != Some(&(self.world_root.clone(), dimension.clone())) {
            return; // the runtime holds another level's (or none): nothing of this one's
        }
        drop(held);
        // Waited for: a save skipped because terrain was generating would lose what it held.
        let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
            log::warn!("1.21.1 mods: their runtime was busy; what they keep in this world wasn't saved");
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        // What the mods keep on the players: this world's, once it was read back.
        if LOADED_PLAYERS.lock().unwrap_or_else(|e| e.into_inner()).as_ref() == Some(&(self.world_root.clone(), true)) {
            match runtime.save_players() {
                Ok(json) => {
                    let path = players_path(&self.world_root);
                    let written = (|| -> std::io::Result<()> {
                        if let Some(dir) = path.parent() {
                            std::fs::create_dir_all(dir)?;
                        }
                        let part = path.with_extension("json.part");
                        std::fs::write(&part, json)?;
                        std::fs::rename(&part, &path)
                    })();
                    if let Err(e) = written {
                        log::warn!("1.21.1 mods: {} not written: {e}", path.display());
                    }
                }
                Err(e) => log::warn!("1.21.1 mods: what they keep on players wasn't saved: {e}"),
            }
        }
        if LOADED_DATA.lock().unwrap_or_else(|e| e.into_inner()).as_ref() == Some(&self.world_root)
            && let Err(e) = runtime.save_world_data_in_world(&Level121(super::java_mods_120::Level(self)))
        {
            log::warn!("1.21.1 mods: what they keep in this world wasn't saved: {e}");
        }
        let saved = match runtime.save_ticks(&dimension) {
            Ok(saved) => saved,
            Err(e) => {
                log::warn!("1.21.1 mods: their scheduled ticks in {dimension} weren't saved: {e}");
                return;
            }
        };
        let path = ticks_path(&self.world_root, &dimension);
        let written = (|| -> std::io::Result<()> {
            if let Some(dir) = path.parent() {
                std::fs::create_dir_all(dir)?;
            }
            let part = path.with_extension("json.part");
            std::fs::write(&part, saved)?;
            std::fs::rename(&part, &path)
        })();
        if let Err(e) = written {
            log::warn!("1.21.1 mods: {} not written: {e}", path.display());
        }
    }
}

/// Payloads the mods sent players, waiting for the next tick to reach the mods' client half (the
/// runtime is locked while a call's outcome is applied).
static PENDING_PACKETS: Mutex<Vec<horizon_jvm_remote::mirror121::Packet121>> = Mutex::new(Vec::new());
/// What the mods' client half sent the server (`ClientPlayNetworking.send`), for their receivers.
static PENDING_SERVER_PACKETS: Mutex<Vec<horizon_jvm_remote::mirror121::Packet121>> = Mutex::new(Vec::new());

/// By block state id: a 1.21.1 mod's fluid (Horizon's water and lava leave these to the mods' code).
static FLUID_STATES: std::sync::OnceLock<Vec<bool>> = std::sync::OnceLock::new();
/// Where Horizon would have scheduled a mod fluid's tick since the last server tick.
static FLUID_CHANGED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());

/// `LevelAccess::foreign_fluid`: whether `state` is a 1.21.1 mod's fluid.
pub(in crate::game) fn is_fluid(state: horizon_world::registry::BlockStateId) -> bool {
    FLUID_STATES.get().and_then(|s| s.get(state.0 as usize).copied()).unwrap_or(false)
}

/// `LevelAccess::foreign_fluid_changed`: a fluid of theirs at `pos` was placed or a neighbour changed.
pub(in crate::game) fn fluid_changed(pos: horizon_core::position::BlockPos) {
    let mut changed = FLUID_CHANGED.lock().unwrap_or_else(|e| e.into_inner());
    if changed.len() < 65_536 {
        changed.push([pos.x, pos.y, pos.z]);
    }
}

/// The namespaces of the 1.21.1 mods' content.
static NAMESPACES: RwLock<Option<HashSet<String>>> = RwLock::new(None);

/// Whether `id` ("ns:name") belongs to one of the 1.21.1 mods.
/// Whether a block state is one of the 1.21.1 mods' blocks: by its block's name (no state string written out for it).
pub(in crate::game) fn owns_state(registry: &horizon_world::registry::BlockRegistry, state: horizon_world::registry::BlockStateId) -> bool {
    registry.state(state).is_some_and(|s| owns(&s.name))
}

pub(in crate::game) fn owns(id: &str) -> bool {
    id.split_once(':').is_some_and(|(ns, _)| {
        NAMESPACES
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .is_some_and(|n| n.contains(ns))
    })
}

fn dir(loader: Loader121) -> PathBuf {
    super::Game::options_path().with_file_name(match loader {
        Loader121::Fabric => DIR,
        Loader121::NeoForge => NEO_DIR,
    })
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
    let (kept, left) = horizon_jvm_remote::engine_mods::split(&out);
    static SAID: Mutex<Vec<PathBuf>> = Mutex::new(Vec::new());
    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
    for one in left {
        if !said.contains(&one.jar) {
            log::warn!("1.21.1 mods: {}", one.line());
            said.push(one.jar);
        }
    }
    if !kept.is_empty() {
        super::java_mods_120::owner::require();
    }
    kept
}

/// The folder Fabric reads `dir`'s mods from: itself, or one of links to those not left out ([`jars`]).
fn kept_folder(dir: &Path, home: &Path) -> Result<PathBuf, String> {
    let kept = jars(dir);
    let all = std::fs::read_dir(dir).into_iter().flatten().flatten();
    if all.filter(|e| e.path().extension().is_some_and(|x| x == "jar")).count() == kept.len() {
        return Ok(dir.to_path_buf());
    }
    let folder = home.join("mods-kept");
    let _ = std::fs::remove_dir_all(&folder);
    std::fs::create_dir_all(&folder).map_err(|e| format!("{}: {e}", folder.display()))?;
    for jar in kept {
        let Some(name) = jar.file_name() else {
            continue;
        };
        let to = folder.join(name);
        std::fs::hard_link(&jar, &to)
            .or_else(|_| std::fs::copy(&jar, &to).map(|_| ()))
            .map_err(|e| format!("{}: {e}", to.display()))?;
    }
    Ok(folder)
}

/// fetch120.py --runtime fabric121's folder for 1.21.1.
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

fn home(loader: Loader121) -> PathBuf {
    super::mods::horizon_cache().join(match loader {
        Loader121::Fabric => "java-121-fabric",
        Loader121::NeoForge => "java-121-neoforge",
    })
}

/// The runtimes there are mods for: a name for each and where it is kept.
pub(super) fn homes() -> Vec<(&'static str, PathBuf)> {
    [(Loader121::Fabric, "fabric-1.21.1"), (Loader121::NeoForge, "neoforge-1.21.1")]
        .into_iter()
        .filter(|(loader, _)| !jars(&dir(*loader)).is_empty())
        .map(|(loader, name)| (name, home(loader)))
        .collect()
}

fn platform_jar(loader: Loader121) -> PathBuf {
    install().join(match loader {
        Loader121::Fabric => "horizon/platform121.jar",
        Loader121::NeoForge => "horizon/platform121-neoforge.jar",
    })
}

/// What the content cache is stamped with: the jars and the bridge's platform jar.
fn stamped(loader: Loader121, jars: &[PathBuf]) -> Vec<PathBuf> {
    let mut all = jars.to_vec();
    all.push(platform_jar(loader));
    all
}

/// The runtime and its report; started again with more memory when it ran out of it.
fn start(loader: Loader121, dir: &Path, home: &Path) -> Result<(Runtime121, String), String> {
    let log: horizon_jvm_remote::child::Log = Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line));
    horizon_jvm_remote::heap::start(runtime_name(loader), &log, || start_once(loader, dir, home))
}

fn start_once(loader: Loader121, dir: &Path, home: &Path) -> Result<(Runtime121, String), String> {
    let install = install();
    if !install.join("launch.json").exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/fetch120.py --runtime fabric121)",
            install.display()
        ));
    }
    // The mods' settings are the ones in the game folder's `config`, as in Java.
    if let Some(game) = dir.parent() {
        let theirs = home.join("game/config");
        match horizon_jvm_remote::shared_config::share(&game.join("config"), &theirs, &home.join("config-kept.txt")) {
            Ok((0, 0)) => {}
            Ok((sent, back)) => log::info!("1.21.1 mods: {sent} settings files from {}, {back} back to it", game.join("config").display()),
            Err(e) => log::warn!("1.21.1 mods: the settings in {}: {e}", game.join("config").display()),
        }
    }
    let platform = platform_jar(loader);
    if loader == Loader121::NeoForge {
        if !install.join("neoforge/launch.json").exists() || !platform.exists() {
            return Err(format!(
                "no NeoForge 1.21.1 install or no {} (run tools/java_bridge/fetch121neo.py, then build121.sh and build121neo.sh)",
                platform.display()
            ));
        }
        return horizon_jvm_remote::neoforge121::start(&horizon_jvm_remote::neoforge121::NeoForge121 {
            java: horizon_jvm_remote::neoforge121::find_java(),
            install,
            game_dir: home.join("game"),
            platform,
            mods: jars(dir),
            max_heap: horizon_jvm_remote::heap::first(jars(dir).len()),
            jvm_args: Vec::new(),
            timeout: Duration::from_secs(900),
            log: Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line)),
        });
    }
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
        mods: Some(kept_folder(dir, home)?),
        platform: Some(platform),
        side: Side::Client,
        max_heap: horizon_jvm_remote::heap::first(jars(dir).len()),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line)),
    })
}

fn keep(loader: Loader121, runtime: Runtime121, resources: &Path) {
    log::info!("1.21.1 mods: the {loader:?} runtime is up");
    let mut booted = BOOTED.lock().unwrap_or_else(|e| e.into_inner());
    booted.push((loader, runtime));
    if booted.len() < EXPECTED.load(std::sync::atomic::Ordering::Acquire) {
        return;
    }
    join_booted(std::mem::take(&mut *booted), resources);
}

/// A loader's runtime that didn't come up: the other one, if it's up, is all there will be.
fn gave_up(resources: &Path) {
    EXPECTED.fetch_sub(1, std::sync::atomic::Ordering::AcqRel);
    let mut booted = BOOTED.lock().unwrap_or_else(|e| e.into_inner());
    if !booted.is_empty() && booted.len() >= EXPECTED.load(std::sync::atomic::Ordering::Acquire) {
        join_booted(std::mem::take(&mut *booted), resources);
    } else if EXPECTED.load(std::sync::atomic::Ordering::Acquire) == 0 {
        land_waits(false);
    }
}

/// Fabric's runtime with NeoForge's beside it (or the one that is up), given Horizon's block
/// states and put to work.
fn join_booted(mut booted: Vec<(Loader121, Runtime121)>, resources: &Path) {
    booted.sort_by_key(|(l, _)| *l == Loader121::NeoForge);
    let loaders: Vec<Loader121> = booted.iter().map(|(l, _)| *l).collect();
    let mut runtimes = booted.into_iter().map(|(_, r)| r);
    let Some(mut runtime) = runtimes.next() else {
        return;
    };
    if let Some(second) = runtimes.next() {
        let namespaces = NEO_NAMESPACES.lock().unwrap_or_else(|e| e.into_inner()).clone();
        runtime = runtime.join(second, namespaces);
        log::info!("1.21.1 mods: Fabric's and NeoForge's runtimes run together");
    }
    match horizon_jvm_remote::states121::States121::from_facts(resources) {
        Ok(mut states) => {
            // The mods' blocks too (the resources' facts are vanilla's): else every one of them
            // reads as "Horizon has no block" and the mods' worldgen and ticks place nothing.
            for loader in loaders {
                match states.add_mods(&home(loader).join("content/work/oracle/facts.json")) {
                    Ok(n) => log::info!("1.21.1 mods: {n} {loader:?} block(s) of theirs known to Horizon"),
                    Err(e) => log::warn!("1.21.1 mods: their {loader:?} blocks are not known: {e}"),
                }
            }
            runtime.set_states(states)
        }
        Err(e) => log::warn!("1.21.1 mods: Horizon's block states are not known: {e}"),
    }
    log::info!("1.21.1 mods: their code runs");
    loot::forget();
    mobs::know_types(&mut runtime);
    // Before any land is made: a world's first chunks come before its first tick.
    let theirs = match runtime.mod_features_in_world(&NoWorld) {
        Ok(features) => {
            let types = runtime.mod_structure_types_in_world(&NoWorld).unwrap_or_default();
            Some((features, types, runtime.mod_placement_types_in_world(&NoWorld).unwrap_or_default()))
        }
        Err(e) => {
            log::warn!("1.21.1 mods: their features can't be listed: {e}");
            None
        }
    };
    // What the game's thread would ask at its first tick with them, the world standing still meanwhile.
    let asked = std::time::Instant::now();
    redstone::learn(&mut runtime);
    drawn::learn(&mut runtime);
    learn_commands(&mut runtime);
    log::info!("1.21.1 mods: asked about their blocks and commands in {} ms", asked.elapsed().as_millis());
    if let Some(old) = RUNTIME
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .replace(runtime)
    {
        old.stop();
    }
    if let Some((features, types, placements)) = theirs {
        super::java_mods_120::worldgen::install_121(features, types, placements);
    }
    land_waits(false);
}

/// The generator waits (`true`) for the mods' features, until they are here or won't come (`false`): land made before is
/// without them for good, its plants wherever they were tried, in the air too.
fn land_waits(waits: bool) {
    static WAITS: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if WAITS.swap(waits, std::sync::atomic::Ordering::AcqRel) != waits {
        super::java_mods_120::foreign_pending(waits);
    }
}

/// Hands the mods' block tints in the content cache to the mesher (waystones' dyed stones, a
/// jar's water colour).
fn remember_tints(cache: &Path) {
    holding::remember_uses(cache);
    super::java_professions::remember(cache);
    super::java_mods_120::remember_regions(cache);
    let Ok(json) = std::fs::read_to_string(cache.join(horizon_jvm_remote::content120::BLOCK_TINTS))
    else {
        return;
    };
    match horizon_client::mesher::set_mod_tints(&json) {
        Ok(n) => log::info!("1.21.1 mods: tints of {n} block(s)"),
        Err(e) => log::warn!("1.21.1 mods: their block tints were not read: {e}"),
    }
}

fn remember_namespaces(loader: Loader121, folders: &[PathBuf]) {
    events::forget_listened();
    redstone::forget();
    super::java_mods_120::mobs::remember_old_pictures(folders);
    // The namespaces under each content mod's `assets/` (as the 1.20.1 side reads them), not the
    // folders' names: every carried-over folder is called `carry`, so by name no block or item
    // was ever theirs and no click, tick or block entity reached their code.
    let names: HashSet<String> = folders
        .iter()
        .flat_map(|f| {
            std::fs::read_dir(f.join("assets"))
                .into_iter()
                .flatten()
                .flatten()
        })
        .filter_map(|e| e.file_name().into_string().ok())
        .filter(|n| n != "minecraft")
        .collect();
    log::info!("1.21.1 mods: {} {loader:?} namespace(s) of theirs", names.len());
    if loader == Loader121::NeoForge {
        *NEO_NAMESPACES.lock().unwrap_or_else(|e| e.into_inner()) = names.clone();
    }
    NAMESPACES
        .write()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashSet::new)
        .extend(names);
}

/// The content mods made from the jars in `mods-java-fabric-1.21.1/` and `mods-java-neoforge-1.21.1/`,
/// for the game's content root over `base` (the prepared tables): each loader's read back from
/// the cache when its jars are the ones they were made from, else made now with its runtime. The
/// runtimes stay up (and are joined, `join_booted`).
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    *NAMESPACES.write().unwrap_or_else(|e| e.into_inner()) = None;
    NEO_NAMESPACES.lock().unwrap_or_else(|e| e.into_inner()).clear();
    BOOTED.lock().unwrap_or_else(|e| e.into_inner()).clear();
    let loaders: Vec<Loader121> = [Loader121::Fabric, Loader121::NeoForge]
        .into_iter()
        .filter(|l| !jars(&dir(*l)).is_empty())
        .collect();
    EXPECTED.store(loaders.len(), std::sync::atomic::Ordering::Release);
    land_waits(!loaders.is_empty());
    // Every loader's runtime is started (or its content made) in turn: the cache part of each is quick.
    loaders
        .into_iter()
        .flat_map(|loader| content_of(loader, base))
        .collect()
}

/// The player is told that `loader`'s mods don't run (`java_trouble`).
fn not_started(loader: Loader121, error: &str) {
    horizon_jvm_remote::trouble::not_started(runtime_name(loader), error);
}

/// The name `loader`'s runtime goes by (its `Config::name`).
fn runtime_name(loader: Loader121) -> &'static str {
    match loader {
        Loader121::Fabric => "fabric-1.21.1",
        Loader121::NeoForge => "neoforge-1.21.1",
    }
}

fn content_of(loader: Loader121, base: &Path) -> Vec<PathBuf> {
    let dir = dir(loader);
    let jars = jars(&dir);
    log::info!("1.21.1 mods: {} jar(s) for {loader:?}", jars.len());
    let home = home(loader);
    let cache = home.join("content");
    let resources = base.to_path_buf();
    if let Some(folders) = content121::cached(&stamped(loader, &jars), &cache) {
        log::info!("1.21.1 mods: {} {loader:?} content mod(s) from the cache", folders.len());
        remember_namespaces(loader, &folders);
        remember_tints(&cache);
        super::java_mods_120::remember_loot(&cache);
        // Their code: the runtime boots beside the game's start (clicks pass until it's up).
        let (dir, home) = (dir.clone(), home.clone());
        let started = std::thread::Builder::new()
            .name(format!("1.21.1 {loader:?} runtime start"))
            .spawn(move || match start(loader, &dir, &home) {
                Ok((runtime, _)) => keep(loader, runtime, &resources),
                Err(e) => {
                    log::warn!("1.21.1 mods: their {loader:?} code doesn't run: {e}");
                    not_started(loader, &e);
                    gave_up(&resources);
                }
            });
        if let Err(e) = started {
            log::warn!("1.21.1 mods: their {loader:?} code doesn't run: {e}");
            gave_up(base);
        }
        return folders;
    }
    let started = std::time::Instant::now();
    log::info!(
        "1.21.1 mods: making the {loader:?} content of {} jar(s) (once for this set of mods)",
        jars.len()
    );
    let make = || start(loader, &dir, &home).map(|(mut runtime, _)| {
        let loader_jar = (loader == Loader121::NeoForge).then(|| {
            install().join(
                "neoforge/libraries/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-universal.jar",
            )
        });
        let built = content121::build(
            &mut runtime,
            &jars,
            Some(base),
            loader_jar.as_deref().filter(|j| j.exists()),
            &cache,
            &|l| log::info!("{l}"),
        );
        (built, runtime)
    });
    let mut made = make();
    while let Ok((Err(e), _)) = &made
        && horizon_jvm_remote::heap::again(runtime_name(loader), e)
    {
        log::info!("1.21.1 mods: {loader:?} ran out of memory; its content is made again with more");
        // (The old one ends first: the machine may not have room for both.)
        drop(made);
        made = make();
    }
    match made {
        Ok((Ok(folders), runtime)) => {
            let old = horizon_jvm_remote::content120::old_entity_pictures(
                &install().join("versions/1.21.1.jar"),
                base,
                &folders,
            );
            log::info!("1.21.1 mods: {old} entity picture(s) of 1.21.1's that 26.3 has no more");
            let (put, turned) = horizon_jvm_remote::content120::old_block_files(
                &install().join("versions/1.21.1.jar"),
                base,
                &folders,
            );
            log::info!("1.21.1 mods: {put} block and item file(s) of 1.21.1's that 26.3 has no more, {turned} file(s) of theirs name one");
            let _ = std::fs::write(cache.join("stamp"), content121::stamp(&stamped(loader, &jars)));
            log::info!(
                "1.21.1 mods: {} {loader:?} content mod(s) made in {} ms",
                folders.len(),
                started.elapsed().as_millis()
            );
            // Their namespaces before the runtimes are joined: the join routes by them.
            remember_namespaces(loader, &folders);
            remember_tints(&cache);
            super::java_mods_120::remember_loot(&cache);
            keep(loader, runtime, base);
            folders
        }
        Ok((Err(e), runtime)) => {
            log::warn!("1.21.1 mods: their {loader:?} content was not made: {e}");
            not_started(loader, &e);
            keep(loader, runtime, base);
            Vec::new()
        }
        Err(e) => {
            log::warn!("1.21.1 mods: their {loader:?} content was not made: {e}");
            not_started(loader, &e);
            gave_up(base);
            Vec::new()
        }
    }
}

/// How long a click waits for a busy runtime before it passes (a person is waiting on it).
pub(in crate::game) const BUSY_WAIT: Duration = Duration::from_millis(1500);

/// How long a tick waits for the runtime before it is skipped.
const TICK_WAIT: Duration = Duration::from_millis(25);

/// When a tick's call last gave up waiting ([`TICK_WAIT`]), in microseconds since [`since_start`]'s first use.
static GAVE_UP: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// The runtime, waited for up to `wait` when another call has it; None when it stays busy.
/// How many calls of the game's thread are waiting for the runtime: worldgen threads let them go
/// first (else a machine's tick, a screen's frame or a click waits behind feature after feature,
/// and a furnace never smelts while the world around is generated).
static GAME_WAITING: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

struct Waiting;
impl Waiting {
    fn new() -> Self {
        GAME_WAITING.fetch_add(1, std::sync::atomic::Ordering::AcqRel);
        Waiting
    }
}
impl Drop for Waiting {
    fn drop(&mut self) {
        GAME_HAD.store(since_start().as_micros() as u64, std::sync::atomic::Ordering::Relaxed);
        GAME_WAITING.fetch_sub(1, std::sync::atomic::Ordering::AcqRel);
    }
}

#[track_caller]
pub(in crate::game) fn lock_runtime_for(
    wait: Duration,
) -> Option<std::sync::MutexGuard<'static, Option<Runtime121>>> {
    let started = std::time::Instant::now();
    let caller = std::panic::Location::caller();
    // Long enough to be seen: who waited is said.
    let said = || {
        let waited = started.elapsed();
        if waited > Duration::from_millis(200) {
            log::info!("1.21.1 mods: the game waited {} ms for their runtime ({caller})", waited.as_millis());
        }
    };
    let _waiting = Waiting::new();
    // A tick makes several calls that wait: behind a long feature one of them waits, the rest of that tick pass at once.
    let tick = wait == TICK_WAIT;
    let gave_up = Duration::from_micros(GAVE_UP.load(std::sync::atomic::Ordering::Relaxed));
    let wait = if tick && since_start().saturating_sub(gave_up) < TICK_WAIT { Duration::ZERO } else { wait };
    loop {
        match RUNTIME.try_lock() {
            Ok(guard) => {
                said();
                return Some(guard);
            }
            Err(std::sync::TryLockError::Poisoned(e)) => return Some(e.into_inner()),
            Err(std::sync::TryLockError::WouldBlock) => {
                if started.elapsed() >= wait {
                    said();
                    if tick && !wait.is_zero() {
                        GAVE_UP.store(since_start().as_micros() as u64, std::sync::atomic::Ordering::Relaxed);
                    }
                    return None;
                }
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    }
}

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
    face: i32,
    point: [f64; 3],
    clicked: &str,
    item: &str,
    count: i32,
    creative: bool,
    stance: Option<horizon_jvm_remote::mirror120::Stance>,
) -> Option<horizon_jvm_remote::mirror121::Used121> {
    // `item` is an id, or a whole stack as SNBT (`{id:"...",...}`) when it has components.
    // The stack's own id, not the first in it: a full backpack's SNBT names its contents first.
    let id = if item.starts_with('{') {
        super::java_mods_120::snbt_id(item).unwrap_or_default()
    } else {
        item.to_owned()
    };
    if !owns(clicked) && !owns(&id) {
        return None;
    }
    let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
        log::warn!("1.21.1 mods: their runtime was busy; this click did nothing");
        return None;
    };
    let runtime = guard.as_mut()?;
    if owns(clicked) {
        runtime.for_id(clicked);
    }
    match runtime.use_block_in_world(world, player, dimension, pos, face, point, item, count, creative, stance) {
        Ok(used) => Some(used),
        Err(e) => {
            log::warn!("1.21.1 mods: using {clicked} failed: {e}");
            None
        }
    }
}

#[path = "java_mods_121/screens.rs"]
mod screens;
#[path = "java_mods_121/drawn.rs"]
mod drawn;

/// The block entity data a command gave the block it put at `pos`, as SNBT.
pub(in crate::game) fn placed_data(pos: [i32; 3], snbt: String) {
    drawn::placed_data(pos, snbt);
}

/// A command put `state` at `pos` (see `drawn::placed`).
pub(in crate::game) fn placed(pos: [i32; 3], state: u32) {
    drawn::placed(pos, state);
}
#[path = "java_mods_121/hoppers.rs"]
mod hoppers;
#[path = "java_mods_121/loot.rs"]
pub(in crate::game) mod loot;
#[path = "java_mods_121/events.rs"]
pub(crate) mod events;
#[path = "java_mods_121/redstone.rs"]
pub(crate) mod redstone;
#[path = "java_mods_121/mobs.rs"]
pub(in crate::game) mod mobs;
#[path = "java_mods_121/block_renders.rs"]
pub(in crate::game) mod block_renders;

#[path = "java_mods_121/view.rs"]
pub(in crate::game) mod view;
#[path = "java_mods_121/holding.rs"]
pub(in crate::game) mod holding;
#[path = "java_mods_121/input.rs"]
mod input;
#[path = "java_mods_121/riding.rs"]
pub(in crate::game) mod riding;

#[path = "java_mods_121/shapes.rs"]
mod shapes;

impl super::Game<'_> {
    /// The player acting now right-clicks the block at `pos`: when the block or the held item is a
    /// 1.21.1 mod's, the mods' code runs it (vanilla 1.21.1's useItemOn) on this world, and what it
    /// set, dropped and did to the held stack lands here. Some(swing) when it was used; None to
    /// let the game go on. A menu it opens has its screen shown (screens.rs).
    pub(in crate::game) fn java121_use_block(
        &mut self,
        pos: [i32; 3],
        face: i32,
        point: [f64; 3],
        off_hand: bool,
    ) -> Option<bool> {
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
        // A stack with components goes whole (a backpack with its contents: placed, it keeps
        // them); its item alone otherwise.
        let given = held
            .as_ref()
            .filter(|h| h.extra.is_some())
            .map_or_else(|| item.clone(), super::java_mods_120::screens::stack_snbt);
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let stance = self.java120_stance();
        log::info!(
            "1.21.1 mods: a click on {clicked} at {pos:?} (face {face}) holding {item:?} x{count}: block theirs {}, item theirs {}",
            owns(&clicked),
            owns(&item)
        );
        let used = use_block(
            &Level121(super::java_mods_120::Level(self)),
            (&actor, &name),
            &dimension,
            pos,
            face,
            point,
            &clicked,
            &given,
            count,
            creative,
            stance,
        )?;
        let out = &used.outcome;
        log::info!(
            "1.21.1 mods: click on {clicked} at {pos:?} with {item} x{count}: result {}, {} block(s) set, now holding {} x{}",
            used.result,
            out.set.len(),
            used.item,
            used.count
        );
        self.apply_java121(&dimension, out);
        if let Some((kind, _)) = &used.menu {
            // A menu opened (a machine, a chest): its screen goes to the player's game.
            self.java121_opened(&actor, kind);
        }
        self.java121_held_after(hand, held.as_ref(), &used.item, used.count);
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
        span("java121_events", || self.java121_events_tick());
        span("java121_neighbours", || self.java121_neighbours_tick());
        span("java121_redstone", || self.java121_redstone_tick());
        span("java121_replaced", || self.java121_replaced_tick());
        let registry = self.pack.assets.registry;
        // Their block entities, which Horizon keeps as `BlockEntity::Mod`, of blocks that are
        // the 1.21.1 mods' own.
        let mut positions: Vec<[i32; 3]> = Vec::new();
        let levels = self.tickets.levels();
        for ((x, y, z), entity) in &self.world.block_entities {
            // Only the block's namespace matters: its name, not the full state written out
            // (properties and all) for each of the world's block entities every tick.
            // Within the simulation distance alone, as vanilla's (`ServerLevel.shouldTickBlocksAt`).
            if matches!(entity, horizon_client::containers::BlockEntity::Mod(_))
                && levels.block_ticking(*x >> 4, *z >> 4)
                && registry
                    .state(self.world.block(*x, *y, *z))
                    .is_some_and(|s| owns(&s.name))
            {
                positions.push([*x, *y, *z]);
            }
        }
        span("java121_shapes", || self.java121_shapes_tick(&positions));
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let actor_name = self.acting_player_name().to_owned();
        let self_time = self.world.game_time;
        {
            // A moment's wait (worldgen gives way to it): skipped, a machine would not run.
            let Some(mut guard) = lock_runtime_for(TICK_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let root = self.world_root.clone();
            // The world's own folder for what the mods keep in it, before anything of theirs runs.
            let mut data = LOADED_DATA.lock().unwrap_or_else(|e| e.into_inner());
            if data.as_ref() != Some(&root) {
                // Once per world, as the players' below.
                *data = Some(root.clone());
                let folder = data_path(&root).display().to_string();
                match runtime.open_world_data_in_world(&Level121(super::java_mods_120::Level(self)), &folder) {
                    Ok(out) => {
                        // Told to the players' client halves with the rest (a train network's sync).
                        PENDING_PACKETS.lock().unwrap_or_else(|e| e.into_inner()).extend(out.packets);
                    }
                    Err(e) => log::warn!("1.21.1 mods: what they keep in this world wasn't opened: {e}"),
                }
            }
            drop(data);
            // The ticks the mods were waiting on when this level was last saved come back, once
            // per world and dimension.
            let mut loaded = LOADED_TICKS.lock().unwrap_or_else(|e| e.into_inner());
            if loaded.as_ref() != Some(&(root.clone(), dimension.clone())) {
                let json = std::fs::read_to_string(ticks_path(&root, &dimension)).unwrap_or_default();
                match runtime.load_ticks(&dimension, &json) {
                    Ok(()) => *loaded = Some((root.clone(), dimension.clone())),
                    Err(e) => log::warn!("1.21.1 mods: their scheduled ticks weren't restored: {e}"),
                }
            }
            drop(loaded);
            if events::remember_listened(runtime) {
                // It may have come up after the players' games were told which keys the mods bind.
                super::java_mods_120::keys::tell_again();
            }
            let mut players = LOADED_PLAYERS.lock().unwrap_or_else(|e| e.into_inner());
            if players.as_ref().map(|(r, _)| r) != Some(&root) {
                let json = match std::fs::read_to_string(players_path(&root)) {
                    Err(e) if e.kind() == std::io::ErrorKind::NotFound => "{}".into(),
                    // Nothing the mods can read: they are told so, and give no starter items a second time.
                    other => other.unwrap_or_default(),
                };
                // Once per world, whatever comes of it: a runtime that can't take it back (an
                // older platform jar) isn't asked every tick.
                let took = match runtime.load_players(&Level121(super::java_mods_120::Level(self)), &json) {
                    Ok(out) => {
                        PENDING_PACKETS.lock().unwrap_or_else(|e| e.into_inner()).extend(out.packets);
                        !json.is_empty()
                    }
                    Err(e) => {
                        log::warn!("1.21.1 mods: what they keep on players wasn't restored: {e}");
                        false
                    }
                };
                *players = Some((root.clone(), took));
            }
            drop(players);
            let world = Level121(super::java_mods_120::Level(self));
            // Once per world, and again when its packs change (`/datapack`): their recipes for the mods' machines.
            static PACKS: std::sync::Mutex<Option<(std::path::PathBuf, Vec<String>)>> = std::sync::Mutex::new(None);
            let mut packs = PACKS.lock().unwrap_or_else(|e| e.into_inner());
            if packs.as_ref().is_none_or(|(of, ids)| *of != root || ids.as_slice() != self.fns.enabled()) {
                let paths: Vec<String> = (self.fns.enabled().iter())
                    .filter_map(|id| std::path::absolute(self.world_root.join("datapacks").join(id.strip_prefix("file/")?)).ok())
                    .map(|path| path.to_string_lossy().into_owned())
                    .collect();
                match runtime.world_packs_in_world(&world, &paths) {
                    Ok(0) => {}
                    Ok(read) => log::info!("1.21.1 mods: {read} recipe(s) of the world's {} data pack(s)", paths.len()),
                    Err(e) => log::warn!("1.21.1 mods: the world's data packs weren't read: {e}"),
                }
                *packs = Some((root.clone(), self.fns.enabled().to_vec()));
            }
            drop(packs);
            // Once the runtime is up: the mods' recipes of their own types, for recipe viewers.
            static RECIPES_LISTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
            if !RECIPES_LISTED.swap(true, std::sync::atomic::Ordering::Relaxed) {
                // Their fluids flow by their own code; drawn with their own sprites.
                match runtime.mod_fluid_blocks_in_world(&world) {
                    Ok(ids) if !ids.is_empty() => {
                        let ids: HashSet<String> = ids.into_iter().collect();
                        let states: Vec<bool> = (0..registry.len() as u32)
                            .map(|id| {
                                registry
                                    .state(horizon_world::registry::BlockStateId(id))
                                    .is_some_and(|s| ids.contains(s.name.as_str()))
                            })
                            .collect();
                        log::info!("1.21.1 mods: {} fluid(s) flow by their own code", ids.len());
                        let _ = FLUID_STATES.set(states);
                        FLUID_LOOKS_PENDING.store(true, std::sync::atomic::Ordering::Relaxed);
                    }
                    Ok(_) => {}
                    Err(e) => log::warn!("1.21.1 mods: their fluids can't be listed: {e}"),
                }
                if FLUID_LOOKS_PENDING.load(std::sync::atomic::Ordering::Relaxed) {
                    match runtime.fluid_looks_in_world(&world) {
                        Ok(json) => *FLUID_LOOKS.lock().unwrap_or_else(|e| e.into_inner()) = Some(json),
                        Err(e) => log::warn!("1.21.1 mods: their fluids' looks: {e}"),
                    }
                }
                match runtime.mod_recipes_in_world(&world) {
                    Ok(json) => super::java_mods_120::worldgen::add_recipes_121(&json),
                    Err(e) => log::warn!("1.21.1 mods: their recipes can't be listed: {e}"),
                }
            }
        }
        self.java121_fluid_looks();
        // Each call's outcome goes into the world before the next call reads it: a call that read
        // a block entity as it was before the last one put it back so (pipes that never filled).
        let waiting = std::mem::take(&mut *PENDING_PACKETS.lock().unwrap_or_else(|e| e.into_inner()));
        for packet in waiting {
            self.java121_step(&dimension, |runtime, world| {
                match runtime.client_packet(world, &packet.player, &packet.channel, &packet.body) {
                    // What the client half did (it may send the server something back).
                    Ok((_, out)) => Ok(Some(out)),
                    Err(e) => {
                        log::warn!("1.21.1 mods: a payload {} didn't reach their client half: {e}", packet.channel);
                        Ok(None)
                    }
                }
            });
        }
        // What their client half sent the server since: their receivers run now.
        let sent = std::mem::take(&mut *PENDING_SERVER_PACKETS.lock().unwrap_or_else(|e| e.into_inner()));
        for packet in sent {
            self.java121_step(&dimension, |runtime, world| {
                match runtime.receive_packet_in_world(
                    world,
                    (&actor, &actor_name),
                    &dimension,
                    &packet.channel,
                    &packet.body,
                    "",
                ) {
                    Ok(done) if done.taken => return Ok(Some(done.outcome)),
                    Ok(_) => log::warn!("1.21.1 mods: no receiver took the payload {}", packet.channel),
                    Err(e) => log::warn!("1.21.1 mods: the payload {} failed: {e}", packet.channel),
                }
                Ok(None)
            });
        }
        // Before the blocks tick, which move those on them (a belt).
        let (touching, players) = (self.java121_touching(), self.java121_players_touching());
        if !touching.is_empty() || !players.is_empty() {
            self.java121_step(&dimension, |runtime, world| {
                runtime.entities_touch_in_world(world, &dimension, &touching, &players).map(Some)
            });
        }
        // Those a command put down: the mods hear of them. Taken only once the runtime is ours, or a
        // busy tick would lose them.
        let mut placed = Vec::new();
        self.java121_step(&dimension, |runtime, world| {
            placed = drawn::take_placed();
            if placed.is_empty() {
                return Ok(None);
            }
            let data = drawn::take_placed_data(&placed);
            runtime.blocks_placed_in_world(world, &dimension, &placed, &data).map(Some)
        });
        self.java121_step(&dimension, |runtime, world| {
            // Those a command put down without one: their side makes it when asked there.
            let held = &((world.0).0).world.block_entities;
            positions.extend(
                placed
                    .iter()
                    .copied()
                    .filter(|&[x, y, z]| !held.contains_key(&(x, y, z))),
            );
            if positions.is_empty() {
                return Ok(None);
            }
            let game = (world.0).0;
            runtime.split_by(positions.iter().map(|&[x, y, z]| {
                registry.state(game.world.block(x, y, z)).map_or("minecraft:air", |s| s.name.as_str())
            }));
            runtime
                .tick_block_entities_in_world(world, &dimension, &positions)
                .map(|(_, out)| Some(out))
        });
        self.java121_step(&dimension, |runtime, world| {
            let changed: Vec<i32> = std::mem::take(&mut *FLUID_CHANGED.lock().unwrap_or_else(|e| e.into_inner()))
                .into_iter()
                .flatten()
                .collect();
            if changed.is_empty() {
                return Ok(None);
            }
            runtime
                .fluid_changed_in_world(world, &dimension, &changed, self_time)
                .map(Some)
        });
        let sky = self.java12x_sky();
        self.java121_step(&dimension, |runtime, world| {
            runtime.server_tick_under(world, self_time, sky).map(Some)
        });
    }

    /// One call into the runtime, its outcome put into the world before the next.
    /// Whether someone with their feet at `p`, that wide and tall, is in one of the 1.21.1 mods'
    /// blocks or on one.
    fn java121_touches(&self, p: [f64; 3], half: f64, tall: f64) -> bool {
        let (x0, x1) = ((p[0] - half).floor() as i32, (p[0] + half).floor() as i32);
        let (z0, z1) = ((p[2] - half).floor() as i32, (p[2] + half).floor() as i32);
        let (y0, y1) = ((p[1] - 0.2).floor() as i32, (p[1] + tall).floor() as i32);
        (y0..=y1).any(|y| (x0..=x1).any(|x| (z0..=z1).any(|z| drawn::theirs(self.world.block(x, y, z).0))))
    }

    /// The players on or in the 1.21.1 mods' blocks, and whether each stands on the ground
    /// (1), flies (2), sneaks (4) or is in creative mode (8: a crushing wheel leaves those alone).
    fn java121_players_touching(&self) -> Vec<(horizon_jvm_remote::mirror120::PlayerHere, u8)> {
        self.java120_players_here()
            .into_iter()
            .filter(|p| self.java121_touches(p.pos, 0.3, 1.8))
            .map(|p| {
                let is = (self.lan.as_ref())
                    .and_then(|h| h.hub.guests.iter().find(|g| super::java_mods_120::uuid_string(g.uuid) == p.uuid))
                    .map_or(0, |g| u8::from(g.on_ground) | u8::from(g.abilities.flying) << 1 | u8::from(g.input & 32 != 0) << 2 | u8::from(g.creative()) << 3);
                (p, is)
            })
            .collect()
    }

    /// Horizon's items and mobs that are in one of the 1.21.1 mods' blocks, or stand on one, and
    /// whether each stands on the ground.
    fn java121_touching(&self) -> Vec<(horizon_jvm_remote::mirror120::NearEntity, bool)> {
        /// More than these at once are told over the next ticks, as they come first in the list.
        const MOST: usize = 512;
        let touches = |p: &horizon_core::geometry::Vec3, half, tall| self.java121_touches([p.x, p.y, p.z], half, tall);
        let items = self
            .dropped
            .iter()
            .filter(|d| touches(&d.position, 0.125, 0.25))
            .map(|d| (near_item(d), d.on_ground));
        let mobs = self
            .mobs
            .iter()
            .filter(|m| !m.removed && touches(&m.position, (m.kind.width / 2.0).min(4.0), 1.0))
            .map(|m| (near_mob(m), m.on_ground));
        let carts = self
            .carts
            .iter()
            .filter(|c| touches(&c.position, 0.49, 0.7))
            .map(|c| (super::java_mods_120::near_cart(self, c), c.on_ground));
        carts.chain(items).chain(mobs).take(MOST).collect()
    }

    fn java121_step(
        &mut self,
        dimension: &str,
        call: impl FnOnce(&mut Runtime121, &Level121<'_, '_>) -> Result<Option<horizon_jvm_remote::mirror121::Outcome>, String>,
    ) {
        let outcome = {
            let Some(mut guard) = lock_runtime_for(TICK_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            span("java121_call", || call(runtime, &Level121(super::java_mods_120::Level(self))))
        };
        match outcome {
            Ok(Some(out)) => span("java121_apply", || self.apply_java121(dimension, &out)),
            Ok(None) => {}
            Err(e) => tick_failed_once(&e),
        }
    }
}

static FLUID_LOOKS_PENDING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
static FLUID_LOOKS: Mutex<Option<String>> = Mutex::new(None);

impl super::Game<'_> {
    /// The 1.21.1 mods' fluids drawn with their own sprites, once the runtime has said them.
    fn java121_fluid_looks(&mut self) {
        let Some(json) = FLUID_LOOKS.lock().unwrap_or_else(|e| e.into_inner()).take() else {
            return;
        };
        let Ok(looks) = serde_json::from_str::<std::collections::HashMap<String, serde_json::Value>>(&json) else {
            return;
        };
        let registry = self.pack.assets.registry;
        let mut by_state = std::collections::HashMap::new();
        for id in 0..registry.len() as u32 {
            let Some(look) = registry
                .state(horizon_world::registry::BlockStateId(id))
                .and_then(|s| looks.get(s.name.as_str()))
            else {
                continue;
            };
            let text = |k: &str| look[k].as_str().unwrap_or_default().to_owned();
            by_state.insert(
                id,
                horizon_client::mesher::ModFluidLook {
                    still: text("still"),
                    flow: text("flow"),
                    tint: look["tint"].as_i64().unwrap_or(-1) as u32,
                    translucent: look["translucent"].as_bool().unwrap_or(false),
                },
            );
        }
        log::info!("1.21.1 mods: {} fluid(s) drawn with their own sprites", looks.len());
        if !by_state.is_empty() && horizon_client::mesher::set_mod_fluids(by_state) {
            self.all_sections_changed();
        }
    }
}

fn near_mob(m: &horizon_client::mobs::Mob) -> horizon_jvm_remote::mirror120::NearEntity {
    horizon_jvm_remote::mirror120::NearEntity {
        id: m.id as i32,
        kind: m.kind.id.clone(),
        pos: [m.position.x, m.position.y, m.position.z],
        health: m.health,
        stack: String::new(),
    }
}


fn near_item(d: &horizon_client::entities::ItemEntity) -> horizon_jvm_remote::mirror120::NearEntity {
    horizon_jvm_remote::mirror120::NearEntity {
        id: d.id as i32,
        kind: "minecraft:item".to_owned(),
        pos: [d.position.x, d.position.y, d.position.z],
        health: d.health as f32,
        stack: super::java_mods_120::screens::stack_snbt_121(&d.stack),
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
            // A vanilla block's break goes to both runtimes' mods; a mod's to its own.
            if owns(&state) {
                runtime.for_id(&state);
            }
            runtime.after_break_in_world(
                &Level121(super::java_mods_120::Level(self)),
                (&actor, &name),
                &dimension,
                pos,
                &state,
                creative,
            )
        };
        match broke {
            Ok(out) => self.apply_java121(&dimension, &out),
            Err(e) => log::warn!("1.21.1 mods: after breaking {state}: {e}"),
        }
    }
}

impl super::Game<'_> {
    /// Horizon's explosion of `radius` takes the block at `pos`: a 1.21.1 mod's block is blown up
    /// by its own code (its loot with the blast's radius, `wasExploded`), its drops landing as
    /// items; true when it was one. Any other block is Horizon's to blow up (false).
    pub(in crate::game) fn java121_exploded(&mut self, pos: [i32; 3], radius: f32, decay: bool) -> bool {
        if self.remote.is_some() {
            return false;
        }
        redstone::handled(pos);
        let name = super::java_mods_120::state_name(
            self.pack.assets.registry,
            self.world.block(pos[0], pos[1], pos[2]),
        );
        if !owns(&name) {
            return false;
        }
        let dimension = self.dim.id().to_owned();
        let blown = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            runtime.for_id(&name);
            runtime.explode_block_in_world(
                &Level121(super::java_mods_120::Level(self)),
                &dimension,
                pos,
                radius,
                decay,
            )
        };
        match blown {
            Ok((took, out)) => {
                self.apply_java121(&dimension, &out);
                took
            }
            Err(e) => {
                log::warn!("1.21.1 mods: blowing up {name} failed: {e}");
                false
            }
        }
    }
}

/// 1.21.1's data version (what its mods write items and block entities in).
use super::java_mods_120::stacks::{self, DATA_VERSION_121};

/// Horizon's level as the 1.21.1 mods read it: the 1.20.1 glue's, except that vanilla block
/// entities keep their stacks as 26.3 writes them (`{id, count, components}`, which 1.21.1 reads
/// too) and don't go down to 1.20.1's `Count`/`tag`.
pub(in crate::game) struct Level121<'a, 'g>(pub(in crate::game) super::java_mods_120::Level<'a, 'g>);

impl horizon_jvm_remote::mirror120::World120 for Level121<'_, '_> {
    fn world_seed(&self) -> Option<i64> {
        self.0.world_seed()
    }

    fn mods_data(&self) -> Option<String> {
        Some(data_path(&(self.0).0.world_root).display().to_string())
    }

    /// As Horizon names it (`States121` puts it in 1.21.1's words): never the 1.20.1 level's answer, whose stand-ins
    /// for what 1.20.1 lacks made plain stone of every 1.21.1 mod's block.
    fn block_state(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
        let game = (self.0).0;
        if d != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        Some(super::java_mods_120::state_name(game.pack.assets.registry, game.world.block(x, y, z)))
    }

    fn state_number(&self, d: &str, x: i32, y: i32, z: i32) -> Option<u32> {
        let game = (self.0).0;
        (d == game.dim.id() && game.world.loaded(x, z)).then(|| game.world.block(x, y, z).0)
    }

    fn changed(&self, d: &str, since: [i64; 2], chunks: &[[i32; 2]]) -> Option<horizon_jvm_remote::mirror120::Changed> {
        let game = (self.0).0;
        if d != game.dim.id() {
            return None;
        }
        let [blocks, entities] = since.map(|n| n.max(0) as u64);
        let mut out = horizon_jvm_remote::mirror120::Changed::default();
        let mark = horizon_client::chunk::BlockRevision::mark();
        // One that isn't loaded is asked for again each time.
        out.chunks = (chunks.iter().copied())
            .filter(|&[x, z]| game.world.chunks.get(&(x, z)).is_none_or(|c| c.block_revision.get() > blocks))
            .collect();
        let (now, revised) = game.world.block_entities.revised_since(entities);
        for pos in revised {
            let at = [pos.0, pos.1, pos.2];
            if super::java_mods_120::written_by_mods(d, at) == game.world.block_entities.revision(&pos) {
                out.ours.push(at);
            } else {
                out.others.push(at);
            }
        }
        out.now = [mark as i64, now as i64];
        Some(out)
    }

    fn biome(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.0.biome(d, x, y, z)
    }
    fn structures_at(&self, d: &str, pos: [i32; 3]) -> Vec<String> {
        self.0.structures_at(d, pos)
    }
    fn block_entity(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<String> {
        let game = (self.0).0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        let mut tag = game.block_entity_nbt([x, y, z])?;
        if let horizon_core::nbt::Tag::Compound(c) = &mut tag {
            c.remove(&"keepPacked".into());
            let vanilla = matches!(c.get(&"id".into()), Some(horizon_core::nbt::Tag::String(id))
                if id.to_string_lossy().starts_with("minecraft:"));
            if vanilla {
                c.values_mut().for_each(stacks::down_121);
            }
        }
        Some(horizon_jvm_remote::mirror120::old_snbt(horizon_world::snbt_text::to_snbt(&tag)))
    }

    fn play_sound(&self, sound: &horizon_jvm_remote::mirror120::PlayedSound) {
        self.0.play_sound(sound)
    }

    fn block_cracks(&self, dimension: &str, by: i32, pos: [i32; 3], progress: i32) {
        self.0.block_cracks(dimension, by, pos, progress)
    }

    fn send_particles(&self, particles: &horizon_jvm_remote::mirror120::SentParticles) {
        self.0.send_particles(particles)
    }

    fn spawn_entity(&self, dimension: &str, snbt: &str) {
        self.0.spawn_entity(dimension, snbt)
    }

    fn tell(&self, player: &str, json: &str, overlay: bool) {
        self.0.tell(player, json, overlay)
    }

    fn chunks_loaded(&self, dimension: &str, chunks: &[i32]) -> Vec<i32> {
        self.0.chunks_loaded(dimension, chunks)
    }

    fn entities_tick(&self, dimension: &str, chunks: &[i32]) -> Vec<i32> {
        self.0.entities_tick(dimension, chunks)
    }

    fn force_chunk(&self, dimension: &str, chunk: [i32; 2], on: bool) {
        self.0.force_chunk(dimension, chunk, on)
    }

    fn heights(&self, dimension: &str, heightmap: &str, chunk: [i32; 2]) -> Option<Vec<i32>> {
        self.0.heights(dimension, heightmap, chunk)
    }

    fn height(&self, dimension: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.0.height(dimension, heightmap, x, z)
    }

    fn light(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<u8> {
        self.0.light(dimension, x, y, z)
    }

    fn entities_in(&self, dimension: &str, [x0, y0, z0, x1, y1, z1]: [f64; 6]) -> Vec<horizon_jvm_remote::mirror120::NearEntity> {
        let game = (self.0).0;
        if dimension != game.dim.id() {
            return Vec::new();
        }
        let inside = |p: &horizon_core::geometry::Vec3| p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1 && p.z >= z0 && p.z <= z1;
        let mut out = Vec::new();
        out.extend(game.mobs.iter().filter(|m| !m.removed && inside(&m.position)).take(256).map(near_mob));
        out.extend(game.dropped.iter().filter(|d| inside(&d.position)).take(256).map(near_item));
        out.extend(game.carts.iter().filter(|c| inside(&c.position)).take(256).map(|c| super::java_mods_120::near_cart(game, c)));
        out
    }
}

impl super::Game<'_> {
    /// The stack in `hand` as the mods' code left it after a use (worn, used up, turned into
    /// another): `item` is SNBT to read back whole, or an id, which keeps what `held` had on it
    /// when it is the same item (`Mirror121.heldAfter`).
    fn java121_held_after(
        &mut self,
        hand: super::Hand,
        held: Option<&horizon_client::items::ItemStack>,
        item: &str,
        count: i32,
    ) {
        let after = if count <= 0 || item == "minecraft:air" {
            None
        } else if item.starts_with('{') {
            let Some(stack) = stack_from_121(item) else {
                return;
            };
            Some(stack)
        } else {
            let same = held.filter(|h| &*h.item == item);
            Some(horizon_client::items::ItemStack {
                item: item.into(),
                count: count as u32,
                damage: same.map_or(0, |h| h.damage),
                extra: same.and_then(|h| h.extra.clone()),
                stack_id: horizon_core::provenance::StackId::NONE,
            })
        };
        let unchanged = match (&after, held) {
            (None, None) => true,
            (Some(a), Some(h)) => !item.starts_with('{') && a.item == h.item && a.count == h.count,
            _ => false,
        };
        if !unchanged {
            self.with_hand(hand, |g| *g.held_mut() = after);
        }
    }
}

/// A stack a 1.21.1 mod wrote (`ItemStack.save`: `{id, count, components}`), brought up to the
/// game's data version.
/// A vanilla entity as 1.21.1 saves it, as this version does.
fn entity_from_121(snbt: &str) -> Option<horizon_core::nbt::Tag> {
    use horizon_world::datafix::{self, schema::Ty};
    let mut tag = horizon_core::nbt::parse_snbt(snbt).map_err(|e| log::warn!("1.21.1 mods: an entity of theirs was not read: {e}")).ok()?.0;
    datafix::update(Ty::EntityTree, &mut tag, DATA_VERSION_121, horizon_core::version::DATA_VERSION);
    Some(tag)
}

impl super::Game<'_> {
    /// A vanilla entity one of the 1.21.1 mods put into the world.
    fn java121_add_entity(&mut self, snbt: &str) {
        static SAID: Mutex<Option<std::collections::HashSet<String>>> = Mutex::new(None);
        let Some(tag) = entity_from_121(snbt) else {
            return;
        };
        if snbt.contains("id:\"minecraft:lightning_bolt\"") {
            if let Some(p) = horizon_client::entity_nbt::position(&tag) {
                self.spawn_bolt([p.x, p.y, p.z], false);
            }
            return;
        }
        if self.spawn_entity_from_nbt(tag).is_none() {
            let id = snbt.split("id:\"").nth(1).and_then(|r| r.split('"').next()).unwrap_or("?").to_owned();
            let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
            if said.get_or_insert_with(Default::default).insert(id.clone()) {
                log::warn!("1.21.1 mods: a {id} of theirs could not be put into the world");
            }
        }
    }
}

pub(in crate::game) fn stack_from_121(snbt: &str) -> Option<horizon_client::items::ItemStack> {
    use horizon_world::datafix::{self, schema::Ty};
    let (mut tag, _) = match horizon_core::nbt::parse_snbt(snbt) {
        Ok(parsed) => parsed,
        Err(e) => {
            log::warn!("1.21.1 mods: a dropped item was not read: {e}");
            return None;
        }
    };
    datafix::update(
        Ty::ItemStack,
        &mut tag,
        DATA_VERSION_121,
        horizon_core::version::DATA_VERSION,
    );
    stacks::open(&mut tag);
    let stack = horizon_client::save::item_from_nbt(&tag);
    if stack.is_none() {
        log::warn!("1.21.1 mods: a dropped item was not understood: {snbt}");
    }
    stack
}

impl super::Game<'_> {
    /// What a call in the 1.21.1 mods' world left for Horizon: blocks, block entities, then the
    /// items they dropped (read as 1.21.1 writes them).
    pub(in crate::game) fn apply_java121(&mut self, dimension: &str, out: &horizon_jvm_remote::mirror121::Outcome) {
        if !out.server_packets.is_empty() {
            PENDING_SERVER_PACKETS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .extend(out.server_packets.iter().cloned());
        }
        if !out.packets.is_empty() {
            PENDING_PACKETS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .extend(out.packets.iter().cloned());
        }
        if !out.carried.is_empty() {
            self.java121_carry_players(&out.carried);
        }
        for (player, json) in &out.players {
            super::java_mods_120::player_changes::changed(player, json, true);
        }
        // A block set or changed: a block drawn by code there is drawn on the next tick, not at
        // the next half-second look.
        riding::blocks_changed(riding::MODS_121, out.set.iter().map(|s| s.pos));
        if !out.set.is_empty() || !out.block_entities.is_empty() {
            drawn::soon();
        }
        // Not the worldgen's thousands: the few blocks a click or a tick set, so a block that
        // vanishes can be traced to the call that took it.
        if !out.set.is_empty() && out.set.len() <= 16 {
            for s in &out.set {
                log::info!("1.21.1 mods: their code set {:?} to {}", s.pos, s.state);
            }
        }
        if !out.set.is_empty() {
            redstone::changed(out.set.iter().map(|s| s.pos));
            for s in &out.set {
                redstone::handled(s.pos);
            }
        }
        // What their code did to Horizon's own entities it found (a vacuum hopper's items, a
        // grinder's mobs).
        for change in &out.entities {
            self.java_entity_change(change, stack_from_121);
        }
        // What their code did to the scoreboard, done to Horizon's.
        for line in &out.scoreboard {
            let (ok, _) = self.run_console_command(line, false);
            if !ok {
                log::info!("1.21.1 mods: their scoreboard change didn't take in Horizon's: {line}");
            }
        }
        // Criteria their code met for the player here (a mod's own trigger).
        if !out.advancements.is_empty() {
            let me = self.java120_actor();
            for (player, id, criterion) in &out.advancements {
                if *player != me {
                    continue;
                }
                if !self.grant_advancement_by_id(id, criterion) {
                    log::info!("1.21.1 mods: {id}'s {criterion} met, not an advancement Horizon has (or already met)");
                }
            }
        }
        self.apply_java120(dimension, &out.set, &out.block_entities, &[]);
        for (_, snbt) in out.added.iter().filter(|(d, _)| d == dimension) {
            self.java121_add_entity(snbt);
        }
        for item in &out.spawned {
            if item.dimension != dimension {
                continue;
            }
            if item.experience > 0 {
                self.spawn_orbs(item.pos, item.experience);
                continue;
            }
            if let Some(stack) = stack_from_121(&item.snbt) {
                // `ItemEntity.setDefaultPickUpDelay`: 10 ticks before anyone can pick it up.
                self.spawn_item(stack, item.pos, item.motion, 10);
            }
        }
    }
}

/// The hub's key for a command tree with the 1.21.1 mods' commands merged in.
const KEY_121: u64 = (1 << 63) | (1 << 61);

/// The 1.21.1 mods' commands (not vanilla's or Horizon's): their names, and their tree as a root of
/// the commands report. Read once, as the runtime's server has loaded its data.
struct Commands121 {
    names: std::collections::HashSet<String>,
    tree: serde_json::Value,
}

static COMMANDS: std::sync::OnceLock<Commands121> = std::sync::OnceLock::new();

fn commands() -> Option<&'static Commands121> {
    if let Some(commands) = COMMANDS.get() {
        return Some(commands);
    }
    learn_commands(RUNTIME.try_lock().ok()?.as_mut()?)
}

fn learn_commands(runtime: &mut Runtime121) -> Option<&'static Commands121> {
    use super::java_mods_120::commands::horizons;
    let theirs: Vec<String> = match runtime.command_names() {
        Ok(names) => names.into_iter().filter(|n| !horizons(n)).collect(),
        Err(e) => {
            log::warn!("1.21.1 mods: their commands can't be read: {e}");
            return None;
        }
    };
    let tree = if theirs.is_empty() {
        serde_json::json!({"type": "root", "children": {}})
    } else {
        match runtime.command_tree(&theirs) {
            Ok(tree) => tree,
            Err(e) => {
                log::warn!("1.21.1 mods: their command tree can't be read: {e}");
                return None;
            }
        }
    };
    if !theirs.is_empty() {
        log::info!("1.21.1 mods: commands /{}", theirs.join(", /"));
    }
    Some(COMMANDS.get_or_init(|| Commands121 {
        names: theirs.into_iter().collect(),
        tree,
    }))
}

impl super::Game<'_> {
    /// Each tick: the 1.21.1 mods' commands into the players' command trees (once, and again when
    /// the hub's tree is set anew).
    pub(in crate::game) fn tick_java121_commands(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        if let Some(commands) = commands()
            && host.hub.mod_commands_key() != Some(KEY_121)
            && let Some(tree) =
                super::java_mods_120::commands::merged(host.hub.mod_commands(), &commands.tree)
        {
            host.hub.set_mod_commands(KEY_121, tree);
        }
    }

    /// `line` (no slash) from `conn`'s player, when a 1.21.1 mod owns the command, or its selector names one of their
    /// entity types (`/kill @e[type=...]`), which live in the runtime with vanilla's commands: run there as them. False
    /// when it is Horizon's (`/kill @e` is both's: the mods' entities go first).
    pub(in crate::game) fn guest_java121_command(&mut self, conn: u32, line: &str) -> bool {
        use super::java_mods_120::commands::{kills_all, selected_types};
        let name = line.split_whitespace().next().unwrap_or_default();
        if commands().is_some_and(|c| c.names.contains(name)) || selected_types(line).any(mobs::theirs) {
            return self.run_java121_command(conn, line, false);
        }
        if up() && kills_all(line) {
            self.run_java121_command(conn, line, true);
        }
        false
    }

    /// `line` run in the runtime, over the mods' own entities alone (each runtime's) when `each`.
    fn run_java121_command(&mut self, conn: u32, line: &str, each: bool) -> bool {
        let Some(guest) = self.hub_host().hub.guest(conn).filter(|g| g.placed) else {
            return false;
        };
        let (uuid, player, permission) = (
            super::java_mods_120::uuid_string(guest.uuid),
            guest.name.clone(),
            guest.permission,
        );
        self.as_guest(conn, |g| {
            let dimension = g.dim.id().to_owned();
            let at = g.player.as_ref().map_or([0.0; 3], |p| [p.position.x, p.position.y, p.position.z]);
            let ran = {
                let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
                let runtime = guard.as_mut()?;
                runtime.command_in_world(
                    &Level121(super::java_mods_120::Level(g)),
                    (&uuid, &player),
                    &dimension,
                    at,
                    i32::from(permission),
                    line,
                    each,
                )
            };
            match ran {
                Ok((_, said, out)) => {
                    g.apply_java121(&dimension, &out);
                    for json in said {
                        super::java_mods_120::commands::told(&uuid, &json, false);
                    }
                }
                Err(e) => log::warn!("1.21.1 mods: /{line} failed: {e}"),
            }
            Some(())
        });
        super::java_mods_120::commands::send_told(self.hub_host());
        true
    }
}

/// How many positions around the player are tried for a random tick each game tick: about the
/// density vanilla's `randomTickSpeed` 3 gives (3 per 4096 blocks) over 64 x 64 x 24 blocks.
const RANDOM_SAMPLES: usize = 72;

impl super::Game<'_> {
    /// The random ticks of the 1.21.1 mods' blocks near the player (a crop grows, a sapling tries
    /// to): positions tried at vanilla's density, those of the mods' blocks sent to their code.
    pub(in crate::game) fn tick_java121_random(&mut self) {
        if self.remote.is_some() || NAMESPACES.read().unwrap_or_else(|e| e.into_inner()).is_none() {
            return;
        }
        let Some(p) = self.player.as_ref() else {
            return;
        };
        let centre = [p.position.x.floor() as i32, p.position.y.floor() as i32, p.position.z.floor() as i32];
        // xorshift, seeded by the game time: no two ticks try the same positions.
        let mut state = (self.world.game_time as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1;
        let mut next = |range: i32| {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            (state % range as u64) as i32
        };
        let registry = self.pack.assets.registry;
        let mut positions: Vec<[i32; 3]> = Vec::new();
        for _ in 0..RANDOM_SAMPLES {
            let (x, y, z) = (centre[0] + next(64) - 32, centre[1] + next(24) - 12, centre[2] + next(64) - 32);
            if !self.world.loaded(x, z) {
                continue;
            }
            if owns_state(registry, self.world.block(x, y, z)) {
                positions.push([x, y, z]);
            }
        }
        if positions.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let ticked = {
            // Crops and saplings grow by these: a moment's wait, as a machine's tick has.
            let Some(mut guard) = lock_runtime_for(TICK_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.tick_blocks_in_world(
                &Level121(super::java_mods_120::Level(self)),
                &dimension,
                &positions,
                true,
            )
        };
        match ticked {
            Ok((_, out)) => self.apply_java121(&dimension, &out),
            Err(e) => tick_failed_once(&e),
        }
    }
}

impl super::Game<'_> {
    /// The player acting now breaks the block at `pos`: a 1.21.1 mod's block is broken by its own
    /// code (`ServerPlayerGameMode.destroyBlock` with the tool in hand: its own loot, the right
    /// tool, fortune and silk touch, the tool worn), as the 1.20.1 mods' are. Some(whether it
    /// went) when it was theirs and their runtime took it; None leaves it to Horizon.
    pub(in crate::game) fn java121_break(
        &mut self,
        pos: [i32; 3],
        state: horizon_world::registry::BlockStateId,
    ) -> Option<bool> {
        if self.remote.is_some() {
            return None;
        }
        let name = super::java_mods_120::state_name(self.pack.assets.registry, state);
        if !owns(&name) {
            return None;
        }
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let player = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let stance = self.java120_stance();
        let held = self.held().cloned();
        let item = held.as_ref().map(|h| h.item.to_string()).unwrap_or_default();
        let count = held.as_ref().map_or(0, |h| h.count as i32);
        let damage = held.as_ref().map_or(0, |h| h.damage as i32);
        let enchantments = held
            .as_ref()
            .map(|h| {
                h.enchantments()
                    .iter()
                    .map(|(id, level)| format!("{id}={level}"))
                    .collect::<Vec<_>>()
                    .join(",")
            })
            .unwrap_or_default();
        let broke = {
            // The player waits on it: a busy runtime (worldgen) is waited for a moment.
            let mut guard = lock_runtime_for(BUSY_WAIT)?;
            let runtime = guard.as_mut()?;
            runtime.for_id(&name);
            runtime.break_block_in_world(
                &Level121(super::java_mods_120::Level(self)),
                (&actor, &player),
                &dimension,
                pos,
                (&item, count, damage, &enchantments),
                creative,
                stance,
            )
        };
        let (goes, (after, after_count, after_damage), out) = match broke {
            Ok(broke) => broke,
            Err(e) => {
                log::warn!("1.21.1 mods: breaking {name} failed: {e}");
                return None;
            }
        };
        self.apply_java121(&dimension, &out);
        // The tool as their code left it: worn, or broken.
        if !creative && (after.as_str(), after_count, after_damage) != (item.as_str(), count, damage) {
            if after.is_empty() || after_count <= 0 {
                *self.held_mut() = None;
            } else if let Some(h) = self.held_mut().as_mut()
                && *h.item == *after
            {
                h.count = after_count as _;
                h.damage = after_damage as _;
            }
        }
        Some(goes)
    }
}

impl super::Game<'_> {
    /// The player acting now is about to break the block at `pos`: when it is a 1.21.1 mod's, its
    /// own going runs first (a container drops what it holds), as vanilla's `destroyBlock` does.
    pub(in crate::game) fn java121_before_break(
        &mut self,
        pos: [i32; 3],
        state: horizon_world::registry::BlockStateId,
    ) {
        if self.remote.is_some() {
            return;
        }
        let name = super::java_mods_120::state_name(self.pack.assets.registry, state);
        if !owns(&name) {
            return;
        }
        redstone::handled(pos);
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let player = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let went = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.for_id(&name);
            runtime.before_break_in_world(
                &Level121(super::java_mods_120::Level(self)),
                (&actor, &player),
                &dimension,
                pos,
                creative,
            )
        };
        match went {
            Ok(out) => self.apply_java121(&dimension, &out),
            Err(e) => log::warn!("1.21.1 mods: before breaking {name}: {e}"),
        }
    }
}


impl super::Game<'_> {
    /// The player acting now right-clicks at nothing with one of the 1.21.1 mods' items in that
    /// hand: the item's own use runs in their runtime (a backpack, a wand, a guide book opens).
    /// `Some(swing)` when they took it; `None` for Horizon to go on.
    pub(in crate::game) fn java121_use_item(&mut self, off_hand: bool) -> Option<bool> {
        if self.remote.is_some() {
            return None;
        }
        let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned())?;
        let item = held.item.to_string();
        if !owns(&item) {
            return None;
        }
        if self.java121_holds() {
            return Some(false);
        }
        self.java121_use_held(&item, false);
        let given = if held.extra.is_some() { super::java_mods_120::screens::stack_snbt_121(&held) } else { item.clone() };
        let count = held.count as i32;
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let stance = self.java120_stance();
        let used = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                log::warn!("1.21.1 mods: their runtime was busy; this use did nothing");
                return None;
            };
            let runtime = guard.as_mut()?;
            runtime.for_id(&item);
            runtime.use_item_in_world(
                &Level121(super::java_mods_120::Level(self)),
                (&actor, &name),
                &dimension,
                off_hand,
                &given,
                count,
                creative,
                stance,
            )
        };
        let used = match used {
            Ok(used) => used,
            Err(e) => {
                log::warn!("1.21.1 mods: using {item}: {e}");
                return None;
            }
        };
        log::info!(
            "1.21.1 mods: using {item} x{count}: result {}, now holding {} x{}",
            used.result,
            used.item.get(..80).unwrap_or(&used.item),
            used.count
        );
        self.apply_java121(&dimension, &used.outcome);
        if let Some((kind, _)) = &used.menu {
            self.java121_opened(&actor, kind);
        }
        self.java121_held_after(hand, Some(&held), &used.item, used.count);
        self.java121_slots_after(&used.slots);
        if used.result == 0 {
            return None;
        }
        if used.menu.is_none() {
            self.java121_holding(&item, off_hand);
        }
        Some(used.result == 2)
    }
}
