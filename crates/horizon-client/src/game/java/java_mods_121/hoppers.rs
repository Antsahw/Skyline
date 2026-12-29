//! Horizon's hoppers and droppers at a 1.21.1 mod's block: the loader's own way in the runtime
//! (Fabric's Transfer API, NeoForge's item handler capability; a plain Container else). The
//! block entity is the mod's, kept by Horizon as opaque NBT, so an item goes in or out through
//! the mods' code and the NBT comes back changed, as every call's changes do.
//!
//! Asked only where a 1.21.1 mod's block is; a face that turns out to hold no items is not
//! asked again for two seconds (a hopper tries every 8 ticks).

use super::{Level121, lock_runtime_for, stack_from_121};
use horizon_client::items::ItemStack;
use horizon_core::geometry::Direction;
use horizon_jvm_remote::mirror120::Hopper;
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::Duration;

/// Faces with no item storage, by dimension, position and face: the game time to ask again.
static NO_STORAGE: Mutex<Option<HashMap<(String, [i32; 3], u8), i64>>> = Mutex::new(None);

/// How long a face with no storage is left alone (vanilla's hopper cooldown is 8 ticks).
const NO_STORAGE_TICKS: i64 = 40;

/// Stacks as the runtime takes a hopper's: `[id, count, damage(, snbt)]` or null each.
fn stacks_json(stacks: &[Option<&ItemStack>]) -> String {
    let slots: Vec<serde_json::Value> = stacks
        .iter()
        .map(|slot| match slot {
            None => serde_json::Value::Null,
            Some(s) => {
                let mut a = vec![
                    serde_json::json!(&*s.item),
                    serde_json::json!(s.count as i32),
                    serde_json::json!(s.damage as i32),
                ];
                if s.extra.is_some() {
                    a.push(serde_json::json!(super::super::java_mods_120::screens::stack_snbt_121(s)));
                }
                serde_json::Value::Array(a)
            }
        })
        .collect();
    serde_json::Value::Array(slots).to_string()
}

impl super::super::Game<'_> {
    /// The block at `pos`'s name when it is a 1.21.1 mod's that a hopper may ask about `face`.
    fn java121_hopper_block(&self, pos: [i32; 3], face: Direction) -> Option<String> {
        if self.remote.is_some() {
            return None;
        }
        let registry = self.pack.assets.registry;
        let here = self.world.block(pos[0], pos[1], pos[2]);
        if !super::owns_state(registry, here) {
            return None;
        }
        // Its full state, written out only for a block of theirs.
        let state = super::super::java_mods_120::state_name(registry, here);
        let key = (self.dim.id().to_owned(), pos, face as u8);
        let mut cache = NO_STORAGE.lock().unwrap_or_else(|e| e.into_inner());
        let cache = cache.get_or_insert_with(HashMap::new);
        match cache.get(&key) {
            Some(&until) if self.world.game_time < until => None,
            Some(_) => {
                cache.remove(&key);
                Some(state)
            }
            None => Some(state),
        }
    }

    fn java121_no_storage(&self, pos: [i32; 3], face: Direction) {
        let mut cache = NO_STORAGE.lock().unwrap_or_else(|e| e.into_inner());
        let cache = cache.get_or_insert_with(HashMap::new);
        if cache.len() > 4096 {
            cache.clear();
        }
        cache.insert(
            (self.dim.id().to_owned(), pos, face as u8),
            self.world.game_time + NO_STORAGE_TICKS,
        );
    }

    fn java121_moved<T>(
        &mut self,
        pos: [i32; 3],
        face: Direction,
        hopper: Hopper<T>,
        outcome: &horizon_jvm_remote::mirror121::Outcome,
    ) -> Option<Option<T>> {
        let dimension = self.dim.id().to_owned();
        self.apply_java121(&dimension, outcome);
        match hopper {
            Hopper::Moved(t) => Some(Some(t)),
            Hopper::Nothing => Some(None),
            Hopper::NoStorage => {
                self.java121_no_storage(pos, face);
                None
            }
        }
    }

    /// A hopper (or dropper) pushes one item of its slots (`stacks`, in order) into the 1.21.1
    /// mod's block at `pos` through `face`. None when the block isn't a 1.21.1 mod's or holds
    /// no items there (or the runtime is busy: the hopper tries again); else the slot whose
    /// item went in, if one did.
    pub(in crate::game) fn java121_hopper_insert(
        &mut self,
        pos: [i32; 3],
        face: Direction,
        stacks: &[Option<&ItemStack>],
    ) -> Option<Option<usize>> {
        let name = self.java121_hopper_block(pos, face)?;
        let json = stacks_json(stacks);
        let dimension = self.dim.id().to_owned();
        let moved = {
            let mut guard = lock_runtime_for(Duration::ZERO)?;
            let runtime = guard.as_mut()?;
            runtime.for_id(&name);
            runtime.hopper_insert_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                pos,
                face as u8,
                &json,
            )
        };
        match moved {
            Ok((hopper, outcome)) => self.java121_moved(pos, face, hopper, &outcome),
            Err(e) => {
                log::warn!("1.21.1 mods: a hopper's push into {pos:?} failed: {e}");
                self.java121_no_storage(pos, face);
                None
            }
        }
    }

    /// A hopper pulls one item out of the 1.21.1 mod's block at `pos` through `face`: the
    /// first it offers that fits (`any_room`: the hopper has an empty slot; else one of
    /// `partial`). None when the block isn't a 1.21.1 mod's or holds no items there; else the
    /// item, if one came.
    pub(in crate::game) fn java121_hopper_extract(
        &mut self,
        pos: [i32; 3],
        face: Direction,
        any_room: bool,
        partial: &[&ItemStack],
    ) -> Option<Option<ItemStack>> {
        let name = self.java121_hopper_block(pos, face)?;
        let partial: Vec<Option<&ItemStack>> = partial.iter().map(|s| Some(*s)).collect();
        let json = stacks_json(&partial);
        let dimension = self.dim.id().to_owned();
        let moved = {
            let mut guard = lock_runtime_for(Duration::ZERO)?;
            let runtime = guard.as_mut()?;
            runtime.for_id(&name);
            runtime.hopper_extract_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                pos,
                face as u8,
                any_room,
                &json,
            )
        };
        let (hopper, outcome) = match moved {
            Ok(moved) => moved,
            Err(e) => {
                log::warn!("1.21.1 mods: a hopper's pull out of {pos:?} failed: {e}");
                self.java121_no_storage(pos, face);
                return None;
            }
        };
        let item = self.java121_moved(pos, face, hopper, &outcome)?;
        Some(item.and_then(|snbt| {
            let stack = stack_from_121(&snbt);
            if stack.is_none() {
                log::warn!("1.21.1 mods: a hopper pulled {snbt} out of {pos:?}, which doesn't read");
            }
            stack
        }))
    }
}
