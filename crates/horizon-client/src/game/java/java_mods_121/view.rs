//! What the 1.21.1 mods draw in the world itself, on no block or entity (placement outlines,
//! selections, previews), for the player whose client half drew it: their frame's `world`
//! operation (`World121.frame`), taken out of the HUD's and sent on [`CHANNEL`] when it changed.

use super::super::java_mods_120::mobs::{Mesh, lerp_meshes, parse_meshes, push_meshes};
use crate::game::Game;
use horizon_client::mesher::Vertex;
use horizon_protocol::packets::configuration::CustomPayload;
use horizon_protocol::packets::play::Clientbound as C;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::Instant;

/// Server to game: `{"at": [x, y, z], "m": [meshes]}`, or `null` for nothing drawn.
pub(in crate::game) const CHANNEL: &str = "horizon:java121_view";

/// A client tick, over which what moved goes from where it was.
const TICK: f32 = 0.05;
/// Their lines and boxes are drawn at full brightness, whatever the light there.
const LIT: u8 = 0xFF;

/// What each player's game was last sent, by connection.
static SENT: Mutex<Option<HashMap<u32, String>>> = Mutex::new(None);

/// A frame's drawing as the game has it.
struct View {
    at: [f64; 3],
    meshes: Vec<Mesh>,
}

/// The game: the last two and when the newer came.
#[derive(Default)]
struct Shown {
    now: Option<View>,
    before: Option<View>,
    since: Option<Instant>,
}

static SHOWN: Mutex<Shown> = Mutex::new(Shown {
    now: None,
    before: None,
    since: None,
});

/// The players whose camera a mod took off them (a free camera), by UUID.
static AWAY: Mutex<Vec<String>> = Mutex::new(Vec::new());

/// A mod took `player`'s camera off them, or gave it back.
pub(in crate::game) fn camera_away(player: &str, away: bool) {
    let mut all = AWAY.lock().unwrap_or_else(|e| e.into_inner());
    all.retain(|p| p != player);
    if away {
        all.push(player.to_owned());
    }
}

/// Another world: every camera is at its player.
pub(in crate::game) fn forget_cameras() {
    AWAY.lock().unwrap_or_else(|e| e.into_inner()).clear();
}

impl Game<'_> {
    /// The window, each tick: Horizon's free camera flies while a mod has this player's off them, from where they look.
    pub(in crate::game) fn java121_free_camera(&mut self) {
        let away = self.remote.is_some() && !AWAY.lock().unwrap_or_else(|e| e.into_inner()).is_empty();
        if away == self.studio.by_mod {
            return;
        }
        if !away {
            self.studio.by_mod = false;
            self.studio.freecam.deactivate();
        } else if !self.studio.flying()
            && let Some((position, yaw, pitch)) = self.camera_view(1.0)
        {
            self.studio.freecam.activate(position, yaw, pitch, self.settings.fov.clamp(1.0, 179.0));
            self.studio.by_mod = true;
        }
    }
}

/// Takes the `world` operation out of a HUD frame's.
pub(in crate::game) fn take(ops: &mut Vec<Value>) -> Value {
    let mut all = Value::Null;
    ops.retain_mut(|op| {
        if op["op"] != "world" {
            return true;
        }
        // Several runtimes' (one player's camera, so one place): one drawing.
        match (all["m"].as_array_mut(), op["m"].as_array_mut()) {
            (Some(had), Some(more)) => had.append(more),
            _ => all = op.take(),
        }
        false
    });
    all
}

/// A player left.
pub(in crate::game) fn forget(conn: u32) {
    if let Some(sent) = SENT.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
        sent.remove(&conn);
    }
}

impl Game<'_> {
    /// The server half: `drawn` ([`take`]) to `conn`'s game, when it isn't what it has.
    pub(in crate::game) fn send_java121_view(&mut self, conn: u32, drawn: &Value) {
        let data = drawn.to_string();
        {
            let mut guard = SENT.lock().unwrap_or_else(|e| e.into_inner());
            let sent = guard.get_or_insert_with(HashMap::new);
            match sent.get(&conn) {
                Some(had) if *had == data => return,
                None if drawn.is_null() => return,
                _ => sent.insert(conn, data.clone()),
            };
        }
        self.hub_host().hub.send_to(
            conn,
            &C::CustomPayload(CustomPayload {
                channel: CHANNEL.into(),
                data: data.into_bytes(),
            }),
        );
    }

    /// The game: what the mods draw now.
    pub(in crate::game) fn remote_java121_view(&mut self, data: &[u8]) {
        let Ok(drawn) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let view = (!drawn.is_null()).then(|| View {
            at: std::array::from_fn(|i| drawn["at"][i].as_f64().unwrap_or(0.0)),
            meshes: parse_meshes(&drawn["m"]),
        });
        let mut shown = SHOWN.lock().unwrap_or_else(|e| e.into_inner());
        shown.before = std::mem::replace(&mut shown.now, view);
        shown.since = Some(Instant::now());
    }

    /// The game's entity pass: it, moving from where the tick before had it.
    pub(in crate::game) fn java121_view_geometry(
        &self,
        camera: glam::DVec3,
        out: &mut Vec<Vertex>,
    ) {
        let shown = SHOWN.lock().unwrap_or_else(|e| e.into_inner());
        let Some(now) = shown.now.as_ref() else {
            return;
        };
        let t = shown
            .since
            .map_or(1.0, |s| s.elapsed().as_secs_f32() / TICK);
        let between = shown
            .before
            .as_ref()
            .filter(|_| t < 1.0)
            .and_then(|before| {
                let moved: [f32; 3] = std::array::from_fn(|i| (before.at[i] - now.at[i]) as f32);
                let mut from = before.meshes.clone();
                for v in from.iter_mut().flat_map(|m| m.vertices.iter_mut()) {
                    for i in 0..3 {
                        v[i] += moved[i];
                    }
                }
                lerp_meshes(&from, &now.meshes, t)
            });
        push_meshes(
            &self.gui.atlas,
            between.as_deref().unwrap_or(&now.meshes),
            (glam::DVec3::from_array(now.at) - camera).as_vec3(),
            LIT,
            out,
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_worlds_drawing_is_taken_out_of_the_huds() {
        let world = serde_json::json!({"op": "world", "at": [1, 2, 3], "m": []});
        let mut ops = vec![
            serde_json::json!({"op": "fill"}),
            world.clone(),
            serde_json::json!({"op": "text"}),
        ];
        assert_eq!(take(&mut ops), world);
        assert_eq!(ops.len(), 2);
        assert_eq!(take(&mut ops), Value::Null);
    }
}
