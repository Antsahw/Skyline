//! Placed features the generator can't run itself, placed by someone who can.
//!
//! A mod's feature of its own type (a Fabric 1.20.1 mod's `farmersdelight:wild_crop`) has no
//! Rust implementation: its code is the mod's. When the game runs those mods somewhere (the
//! 1.20.1 runtime, `horizon-jvm-remote`), it installs a [`ForeignFeatures`] and the decoration
//! step hands it each such feature where vanilla's `applyBiomeDecoration` would place it: the
//! feature's name, what seeds vanilla's random for it, and the region being decorated as a
//! [`ForeignWorld`] (blocks, biomes and heights by name; writes inside the region only, as
//! `WorldGenRegion.ensureCanWrite` allows). Without one, such features are skipped as before.
use std::sync::{Arc, RwLock};

/// What seeds vanilla's random for one placement: `WorldgenRandom.setDecorationSeed(world_seed,
/// chunk x * 16, chunk z * 16)`, then `setFeatureSeed(that, index, step)`; and the origin, the
/// chunk's corner at the world's minimum height, as `applyBiomeDecoration` passes it.
#[derive(Clone, Debug, PartialEq)]
pub struct ForeignPlacement<'a> {
    /// The placed feature's id.
    pub feature: &'a str,
    pub world_seed: i64,
    /// The chunk being decorated.
    pub chunk: [i32; 2],
    /// The feature's index in its step, and the step.
    pub index: i32,
    pub step: i32,
    pub origin: [i32; 3],
    /// This decoration of the chunk, unlike any other's, and which of its foreign placements this is: whoever places may
    /// keep what it read of the region for the next.
    pub region: u64,
    pub call: u32,
    /// The sections written since the first of them (x, y and z in sections), each with the placement it was last after:
    /// what was read of it in that one or before is old.
    pub changed: Vec<([i32; 3], u32)>,
}

/// What a region's foreign placements have to know of each other ([`ForeignPlacement::region`]).
#[derive(Debug, Default)]
pub struct RegionLog {
    region: u64,
    call: u32,
    changed: horizon_core::fast_hash::FxHashMap<[i32; 3], u32>,
}

impl RegionLog {
    /// A block was written.
    pub fn wrote(&mut self, [x, y, z]: [i32; 3]) {
        // Nothing was read before the first.
        if self.call > 0 {
            self.changed.insert([x >> 4, y >> 4, z >> 4], self.call);
        }
    }

    /// The next placement: `(region, call, changed)`.
    pub fn next(&mut self) -> (u64, u32, Vec<([i32; 3], u32)>) {
        static REGIONS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
        if self.region == 0 {
            self.region = REGIONS.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        }
        self.call += 1;
        (self.region, self.call, self.changed.iter().map(|(at, call)| (*at, *call)).collect())
    }
}

/// The region being decorated, as the code placing a foreign feature sees it.
pub trait ForeignWorld {
    /// The dimension's id.
    fn dimension(&mut self) -> String {
        "minecraft:overworld".to_owned()
    }
    /// The state at a position, as `minecraft:oak_log[axis=y]`; `None` outside the region.
    fn block(&mut self, position: [i32; 3]) -> Option<String>;
    /// The state at a position as its number, which is cheap to ask: a reader of thousands names each kind once
    /// ([`Self::block`]). `None` outside the region, or for a world that has no numbers.
    fn block_id(&mut self, _position: [i32; 3]) -> Option<crate::registry::BlockStateId> {
        None
    }
    /// The numbers of the whole section starting at `corner` (its lowest block), by y, z and x, in one pass; false, and
    /// `out` as it was, where there is none to read so ([`Self::block_id`] then).
    fn section_ids(&mut self, _corner: [i32; 3], _out: &mut [u32; 4096]) -> bool {
        false
    }
    /// The biome at a position, by id.
    fn biome(&mut self, position: [i32; 3]) -> Option<String>;
    /// A heightmap's height at a column (`MOTION_BLOCKING`, ...): the y above the top block.
    fn height(&mut self, heightmap: &str, x: i32, z: i32) -> Option<i32>;
    /// The height the bare terrain has at a column anywhere in the level (`ChunkGenerator.getBaseHeight`), where the
    /// generator can say.
    fn base_height(&mut self, _heightmap: &str, _x: i32, _z: i32) -> Option<i32> {
        None
    }
    /// Sets a state (by name); false where it can't be written (outside the region, unknown).
    fn set_block(&mut self, position: [i32; 3], state: &str) -> bool;
    /// Keeps a block entity's NBT (as vanilla saves it) at a position.
    fn set_block_entity(&mut self, position: [i32; 3], nbt: horizon_core::nbt::Compound) -> bool;
}

/// Whoever places the features the generator can't.
pub trait ForeignFeatures: Send + Sync {
    /// Whether it places this feature at all (asked once per generator, per feature).
    fn places(&self, feature: &str) -> bool;
    /// Places one; whether it placed anything.
    fn place(&self, placement: &ForeignPlacement<'_>, world: &mut dyn ForeignWorld) -> bool;
    /// Whether a block of theirs lasts on that ground (`canSurvive`), by the state strings of both ([`state_string`]), which
    /// `name` gives; `None` for a block that isn't theirs. Asked for every plant placed: the answers are to be kept.
    fn lasts_on(
        &self,
        _state: crate::registry::BlockStateId,
        _ground: crate::registry::BlockStateId,
        _name: &dyn Fn(crate::registry::BlockStateId) -> Option<String>,
    ) -> Option<bool> {
        None
    }
}

static FOREIGN: RwLock<Option<Arc<dyn ForeignFeatures>>> = RwLock::new(None);

/// Whether a placer of foreign features and structures is on its way (a Java mods' runtime that
/// starts beside the game): until it is, chunks wait for it ([`wait_for_foreign`]) rather than
/// generate without the mods' features and structures for good.
static PENDING: (std::sync::Mutex<bool>, std::sync::Condvar) =
    (std::sync::Mutex::new(false), std::sync::Condvar::new());

/// How long a chunk waits for a placer on its way, at most.
const PENDING_WAIT: std::time::Duration = std::time::Duration::from_secs(300);

/// Says a placer is on its way (`true`), or that it came or never will (`false`).
pub fn set_foreign_pending(pending: bool) {
    let (lock, ready) = &PENDING;
    *lock.lock().unwrap_or_else(|e| e.into_inner()) = pending;
    if !pending {
        ready.notify_all();
    }
}

/// Whether a placer is on its way ([`set_foreign_pending`]): new land waits, what is saved needn't.
pub fn foreign_is_pending() -> bool {
    *PENDING.0.lock().unwrap_or_else(|e| e.into_inner())
}

/// Waits while a placer is on its way ([`set_foreign_pending`]), [`PENDING_WAIT`] at most.
pub fn wait_for_foreign() {
    let (lock, ready) = &PENDING;
    let pending = lock.lock().unwrap_or_else(|e| e.into_inner());
    if !*pending {
        return;
    }
    let (_pending, timeout) = ready
        .wait_timeout_while(pending, PENDING_WAIT, |p| *p)
        .unwrap_or_else(|e| e.into_inner());
    if timeout.timed_out() {
        log::warn!(
            "Horizon: the Java mods' features weren't ready in time; this chunk goes on without them"
        );
    }
}

/// Installs (or, with `None`, removes) the placer of foreign features.
pub fn set_foreign_features(placer: Option<Arc<dyn ForeignFeatures>>) {
    *FOREIGN.write().unwrap_or_else(|e| e.into_inner()) = placer;
}

/// The placer installed now.
pub fn foreign_features() -> Option<Arc<dyn ForeignFeatures>> {
    FOREIGN.read().unwrap_or_else(|e| e.into_inner()).clone()
}

/// `minecraft:oak_log[axis=y]` for a state of `registry`.
pub fn state_string(
    registry: &crate::registry::BlockRegistry,
    id: crate::registry::BlockStateId,
) -> Option<String> {
    let state = registry.state(id)?;
    if state.properties.is_empty() {
        return Some(state.name.clone());
    }
    let props: Vec<String> = state
        .properties
        .iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect();
    Some(format!("{}[{}]", state.name, props.join(",")))
}

/// The state `minecraft:oak_log[axis=y]` names in `registry`: its block's default with the
/// properties given (unknown properties or values: `None`).
pub fn parse_state_string(
    registry: &crate::registry::BlockRegistry,
    text: &str,
) -> Option<crate::registry::BlockStateId> {
    let (name, props) = match text.split_once('[') {
        Some((n, rest)) => (n, rest.strip_suffix(']')?),
        None => (text, ""),
    };
    let default = registry.default_state(name)?;
    let mut state = registry.state(default)?.clone();
    for pair in props.split(',').filter(|p| !p.is_empty()) {
        let (k, v) = pair.split_once('=')?;
        let slot = state.properties.get_mut(k)?;
        *slot = v.to_owned();
    }
    registry.id(&state)
}

#[cfg(test)]
mod region_log_tests {
    use super::RegionLog;

    /// A placement hears of each section written since the region's first, with the placement it was last written after;
    /// of what came before the first, nothing. Another region has another number.
    #[test]
    fn a_placement_hears_what_was_written_since_the_first() {
        let mut log = RegionLog::default();
        log.wrote([1, 2, 3]);
        let (region, call, changed) = log.next();
        assert_eq!((call, changed.len()), (1, 0));
        log.wrote([-1, 70, 33]);
        log.wrote([0, 0, 0]);
        let (same, call, _) = log.next();
        assert_eq!((same, call), (region, 2));
        log.wrote([-16, 64, 47]);
        let (_, call, mut changed) = log.next();
        changed.sort();
        assert_eq!((call, changed), (3, vec![([-1, 4, 2], 2), ([0, 0, 0], 1)]));
        assert_ne!(RegionLog::default().next().0, region);
    }
}
