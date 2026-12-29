//! The 1.20.1 mods' blocks that Horizon replaced itself (a command, a piston, a fluid): their own
//! going runs at the next tick, as `java_mods_121/redstone.rs` has it for the 1.21.1 mods'. A
//! player's break, an explosion and what their own code sets ran it already.

use super::{Level, drawn, route_id, state_name, tick_failed_once};
use horizon_world::registry::BlockStateId;
use std::sync::Mutex;

/// Where, the state it was, the state now, and the block entity as Horizon still held it.
static REPLACED: Mutex<Vec<([i32; 3], u32, u32, String)>> = Mutex::new(Vec::new());
static HANDLED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());

/// `LevelAccess::observe_block_changed`: one of their blocks gave way to another block.
pub(crate) fn block_replaced(
    pos: [i32; 3],
    old: u32,
    new: u32,
    entity: impl FnOnce() -> Option<String>,
) {
    if old == new || !drawn::theirs(old) {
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
    pub(super) fn java120_replaced_tick(&mut self) {
        let replaced = std::mem::take(&mut *REPLACED.lock().unwrap_or_else(|e| e.into_inner()));
        let handled = std::mem::take(&mut *HANDLED.lock().unwrap_or_else(|e| e.into_inner()));
        let dimension = self.dim.id().to_owned();
        for (pos, old, new, entity) in replaced {
            let name = |id: u32| state_name(self.pack.assets.registry, BlockStateId(id));
            let (old, new) = (name(old), name(new));
            let block = |n: &str| n.split('[').next().unwrap_or(n).to_owned();
            // The same block in another state (a lit furnace going out) isn't a going.
            if handled.contains(&pos) || block(&old) == block(&new) {
                continue;
            }
            let _route = route_id(&old);
            let went = {
                let Some(mut guard) = super::wait_for_runtime() else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.block_removed(&Level(self), &dimension, pos, &old, &new, &entity)
            };
            match went {
                Ok(done) => {
                    self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned)
                }
                Err(e) => tick_failed_once(&e),
            }
        }
    }
}
