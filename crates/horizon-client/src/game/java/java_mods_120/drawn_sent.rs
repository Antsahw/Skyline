//! The blocks the older versions' mods draw by code, to the players of other games: the window of the
//! game that runs the mods takes them in this process (`drawn`), a joined player's over this channel.

use crate::game::Game;
use horizon_jvm_remote::mirror120::CodeQuad;
use horizon_protocol::packets::configuration::CustomPayload;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Mutex;

pub(in crate::game) const CHANNEL: &str = "horizon:java_old_drawn_blocks";

/// Most bytes one message carries (a payload over 1 MiB is refused whole).
const MESSAGE: usize = 900_000;

/// A position's quads, or `None` where nothing is drawn by code any more.
pub(in crate::game) type Drawn = ([i32; 3], Option<Vec<CodeQuad>>);

/// One bridge's (1.20.1's or 1.21.1's) blocks drawn by code, both halves of it.
pub(in crate::game) struct DrawnSent {
    /// Which bridge's, in its messages.
    bridge: u8,
    server: Mutex<Server>,
    /// The window: the places its server's models are at, which a new level or server clears.
    window: Mutex<BTreeSet<[i32; 3]>>,
}

#[derive(Default)]
struct Server {
    states: Vec<u32>,
    levels: BTreeMap<String, Level>,
}

#[derive(Default)]
struct Level {
    drawn: BTreeMap<[i32; 3], Vec<CodeQuad>>,
    /// Who has it all already: a player who came since gets everything.
    conns: Vec<u32>,
}

impl DrawnSent {
    pub(in crate::game) const fn new(bridge: u8) -> Self {
        Self {
            bridge,
            server: Mutex::new(Server {
                states: Vec::new(),
                levels: BTreeMap::new(),
            }),
            window: Mutex::new(BTreeSet::new()),
        }
    }

    /// The states this bridge's mods draw by code.
    pub(in crate::game) fn set_states(&self, states: &[u32]) {
        let mut server = self.server.lock().unwrap_or_else(|e| e.into_inner());
        server.states = states.to_vec();
        server.levels.values_mut().for_each(|l| l.conns.clear());
    }
}

fn put(out: &mut Vec<u8>, n: i32) {
    out.extend(n.to_le_bytes());
}

/// `drawn` as messages: the bridge, whether what was there before goes, the states drawn by code (in the first of all
/// only), then each block: its place, its quads (-1: none any more), each its sprite, corners and colours.
fn messages<'a>(
    bridge: u8,
    full: Option<&[u32]>,
    drawn: impl Iterator<Item = ([i32; 3], Option<&'a [CodeQuad]>)>,
) -> Vec<Vec<u8>> {
    let start = |full: Option<&[u32]>| {
        let mut out = vec![bridge, u8::from(full.is_some())];
        let states = full.unwrap_or_default();
        put(&mut out, states.len() as i32);
        states.iter().for_each(|s| put(&mut out, *s as i32));
        out
    };
    let mut out = vec![start(full)];
    for (pos, quads) in drawn {
        let mut block = Vec::new();
        pos.iter().for_each(|n| put(&mut block, *n));
        put(&mut block, quads.map_or(-1, |q| q.len() as i32));
        for q in quads.unwrap_or_default() {
            put(&mut block, q.sprite.len() as i32);
            block.extend(q.sprite.as_bytes());
            q.corners
                .iter()
                .flatten()
                .for_each(|n| block.extend(n.to_le_bytes()));
            q.colors.iter().for_each(|n| block.extend(n.to_le_bytes()));
        }
        if block.len() > MESSAGE / 2 {
            log::warn!(
                "Java mods: the block at {pos:?} is drawn with too much to send to other players"
            );
            continue;
        }
        if out.last().is_some_and(|m| m.len() + block.len() > MESSAGE) {
            out.push(start(None));
        }
        out.last_mut().expect("one was put").extend(block);
    }
    out
}

/// What [`messages`] wrote, read back: whether it is everything, the states, the blocks.
fn read(data: &[u8]) -> Option<(bool, Vec<u32>, Vec<Drawn>)> {
    struct In<'a>(&'a [u8]);
    impl In<'_> {
        fn take(&mut self, n: usize) -> Option<&[u8]> {
            let (now, rest) = self.0.split_at_checked(n)?;
            self.0 = rest;
            Some(now)
        }
        fn four(&mut self) -> Option<[u8; 4]> {
            self.take(4)?.try_into().ok()
        }
        fn int(&mut self) -> Option<i32> {
            self.four().map(i32::from_le_bytes)
        }
    }
    let mut data = In(data);
    let full = data.take(2)?[1] == 1;
    let n = usize::try_from(data.int()?).ok()?;
    let states = (0..n)
        .map(|_| data.int().map(|s| s as u32))
        .collect::<Option<_>>()?;
    let mut blocks = Vec::new();
    while !data.0.is_empty() {
        let pos = [data.int()?, data.int()?, data.int()?];
        let quads = match data.int()? {
            -1 => None,
            n => Some(
                (0..n)
                    .map(|_| {
                        let len = usize::try_from(data.int()?).ok()?;
                        let sprite = String::from_utf8(data.take(len)?.to_vec()).ok()?;
                        let mut corners = [[0.0; 5]; 4];
                        for n in corners.iter_mut().flatten() {
                            *n = f32::from_le_bytes(data.four()?);
                        }
                        let mut colors = [0; 4];
                        for n in &mut colors {
                            *n = u32::from_le_bytes(data.four()?);
                        }
                        Some(CodeQuad {
                            sprite,
                            corners,
                            colors,
                        })
                    })
                    .collect::<Option<Vec<_>>>()?,
            ),
        };
        blocks.push((pos, quads));
    }
    Some((full, states, blocks))
}

/// The bridge a message is of.
pub(in crate::game) fn bridge(data: &[u8]) -> Option<u8> {
    data.first().copied()
}

impl Game<'_> {
    /// The server half, after the blocks were looked at: `changed` to the level's players in other games, everything to
    /// those who came since.
    pub(in crate::game) fn send_drawn_by_code(&mut self, sent: &DrawnSent, changed: &[Drawn]) {
        let mut server = sent.server.lock().unwrap_or_else(|e| e.into_inner());
        let Server { states, levels } = &mut *server;
        let server = levels.entry(self.dim.id().to_owned()).or_default();
        for (pos, quads) in changed {
            match quads {
                Some(quads) => server.drawn.insert(*pos, quads.clone()),
                None => server.drawn.remove(pos),
            };
        }
        // (The player whose game this is sees them in this process.)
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
        let (known, new): (Vec<u32>, Vec<u32>) =
            conns.iter().partition(|c| server.conns.contains(c));
        let mut send = |to: &[u32], messages: Vec<Vec<u8>>| {
            for message in messages {
                for &conn in to {
                    host.hub.send_to(
                        conn,
                        &horizon_protocol::packets::play::Clientbound::CustomPayload(
                            CustomPayload {
                                channel: CHANNEL.into(),
                                data: message.clone(),
                            },
                        ),
                    );
                }
            }
        };
        if !known.is_empty() && !changed.is_empty() {
            send(
                &known,
                messages(
                    sent.bridge,
                    None,
                    changed.iter().map(|(p, q)| (*p, q.as_deref())),
                ),
            );
        }
        if !new.is_empty() && !states.is_empty() {
            send(
                &new,
                messages(
                    sent.bridge,
                    Some(states),
                    server.drawn.iter().map(|(p, q)| (*p, Some(q.as_slice()))),
                ),
            );
        }
        // (Without the states listed yet, nobody has it.)
        server.conns = if states.is_empty() { Vec::new() } else { conns };
    }

    /// The window of a joined player: what its server's mods drew, for `drawn`'s own window half.
    pub(in crate::game) fn take_drawn_by_code(
        &mut self,
        sent: &DrawnSent,
        data: &[u8],
    ) -> Vec<Drawn> {
        let Some((full, states, mut blocks)) = read(data) else {
            log::warn!("Java mods: the blocks the server's mods draw didn't read");
            return Vec::new();
        };
        let mut window = sent.window.lock().unwrap_or_else(|e| e.into_inner());
        if full {
            horizon_client::mesher::set_drawn_by_code(&states);
            let now: BTreeSet<[i32; 3]> = blocks.iter().map(|(p, _)| *p).collect();
            blocks.extend(
                std::mem::take(&mut *window)
                    .into_iter()
                    .filter(|p| !now.contains(p))
                    .map(|p| (p, None)),
            );
        }
        for (pos, quads) in &blocks {
            if quads.is_some() {
                window.insert(*pos);
            } else {
                window.remove(pos);
            }
        }
        blocks
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocks_drawn_by_code_come_to_another_game_as_they_were() {
        let quad = CodeQuad {
            sprite: "ae2:part/cable/glass/transparent".into(),
            corners: std::array::from_fn(|c| std::array::from_fn(|i| (c * 5 + i) as f32 / 16.0)),
            colors: [0xffff_ffff, 0x80ff_0000, 1, 0],
        };
        // More than one message holds.
        let many: Vec<Drawn> = (0..200)
            .map(|x| ([x, -64, 7], Some(vec![quad.clone(); 60])))
            .chain([([-1, 5, 9], None)])
            .collect();
        let all = messages(
            2,
            Some(&[5, 70_000]),
            many.iter().map(|(p, q)| (*p, q.as_deref())),
        );
        assert!(all.len() > 1 && all.iter().all(|m| m.len() <= MESSAGE + 64));
        let mut back = Vec::new();
        for (i, message) in all.iter().enumerate() {
            assert_eq!(bridge(message), Some(2));
            let (full, states, blocks) = read(message).unwrap();
            assert_eq!(
                (full, states.as_slice()),
                if i == 0 {
                    (true, &[5, 70_000][..])
                } else {
                    (false, &[][..])
                }
            );
            back.extend(blocks);
        }
        assert_eq!(back, many);
        assert!(read(&all[0][..all[0].len() - 3]).is_none(), "cut short");
    }
}
