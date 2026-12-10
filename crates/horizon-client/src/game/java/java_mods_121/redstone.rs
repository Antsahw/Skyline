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

/// The runtime started again: its sources are asked again.
pub(super) fn forget() {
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
            let names = runtime.signal_sources().unwrap_or_else(|e| {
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
            if updated.is_empty() {
                return;
            }
            let mut positions = std::mem::take(&mut *updated);
            positions.sort_unstable();
            positions.dedup();
            positions
        };
        let dimension = self.dim.id().to_owned();
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let heard = {
            let Some(mut guard) = super::lock_runtime_for(std::time::Duration::from_millis(20)) else {
                UPDATED.lock().unwrap_or_else(|e| e.into_inner()).extend(positions);
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.neighbours_in_world(&super::Level121(super::super::java_mods_120::Level(self)), &dimension, &flat)
        };
        match heard {
            Ok((_, outcome)) => self.apply_java121(&dimension, &outcome),
            Err(e) => log::warn!("1.21.1 mods: their blocks hearing their neighbours: {e}"),
        }
    }
}
