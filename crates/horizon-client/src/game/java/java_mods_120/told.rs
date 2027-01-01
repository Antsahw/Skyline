//! What Horizon runs itself, told to the 1.20.1 mods as their loader's events (`Event120`, `ForgeEvents120`,
//! `FabricEvents120`), and Forge's global loot modifiers on Horizon's loot. Where Horizon tells the 1.21.1 mods
//! (`java_mods_121::events`) it tells these too, each loader what its mods listen to.
//!
//! What has a way of its own isn't here: a hit's start and a mob's death (`items.rs`), a creature clicked, a block broken,
//! a player leaving or going to another dimension.
#![cfg(feature = "java-mods-121")]

use super::super::java_mods_121::events::{Answer, canceled, parse};
use super::{Level, Loader, loaders, route, runtime_within, stack_from_120};
use crate::game::Game;
use horizon_client::items::ItemStack;
use horizon_jvm_remote::boot120::Runtime120;
use horizon_jvm_remote::mirror120::{InputDone, World120};
use std::collections::HashSet;
use std::sync::{Mutex, RwLock};
use std::time::Duration;

const EVENTS: &[&str] = &[
    "incomingDamage", "damagePre", "attackEntity", "rightClickBlock", "rightClickItem", "blockPlaced", "cropGrowPre",
    "cropGrowPost", "bonemeal", "anvilUpdate", "explosionStart", "explosionDetonate", "xpChange", "xpDrop", "chat", "respawn", "wakeUp",
    "playerTick", "entityJoin", "finalizeSpawn", "breakSpeed", "harvestCheck", "itemToss", "heal", "fall", "jump", "trample",
    "entityTicks", "livingDrops", "crafted", "smelted", "picked", "animalTame",
];

/// How long an event waits for a runtime that is busy, before it goes untold.
const WAIT: Duration = Duration::from_millis(50);

/// Which events each loader's mods listen to, and how many loot modifiers they have, once their runtime said.
static LISTENED: [RwLock<Option<(HashSet<&'static str>, i32)>>; 2] = [RwLock::new(None), RwLock::new(None)];

/// What the mods did in events told with no game at hand, for the next tick of their level.
static PENDING: Mutex<Vec<(Loader, String, InputDone)>> = Mutex::new(Vec::new());

/// Asks a runtime that came up what its mods listen to.
pub(super) fn remember(loader: Loader, runtime: &mut Runtime120) {
    let names = runtime.listened_events(EVENTS).unwrap_or_else(|e| {
        log::warn!("1.20.1 mods ({loader:?}): which events they listen to: {e}");
        Vec::new()
    });
    let modifiers = runtime.loot_modifiers().unwrap_or_else(|e| {
        log::warn!("1.20.1 mods ({loader:?}): their loot modifiers were not counted: {e}");
        0
    });
    let set: HashSet<&'static str> = EVENTS.iter().copied().filter(|e| names.iter().any(|n| n == e)).collect();
    if !set.is_empty() || modifiers > 0 {
        let mut all: Vec<_> = set.iter().copied().collect();
        all.sort_unstable();
        log::info!("1.20.1 mods ({loader:?}) listen to: {}; {modifiers} loot modifier(s)", all.join(", "));
    }
    *LISTENED[loader.index()].write().unwrap_or_else(|e| e.into_inner()) = Some((set, modifiers));
}

fn hears(loader: Loader, name: &str) -> bool {
    let listened = LISTENED[loader.index()].read().unwrap_or_else(|e| e.into_inner());
    listened.as_ref().is_some_and(|(names, _)| names.contains(name))
}

/// Whether some 1.20.1 or 1.7.10 mod listens to event `name`.
pub(in crate::game) fn listens(name: &str) -> bool {
    let heard = loaders().into_iter().any(|l| hears(l, name));
    #[cfg(feature = "java-mods-1710")]
    let heard = heard || super::super::java_mods_1710::told::listens(name);
    heard
}

/// What Horizon says of an event, its stacks written as 1.20.1 writes them (they come as 1.21.1 does).
fn down(mut json: serde_json::Value) -> serde_json::Value {
    fn stack(value: &mut serde_json::Value) {
        if let Some(text) = value.as_str().filter(|t| t.starts_with('{'))
            && let Some(read) = super::super::java_mods_121::stack_from_121(text)
        {
            *value = super::breaking::stack_to_120(&read).into();
        }
    }
    for key in ["stack", "left", "right"] {
        if let Some(one) = json.get_mut(key) {
            stack(one);
        }
    }
    for list in ["items", "grid"] {
        if let Some(all) = json.get_mut(list).and_then(serde_json::Value::as_array_mut) {
            all.iter_mut().for_each(stack);
        }
    }
    json
}

/// A stack as either version's mods write one (1.20.1 counts with `Count`).
pub(in crate::game) fn stack_from_either(text: &str) -> Option<ItemStack> {
    if text.contains("Count:") { stack_from_120(text) } else { super::super::java_mods_121::stack_from_121(text) }
}

/// Event `name` told to each loader whose mods listen and who isn't in `skip`, one after the other, each with what the one
/// before changed. `told` has what their code did.
fn tell(
    world: &dyn World120,
    dimension: &str,
    name: &str,
    json: &serde_json::Value,
    skip: &[Loader],
    mut told: impl FnMut(Loader, InputDone),
) -> Option<Answer> {
    let mut all: Option<Answer> = None;
    let mut json = json.clone();
    for loader in loaders() {
        if !hears(loader, name) || skip.contains(&loader) {
            continue;
        }
        let _route = route(loader);
        let answer = {
            let Some(mut guard) = runtime_within(WAIT) else { continue };
            let Some(runtime) = guard.as_mut() else { continue };
            runtime.event(world, dimension, name, &down(json.clone()).to_string())
        };
        match answer {
            Ok((out, done)) => {
                told(loader, done);
                let out = parse(&out);
                follow(&mut json, &out);
                join(all.get_or_insert_with(Answer::new), out);
            }
            Err(e) => log::warn!("1.20.1 mods ({loader:?}): the {name} event: {e}"),
        }
    }
    // Then the 1.7.10 mods.
    #[cfg(feature = "java-mods-1710")]
    {
        if let Some(items) = all.as_ref().and_then(|a| a.get("items")) {
            json["items"] = items.clone();
        }
        if let Some(out) = super::super::java_mods_1710::told::tell(name, &json) {
            join(all.get_or_insert_with(Answer::new), out);
        }
    }
    all
}

/// The next to hear of an event hears it as the one before left it.
pub(in crate::game) fn follow(json: &mut serde_json::Value, answer: &Answer) {
    for key in ["amount", "distance", "multiplier", "success", "text", "blocks"] {
        if let Some(now) = answer.get(key)
            && json.get(key).is_some()
        {
            json[key] = now.clone();
        }
    }
}

/// `more`, a later answer to the same event, over `all`: one that cancels it is enough.
pub(in crate::game) fn join(all: &mut Answer, more: Answer) {
    let stopped = canceled(all);
    for (key, value) in more {
        // ("default" takes back nothing another said.)
        if value != "default" || !all.contains_key(&key) {
            all.insert(key, value);
        }
    }
    if stopped {
        all.insert("cancel".into(), true.into());
    }
}

/// Event `name` told with no game at hand: the mods read no blocks, and what they did lands at the next tick.
pub(in crate::game) fn detached(world: &dyn World120, dimension: &str, name: &str, json: &serde_json::Value) -> Option<Answer> {
    tell(world, dimension, name, json, &[], |loader, done| {
        if !(done.set.is_empty() && done.block_entities.is_empty() && done.spawned.is_empty()) {
            PENDING.lock().unwrap_or_else(|e| e.into_inner()).push((loader, dimension.to_owned(), done));
        }
    })
}

impl Game<'_> {
    /// Event `name` told to the 1.20.1 mods but those of `skip`; what their code did lands here.
    pub(in crate::game) fn java120_event(&mut self, dimension: &str, name: &str, json: &serde_json::Value, skip: &[Loader]) -> Option<Answer> {
        if self.remote.is_some() || !listens(name) {
            return None;
        }
        let mut did = Vec::new();
        let answer = tell(&Level(self), dimension, name, json, skip, |loader, done| did.push((loader, done)));
        for (loader, done) in did {
            let _route = route(loader);
            self.apply_java120(dimension, &done.set, &done.block_entities, &done.spawned);
        }
        answer
    }

    /// What events told with no game at hand did in this level. Each tick.
    pub(in crate::game) fn java120_told_tick(&mut self) {
        let here: Vec<_> = {
            let mut pending = PENDING.lock().unwrap_or_else(|e| e.into_inner());
            if pending.is_empty() {
                return;
            }
            let (here, elsewhere): (Vec<_>, Vec<_>) = pending.drain(..).partition(|(_, d, _)| d == self.dim.id());
            *pending = elsewhere;
            here
        };
        for (loader, dimension, done) in here {
            let _route = route(loader);
            self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned);
        }
    }

    /// `drops`, Horizon's roll of loot table `table`, after the 1.20.1 mods' global loot modifiers (`java121_modify_loot`).
    #[allow(clippy::too_many_arguments)]
    pub(in crate::game) fn java120_modify_loot(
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
        if table.is_empty() || self.remote.is_some() {
            return;
        }
        for loader in loaders() {
            let has = LISTENED[loader.index()].read().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|(_, n)| *n > 0);
            if !has {
                continue;
            }
            let _route = route(loader);
            let items: Vec<String> = drops.iter().map(super::breaking::stack_to_120).collect();
            let state = block.map(|(pos, s)| (super::state_name(self.pack.assets.registry, s), pos));
            let tool = tool.map(super::breaking::stack_to_120);
            let player = player.map(super::uuid_string);
            let dimension = self.dim.id().to_owned();
            let answer = {
                let Some(mut guard) = super::wait_for_runtime() else {
                    log::warn!("1.20.1 mods ({loader:?}): their runtime was busy; {table}'s loot wasn't modified");
                    continue;
                };
                let Some(runtime) = guard.as_mut() else { continue };
                runtime.modify_loot(
                    &Level(self),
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
                Ok((out, done)) => {
                    self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned);
                    *drops = changed(&items, &out, std::mem::take(drops));
                }
                Err(e) => log::warn!("1.20.1 mods ({loader:?}): the loot modifiers on {table} failed: {e}"),
            }
        }
    }
}

/// The stacks the mods left: those as they were given stay Horizon's own, with what 1.20.1 has no words for.
pub(in crate::game) fn changed(given: &[String], left: &[String], had: Vec<ItemStack>) -> Vec<ItemStack> {
    let read = |snbt: &String| horizon_core::nbt::parse_snbt(snbt).ok().map(|(tag, _)| tag);
    let mut had: Vec<_> = given.iter().map(read).zip(had).map(Some).collect();
    left.iter()
        .filter(|s| !s.is_empty())
        .filter_map(|snbt| {
            let tag = read(snbt);
            let same = had.iter_mut().find(|h| h.as_ref().is_some_and(|(given, _)| given.is_some() && *given == tag));
            match same.and_then(Option::take) {
                Some((_, stack)) => Some(stack),
                None => stack_from_120(snbt),
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_later_version_hears_what_an_earlier_one_made_of_it_and_one_refusal_is_enough() {
        let mut json = serde_json::json!({"amount": 4.0, "entity": "minecraft:cow"});
        let first = parse(r#"{"cancel":true,"amount":2.5,"useBlock":"deny"}"#);
        follow(&mut json, &first);
        assert_eq!(json["amount"], 2.5);
        let mut all = first;
        join(&mut all, parse(r#"{"cancel":false,"amount":1.0,"useBlock":"default"}"#));
        assert!(canceled(&all));
        assert_eq!(all["amount"], 1.0);
        assert_eq!(all["useBlock"], "deny");
    }

    #[test]
    fn drops_the_mods_leave_alone_stay_as_they_were() {
        let mut named = ItemStack::new("minecraft:stick", 2);
        named.damage = 3;
        let given = vec![r#"{id:"minecraft:stick",Count:2b,tag:{Damage:3}}"#.to_owned()];
        // Written anew in another order, and a straw added.
        let left = vec![
            r#"{Count:2b,id:"minecraft:stick",tag:{Damage:3}}"#.to_owned(),
            r#"{id:"minecraft:wheat",Count:1b}"#.to_owned(),
        ];
        let out = changed(&given, &left, vec![named.clone()]);
        assert_eq!(out.len(), 2);
        assert_eq!((out[0].count, out[0].damage), (2, 3));
        assert_eq!(&*out[1].item, "minecraft:wheat");
    }
}
