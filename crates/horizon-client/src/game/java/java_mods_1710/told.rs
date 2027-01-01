//! What Horizon runs itself, told to the 1.7.10 mods as Forge's events (`Events1710`): after the 1.20.1 and 1.21.1 mods,
//! with what those made of it (`java_mods_120::told::tell`). What their own world does posts its own.
#![cfg(feature = "java-mods-121")]

use super::super::java_mods_120::breaking::stack_to_120;
use super::super::java_mods_121::events::{Answer, canceled, parse};
use super::{LINK, RUNTIME, forge1710, horizon_stack, item_data, runtime_item, runtime_vanilla_name};
use crate::game::Game;
use horizon_client::items::ItemStack;
use horizon_jvm_remote::wire::Value::Str;
use horizon_world::registry::BlockStateId;
use serde_json::{Value, json};
use std::cell::Cell;
use std::collections::HashSet;
use std::sync::RwLock;
use std::time::{Duration, Instant};

const EVENTS: &[&str] = &[
    "incomingDamage", "attackEntity", "rightClickBlock", "rightClickItem", "blockPlaced", "blockBroken", "bonemeal", "anvilUpdate",
    "explosionDetonate", "chat", "respawn", "breakSpeed", "harvestCheck", "itemToss", "heal", "fall", "jump", "livingDrops",
    "crafted", "smelted", "picked",
];

/// How long an event waits for a runtime that is busy, before it goes untold.
const WAIT: Duration = Duration::from_millis(50);

/// Which events their mods listen to, once the runtime (this process) said.
static LISTENED: RwLock<Option<(u32, HashSet<&'static str>)>> = RwLock::new(None);

thread_local! {
    /// This thread runs the turn, which holds the runtime: what happens in it is their world's doing.
    static TURN: Cell<bool> = const { Cell::new(false) };
}

/// The turn of theirs goes on until this is dropped.
pub(super) struct Turn;

impl Turn {
    pub(super) fn begin() -> Self {
        TURN.set(true);
        Turn
    }
}

impl Drop for Turn {
    fn drop(&mut self) {
        TURN.set(false);
    }
}

/// Asks a runtime that came up what its mods listen to, once.
pub(super) fn remember(runtime: &mut forge1710::Runtime1710) {
    let process = runtime.child.id();
    if LISTENED.read().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|(p, _)| *p == process) {
        return;
    }
    let said = runtime.call_with("listened", &[Str(EVENTS.join(","))]).unwrap_or_default();
    let names: HashSet<&'static str> = EVENTS.iter().copied().filter(|e| said.split(',').any(|n| n == *e)).collect();
    let mut all: Vec<_> = names.iter().copied().collect();
    all.sort_unstable();
    super::note(&format!("they listen to: {}", all.join(", ")));
    *LISTENED.write().unwrap_or_else(|e| e.into_inner()) = Some((process, names));
}

/// Whether some 1.7.10 mod listens to event `name`.
pub(in crate::game) fn listens(name: &str) -> bool {
    LISTENED.read().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|(_, names)| names.contains(name))
}

/// A stack for `Events1710`: `name,meta,count,data`; empty for one 1.7.10 has not.
fn stack_text(stack: &ItemStack) -> String {
    runtime_item(&stack.item).map_or_else(String::new, |(name, meta)| {
        let meta = if stack.damage > 0 { stack.damage as i32 } else { meta };
        format!("{name},{meta},{},{}", stack.count, item_data(stack))
    })
}

/// A block as 1.7.10 has it, `name|meta`, from its state's name as the newer mods are told it.
fn block_text(state: &str) -> String {
    let name = state.split('[').next().unwrap_or(state);
    let plain = name.strip_prefix("minecraft:").unwrap_or(name);
    let old = match plain {
        "grass_block" => "grass",
        "short_grass" | "fern" => "tallgrass",
        "bricks" => "brick_block",
        "stone_bricks" => "stonebrick",
        "spawner" => "mob_spawner",
        p if p.ends_with("_log") => "log",
        p if p.ends_with("_planks") => "planks",
        p if p.ends_with("_leaves") => "leaves",
        p if p.ends_with("_wool") => "wool",
        p if p.ends_with("_sapling") => "sapling",
        p => p,
    };
    format!("minecraft:{old}|0")
}

/// What Horizon says of an event, in 1.7.10's words.
fn old(mut json: Value) -> Value {
    let stack = |value: &mut Value| {
        if let Some(text) = value.as_str().filter(|t| !t.is_empty()) {
            *value = super::super::java_mods_120::told::stack_from_either(text).map_or_else(String::new, |s| stack_text(&s)).into();
        }
    };
    for key in ["stack", "left", "right"] {
        if let Some(one) = json.get_mut(key) {
            stack(one);
        }
    }
    for list in ["items", "grid"] {
        if let Some(all) = json.get_mut(list).and_then(Value::as_array_mut) {
            all.iter_mut().for_each(stack);
        }
    }
    for key in ["entity", "target"] {
        if let Some(name) = json[key].as_str().and_then(runtime_vanilla_name) {
            json[format!("{key}1710")] = name.into();
        }
    }
    // (Each variant of theirs is a block of its own here.)
    let theirs = |state: &str| {
        let link = LINK.lock().unwrap_or_else(|e| e.into_inner());
        link.as_ref()?.by_name.get(state.split('[').next()?).map(|(n, m)| format!("{n}|{m}"))
    };
    for key in ["state", "replaced", "against"] {
        if let Some(state) = json[key].as_str().map(str::to_owned) {
            json[format!("{key}1710")] = theirs(&state).unwrap_or_else(|| block_text(&state)).into();
        }
    }
    json
}

/// Event `name` told to the 1.7.10 mods: what they answered.
pub(in crate::game) fn tell(name: &str, json: &Value) -> Option<Answer> {
    if TURN.get() || !listens(name) {
        return None;
    }
    let told = old(json.clone()).to_string();
    let from = Instant::now();
    let said = loop {
        if let Ok(mut guard) = RUNTIME.try_lock() {
            break guard.as_mut()?.call_with("event", &[Str(name.to_owned()), Str(told)]);
        }
        if from.elapsed() > WAIT {
            return None;
        }
        std::thread::sleep(Duration::from_millis(1));
    };
    let mut answer = said.map(|out| parse(&out)).map_err(|e| log::warn!("1.7.10 mods: the {name} event: {e}")).ok()?;
    let read = |one: &str| {
        let parts: Vec<&str> = one.splitn(4, ',').collect();
        let [name, meta, count, data] = parts[..] else { return None };
        horizon_stack(name, meta.parse().ok()?, count.parse().ok()?, data).map(|s| stack_to_120(&s))
    };
    // What an anvil gives, as the newer ones write it.
    if let Some(made) = answer.remove("output")
        && let Some(made) = made.as_str().and_then(read)
    {
        answer.insert("output".into(), made.into());
    }
    // A mob's drops: Horizon's stay as they are, with what the mods added (none, where one took them away).
    if name == "livingDrops" {
        let mut left: Vec<Value> = Vec::new();
        if answer.remove("cancel").is_none() {
            left.extend(json["items"].as_array().into_iter().flatten().cloned());
        }
        left.extend(answer.remove("more").iter().filter_map(Value::as_array).flatten().filter_map(Value::as_str).filter_map(|one| read(one).map(Value::from)));
        answer.insert("items".into(), left.into());
    }
    Some(answer)
}

impl Game<'_> {
    /// The acting player is about to break the block at `pos`: true when a 1.7.10 mod refuses it (a banner's land).
    pub(in crate::game) fn java1710_refuses_break(&mut self, pos: [i32; 3], state: BlockStateId) -> bool {
        if self.remote.is_some() || self.java1710_dimension() == i32::MIN || !listens("blockBroken") {
            return false;
        }
        let mut json = json!({"pos": pos, "state": super::super::java_mods_120::state_name(self.pack.assets.registry, state)});
        if let Some(held) = self.held().cloned() {
            json["stack"] = stack_to_120(&held).into();
        }
        self.java121_actor_json(&mut json);
        tell("blockBroken", &json).is_some_and(|a| canceled(&a))
    }
}
