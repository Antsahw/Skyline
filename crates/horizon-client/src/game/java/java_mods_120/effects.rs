//! What the 1.20.1 mods' code plays and shows in the world (phases 5f, 5g): sounds
//! (`ServerLevel.playSeededSound`, a client's `playLocalSound`) and particles
//! (`ServerLevel.sendParticles`, a client's `addParticle`, from the blocks' `animateTick`). The runtime hands
//! them over as they happen, during any call ([`World120::play_sound`],
//! [`World120::send_particles`]); they wait here, and the server's next tick sends them to the
//! players near, as Horizon's own native mods' sounds and particles go.
//!
//! [`World120::play_sound`]: horizon_jvm_remote::mirror120::World120::play_sound
//! [`World120::send_particles`]: horizon_jvm_remote::mirror120::World120::send_particles

use super::super::Game;
use super::super::creatures::NativeSound;
use super::super::lan_particles::QueuedParticle;
use horizon_client::particles::ParticleOptions;
use horizon_client_core::particle_type::ParticleType;
use horizon_jvm_remote::mirror120::{PlayedSound, SentParticles};
use std::sync::Mutex;

/// At most this many wait (a mod that plays a sound every tick from many blocks shouldn't grow
/// this without bound while the server is between ticks).
const MOST: usize = 1024;

static SOUNDS: Mutex<Vec<PlayedSound>> = Mutex::new(Vec::new());
static PARTICLES: Mutex<Vec<SentParticles>> = Mutex::new(Vec::new());
/// Vanilla mobs the runtime added: (dimension, 1.20.1 SNBT).
static ENTITIES: Mutex<Vec<(String, String)>> = Mutex::new(Vec::new());

/// What the runtime did to Horizon's entities, and by dimension; how far it moved players, by UUID.
static CHANGES: Mutex<Vec<(String, horizon_jvm_remote::mirror121::EntityChange)>> =
    Mutex::new(Vec::new());
#[cfg_attr(not(feature = "java-mods-121"), allow(dead_code))]
static CARRIED: Mutex<Vec<(String, [f64; 3])>> = Mutex::new(Vec::new());

pub(super) fn changed(dimension: &str, change: horizon_jvm_remote::mirror121::EntityChange) {
    CHANGES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .push((dimension.to_owned(), change));
}

pub(super) fn carried(player: &str, by: [f64; 3]) {
    CARRIED
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .push((player.to_owned(), by));
}

/// The cracks machines make in blocks: the dimension, who breaks, where, how far.
static CRACKS: Mutex<Vec<(String, i32, [i32; 3], i32)>> = Mutex::new(Vec::new());

pub(super) fn cracked(dimension: &str, by: i32, pos: [i32; 3], progress: i32) {
    CRACKS.lock().unwrap_or_else(|e| e.into_inner()).push((dimension.to_owned(), by, pos, progress));
}

/// The chunks the mods keep loaded, or let go of, since the last tick.
static FORCED: Mutex<Vec<(String, [i32; 2], bool)>> = Mutex::new(Vec::new());

pub(super) fn forced(dimension: &str, chunk: [i32; 2], on: bool) {
    FORCED
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .push((dimension.to_owned(), chunk, on));
}

impl super::super::Game<'_> {
    /// Those kept loaded as `/forceload` keeps one: saved with the world.
    fn java_forced_chunks(&mut self) {
        let asked = std::mem::take(&mut *FORCED.lock().unwrap_or_else(|e| e.into_inner()));
        for (dimension, [x, z], on) in asked {
            if dimension == self.dim.id() {
                self.streaming.set_forced_loaded(&mut self.world, x, z, on);
            } else if self
                .levels
                .force_parked_chunk(&dimension, x, z, on)
                .is_none()
            {
                log::warn!(
                    "Java mods: chunk {x} {z} of {dimension} can't be kept loaded: it isn't open"
                );
            }
        }
    }
}

/// A vanilla mob the runtime added, for the next tick.
pub(super) fn added(dimension: &str, snbt: &str) {
    let mut all = ENTITIES.lock().unwrap_or_else(|e| e.into_inner());
    if all.len() < MOST {
        all.push((dimension.to_owned(), snbt.to_owned()));
    }
}

/// A sound the runtime played, for the next tick.
pub(super) fn heard(sound: &PlayedSound) {
    let mut sounds = SOUNDS.lock().unwrap_or_else(|e| e.into_inner());
    if sounds.len() < MOST {
        sounds.push(sound.clone());
    }
}

/// Particles the runtime sent, for the next tick.
pub(super) fn seen(particles: &SentParticles) {
    let mut all = PARTICLES.lock().unwrap_or_else(|e| e.into_inner());
    if all.len() < MOST {
        all.push(particles.clone());
    }
}

/// Vanilla's string of particle options (`minecraft:block minecraft:stone`, `minecraft:dust
/// 1.0 0.0 0.0 1.0`) as Horizon's, and the block state of a block particle (1.20.1's name of
/// it, for the caller to make Horizon's). A mod's own type with no parameters goes by its name
/// (its sprites are in its content); one with parameters, or a vanilla type Horizon has no
/// client particle for, is `None`.
fn options(text: &str) -> Option<(ParticleOptions, Option<String>)> {
    let mut parts = text.split(' ');
    let name = parts.next()?;
    let rest: Vec<&str> = parts.collect();
    let Some(ty) = ParticleType::from_name(name) else {
        let modded = !name.starts_with("minecraft:") && rest.is_empty();
        return modded.then(|| (ParticleOptions::named(name), None));
    };
    let mut options = ParticleOptions::simple(ty);
    let mut state = None;
    match ty {
        ParticleType::Block
        | ParticleType::BlockMarker
        | ParticleType::FallingDust
        | ParticleType::DustPillar
        | ParticleType::BlockCrumble => state = Some(rest.join(" ")),
        ParticleType::Dust => {
            let f: Vec<f32> = rest.iter().filter_map(|v| v.parse().ok()).collect();
            if let [r, g, b, scale] = f[..] {
                options.color = [r, g, b, 1.0];
                options.scale = scale;
            }
        }
        ParticleType::DustColorTransition => {
            let f: Vec<f32> = rest.iter().filter_map(|v| v.parse().ok()).collect();
            if let [r, g, b, scale, to_r, to_g, to_b] = f[..] {
                options = ParticleOptions::dust_transition([r, g, b], [to_r, to_g, to_b], scale);
            }
        }
        _ => {}
    }
    Some((options, state))
}

/// Which blocks are picked: a random of its own, so Horizon's world random is untouched.
static PICK: std::sync::atomic::AtomicU64 =
    std::sync::atomic::AtomicU64::new(0x9E37_79B9_7F4A_7C15);

/// A number below `bound` (`RandomSource.nextInt`'s use here).
fn below(bound: i32) -> i32 {
    use std::sync::atomic::Ordering;
    // xorshift64*.
    let mut x = PICK.load(Ordering::Relaxed);
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    PICK.store(x, Ordering::Relaxed);
    ((x.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 33) % bound as u64) as i32
}

impl Game<'_> {
    /// The server half, each tick: the mods' blocks around each player run their client code
    /// (`Block.animateTick`), picked as `ClientLevel.animateTick` picks them -- 667 random
    /// blocks within 16 of the player and 667 within 32, each `x + nextInt(r) - nextInt(r)` --
    /// so a lit stove smokes as often as it would in a 1.20.1 client.
    fn animate_java_blocks(&mut self) {
        let Some(host) = self.lan.as_ref() else {
            return;
        };
        let players: Vec<[i32; 3]> = host
            .hub
            .guests
            .iter()
            .filter(|g| host.hub.here(g) && !g.spectator())
            .map(|g| g.position.map(|c| c.floor() as i32))
            .collect();
        if players.is_empty() {
            return;
        }
        let registry = self.pack.assets.registry;
        let mut positions = Vec::new();
        for &[px, py, pz] in &players {
            for _ in 0..667 {
                for r in [16, 32] {
                    let x = px + below(r) - below(r);
                    let y = py + below(r) - below(r);
                    let z = pz + below(r) - below(r);
                    if !self.world.loaded(x, z) {
                        continue;
                    }
                    let theirs = registry
                        .state(self.world.block(x, y, z))
                        .is_some_and(|s| !s.name.starts_with("minecraft:"));
                    if theirs {
                        positions.push([x, y, z]);
                    }
                }
            }
        }
        // The mods' machines a player stands by, whose client's tick shows and plays something by itself.
        let machines: Vec<[i32; 3]> = self
            .world
            .block_entities
            .iter()
            .filter(|((x, y, z), entity)| {
                matches!(entity, horizon_client::containers::BlockEntity::Mod(_))
                    && players
                        .iter()
                        .any(|p| (x - p[0]).abs() <= 16 && (y - p[1]).abs() <= 16 && (z - p[2]).abs() <= 16)
            })
            .map(|((x, y, z), _)| [*x, *y, *z])
            .collect();
        if positions.is_empty() && machines.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        let flat = |group: &[[i32; 3]]| -> Vec<i32> { group.iter().flatten().copied().collect() };
        let mut asked: Vec<(super::Loader, [Vec<[i32; 3]>; 2])> = Vec::new();
        for (i, all) in [&positions, &machines].into_iter().enumerate() {
            for (loader, group) in self.java120_by_owner(all) {
                if !asked.iter().any(|(l, _)| *l == loader) {
                    asked.push((loader, Default::default()));
                }
                if let Some((_, both)) = asked.iter_mut().find(|(l, _)| *l == loader) {
                    both[i] = group;
                }
            }
        }
        for (loader, [blocks, machines]) in asked {
            let _route = super::route(loader);
            let Ok(mut guard) = super::runtime().try_lock() else {
                continue;
            };
            let Some(runtime) = guard.as_mut() else {
                continue;
            };
            if let Err(e) = runtime.animate_ticks(&super::Level(self), &dimension, &flat(&blocks), &flat(&machines)) {
                super::tick_failed_once(&e);
            }
        }
        #[cfg(feature = "java-mods-121")]
        self.animate_java121_blocks(&dimension, &positions, &machines);
    }

    /// The server half, each tick: what the mods' code played and showed in this dimension
    /// goes to the players near (the other dimensions' waits for theirs).
    pub(in crate::game) fn tick_java120_effects(&mut self) {
        self.tick_java_player_changes();
        if self.remote.is_some() {
            return;
        }
        self.animate_java_blocks();
        let dimension = self.dim.id();
        let sounds: Vec<PlayedSound> = {
            let mut all = SOUNDS.lock().unwrap_or_else(|e| e.into_inner());
            let (here, elsewhere) = std::mem::take(&mut *all)
                .into_iter()
                .partition(|s| s.dimension == dimension);
            *all = elsewhere;
            here
        };
        for s in sounds {
            self.creatures.lan_sounds.push(NativeSound {
                dimension,
                sound: s.sound,
                at: s.pos,
                source: s.source,
                volume: s.volume,
                pitch: s.pitch,
                seed: self.lan.as_ref().map_or(0, |h| h.hub.next_sound_seed()),
                except: None,
                entity: None,
            });
        }
        let particles: Vec<SentParticles> = {
            let mut all = PARTICLES.lock().unwrap_or_else(|e| e.into_inner());
            let (here, elsewhere) = std::mem::take(&mut *all)
                .into_iter()
                .partition(|p| p.dimension == dimension);
            *all = elsewhere;
            here
        };
        let entities: Vec<String> = {
            let mut all = ENTITIES.lock().unwrap_or_else(|e| e.into_inner());
            let (here, elsewhere): (Vec<_>, Vec<_>) = std::mem::take(&mut *all)
                .into_iter()
                .partition(|(d, _)| d == dimension);
            *all = elsewhere;
            here.into_iter().map(|(_, snbt)| snbt).collect()
        };
        for snbt in entities {
            self.load_mob_120(&snbt);
        }
        self.java_forced_chunks();
        let cracks = std::mem::take(&mut *CRACKS.lock().unwrap_or_else(|e| e.into_inner()));
        if let Some(host) = self.lan.as_ref() {
            for (_, by, pos, progress) in cracks.iter().filter(|(d, ..)| d == dimension) {
                host.hub.broadcast_near(
                    pos.map(f64::from),
                    32.0,
                    &horizon_protocol::packets::play::Clientbound::BlockDestruction(horizon_protocol::packets::play::BlockDestruction {
                        id: *by as _,
                        pos: *pos,
                        progress: *progress as u8,
                    }),
                    None,
                );
            }
        }
        let changes = std::mem::take(&mut *CHANGES.lock().unwrap_or_else(|e| e.into_inner()));
        for (_, change) in changes.iter().filter(|(d, _)| d == dimension) {
            self.java_entity_change(change, super::stack_from_120);
        }
        #[cfg(feature = "java-mods-121")]
        {
            let carried = std::mem::take(&mut *CARRIED.lock().unwrap_or_else(|e| e.into_inner()));
            self.java121_carry_players(&carried);
        }
        let registry = self.pack.assets.registry;
        for p in particles {
            let Some((options, state)) = options(&p.options) else {
                continue;
            };
            let state = match state {
                Some(name) => {
                    let name = super::worldgen::state_from_120(&name);
                    match horizon_world::worldgen::foreign::parse_state_string(registry, &name) {
                        Some(id) => Some(id),
                        None => continue,
                    }
                }
                None => None,
            };
            self.lan_send_particles(QueuedParticle {
                dimension,
                options: options.into(),
                state,
                at: p.pos,
                spread: p.spread,
                speed: [p.speed; 3],
                count: p.count,
                randomization: 0,
                force: false,
            });
        }
    }

    /// A mob as 1.20.1 saved it, upgraded by vanilla's own fixes to this version and kept as
    /// Horizon's own.
    fn load_mob_120(&mut self, snbt: &str) {
        use horizon_world::datafix::{self, schema::Ty};
        let mut tag = match horizon_core::nbt::parse_snbt(snbt) {
            Ok((tag, _)) => tag,
            Err(e) => {
                log::warn!("1.20.1 mods: a mob they made was not read: {e}");
                return;
            }
        };
        datafix::update(
            Ty::EntityTree,
            &mut tag,
            super::DATA_VERSION_120,
            horizon_core::version::DATA_VERSION,
        );
        if self.spawn_entity_from_nbt(tag).is_none() {
            log::warn!("1.20.1 mods: a mob they made could not be kept: {snbt}");
        }
    }
}

impl Game<'_> {
    /// The 1.20.1 mods' effects due this tick on the player acting (phase 5k: `due` as the
    /// effect tick found them, `(id, ticks, amplifier)`), run by the mods' own code on the
    /// runtime's player with Horizon's numbers; what they changed (Comfort's healing,
    /// Nourishment's exhaustion taken back) comes back to Horizon's player.
    pub(in crate::game) fn java120_effect_ticks(&mut self, due: &[(&'static str, i32, i32)]) {
        // Each effect's own mods' runtime runs it.
        for loader in super::loaders() {
            let mine: Vec<(&'static str, i32, i32)> = due
                .iter()
                .copied()
                .filter(|(id, _, _)| super::owner(id) == Some(loader))
                .collect();
            if !mine.is_empty() {
                let _route = super::route(loader);
                self.java120_effect_ticks_of(&mine);
            }
        }
    }

    /// [`Self::java120_effect_ticks`] in the runtime calls go to now, for its mods' effects.
    fn java120_effect_ticks_of(&mut self, due: &[(&'static str, i32, i32)]) {
        let uuid = self.java120_actor();
        let name = self.acting_player_name().to_owned();
        let dimension = self.dim.id().to_owned();
        let (mode, experience) = (self.mode, (self.experience.level, self.experience.progress));
        let all: Vec<serde_json::Value> = self
            .potions
            .effects
            .list
            .iter()
            .map(|e| {
                serde_json::json!({
                    "id": horizon_client_core::potions::namespaced(e.id),
                    "duration": e.duration,
                    "amplifier": e.amplifier,
                })
            })
            .collect();
        let Some(player) = self.player.as_mut() else {
            return;
        };
        let mut state = super::hud::state(&dimension, player, mode, experience);
        state["effects"] = serde_json::Value::Array(all);
        state["tick"] = due
            .iter()
            .map(|(id, ticks, amplifier)| {
                serde_json::json!({"id": id, "ticks": ticks, "amplifier": amplifier})
            })
            .collect();
        let after = {
            let Some(mut guard) = super::wait_for_runtime() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.effect_ticks(&super::Level(self), &uuid, &name, &state.to_string())
        };
        let after: serde_json::Value = match after.map(|a| serde_json::from_str(&a)) {
            Ok(Ok(after)) => after,
            Ok(Err(e)) => return log::warn!("1.20.1 mods: their effects' answer: {e}"),
            Err(e) => return log::warn!("1.20.1 mods: their effects failed: {e}"),
        };
        let Some(player) = self.player.as_mut() else {
            return;
        };
        let number = |key: &str| after[key].as_f64();
        if let Some(health) = number("health").map(|h| h as f32)
            && health != player.health.health()
        {
            let _ = player.set_health(health, false);
        }
        if let Some(absorption) = number("absorption").map(|a| a as f32)
            && absorption != player.health.absorption()
        {
            let _ = player.set_health(absorption, true);
        }
        let food = &mut player.health.food;
        if let Some(level) = number("food") {
            food.food = level as i32;
        }
        if let Some(saturation) = number("saturation") {
            food.saturation = saturation as f32;
        }
        if let Some(exhaustion) = number("exhaustion") {
            food.exhaustion = exhaustion as f32;
        }
        if let Some(air) = number("air") {
            player.air = air as i32;
        }
    }
}
