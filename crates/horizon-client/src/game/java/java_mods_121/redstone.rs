//! The redstone of the 1.21.1 mods' blocks, for Horizon's own redstone, as the 1.20.1 glue
//! does it (`java_mods_120/redstone.rs`, whose table both share): which of their states are
//! sources, asked once; what a block gives toward each side, asked whenever their code sets
//! a block and when Horizon's redstone reads a source nobody asked about (a world just
//! loaded). A change updates the block's neighbours.

use super::super::java_mods_120::redstone;
use std::sync::Mutex;

/// Positions their code set since the last tick (a lever flipped, a sensor's state).
static CHANGED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());
static SOURCES_KNOWN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Positions their code set: what they give is asked at the next tick.
pub(super) fn changed(positions: impl IntoIterator<Item = [i32; 3]>) {
    let mut all = CHANGED.lock().unwrap_or_else(|e| e.into_inner());
    all.extend(positions);
    all.truncate(4096);
}

/// The states that give redstone as the runtime said them while it started ([`learn`]).
static LEARNED: Mutex<Option<Vec<String>>> = Mutex::new(None);

/// Asks which of their states give redstone, before the game's thread has the runtime: it takes a while.
pub(super) fn learn(runtime: &mut horizon_jvm_remote::boot121::Runtime121) {
    if let Ok(names) = runtime.signal_sources() {
        *LEARNED.lock().unwrap_or_else(|e| e.into_inner()) = Some(names);
    }
}

/// The runtime started again: its sources are asked again.
pub(super) fn forget() {
    *LEARNED.lock().unwrap_or_else(|e| e.into_inner()) = None;
    SOURCES_KNOWN.store(false, std::sync::atomic::Ordering::SeqCst);
}

impl super::super::Game<'_> {
    /// The redstone of the mods' blocks set or read since the last tick, asked and kept. Each
    /// tick of the mods' level.
    pub(in crate::game) fn java121_redstone_tick(&mut self) {
        if !self.java121_up() {
            return;
        }
        if !SOURCES_KNOWN.load(std::sync::atomic::Ordering::SeqCst) {
            let Some(mut guard) = super::lock_runtime_for(std::time::Duration::from_millis(20)) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let learned = LEARNED.lock().unwrap_or_else(|e| e.into_inner()).take();
            let names = learned.map_or_else(|| runtime.signal_sources(), Ok).unwrap_or_else(|e| {
                log::warn!("1.21.1 mods: which of their blocks give redstone: {e}");
                Vec::new()
            });
            drop(guard);
            let registry = self.pack.assets.registry;
            let states: Vec<u32> = names
                .iter()
                .filter_map(|n| super::super::render_control::parse_state(registry, n).ok().map(|s| s.0))
                .collect();
            if !states.is_empty() {
                log::info!("1.21.1 mods: {} of their block states give redstone", states.len());
            }
            redstone::add_sources(states);
            SOURCES_KNOWN.store(true, std::sync::atomic::Ordering::SeqCst);
        }
        let mut asked: Vec<[i32; 3]> = std::mem::take(&mut *CHANGED.lock().unwrap_or_else(|e| e.into_inner()));
        let (mine, theirs): (Vec<_>, Vec<_>) = redstone::take_missed()
            .into_iter()
            .partition(|&[x, y, z]| self.java121_owns(self.world.block(x, y, z)));
        redstone::put_back_missed(theirs);
        asked.extend(mine);
        if asked.is_empty() {
            return;
        }
        asked.sort_unstable();
        asked.dedup();
        // A block no longer theirs takes what it gave with it.
        let (owned, gone): (Vec<_>, Vec<_>) =
            asked.into_iter().partition(|&[x, y, z]| self.java121_owns(self.world.block(x, y, z)));
        for pos in gone {
            if redstone::keep(pos, None) {
                self.java120_signal_changed(pos);
            }
        }
        if owned.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let flat: Vec<i32> = owned.iter().flatten().copied().collect();
        let answer = {
            let Some(mut guard) = super::lock_runtime_for(std::time::Duration::from_millis(50)) else {
                changed(owned);
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.block_signals_in_world(&super::Level121(super::super::java_mods_120::Level(self)), &dimension, &flat)
        };
        let signals = match answer {
            Ok(signals) => signals,
            Err(e) => {
                log::warn!("1.21.1 mods: what redstone their blocks give: {e}");
                return;
            }
        };
        for (pos, signals) in owned.into_iter().zip(signals) {
            let state = self.world.block(pos[0], pos[1], pos[2]);
            if redstone::keep(pos, Some((state, signals))) {
                self.java120_signal_changed(pos);
            }
        }
    }
}

/// Whether each state (by id) is a 1.21.1 mod's: made once their namespaces are known.
static OURS: std::sync::OnceLock<Vec<bool>> = std::sync::OnceLock::new();
/// The positions whose neighbours Horizon updated with one of their blocks among them.
static UPDATED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());
/// Their blocks that heard a neighbour, by themselves.
static ALONE: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());

/// Whether `state` is a block of the 1.21.1 mods', once their runtime is up.
pub(crate) fn theirs(state: horizon_world::registry::BlockStateId) -> bool {
    OURS.get().is_some_and(|ours| ours.get(state.0 as usize) == Some(&true))
}

/// `LevelAccess::foreign_neighbor_changed`: one of the 1.21.1 mods' blocks at `pos` hears a
/// neighbour, by its own code at the next tick. Kept here too, as an update of one block alone
/// (a repeater's output) is no [`UPDATED`] source. That block alone hears it: told as a change beside it, the pipes around
/// it heard one too, and Create's worked out their whole network again, every tick.
pub(crate) fn hears(pos: horizon_core::position::BlockPos, state: horizon_world::registry::BlockStateId) -> bool {
    if !OURS.get().is_some_and(|o| o.get(state.0 as usize) == Some(&true)) {
        return false;
    }
    let mut alone = ALONE.lock().unwrap_or_else(|e| e.into_inner());
    if alone.len() >= 1 << 16 {
        return false;
    }
    let p = [pos.x, pos.y, pos.z];
    if alone.last() != Some(&p) {
        alone.push(p);
    }
    true
}

impl super::super::Game<'_> {
    /// `LevelAccess::observe_neighbours_updated`: kept when a neighbour of `source` is one of
    /// the 1.21.1 mods' blocks (`state_at` reads the level).
    pub(in crate::game) fn java121_neighbours_updated(
        source: horizon_core::position::BlockPos,
        state_at: impl Fn(horizon_core::position::BlockPos) -> horizon_world::registry::BlockStateId,
    ) {
        let Some(ours) = OURS.get() else {
            return;
        };
        let near = [(1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)].iter().any(|&(x, y, z)| {
            let id = state_at(horizon_core::position::BlockPos::new(source.x + x, source.y + y, source.z + z)).0;
            ours.get(id as usize).copied().unwrap_or(false)
        });
        if near {
            let mut updated = UPDATED.lock().unwrap_or_else(|e| e.into_inner());
            let p = [source.x, source.y, source.z];
            if updated.len() < 1 << 16 && updated.last() != Some(&p) {
                updated.push(p);
            }
        }
    }

    /// Their blocks hear the neighbour updates kept since the last tick; a busy runtime keeps
    /// them for the next.
    pub(in crate::game) fn java121_neighbours_tick(&mut self) {
        if !self.java121_up() {
            return;
        }
        if OURS.get().is_none() {
            let registry = self.pack.assets.registry;
            let ours = (0..registry.len() as u32)
                .map(|id| {
                    registry
                        .state(horizon_world::registry::BlockStateId(id))
                        .is_some_and(|s| super::owns(&s.name))
                })
                .collect();
            let _ = OURS.set(ours);
        }
        let positions: Vec<[i32; 3]> = {
            let mut updated = UPDATED.lock().unwrap_or_else(|e| e.into_inner());
            if updated.is_empty() && ALONE.lock().unwrap_or_else(|e| e.into_inner()).is_empty() {
                return;
            }
            let mut positions = std::mem::take(&mut *updated);
            positions.sort_unstable();
            positions.dedup();
            positions
        };
        let dimension = self.dim.id().to_owned();
        // Those one of the changes tells already hear it from there.
        let alone: Vec<[i32; 3]> = {
            let mut alone = std::mem::take(&mut *ALONE.lock().unwrap_or_else(|e| e.into_inner()));
            alone.sort_unstable();
            alone.dedup();
            let beside = |a: &[i32; 3]| {
                (0..3).any(|i| [-1, 1].iter().any(|d| {
                    let mut b = *a;
                    b[i] += d;
                    positions.binary_search(&b).is_ok()
                }))
            };
            alone.retain(|a| !beside(a));
            alone
        };
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let heard = {
            let Some(mut guard) = super::lock_runtime_for(std::time::Duration::from_millis(20)) else {
                UPDATED.lock().unwrap_or_else(|e| e.into_inner()).extend(positions);
                ALONE.lock().unwrap_or_else(|e| e.into_inner()).extend(alone);
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.neighbours_in_world(&super::Level121(super::super::java_mods_120::Level(self)), &dimension, &flat, &alone.concat())
        };
        match heard {
            Ok((_, outcome)) => self.apply_java121(&dimension, &outcome),
            Err(e) => log::warn!("1.21.1 mods: their blocks hearing their neighbours: {e}"),
        }
    }
}

/// Their blocks Horizon replaced (a piston, a fluid, a block it set), for their own going at
/// the next tick: position, the state it was, the state now.
static REPLACED: Mutex<Vec<([i32; 3], u32, u32, String)>> = Mutex::new(Vec::new());
/// Positions whose block's going already ran this tick (a player's break, an explosion, their
/// own code's change): not run again.
static HANDLED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());

/// `LevelAccess::observe_block_changed`: one of their blocks gave way to another block;
/// `entity` its block entity as Horizon still holds it.
pub(crate) fn block_replaced(pos: [i32; 3], old: u32, new: u32, entity: impl FnOnce() -> Option<String>) {
    let Some(ours) = OURS.get() else {
        return;
    };
    if !ours.get(old as usize).copied().unwrap_or(false) || old == new {
        return;
    }
    let mut replaced = REPLACED.lock().unwrap_or_else(|e| e.into_inner());
    if replaced.len() < 4096 {
        replaced.push((pos, old, new, entity().unwrap_or_default()));
    }
}

/// The block at `pos` had its going run already (or its change is their own code's).
pub(in crate::game) fn handled(pos: [i32; 3]) {
    let mut handled = HANDLED.lock().unwrap_or_else(|e| e.into_inner());
    if handled.len() < 1 << 16 {
        handled.push(pos);
    }
}

impl super::super::Game<'_> {
    /// Their blocks Horizon replaced since the last tick have their going run (a chest of
    /// theirs a piston broke drops what it held), unless it already ran.
    pub(in crate::game) fn java121_replaced_tick(&mut self) {
        if !self.java121_up() {
            return;
        }
        let replaced = std::mem::take(&mut *REPLACED.lock().unwrap_or_else(|e| e.into_inner()));
        let handled = std::mem::take(&mut *HANDLED.lock().unwrap_or_else(|e| e.into_inner()));
        if replaced.is_empty() {
            return;
        }
        let registry = self.pack.assets.registry;
        let dimension = self.dim.id().to_owned();
        let name = |id: u32| super::super::java_mods_120::state_name(registry, horizon_world::registry::BlockStateId(id));
        let block = |n: &str| n.split('[').next().unwrap_or(n).to_owned();
        for (pos, old, new, entity) in replaced {
            if handled.contains(&pos) {
                continue;
            }
            let (old, new) = (name(old), name(new));
            // The same block in another state (a lit furnace going out) isn't a going.
            if block(&old) == block(&new) {
                continue;
            }
            let went = {
                let Some(mut guard) = super::lock_runtime_for(std::time::Duration::from_millis(50)) else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    return;
                };
                runtime.removed_in_world(
                    &super::Level121(super::super::java_mods_120::Level(self)),
                    &dimension,
                    pos,
                    &old,
                    &new,
                    &entity,
                )
            };
            match went {
                Ok((_, out)) => self.apply_java121(&dimension, &out),
                Err(e) => log::warn!("1.21.1 mods: the going of {old} at {pos:?}: {e}"),
            }
        }
    }
}
