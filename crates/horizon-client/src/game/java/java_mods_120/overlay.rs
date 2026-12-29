//! What 1.20.1 and 1.21.1 mods draw beside Horizon's own inventory (a recipe viewer's list and its
//! search): the player's game says the inventory opened, where the mouse is and what was pressed
//! outside it (game/java_screen.rs, as for the 26.3 bridge), the runtime draws it as a frame of a
//! screen (platform121's Overlay121), and it goes back on [`OVERLAY_CHANNEL`]. The first runtime
//! whose mods draw anything there has it. With 26.3 mods too, it is theirs.

use super::super::java_screen::OVERLAY_CHANNEL;
use super::Level;
use super::screens::{
    Open, failed_once, first_size, for_runtime, inventory_json, open, with_craft,
};
use horizon_jvm_remote::boot120::Loader;
use horizon_protocol::packets::play::Clientbound as C;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

/// The runtime whose mods draw there.
#[derive(Clone, Copy, PartialEq)]
enum From {
    #[cfg(feature = "java-mods-121")]
    V121,
    V120(Loader),
}

struct Beside {
    screen: Open,
    /// The inventory's window: left, top, width, height.
    panel: [i32; 4],
    from: Option<From>,
}

/// The inventories open now with this beside them, by the player's connection.
static BESIDE: Mutex<Option<HashMap<u32, Beside>>> = Mutex::new(None);
/// The games told that there may be something to show.
static TOLD: Mutex<Option<HashSet<u32>>> = Mutex::new(None);

fn beside<R>(f: impl FnOnce(&mut HashMap<u32, Beside>) -> R) -> R {
    f(BESIDE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashMap::new))
}

/// A player's connection went.
pub(super) fn forget(conn: u32) {
    beside(|all| all.remove(&conn));
    if let Some(told) = TOLD.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
        told.remove(&conn);
    }
}

/// The runtimes there are, in the order they are asked.
fn runtimes() -> Vec<From> {
    let mut all = Vec::new();
    #[cfg(feature = "java-mods-121")]
    if super::super::java_mods_121::lock_runtime_for(std::time::Duration::ZERO)
        .is_some_and(|g| g.is_some())
    {
        all.push(From::V121);
    }
    all.extend(super::loaders().into_iter().map(From::V120));
    all
}

/// Whether the 26.3 bridge runs mods here: what lies beside the inventory is theirs then.
fn newer_mods_run() -> bool {
    #[cfg(feature = "java-mods")]
    {
        horizon_jvm::events::enabled()
    }
    #[cfg(not(feature = "java-mods"))]
    {
        false
    }
}

impl super::super::Game<'_> {
    fn send_overlay(&mut self, conn: u32, ops: &str) {
        self.hub_host().hub.send_to(
            conn,
            &C::CustomPayload(horizon_protocol::packets::configuration::CustomPayload {
                channel: OVERLAY_CHANNEL.into(),
                data: ops.as_bytes().to_vec(),
            }),
        );
    }

    /// Input from a player's game for what lies beside its inventory. False when it isn't these
    /// mods' (none run, or the 26.3 bridge has mods).
    pub(super) fn java12x_overlay_input(&mut self, conn: u32, input: &Value) -> bool {
        if newer_mods_run() {
            return false;
        }
        let kind = input
            .get("kind")
            .and_then(Value::as_str)
            .unwrap_or_default();
        if kind == "open" {
            let Some(uuid) = self
                .hub_host()
                .hub
                .guests
                .iter()
                .find(|g| g.conn == conn)
                .map(|g| super::uuid_string(g.uuid))
            else {
                return true;
            };
            let num = |key: &str| input.get(key).and_then(Value::as_i64).unwrap_or(0) as i32;
            let size = (num("width"), num("height"));
            let screen = Open {
                uuid,
                size: if size.0 > 0 && size.1 > 0 {
                    size
                } else {
                    first_size(conn)
                },
                mouse: (-1, -1),
                held: None,
                sent: None,
                loader: super::current(),
                is121: false,
            };
            let panel = [
                (screen.size.0 - 176) / 2,
                (screen.size.1 - 166) / 2,
                176,
                166,
            ];
            beside(|all| {
                all.insert(
                    conn,
                    Beside {
                        screen,
                        panel,
                        from: None,
                    },
                )
            });
            return true;
        }
        if kind == "panel" {
            let panel = input
                .get("panel")
                .and_then(|v| serde_json::from_value::<[i32; 4]>(v.clone()).ok());
            beside(|all| {
                if let (Some(b), Some(panel)) = (all.get_mut(&conn), panel) {
                    b.panel = panel;
                }
            });
            return true;
        }
        let Some((uuid, from, call)) = beside(|all| {
            let b = all.get_mut(&conn)?;
            let mut call = for_runtime(input, &mut b.screen);
            if let Some(call) = call.as_mut() {
                // The slot of Horizon's the mouse is over; a press Horizon took itself.
                for key in ["slot", "horizon"] {
                    if let Some(v) = input.get(key) {
                        call[key] = v.clone();
                    }
                }
            }
            Some((b.screen.uuid.clone(), b.from, call))
        }) else {
            return true;
        };
        if kind == "close" {
            beside(|all| all.remove(&conn));
        }
        // (The size and the mouse go with the next frame. Nobody drew yet: nobody to tell.)
        if let (Some(from), Some(call)) = (
            from,
            call.or_else(|| (kind == "close").then(|| json!({"kind": "close"}))),
        ) {
            self.java12x_overlay_call(conn, &uuid, from, &call.to_string());
        }
        true
    }

    fn java12x_overlay_call(&mut self, conn: u32, uuid: &str, from: From, call: &str) {
        let call = &with_craft(call, &self.java12x_craft_grid(conn));
        let mut craft = Vec::new();
        self.as_guest(conn, |g| {
            let inventory = inventory_json(&g.inventory);
            let dimension = g.dim.id().to_owned();
            match from {
                #[cfg(feature = "java-mods-121")]
                From::V121 => {
                    let done = {
                        let mut guard = super::super::java_mods_121::lock_runtime_for(
                            std::time::Duration::from_secs(2),
                        )?;
                        guard.as_mut()?.overlay_input(
                            &super::super::java_mods_121::Level121(Level(g)),
                            uuid,
                            &inventory,
                            call,
                        )
                    };
                    match done {
                        Ok(done) => {
                            g.apply_java121(&dimension, &done.outcome);
                            craft = g.java121_slots_after(&done.slots);
                        }
                        Err(e) => failed_once("taking input beside the inventory", &e),
                    }
                }
                From::V120(loader) => {
                    let _route = super::route(loader);
                    let done = {
                        let mut guard = super::wait_for_runtime()?;
                        guard
                            .as_mut()?
                            .overlay_input(&Level(g), uuid, &inventory, call)
                    };
                    match done {
                        Ok(done) => {
                            g.apply_java120(
                                &dimension,
                                &done.set,
                                &done.block_entities,
                                &done.spawned,
                            );
                            craft = g.java120_slots_after(&done.slots);
                        }
                        Err(e) => failed_once("taking input beside the inventory", &e),
                    }
                }
            }
            Some(())
        });
        if !craft.is_empty() {
            self.lan_set_craft_grid(conn, craft);
        }
    }

    /// A frame beside every inventory that is open, to its player's game, where it changed.
    pub(in crate::game) fn tick_java12x_overlays(&mut self) {
        if self.remote.is_some() || self.lan.is_none() || newer_mods_run() {
            return;
        }
        let runtimes = runtimes();
        if runtimes.is_empty() {
            return;
        }
        // Each game says when its inventory opens once it was told there may be something.
        let new: Vec<u32> = {
            let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
            let told = told.get_or_insert_with(HashSet::new);
            self.hub_host()
                .hub
                .guests
                .iter()
                .map(|g| g.conn)
                .filter(|c| told.insert(*c))
                .collect()
        };
        for conn in new {
            // (And that its window may be any: the creative inventory's too.)
            self.send_overlay(conn, r#"[{"op":"panel"}]"#);
        }
        for conn in beside(|all| all.keys().copied().collect::<Vec<_>>()) {
            // A screen of the mods' own is open in the inventory's place.
            if open(|screens| screens.contains_key(&conn)) {
                continue;
            }
            self.java12x_overlay_frame(conn, &runtimes);
        }
    }

    fn java12x_overlay_frame(&mut self, conn: u32, runtimes: &[From]) {
        let Some((uuid, size, mouse, panel, had)) = beside(|all| {
            all.get(&conn).map(|b| {
                (
                    b.screen.uuid.clone(),
                    b.screen.size,
                    b.screen.mouse,
                    b.panel,
                    b.from,
                )
            })
        }) else {
            return;
        };
        let asked = had.map_or_else(|| runtimes.to_vec(), |from| vec![from]);
        for from in asked {
            let drawn = self.as_guest(conn, |g| {
                let inventory = inventory_json(&g.inventory);
                let at = g
                    .player
                    .as_ref()
                    .map_or([0.0; 3], |p| [p.position.x, p.position.y, p.position.z]);
                match from {
                    #[cfg(feature = "java-mods-121")]
                    From::V121 => {
                        let mut guard = super::super::java_mods_121::lock_runtime_for(
                            std::time::Duration::from_millis(10),
                        )?;
                        Some(guard.as_mut()?.overlay_frame(
                            &super::super::java_mods_121::Level121(Level(g)),
                            &uuid,
                            &inventory,
                            at,
                            size,
                            mouse,
                            panel,
                        ))
                    }
                    From::V120(loader) => {
                        let _route = super::route(loader);
                        let mut guard = super::runtime().try_lock().ok()?;
                        Some(guard.as_mut()?.overlay_frame(
                            &Level(g),
                            &uuid,
                            &inventory,
                            at,
                            size.0,
                            size.1,
                            mouse.0,
                            mouse.1,
                            panel,
                        ))
                    }
                }
            });
            let frame = match drawn {
                // The player left.
                None => {
                    beside(|all| all.remove(&conn));
                    return;
                }
                // Busy: the next tick's comes.
                Some(None) => continue,
                Some(Some(Ok(frame))) => frame.unwrap_or_else(|| "[]".to_owned()),
                Some(Some(Err(e))) => {
                    failed_once("drawing beside the inventory", &e);
                    continue;
                }
            };
            if frame == "[]" && had.is_none() {
                continue;
            }
            let changed = beside(|all| {
                let Some(b) = all.get_mut(&conn) else {
                    return false;
                };
                b.from = Some(from);
                if b.screen.sent.as_deref() == Some(frame.as_str()) {
                    return false;
                }
                b.screen.sent = Some(frame.clone());
                true
            });
            if changed {
                self.send_overlay(conn, &frame);
            }
            return;
        }
    }
}
