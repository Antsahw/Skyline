//! The shapes of the older versions' mods' blocks that change where they stand, without the mod saying that anything
//! did (a cable its neighbours reach, a door of many blocks sliding): asked of the mods around each player, where a click
//! and a step can meet them, and kept as any shape of theirs (`mod_block_shape`).

use super::super::{Game, mod_block_shape};
use horizon_client::collisions;
use horizon_mod_runtime::attachments::Holder;

/// How far from a player blocks are asked about, on each axis: past reach, and a step or two.
const NEAR: f64 = 9.0;
/// As many at once; the nearest come first.
const MOST: usize = 1024;

/// A block's boxes to aim at and to walk into; `None`: its state's own.
pub(in crate::game) type Shapes = Option<[Vec<[f64; 6]>; 2]>;

impl Game<'_> {
    /// Every third tick: those of `theirs` near a player, flat, and the state of each. None when there are none to ask.
    pub(in crate::game) fn java_shapes_near(&self, theirs: &[[i32; 3]]) -> Option<(Vec<i32>, Vec<i32>)> {
        if !self.ticks.is_multiple_of(3) {
            return None;
        }
        let players: Vec<[f64; 3]> = self.java120_players_here().into_iter().map(|p| p.pos).collect();
        let mut near: Vec<(f64, [i32; 3])> = theirs
            .iter()
            .filter_map(|&at| {
                players
                    .iter()
                    .map(|p| (0..3).map(|i| (f64::from(at[i]) + 0.5 - p[i]).abs()).fold(0.0, f64::max))
                    .min_by(f64::total_cmp)
                    .filter(|far| *far <= NEAR)
                    .map(|far| (far, at))
            })
            .collect();
        if near.is_empty() {
            return None;
        }
        near.sort_by(|a, b| a.0.total_cmp(&b.0));
        near.truncate(MOST);
        let states = near.iter().map(|(_, [x, y, z])| self.world.block(*x, *y, *z).0 as i32).collect();
        Some((near.iter().flat_map(|(_, at)| *at).collect(), states))
    }

    /// The 1.20.1 mods of the runtime calls go to now answer with the blocks whose shape isn't what they last said.
    pub(in crate::game) fn java120_shapes_tick(&mut self, dimension: &str, theirs: &[[i32; 3]]) {
        let Some((flat, states)) = self.java_shapes_near(theirs) else {
            return;
        };
        let changed = {
            let Ok(mut guard) = super::runtime().try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            match runtime.shapes_changed(&super::Level(self), dimension, &flat, &states) {
                Ok(changed) => changed,
                Err(e) => {
                    super::tick_failed_once(&format!("what shape their blocks are now: {e}"));
                    return;
                }
            }
        };
        for (pos, boxes) in changed {
            let state = self.world.block(pos[0], pos[1], pos[2]);
            // As kept already, from when the block was put down.
            if boxes.as_ref().is_some_and(|[outline, solid]| {
                collisions::mod_outline(pos, state).as_ref() == Some(outline)
                    && self
                        .world
                        .block_entities
                        .attachments((pos[0], pos[1], pos[2]))
                        .and_then(|a| a.peek(&mod_block_shape::BLOCK_COLLISION).ok().flatten())
                        .as_ref()
                        == Some(solid)
            }) {
                continue;
            }
            self.java_shape_is(pos, boxes);
        }
    }

    /// The mods say the block at `pos` has these boxes to aim at and to walk into.
    pub(in crate::game) fn java_shape_is(&mut self, pos: [i32; 3], boxes: Shapes) {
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
                log::warn!("older mods: keeping a block's shape at {pos:?}: {e:?}");
            }
        }
        self.world.attachment_syncs.insert(holder);
        self.world.modified.insert((x >> 4, z >> 4));
    }
}
