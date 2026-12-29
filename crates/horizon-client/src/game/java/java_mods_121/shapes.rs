//! The shapes of the 1.21.1 mods' blocks that depend on where they stand (AE2's cables, a machine
//! of many blocks, a pipe with what is put on its sides): asked of the mods around each player,
//! where a click and a step can meet them, and kept as the 1.20.1 mods' are (`mod_block_shape`).

use super::super::{Game, mod_block_shape};
use horizon_client::collisions;
use horizon_mod_runtime::attachments::Holder;

/// How far from a player blocks are asked about, on each axis: past reach, and a step or two.
const NEAR: f64 = 9.0;
/// As many at once; the nearest come first.
const MOST: usize = 1024;

impl Game<'_> {
    /// Every third tick: the mods answer with the blocks whose shape isn't what they last said.
    pub(in crate::game) fn java121_shapes_tick(&mut self, theirs: &[[i32; 3]]) {
        if !self.ticks.is_multiple_of(3) || !self.java121_up() {
            return;
        }
        let players: Vec<[f64; 3]> = self
            .java120_players_here()
            .into_iter()
            .map(|p| p.pos)
            .collect();
        let mut near: Vec<(f64, [i32; 3])> = theirs
            .iter()
            .filter_map(|&at| {
                players
                    .iter()
                    .map(|p| {
                        (0..3)
                            .map(|i| (f64::from(at[i]) + 0.5 - p[i]).abs())
                            .fold(0.0, f64::max)
                    })
                    .min_by(f64::total_cmp)
                    .filter(|far| *far <= NEAR)
                    .map(|far| (far, at))
            })
            .collect();
        if near.is_empty() {
            return;
        }
        near.sort_by(|a, b| a.0.total_cmp(&b.0));
        near.truncate(MOST);
        let flat: Vec<i32> = near.iter().flat_map(|(_, at)| *at).collect();
        let states: Vec<i32> = near
            .iter()
            .map(|(_, [x, y, z])| self.world.block(*x, *y, *z).0 as i32)
            .collect();
        let dimension = self.dim.id().to_owned();
        let changed = {
            let Ok(mut guard) = super::RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            let world = super::Level121(super::super::java_mods_120::Level(self));
            match runtime.block_shapes_in_world(&world, &dimension, &flat, &states) {
                Ok(changed) => changed,
                Err(e) => {
                    super::tick_failed_once(&format!("what shape their blocks are: {e}"));
                    return;
                }
            }
        };
        for (pos, boxes) in changed {
            self.java121_shape_is(pos, boxes);
        }
    }

    /// The mods say the block at `pos` has these boxes to aim at and to walk into; `None`: its state's own.
    fn java121_shape_is(&mut self, pos: [i32; 3], boxes: Option<[Vec<[f64; 6]>; 2]>) {
        let [x, y, z] = pos;
        let state = self.world.block(x, y, z);
        let [outline, solid] = match boxes {
            Some([outline, solid]) => [Some(outline), Some(solid)],
            None => [None, None],
        };
        collisions::set_mod_outline(pos, outline.as_deref().map(|b| (state, b)));
        collisions::set_mod_collision(pos, solid.as_deref().map(|b| (state, b)));
        if self
            .world
            .block_entities
            .attachments_mut((x, y, z))
            .is_none()
        {
            return;
        }
        let holder = Holder::BlockEntity(pos);
        for (kind, boxes) in [
            (&mod_block_shape::BLOCK_SHAPE, outline),
            (&mod_block_shape::BLOCK_COLLISION, solid),
        ] {
            let kept = match boxes {
                Some(boxes) => kind.set(self, holder, boxes).map(|_| ()),
                None => kind.remove(self, holder).map(|_| ()),
            };
            if let Err(e) = kept {
                log::warn!("1.21.1 mods: keeping a block's shape at {pos:?}: {e:?}");
            }
        }
        self.world.attachment_syncs.insert(holder);
        self.world.modified.insert((x >> 4, z >> 4));
    }
}
