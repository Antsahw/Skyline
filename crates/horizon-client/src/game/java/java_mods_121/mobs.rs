//! The 1.21.1 mods' mobs (the 1.20.1 module's counterpart, docs/java-bridge-121.md M5): they live
//! in the runtime's mirror level and tick there through their own code; each tick the server half
//! asks where they are and how their renderers draw them, and the entries join the 1.20.1 mobs'
//! message ([`super::super::java_mods_120::mobs`]), which the window already draws.

use super::{Level121, RUNTIME, tick_failed_once};
use crate::game::Game;
use std::sync::Mutex;

/// How often (in ticks) the mobs are looked at while there are none.
const IDLE_EVERY: u64 = 20;

/// The mods' entity types, from when their runtime started.
static TYPES: Mutex<Vec<String>> = Mutex::new(Vec::new());
/// How many mobs the runtime had at the last tick.
static LAST_COUNT: Mutex<usize> = Mutex::new(0);
/// What was last sent, for a tick that is skipped.
static LAST_ENTRIES: Mutex<Vec<String>> = Mutex::new(Vec::new());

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
    pub(in crate::game) fn tick_java121_mob_entries(&mut self) -> (Vec<String>, bool) {
        let mut last = LAST_ENTRIES.lock().unwrap_or_else(|e| e.into_inner());
        let idle = *LAST_COUNT.lock().unwrap_or_else(|e| e.into_inner()) == 0;
        if idle && !self.ticks.is_multiple_of(IDLE_EVERY) {
            return (last.clone(), !last.is_empty());
        }
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return (last.clone(), !last.is_empty());
            };
            let Some(runtime) = guard.as_mut() else {
                return (Vec::new(), false);
            };
            let world = Level121(super::super::java_mods_120::Level(self));
            runtime
                .tick_entities_in_world(&world, &dimension)
                .and_then(|(entities, out)| {
                    let looks = if entities.is_empty() {
                        String::from("{}")
                    } else {
                        runtime.render_entities_in_world(&world, &dimension)?
                    };
                    Ok((entities, out, looks))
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
        if entities.is_empty() && was == 0 {
            last.clear();
            return (Vec::new(), false);
        }
        let looks: std::collections::HashMap<String, Box<serde_json::value::RawValue>> =
            serde_json::from_str(&looks).unwrap_or_default();
        *last = entities
            .iter()
            .map(|e| {
                let head = serde_json::json!({
                    "id": e.id, "kind": e.kind, "p": e.pos, "r": e.rot, "s": e.size, "h": e.health,
                })
                .to_string();
                let meshes = looks.get(&e.id.to_string()).map_or("null", |m| m.get());
                format!("{},\"m\":{meshes}}}", &head[..head.len() - 1])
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
}
