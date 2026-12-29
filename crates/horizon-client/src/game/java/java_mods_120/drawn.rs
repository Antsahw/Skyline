//! The 1.20.1 mods' blocks whose look is their code (phase 7): a model a mod makes per
//! position (LibMultipart's container, whose parts are in its block entity: Wired Redstone's
//! cables). The runtime bakes the client's models and says which states those are; the server
//! half renders each such block again when its state or block entity changed (the runtime's
//! `renderBlock`: the mod's own model through Indigo), and the window's mesher draws the quads
//! at that position (`mesher::set_code_model`). Only where this process runs the mods (single
//! player, a LAN host's own window), as the 26.3 bridge's mods' fluids.

use super::{Level, runtime, wait_for_runtime};
use horizon_jvm_remote::mirror120::{CodeQuad, World120};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

/// How often the server half looks for blocks to draw again: every half second.
const EVERY: u64 = 10;

/// The server half's view: the states drawn by code (by Horizon's ids; `None` before the
/// runtime said), and what each position was last drawn from.
#[derive(Default)]
struct Server {
    states: Option<HashSet<u32>>,
    /// By dimension on a dedicated server, whose levels take turns; the game's own window has one at a time, and is
    /// told all of the next as it changes ("").
    drawn: HashMap<String, HashMap<[i32; 3], u64>>,
}

static SERVER: Mutex<Option<Server>> = Mutex::new(None);

/// By block state id: the mods' own states, once listed.
static THEIRS: std::sync::OnceLock<Vec<bool>> = std::sync::OnceLock::new();
/// Where a command put one of them.
static PLACED: Mutex<Vec<[i32; 3]>> = Mutex::new(Vec::new());

/// A command put `state` at `pos`: a mod's block with a block entity needs it to tick and
/// draw, and only their side can make it.
pub(super) fn placed(pos: [i32; 3], state: u32) {
    if THEIRS
        .get()
        .is_some_and(|s| s.get(state as usize) == Some(&true))
    {
        put_back(pos);
    }
}

/// `pos` waits for its block entity (again, when the runtime was busy).
pub(super) fn put_back(pos: [i32; 3]) {
    let mut placed = PLACED.lock().unwrap_or_else(|e| e.into_inner());
    if placed.len() < 1 << 15 {
        placed.push(pos);
    }
}

/// Whether `state` is one of the 1.20.1 mods' (false until those are known).
pub(super) fn theirs(state: u32) -> bool {
    THEIRS
        .get()
        .is_some_and(|s| s.get(state as usize) == Some(&true))
}

/// The data a command gave the blocks in [`PLACED`], as SNBT.
static PLACED_DATA: Mutex<Vec<([i32; 3], String)>> = Mutex::new(Vec::new());

pub(super) fn placed_data(pos: [i32; 3], snbt: String) {
    if PLACED
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .contains(&pos)
    {
        let mut data = PLACED_DATA.lock().unwrap_or_else(|e| e.into_inner());
        data.retain(|(at, _)| *at != pos);
        data.push((pos, snbt));
    }
}

/// The data `pos` was given, once ("" for none).
pub(super) fn take_placed_data(pos: [i32; 3]) -> String {
    let mut data = PLACED_DATA.lock().unwrap_or_else(|e| e.into_inner());
    data.iter()
        .position(|(at, _)| *at == pos)
        .map(|i| data.swap_remove(i).1)
        .unwrap_or_default()
}

pub(super) fn take_placed() -> Vec<[i32; 3]> {
    std::mem::take(&mut *PLACED.lock().unwrap_or_else(|e| e.into_inner()))
}

/// Drawn by the server half, for the window: a position's quads, or `None` (gone).
use super::drawn_sent::{Drawn, DrawnSent};
static SENT: DrawnSent = DrawnSent::new(0);
static PENDING: Mutex<Vec<Drawn>> = Mutex::new(Vec::new());

impl super::super::Game<'_> {
    /// The server half: the blocks drawn by code whose state or block entity changed since
    /// they were drawn, drawn again; those gone, said gone.
    pub(in crate::game) fn tick_java120_drawn(&mut self) {
        if self.remote.is_some() || !self.ticks.is_multiple_of(EVERY) {
            return;
        }
        let mut guard = SERVER.lock().unwrap_or_else(|e| e.into_inner());
        let server = guard.get_or_insert_with(Server::default);
        if server.states.is_none() {
            // Every runtime's.
            let mut names = Vec::new();
            for loader in super::loaders() {
                let _route = super::route(loader);
                let Ok(mut runtime) = runtime().try_lock() else {
                    return;
                };
                let Some(runtime) = runtime.as_mut() else {
                    return;
                };
                match runtime.drawn_by_code() {
                    Ok(theirs) => names.extend(theirs),
                    Err(e) => {
                        log::warn!("1.20.1 mods: the blocks their code draws can't be listed: {e}")
                    }
                }
            }
            let registry = self.pack.assets.registry;
            let ids: HashSet<u32> = names
                .iter()
                .filter_map(|n| {
                    super::super::render_control::parse_state(
                        registry,
                        &super::worldgen::state_from_120(n),
                    )
                    .ok()
                    .map(|s| s.0)
                })
                .collect();
            log::info!(
                "1.20.1 mods: {} block state(s) drawn by their code",
                ids.len()
            );
            let list: Vec<u32> = ids.iter().copied().collect();
            horizon_client::mesher::set_drawn_by_code(&list);
            SENT.set_states(&list);
            let _ = THEIRS.set(
                (0..registry.len() as u32)
                    .map(|id| {
                        registry
                            .state(horizon_world::registry::BlockStateId(id))
                            .is_some_and(|s| super::owner(s.name.as_str()).is_some())
                    })
                    .collect(),
            );
            server.states = Some(ids);
        }
        let states = server.states.as_ref().expect("set above");
        if states.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let level_drawn = server
            .drawn
            .entry(if self.is_dedicated_server() {
                dimension.clone()
            } else {
                String::new()
            })
            .or_default();
        let here: Vec<[i32; 3]> = self
            .world
            .block_entities
            .mods_near(0.0, 0.0, f64::INFINITY)
            .map(|&(x, y, z)| [x, y, z])
            .filter(|&[x, y, z]| states.contains(&self.world.block(x, y, z).0))
            .collect();
        let level = Level(self);
        let mut changed = Vec::new();
        for pos in &here {
            let [x, y, z] = *pos;
            let key = {
                use std::hash::{Hash, Hasher};
                let mut h = std::collections::hash_map::DefaultHasher::new();
                self.world.block(x, y, z).0.hash(&mut h);
                level.block_entity(&dimension, x, y, z).hash(&mut h);
                h.finish()
            };
            if level_drawn.get(pos) != Some(&key) {
                changed.push((*pos, key));
            }
        }
        let gone: Vec<[i32; 3]> = level_drawn
            .keys()
            .filter(|p| !here.contains(p))
            .copied()
            .collect();
        let mut out = Vec::new();
        for pos in gone {
            level_drawn.remove(&pos);
            out.push((pos, None));
        }
        for loader in super::loaders() {
            let mine: Vec<_> = changed
                .iter()
                .filter(|(pos, _)| self.java120_owner_at(*pos) == Some(loader))
                .cloned()
                .collect();
            if mine.is_empty() {
                continue;
            }
            let _route = super::route(loader);
            let Some(mut runtime) = wait_for_runtime() else {
                return;
            };
            let Some(runtime) = runtime.as_mut() else {
                return;
            };
            for (pos, key) in mine {
                match runtime.render_block(&level, &dimension, pos) {
                    Ok(quads) => {
                        level_drawn.insert(pos, key);
                        out.push((pos, Some(quads)));
                    }
                    Err(e) => {
                        level_drawn.insert(pos, key);
                        log::warn!("1.20.1 mods: the block at {pos:?} didn't draw: {e}");
                    }
                }
            }
        }
        self.send_drawn_by_code(&SENT, &out);
        if !out.is_empty() && !self.is_dedicated_server() {
            let quads: usize = out
                .iter()
                .filter_map(|(_, q)| q.as_ref().map(Vec::len))
                .sum();
            log::debug!(
                "1.20.1 mods: {} block(s) drawn by their code again ({quads} quads)",
                out.len()
            );
            if quads == 0 && out.iter().any(|(_, q)| q.is_some()) {
                log::info!("1.20.1 mods: a block drawn by its code drew nothing: {out:?}");
            }
            PENDING
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .extend(out);
        }
    }

    /// A joined player's window: what the server's mods drew.
    pub(in crate::game) fn remote_java120_drawn(&mut self, data: &[u8]) {
        let drawn = self.take_drawn_by_code(&SENT, data);
        PENDING
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .extend(drawn);
    }

    /// The window: the blocks drawn by code since, into the mesher, their sections meshed again.
    pub(in crate::game) fn java120_drawn_models(&mut self) {
        let drawn = std::mem::take(&mut *PENDING.lock().unwrap_or_else(|e| e.into_inner()));
        if drawn.is_empty() {
            return;
        }
        let min_y = self.world.layout().min_y();
        for (pos, quads) in drawn {
            let model = quads.map(|q| self.baked_from_code(&q));
            horizon_client::mesher::set_code_model(pos, model);
            let [x, y, z] = pos;
            self.world
                .dirty_sections
                .insert((x >> 4, (y - min_y) >> 4, z >> 4));
        }
    }

    /// The quads a mod's code drew, as the mesher's model: each quad on the sprite it names
    /// (the missing texture when the block atlas lacks it), its colour when not white.
    fn baked_from_code(&self, quads: &[CodeQuad]) -> horizon_client::models::catalog::BakedModel {
        use horizon_assets::bake::ModelQuad;
        use horizon_client::models::catalog::{BakedFace, BakedModel};
        let layers = &self.pack.render.sprite_layers;
        let missing = layers.get("minecraft:missingno").copied().unwrap_or(0);
        let faces = quads
            .iter()
            .map(|q| {
                let positions = q.corners.map(|c| [c[0], c[1], c[2]]);
                let layer = layers
                    .get(&q.sprite)
                    .copied()
                    .unwrap_or_else(|| moved_sprite(layers, &q.sprite).unwrap_or(missing));
                let mut uv = q.corners.map(|c| [c[3], c[4]]);
                let layer = horizon_client::sprites::loaded_piece(layers, &q.sprite, &mut uv).unwrap_or(layer);
                let color = q.colors[0];
                BakedFace::new(
                    ModelQuad {
                        positions,
                        uv,
                        facing: facing(&positions),
                        cull: None,
                        material: horizon_assets::model::Material {
                            sprite: q.sprite.clone(),
                            force_translucent: false,
                        },
                        tint_index: -1,
                        shade_direction_override: None,
                        light_emission: 0,
                        light: [0, 0],
                        color: (color != 0xffff_ffff).then_some(color as i32),
                        ambient_occlusion: None,
                        render_type: None,
                        shade: true,
                    },
                    layer,
                    false,
                    self.pack
                        .render
                        .translucent_layers
                        .get(layer as usize)
                        .copied()
                        .unwrap_or(false),
                    None,
                )
            })
            .collect();
        BakedModel {
            ambient_occlusion: true,
            particle: None,
            faces,
            cube: None,
        }
    }
}

/// The side a quad faces: its normal's largest axis.
fn facing(p: &[[f32; 3]; 4]) -> horizon_assets::model::Direction {
    use horizon_assets::model::Direction as D;
    let a = [p[1][0] - p[0][0], p[1][1] - p[0][1], p[1][2] - p[0][2]];
    let b = [p[2][0] - p[0][0], p[2][1] - p[0][1], p[2][2] - p[0][2]];
    let n = [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ];
    let (ax, ay, az) = (n[0].abs(), n[1].abs(), n[2].abs());
    if ay >= ax && ay >= az {
        if n[1] >= 0.0 { D::Up } else { D::Down }
    } else if ax >= az {
        if n[0] >= 0.0 { D::East } else { D::West }
    } else if n[2] >= 0.0 {
        D::South
    } else {
        D::North
    }
}

#[cfg(test)]
mod tests {
    use horizon_assets::model::Direction as D;

    /// A quad's corners in vanilla's order (counter-clockwise seen from outside) face out.
    #[test]
    fn a_quad_faces_where_its_corners_turn() {
        let up = [
            [0.0, 0.1, 0.0],
            [0.0, 0.1, 1.0],
            [1.0, 0.1, 1.0],
            [1.0, 0.1, 0.0],
        ];
        assert_eq!(super::facing(&up), D::Up);
        let down = [
            [0.0, 0.0, 1.0],
            [0.0, 0.0, 0.0],
            [1.0, 0.0, 0.0],
            [1.0, 0.0, 1.0],
        ];
        assert_eq!(super::facing(&down), D::Down);
        let north = [
            [1.0, 1.0, 0.0],
            [1.0, 0.0, 0.0],
            [0.0, 0.0, 0.0],
            [0.0, 1.0, 0.0],
        ];
        assert_eq!(super::facing(&north), D::North);
    }
}

/// The layer of a picture the block atlas hasn't under its name: one of vanilla's that 26.3 has no
/// more, kept beside the mods' own ([`super::mobs::old_picture`]).
pub(in crate::game) fn moved_sprite(
    layers: &std::collections::BTreeMap<String, u32>,
    name: &str,
) -> Option<u32> {
    let kept = super::mobs::old_picture(name).and_then(|now| layers.get(&now).copied());
    if kept.is_none() {
        unknown_sprite(name);
    }
    kept
}

/// A picture a mod's renderer (a mob's, a block entity's) draws with that isn't packed: said once
/// a picture, as nothing is seen of it.
pub(in crate::game) fn unknown_picture(name: &str) {
    if say_once(name) {
        log::warn!(
            "Java mods: the picture {name}, which their renderers draw with, isn't known: left out"
        );
    }
}

/// Whether `name` hasn't been said yet.
fn say_once(name: &str) -> bool {
    static SAID: std::sync::Mutex<std::collections::BTreeSet<String>> =
        std::sync::Mutex::new(std::collections::BTreeSet::new());
    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
    !said.contains(name) && said.insert(name.to_owned())
}

/// A picture a mod's code draws from that the block atlas hasn't: said once a picture.
fn unknown_sprite(name: &str) {
    if say_once(name) {
        log::warn!("Java mods: the block atlas has no {name}, which their code draws with");
    }
}
