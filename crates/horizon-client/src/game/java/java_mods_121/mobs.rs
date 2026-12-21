//! The 1.21.1 mods' mobs (the 1.20.1 module's counterpart, docs/java-bridge-121.md M5): they live
//! in the runtime's mirror level and tick there through their own code; each tick the server half
//! asks where they are and how their renderers draw them, and the entries join the 1.20.1 mobs'
//! message ([`super::super::java_mods_120::mobs`]), which the window already draws.

use super::super::java_mods_120::mobs::{MobEntry, looks_from_json, split_looks, stale_platform};
use super::{Level121, RUNTIME, tick_failed_once};
use crate::game::Game;
use std::sync::Mutex;

/// How often (in ticks) the mobs are looked at while there are none.
const IDLE_EVERY: u64 = 20;

/// The mods' entity types, from when their runtime started.
static TYPES: Mutex<Vec<String>> = Mutex::new(Vec::new());
/// How many mobs the runtime had at the last tick.
static LAST_COUNT: Mutex<usize> = Mutex::new(0);
/// Where each mob was at the last tick, for reach checks.
static POSITIONS: Mutex<Vec<(i32, [f64; 3])>> = Mutex::new(Vec::new());
/// The 1.21.1 runtime's entity ids start here (`Entities121.FIRST_ID`).
pub(in crate::game) const FIRST_ID: i32 = 0x7fff_0000;
/// How far (squared, in blocks) a player may reach a mob (vanilla's interaction range plus slack).
const REACH_SQUARED: f64 = 36.0;
/// Which world's mobs the runtime holds, and the dimensions of it whose saved mobs are in already
/// (a save before that never writes over the mobs it would have loaded).
static HELD: Mutex<Option<(std::path::PathBuf, std::collections::HashSet<String>)>> = Mutex::new(None);

/// Where a dimension's mobs are kept, beside its other data.
fn kept_at(root: &std::path::Path, dimension: &str) -> std::path::PathBuf {
    horizon_client::save::dimension_dir(root, dimension).join("data/skyline/entities121.json")
}
/// What was last sent, for a tick that is skipped.
static LAST_ENTRIES: Mutex<Vec<MobEntry>> = Mutex::new(Vec::new());

/// A runtime is up: its mods' entity types, for Horizon's commands (beside the 1.20.1 mods').
pub(super) fn know_types(runtime: &mut horizon_jvm_remote::boot121::Runtime121) {
    match runtime.mod_entity_types() {
        Ok(types) => {
            TYPES
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .extend(types.iter().cloned());
            super::super::java_mods_120::mobs::add_types(types);
        }
        Err(e) => log::warn!("1.21.1 mods: their entity types can't be listed: {e}"),
    }
}

/// Whether `kind` is one of the 1.21.1 mods' entity types.
pub(in crate::game) fn theirs(kind: &str) -> bool {
    TYPES.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|t| t == kind)
}

impl Game<'_> {
    /// The server half, each tick: the 1.21.1 mods' mobs tick, and their entries for the players'
    /// games (the 1.20.1 mobs' JSON, ids from the runtime's own range) come back, with whether
    /// there are or were any.
    pub(in crate::game) fn tick_java121_mob_entries(&mut self) -> (Vec<MobEntry>, bool) {
        let mut last = LAST_ENTRIES.lock().unwrap_or_else(|e| e.into_inner());
        let idle = *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) == 0;
        if idle && !self.ticks.is_multiple_of(IDLE_EVERY) {
            return (last.clone(), !last.is_empty());
        }
        let dimension = self.dim.id().to_owned();
        let players = self.java120_players_here();
        let answer = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return (last.clone(), !last.is_empty());
            };
            let Some(runtime) = guard.as_mut() else {
                return (Vec::new(), false);
            };
            let world = Level121(super::super::java_mods_120::Level(self));
            self.java121_bring_mobs(runtime, &world, &dimension);
            runtime
                .tick_entities_in_world(&world, &dimension, &players)
                .and_then(|(entities, out)| {
                    if entities.is_empty() {
                        return Ok((entities, out, std::collections::HashMap::new()));
                    }
                    // A platform jar older than the binary call (not rebuilt since: build121.sh,
                    // build121neo.sh) is asked for JSON.
                    static OLD: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
                    if !OLD.load(std::sync::atomic::Ordering::Relaxed) {
                        match runtime.render_entities_bin_in_world(&world, &dimension) {
                            Ok(bytes) => return Ok((entities, out, split_looks(&bytes))),
                            Err(e) if stale_platform(&e) => {
                                OLD.store(true, std::sync::atomic::Ordering::Relaxed);
                                log::warn!(
                                    "1.21.1 mods: the runtime's platform jar is older than this Horizon (asked the old, \
                                     slower way); rebuild it: tools/java_bridge/build121.sh and build121neo.sh"
                                );
                            }
                            Err(e) => return Err(e),
                        }
                    }
                    let json = runtime.render_entities_in_world(&world, &dimension)?;
                    Ok((entities, out, looks_from_json(&json)))
                })
        };
        let (entities, out, looks) = match answer {
            Ok(answer) => answer,
            Err(e) => {
                tick_failed_once(&e);
                return (last.clone(), !last.is_empty());
            }
        };
        let was = std::mem::replace(
            &mut *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()),
            entities.len(),
        );
        self.apply_java121(&dimension, &out);
        *POSITIONS.lock().unwrap_or_else(|e| e.into_inner()) =
            entities.iter().map(|e| (e.id, e.pos)).collect();
        if entities.is_empty() && was == 0 {
            last.clear();
            return (Vec::new(), false);
        }
        *last = entities
            .iter()
            .map(|e| {
                let head = serde_json::json!({
                    "id": e.id, "kind": e.kind, "p": e.pos, "r": e.rot, "s": e.size, "h": e.health,
                });
                MobEntry::new(e.id, &head, looks.get(&e.id).cloned())
            })
            .collect();
        (last.clone(), true)
    }

    /// The server half of `/summon` for one of the 1.21.1 mods' types: made in the runtime. None
    /// when `kind` isn't theirs, else whether it was made.
    pub(in crate::game) fn java121_summon(&mut self, kind: &str, pos: [f64; 3]) -> Option<bool> {
        if !theirs(kind) {
            return None;
        }
        let dimension = self.dim.id().to_owned();
        let made = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let runtime = guard.as_mut()?;
            let world = Level121(super::super::java_mods_120::Level(self));
            runtime.spawn_entity_in_world(&world, &dimension, kind, pos, 0.0)
        };
        match made {
            Ok((id, out)) => {
                self.apply_java121(&dimension, &out);
                // The next tick asks for them, rather than wait out the idle pause.
                *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) += 1;
                Some(id.is_some())
            }
            Err(e) => {
                log::warn!("1.21.1 mods: /summon {kind} failed: {e}");
                Some(false)
            }
        }
    }

    /// The server half, before a dimension's first tick: the mobs its save kept go back into the
    /// runtime (and those of another world, opened before in this game, go).
    fn java121_bring_mobs(
        &self,
        runtime: &mut horizon_jvm_remote::boot121::Runtime121,
        world: &Level121<'_, '_>,
        dimension: &str,
    ) {
        let mut held = HELD.lock().unwrap_or_else(|e| e.into_inner());
        if held.as_ref().is_some_and(|(root, _)| root != &self.world_root) {
            if let Err(e) = runtime.clear_entities_in_world() {
                log::warn!("1.21.1 mods: the last world's mobs didn't go: {e}");
            }
            *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) = 0;
            *held = None;
        }
        let (_, loaded) = held.get_or_insert_with(|| (self.world_root.clone(), Default::default()));
        if !loaded.insert(dimension.to_owned()) {
            return;
        }
        let path = kept_at(&self.world_root, dimension);
        let Ok(text) = std::fs::read_to_string(&path) else {
            return;
        };
        let saved: Vec<String> = match serde_json::from_str(&text) {
            Ok(saved) => saved,
            Err(e) => {
                log::warn!("1.21.1 mods: {} unread: {e}", path.display());
                return;
            }
        };
        match runtime.load_entities_in_world(world, dimension, &saved) {
            Ok(n) => log::info!("1.21.1 mods: {n} of their mobs back in {dimension}"),
            Err(e) => log::warn!("1.21.1 mods: their mobs in {dimension} didn't load: {e}"),
        }
    }

    /// The server half, as a dimension saves: its mobs as the mods' code saves them, beside its
    /// other data. Not before they were brought in from there.
    pub(in crate::game) fn save_java121_mobs(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let in_already = HELD
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .is_some_and(|(root, loaded)| root == &self.world_root && loaded.contains(&dimension));
        if !in_already {
            return;
        }
        let saved = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.save_entities_in_world(&Level121(super::super::java_mods_120::Level(self)), &dimension)
        };
        let saved = match saved {
            Ok(saved) => saved,
            Err(e) => {
                log::warn!("1.21.1 mods: their mobs in {dimension} weren't saved: {e}");
                return;
            }
        };
        let path = kept_at(&self.world_root, &dimension);
        let written = (|| -> std::io::Result<()> {
            if saved.is_empty() && !path.exists() {
                return Ok(());
            }
            if let Some(dir) = path.parent() {
                std::fs::create_dir_all(dir)?;
            }
            let part = path.with_extension("json.part");
            std::fs::write(&part, serde_json::to_vec(&saved).unwrap_or_default())?;
            std::fs::rename(&part, &path)
        })();
        if let Err(e) = written {
            log::warn!("1.21.1 mods: {} not written: {e}", path.display());
        }
    }

    /// The server half of a natural spawn of one of the 1.21.1 mods' types, where Horizon's
    /// spawner picked it (`NaturalLevel::foreign_spawn`): the box it spawned in and how many
    /// may come together. None when `kind` isn't theirs or nothing spawned.
    pub(in crate::game) fn java121_spawn_natural(
        &self,
        kind: &str,
        pos: [f64; 3],
        yaw: f32,
        distance: f64,
    ) -> Option<(horizon_core::geometry::Aabb, u32)> {
        if !theirs(kind) {
            return None;
        }
        let dimension = self.dim.id().to_owned();
        let made = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return None;
            };
            let runtime = guard.as_mut()?;
            runtime.spawn_natural_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                pos,
                yaw,
                distance,
            )
        };
        let made = match made {
            Ok((made, _)) => made?,
            Err(e) => {
                tick_failed_once(&e);
                return None;
            }
        };
        *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) += 1;
        let half = f64::from(made.size[0]) / 2.0;
        Some((
            horizon_core::geometry::Aabb::new(
                horizon_core::geometry::Vec3::new(pos[0] - half, pos[1], pos[2] - half),
                horizon_core::geometry::Vec3::new(pos[0] + half, pos[1] + f64::from(made.size[1]), pos[2] + half),
            ),
            made.max_cluster,
        ))
    }

    /// The server half of a chunk-generation spawn of one of the 1.21.1 mods' types
    /// (`NaturalLevel::foreign_generation_spawn`): whether one spawned.
    pub(in crate::game) fn java121_spawn_generated(
        &self,
        kind: &str,
        column: [i32; 2],
        chunk: (i32, i32),
        yaw: f32,
    ) -> bool {
        if !theirs(kind) {
            return false;
        }
        let dimension = self.dim.id().to_owned();
        let made = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return false;
            };
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            runtime.spawn_generated_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                column,
                chunk,
                yaw,
            )
        };
        match made {
            Ok((true, _)) => {
                *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) += 1;
                true
            }
            Ok(_) => false,
            Err(e) => {
                tick_failed_once(&e);
                false
            }
        }
    }

    /// The server half: a connection's player attacks (`used` None) or uses one of the 1.21.1
    /// mods' entities. False when `id` isn't theirs, for Horizon to go on; else it was handled
    /// here: nothing for a spectator or from out of reach, else the mods' code runs it.
    pub(in crate::game) fn java121_entity_action(
        &mut self,
        conn: u32,
        id: i32,
        used: Option<&horizon_protocol::packets::play::Interact>,
    ) -> bool {
        if id < FIRST_ID {
            return false;
        }
        let Some(guest) = self.hub_host().hub.guest(conn) else {
            return true;
        };
        if guest.spectator() {
            return true;
        }
        let feet = guest.position;
        let near = POSITIONS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .find(|(i, _)| *i == id)
            .is_some_and(|(_, at)| {
                (0..3).map(|i| (at[i] - feet[i]) * (at[i] - feet[i])).sum::<f64>() < REACH_SQUARED
            });
        if !near {
            return true;
        }
        let swung = self.as_guest(conn, |g| g.java121_act_on(id, used)).flatten();
        if used.is_some() {
            self.lan_swing_back(conn, swung);
        }
        true
    }

    /// The player acting now hits or uses mod entity `id` with what's in that hand; whether the
    /// arm swings (None when it couldn't be asked).
    fn java121_act_on(&mut self, id: i32, used: Option<&horizon_protocol::packets::play::Interact>) -> Option<bool> {
        let off_hand = used.is_some_and(|p| p.hand == 1);
        let hand = if off_hand { crate::game::Hand::Off } else { crate::game::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned());
        let item = held.as_ref().map(|h| h.item.to_string()).unwrap_or_default();
        let count = held.as_ref().map_or(0, |h| h.count as i32);
        let dimension = self.dim.id().to_owned();
        let actor = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let creative = self.mode == horizon_client::command::args::GameMode::Creative;
        let stance = self.java120_stance().map(|s| (s.feet, f64::from(s.yaw), f64::from(s.pitch)));
        let done = {
            let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
            let runtime = guard.as_mut()?;
            runtime.entity_action_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                (&actor, &name),
                &dimension,
                id,
                used.is_none(),
                off_hand,
                &item,
                count,
                creative,
                used.is_some_and(|p| p.secondary),
                stance.unwrap_or(([0.0; 3], 0.0, 0.0)),
            )
        };
        let done = match done {
            Ok(done) => done,
            Err(e) => {
                log::warn!("1.21.1 mods: acting on entity {id} failed: {e}");
                return None;
            }
        };
        if used.is_none() {
            self.attack_ticks = 0;
        }
        self.apply_java121(&dimension, &done.outcome);
        if (done.item.as_str(), done.count) != (item.as_str(), count) {
            self.with_hand(hand, |g| {
                let damage = g.held().map_or(0, |h| h.damage);
                *g.held_mut() = (done.count > 0 && !done.item.is_empty() && done.item != "minecraft:air").then(|| {
                    horizon_client::items::ItemStack {
                        item: done.item.as_str().into(),
                        count: done.count as u32,
                        damage,
                        extra: None,
                        stack_id: horizon_core::provenance::StackId::NONE,
                    }
                });
            });
        }
        Some(done.result == 2)
    }
}
