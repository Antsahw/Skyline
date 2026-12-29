//! The 1.20.1 mods' key bindings (phase 5): which keys they bind goes to each player's game
//! once ([`KEYS_120`]); the game then sends those keys while playing as the 26.3 bridge's are
//! (`{"kind": "bind", "key": scancode, "down": bool}` on the screen input channel), and each
//! press goes to the runtime, where the player's next client tick (in `server_tick`) clicks
//! the mod's mapping as 1.20.1's keyboard handler would.

use super::super::lan::LanHost;
use super::screens::glfw_key;
use super::{Level, uuid_string, wait_for_runtime};
use crate::game::java_screen::{KEY_MAPPINGS_OLD, KEYS_120};
use horizon_protocol::packets::configuration::CustomPayload;
use serde_json::Value;
use std::collections::BTreeSet;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};

/// The keys told (as the game's scancodes), once read; and the players' games told them.
struct Told {
    keys: Option<Vec<i32>>,
    /// The mods' bindings for the Controls ([`KEY_MAPPINGS_OLD`]).
    rows: Vec<Value>,
    conns: BTreeSet<u32>,
}
static TOLD: Mutex<Told> = Mutex::new(Told {
    keys: None,
    rows: Vec::new(),
    conns: BTreeSet::new(),
});

/// Whether each loader's mods hear clicks, buttons and the wheel themselves.
static HEARS: [AtomicBool; 2] = [const { AtomicBool::new(false) }; 2];

/// Whether any 1.20.1 mods do.
pub(in crate::game) fn hear_input() -> bool {
    HEARS.iter().any(|h| h.load(Relaxed))
}

/// The game's scancode for GLFW's key code, the one [`glfw_key`] turns into that code.
fn scancode(glfw: i32) -> Option<i32> {
    (0..128).find(|&sdl| glfw_key(i64::from(sdl)) == glfw)
}

/// A bound key as the game's window knows it: its scancode, `-100` less SDL's number for a mouse
/// button (GLFW's right and middle are the other way round), `-200` for the wheel.
fn window_code(glfw: i32) -> Option<i32> {
    match glfw {
        WHEEL => Some(WHEEL),
        ..=MOUSE => Some(MOUSE - sdl_button(MOUSE - glfw)),
        _ => scancode(glfw),
    }
}

const MOUSE: i32 = -100;
const WHEEL: i32 = -200;

fn sdl_button(glfw: i32) -> i32 {
    match glfw {
        1 => 3,
        2 => 2,
        n => n + 1,
    }
}

fn glfw_button(sdl: i32) -> i32 {
    match sdl {
        3 => 1,
        2 => 2,
        n => n - 1,
    }
}

/// The runtimes bind more than they did when the games were told: read and told again.
#[cfg(feature = "java-mods-121")]
pub(in crate::game) fn tell_again() {
    let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
    told.keys = None;
    told.conns.clear();
}

impl super::super::Game<'_> {
    /// The acting player's input for the 1.20.1 mods' client half ([`Runtime120::client_input`]):
    /// `(taken, swing)` of the first runtime whose mods take it; None when none is up.
    ///
    /// [`Runtime120::client_input`]: horizon_jvm_remote::boot120::Runtime120::client_input
    #[cfg(feature = "java-mods-121")]
    pub(in crate::game) fn java120_client_input(
        &mut self,
        uuid: &str,
        name: &str,
        state: &str,
        input: &str,
    ) -> Option<(bool, bool)> {
        let mut said = None;
        for loader in super::loaders() {
            let _route = super::route(loader);
            let answer = {
                let mut guard = wait_for_runtime()?;
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.client_input(&Level(self), uuid, name, state, input)
            };
            match answer {
                Ok((taken, swing, done)) => {
                    let dimension = self.dim.id().to_owned();
                    self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned);
                    said = Some((taken, swing));
                    if taken {
                        break;
                    }
                }
                Err(e) => log::warn!("1.20.1 mods: an input of {name}'s: {e}"),
            }
        }
        said
    }

    /// Tells each player's game, once, which keys the 1.20.1 mods bind (mods register theirs
    /// as they load, so the list is read once).
    pub(in crate::game) fn tell_java120_keys(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
        let waiting: Vec<u32> = host
            .hub
            .guests
            .iter()
            .filter(|g| g.placed && !told.conns.contains(&g.conn))
            .map(|g| g.conn)
            .collect();
        if waiting.is_empty() {
            return;
        }
        if told.keys.is_none() {
            // Every runtime's mods' keys, read once each is up.
            let mut all = Vec::new();
            let mut rows: Vec<Value> = Vec::new();
            let mut add = |json: Result<String, String>| {
                let theirs = json.and_then(|j| {
                    serde_json::from_str::<Vec<Value>>(&j).map_err(|e| e.to_string())
                });
                match theirs {
                    // The same mod for two versions: one binding for both.
                    Ok(theirs) => theirs.into_iter().for_each(|row| {
                        if !rows.iter().any(|r| r["name"] == row["name"]) {
                            rows.push(row);
                        }
                    }),
                    Err(e) => log::warn!(
                        "Java mods: their key bindings for the Controls can't be read: {e}"
                    ),
                }
            };
            for loader in super::loaders() {
                let _route = super::route(loader);
                let Ok(mut guard) = super::runtime().try_lock() else {
                    return;
                };
                let Some(runtime) = guard.as_mut() else {
                    return;
                };
                match runtime.mod_keys(&Level(self)) {
                    Ok(keys) => all.extend(keys),
                    Err(e) => log::warn!("1.20.1 mods: their key bindings can't be read: {e}"),
                }
                add(runtime.call_with("keyMappings", &[]));
                HEARS[loader.index()].store(runtime.hears_input(), Relaxed);
            }
            #[cfg(feature = "java-mods-121")]
            {
                let Some(keys) = super::super::java_mods_121::mod_keys(self) else {
                    return;
                };
                all.extend(keys);
                add(super::super::java_mods_121::key_mappings());
            }
            all.sort_unstable();
            all.dedup();
            told.rows = rows;
            told.keys = Some(all.into_iter().filter_map(window_code).collect());
        }
        let keys = told.keys.clone().unwrap_or_default();
        let rows = serde_json::to_vec(&told.rows).unwrap_or_default();
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        for conn in waiting {
            told.conns.insert(conn);
            if !keys.is_empty() {
                send(
                    host,
                    conn,
                    KEYS_120,
                    serde_json::to_vec(&keys).unwrap_or_default(),
                );
            }
            if !told.rows.is_empty() {
                send(host, conn, KEY_MAPPINGS_OLD, rows.clone());
            }
        }
    }

    /// A key the 1.20.1 mods bind, pressed or let go by `conn`'s player while playing. The
    /// 26.3 bridge takes the same input too, for its mods' keys.
    pub(in crate::game) fn java120_key(&mut self, conn: u32, input: &Value) {
        if let Some(chosen) = input.get("chosen") {
            self.java120_keys_chosen(conn, chosen);
            return;
        }
        #[cfg(feature = "java-mods-121")]
        if self.java121_pointer(conn, input) {
            return;
        }
        let (Some(key), Some(down)) = (
            input.get("key").and_then(Value::as_i64),
            input.get("down").and_then(Value::as_bool),
        ) else {
            return;
        };
        let glfw = glfw_key(key);
        if glfw < 0 {
            return;
        }
        // One the player's Controls put a binding on, or one the mods read themselves.
        let mapped = input
            .get("mappings")
            .and_then(Value::as_array)
            .is_some_and(|m| !m.is_empty());
        let bound = mapped
            || TOLD
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .keys
                .as_ref()
                .is_some_and(|keys| keys.contains(&(key as i32)));
        if !bound {
            return;
        }
        let Some(guest) = self.hub_host().hub.guests.iter().find(|g| g.conn == conn) else {
            return;
        };
        let (uuid, name) = (uuid_string(guest.uuid), guest.name.clone());
        self.java120_press(conn, &uuid, &name, glfw, down);
        #[cfg(feature = "java-mods-121")]
        {
            super::super::java_mods_121::key_press(self, &uuid, &name, glfw, down);
            self.java121_raw_key(conn, glfw, down);
        }
    }

    /// To every runtime: a key no mod of its binds does nothing there.
    fn java120_press(&mut self, conn: u32, uuid: &str, name: &str, key: i32, down: bool) {
        for loader in super::loaders() {
            let _route = super::route(loader);
            self.as_guest(conn, |g| {
                let pressed = {
                    let mut guard = wait_for_runtime()?;
                    let runtime = guard.as_mut()?;
                    runtime.key_press(&Level(g), uuid, name, key, down)
                };
                if let Err(e) = pressed {
                    log::warn!("1.20.1 mods: a key for {uuid}: {e}");
                }
                Some(())
            });
        }
    }

    /// The keys `conn`'s player has the mods' bindings on, told by their game before the first press after a change.
    fn java120_keys_chosen(&mut self, conn: u32, chosen: &Value) {
        let Some(guest) = self.hub_host().hub.guests.iter().find(|g| g.conn == conn) else {
            return;
        };
        let args =
            [uuid_string(guest.uuid), chosen.to_string()].map(horizon_jvm_remote::Value::Str);
        for loader in super::loaders() {
            let _route = super::route(loader);
            if let Some(Some(runtime)) = wait_for_runtime().as_mut().map(|g| g.as_mut())
                && let Err(e) = runtime.call_with("keysChosen", &args)
            {
                log::warn!("1.20.1 mods: the player's keys were not taken: {e}");
            }
        }
        #[cfg(feature = "java-mods-121")]
        super::super::java_mods_121::keys_chosen(&args);
    }

    /// A mouse button or the wheel: true when `input` is one.
    #[cfg(feature = "java-mods-121")]
    fn java121_pointer(&mut self, conn: u32, input: &Value) -> bool {
        if let Some(y) = input.get("scroll").and_then(Value::as_f64) {
            let x = input.get("x").and_then(Value::as_f64).unwrap_or(0.0);
            let slot = input.get("slot").and_then(Value::as_i64).unwrap_or(-1);
            self.java121_scroll(conn, x, y, slot as i16);
            return true;
        }
        let Some(button) = input.get("mouse").and_then(Value::as_i64) else {
            return false;
        };
        let button = glfw_button(button as i32);
        let down = input.get("down").and_then(Value::as_bool).unwrap_or(false);
        if let Some(guest) = self.hub_host().hub.guests.iter().find(|g| g.conn == conn) {
            let (uuid, name) = (uuid_string(guest.uuid), guest.name.clone());
            self.java120_press(conn, &uuid, &name, MOUSE - button, down);
            super::super::java_mods_121::key_press(self, &uuid, &name, MOUSE - button, down);
            self.java121_mouse(conn, button, down);
        }
        true
    }
}

/// A player left: told again if they come back.
pub(super) fn forget(conn: u32) {
    TOLD.lock()
        .unwrap_or_else(|e| e.into_inner())
        .conns
        .remove(&conn);
}

fn send(host: &mut LanHost, conn: u32, channel: &str, data: Vec<u8>) {
    host.hub.send_to(
        conn,
        &horizon_protocol::packets::play::Clientbound::CustomPayload(CustomPayload {
            channel: channel.into(),
            data,
        }),
    );
}
