//! Players on the 1.21.1 and 1.20.1 mods' entities (a seat, a train, a mount): the entity lives in the
//! runtime, which seats the player each tick from the keys they hold (`Riders121`); their game is
//! told the seat and sits there, as it does on the 26.3 bridge's (`java_entities.rs`).

use crate::game::Game;
use horizon_jvm_remote::riding::{Riding, Solid};
use horizon_protocol::packets::configuration::CustomPayload;
use horizon_protocol::packets::play::Clientbound as C;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Mutex;

/// Server to game, each tick someone rides and once after:
/// `{"ride": {id, p, jump, hp} | null, "riders": {player entity id: mob id}, "solids": [entity,
/// box, x0, y0, z0, x1, y1, z1, ...]}`; also while something of theirs to stand on is near. Or
/// alone, `{"carry": [dx, dy, dz]}`: a block moved the player.
pub(in crate::game) const CHANNEL: &str = "horizon:java121_riding";

/// What each runtime last told, by dimension and runtime: one message tells them all, and one more
/// ends it.
type Last = HashMap<(String, u8), (Vec<(String, Riding)>, Vec<Solid>)>;
static LAST: Mutex<Option<Last>> = Mutex::new(None);
/// [`Game::java121_seat_riders`]'s runtime for the 1.21.1 mods; the 1.20.1 ones' are after it.
pub(in crate::game) const MODS_121: u8 = 0;

/// `HORIZON_RIDING_DEBUG=1`: what machines do to the player, in the log.
pub(in crate::game) static DEBUG: std::sync::LazyLock<bool> =
    std::sync::LazyLock::new(|| std::env::var_os("HORIZON_RIDING_DEBUG").is_some());

impl Game<'_> {
    /// The entities ticked: who rides, told to the games here; who got off stands where the mods'
    /// code put them.
    pub(in crate::game) fn java121_seat_riders(
        &mut self,
        runtime: u8,
        riding: &[(String, Riding)],
        solids: &[Solid],
    ) {
        let dimension = self.dim.id().to_owned();
        let (riding, solids) = {
            let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
            let last = last.get_or_insert_with(HashMap::new);
            let before = last.insert(
                (dimension.clone(), runtime),
                (riding.to_vec(), solids.to_vec()),
            );
            if riding.is_empty()
                && solids.is_empty()
                && before.is_none_or(|(r, s)| r.is_empty() && s.is_empty())
            {
                return;
            }
            let here = || {
                last.iter()
                    .filter(|((d, _), _)| *d == dimension)
                    .map(|(_, told)| told)
            };
            let riding: Vec<_> = here().flat_map(|(r, _)| r.iter().cloned()).collect();
            let solids: Vec<_> = here().flat_map(|(_, s)| s.iter().copied()).collect();
            // Off once.
            for ((d, _), (r, _)) in last.iter_mut() {
                if *d == dimension {
                    r.retain(|(_, r)| matches!(r, Riding::On { .. }));
                }
            }
            (riding, solids)
        };
        self.java121_hold_standing(&dimension, &solids);
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        let here: Vec<(u32, i32, String)> = host
            .hub
            .guests
            .iter()
            .filter(|g| g.placed && host.hub.here(g))
            .map(|g| {
                (
                    g.conn,
                    g.entity_id,
                    super::super::java_mods_120::uuid_string(g.uuid),
                )
            })
            .collect();
        let of = |uuid: &str| riding.iter().find(|(id, _)| id == uuid).map(|(_, r)| r);
        let riders: serde_json::Map<String, Value> = here
            .iter()
            .filter_map(|(_, entity, uuid)| match of(uuid) {
                Some(Riding::On { id, .. }) => Some((entity.to_string(), json!(id))),
                _ => None,
            })
            .collect();
        let solids: Vec<f64> = solids
            .iter()
            .flat_map(|(which, b)| {
                which
                    .iter()
                    .map(|&w| f64::from(w))
                    .chain(b.iter().map(|v| (v * 1e6).round() / 1e6))
                    .collect::<Vec<_>>()
            })
            .collect();
        for (conn, _, uuid) in &here {
            let ride = match of(uuid) {
                Some(Riding::On { id, p, jump, hp }) => {
                    json!({"id": id, "p": p, "jump": jump, "hp": hp})
                }
                _ => Value::Null,
            };
            host.hub.send_to(
                *conn,
                &C::CustomPayload(CustomPayload {
                    channel: CHANNEL.into(),
                    data: json!({"ride": ride, "riders": riders, "solids": solids})
                        .to_string()
                        .into_bytes(),
                }),
            );
        }
        for (conn, _, uuid) in here {
            if let Some(&Riding::Off { off: [x, y, z] }) = of(&uuid) {
                self.as_guest(conn, |g| {
                    if let Some(p) = g.player.as_mut() {
                        p.position = horizon_core::geometry::Vec3::new(x, y, z);
                        p.fall_distance = 0.0;
                        p.teleported = true;
                    }
                });
            }
        }
    }

    /// Where Horizon's mobs and items are that may stand on the mods' entities at `theirs`.
    pub(in crate::game) fn java121_may_stand(&self, theirs: &[(i32, [f64; 3])]) -> Vec<[f64; 3]> {
        /// A contraption reaches this far from where its entity is.
        const REACH: f64 = 40.0;
        const MOST: usize = 256;
        if theirs.is_empty() {
            return Vec::new();
        }
        let near = |p: &[f64; 3]| {
            theirs
                .iter()
                .any(|(_, t)| (0..3).all(|i| (t[i] - p[i]).abs() < REACH))
        };
        let at = |p: &horizon_core::geometry::Vec3| [p.x, p.y, p.z];
        let items = self.dropped.iter().map(|d| at(&d.position));
        let mobs = self
            .mobs
            .iter()
            .filter(|m| !m.removed)
            .map(|m| at(&m.position));
        items.chain(mobs).filter(near).take(MOST).collect()
    }

    /// Mobs and items on the moving blocks stay on them and go where they go, as players do.
    fn java121_hold_standing(&mut self, dimension: &str, solids: &[Solid]) {
        let now: HashMap<[i32; 2], [f64; 6]> = solids.iter().copied().collect();
        let mut standing = STANDING.lock().unwrap_or_else(|e| e.into_inner());
        let last = standing
            .get_or_insert_with(HashMap::new)
            .entry(dimension.to_owned())
            .or_default();
        let mut feet = HashMap::new();
        // The moving blocks became blocks again, on the grid: whoever stood on them stands on those.
        if last.boxes.keys().any(|which| !now.contains_key(which)) {
            let put = |at: [f64; 3], half: f64| {
                left_by(at, half, &last.boxes, &now)
                    .then(|| self.java121_put_on_blocks(at, half))
                    .flatten()
            };
            let at = |p: &horizon_core::geometry::Vec3| [p.x, p.y, p.z];
            let mobs: Vec<Option<f64>> = (self.mobs.iter())
                .map(|m| {
                    if m.removed {
                        None
                    } else {
                        put(at(&m.position), m.kind.width / 2.0)
                    }
                })
                .collect();
            let items: Vec<Option<f64>> = self
                .dropped
                .iter()
                .map(|d| put(at(&d.position), 0.125))
                .collect();
            for (m, y) in self.mobs.iter_mut().zip(mobs) {
                if let Some(y) = y {
                    m.position.y = y;
                    m.velocity.y = 0.0;
                    m.on_ground = true;
                    m.fall_distance = 0.0;
                }
            }
            for (d, y) in self.dropped.iter_mut().zip(items) {
                if let Some(y) = y {
                    d.position.y = y;
                    d.velocity.y = 0.0;
                    d.on_ground = true;
                }
            }
        }
        if !now.is_empty() {
            for m in self.mobs.iter_mut().filter(|m| !m.removed) {
                let at = [m.position.x, m.position.y, m.position.z];
                let before = last.feet.get(&m.id).copied().unwrap_or(at[1]);
                let held = held(
                    at,
                    before,
                    m.velocity.y,
                    [m.kind.width / 2.0, SLACK],
                    &last.boxes,
                    &now,
                );
                if let Some([x, y, z]) = held {
                    m.position = horizon_core::geometry::Vec3::new(x, y, z);
                    m.velocity.y = 0.0;
                    m.on_ground = true;
                    m.fall_distance = 0.0;
                }
                feet.insert(m.id, m.position.y);
            }
            for d in self.dropped.iter_mut() {
                let at = [d.position.x, d.position.y, d.position.z];
                let before = last.feet.get(&d.id).copied().unwrap_or(at[1]);
                if let Some([x, y, z]) =
                    held(at, before, d.velocity.y, [0.125, SLACK], &last.boxes, &now)
                {
                    d.position = horizon_core::geometry::Vec3::new(x, y, z);
                    d.velocity.y = 0.0;
                    d.on_ground = true;
                }
                feet.insert(d.id, d.position.y);
            }
        }
        last.boxes = now;
        last.feet = feet;
    }

    /// The top of the block someone at `at` is in, no more than one up.
    fn java121_put_on_blocks(&self, at: [f64; 3], half: f64) -> Option<f64> {
        use horizon_core::geometry::Axis;
        let y = at[1].floor() as i32;
        let column = |v: f64| (v - half).floor() as i32..=(v + half).floor() as i32;
        let world = self.mob_world_base(&[]);
        column(at[0])
            .flat_map(|x| column(at[2]).map(move |z| (x, z)))
            .flat_map(|(x, z)| world.block_collision_boxes(x, y, z))
            .filter(|b| {
                b.min(Axis::X) < at[0] + half
                    && b.max(Axis::X) > at[0] - half
                    && b.min(Axis::Z) < at[2] + half
                    && b.max(Axis::Z) > at[2] - half
                    && b.min(Axis::Y) <= at[1]
                    && b.max(Axis::Y) > at[1]
            })
            .map(|b| b.max(Axis::Y))
            .max_by(f64::total_cmp)
    }

    /// The mods' blocks moved these players (a belt under them): their games do.
    pub(in crate::game) fn java121_carry_players(&mut self, carried: &[(String, [f64; 3])]) {
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        for (uuid, by) in carried {
            let conn = host
                .hub
                .guests
                .iter()
                .find(|g| super::super::java_mods_120::uuid_string(g.uuid) == *uuid)
                .map(|g| g.conn);
            if let Some(conn) = conn {
                host.hub.send_to(
                    conn,
                    &C::CustomPayload(CustomPayload {
                        channel: CHANNEL.into(),
                        data: json!({"carry": by}).to_string().into_bytes(),
                    }),
                );
            }
        }
    }

    /// The blocks that let this player alone through (a crushing wheel's gap, for whom it crushes): for the server, which
    /// checks their moves, and for their own game.
    pub(in crate::game) fn java121_let_player(&mut self, conn: u32, open: &[[f64; 6]]) {
        if *DEBUG {
            log::info!("riding: let through {open:?}");
        }
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        host.hub.update_guest(conn, |g| {
            // (More than it takes: none, rather than the last ones for ever.)
            if g.collision_exclusions.set(open).is_err() {
                g.collision_exclusions.clear();
            }
            if let Some(body) = g.motion.as_deref_mut() {
                body.collision_exclusions.clone_from(&g.collision_exclusions);
            }
        });
        host.hub.send_to(
            conn,
            &C::CustomPayload(CustomPayload {
                channel: CHANNEL.into(),
                data: json!({"through": open}).to_string().into_bytes(),
            }),
        );
    }

    /// A machine pushed a player: their game adds it to how they move.
    pub(in crate::game) fn java121_push_player(&mut self, conn: u32, push: [f64; 3]) {
        if *DEBUG {
            log::info!("riding: push {push:?}");
        }
        if let Some(host) = self.lan.as_mut() {
            host.hub.send_to(
                conn,
                &C::CustomPayload(CustomPayload {
                    channel: CHANNEL.into(),
                    data: json!({"push": push}).to_string().into_bytes(),
                }),
            );
        }
    }

    /// The game: what its player and the others ride now, and what they may stand on.
    #[cfg(feature = "java-mods")]
    pub(in crate::game) fn remote_java121_riding(&mut self, data: &[u8]) {
        #[derive(serde::Deserialize)]
        struct Told {
            ride: Option<super::super::java_entities::Ride>,
            #[serde(default)]
            riders: HashMap<u32, u32>,
            /// Alone: how far a block under them moved this game's player.
            carry: Option<[f64; 3]>,
            /// Alone: what a machine added to its motion.
            push: Option<[f64; 3]>,
            /// Alone: the blocks that let this game's player through, and stop others.
            through: Option<Vec<[f64; 6]>>,
            #[serde(default)]
            solids: Vec<f64>,
        }
        let Ok(told) = serde_json::from_slice::<Told>(data) else {
            return;
        };
        if let Some(open) = told.through {
            if let Some(player) = self.player.as_mut()
                && player.collision_exclusions.set(&open).is_err()
            {
                player.collision_exclusions.clear();
            }
            return;
        }
        if let Some(by) = told.push {
            let mut solids = SOLIDS.lock().unwrap_or_else(|e| e.into_inner());
            let push = &mut solids.get_or_insert_with(Solids::default).push;
            for i in 0..3 {
                push[i] += by[i];
            }
            return;
        }
        if let Some(by) = told.carry {
            let inside = self.java121_on_a_block();
            let mut solids = SOLIDS.lock().unwrap_or_else(|e| e.into_inner());
            let solids = solids.get_or_insert_with(Solids::default);
            // Word of a belt they got off since: too late.
            if solids.belt_on && !inside && self.ticks.saturating_sub(solids.belt_at) < 20 {
                return;
            }
            solids.belt_on = inside;
            // A server tick's step, which is a tick's speed: this game goes on with it by itself, twenty times a second, as
            // Java's does, and doesn't wait for each word.
            let since = self.ticks.saturating_sub(solids.belt_at);
            let going = self.ticks <= solids.belt_until;
            for i in 0..3 {
                solids.belt[i] = if going { (solids.belt[i] + by[i]) / 2.0 } else { by[i] };
            }
            solids.belt_until = self.ticks + since.clamp(1, 5) + 1;
            solids.belt_at = self.ticks;
            return;
        }
        let riding = told.ride.is_some();
        self.java.entities.ride_121 = told.ride;
        self.java.entities.riders_121 = told.riders;
        self.java_seat_other_riders();
        let now: HashMap<[i32; 2], [f64; 6]> = told
            .solids
            .chunks_exact(8)
            .map(|b| {
                (
                    [b[0] as i32, b[1] as i32],
                    [b[2], b[3], b[4], b[5], b[6], b[7]],
                )
            })
            .collect();
        let mut solids = SOLIDS.lock().unwrap_or_else(|e| e.into_inner());
        let solids = solids.get_or_insert_with(Solids::default);
        if let Some(p) = self.player.as_ref().filter(|_| !riding) {
            let at: [f64; 3] = [p.position.x, p.position.y, p.position.z];
            let at = std::array::from_fn(|i| at[i] + solids.carry[i]);
            let moved = carried(at, [0.3, 1.8], &solids.now, &now);
            for i in 0..3 {
                solids.carry[i] += moved[i];
            }
            if left_by(at, 0.3, &solids.now, &now)
                && let Some(y) = self.java121_put_on_blocks(at, 0.3)
            {
                solids.carry[1] += y - at[1];
            }
        }
        // Items go along between the server's own word of where they are. This game ticks them by
        // itself, so they may have fallen for a few ticks since the last word.
        const FALLEN: f64 = 0.4;
        let left = solids.now.keys().any(|which| !now.contains_key(which));
        let blocks: Vec<Option<f64>> = (self.dropped.iter())
            .map(|d| {
                let at = [d.position.x, d.position.y, d.position.z];
                let on = left && left_by(at, 0.125, &solids.now, &now);
                on.then(|| self.java121_put_on_blocks(at, 0.125)).flatten()
            })
            .collect();
        if left || !now.is_empty() {
            for (d, on) in self.dropped.iter_mut().zip(blocks) {
                let at = [d.position.x, d.position.y, d.position.z];
                let held = || held(at, at[1], d.velocity.y, [0.125, FALLEN], &solids.now, &now);
                if let Some([x, y, z]) = on.map(|y| [at[0], y, at[2]]).or_else(held) {
                    d.position = horizon_core::geometry::Vec3::new(x, y, z);
                    d.velocity.y = 0.0;
                    d.on_ground = true;
                }
            }
        }
        solids.now = now;
    }

    /// What machines added to this game's player's motion since the last tick.
    pub(in crate::game) fn java121_take_push(&mut self) -> horizon_core::geometry::Vec3 {
        let [x, y, z] = SOLIDS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_mut()
            .map_or([0.0; 3], |s| std::mem::take(&mut s.push));
        horizon_core::geometry::Vec3::new(x, y, z)
    }

    /// Whether this game's player is in the space of one of the mods' blocks, as `Entity.checkInsideBlocks` asks, or has
    /// one right under their middle (`Entity.blockPosition().below()`): on the block at a belt's end, the belt still
    /// takes them until their middle has left it, and no farther.
    fn java121_on_a_block(&self) -> bool {
        let Some(p) = self.player.as_ref() else {
            return false;
        };
        let registry = self.pack.assets.registry;
        let cells = |lo: f64, hi: f64| (lo + 1.0e-7).floor() as i32..=(hi - 1.0e-7).floor() as i32;
        let at = p.position;
        let theirs = |x: i32, y: i32, z: i32| super::owns_state(registry, self.world.block(x, y, z));
        theirs(at.x.floor() as i32, at.y.floor() as i32 - 1, at.z.floor() as i32)
            || cells(at.x - 0.3, at.x + 0.3).any(|x| {
                cells(at.z - 0.3, at.z + 0.3).any(|z| cells(at.y, at.y + 1.8).any(|y| theirs(x, y, z)))
            })
    }

    /// How far what this game's player stands on took them since the last tick (a lift, a train), and how far a block
    /// moves them this tick (a belt): the second is a move like any other, that a wall stops.
    pub(in crate::game) fn java121_take_carry(&mut self) -> [horizon_core::geometry::Vec3; 2] {
        let ticks = self.ticks;
        let inside = self.java121_on_a_block();
        SOLIDS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_mut()
            .map_or([[0.0; 3]; 2], |s| {
                // A block that moves who is in it (a belt, lower than a whole block) lets go of who steps up out of it.
                if s.belt_on && !inside {
                    s.belt_until = 0;
                }
                let now = if ticks <= s.belt_until { s.belt } else { [0.0; 3] };
                [std::mem::take(&mut s.carry), now]
            })
            .map(|[x, y, z]| horizon_core::geometry::Vec3::new(x, y, z))
    }

    /// Moves this game's player as the block they are in does (`Entity.move`, as Create's belts call it): stopped by
    /// walls, up a step, or they were put into the wall beside a belt and the server took them back tick after tick.
    pub(in crate::game) fn java121_belt(&mut self, by: horizon_core::geometry::Vec3) -> horizon_client::Result<()> {
        let entities = self.player_entity_collisions();
        let Some(player) = self.player.as_mut() else {
            return Ok(());
        };
        if player.spectator || player.flying {
            return Ok(());
        }
        // They stand on it, whatever its own steps say: that is what lets them up one.
        player.ground.on_ground = true;
        horizon_client::motion::MotionWorld {
            entities: &entities,
            player,
            scene: &mut self.world,
            assets: &self.pack.assets,
            collision_binding: self.collision,
            resources: self.motion,
            health: &self.health_resources,
            loop_context: &self.loop_context,
            damage_hooks: &self.damage_hooks,
            tag_items: None,
            block_registries: None,
        }
        .lid_push(horizon_world::entity_move::MoverType::SelfMovement, by)
    }

    /// The boxes of the mods' entities this game's player may bump into.
    pub(in crate::game) fn java121_solids(&self) -> Vec<horizon_core::geometry::Aabb> {
        SOLIDS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .flat_map(|s| s.now.values())
            .map(|b| {
                horizon_core::geometry::Aabb::new(
                    horizon_core::geometry::Vec3::new(b[0], b[1], b[2]),
                    horizon_core::geometry::Vec3::new(b[3], b[4], b[5]),
                )
            })
            .collect()
    }
}

/// The game's: the boxes as last told, and how far they took the player since its last tick.
#[derive(Default)]
struct Solids {
    now: HashMap<[i32; 2], [f64; 6]>,
    carry: [f64; 3],
    /// How far a block moves them a tick (a belt), until which tick when nothing more is heard, and when it was told.
    belt: [f64; 3],
    belt_until: u64,
    /// Whether they were in or on a block of the mods' as it moved them.
    belt_on: bool,
    belt_at: u64,
    /// What a machine added to their motion (a fan).
    push: [f64; 3],
}

static SOLIDS: Mutex<Option<Solids>> = Mutex::new(None);

/// Where each runtime's code changed blocks since its entities were last asked for. Blocks that
/// begin to move turn into an entity: it is asked for at once, not at the next idle look.
static BORN: Mutex<Vec<(u8, [f64; 3])>> = Mutex::new(Vec::new());

/// The code of `runtime` changed the blocks at `at`.
pub(in crate::game) fn blocks_changed(runtime: u8, at: impl Iterator<Item = [i32; 3]>) {
    const KEPT: usize = 64;
    let mut born = BORN.lock().unwrap_or_else(|e| e.into_inner());
    let room = KEPT.saturating_sub(born.len());
    born.extend(at.take(room).map(|p| (runtime, p.map(f64::from))));
}

pub(in crate::game) fn may_be_born(runtime: u8) -> bool {
    BORN.lock()
        .unwrap_or_else(|e| e.into_inner())
        .iter()
        .any(|(r, _)| *r == runtime)
}

/// Those places, once, as [`Game::java121_may_stand`] takes them.
pub(in crate::game) fn take_born(runtime: u8) -> Vec<(i32, [f64; 3])> {
    let mut born = BORN.lock().unwrap_or_else(|e| e.into_inner());
    let theirs = born
        .iter()
        .filter(|(r, _)| *r == runtime)
        .map(|(_, p)| (0, *p))
        .collect();
    born.retain(|(r, _)| *r != runtime);
    theirs
}

/// The server's: the boxes and the mobs' and items' feet after the last tick, by dimension.
#[derive(Default)]
struct Standing {
    boxes: HashMap<[i32; 2], [f64; 6]>,
    feet: HashMap<u32, f64>,
}

static STANDING: Mutex<Option<HashMap<String, Standing>>> = Mutex::new(None);

/// How far under a box's top one still stands on it.
const SLACK: f64 = 0.05;

/// Where a mob or an item at `at` (`half` as wide, its feet at `before` a tick ago, `rising` so
/// fast) is held (from `slack` below their tops) by the boxes going from `was` to `now`: on the highest it was over and came down
/// on, moved as that moved. None where none holds it, or it jumps.
fn held(
    at: [f64; 3],
    before: f64,
    rising: f64,
    [half, slack]: [f64; 2],
    was: &HashMap<[i32; 2], [f64; 6]>,
    now: &HashMap<[i32; 2], [f64; 6]>,
) -> Option<[f64; 3]> {
    /// A box that wasn't there was a block a tick or two ago: they fell this far meanwhile.
    const NEW: f64 = 0.5;
    if rising > 0.0 {
        return None;
    }
    now.iter()
        .filter_map(|(which, b)| {
            let (old, slack) = was.get(which).map_or((b, NEW), |old| (old, slack));
            let step = |i: usize| ((b[i] + b[i + 3]) - (old[i] + old[i + 3])) / 2.0;
            let to = [at[0] + step(0), b[4], at[2] + step(2)];
            let over = to[0] + half > b[0]
                && to[0] - half < b[3]
                && to[2] + half > b[2]
                && to[2] - half < b[5];
            (over && before >= old[4] - slack && at[1] <= b[4].max(old[4]) + 0.05).then_some(to)
        })
        .max_by(|a, b| a[1].total_cmp(&b[1]))
}

/// Whether what someone at `at` stood on, of `was`, is gone from `now` with all it had there.
fn left_by(
    at: [f64; 3],
    half: f64,
    was: &HashMap<[i32; 2], [f64; 6]>,
    now: &HashMap<[i32; 2], [f64; 6]>,
) -> bool {
    was.iter().any(|(which, b)| {
        !now.contains_key(which)
            && at[0] + half > b[0]
            && at[0] - half < b[3]
            && at[2] + half > b[2]
            && at[2] - half < b[5]
            && (at[1] - b[4]).abs() < 0.4
    })
}

/// How far the boxes, moving from `before` to `now`, take someone at `feet` (`half` as wide,
/// `tall`): with the one they stand on, or out of the way of one that came into them.
fn carried(
    feet: [f64; 3],
    [half, tall]: [f64; 2],
    before: &HashMap<[i32; 2], [f64; 6]>,
    now: &HashMap<[i32; 2], [f64; 6]>,
) -> [f64; 3] {
    const EDGE: f64 = 1.0e-4;
    let beside = |b: &[f64; 6]| {
        feet[0] + half > b[0] + EDGE
            && feet[0] - half < b[3] - EDGE
            && feet[2] + half > b[2] + EDGE
            && feet[2] - half < b[5] - EDGE
    };
    let inside = |b: &[f64; 6]| beside(b) && feet[1] < b[4] - EDGE && feet[1] + tall > b[1] + EDGE;
    let step = |was: &[f64; 6], is: &[f64; 6]| -> [f64; 3] {
        std::array::from_fn(|i| ((is[i] + is[i + 3]) - (was[i] + was[i + 3])) / 2.0)
    };
    // The one most of them stands on.
    let under = before
        .iter()
        .filter(|(_, b)| beside(b) && (feet[1] - b[4]).abs() < 0.08)
        .filter_map(|(which, was)| now.get(which).map(|is| (was, is)))
        .min_by(|(a, _), (b, _)| {
            let far = |b: &[f64; 6]| {
                ((b[0] + b[3]) / 2.0 - feet[0]).abs() + ((b[2] + b[5]) / 2.0 - feet[2]).abs()
            };
            far(a).total_cmp(&far(b))
        });
    if let Some((was, is)) = under {
        let mut by = step(was, is);
        // On its top as it is now, whatever its shape did meanwhile.
        by[1] = is[4] - feet[1];
        return by;
    }
    let mut by = [0.0f64; 3];
    for (which, is) in now.iter().filter(|(_, b)| inside(b)) {
        let Some(was) = before.get(which).filter(|was| !inside(was)) else {
            continue;
        };
        let moved = step(was, is);
        let axis = (0..3)
            .max_by(|&a, &b| moved[a].abs().total_cmp(&moved[b].abs()))
            .unwrap_or(1);
        let (low, high) = if axis == 1 {
            (feet[1], feet[1] + tall)
        } else {
            (feet[axis] - half, feet[axis] + half)
        };
        let out = if moved[axis] > 0.0 {
            is[axis + 3] - low
        } else {
            is[axis] - high
        };
        if out.abs() > by[axis].abs() {
            by[axis] = out;
        }
    }
    by
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(b: [f64; 6]) -> HashMap<[i32; 2], [f64; 6]> {
        HashMap::from([([7, 1], b)])
    }

    #[test]
    fn a_platform_that_became_blocks_leaves_who_stood_on_it_and_not_who_was_beside() {
        let was = at([0.0, 126.5, 0.0, 1.0, 127.5, 1.0]);
        let gone = HashMap::new();
        assert!(left_by([0.5, 127.5, 0.5], 0.3, &was, &gone));
        assert!(!left_by([0.5, 127.5, 0.5], 0.3, &was, &was));
        assert!(!left_by([3.0, 127.5, 0.5], 0.3, &was, &gone));
        assert!(!left_by([0.5, 129.0, 0.5], 0.3, &was, &gone));
    }

    #[test]
    fn a_rising_platform_carries_who_stands_on_it_and_nobody_beside_it() {
        let (was, is) = (
            at([0.0, 64.0, 0.0, 1.0, 65.0, 1.0]),
            at([0.1, 64.2, 0.0, 1.1, 65.2, 1.0]),
        );
        let by = carried([0.5, 65.0, 0.5], [0.3, 1.8], &was, &is);
        assert!(
            (by[0] - 0.1).abs() < 1e-9 && (by[1] - 0.2).abs() < 1e-9 && by[2].abs() < 1e-9,
            "{by:?}"
        );
        assert_eq!(carried([3.0, 65.0, 0.5], [0.3, 1.8], &was, &is), [0.0; 3]);
        assert_eq!(
            carried([0.5, 66.0, 0.5], [0.3, 1.8], &was, &is),
            [0.0; 3],
            "in the air above it"
        );
    }

    #[test]
    fn a_platform_holds_what_comes_down_on_it_and_takes_it_along() {
        let (was, is) = (
            at([0.0, 64.0, 0.0, 1.0, 65.0, 1.0]),
            at([0.1, 64.2, 0.0, 1.1, 65.2, 1.0]),
        );
        let on = held([0.5, 64.92, 0.5], 65.0, -0.08, [0.125, SLACK], &was, &is).unwrap();
        assert!(
            (on[0] - 0.6).abs() < 1e-9 && on[1] == 65.2 && on[2] == 0.5,
            "{on:?}"
        );
        assert_eq!(
            held([0.5, 64.5, 0.5], 64.5, -0.08, [0.125, SLACK], &was, &is),
            None,
            "it was under the top"
        );
        assert_eq!(
            held([0.5, 65.4, 0.5], 65.0, 0.42, [0.125, SLACK], &was, &is),
            None,
            "it jumps"
        );
        assert_eq!(
            held([3.0, 64.9, 0.5], 65.0, -0.08, [0.125, SLACK], &was, &is),
            None,
            "beside it"
        );
    }

    #[test]
    fn a_block_moving_into_someone_pushes_them_ahead_of_it() {
        let (was, is) = (
            at([0.0, 64.0, 0.0, 1.0, 65.0, 1.0]),
            at([0.5, 64.0, 0.0, 1.5, 65.0, 1.0]),
        );
        let by = carried([1.4, 64.0, 0.5], [0.3, 1.8], &was, &is);
        assert!(
            (by[0] - 0.4).abs() < 1e-9 && by[1] == 0.0 && by[2] == 0.0,
            "{by:?}"
        );
    }
}
