//! The 1.21.1 mods' block entity renderers (the 1.20.1 module's counterpart): what a mod draws
//! on its block in code (a sign's text, a cutting board's item). The server half asks the runtime
//! to draw the mods' block entities near its players (`Runtime121::render_block_entities`: each by
//! its own renderer) and sends each player of the dimension what changed on [`CHANNEL`]; the
//! window draws those quads on their blocks. What only turns (Create's shafts and cogs) comes
//! once with its axis and speed, and the window turns it every frame.

use super::super::java_mods_120::mobs::{Mesh, parse_meshes, push_meshes};
use super::{Level121, RUNTIME, tick_failed_once};
use crate::game::Game;
use horizon_client::mesher::Vertex;
use horizon_protocol::packets::configuration::CustomPayload;
use serde_json::Value;
use std::collections::HashMap;
use std::fmt::Write as _;
use std::hash::{Hash as _, Hasher as _};
use std::sync::Mutex;

/// Server to game, what changed: `{"x,y,z": [{"tex", "o", "v"}...] or null, gone}`, and
/// `"full": true` when it is everything.
pub(in crate::game) const CHANNEL: &str = "horizon:java121_block_renders";

/// How far from a player (horizontally, in blocks) a block entity is drawn.
const RANGE: i32 = 48;
/// At most this many are drawn: the nearest first.
const MOST: usize = 1024;
/// Everything is sent again this often anyway (in ticks).
const RESEND_EVERY: u64 = 1200;

/// The server half: what was last sent, per dimension.
static SENT: Mutex<Option<HashMap<String, Sent>>> = Mutex::new(None);

#[derive(Default)]
struct Sent {
    /// Each block's meshes, by a hash of them.
    blocks: HashMap<String, u64>,
    /// Who was sent them: a player who joined since gets everything.
    conns: Vec<u32>,
    at: u64,
}

/// The window: the meshes drawn on each block.
static WINDOW: Mutex<Option<HashMap<[i32; 3], Vec<Part>>>> = Mutex::new(None);

/// One mesh on a block, and how it turns about the block's middle.
struct Part {
    mesh: Vec<Mesh>,
    /// The axis and the degrees a tick.
    spin: Option<(glam::Vec3, f64)>,
}

fn parse_part(json: &Value) -> Part {
    let spin = json["r"].as_array().and_then(|r| {
        let axis = *[glam::Vec3::X, glam::Vec3::Y, glam::Vec3::Z].get(r.first()?.as_u64()? as usize)?;
        Some((axis, r.get(1)?.as_f64()?))
    });
    Part {
        mesh: parse_meshes(&Value::Array(vec![json.clone()])),
        spin,
    }
}

impl Game<'_> {
    /// The server half, every other tick: the mods' block entities near the players, drawn by
    /// their renderers, sent when that changed.
    pub(in crate::game) fn tick_java121_block_renders(&mut self) {
        if self.remote.is_some() || !self.ticks.is_multiple_of(2) {
            return;
        }
        let Some(host) = self.lan.as_ref() else {
            return;
        };
        let players: Vec<[f64; 3]> = host
            .hub
            .guests
            .iter()
            .filter(|g| host.hub.here(g))
            .map(|g| g.position)
            .collect();
        if players.is_empty() {
            return;
        }
        let registry = self.pack.assets.registry;
        let mut near: Vec<(i64, [i32; 3])> = self
            .world
            .block_entities
            .iter()
            .filter(|(_, e)| matches!(e, horizon_client::containers::BlockEntity::Mod(_)))
            .filter(|((x, y, z), _)| {
                super::owns_state(registry, self.world.block(*x, *y, *z))
            })
            .filter_map(|(&(x, y, z), _)| {
                let d = players
                    .iter()
                    .map(|p| {
                        let (dx, dz) = (i64::from(x) - p[0] as i64, i64::from(z) - p[2] as i64);
                        dx * dx + dz * dz
                    })
                    .min()?;
                (d <= i64::from(RANGE * RANGE)).then_some((d, [x, y, z]))
            })
            .collect();
        near.sort_unstable();
        near.truncate(MOST);
        let positions: Vec<i32> = near.iter().flat_map(|(_, p)| *p).collect();
        let dimension = self.dim.id().to_owned();
        let drawn = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let world = Level121(super::super::java_mods_120::Level(self));
            match runtime.render_block_entities(&world, &dimension, &positions) {
                Ok(drawn) => drawn,
                Err(e) => {
                    tick_failed_once(&e);
                    return;
                }
            }
        };
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        let here = host.hub.config.dimension.clone();
        let conns: Vec<u32> = host
            .hub
            .guests
            .iter()
            .filter(|g| g.placed && g.dimension == here)
            .map(|g| g.conn)
            .collect();
        let message = {
            let mut sent = SENT.lock().unwrap_or_else(|e| e.into_inner());
            let sent = sent.get_or_insert_with(HashMap::new).entry(dimension).or_default();
            let now = self.ticks;
            let full = sent.conns != conns || now.saturating_sub(sent.at) >= RESEND_EVERY;
            let mut blocks = HashMap::new();
            let mut changed = String::new();
            for (key, meshes) in drawn.lines().filter_map(|l| l.split_once('\t')) {
                let mut hasher = std::collections::hash_map::DefaultHasher::new();
                meshes.hash(&mut hasher);
                let hash = hasher.finish();
                if full || sent.blocks.get(key) != Some(&hash) {
                    let _ = write!(changed, ",\"{key}\":{meshes}");
                }
                blocks.insert(key.to_owned(), hash);
            }
            if !full {
                for key in sent.blocks.keys().filter(|k| !blocks.contains_key(*k)) {
                    let _ = write!(changed, ",\"{key}\":null");
                }
            }
            sent.blocks = blocks;
            sent.conns.clone_from(&conns);
            if full {
                sent.at = now;
            } else if changed.is_empty() {
                return;
            }
            format!("{{\"full\":{full}{changed}}}")
        };
        for conn in conns {
            host.hub.send_to(
                conn,
                &horizon_protocol::packets::play::Clientbound::CustomPayload(CustomPayload {
                    channel: CHANNEL.into(),
                    data: message.clone().into_bytes(),
                }),
            );
        }
    }

    /// The window: what the server's block entities look like now, in place of the last.
    pub(in crate::game) fn remote_java121_block_renders(&mut self, data: &[u8]) {
        let Ok(Value::Object(json)) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let mut window = WINDOW.lock().unwrap_or_else(|e| e.into_inner());
        let window = window.get_or_insert_with(HashMap::new);
        if json.get("full") == Some(&Value::Bool(true)) {
            window.clear();
        }
        for (key, meshes) in &json {
            let mut parts = key.split(',').filter_map(|p| p.parse::<i32>().ok());
            let (Some(x), Some(y), Some(z)) = (parts.next(), parts.next(), parts.next()) else {
                continue;
            };
            match meshes.as_array() {
                Some(meshes) => {
                    window.insert([x, y, z], meshes.iter().map(parse_part).collect());
                }
                None => {
                    window.remove(&[x, y, z]);
                }
            }
        }
    }

    /// The window's entity pass: each block's meshes on it, lit by the light in its block.
    pub(in crate::game) fn java121_block_render_geometry(
        &self,
        camera: glam::DVec3,
        out: &mut Vec<Vertex>,
    ) {
        let window = WINDOW.lock().unwrap_or_else(|e| e.into_inner());
        let Some(window) = window.as_ref() else {
            return;
        };
        // The clock the turns are counted by: one for all, so meshing teeth stay meshed.
        let time = self.ticks as f64 + f64::from(self.frame_partial_ticks().0);
        for (pos, parts) in window {
            if !self.world.loaded(pos[0], pos[2]) {
                continue;
            }
            let corner = glam::DVec3::new(f64::from(pos[0]), f64::from(pos[1]), f64::from(pos[2]));
            let light = self.world.light(pos[0], pos[1], pos[2]);
            let start = out.len();
            let at = (corner - camera).as_vec3();
            for part in parts {
                let first = out.len();
                push_meshes(&self.gui.atlas, &part.mesh, at, light, out);
                if let Some((axis, speed)) = part.spin {
                    let angle = (speed * time).rem_euclid(360.0).to_radians() as f32;
                    turn(&mut out[first..], at + glam::Vec3::splat(0.5), glam::Quat::from_axis_angle(axis, angle));
                }
            }
            self.drop_unseen(out, start);
        }
    }
}

/// Turns vertices about `middle`, their normals with them.
fn turn(vertices: &mut [Vertex], middle: glam::Vec3, by: glam::Quat) {
    for v in vertices {
        v.pos = (middle + by * (glam::Vec3::from_array(v.pos) - middle)).to_array();
        let n = by * glam::Vec3::new(f32::from(v.normal[0]), f32::from(v.normal[1]), f32::from(v.normal[2]));
        v.normal = [n.x as i8, n.y as i8, n.z as i8, v.normal[3]];
    }
}
