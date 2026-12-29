//! The 1.21.1 mods' blocks whose look is their code (the 1.20.1 module's counterpart): a model a
//! mod makes per position (Supplementaries' blackboard and signs). The runtime bakes the client's
//! models and says which states those are; the server half renders each such block again when its
//! state or block entity changed (the runtime's `renderBlock`: the mod's own model through
//! Indigo), and the window's mesher draws the quads at that position (`mesher::set_code_model`).
//! Only where this process runs the mods.

use super::{Level121, RUNTIME};
use horizon_jvm_remote::mirror120::{CodeQuad, World120};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

/// How often the server half looks for blocks to draw again: every half second.
const EVERY: u64 = 10;

#[derive(Default)]
struct Server {
    states: Option<HashSet<u32>>,
    /// By dimension on a dedicated server, whose levels take turns; the game's own window has one at a time, and is
    /// told all of the next as it changes ("").
    drawn: HashMap<String, HashMap<[i32; 3], Drew>>,
}

/// What a block was when it was drawn.
#[derive(Clone, Copy, PartialEq)]
struct Drew {
    state: u32,
    /// Its block entity's revision: the same, and what it holds needs no look.
    revision: Option<u64>,
    /// What it held, hashed.
    held: u64,
}

static SERVER: Mutex<Option<Server>> = Mutex::new(None);

/// By block state id: the mods' own states, once listed.
static THEIRS: std::sync::OnceLock<Vec<bool>> = std::sync::OnceLock::new();
/// Where a command put a block, and its state: the mods' own, or any until those are known (the
/// first seconds in a world, while their runtime starts).
static PLACED: Mutex<Vec<([i32; 3], u32)>> = Mutex::new(Vec::new());

/// A command put `state` at `pos`: a mod's block with a block entity needs it to tick and
/// draw, and only their side can make it.
pub(super) fn placed(pos: [i32; 3], state: u32) {
    if THEIRS.get().is_none_or(|s| s.get(state as usize) == Some(&true)) {
        let mut placed = PLACED.lock().unwrap_or_else(|e| e.into_inner());
        if placed.len() < 1 << 17 {
            placed.push((pos, state));
        }
    }
}

/// The data a command gave the blocks in [`PLACED`], as SNBT.
static PLACED_DATA: Mutex<Vec<([i32; 3], String)>> = Mutex::new(Vec::new());

pub(super) fn placed_data(pos: [i32; 3], snbt: String) {
    if PLACED.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(at, _)| *at == pos) {
        let mut data = PLACED_DATA.lock().unwrap_or_else(|e| e.into_inner());
        data.retain(|(at, _)| *at != pos);
        data.push((pos, snbt));
    }
}

/// Of each of `placed`, the data it was given ("" for none).
pub(super) fn take_placed_data(placed: &[[i32; 3]]) -> Vec<String> {
    let data = std::mem::take(&mut *PLACED_DATA.lock().unwrap_or_else(|e| e.into_inner()));
    placed
        .iter()
        .map(|pos| data.iter().find(|(at, _)| at == pos).map(|(_, snbt)| snbt.clone()).unwrap_or_default())
        .collect()
}

/// The mods' blocks put down since the last call; none while which are theirs isn't known.
pub(super) fn take_placed() -> Vec<[i32; 3]> {
    let Some(theirs) = THEIRS.get() else {
        return Vec::new();
    };
    std::mem::take(&mut *PLACED.lock().unwrap_or_else(|e| e.into_inner()))
        .into_iter()
        .filter(|(_, state)| theirs.get(*state as usize) == Some(&true))
        .map(|(pos, _)| pos)
        .collect()
}

/// The states drawn by code as the runtime said them while it started ([`learn`]).
static LEARNED: Mutex<Option<Vec<String>>> = Mutex::new(None);

/// Asks which of their states their code draws, before the game's thread has the runtime: it takes a while.
pub(super) fn learn(runtime: &mut horizon_jvm_remote::boot121::Runtime121) {
    *LEARNED.lock().unwrap_or_else(|e| e.into_inner()) = runtime.drawn_by_code().ok();
}

/// Whether `state` is one of the 1.21.1 mods' (false until those are known).
pub(super) fn theirs(state: u32) -> bool {
    THEIRS.get().is_some_and(|s| s.get(state as usize) == Some(&true))
}

/// A block was set: look on the next tick.
static SOON: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

pub(super) fn soon() {
    SOON.store(true, std::sync::atomic::Ordering::Relaxed);
}

/// Drawn by the server half, for the window: a position's quads, or `None` (gone).
use super::super::java_mods_120::drawn_sent::{Drawn, DrawnSent};
static SENT: DrawnSent = DrawnSent::new(1);
/// Sections to mesh again after a model drawn by code came in: (section, ticks left).
static REMESH: std::sync::Mutex<Vec<((i32, i32, i32), u8)>> = std::sync::Mutex::new(Vec::new());

/// How often in a row each block drew nothing.
static EMPTY: Mutex<Option<HashMap<[i32; 3], u8>>> = Mutex::new(None);

static PENDING: Mutex<Vec<Drawn>> = Mutex::new(Vec::new());

impl super::super::Game<'_> {
    /// The server half: the blocks drawn by code whose state or block entity changed since they
    /// were drawn, drawn again; those gone, said gone.
    pub(in crate::game) fn tick_java121_drawn(&mut self) {
        if self.remote.is_some() {
            return;
        }
        let whole = self.ticks.is_multiple_of(EVERY);
        if !whole && (!self.ticks.is_multiple_of(3) || !SOON.swap(false, std::sync::atomic::Ordering::Relaxed)) {
            return;
        }
        let mut guard = SERVER.lock().unwrap_or_else(|e| e.into_inner());
        let server = guard.get_or_insert_with(Server::default);
        if server.states.is_none() {
            let names = {
                let Ok(mut runtime) = RUNTIME.try_lock() else {
                    return;
                };
                let Some(runtime) = runtime.as_mut() else {
                    return;
                };
                let learned = LEARNED.lock().unwrap_or_else(|e| e.into_inner()).take();
                match learned.map_or_else(|| runtime.drawn_by_code(), Ok) {
                    Ok(theirs) => theirs,
                    Err(e) => {
                        log::warn!("1.21.1 mods: the blocks their code draws can't be listed: {e}");
                        Vec::new()
                    }
                }
            };
            let registry = self.pack.assets.registry;
            let ids: HashSet<u32> = names
                .iter()
                .filter_map(|n| {
                    super::super::render_control::parse_state(registry, n)
                        .ok()
                        .map(|s| s.0)
                })
                .collect();
            log::info!("1.21.1 mods: {} block state(s) drawn by their code", ids.len());
            let list: Vec<u32> = ids.iter().copied().collect();
            horizon_client::mesher::set_drawn_by_code(&list);
            SENT.set_states(&list);
            let _ = THEIRS.set(
                (0..registry.len() as u32)
                    .map(|id| super::owns_state(registry, horizon_world::registry::BlockStateId(id)))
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
            .entry(if self.is_dedicated_server() { dimension.clone() } else { String::new() })
            .or_default();
        let here: Vec<[i32; 3]> = self
            .world
            .block_entities
            .mods_near(0.0, 0.0, f64::INFINITY)
            .map(|&(x, y, z)| [x, y, z])
            .filter(|&[x, y, z]| states.contains(&self.world.block(x, y, z).0))
            .collect();
        let level = Level121(super::super::java_mods_120::Level(self));
        let mut changed = Vec::new();
        for pos in &here {
            let [x, y, z] = *pos;
            let state = self.world.block(x, y, z).0;
            let revision = self.world.block_entities.revision(&(x, y, z));
            let before = level_drawn.get(pos).copied();
            // The same to the revision; or in another tick than the half second's, when a machine at work has only
            // what it holds changed (each tick, all of a factory's were written out to be compared).
            if before.is_some_and(|b| b.state == state && (b.revision == revision || !whole)) {
                continue;
            }
            let key = {
                use std::hash::{Hash, Hasher};
                let mut h = std::collections::hash_map::DefaultHasher::new();
                level.block_entity(&dimension, x, y, z).hash(&mut h);
                Drew { state, revision, held: h.finish() }
            };
            if before.is_some_and(|b| b.state == state && b.held == key.held) {
                level_drawn.insert(*pos, key);
            } else {
                // The runtime whose block it is draws it (both 1.21.1 runtimes may run).
                let name = super::super::java_mods_120::state_name(
                    self.pack.assets.registry,
                    self.world.block(x, y, z),
                );
                changed.push((*pos, key, name));
            }
        }
        let there: HashSet<[i32; 3]> = here.iter().copied().collect();
        let gone: Vec<[i32; 3]> = level_drawn
            .keys()
            .filter(|p| !there.contains(*p))
            .copied()
            .collect();
        let mut out = Vec::new();
        let mut outcomes = Vec::new();
        EMPTY.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default();
        for pos in gone {
            level_drawn.remove(&pos);
            out.push((pos, None));
        }
        // A busy runtime draws them next time; the blocks gone are taken out all the same.
        if let Ok(mut runtime) = RUNTIME.try_lock()
            && let Some(runtime) = runtime.as_mut()
        {
            for (pos, key, name) in changed {
                level_drawn.insert(pos, key);
                runtime.for_id(&name);
                match runtime.render_block_in_world(&level, &dimension, pos) {
                    // Nothing drawn (its block entity not there yet): asked again next time.
                    Ok((quads, outcome)) => {
                        outcomes.push(outcome);
                        // (Then it stays so until it changes: asked every tick for ever, some are never anything.)
                        let tries = EMPTY.lock().unwrap_or_else(|e| e.into_inner()).as_mut().map_or(0, |e| {
                            let tries = e.entry(pos).or_insert(0u8);
                            *tries = if quads.is_empty() { tries.saturating_add(1) } else { 0 };
                            *tries
                        });
                        if quads.is_empty() {
                            if tries < 20 {
                                level_drawn.remove(&pos);
                            }
                        } else {
                            out.push((pos, Some(quads)));
                        }
                    }
                    Err(e) => log::warn!("1.21.1 mods: the block at {pos:?} didn't draw: {e}"),
                }
            }
        }
        self.send_drawn_by_code(&SENT, &out);
        if !out.is_empty() && !self.is_dedicated_server() {
            PENDING
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .extend(out);
        }
        drop(guard);
        for outcome in &outcomes {
            self.apply_java121(&dimension, outcome);
        }
    }

    /// A joined player's window: what the server's mods drew.
    pub(in crate::game) fn remote_java121_drawn(&mut self, data: &[u8]) {
        let drawn = self.take_drawn_by_code(&SENT, data);
        PENDING.lock().unwrap_or_else(|e| e.into_inner()).extend(drawn);
    }

    /// The window: the blocks drawn by code since, into the mesher, their sections meshed again.
    pub(in crate::game) fn java121_drawn_models(&mut self) {
        let min_y = self.world.layout().min_y();
        // A section meshed while its model was on the way (its block came first) has it left
        // out: such sections are meshed again a few ticks on, and later once more.
        {
            let mut again = REMESH.lock().unwrap_or_else(|e| e.into_inner());
            again.retain_mut(|(section, ticks)| {
                *ticks -= 1;
                if matches!(*ticks, 0 | 10) {
                    self.world.dirty_sections.insert(*section);
                }
                *ticks > 0
            });
        }
        let drawn = std::mem::take(&mut *PENDING.lock().unwrap_or_else(|e| e.into_inner()));
        if drawn.is_empty() {
            return;
        }
        let mut again = REMESH.lock().unwrap_or_else(|e| e.into_inner());
        for (pos, quads) in drawn {
            let model = quads.map(|q| self.baked_from_121_code(&q));
            horizon_client::mesher::set_code_model(pos, model);
            let [x, y, z] = pos;
            let section = (x >> 4, (y - min_y) >> 4, z >> 4);
            self.world.dirty_sections.insert(section);
            if !again.iter().any(|(s, _)| *s == section) {
                again.push((section, 14));
            }
        }
    }

    /// The quads a mod's code drew, as the mesher's model: each quad on the sprite it names
    /// (the missing texture when the block atlas lacks it), its colour when not white.
    fn baked_from_121_code(&self, quads: &[CodeQuad]) -> horizon_client::models::catalog::BakedModel {
        use horizon_assets::bake::ModelQuad;
        use horizon_client::models::catalog::{BakedFace, BakedModel};
        let layers = &self.pack.render.sprite_layers;
        let missing = layers.get("minecraft:missingno").copied().unwrap_or(0);
        let faces = quads
            .iter()
            .map(|q| {
                let positions = q.corners.map(|c| [c[0], c[1], c[2]]);
                let layer = layers.get(&q.sprite).copied().unwrap_or_else(|| {
                    super::super::java_mods_120::drawn::moved_sprite(layers, &q.sprite).unwrap_or(missing)
                });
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

