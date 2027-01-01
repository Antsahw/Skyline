//! The 1.21.1 mods' global loot modifiers (NeoForge's `IGlobalLootModifier`s: Farmer's
//! Delight's straw from grass cut with a knife, its foods in a dungeon chest) on Horizon's loot:
//! a roll Horizon made (a block broken, a mob's death, a container filled) passes through them
//! in the runtime, as `LootTable.getRandomItems` hands its roll to NeoForge's `modifyLoot`.
//! Asked only while the runtime has modifiers.

use super::{BUSY_WAIT, Level121, lock_runtime_for, stack_from_121};
use horizon_client::items::ItemStack;
use std::sync::Mutex;

/// How many global loot modifiers the running runtime has; None until asked.
static MODIFIERS: Mutex<Option<i32>> = Mutex::new(None);

/// The runtime changed (started, stopped): its modifiers are asked for again.
pub(in crate::game) fn forget() {
    *MODIFIERS.lock().unwrap_or_else(|e| e.into_inner()) = None;
}

impl super::super::Game<'_> {
    /// Whether the 1.21.1 runtime has global loot modifiers (asked once, when it is up).
    fn java121_has_loot_modifiers(&self) -> bool {
        if self.remote.is_some() {
            return false;
        }
        if let Some(n) = *MODIFIERS.lock().unwrap_or_else(|e| e.into_inner()) {
            return n > 0;
        }
        let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
            return false;
        };
        let Some(runtime) = guard.as_mut() else {
            return false;
        };
        let n = runtime.loot_modifiers().unwrap_or_else(|e| {
            log::warn!("1.21.1 mods: their loot modifiers were not counted: {e}");
            0
        });
        if n > 0 {
            log::info!("1.21.1 mods: {n} global loot modifier(s) of theirs on Horizon's loot");
        }
        *MODIFIERS.lock().unwrap_or_else(|e| e.into_inner()) = Some(n);
        n > 0
    }

    /// `drops`, Horizon's roll of loot table `table`, after the 1.21.1 mods' global loot
    /// modifiers. `block`: the block broken (its position and state); `entity`: the mob that died
    /// (its type); `player`: who broke or killed; `tool`: what they held.
    #[allow(clippy::too_many_arguments)]
    pub(in crate::game) fn java121_modify_loot(
        &mut self,
        table: &str,
        origin: [f64; 3],
        block: Option<([i32; 3], horizon_world::registry::BlockStateId)>,
        entity: Option<&str>,
        player: Option<u128>,
        tool: Option<&ItemStack>,
        explosion: Option<f32>,
        drops: &mut Vec<ItemStack>,
    ) {
        self.java120_modify_loot(table, origin, block, entity, player, tool, explosion, drops);
        if table.is_empty() || !self.java121_has_loot_modifiers() {
            return;
        }
        let snbt = super::super::java_mods_120::screens::stack_snbt;
        let items: Vec<String> = drops.iter().map(snbt).collect();
        let state = block.map(|(pos, s)| {
            (
                super::super::java_mods_120::state_name(self.pack.assets.registry, s),
                pos,
            )
        });
        let tool = tool.map(snbt);
        let player = player.map(super::super::java_mods_120::uuid_string);
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                log::warn!("1.21.1 mods: their runtime was busy; {table}'s loot wasn't modified");
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.modify_loot_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                table,
                origin,
                state.as_ref().map(|(s, p)| (s.as_str(), *p)),
                entity,
                player.as_deref(),
                tool.as_deref(),
                explosion,
                items.clone(),
            )
        };
        match answer {
            Ok((out, outcome)) => {
                self.apply_java121(&dimension, &outcome);
                if out != items {
                    *drops = out.iter().filter(|s| !s.is_empty()).filter_map(|s| stack_from_121(s)).collect();
                }
            }
            Err(e) => log::warn!("1.21.1 mods: the loot modifiers on {table} failed: {e}"),
        }
    }
}
