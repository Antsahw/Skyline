//! The mods' block entity renderers (phase 7b): what a mod draws on its block in code, a cutting
//! board's item, a skillet's food, a tank's fluid. The server half asks the runtime to draw the
//! mods' block entities near its players (`Runtime120::render_block_entities`: each by its own
//! renderer, through the client's baked models) and sends the players what changed on the
//! runtime's channel; the window draws those quads on their blocks. What only turns (Create's
//! shafts and cogs) comes once with its axis and speed, and the window turns it every frame. The
//! 1.21.1 mods' are sent and drawn by the same code (`Shown`).

use super::super::Game;
use super::mobs::{Mesh, lerp_meshes, parse_meshes, push_meshes};
use super::{Level, runtime, tick_failed_once};
use horizon_client::mesher::Vertex;
use horizon_protocol::packets::configuration::CustomPayload;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::Mutex;

/// Server to game, what changed: `{"x,y,z": [{"tex", "o", "r", "v"}...] or null, gone}`, and
/// `"full": true` when it is everything.
pub(in crate::game) const CHANNEL: &str = "horizon:java120_block_renders";

/// How far from a player (horizontally, in blocks) a block entity is drawn.
const RANGE: i32 = 64;
/// At most this many are drawn: the nearest first.
const MOST: usize = 1024;
/// How far, and how many, when all in sight are asked for, now and then ([`Game::block_entities_shown`]): what a mod draws
/// without that limit (Create's belts and shafts) is seen as far as its blocks.
const FAR: i32 = 176;
const MOST_FAR: usize = 6144;
/// Most bytes of blocks one message carries: a payload over 1 MiB is refused whole, and a few
/// large wheels pass that.
const MESSAGE: usize = 900_000;
/// Everything is sent again this often anyway (in ticks).
const RESEND_EVERY: u64 = 1200;

/// What one bridge's mods draw on their blocks: as last sent, and as the window has it.
pub(in crate::game) struct Shown {
    channel: &'static str,
    /// The server half: what was last sent, per dimension.
    sent: Mutex<Option<HashMap<String, Sent>>>,
    /// The window: the meshes drawn on each block.
    window: Mutex<Option<HashMap<[i32; 3], Vec<Part>>>>,
}

impl Shown {
    pub(in crate::game) const fn new(channel: &'static str) -> Self {
        Self {
            channel,
            sent: Mutex::new(None),
            window: Mutex::new(None),
        }
    }
}

static SHOWN: Shown = Shown::new(CHANNEL);
/// Some far off weren't drawn yet: there was no time.
static MORE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

#[derive(Default)]
struct Sent {
    /// Each block's meshes, as the runtime wrote them.
    blocks: HashMap<String, String>,
    /// Who was sent them: a player who joined since gets everything.
    conns: Vec<u32>,
    at: u64,
}

/// One mesh on a block, and how it turns about the block's middle.
struct Part {
    mesh: Vec<Mesh>,
    /// The axis, the degrees a tick, and the tick it turns from (0: Create's shared clock).
    spin: Option<(glam::Vec3, f64, f64)>,
    /// Its texture slides: along u or v, how far a tick, how far until it starts over, how far on it is at tick 0.
    scroll: Option<(usize, f64, f64, f64)>,
    /// How it looked when this came, and the ticks to move from that to `mesh`: what isn't
    /// turned here (a door sliding, a press) comes every few ticks and moves smoothly between.
    from: Option<(Vec<Mesh>, f64)>,
    /// The tick it came.
    at: f64,
    /// Its vertices ready to draw ([`baked`]), a mesh after the other: the atlas they are for, and the vertices.
    ready: Option<(Vec<Option<[u32; 4]>>, Vec<Vertex>, [f32; 2])>,
    /// As the graphics card poses it by itself, for a part that turns or slides ([`posed`]); None once found not to go there.
    posed: Option<(u64, Vec<horizon_client::gfx::entity_skin::SkinVertex>, u32)>,
    /// How far from the block's middle it reaches, however it turns.
    reach: f32,
}

/// Most ticks a part takes to move to how it was last sent.
const GLIDE: f64 = 5.0;

impl Part {
    /// Has its vertices ready ([`baked`]), made anew only when the atlas is another. False while a picture of it isn't known.
    fn prepare(&mut self, atlas: &horizon_client::hud::HudAtlas) -> bool {
        let now = || self.mesh.iter().map(|m| super::mobs::sprite_at(atlas, m));
        if !self.ready.as_ref().is_some_and(|(of, _, _)| of.iter().copied().eq(now())) {
            let of: Vec<_> = now().collect();
            let mut all = Vec::new();
            let mut wide = [0.0; 2];
            for m in &self.mesh {
                if let Some((vertices, size)) = super::mobs::baked(atlas, m) {
                    all.extend(vertices);
                    wide = size;
                }
            }
            self.ready = Some((of, all, wide));
        }
        (self.ready.as_ref()).is_some_and(|(of, _, _)| of.iter().all(Option::is_some))
    }

    /// How far its texture has slid at `time`, in the atlas (one mesh's: a sliding part has no other).
    fn slid(&self, time: f64) -> [f32; 2] {
        let (Some((axis, speed, length, on)), Some((_, _, wide))) = (self.scroll, self.ready.as_ref()) else {
            return [0.0; 2];
        };
        let mut by = ((on + speed * time).rem_euclid(length) - on) as f32;
        // Never out of its own picture into the next: it repeats at that length, so one round back shows the same.
        let along = self.mesh.iter().flat_map(|m| &m.vertices).map(|v| v[axis]);
        let (low, high) = along.fold((f32::MAX, f32::MIN), |(low, high), v| (low.min(v), high.max(v)));
        if high + by > 1.0005 {
            by -= length as f32;
        } else if low + by < -0.0005 {
            by += length as f32;
        }
        if axis == 3 { [by * wide[0], 0.0] } else { [0.0, by * wide[1]] }
    }

    /// How it looks at `time`, when it is still moving.
    fn moving(&self, time: f64) -> Option<Vec<Mesh>> {
        let (from, ticks) = self.from.as_ref()?;
        let t = (time - self.at) / ticks;
        // What jumped (or another part of the same size) is not a movement to show.
        let near = |a: &Mesh, b: &Mesh| {
            a.vertices
                .iter()
                .zip(&b.vertices)
                .all(|(a, b)| (0..3).all(|i| (a[i] - b[i]).abs() < 1.25))
        };
        if !from.iter().zip(&self.mesh).all(|(a, b)| near(a, b)) {
            return None;
        }
        (t < 1.0)
            .then(|| lerp_meshes(from, &self.mesh, t.max(0.0) as f32))
            .flatten()
    }

    /// This part, moving from how `before` looks at its own time.
    fn after(mut self, before: Option<&Part>) -> Self {
        if let Some(before) = before.filter(|b| b.spin.is_none() && self.spin.is_none() && b.scroll.is_none() && self.scroll.is_none()) {
            let from = before
                .moving(self.at)
                .unwrap_or_else(|| before.mesh.clone());
            // At rest until now: sent every other tick.
            let since = self.at - before.at;
            let ticks = if since > GLIDE { 2.0 } else { since.max(1.0) };
            self.from = Some((from, ticks));
        }
        self
    }
}

/// `received`: the tick now, which a part turning from how it was sent counts from.
fn parse_part(json: &Value, received: f64) -> Part {
    let spin = json["r"].as_array().and_then(|r| {
        let axis =
            *[glam::Vec3::X, glam::Vec3::Y, glam::Vec3::Z].get(r.first()?.as_u64()? as usize)?;
        Some((
            axis,
            r.get(1)?.as_f64()?,
            if r.get(2).is_some() { received } else { 0.0 },
        ))
    });
    let scroll = json["s"].as_array().and_then(|s| {
        let n = |i: usize| s.get(i)?.as_f64();
        Some((if n(0)? == 0.0 { 3 } else { 4 }, n(1)?, n(2).filter(|l| *l > 0.0)?, n(3)?))
    });
    let mesh = parse_meshes(&Value::Array(vec![json.clone()]));
    let reach = (mesh.iter().flat_map(|m| &m.vertices))
        .map(|v| glam::Vec3::new(v[0], v[1], v[2]).distance(glam::Vec3::splat(0.5)))
        .fold(0.0, f32::max);
    let posed = (spin.is_some() || scroll.is_some()).then(|| mesh.first()).flatten().filter(|_| mesh.len() == 1).and_then(super::mobs::posed);
    Part {
        mesh,
        posed,
        reach,
        spin,
        scroll,
        ready: None,
        from: None,
        at: received,
    }
}

impl Game<'_> {
    /// The server half, every other tick: the mods' block entities near the players, drawn by
    /// their renderers, sent when that changed.
    pub(in crate::game) fn tick_java120_block_renders(&mut self) {
        if self.remote.is_some() || !self.ticks.is_multiple_of(2) || !super::some_running() {
            return;
        }
        // Those far off now and then: they are kept as they were between. (At once while some there are not drawn at all yet.)
        let far = self.ticks.is_multiple_of(24) || MORE.swap(false, std::sync::atomic::Ordering::Relaxed);
        let Some(near) = self.block_entities_shown(|p| self.java120_owner_at(p).is_some(), far) else {
            return;
        };
        let asked = (!far).then(|| near.iter().copied().collect::<std::collections::HashSet<_>>());
        let dimension = self.dim.id().to_owned();
        // Each runtime draws its own mods' block entities.
        let mut all = String::new();
        for (loader, group) in self.java120_by_owner(&near) {
            let _route = super::route(loader);
            let positions: Vec<i32> = group.iter().flatten().copied().collect();
            let drawn = {
                let Ok(mut guard) = runtime().try_lock() else {
                    return;
                };
                let Some(runtime) = guard.as_mut() else {
                    return;
                };
                runtime.render_block_entities(&Level(self), &dimension, &positions)
            };
            match drawn {
                Ok((lines, left)) => {
                    all.push_str(&lines);
                    if !(left.set.is_empty()
                        && left.block_entities.is_empty()
                        && left.spawned.is_empty())
                    {
                        self.apply_java120(
                            &dimension,
                            &left.set,
                            &left.block_entities,
                            &left.spawned,
                        );
                    }
                }
                Err(e) => {
                    tick_failed_once(&e);
                    return;
                }
            }
        }
        if all.lines().any(|l| l == "!more") {
            MORE.store(true, std::sync::atomic::Ordering::Relaxed);
        }
        self.send_block_renders(&SHOWN, &dimension, &all, asked.as_ref());
    }

    pub(in crate::game) fn remote_java120_block_renders(&mut self, data: &[u8]) {
        self.take_block_renders(&SHOWN, data);
    }

    pub(in crate::game) fn java120_block_render_geometry(
        &self,
        camera: glam::DVec3,
        out: &mut Vec<Vertex>,
    ) {
        self.block_render_geometry(&SHOWN, camera, out);
    }

    /// The mods' block entities `owned` says yes to near the dimension's players, the nearest
    /// first; None when nobody is there.
    pub(in crate::game) fn block_entities_shown(
        &self,
        owned: impl Fn([i32; 3]) -> bool,
        far: bool,
    ) -> Option<Vec<[i32; 3]>> {
        let (range, most) = if far { (FAR, MOST_FAR) } else { (RANGE, MOST) };
        let Some(host) = self.lan.as_ref() else {
            return None;
        };
        let players: Vec<[f64; 3]> = host
            .hub
            .guests
            .iter()
            .filter(|g| host.hub.here(g))
            .map(|g| g.position)
            .collect();
        if players.is_empty() {
            return None;
        }
        let mut near: Vec<(i64, [i32; 3])> = self
            .world
            .block_entities
            .iter()
            .filter(|(_, e)| matches!(e, horizon_client::containers::BlockEntity::Mod(_)))
            .filter(|((x, y, z), _)| owned([*x, *y, *z]))
            .filter_map(|(&(x, y, z), _)| {
                let d = players
                    .iter()
                    .map(|p| {
                        let (dx, dz) = (i64::from(x) - p[0] as i64, i64::from(z) - p[2] as i64);
                        dx * dx + dz * dz
                    })
                    .min()?;
                (d <= i64::from(range * range)).then_some((d, [x, y, z]))
            })
            .collect();
        near.sort_unstable();
        near.truncate(most);
        Some(near.into_iter().map(|(_, p)| p).collect())
    }

    /// The server half: `drawn` (a line a block: `x,y,z`, a tab, its meshes) to the dimension's
    /// players, what changed since it was last sent.
    pub(in crate::game) fn send_block_renders(
        &mut self,
        shown: &Shown,
        dimension: &str,
        drawn: &str,
        asked: Option<&std::collections::HashSet<[i32; 3]>>,
    ) {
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
        let messages = {
            let mut sent = shown.sent.lock().unwrap_or_else(|e| e.into_inner());
            let sent = sent
                .get_or_insert_with(HashMap::new)
                .entry(dimension.to_owned())
                .or_default();
            let now = self.ticks;
            let full = sent.conns != conns || now.saturating_sub(sent.at) >= RESEND_EVERY;
            let mut blocks = HashMap::new();
            let mut changed: Vec<String> = Vec::new();
            for (key, meshes) in drawn.lines().filter_map(|l| l.split_once('\t')) {
                let had = sent.blocks.remove_entry(key);
                // "=": as it told last time. Not had here: it tells it in full again soon.
                let (key, meshes, same) = match (had, meshes) {
                    (Some((key, had)), "=") => (key, had, true),
                    (None, "=") => continue,
                    (Some((key, had)), now) => {
                        let same = had == now;
                        (key, if same { had } else { now.to_owned() }, same)
                    }
                    (None, now) => (key.to_owned(), now.to_owned(), false),
                };
                if full || !same {
                    changed.push(format!(",\"{key}\":{meshes}"));
                }
                blocks.insert(key, meshes);
            }
            // What is left of the last ones is drawn no more; those not asked for this time stay as they were.
            for (key, meshes) in std::mem::take(&mut sent.blocks) {
                let mut at = key.split(',').filter_map(|p| p.parse::<i32>().ok());
                let pos = [at.next(), at.next(), at.next()].map(Option::unwrap_or_default);
                if asked.is_some_and(|asked| !asked.contains(&pos)) {
                    if full {
                        changed.push(format!(",\"{key}\":{meshes}"));
                    }
                    blocks.insert(key, meshes);
                } else if !full {
                    changed.push(format!(",\"{key}\":null"));
                }
            }
            sent.blocks = blocks;
            sent.conns.clone_from(&conns);
            if full {
                sent.at = now;
            } else if changed.is_empty() {
                return;
            }
            messages(full, &changed)
        };
        for message in messages {
            for &conn in &conns {
                host.hub.send_to(
                    conn,
                    &horizon_protocol::packets::play::Clientbound::CustomPayload(CustomPayload {
                        channel: shown.channel.into(),
                        data: message.clone().into_bytes(),
                    }),
                );
            }
        }
    }

    /// The window: what the server's block entities look like now, in place of the last.
    pub(in crate::game) fn take_block_renders(&mut self, shown: &Shown, data: &[u8]) {
        let Ok(Value::Object(json)) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let mut window = shown.window.lock().unwrap_or_else(|e| e.into_inner());
        let window = window.get_or_insert_with(HashMap::new);
        let before = if json.get("full") == Some(&Value::Bool(true)) {
            std::mem::take(window)
        } else {
            HashMap::new()
        };
        let received = self.ticks as f64 + f64::from(self.frame_partial_ticks().0);
        for (key, meshes) in &json {
            let mut parts = key.split(',').filter_map(|p| p.parse::<i32>().ok());
            let (Some(x), Some(y), Some(z)) = (parts.next(), parts.next(), parts.next()) else {
                continue;
            };
            match meshes.as_array() {
                Some(meshes) => {
                    let old = window.remove(&[x, y, z]);
                    let old = old.as_ref().or_else(|| before.get(&[x, y, z]));
                    let parts = meshes
                        .iter()
                        .enumerate()
                        .map(|(i, m)| parse_part(m, received).after(old.and_then(|o| o.get(i))))
                        .collect();
                    window.insert([x, y, z], parts);
                }
                None => {
                    window.remove(&[x, y, z]);
                }
            }
        }
    }

    /// Whether there is no block at `pos`: air, or the water or lava a waterlogged one leaves.
    fn block_is_gone(&self, pos: [i32; 3]) -> bool {
        let state = self.world.block(pos[0], pos[1], pos[2]);
        self.world.is_air(state)
            || (self.pack.assets.registry.state(state))
                .is_some_and(|s| matches!(s.name.as_str(), "minecraft:water" | "minecraft:lava"))
    }

    /// The window's entity pass: each block's meshes on it, lit by the light in its block.
    pub(in crate::game) fn block_render_geometry(
        &self,
        shown: &Shown,
        camera: glam::DVec3,
        out: &mut Vec<Vertex>,
    ) {
        let mut window = shown.window.lock().unwrap_or_else(|e| e.into_inner());
        let Some(window) = window.as_mut() else {
            return;
        };
        // The clock the turns are counted by: one for all, so meshing teeth stay meshed.
        let time = self.ticks as f64 + f64::from(self.frame_partial_ticks().0);
        let mut jobs = Vec::new();
        // Turned by the graphics card where it poses mobs too; a shader pack's own passes read what is made here.
        let skins = !self.packs_read_entities()
            && self.renderer.as_ref().is_some_and(|r| r.skins_entities() && r.skinned_models().is_some());
        let mut posing = skins.then(|| (self.skin_models.borrow_mut(), self.skin_frame.borrow_mut()));
        for (pos, parts) in window {
            if !self.world.loaded(pos[0], pos[2]) {
                continue;
            }
            // Broken here already: the server's word that its parts are gone comes ticks later.
            if self.block_is_gone(*pos) {
                continue;
            }
            let corner = glam::DVec3::new(f64::from(pos[0]), f64::from(pos[1]), f64::from(pos[2]));
            let light = self.world.light(pos[0], pos[1], pos[2]);
            let at = (corner - camera).as_vec3();
            // Out of sight whichever way it is turned: not made at all.
            let reach = parts.iter().map(|p| p.reach).fold(0.0, f32::max) + if parts.iter().any(|p| p.from.is_some()) { 1.0 } else { 0.1 };
            let middle = at + glam::Vec3::splat(0.5);
            // Smaller than a pixel or two from here.
            if reach < middle.length() * 0.002 {
                continue;
            }
            let (lo, hi) = (middle - glam::Vec3::splat(reach), middle + glam::Vec3::splat(reach));
            let Some(sight) = self.sight(lo, hi) else {
                continue;
            };
            // Behind walls: a factory is mostly that.
            if !sight.rays && self.cull_entity_camera_bounds(lo, hi) {
                continue;
            }
            for part in parts {
                let first = out.len();
                let moves = part.from.is_some() && (time - part.at) < GLIDE;
                let turned = part.spin.map(|(axis, speed, since)| {
                    let angle = (speed * (time - since)).rem_euclid(360.0).to_radians() as f32;
                    glam::Quat::from_axis_angle(axis, angle)
                });
                let moving = part.moving(time);
                if moving.is_none() && part.prepare(&self.gui.atlas) {
                    let slid = part.slid(time);
                    if let (Some((models, frame)), Some((key, mesh, overlay)), Some((of, _, _))) = (posing.as_mut(), &part.posed, &part.ready)
                        && let Some(Some(rect)) = of.first()
                    {
                        use horizon_client::gfx::entity_skin::{SkinJob, SkinPart};
                        let half = glam::Vec3::splat(0.5);
                        let matrix = glam::Mat4::from_translation(at + half)
                            * glam::Mat4::from_quat(turned.unwrap_or(glam::Quat::IDENTITY))
                            * glam::Mat4::from_translation(-half);
                        let [u0, v0, u1, v1] = rect.map(f32::from_bits);
                        let (first, count) = models.mesh(*key, mesh, frame);
                        let job = SkinJob {
                            first,
                            count,
                            part: frame.parts.len() as u32,
                            dst: frame.vertices,
                            rect: [u0 + slid[0], v0 + slid[1], u1 + slid[0], v1 + slid[1]],
                            light: super::mobs::packed_light(light),
                            overlay: *overlay,
                            mode: SkinJob::MESH,
                            ..Default::default()
                        };
                        frame.jobs.push(job);
                        frame.parts.push(SkinPart { matrix: matrix.to_cols_array(), normal: [0.0; 9] });
                        frame.vertices += count;
                        continue;
                    }
                    if let Some((_, vertices, _)) = part.ready.as_ref().filter(|(_, v, _)| !v.is_empty()) {
                        if *COUNTING {
                            count(part.mesh.first().map_or("", |m| m.sprite()), vertices.len(), false);
                        }
                        jobs.push(Placed { vertices, at, light: super::mobs::packed_light(light), slid, turned });
                    }
                    continue;
                }
                push_meshes(&self.gui.atlas, moving.as_ref().unwrap_or(&part.mesh), at, light, out);
                if *COUNTING {
                    count(part.mesh.first().map_or("", |m| m.sprite()), out.len() - first, moves);
                }
                if let Some(turned) = turned {
                    turn(&mut out[first..], at + glam::Vec3::splat(0.5), turned);
                }
            }
        }
        drop(posing);
        place(jobs, out);
    }
}

/// A part's ready vertices and where they go.
struct Placed<'a> {
    vertices: &'a [Vertex],
    at: glam::Vec3,
    light: u32,
    slid: [f32; 2],
    turned: Option<glam::Quat>,
}

impl Placed<'_> {
    fn write(&self, out: &mut [Vertex]) {
        let half = glam::Vec3::splat(0.5);
        let turned = self.turned.map(glam::Mat3::from_quat);
        for (to, v) in out.iter_mut().zip(self.vertices) {
            *to = Vertex { uv: [v.uv[0] + self.slid[0], v.uv[1] + self.slid[1]], light: self.light, ..*v };
            let pos = glam::Vec3::from_array(v.pos);
            if let Some(by) = &turned {
                to.pos = (by * (pos - half) + half + self.at).to_array();
                let n = by * glam::Vec3::new(f32::from(v.normal[0]), f32::from(v.normal[1]), f32::from(v.normal[2]));
                to.normal = [n.x as i8, n.y as i8, n.z as i8, v.normal[3]];
            } else {
                to.pos = (pos + self.at).to_array();
            }
        }
    }
}

/// Writes `jobs` after what `out` has, over the frame's threads when they are many: a view of a hundred large wheels is
/// hundreds of thousands of vertices, every frame.
fn place(jobs: Vec<Placed<'_>>, out: &mut Vec<Vertex>) {
    /// As many vertices as are worth another thread.
    const SHARE: usize = 8192;
    let all: usize = jobs.iter().map(|j| j.vertices.len()).sum();
    let Some(any) = jobs.first().map(|j| j.vertices[0]) else {
        return;
    };
    let start = out.len();
    out.resize(start + all, any);
    let mut rest = &mut out[start..];
    let mut shares: Vec<Mutex<Vec<(Placed<'_>, &mut [Vertex])>>> = Vec::new();
    let (mut share, mut size) = (Vec::new(), 0);
    for job in jobs {
        let (here, after) = rest.split_at_mut(job.vertices.len());
        rest = after;
        size += here.len();
        share.push((job, here));
        if size >= SHARE {
            shares.push(Mutex::new(std::mem::take(&mut share)));
            size = 0;
        }
    }
    shares.push(Mutex::new(share));
    horizon_client::parallel::frame_pool(shares.len(), &|k| {
        for (job, to) in shares[k].lock().unwrap_or_else(|e| e.into_inner()).iter_mut() {
            job.write(to);
        }
    });
}

/// With `HORIZON_RUNTIME_TIMES`: which pictures' vertices are made each frame, and how many of them because they move.
static COUNTING: std::sync::LazyLock<bool> = std::sync::LazyLock::new(|| std::env::var_os("HORIZON_RUNTIME_TIMES").is_some());

fn count(name: &str, vertices: usize, moves: bool) {
    type Counts = (std::time::Instant, HashMap<String, [usize; 3]>);
    static COUNTS: Mutex<Option<Counts>> = Mutex::new(None);
    let mut all = COUNTS.lock().unwrap_or_else(|e| e.into_inner());
    let (since, by) = all.get_or_insert_with(|| (std::time::Instant::now(), HashMap::new()));
    if !by.contains_key(name) {
        by.insert(name.to_owned(), [0; 3]);
    }
    if let Some(one) = by.get_mut(name) {
        one[0] += vertices;
        one[1] += if moves { vertices } else { 0 };
        one[2] += 1;
    }
    if since.elapsed().as_secs() >= 5 {
        let mut list: Vec<_> = by.drain().collect();
        *since = std::time::Instant::now();
        list.sort_by_key(|(_, n)| std::cmp::Reverse(n[0]));
        for (name, [n, moving, parts]) in list.into_iter().take(12) {
            println!("drawn vertices: {:9} moving {:9} parts {:7} {name}", n / 5, moving / 5, parts / 5);
        }
    }
}

/// `changed` (`,"key":value` each) as messages of at most [`MESSAGE`] bytes of them; only the
/// first says `full`, or each would clear the ones before it.
fn messages(full: bool, changed: &[String]) -> Vec<String> {
    let mut out = Vec::new();
    let mut body = String::new();
    let mut first = full;
    for entry in changed {
        if !body.is_empty() && body.len() + entry.len() > MESSAGE {
            out.push(format!("{{\"full\":{first}{body}}}"));
            body.clear();
            first = false;
        }
        body.push_str(entry);
    }
    if !body.is_empty() || first {
        out.push(format!("{{\"full\":{first}{body}}}"));
    }
    out
}

/// Turns vertices about `middle`, their normals with them.
fn turn(vertices: &mut [Vertex], middle: glam::Vec3, by: glam::Quat) {
    for v in vertices {
        v.pos = (middle + by * (glam::Vec3::from_array(v.pos) - middle)).to_array();
        let n = by
            * glam::Vec3::new(
                f32::from(v.normal[0]),
                f32::from(v.normal[1]),
                f32::from(v.normal[2]),
            );
        v.normal = [n.x as i8, n.y as i8, n.z as i8, v.normal[3]];
    }
}
