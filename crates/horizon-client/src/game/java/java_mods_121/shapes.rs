//! The shapes of the 1.21.1 mods' blocks that depend on where they stand (AE2's cables, a machine
//! of many blocks, a pipe with what is put on its sides): `java_mods_120::shapes`, asked of the 1.21.1 mods.

use super::super::Game;

impl Game<'_> {
    /// Every third tick: the mods answer with the blocks whose shape isn't what they last said.
    pub(in crate::game) fn java121_shapes_tick(&mut self, theirs: &[[i32; 3]]) {
        if !self.java121_up() {
            return;
        }
        let Some((flat, states)) = self.java_shapes_near(theirs) else {
            return;
        };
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
            self.java_shape_is(pos, boxes);
        }
    }

    /// What the 1.21.1 mods' blocks at `blocks` and machines at `machines` show and play in a client's tick.
    pub(in crate::game) fn animate_java121_blocks(&mut self, dimension: &str, blocks: &[[i32; 3]], machines: &[[i32; 3]]) {
        if !self.java121_up() {
            return;
        }
        let registry = self.pack.assets.registry;
        let theirs = |all: &[[i32; 3]]| -> Vec<i32> {
            all.iter()
                .filter(|[x, y, z]| registry.state(self.world.block(*x, *y, *z)).is_some_and(|s| super::owns(&s.name)))
                .flatten()
                .copied()
                .collect()
        };
        let (blocks, machines) = (theirs(blocks), theirs(machines));
        if blocks.is_empty() && machines.is_empty() {
            return;
        }
        let Ok(mut guard) = super::RUNTIME.try_lock() else {
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        let world = super::Level121(super::super::java_mods_120::Level(self));
        if let Err(e) = runtime.animate_ticks_in_world(&world, dimension, &blocks, &machines) {
            super::tick_failed_once(&format!("what their blocks show: {e}"));
        }
    }
}
