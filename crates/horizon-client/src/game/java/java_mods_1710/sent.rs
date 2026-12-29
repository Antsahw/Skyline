//! What the 1.7.10 mods draw, to the players of other games: the window of the game that runs them reads it in
//! this process, a joined player's gets the same things over this channel, and draws them by the same code.

use super::{IMAGES, MobModel, SHOWN, SWINGS, ShownThing, WEARING};
use crate::game::Game;
use horizon_protocol::packets::configuration::CustomPayload;
use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::sync::{Arc, Mutex};

pub(in crate::game) const CHANNEL: &str = "horizon:java1710_drawn";

/// Most bytes one payload carries (one over 1 MiB is refused whole): what is longer comes in parts.
const PART: usize = 900_000;

const IMAGE: u8 = 0;
const MODEL: u8 = 1;
const FORGET: u8 = 2;
const SCENE: u8 = 3;

/// The server half: the models by their place in memory (kept, so that no other takes it), and what each player has.
#[derive(Default)]
struct Sent {
    models: BTreeMap<usize, (u32, Arc<MobModel>)>,
    last: u32,
    players: BTreeMap<u32, Has>,
}

#[derive(Default)]
struct Has {
    models: BTreeSet<u32>,
    images: BTreeSet<String>,
    scene: Vec<u8>,
}

static SENT: Mutex<Sent> = Mutex::new(Sent {
    models: BTreeMap::new(),
    last: 0,
    players: BTreeMap::new(),
});

/// The window half: the server's models by number, and the parts of a message not whole yet.
static RECEIVED: Mutex<BTreeMap<u32, Arc<MobModel>>> = Mutex::new(BTreeMap::new());
static PARTS: Mutex<Vec<u8>> = Mutex::new(Vec::new());

/// Numbers and texts one after another, little endian.
struct Out(Vec<u8>);

impl Out {
    fn new(kind: u8) -> Self {
        Self(vec![kind])
    }
    fn n(&mut self, n: usize) {
        self.0.extend((n as u32).to_le_bytes());
    }
    fn f(&mut self, f: f32) {
        self.0.extend(f.to_le_bytes());
    }
    fn text(&mut self, text: &str) {
        self.n(text.len());
        self.0.extend(text.as_bytes());
    }
}

struct In<'a>(&'a [u8]);

impl In<'_> {
    fn take(&mut self, n: usize) -> Option<&[u8]> {
        let (now, rest) = self.0.split_at_checked(n)?;
        self.0 = rest;
        Some(now)
    }
    fn n(&mut self) -> Option<u32> {
        Some(u32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn f(&mut self) -> Option<f32> {
        Some(f32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn eight(&mut self) -> Option<[u8; 8]> {
        self.take(8)?.try_into().ok()
    }
    fn text(&mut self) -> Option<String> {
        let n = self.n()? as usize;
        String::from_utf8(self.take(n)?.to_vec()).ok()
    }
}

fn write_model(id: u32, layers: &[(String, Vec<Vec<[f32; 9]>>)]) -> Vec<u8> {
    let mut out = Out::new(MODEL);
    out.n(id as usize);
    out.n(layers.len());
    for (sprite, frames) in layers {
        out.text(sprite);
        out.n(frames.len());
        for frame in frames {
            out.n(frame.len());
            frame.iter().flatten().for_each(|f| out.f(*f));
        }
    }
    out.0
}

#[allow(clippy::type_complexity)]
fn read_model(data: &mut In<'_>) -> Option<(u32, Vec<(String, Vec<Vec<[f32; 9]>>)>)> {
    let id = data.n()?;
    let layers = (0..data.n()?)
        .map(|_| {
            let sprite = data.text()?;
            let frames = (0..data.n()?)
                .map(|_| {
                    (0..data.n()?)
                        .map(|_| {
                            let mut vertex = [0.0; 9];
                            for f in &mut vertex {
                                *f = data.f()?;
                            }
                            Some(vertex)
                        })
                        .collect::<Option<Vec<_>>>()
                })
                .collect::<Option<Vec<_>>>()?;
            Some((sprite, frames))
        })
        .collect::<Option<Vec<_>>>()?;
    Some((id, layers))
}

impl Game<'_> {
    /// The server half, after the mods' mobs and blocks were read: what a player of another game lacks of them.
    pub(in crate::game) fn java1710_send_drawn(&mut self) {
        // (The player whose game this is has them in this process.)
        let owner = self.native_singleplayer_profile().map(|p| p.name);
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        let here = host.hub.config.dimension.clone();
        let conns: Vec<u32> = host
            .hub
            .guests
            .iter()
            .filter(|g| {
                g.placed
                    && g.dimension == here
                    && owner
                        .as_ref()
                        .is_none_or(|o| !o.eq_ignore_ascii_case(&g.name))
            })
            .map(|g| g.conn)
            .collect();
        let mut sent = SENT.lock().unwrap_or_else(|e| e.into_inner());
        let Sent {
            models,
            last,
            players,
        } = &mut *sent;
        players.retain(|conn, _| conns.contains(conn));
        if conns.is_empty() {
            models.clear();
            return;
        }
        let mut used = BTreeSet::new();
        let mut number = |model: &Arc<MobModel>| {
            let at = Arc::as_ptr(model) as usize;
            used.insert(at);
            models
                .entry(at)
                .or_insert_with(|| {
                    *last += 1;
                    (*last, model.clone())
                })
                .0
        };
        let mut scene = Out::new(SCENE);
        {
            let shown = SHOWN.lock().unwrap_or_else(|e| e.into_inner());
            let mut shown: Vec<_> = shown
                .iter()
                .filter_map(|(id, s)| Some((*id, s, number(s.model.as_ref()?))))
                .collect();
            shown.sort_unstable_by_key(|s| s.0);
            scene.n(shown.len());
            for (id, s, model) in shown {
                scene.n(id as usize);
                scene.0.push(u8::from(s.spin));
                s.at.to_array()
                    .iter()
                    .for_each(|f| scene.0.extend(f.to_le_bytes()));
                scene.f(s.yaw);
                scene.n(model as usize);
            }
            let wearing = WEARING.lock().unwrap_or_else(|e| e.into_inner());
            let mut wearing: Vec<_> = wearing
                .iter()
                .map(|(mob, model)| (*mob, number(model)))
                .collect();
            wearing.sort_unstable();
            scene.n(wearing.len());
            for (mob, model) in wearing {
                scene.n(mob as usize);
                scene.n(model as usize);
            }
            let swings = SWINGS.lock().unwrap_or_else(|e| e.into_inner());
            let mut swings: Vec<_> = swings.iter().map(|(mob, s)| (*mob, s.0, s.1)).collect();
            swings.sort_unstable();
            scene.n(swings.len());
            for (mob, swinging, since) in swings {
                scene.n(mob as usize);
                scene.0.push(u8::from(swinging));
                scene.0.extend(since.to_le_bytes());
            }
        }
        let gone: Vec<u32> = models
            .iter()
            .filter(|(at, _)| !used.contains(at))
            .map(|(_, m)| m.0)
            .collect();
        models.retain(|at, _| used.contains(at));
        for conn in conns {
            let has = players.entry(conn).or_default();
            let mut messages = Vec::new();
            for (id, model) in models.values().filter(|m| !has.models.contains(&m.0)) {
                for (sprite, _) in model.layers.iter().filter(|l| !has.images.contains(&l.0)) {
                    let images = IMAGES.lock().unwrap_or_else(|e| e.into_inner());
                    if let Some(image) = images.iter().find(|i| i["name"].as_str() == Some(sprite))
                    {
                        let mut out = Out::new(IMAGE);
                        out.0.extend(image.to_string().into_bytes());
                        messages.push(out.0);
                    }
                }
                has.images.extend(model.layers.iter().map(|l| l.0.clone()));
                messages.push(write_model(*id, &model.layers));
            }
            has.models.extend(models.values().map(|m| m.0));
            if has.scene != scene.0 {
                has.scene.clone_from(&scene.0);
                messages.push(scene.0.clone());
            }
            // After the scene, which has them no more.
            let lost: Vec<u32> = gone
                .iter()
                .copied()
                .filter(|id| has.models.remove(id))
                .collect();
            if !lost.is_empty() {
                let mut out = Out::new(FORGET);
                lost.iter().for_each(|id| out.n(*id as usize));
                messages.push(out.0);
            }
            for message in messages {
                let parts = message.chunks(PART).len();
                for (i, part) in message.chunks(PART).enumerate() {
                    // First whether more of it follows.
                    let mut data = vec![u8::from(i + 1 < parts)];
                    data.extend(part);
                    host.hub.send_to(
                        conn,
                        &horizon_protocol::packets::play::Clientbound::CustomPayload(
                            CustomPayload {
                                channel: CHANNEL.into(),
                                data,
                            },
                        ),
                    );
                }
            }
        }
    }

    /// The window of a joined player: its server's message, into what `java1710_mob_geometry` draws from.
    pub(in crate::game) fn remote_java1710_drawn(&mut self, data: &[u8]) {
        let Some((more, part)) = data.split_first() else {
            return;
        };
        let message = {
            let mut parts = PARTS.lock().unwrap_or_else(|e| e.into_inner());
            parts.extend(part);
            if *more == 1 {
                return;
            }
            std::mem::take(&mut *parts)
        };
        if take(&message).is_none() {
            log::warn!(
                "1.7.10 mods: what the server's mods draw didn't read ({} bytes)",
                message.len()
            );
        }
    }
}

fn take(message: &[u8]) -> Option<()> {
    let (kind, rest) = message.split_first()?;
    let mut data = In(rest);
    match *kind {
        IMAGE => {
            let image: serde_json::Value = serde_json::from_slice(rest).ok()?;
            let mut images = IMAGES.lock().unwrap_or_else(|e| e.into_inner());
            images.retain(|i| i["name"] != image["name"]);
            images.push(image);
        }
        MODEL => {
            let (id, layers) = read_model(&mut data)?;
            RECEIVED
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .insert(id, Arc::new(MobModel::new(layers)));
        }
        FORGET => {
            let mut received = RECEIVED.lock().unwrap_or_else(|e| e.into_inner());
            while !data.0.is_empty() {
                received.remove(&data.n()?);
            }
        }
        SCENE => {
            let received = RECEIVED.lock().unwrap_or_else(|e| e.into_inner());
            let mut shown = Vec::new();
            for _ in 0..data.n()? {
                let id = data.n()? as i32;
                let spin = data.take(1)?[0] == 1;
                let at = glam::DVec3::new(
                    f64::from_le_bytes(data.eight()?),
                    f64::from_le_bytes(data.eight()?),
                    f64::from_le_bytes(data.eight()?),
                );
                let yaw = data.f()?;
                let model = received.get(&data.n()?).cloned();
                shown.push((
                    id,
                    ShownThing {
                        spin,
                        at,
                        yaw,
                        pitch: 0.0,
                        model,
                    },
                ));
            }
            let mut wearing = Vec::new();
            for _ in 0..data.n()? {
                let mob = data.n()?;
                if let Some(model) = received.get(&data.n()?) {
                    wearing.push((mob, model.clone()));
                }
            }
            let mut swings = Vec::new();
            for _ in 0..data.n()? {
                swings.push((
                    data.n()?,
                    (data.take(1)?[0] == 1, i64::from_le_bytes(data.eight()?)),
                ));
            }
            *SHOWN.lock().unwrap_or_else(|e| e.into_inner()) = shown.into_iter().collect();
            *WEARING.lock().unwrap_or_else(|e| e.into_inner()) = wearing.into_iter().collect();
            *SWINGS.lock().unwrap_or_else(|e| e.into_inner()) = swings.into_iter().collect();
        }
        _ => {}
    }
    Some(())
}

/// The window left its server: nothing of that one's is drawn in the next.
pub(in crate::game) fn left() {
    let had: HashSet<u32> =
        std::mem::take(&mut *RECEIVED.lock().unwrap_or_else(|e| e.into_inner()))
            .into_keys()
            .collect();
    PARTS.lock().unwrap_or_else(|e| e.into_inner()).clear();
    if !had.is_empty() {
        SHOWN.lock().unwrap_or_else(|e| e.into_inner()).clear();
        WEARING.lock().unwrap_or_else(|e| e.into_inner()).clear();
        SWINGS.lock().unwrap_or_else(|e| e.into_inner()).clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_model_comes_to_another_game_as_it_was() {
        let frame = |n: usize| {
            (0..n)
                .map(|v| std::array::from_fn(|i| (v * 9 + i) as f32 / 8.0))
                .collect::<Vec<[f32; 9]>>()
        };
        let layers = vec![
            ("java:eln/cable".to_owned(), vec![frame(4), frame(8)]),
            ("java:lotr/é".to_owned(), vec![frame(0)]),
        ];
        let message = write_model(7, &layers);
        assert_eq!(message[0], MODEL);
        assert_eq!(read_model(&mut In(&message[1..])), Some((7, layers)));
        assert_eq!(
            read_model(&mut In(&message[1..message.len() - 1])),
            None,
            "cut short"
        );
    }
}
