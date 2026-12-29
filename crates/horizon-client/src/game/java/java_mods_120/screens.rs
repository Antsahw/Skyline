//! A 1.20.1 mod's screen on a player's game (phase 4): a click that opened a mod's menu (a
//! Farmer's Delight cooking pot) shows the mod's own screen there, and what the player does on
//! it goes back to it.
//!
//! The screen is drawn in the runtime, by the mod's own screen class, into operations
//! (platform120's Graphics120) of the same kind the 26.3 bridge sends, so the player's game
//! shows it with the same code (game/java_screen.rs): a client-only screen
//! ([`CLIENT_WINDOW`]) on [`CHANNEL`]. Its input comes back on [`INPUT`] and runs as the
//! screen's own handlers take it; a slot click lands on the server's menu, which in the
//! runtime is the very menu the screen draws. The player's 36 inventory slots go to the
//! runtime with every frame and input, and the ones an input changed come back.
//!
//! Frames go out every tick while a screen is open, and only when they changed.

use super::super::java_screen::{CHANNEL, CLIENT_WINDOW};
use super::super::lan::LanHost;
use super::{Level, runtime, stack_from_120, tracing};
use horizon_protocol::packets::play::Clientbound as C;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Mutex;

/// A 1.20.1 mod's screen open on a player's game.
pub(in crate::game) struct Open {
    /// The player, as the runtime knows them (`UUID.toString()`).
    pub(in crate::game) uuid: String,
    /// The GUI size their game lays the screen out in, as it last said.
    pub(in crate::game) size: (i32, i32),
    /// Where their mouse is, in that GUI.
    pub(in crate::game) mouse: (i32, i32),
    /// The mouse button held down (GLFW's), for a move to be a drag.
    pub(in crate::game) held: Option<i32>,
    /// The frame last sent: an unchanged one is not sent again.
    pub(in crate::game) sent: Option<String>,
    /// The runtime whose mod opened it: its frames and input go there.
    pub(in crate::game) loader: horizon_jvm_remote::boot120::Loader,
    /// A 1.21.1 mod's screen (java_mods_121/screens.rs takes its frames and input).
    pub(in crate::game) is121: bool,
}

/// The screens open now, by the player's connection.
static OPEN: Mutex<Option<HashMap<u32, Open>>> = Mutex::new(None);

pub(in crate::game) fn open<R>(f: impl FnOnce(&mut HashMap<u32, Open>) -> R) -> R {
    let mut guard = OPEN.lock().unwrap_or_else(|e| e.into_inner());
    f(guard.get_or_insert_with(HashMap::new))
}

/// A player's connection went: their screen with it.
pub(super) fn forget(conn: u32) {
    super::keys::forget(conn);
    super::hud::forget(conn);
    super::tooltips::forget(conn);
    super::overlay::forget(conn);
    open(|screens| screens.remove(&conn));
}

/// The GUI a screen is laid out in before the player's game has said its own: a 1280x720
/// window at GUI scale 3, which the next frame corrects.
pub(in crate::game) const FIRST_SIZE: (i32, i32) = (427, 240);

/// The GUI size a screen newly opened on `conn` is laid out in: the HUD's (the same GUI), else
/// the default, so its first frame does not show small in a corner and then jump.
pub(in crate::game) fn first_size(conn: u32) -> (i32, i32) {
    last_size(conn)
        .or_else(|| super::hud::gui_size(conn))
        .unwrap_or(FIRST_SIZE)
}

/// The GUI size each player's game last said a screen has: kept when the screen closes, so the
/// next one opens at it.
static LAST_SIZE: std::sync::Mutex<Option<HashMap<u32, (i32, i32)>>> = std::sync::Mutex::new(None);

fn last_size(conn: u32) -> Option<(i32, i32)> {
    LAST_SIZE.lock().unwrap_or_else(|e| e.into_inner()).as_ref()?.get(&conn).copied()
}

/// A size input from `conn`'s game: remembered for its next screens.
pub(in crate::game) fn remember_size(conn: u32, input: &Value) {
    if input.get("kind").and_then(Value::as_str) != Some("size") {
        return;
    }
    let num = |k: &str| input.get(k).and_then(Value::as_i64).unwrap_or(0) as i32;
    let (w, h) = (num("width"), num("height"));
    if w > 0 && h > 0 {
        LAST_SIZE
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get_or_insert_with(HashMap::new)
            .insert(conn, (w, h));
    }
}

/// A frame for `conn`'s game: its operations and the GUI size they were laid out in (the game
/// shows only a frame of its own size, so none is seen laid out in another and then jump).
pub(in crate::game) fn frame_message(size: (i32, i32), frame: &str) -> String {
    format!(
        r#"{{"window":{CLIENT_WINDOW},"size":[{},{}],"ops":{frame}}}"#,
        size.0, size.1
    )
}

/// GLFW's modifier bits (1 shift, 2 control, 4 alt) from the SDL ones the game sends.
fn glfw_mods(sdl: i64) -> i32 {
    let mut mods = 0;
    if sdl & 0x3 != 0 {
        mods |= 1;
    }
    if sdl & 0xC0 != 0 {
        mods |= 2;
    }
    if sdl & 0x300 != 0 {
        mods |= 4;
    }
    mods
}

/// GLFW's mouse button (0 left, 1 right, 2 middle) from the game's (1 left, 3 right, 2 middle).
fn glfw_button(button: i64) -> i32 {
    match button {
        3 => 1,
        2 => 2,
        _ => 0,
    }
}

/// GLFW's key code, which 1.20.1 screens read, from the SDL scancode the game sends (26.3's).
/// -1 (GLFW's unknown key) for one with no GLFW code.
pub(super) fn glfw_key(sdl: i64) -> i32 {
    let sdl = sdl as i32;
    match sdl {
        4..=29 => 65 + (sdl - 4),    // A..Z
        30..=38 => 49 + (sdl - 30),  // 1..9
        39 => 48,                    // 0
        40 => 257,                   // Enter
        41 => 256,                   // Escape
        42 => 259,                   // Backspace
        43 => 258,                   // Tab
        44 => 32,                    // Space
        45 => 45,                    // -
        46 => 61,                    // =
        47 => 91,                    // [
        48 => 93,                    // ]
        49 => 92,                    // backslash
        51 => 59,                    // ;
        52 => 39,                    // '
        53 => 96,                    // `
        54 => 44,                    // ,
        55 => 46,                    // .
        56 => 47,                    // /
        57 => 280,                   // Caps Lock
        58..=69 => 290 + (sdl - 58), // F1..F12
        73 => 260,                   // Insert
        74 => 268,                   // Home
        75 => 266,                   // Page Up
        76 => 261,                   // Delete
        77 => 269,                   // End
        78 => 267,                   // Page Down
        79 => 262,                   // Right
        80 => 263,                   // Left
        81 => 264,                   // Down
        82 => 265,                   // Up
        83 => 282,                   // Num Lock
        84 => 331,                   // keypad /
        85 => 332,                   // keypad *
        86 => 333,                   // keypad -
        87 => 334,                   // keypad +
        88 => 335,                   // keypad Enter
        89..=97 => 321 + (sdl - 89), // keypad 1..9
        98 => 320,                   // keypad 0
        99 => 330,                   // keypad .
        _ => -1,
    }
}

/// The game's input for its client-only screen as the runtime's screen takes it (see
/// `Runtime120::screen_input`), with what the screen keeps between inputs (where the mouse is,
/// which button is down) brought up to date. None for input that needs no call (the screen's
/// size, a move with no button down: the next frame carries those).
pub(in crate::game) fn for_runtime(input: &Value, screen: &mut Open) -> Option<Value> {
    let num = |key: &str| input.get(key).and_then(Value::as_f64).unwrap_or(0.0);
    let kind = input
        .get("kind")
        .and_then(Value::as_str)
        .unwrap_or_default();
    let mods = glfw_mods(input.get("mods").and_then(Value::as_i64).unwrap_or(0));
    match kind {
        "size" => {
            let (w, h) = (num("width") as i32, num("height") as i32);
            if w > 0 && h > 0 {
                screen.size = (w, h);
            }
            None
        }
        "move" | "drag" => {
            let was = screen.mouse;
            screen.mouse = (num("x") as i32, num("y") as i32);
            let button = screen.held?;
            Some(
                json!({"kind": "drag", "x": num("x"), "y": num("y"), "button": button,
                        "dx": f64::from(screen.mouse.0 - was.0), "dy": f64::from(screen.mouse.1 - was.1),
                        "mods": mods}),
            )
        }
        "press" | "release" => {
            let button = glfw_button(input.get("button").and_then(Value::as_i64).unwrap_or(1));
            screen.mouse = (num("x") as i32, num("y") as i32);
            screen.held = (kind == "press").then_some(button);
            Some(
                json!({"kind": kind, "x": num("x"), "y": num("y"), "button": button, "mods": mods}),
            )
        }
        "scroll" => Some(json!({"kind": "scroll", "x": num("x"), "y": num("y"), "v": num("v")})),
        "key" => {
            let scancode = input.get("key").and_then(Value::as_i64).unwrap_or(0);
            Some(
                json!({"kind": "key", "key": glfw_key(scancode), "scancode": scancode, "mods": mods}),
            )
        }
        "char" => Some(json!({"kind": "char", "char": num("char"), "mods": mods})),
        "close" => Some(json!({"kind": "close"})),
        _ => None,
    }
}

/// Said once: a screen that failed to draw or to take input. It closes, and a mod whose screen
/// fails once fails every time.
pub(in crate::game) fn failed_once(what: &str, e: &str) {
    static SAID: Mutex<Option<std::collections::HashSet<String>>> = Mutex::new(None);
    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
    if said
        .get_or_insert_with(Default::default)
        .insert(what.to_owned())
    {
        log::warn!("1.20.1 mods: a mod's screen {what} failed, and closes: {e}");
    }
}

/// The slots an input's answer names the player's own crafting grid by.
pub(in crate::game) const CRAFT_SLOTS: std::ops::Range<usize> = 100..104;

/// An input (a JSON object) with the player's own crafting grid in it: a recipe viewer puts a
/// recipe's items there, and what it put comes back as [`CRAFT_SLOTS`].
pub(in crate::game) fn with_craft(call: &str, grid: &[Option<horizon_client::items::ItemStack>]) -> String {
    match call.strip_suffix('}') {
        Some(call) if call.len() > 1 => {
            format!("{call},\"craft\":{}}}", inventory_json(grid.get(..4).unwrap_or_default()))
        }
        _ => call.to_owned(),
    }
}

/// A player's main inventory as the runtime takes it.
pub(in crate::game) fn inventory_json(inventory: &[Option<horizon_client::items::ItemStack>]) -> String {
    // Item, count and damage; then, for a stack with components (a backpack holding items), the
    // whole stack as SNBT, as the 1.21.1 runtimes read it back and then as the 1.20.1 ones do.
    let slots: Vec<serde_json::Value> = inventory
        .iter()
        .take(36)
        .map(|slot| match slot {
            None => serde_json::Value::Null,
            Some(s) => {
                let mut a = vec![
                    serde_json::json!(&*s.item),
                    serde_json::json!(s.count as i32),
                    serde_json::json!(s.damage as i32),
                ];
                if s.extra.is_some() {
                    a.push(serde_json::json!(stack_snbt_121(s)));
                    a.push(serde_json::json!(super::breaking::stack_to_120(s)));
                }
                serde_json::Value::Array(a)
            }
        })
        .collect();
    serde_json::Value::Array(slots).to_string()
}

/// A stack as SNBT (`{id, count, components}`), as a 1.21.1 mod's `ItemStack.parse` reads it.
pub(in crate::game) fn stack_snbt(stack: &horizon_client::items::ItemStack) -> String {
    horizon_jvm_remote::mirror120::old_snbt(horizon_client::snbt::to_snbt(&horizon_items::item_nbt::item_to_nbt(stack)))
}

/// The same for the 1.21.1 mods: what they'd refuse or lose of it sealed (`stacks`).
pub(in crate::game) fn stack_snbt_121(stack: &horizon_client::items::ItemStack) -> String {
    let mut tag = horizon_items::item_nbt::item_to_nbt(stack);
    super::stacks::down_121(&mut tag);
    horizon_jvm_remote::mirror120::old_snbt(horizon_client::snbt::to_snbt(&tag))
}

pub(in crate::game) fn send(host: &LanHost, conn: u32, frame: String) {
    host.hub.send_to(
        conn,
        &C::CustomPayload(horizon_protocol::packets::configuration::CustomPayload {
            channel: CHANNEL.into(),
            data: frame.into_bytes(),
        }),
    );
}

/// Tells the player's game its screen closed.
pub(in crate::game) fn send_close(host: &LanHost, conn: u32) {
    send(
        host,
        conn,
        json!({"window": CLIENT_WINDOW, "close": true}).to_string(),
    );
}

impl super::super::Game<'_> {
    /// The click the player acting now made opened a mod's menu: its screen opens on their
    /// game with the next tick's frame.
    pub(in crate::game) fn java120_opened(&mut self, uuid: &str, kind: &str) {
        let Some(conn) = self.lan_acting else {
            return;
        };
        trace120!("{kind} opened for {uuid}: its screen goes to connection {conn}");
        open(|screens| {
            // The size the screen last had, else the HUD's (the same GUI), so the first frame
            // is not laid out in a small default and then jump.
            let size = screens.get(&conn).map_or_else(|| first_size(conn), |s| s.size);
            screens.insert(
                conn,
                Open {
                    uuid: uuid.to_owned(),
                    size,
                    mouse: (-1, -1),
                    held: None,
                    sent: None,
                    loader: super::current(),
                    is121: false,
                },
            )
        });
    }

    /// The screens the mods' client half opened itself (a key's, a packet's), on their players' games.
    fn java120_screens_opened(&mut self) {
        if self.lan.is_none() {
            return;
        }
        for loader in super::loaders() {
            let _route = super::route(loader);
            let opened = {
                let Ok(mut guard) = super::runtime().try_lock() else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.call_with("openedScreens", &[]).unwrap_or_default()
            };
            for uuid in opened.split(',').filter(|u| !u.is_empty()) {
                let guests = &self.hub_host().hub.guests;
                let conn = guests
                    .iter()
                    .find(|g| super::uuid_string(g.uuid) == uuid)
                    .map(|g| g.conn);
                if let Some(conn) = conn {
                    self.as_guest(conn, |g| g.java120_opened(uuid, "a screen"));
                }
            }
        }
    }

    /// A frame of every open mod screen, to its player's game, where it changed.
    pub(in crate::game) fn tick_java120_screens(&mut self) {
        if self.remote.is_some() {
            return;
        }
        self.java120_screens_opened();
        let conns: Vec<u32> = open(|screens| {
            screens.iter().filter(|(_, s)| !s.is121).map(|(c, _)| *c).collect()
        });
        if conns.is_empty() {
            return;
        }
        if self.lan.is_none() {
            return;
        }
        for conn in conns {
            self.send_java120_frame(conn);
        }
    }

    /// One frame of `conn`'s open screen, drawn now and sent if it changed; a screen whose
    /// menu closed (walked away from, its block broken) closes on their game.
    fn send_java120_frame(&mut self, conn: u32) {
        let Some((uuid, size, mouse, loader)) = open(|screens| {
            screens
                .get(&conn)
                .map(|s| (s.uuid.clone(), s.size, s.mouse, s.loader))
        }) else {
            return;
        };
        let _route = super::route(loader);
        let drawn = self.as_guest(conn, |g| {
            let inventory = inventory_json(&g.inventory);
            let at = g
                .player
                .as_ref()
                .map_or([0.0; 3], |p| [p.position.x, p.position.y, p.position.z]);
            // Busy (a click is being run): this tick's frame is skipped, the next one comes.
            let Ok(mut guard) = runtime().try_lock() else {
                return None;
            };
            let runtime = guard.as_mut()?;
            Some(runtime.screen_frame(
                &Level(g),
                &uuid,
                &inventory,
                at,
                size.0,
                size.1,
                mouse.0,
                mouse.1,
            ))
        });
        let frame = match drawn {
            // The player left.
            None => {
                open(|screens| screens.remove(&conn));
                return;
            }
            Some(None) => return,
            Some(Some(Ok(frame))) => frame,
            Some(Some(Err(e))) => {
                failed_once("drawing", &e);
                None
            }
        };
        let Some(frame) = frame else {
            trace120!("the screen of connection {conn} closed");
            open(|screens| screens.remove(&conn));
            send_close(self.hub_host(), conn);
            return;
        };
        let changed = open(|screens| {
            let Some(screen) = screens.get_mut(&conn) else {
                return false;
            };
            if screen.sent.as_deref() == Some(frame.as_str()) {
                return false;
            }
            screen.sent = Some(frame.clone());
            true
        });
        if changed {
            send(
                self.hub_host(),
                conn,
                frame_message(size, &frame),
            );
        }
    }

    /// The player's own 2x2 crafting grid, kept with their connection.
    pub(in crate::game) fn java12x_craft_grid(&self, conn: u32) -> Vec<Option<horizon_client::items::ItemStack>> {
        self.lan
            .as_ref()
            .and_then(|h| h.hub.guests.iter().find(|g| g.conn == conn))
            .map(|g| g.craft_grid.to_vec())
            .unwrap_or_default()
    }

    /// Inventory slots an input changed, as 1.20.1 writes stacks; those of the player's crafting
    /// grid ([`CRAFT_SLOTS`]) are given back, for [`Self::lan_set_craft_grid`].
    pub(super) fn java120_slots_after(
        &mut self,
        slots: &[(usize, Option<String>)],
    ) -> Vec<(usize, Option<horizon_client::items::ItemStack>)> {
        let mut craft = Vec::new();
        for (slot, stack) in slots {
            let stack = match stack {
                None => None,
                // A stack that does not read stays as Horizon had it, rather than vanish.
                Some(snbt) => match stack_from_120(snbt) {
                    Some(stack) => Some(stack),
                    None => continue,
                },
            };
            if CRAFT_SLOTS.contains(slot) {
                craft.push((slot - CRAFT_SLOTS.start, stack));
            } else if let Some(place) = self.inventory.get_mut(*slot) {
                *place = stack;
            }
        }
        craft
    }

    /// Input from a player's game for its client-only screen, when that screen is a 1.20.1
    /// mod's: run by the screen, and its effects (a stack moved into the pot, out of the
    /// inventory) landed here. False when the player has no such screen open, for the 26.3
    /// bridge to take it.
    pub(in crate::game) fn java120_screen_input(
        &mut self,
        conn: u32,
        data: &[u8],
    ) -> bool {
        let Ok(input) = serde_json::from_slice::<Value>(data) else {
            return false;
        };
        if input.get("kind").and_then(Value::as_str) == Some("tooltip") {
            self.java120_tooltip_request(conn, &input);
            return true;
        }
        if input.get("kind").and_then(Value::as_str) == Some("tooltipkey") {
            #[cfg(feature = "java-mods-121")]
            self.java120_tooltip_held(conn, &input);
            return true;
        }
        if input.get("kind").and_then(Value::as_str) == Some("bind") {
            self.java120_key(conn, &input);
            return false;
        }
        if input.get("kind").and_then(Value::as_str) == Some("modconfig") {
            return self.java120_open_config(conn, &input);
        }
        // The HUD's size: the 1.20.1 mods' HUD is laid out in it, and the 26.3 bridge's too.
        if super::hud::take_size(conn, &input) {
            return false;
        }
        let window = input.get("window").and_then(Value::as_i64).unwrap_or(-1) as i32;
        if window == super::super::java_screen::OVERLAY_WINDOW {
            return self.java12x_overlay_input(conn, &input);
        }
        if window != CLIENT_WINDOW {
            return false;
        }
        remember_size(conn, &input);
        let Some((uuid, call, loader)) = open(|screens| {
            let screen = screens.get_mut(&conn).filter(|s| !s.is121)?;
            Some((
                screen.uuid.clone(),
                for_runtime(&input, screen),
                screen.loader,
            ))
        }) else {
            return false;
        };
        let _route = super::route(loader);
        let Some(call) = call else {
            // The size or the mouse: the next frame shows them. A new size now, so the screen
            // isn't drawn at the wrong one for a tick.
            if input.get("kind").and_then(Value::as_str) == Some("size") {
                self.send_java120_frame(conn);
            }
            return true;
        };
        let call = with_craft(&call.to_string(), &self.java12x_craft_grid(conn));
        let mut craft = Vec::new();
        let done = self.as_guest(conn, |g| {
            let inventory = inventory_json(&g.inventory);
            let done = {
                let mut guard = super::wait_for_runtime()?;
                let runtime = guard.as_mut()?;
                runtime.screen_input(&Level(g), &uuid, &inventory, &call)
            };
            let done = match done {
                Ok(done) => done,
                Err(e) => {
                    failed_once("taking input", &e);
                    return Some(false);
                }
            };
            let dimension = g.dim.id().to_owned();
            g.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned);
            craft = g.java120_slots_after(&done.slots);
            Some(done.open)
        });
        if !craft.is_empty() {
            self.lan_set_craft_grid(conn, craft);
        }
        match done.flatten() {
            Some(true) => self.send_java120_frame(conn),
            Some(false) => {
                open(|screens| screens.remove(&conn));
                send_close(self.hub_host(), conn);
            }
            // The runtime was busy: the input is lost, as a dropped packet would be.
            None => {}
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_input_carries_the_players_crafting_grid() {
        let log = horizon_client::items::ItemStack::new("minecraft:oak_log", 3);
        let mut grid = vec![None; 9];
        grid[1] = Some(log);
        let sent: Value = serde_json::from_str(&with_craft(r#"{"kind":"press"}"#, &grid)).unwrap();
        assert_eq!(sent["kind"], "press");
        assert_eq!(sent["craft"], json!([null, ["minecraft:oak_log", 3, 0], null, null]));
    }

    #[test]
    fn keys_reach_a_1_20_1_screen_as_glfw_codes() {
        // GLFW's codes, from glfw3.h.
        assert_eq!(glfw_key(41), 256, "Escape");
        assert_eq!(glfw_key(8), 69, "E, the inventory key");
        assert_eq!(glfw_key(30), 49, "1, the first hotbar key");
        assert_eq!(glfw_key(39), 48, "0");
        assert_eq!(glfw_key(42), 259, "Backspace");
        assert_eq!(glfw_key(58), 290, "F1");
        assert_eq!(glfw_key(82), 265, "Up");
        assert_eq!(glfw_key(98), 320, "keypad 0");
    }

    #[test]
    fn a_move_with_a_button_down_is_a_drag() {
        let mut screen = Open {
            uuid: String::new(),
            size: FIRST_SIZE,
            mouse: (-1, -1),
            held: None,
            sent: None,
            loader: horizon_jvm_remote::boot120::Loader::Fabric,
            is121: false,
        };
        let press = for_runtime(
            &json!({"kind": "press", "x": 10, "y": 20, "button": 3, "mods": 3}),
            &mut screen,
        )
        .expect("a press is the screen's");
        assert_eq!(press["button"], 1, "the right button is GLFW's 1");
        assert_eq!(press["mods"], 1, "either shift is GLFW's shift");
        let drag = for_runtime(&json!({"kind": "move", "x": 14, "y": 23}), &mut screen)
            .expect("a move with the button down");
        assert_eq!(
            (&drag["kind"], &drag["dx"], &drag["dy"]),
            (&json!("drag"), &json!(4.0), &json!(3.0))
        );
        for_runtime(
            &json!({"kind": "release", "x": 14, "y": 23, "button": 3}),
            &mut screen,
        );
        assert!(
            for_runtime(&json!({"kind": "move", "x": 1, "y": 1}), &mut screen).is_none(),
            "a move with no button down is only where the mouse is"
        );
        assert_eq!(screen.mouse, (1, 1));
    }
}
