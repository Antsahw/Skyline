//! A 1.21.1 mod's menu screen on a player's game (milestone M6 of docs/java-bridge-121.md): a
//! click that opened a menu shows its screen there, and what the player does on it goes back to
//! the screen.
//!
//! Drawn in the runtime by the screen class the menu's mod registered (platform121's
//! Screens121), into the operations Horizon's screen drawing reads (game/java_screen.rs):
//! a client-only screen on the same channel as the 1.20.1 mods' (java_mods_120/screens.rs, whose
//! input translation and sending this shares). A slot click runs on the server's menu, which in
//! the runtime is the very menu the screen draws. The player's 36 inventory slots go with every
//! frame and input, and the ones an input changed come back.

use super::super::java_screen::{CHANNEL, CLIENT_WINDOW};
use super::super::java_mods_120::screens::{
    Open, failed_once, first_size, frame_message, remember_size, for_runtime, inventory_json, open, send, send_close,
};
use super::{Level121, RUNTIME, stack_from_121};
use serde_json::Value;

/// How long a mouse move's frame waits for a busy runtime (the carried stack follows the cursor).
const MOVE_WAIT: std::time::Duration = std::time::Duration::from_millis(40);

impl super::super::Game<'_> {
    /// The click the player acting now made opened a menu: its screen opens on their game with the
    /// next tick's frame.
    pub(in crate::game) fn java121_opened(&mut self, uuid: &str, kind: &str) {
        let Some(conn) = self.lan_acting else {
            return;
        };
        self.open_java121_screen_for(conn, uuid, kind);
    }

    fn open_java121_screen_for(&mut self, conn: u32, uuid: &str, kind: &str) {
        log::debug!("1.21.1 mods: {kind} opened for {uuid}: its screen goes to connection {conn}");
        open(|screens| {
            let size = screens.get(&conn).map_or_else(|| first_size(conn), |s| s.size);
            screens.insert(
                conn,
                Open {
                    uuid: uuid.to_owned(),
                    size,
                    mouse: (-1, -1),
                    held: None,
                    sent: None,
                    loader: horizon_jvm_remote::boot120::Loader::Fabric,
                    is121: true,
                },
            )
        });
    }

    /// A frame of every open 1.21.1 screen, to its player's game, where it changed.
    pub(in crate::game) fn tick_java121_screens(&mut self) {
        if self.remote.is_some() || self.lan.is_none() {
            return;
        }
        // Screens the mods opened themselves (a payload's, a key's): shown to that player's game.
        for uuid in super::opened_screens(self) {
            let conn = self
                .hub_host()
                .hub
                .guests
                .iter()
                .find(|g| super::super::java_mods_120::uuid_string(g.uuid) == uuid)
                .map(|g| g.conn);
            if let Some(conn) = conn {
                self.open_java121_screen_for(conn, &uuid, "a screen");
            }
        }
        let conns: Vec<u32> = open(|screens| {
            screens
                .iter()
                .filter(|(_, s)| s.is121)
                .map(|(c, _)| *c)
                .collect()
        });
        for conn in conns {
            // A screen not drawn yet (just opened) waits for a busy runtime like a click does:
            // else its first frame, laid out at the GUI's size, can come seconds late.
            let fresh = open(|screens| screens.get(&conn).is_some_and(|s| s.sent.is_none()));
            self.send_java121_frame_waiting(conn, fresh.then_some(super::BUSY_WAIT));
        }
    }

    fn send_java121_frame(&mut self, conn: u32) {
        self.send_java121_frame_waiting(conn, Some(super::BUSY_WAIT));
    }

    fn send_java121_frame_for(&mut self, conn: u32, wait: std::time::Duration) {
        self.send_java121_frame_waiting(conn, Some(wait));
    }

    /// One frame of `conn`'s open screen, drawn now and sent if it changed; a screen whose menu
    /// closed (walked away from, its block broken) closes on their game.
    fn send_java121_frame_waiting(&mut self, conn: u32, wait: Option<std::time::Duration>) {
        let Some((uuid, size, mouse)) = open(|screens| {
            screens
                .get(&conn)
                .filter(|s| s.is121)
                .map(|s| (s.uuid.clone(), s.size, s.mouse))
        }) else {
            return;
        };
        let drawn = self.as_guest(conn, |g| {
            let inventory = inventory_json(&g.inventory);
            let at = g
                .player
                .as_ref()
                .map_or([0.0; 3], |p| [p.position.x, p.position.y, p.position.z]);
            // Busy (worldgen, a click): a tick's frame is skipped, the next one comes; a frame
            // someone waits on (a new screen, a new size, an input's) waits a moment for it.
            let mut guard = if let Some(wait) = wait {
                super::lock_runtime_for(wait)?
            } else {
                super::lock_runtime_for(std::time::Duration::from_millis(10))?
            };
            let runtime = guard.as_mut()?;
            Some(runtime.screen_frame(
                &Level121(super::super::java_mods_120::Level(g)),
                &uuid,
                &inventory,
                at,
                size,
                mouse,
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
                // The screen can't be shown: its menu closes, so the player is not left in a
                // menu they cannot see.
                if let Ok(mut guard) = RUNTIME.lock() {
                    if let Some(runtime) = guard.as_mut() {
                        let _ = self.as_guest(conn, |g| {
                            runtime.screen_input(
                                &Level121(super::super::java_mods_120::Level(g)),
                                &uuid,
                                "[]",
                                r#"{"kind": "close"}"#,
                            )
                        });
                    }
                }
                None
            }
        };
        let Some(frame) = frame else {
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

    /// Input from a player's game for its client-only screen, when that screen is a 1.21.1 mod's:
    /// run by the screen, and its effects (a stack moved into a machine, out of the inventory)
    /// landed here. False when the player has no such screen open.
    pub(in crate::game) fn java121_screen_input(&mut self, conn: u32, data: &[u8]) -> bool {
        let Ok(input) = serde_json::from_slice::<Value>(data) else {
            return false;
        };
        if input.get("window").and_then(Value::as_i64).unwrap_or(-1) as i32 != CLIENT_WINDOW {
            return false;
        }
        remember_size(conn, &input);
        let Some((uuid, call)) = open(|screens| {
            let screen = screens.get_mut(&conn).filter(|s| s.is121)?;
            Some((screen.uuid.clone(), for_runtime(&input, screen)))
        }) else {
            return false;
        };
        let Some(call) = call else {
            // The size or the mouse: the next frame shows them. A new size now, so the screen
            // isn't drawn at the wrong one for a tick.
            match input.get("kind").and_then(Value::as_str) {
                Some("size") => self.send_java121_frame(conn),
                // The mouse moved: the stack it carries follows it now, not at the next tick
                // the runtime is free.
                Some("move") => self.send_java121_frame_for(conn, MOVE_WAIT),
                _ => {}
            }
            return true;
        };
        let call = call.to_string();
        let done = self.as_guest(conn, |g| {
            let inventory = inventory_json(&g.inventory);
            let done = {
                let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
                let runtime = guard.as_mut()?;
                runtime.screen_input(
                    &Level121(super::super::java_mods_120::Level(g)),
                    &uuid,
                    &inventory,
                    &call,
                )
            };
            let done = match done {
                Ok(done) => done,
                Err(e) => {
                    failed_once("taking input", &e);
                    return Some(false);
                }
            };
            let dimension = g.dim.id().to_owned();
            g.apply_java121(&dimension, &done.outcome);
            if !done.slots.is_empty() {
                log::info!(
                    "1.21.1 screen: {call} changed inventory slot(s) {:?}",
                    done.slots
                        .iter()
                        .map(|(i, s)| format!("{i}={}", s.as_deref().map_or("empty", |s| s.get(..80).unwrap_or(s))))
                        .collect::<Vec<_>>()
                );
            }
            for (slot, stack) in &done.slots {
                let Some(place) = g.inventory.get_mut(*slot) else {
                    log::warn!("1.21.1 screen: inventory slot {slot} is not Horizon's; its stack is lost");
                    continue;
                };
                match stack {
                    None => *place = None,
                    // A stack that does not read stays as Horizon had it, rather than vanish.
                    Some(snbt) => {
                        if let Some(stack) = stack_from_121(snbt) {
                            *place = Some(stack);
                        } else {
                            log::warn!("1.21.1 screen: slot {slot}'s stack was not read: {snbt}");
                        }
                    }
                }
            }
            Some(done.open)
        });
        match done.flatten() {
            Some(true) => self.send_java121_frame(conn),
            Some(false) => {
                open(|screens| screens.remove(&conn));
                send_close(self.hub_host(), conn);
                // What their game showed in the screen (a slot clicked it can't know was locked,
                // the hand's backpack) is put right: the inventory as it is.
                if let Some(host) = self.lan.as_mut()
                    && let Some(gi) = host.hub.guests.iter().position(|g| g.conn == conn)
                {
                    host.hub.send_inventory(gi);
                }
            }
            // The runtime was busy: the input is lost, as a dropped packet would be.
            None => {}
        }
        true
    }
}

#[allow(dead_code)]
const _: &str = CHANNEL;
