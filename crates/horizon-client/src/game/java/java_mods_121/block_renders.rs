//! The 1.21.1 mods' block entity renderers: what a mod draws on its block in code (a sign's text,
//! a cutting board's item), asked of its runtime (`Runtime121::render_block_entities`) and sent
//! and drawn as the 1.20.1 mods' are (`java_mods_120::block_renders`).

use super::super::java_mods_120::block_renders::Shown;
use super::{Level121, RUNTIME, tick_failed_once};
use crate::game::Game;
use horizon_client::mesher::Vertex;

/// Server to game, what changed, as the 1.20.1 mods' channel carries it.
pub(in crate::game) const CHANNEL: &str = "horizon:java121_block_renders";

static SHOWN: Shown = Shown::new(CHANNEL);
/// Some far off weren't drawn yet: there was no time.
static MORE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

impl Game<'_> {
    /// The server half, every other tick: the mods' block entities near the players, drawn by
    /// their renderers, sent when that changed.
    pub(in crate::game) fn tick_java121_block_renders(&mut self) {
        if self.remote.is_some() || !self.ticks.is_multiple_of(2) {
            return;
        }
        // Those far off now and then: they are kept as they were between.
        // (At once while some there are not drawn at all yet.)
        let all = self.ticks.is_multiple_of(24) || MORE.swap(false, std::sync::atomic::Ordering::Relaxed);
        let registry = self.pack.assets.registry;
        let Some(near) =
            self.block_entities_shown(|[x, y, z]| super::owns_state(registry, self.world.block(x, y, z)), all)
        else {
            return;
        };
        let asked = (!all).then(|| near.iter().copied().collect::<std::collections::HashSet<_>>());
        let blocks: Vec<&str> = near.iter().map(|&[x, y, z]| registry.state(self.world.block(x, y, z)).map_or("minecraft:air", |s| s.name.as_str())).collect();
        let positions: Vec<i32> = near.into_iter().flatten().collect();
        let dimension = self.dim.id().to_owned();
        let (drawn, outcome) = {
            let Ok(mut guard) = RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let world = Level121(super::super::java_mods_120::Level(self));
            runtime.split_by(blocks.iter().copied());
            match runtime.render_block_entities(&world, &dimension, &positions) {
                Ok(drawn) => drawn,
                Err(e) => {
                    tick_failed_once(&e);
                    return;
                }
            }
        };
        self.apply_java121(&dimension, &outcome);
        if drawn.lines().any(|l| l == "!more") {
            MORE.store(true, std::sync::atomic::Ordering::Relaxed);
        }
        self.send_block_renders(&SHOWN, &dimension, &drawn, asked.as_ref());
    }

    pub(in crate::game) fn remote_java121_block_renders(&mut self, data: &[u8]) {
        self.take_block_renders(&SHOWN, data);
    }

    pub(in crate::game) fn java121_block_render_geometry(&self, camera: glam::DVec3, out: &mut Vec<Vertex>) {
        self.block_render_geometry(&SHOWN, camera, out);
    }
}
