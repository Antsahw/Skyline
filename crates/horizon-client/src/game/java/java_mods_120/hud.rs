//! What the 1.20.1 mods draw on each player's HUD (phase 5i): AppleSkin's saturation and
//! exhaustion over the food bar, Farmer's Delight's nourishment and comfort, a mod's
//! `HudRenderCallback`.
//!
//! The runtime draws it every tick for each player (platform120's Hud120), with the player's
//! health, food, air and experience as Horizon has them, keeping only what the mods draw; it
//! goes to the player's game on the HUD channel the 26.3 bridge's HUD uses
//! (`java_screen::send_hud_part`, with that bridge's part when both run), when it changed. The
//! game draws it over its own HUD and says the HUD's size, which the next frame is laid out in.

use super::super::java_screen::{HUD_WINDOW, HudPart, forget_hud, send_hud_part};
use super::{Level, runtime, uuid_string};
use horizon_client::command::args::GameMode;
use horizon_protocol::packets::configuration::CustomPayload;
use horizon_protocol::packets::play::Clientbound as C;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Mutex;

/// A player's HUD, as the server knows it.
struct Hud {
    /// The GUI size their game draws the HUD at, as it last said.
    size: (i32, i32),
    /// The frame last sent: an unchanged one is not sent again.
    sent: Option<String>,
    /// The field-of-view scale last sent (the mods' zoom), 1 for none.
    view: f32,
    /// The movement keys the mods took, as last told.
    let_go: u8,
}

/// By the player's connection.
static HUDS: Mutex<Option<HashMap<u32, Hud>>> = Mutex::new(None);

fn huds<R>(f: impl FnOnce(&mut HashMap<u32, Hud>) -> R) -> R {
    let mut guard = HUDS.lock().unwrap_or_else(|e| e.into_inner());
    f(guard.get_or_insert_with(HashMap::new))
}

/// The GUI the HUD is drawn at before the player's game has said its own: a 1280x720 window
/// at GUI scale 3, which the game corrects once the first frame reaches it.
const FIRST_SIZE: (i32, i32) = (427, 240);

/// The GUI size `conn`'s game last said its HUD has: the size its screens are laid out in too.
pub(super) fn gui_size(conn: u32) -> Option<(i32, i32)> {
    huds(|h| h.get(&conn).map(|hud| hud.size))
}

/// A player left.
pub(super) fn forget(conn: u32) {
    huds(|h| h.remove(&conn));
    forget_hud(conn);
    #[cfg(feature = "java-mods-121")]
    {
        super::super::java_mods_121::view::forget(conn);
        super::super::java_mods_121::forget_input(conn);
    }
}

/// The HUD's size from `input` (`{"window": -2, "kind": "size", "width", "height"}`), for
/// `conn`'s player: true when it was one.
pub(super) fn take_size(conn: u32, input: &Value) -> bool {
    let window = input.get("window").and_then(Value::as_i64);
    if window != Some(i64::from(HUD_WINDOW))
        || input.get("kind").and_then(Value::as_str) != Some("size")
    {
        return false;
    }
    let (Some(width), Some(height)) = (
        input.get("width").and_then(Value::as_i64),
        input.get("height").and_then(Value::as_i64),
    ) else {
        return false;
    };
    let size = (width.clamp(1, 8192) as i32, height.clamp(1, 8192) as i32);
    huds(|h| {
        let hud = h.entry(conn).or_insert(Hud {
            size,
            sent: None,
            view: 1.0, let_go: 0,
        });
        hud.size = size;
    });
    true
}

/// What the runtime is told of a player (Hud120's `state`): Horizon's numbers.
pub(in crate::game) fn state(
    dimension: &str,
    player: &mut horizon_client::motion::PlayerMotion,
    mode: GameMode,
    experience: (i32, f32),
) -> Value {
    json!({
        "dimension": dimension,
        "health": player.health.health(),
        "max_health": player.attribute("minecraft:max_health").unwrap_or(20.0),
        "absorption": player.health.absorption(),
        "food": player.health.food.food,
        "saturation": player.health.food.saturation,
        "exhaustion": player.health.food.exhaustion,
        "air": player.air,
        "xp_level": experience.0,
        "xp_progress": experience.1,
        // Gui.render: the hearts and food where the player can be hurt.
        "hurtable": matches!(mode, GameMode::Survival | GameMode::Adventure),
    })
}

impl super::super::Game<'_> {
    /// The mods' HUD of every player in the world, to their game where it changed.
    pub(in crate::game) fn tick_java120_hud(&mut self) {
        if self.remote.is_some() {
            return;
        }
        #[cfg(feature = "java-mods-121")]
        if !self.ticks.is_multiple_of(self.java_draws_every().min(2)) {
            return;
        }
        let Some(host) = self.lan.as_ref() else {
            return;
        };
        let players: Vec<(u32, String, String, Value)> = host
            .hub
            .guests
            .iter()
            .filter(|g| g.placed)
            .map(|g| {
                // Where the player is and looks: what the client's tick picks (Jade's target).
                let at = json!({"pos": g.position, "yaw": g.yaw, "pitch": g.pitch, "input": g.input});
                (g.conn, uuid_string(g.uuid), g.name.clone(), at)
            })
            .collect();
        #[cfg(feature = "java-mods-121")]
        self.tick_java121_tooltip_keys();
        for (conn, uuid, name, at) in players {
            self.send_java120_hud(conn, &uuid, &name, &at);
        }
    }

    fn send_java120_hud(
        &mut self,
        conn: u32,
        uuid: &str,
        name: &str,
        at: &Value,
    ) {
        let size = huds(|h| h.get(&conn).map_or(FIRST_SIZE, |hud| hud.size));
        let drawn = self.as_guest(conn, |g| {
            let (dimension, mode, experience) = (
                g.dim.id().to_owned(),
                g.mode,
                (g.experience.level, g.experience.progress),
            );
            // Horizon's own mob under the crosshair, before any block: the runtime's level
            // doesn't hold Horizon's mobs, so overlays about what the player looks at (Jade)
            // are told of it here.
            let target = g
                .mob_hit()
                .filter(|&(_, d, _)| g.before_block(d))
                .map(|(i, _, _)| {
                    let m = &g.mobs[i];
                    json!({
                        "id": m.id,
                        "type": &*m.kind.id,
                        "pos": [m.position.x, m.position.y, m.position.z],
                        "yaw": m.yaw,
                        "head_yaw": m.head_yaw,
                        "health": m.health,
                        "max_health": horizon_client::mobs::finalize::max_health(m),
                        "name": m.custom_name,
                    })
                });
            let player = g.player.as_mut()?;
            let mut state = state(&dimension, player, mode, experience);
            if let (Some(state), Some(at)) = (state.as_object_mut(), at.as_object()) {
                state.extend(at.clone());
                if let Some(target) = target {
                    state.insert("target".into(), target);
                }
                #[cfg(feature = "java-mods-121")]
                super::super::java_mods_121::tell_player(g, state);
            }
            let state = state.to_string();
            // Every runtime's mods draw on the HUD: their frames' operations, one after the
            // other. Busy (a click is being run): this tick's frame is skipped, the next comes.
            let mut ops: Vec<Value> = Vec::new();
            let mut did = Vec::new();
            for loader in super::loaders() {
                let _route = super::route(loader);
                let Ok(mut guard) = runtime().try_lock() else {
                    return None;
                };
                let runtime = guard.as_mut()?;
                match runtime.hud_frame(&Level(g), uuid, name, &state, size.0, size.1) {
                    Ok((frame, done)) => {
                        did.push((loader, done));
                        if let Ok(Value::Array(theirs)) = serde_json::from_str(&frame) {
                            ops.extend(theirs);
                        }
                    }
                    Err(e) => return Some(Err(e)),
                }
            }
            for (loader, done) in did {
                let _route = super::route(loader);
                let (set, entities) = (&done.set, &done.block_entities);
                if !(set.is_empty() && entities.is_empty() && done.spawned.is_empty()) {
                    g.apply_java120(&dimension, set, entities, &done.spawned);
                }
            }
            #[cfg(feature = "java-mods-121")]
            if let Some(theirs) = super::super::java_mods_121::hud_ops(g, uuid, name, &state, size) {
                ops.extend(theirs);
            }
            Some(Ok(ops))
        });
        let let_go;
        let frame = match drawn.flatten() {
            Some(Ok(mut frame)) => {
                let_go = take_let_go(&mut frame);
                frame
            }
            Some(Err(e)) => {
                failed_once(&e);
                return;
            }
            None => return,
        };
        #[cfg(feature = "java-mods-121")]
        let frame = {
            let mut ops = frame;
            let world = super::super::java_mods_121::view::take(&mut ops);
            self.send_java121_view(conn, &world);
            ops
        };
        let frame = Value::Array(frame).to_string();
        // The mods' field-of-view scale (a zoom mod's: Hud120's `fov` operation), to the
        // player's game on the 26.3 bridge's view channel when it changes.
        let view = view_scale(&frame);
        let view_changed = huds(|h| {
            let hud = h.entry(conn).or_insert(Hud {
                size,
                sent: None,
                view: 1.0,
                let_go: 0,
            });
            let changed = (hud.view - view).abs() > 1e-4 || hud.let_go != let_go;
            hud.view = view;
            hud.let_go = let_go;
            changed
        });
        if view_changed {
            self.hub_host().hub.send_to(
                conn,
                &C::CustomPayload(CustomPayload {
                    channel: super::super::java_screen::VIEW.into(),
                    data: serde_json::to_vec(&(view, let_go)).unwrap_or_default(),
                }),
            );
        }
        let changed = huds(|h| {
            let hud = h.entry(conn).or_insert(Hud {
                size,
                sent: None,
                view: 1.0,
                let_go: 0,
            });
            if hud.sent.as_deref() == Some(frame.as_str()) {
                return false;
            }
            hud.sent = Some(frame.clone());
            true
        });
        if changed {
            send_hud_part(self.hub_host(), conn, HudPart::Mods120, &frame);
        }
    }
}

/// The movement keys the mods took (`PlayerInput`'s bits), out of the frame: each runtime's own.
fn take_let_go(ops: &mut Vec<Value>) -> u8 {
    let mut keys = 0;
    ops.retain(|o| {
        let theirs = o["op"] == "let_go";
        if theirs {
            keys |= o["keys"].as_u64().unwrap_or(0) as u8;
        }
        !theirs
    });
    keys
}

/// The field-of-view scale a frame carries (its `fov` operation), 1 without one.
fn view_scale(frame: &str) -> f32 {
    if !frame.contains("\"fov\"") {
        return 1.0;
    }
    serde_json::from_str::<Value>(frame)
        .ok()
        .and_then(|ops| {
            ops.as_array()?
                .iter()
                .find(|o| o["op"] == "fov")
                .and_then(|o| o["factor"].as_f64())
        })
        .map(|f| f as f32)
        .filter(|f| f.is_finite() && *f > 0.0)
        .unwrap_or(1.0)
}

/// A HUD that can't be drawn, said once: it would fail every tick.
fn failed_once(e: &str) {
    static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
        log::warn!("1.20.1 mods: their HUD can't be drawn: {e}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_keys_a_remote_control_takes_are_told_and_not_drawn() {
        let mut ops = vec![
            json!({"op": "text"}),
            json!({"op": "let_go", "keys": 1}),
            json!({"op": "let_go", "keys": 16}),
        ];
        assert_eq!(take_let_go(&mut ops), 17);
        assert_eq!(ops, [json!({"op": "text"})]);
    }

    #[test]
    fn the_hud_size_is_taken_from_its_window_only() {
        let conn = 0xF00D_0001;
        let hud = json!({"window": HUD_WINDOW, "kind": "size", "width": 320, "height": 180});
        assert!(take_size(conn, &hud));
        assert_eq!(huds(|h| h[&conn].size), (320, 180));
        let screen = json!({"window": -1, "kind": "size", "width": 100, "height": 50});
        assert!(!take_size(conn, &screen));
        assert_eq!(huds(|h| h[&conn].size), (320, 180));
        forget(conn);
        assert!(huds(|h| !h.contains_key(&conn)));
    }
}
