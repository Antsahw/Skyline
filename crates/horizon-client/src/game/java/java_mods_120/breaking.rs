//! A player breaking a block, as the 1.20.1 mods hear it (phase 5): a 1.20.1 mod's block is
//! broken by 1.20.1's own `ServerPlayerGameMode.destroyBlock` in the runtime, so its own code
//! runs (contents dropped, its own loot table with the real tool, the tool's wear, Fabric's
//! `PlayerBlockBreakEvents` fired by Fabric itself); any other block is broken by Horizon, with
//! Fabric's `PlayerBlockBreakEvents.BEFORE` (which may stop it) and `AFTER` around it, so a
//! 1.20.1 mod listening for breaks hears vanilla blocks too.

use super::{Level, NAMESPACES, runtime, stack_from_120, state_name, tracing, wait_for_runtime};
use horizon_client::items::ItemStack;
use horizon_jvm_remote::mirror120::{BreakBlock, BreakHow, Broke};
use horizon_world::registry::BlockStateId;

/// What Horizon does with a break once the 1.20.1 mods have heard of it.
pub(in crate::game) enum Break120 {
    /// A mod stopped it: the block stays (the client puts it back on the acknowledgement).
    Stopped,
    /// 1.20.1's code broke it (a 1.20.1 mod's block): its removal, drops and the tool's wear
    /// have landed; nothing more to do.
    Done,
    /// Horizon breaks it; `after`: then `java120_after_break`.
    Horizon { after: bool },
}

/// A held stack as 1.20.1 item NBT: its id, count, damage, enchantments and name, and a mod's
/// own NBT (`custom_data` back at the tag's root), its block entity data and repair cost. (26.3's
/// other components have no way down yet.)
pub(in crate::game) fn stack_to_120(stack: &ItemStack) -> String {
    let mut tag: Vec<String> = Vec::new();
    if stack.damage > 0 {
        tag.push(format!("Damage:{}", stack.damage));
    }
    let list = |entries: &[(std::sync::Arc<str>, u32)]| {
        entries
            .iter()
            .map(|(id, level)| format!("{{id:{},lvl:{level}s}}", quoted(id)))
            .collect::<Vec<_>>()
            .join(",")
    };
    if !stack.enchantments().is_empty() {
        tag.push(format!("Enchantments:[{}]", list(stack.enchantments())));
    }
    if !stack.stored_enchantments().is_empty() {
        tag.push(format!(
            "StoredEnchantments:[{}]",
            list(stack.stored_enchantments())
        ));
    }
    if let Some(name) = stack.custom_name() {
        let json = serde_json::json!({ "text": name }).to_string();
        tag.push(format!("display:{{Name:{}}}", quoted(&json)));
    }
    if let Some(data) = stack.data() {
        use horizon_core::nbt::{Compound, Tag};
        let mut rest = Compound::new();
        // A mod's own NBT: 1.20.5's componentization moved the tag's unknown keys into
        // `custom_data`, so they go back to the tag's root (a filled tank's fluid, a tool's mode).
        if let Some(Tag::Compound(custom)) = data.other("minecraft:custom_data") {
            for (k, v) in custom {
                let key = k.to_string_lossy();
                if !matches!(
                    &*key,
                    "Damage" | "Enchantments" | "StoredEnchantments" | "display"
                ) {
                    // Stacks in it (a crossbow's arrow) are as 26.3 writes them by now.
                    let mut v = v.clone();
                    super::stacks::down_120(&mut v);
                    rest.insert(k.clone(), v);
                }
            }
        }
        if let Some(entity) = data.other("minecraft:block_entity_data") {
            let mut entity = entity.clone();
            super::stacks::down_120(&mut entity);
            rest.insert("BlockEntityTag".into(), entity);
        }
        if let Some(cost) = data.other("minecraft:repair_cost") {
            rest.insert("RepairCost".into(), cost.clone());
        }
        if !rest.is_empty() {
            let text = horizon_world::snbt_text::to_snbt(&Tag::Compound(rest));
            tag.push(text[1..text.len() - 1].to_owned());
        }
    }
    if let Some(seal) = super::stacks::seal_120(stack) {
        tag.push(format!(
            "horizon_was:{}",
            horizon_world::snbt_text::to_snbt(&seal)
        ));
    }
    let tag = if tag.is_empty() {
        String::new()
    } else {
        format!(",tag:{{{}}}", tag.join(","))
    };
    format!(
        "{{id:{},Count:{}b{tag}}}",
        quoted(super::old_name(&stack.item)),
        stack.count.min(127)
    )
}

/// An SNBT string, quoted and escaped.
fn quoted(s: &str) -> String {
    format!("\"{}\"", s.replace('\\', "\\\\").replace('"', "\\\""))
}

impl super::super::Game<'_> {
    /// Whether `state` is one of the 1.20.1 mods' blocks.
    fn java120_block(&self, state: BlockStateId) -> bool {
        let name = state_name(self.pack.assets.registry, state);
        let namespaces = NAMESPACES.lock().unwrap_or_else(|e| e.into_inner());
        name.split_once(':')
            .is_some_and(|(ns, _)| namespaces.as_ref().is_some_and(|n| n.contains(ns)))
    }

    fn java120_break_request(
        &self,
        pos: [i32; 3],
        state: BlockStateId,
        how: BreakHow,
    ) -> BreakBlock {
        BreakBlock {
            uuid: self.java120_actor(),
            name: self.acting_player_name().to_owned(),
            dimension: self.dim.id().to_owned(),
            pos,
            state: state_name(self.pack.assets.registry, state),
            held: self.held().map(stack_to_120).unwrap_or_default(),
            creative: self.mode == horizon_client::command::args::GameMode::Creative,
            stance: self.java120_stance(),
            how,
        }
    }

    /// The player acting now is about to break the block at `pos` (`ServerPlayerGameMode
    /// .destroyBlock`'s head, where the 26.3 bridge asks too).
    pub(in crate::game) fn java120_break(
        &mut self,
        pos: [i32; 3],
        state: BlockStateId,
    ) -> Break120 {
        if self.remote.is_some() {
            return Break120::Horizon { after: false };
        }
        let theirs = self.java120_block(state);
        if theirs {
            super::replaced::handled(pos);
        }
        let how = if theirs {
            BreakHow::Theirs
        } else {
            BreakHow::Before
        };
        let request = self.java120_break_request(pos, state, how);
        // A 1.21.1 runtime's block: the 1.20.1 runtimes don't have it (they read air there), so
        // they have no say in its break; its own runtime breaks it.
        #[cfg(feature = "java-mods-121")]
        if !theirs && super::super::java_mods_121::owns(&request.state) {
            return Break120::Horizon { after: false };
        }
        if !theirs {
            // Anyone else's (vanilla's, 26.3's): every runtime's mods hear it, and any of them
            // can stop it. A busy runtime is skipped, never worth a stall.
            let mut after = false;
            for loader in super::loaders() {
                let _route = super::route(loader);
                let broke = {
                    let Ok(mut guard) = runtime().try_lock() else {
                        continue;
                    };
                    let Some(runtime) = guard.as_mut() else {
                        continue;
                    };
                    runtime.break_block(&Level(self), &request)
                };
                trace120!(
                    "{pos:?}: breaking {} ({how:?}, {loader:?}): {broke:?}",
                    request.state
                );
                match broke {
                    Ok(broke) if !broke.goes => return Break120::Stopped,
                    Ok(_) => after = true,
                    // Broken as if no mod were listening.
                    Err(e) => log::warn!("1.20.1 mods: breaking {} failed: {e}", request.state),
                }
            }
            return Break120::Horizon { after };
        }
        // Their block, to the runtime whose mods it is: the player waits on it, and nobody else
        // can break it right, so a busy runtime is waited for.
        let _route = super::route_id(&request.state);
        let broke = {
            let Some(mut guard) = wait_for_runtime() else {
                return Break120::Horizon { after: false };
            };
            let Some(runtime) = guard.as_mut() else {
                return Break120::Horizon { after: false };
            };
            runtime.break_block(&Level(self), &request)
        };
        trace120!("{pos:?}: breaking {} ({how:?}): {broke:?}", request.state);
        let broke = match broke {
            Ok(broke) => broke,
            Err(e) => {
                log::warn!("1.20.1 mods: breaking {} failed: {e}", request.state);
                // Horizon can't break it right: left as it is.
                return Break120::Stopped;
            }
        };
        self.java120_land_break(&broke);
        if broke.goes {
            Break120::Done
        } else {
            Break120::Stopped
        }
    }

    /// What 1.20.1's break of their block did: the block gone, what dropped, the tool worn.
    fn java120_land_break(&mut self, broke: &Broke) {
        let dimension = self.dim.id().to_owned();
        self.apply_java120(
            &dimension,
            &broke.set,
            &broke.block_entities,
            &broke.spawned,
        );
        let before = self.held().map(stack_to_120).unwrap_or_default();
        if broke.held == before {
            return;
        }
        let after = if broke.held.is_empty() {
            None
        } else {
            match stack_from_120(&broke.held) {
                Some(stack) => Some(stack),
                // A tool that doesn't read back stays as it was, rather than vanish.
                None => return,
            }
        };
        *self.held_mut() = after;
    }

    /// The player acting now broke the block at `pos` (it was `state`): Fabric's
    /// `PlayerBlockBreakEvents.AFTER` for the 1.20.1 mods.
    pub(in crate::game) fn java120_after_break(&mut self, pos: [i32; 3], state: BlockStateId) {
        if self.remote.is_some() {
            return;
        }
        let request = self.java120_break_request(pos, state, BreakHow::After);
        // Their block's runtime; anyone else's, every runtime.
        let loaders = match super::owner(&request.state) {
            Some(loader) => vec![loader],
            None => super::loaders(),
        };
        for loader in loaders {
            let _route = super::route(loader);
            let broke = {
                let Ok(mut guard) = runtime().try_lock() else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.break_block(&Level(self), &request)
            };
            match broke {
                // What a listener did (a vein miner breaking the rest of the vein) lands too.
                Ok(broke) => {
                    let dimension = self.dim.id().to_owned();
                    self.apply_java120(
                        &dimension,
                        &broke.set,
                        &broke.block_entities,
                        &broke.spawned,
                    );
                }
                Err(e) => log::warn!("1.20.1 mods: after breaking {}: {e}", request.state),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_stack_in_a_stacks_own_data_goes_down_too() {
        let bow = r#"{id:"minecraft:crossbow",count:1,components:{"minecraft:custom_data":{ChargedProjectiles:[{id:"minecraft:arrow",count:1}]}}}"#;
        let bow = horizon_core::nbt::parse_snbt(bow).unwrap().0;
        let down = stack_to_120(&horizon_items::item_nbt::item_from_nbt(&bow).unwrap());
        assert!(
            down.contains("Count:1b,id:\"minecraft:arrow\"")
                || down.contains("id:\"minecraft:arrow\",Count:1b"),
            "{down}"
        );
    }

    #[test]
    fn a_tool_goes_down_with_its_enchantments_and_wear() {
        let mut pick = ItemStack::new("minecraft:diamond_pickaxe", 1);
        pick.damage = 12;
        pick.data_mut().enchantments = vec![("minecraft:silk_touch".into(), 1)];
        let snbt = stack_to_120(&pick);
        // 1.20.1's own shape (ItemStack.save): Count as a byte, the rest under tag.
        assert_eq!(
            snbt,
            r#"{id:"minecraft:diamond_pickaxe",Count:1b,tag:{Damage:12,Enchantments:[{id:"minecraft:silk_touch",lvl:1s}]}}"#
        );
        // And back up again, through 1.20.1 -> 26.3's fixes: the same tool.
        let back = stack_from_120(&snbt).expect("it reads back");
        assert_eq!(back.damage, 12);
        assert_eq!(back.enchantment_level("minecraft:silk_touch"), 1);
    }

    #[test]
    fn a_plain_stack_has_no_tag() {
        let carrots = ItemStack::new("minecraft:carrot", 5);
        assert_eq!(
            stack_to_120(&carrots),
            r#"{id:"minecraft:carrot",Count:5b}"#
        );
    }
}

impl super::super::Game<'_> {
    /// Horizon's explosion of `radius` takes the block at `pos`: a 1.20.1 mod's block is
    /// blown up by its own code (`Runtime120::explode_block`: a Wired Redstone cable drops its
    /// cables, a skillet itself), its drops landing as items; true when it was one. Any other
    /// block, or a runtime that isn't up, is Horizon's to blow up (false).
    pub(in crate::game) fn java120_exploded(
        &mut self,
        pos: [i32; 3],
        radius: f32,
        decay: bool,
    ) -> bool {
        if self.remote.is_some() {
            return false;
        }
        let registry = self.pack.assets.registry;
        let name = state_name(registry, self.world.block(pos[0], pos[1], pos[2]));
        if !super::is_mods_id(&name) {
            return false;
        }
        super::replaced::handled(pos);
        let dimension = self.dim.id().to_owned();
        let _route = super::route_id(&name);
        let blown = {
            let Some(mut guard) = wait_for_runtime() else {
                return false;
            };
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            runtime.explode_block(&Level(self), &dimension, pos, radius, decay)
        };
        match blown {
            Ok(blown) => {
                trace120!("{pos:?}: blown up by the mods' code: {blown:?}");
                self.apply_java120(
                    &dimension,
                    &blown.set,
                    &blown.block_entities,
                    &blown.spawned,
                );
                true
            }
            Err(e) => {
                log::warn!("1.20.1 mods: blowing up {name} failed: {e}");
                false
            }
        }
    }
}
