//! What Horizon runs itself, told to the 1.21.1 mods as their loader tells it: a mob's death
//! and drops (NeoForge's LivingDeathEvent and LivingDropsEvent, Fabric's death events), a
//! crafting grid's or a furnace's result taken (ItemCraftedEvent, ItemSmeltedEvent), a ground
//! item picked up (ItemEntityPickupEvent.Post), an animal tamed (AnimalTameEvent). The mods
//! run in their runtime; what they did lands here as every call's changes do.

use super::{BUSY_WAIT, Level121, lock_runtime_for, stack_from_121};
use horizon_client::items::ItemStack;

fn snbt(stack: &ItemStack) -> String {
    super::super::java_mods_120::screens::stack_snbt(stack)
}

impl super::super::Game<'_> {
    /// Whether a 1.21.1 runtime runs (on the server).
    fn java121_up(&self) -> bool {
        self.remote.is_none() && super::NAMESPACES.read().unwrap_or_else(|e| e.into_inner()).is_some()
    }

    /// A mob Horizon runs died (`kind` its type, `damage` its damage type, `killer` the player
    /// holding `weapon`): `drops` as the mods leave them.
    #[allow(clippy::too_many_arguments)]
    pub(in crate::game) fn java121_mob_died(
        &mut self,
        kind: &str,
        pos: [f64; 3],
        damage: &str,
        killer: Option<u128>,
        weapon: Option<&ItemStack>,
        drops: &mut Vec<ItemStack>,
    ) {
        if !self.java121_up() {
            return;
        }
        let items: Vec<String> = drops.iter().map(snbt).collect();
        let killer = killer.map(|k| (super::super::java_mods_120::uuid_string(k), self.acting_player_name().to_owned()));
        let weapon = weapon.map(snbt);
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.mob_died_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                pos,
                damage,
                killer.as_ref().map(|(u, n)| (u.as_str(), n.as_str())),
                weapon.as_deref(),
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
            Err(e) => log::warn!("1.21.1 mods: a {kind}'s death: {e}"),
        }
    }

    /// The acting player took `stack`: `kind` "crafted" (with the grid's cells), "smelted" or
    /// "picked" (at `pos`).
    pub(in crate::game) fn java121_player_took(
        &mut self,
        kind: &str,
        player: u128,
        stack: &ItemStack,
        pos: [f64; 3],
        grid: &[Option<ItemStack>],
    ) {
        if !self.java121_up() {
            return;
        }
        let uuid = super::super::java_mods_120::uuid_string(player);
        let name = self.acting_player_name().to_owned();
        let grid: Vec<String> = grid.iter().map(|c| c.as_ref().map(snbt).unwrap_or_default()).collect();
        let stack = snbt(stack);
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Ok(mut guard) = super::RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.player_took_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                (&uuid, &name),
                &stack,
                pos,
                grid,
            )
        };
        match answer {
            Ok(outcome) => self.apply_java121(&dimension, &outcome),
            Err(e) => log::warn!("1.21.1 mods: a player's {kind} take: {e}"),
        }
    }

    /// A player tames an animal Horizon runs: true when a mod cancelled it.
    pub(in crate::game) fn java121_animal_tamed(&mut self, kind: &str, pos: [f64; 3], player: u128) -> bool {
        if !self.java121_up() {
            return false;
        }
        let uuid = super::super::java_mods_120::uuid_string(player);
        let name = self.acting_player_name().to_owned();
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                return false;
            };
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            runtime.animal_tamed_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                pos,
                (&uuid, &name),
            )
        };
        match answer {
            Ok((cancelled, outcome)) => {
                self.apply_java121(&dimension, &outcome);
                cancelled
            }
            Err(e) => {
                log::warn!("1.21.1 mods: taming a {kind}: {e}");
                false
            }
        }
    }
}
