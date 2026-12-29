//! The 1.20.1 mods' own features in Horizon's generator (phase 6b). A feature of a mod's own
//! type (Farmer's Delight's `wild_crop`) has no Rust implementation, so the generator hands it
//! to the runtime (horizon-world's `worldgen::foreign`), which places it with the mod's own
//! code on the chunks being decorated: reads from the region, writes into it as they happen.

use super::{DATA_VERSION_120, worldgen_runtime};
use horizon_jvm_remote::boot120::Loader;
use horizon_jvm_remote::mirror120::{PlaceFeature, Region120};
use horizon_world::worldgen::foreign::{ForeignFeatures, ForeignPlacement, ForeignWorld};
use horizon_world::worldgen::structure::foreign::{
    ForeignStart, ForeignStartWorld, ForeignStructures,
};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

#[cfg(feature = "java-mods-121")]
use super::super::java_mods_121 as j121;

/// Without the 1.21.1 bridge no set, structure or feature is its: the calls below never run.
#[cfg(not(feature = "java-mods-121"))]
mod j121 {
    use horizon_jvm_remote::mirror120::{PlaceFeature, StructureStart120, World120};
    use horizon_jvm_remote::mirror121::Outcome;

    pub(super) fn owns(_: &str) -> bool {
        false
    }
    pub(super) fn waited() -> std::time::Duration {
        std::time::Duration::ZERO
    }
    pub(super) fn lasts_on(_: &str, _: &str) -> Result<bool, String> {
        Err("the 1.21.1 bridge is not built".into())
    }
    pub(super) fn placement_chunk(_: &str, _: i64, _: [i32; 2]) -> Result<bool, String> {
        Err("the 1.21.1 bridge is not built".into())
    }
    pub(super) fn structure_start(
        _: &dyn World120,
        _: &str,
        _: &str,
        _: i64,
        _: [i32; 2],
    ) -> Result<Option<StructureStart120>, String> {
        Err("the 1.21.1 bridge is not built".into())
    }
    pub(super) fn structure_place(
        _: &dyn World120,
        _: &str,
        _: i64,
        _: i64,
        _: [i32; 2],
        _: i32,
    ) -> Result<(bool, Outcome), String> {
        Err("the 1.21.1 bridge is not built".into())
    }
    pub(super) fn place_feature(_: &dyn World120, _: &PlaceFeature) -> Result<(bool, Outcome), String> {
        Err("the 1.21.1 bridge is not built".into())
    }
}

/// The mods' features, each with its runtime: both runtimes' in Horizon's one generator.
struct Features120 {
    features: HashMap<String, Loader>,
    /// The 1.21.1 runtime's, which has a runtime of its own (java_mods_121).
    features_121: HashSet<String>,
}

/// What each runtime gave the generator so far ([`install`]): the generator's sets are made
/// again from them as each runtime comes up.
#[derive(Default)]
struct Installed {
    features: HashMap<String, Loader>,
    features_121: HashSet<String>,
    types_121: HashSet<String>,
    placements_121: HashSet<String>,
    types: HashMap<String, Loader>,
    placements: HashMap<String, Loader>,
    recipes: Vec<horizon_client::mod_list::ForeignRecipe>,
}

static INSTALLED: Mutex<Option<Installed>> = Mutex::new(None);

/// A structure start's handle as Horizon keeps it: the Forge runtime's with this bit, so its
/// pieces go back to the runtime that made it.
const FORGE_HANDLE: i64 = 1 << 62;
/// The 1.21.1 runtime's, likewise.
const HANDLE_121: i64 = 1 << 61;

/// Whether a mod's block lasts on a ground, by state ids: `None` for one that is no mod's. Few pairs come up, over and over.
type Lasts = HashMap<(u32, u32), Option<bool>>;
static LASTS: std::sync::RwLock<Option<Lasts>> = std::sync::RwLock::new(None);

impl ForeignFeatures for Features120 {
    fn lasts_on(
        &self,
        state: horizon_world::registry::BlockStateId,
        ground: horizon_world::registry::BlockStateId,
        name: &dyn Fn(horizon_world::registry::BlockStateId) -> Option<String>,
    ) -> Option<bool> {
        let key = (state.0, ground.0);
        if let Some(known) = LASTS.read().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|l| l.get(&key)) {
            return *known;
        }
        let plant = name(state)?;
        let answer = if plant.starts_with("minecraft:") {
            None
        } else {
            let ground = name(ground)?;
            let said: Result<bool, String> = if j121::owns(plant.split('[').next().unwrap_or_default()) {
                j121::lasts_on(&plant, &ground)
            } else if super::is_mods_id(plant.split('[').next().unwrap_or_default()) {
                let _route = super::route_id(&plant);
                match worldgen_runtime() {
                    Some(mut guard) => match guard.as_mut() {
                        Some(runtime) => runtime.lasts_on(&plant, &ground),
                        None => return None,
                    },
                    None => return None,
                }
            } else {
                Err(String::new())
            };
            match said {
                Ok(lasts) => Some(lasts),
                Err(e) if e.is_empty() => None,
                Err(e) => {
                    failed_once(&plant, &e);
                    None
                }
            }
        };
        LASTS.write().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(key, answer);
        answer
    }

    fn places(&self, feature: &str) -> bool {
        self.features.contains_key(feature) || self.features_121.contains(feature)
    }

    fn place(&self, placement: &ForeignPlacement<'_>, world: &mut dyn ForeignWorld) -> bool {
        if self.features_121.contains(placement.feature) {
            return place_121(placement, world);
        }
        let _route = self
            .features
            .get(placement.feature)
            .map(|l| super::route(*l));
        let place = PlaceFeature {
            dimension: world.dimension(),
            feature: placement.feature.to_owned(),
            world_seed: placement.world_seed,
            chunk: placement.chunk,
            index: placement.index,
            step: placement.step,
            origin: placement.origin,
            region: placement.region as i64,
            call: placement.call as i32,
            changed: placement.changed.iter().flat_map(|([x, y, z], call)| [*x, *y, *z, *call as i32]).collect(),
        };
        let Some(mut guard) = worldgen_runtime() else {
            return false;
        };
        let Some(runtime) = guard.as_mut() else {
            return false;
        };
        let mut region = Region { world };
        let placed = match runtime.place_feature(&mut region, &place) {
            Ok(placed) => placed,
            Err(e) => {
                failed_once(placement.feature, &e);
                false
            }
        };
        count(placed);
        placed
    }
}

/// The mods' own structure types, made and placed by the runtime (phase 6h).
struct Structures120 {
    types_121: HashSet<String>,
    placements_121: HashSet<String>,
    types: HashMap<String, Loader>,
    /// The mods' own placement types of structure sets (YUNG's), decided by their code.
    placements: HashMap<String, Loader>,
    /// Their answers by set and chunk: a chunk's sets are asked again for each neighbour's
    /// exclusion zones and for `/locate`.
    answered: std::sync::Mutex<std::collections::HashMap<(String, i64, [i32; 2]), bool>>,
}

impl ForeignStructures for Structures120 {
    fn generates(&self, structure_type: &str) -> bool {
        self.types.contains_key(structure_type) || self.types_121.contains(structure_type)
    }

    fn places(&self, placement_type: &str) -> bool {
        self.placements.contains_key(placement_type) || self.placements_121.contains(placement_type)
    }

    fn placement_chunk(&self, set: &str, world_seed: i64, chunk: [i32; 2]) -> bool {
        let key = (set.to_owned(), world_seed, chunk);
        if let Some(&known) = self
            .answered
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&key)
        {
            return known;
        }
        // The set's mod's runtime (its namespace's).
        let _route = super::route_id(set);
        let answer = if j121::owns(set) {
            match j121::placement_chunk(set, world_seed, chunk) {
                Ok(placed) => placed,
                Err(e) => {
                    failed_once(set, &e);
                    return false;
                }
            }
        } else {
            let Some(mut guard) = worldgen_runtime() else {
                return false;
            };
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            match runtime.placement_chunk(set, world_seed, chunk) {
                Ok(placed) => placed,
                Err(e) => {
                    failed_once(set, &e);
                    // Not remembered: a busy runtime may answer next time.
                    return false;
                }
            }
        };
        let mut answered = self.answered.lock().unwrap_or_else(|e| e.into_inner());
        if answered.len() > 200_000 {
            answered.clear();
        }
        answered.insert(key, answer);
        answer
    }

    fn start(
        &self,
        structure: &str,
        world_seed: i64,
        chunk: [i32; 2],
        world: &mut dyn ForeignStartWorld,
    ) -> Option<ForeignStart> {
        if j121::owns(structure) {
            let dimension = world.dimension();
            let region = StartWorld(std::cell::RefCell::new(world));
            return match j121::structure_start(&region, &dimension, structure, world_seed, chunk) {
                Ok(start) => start.map(|s| ForeignStart {
                    handle: s.handle | HANDLE_121,
                    position: s.position,
                    boxes: s.boxes,
                }),
                Err(e) => {
                    failed_once(structure, &e);
                    None
                }
            };
        }
        let _route = super::route_id(structure);
        let forge = super::current() == Loader::Forge;
        let mut guard = worldgen_runtime()?;
        let runtime = guard.as_mut()?;
        let dimension = world.dimension();
        let mut region = StartRegion { world };
        match runtime.structure_start(
            &mut region,
            &dimension,
            structure,
            world_seed,
            chunk,
        ) {
            Ok(start) => start.map(|s| ForeignStart {
                handle: if forge {
                    s.handle | FORGE_HANDLE
                } else {
                    s.handle
                },
                position: s.position,
                boxes: s.boxes,
            }),
            Err(e) => {
                failed_once(structure, &e);
                None
            }
        }
    }

    fn place(
        &self,
        handle: i64,
        world_seed: i64,
        chunk: [i32; 2],
        step: i32,
        world: &mut dyn ForeignWorld,
    ) -> bool {
        if handle & HANDLE_121 != 0 {
            let handle = handle & !HANDLE_121;
            let dimension = world.dimension();
            let result = {
                let region = RegionWorld(std::cell::RefCell::new(&mut *world), Default::default());
                j121::structure_place(&region, &dimension, handle, world_seed, chunk, step)
            };
            let (placed, outcome) = match result {
                Ok(done) => done,
                Err(e) => {
                    failed_once("a structure start", &e);
                    return false;
                }
            };
            apply_outcome_121(&outcome, world);
            return placed;
        }
        let (loader, handle) = if handle & FORGE_HANDLE != 0 {
            (Loader::Forge, handle & !FORGE_HANDLE)
        } else {
            (Loader::Fabric, handle)
        };
        let _route = super::route(loader);
        let Some(mut guard) = worldgen_runtime() else {
            return false;
        };
        let Some(runtime) = guard.as_mut() else {
            return false;
        };
        let dimension = world.dimension();
        let mut region = Region { world };
        runtime
            .structure_place(
                &mut region,
                &dimension,
                handle,
                world_seed,
                chunk,
                0,
                step,
            )
            .unwrap_or_else(|e| {
                failed_once("a structure start", &e);
                false
            })
    }
}

/// A start being made, as the runtime's side asks it: heights of Horizon's terrain.
struct StartRegion<'a> {
    world: &'a mut dyn ForeignStartWorld,
}

impl Region120 for StartRegion<'_> {
    fn block_state(&mut self, _: i32, _: i32, _: i32) -> Option<String> {
        None
    }
    fn height(&mut self, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.world.height(heightmap, x, z)
    }
    fn takes_biome(&mut self, pos: [i32; 3]) -> bool {
        self.world.takes_biome(pos)
    }
    fn biome(&mut self, _: i32, _: i32, _: i32) -> Option<String> {
        None
    }
    fn set_block(&mut self, _: [i32; 3], _: &str) {}
    fn set_block_entity(&mut self, _: [i32; 3], _: &str) {}
}

/// What placing cost so far: by feature, how often, the time the runtime took (the wait for it too), and what it asked
/// of the chunks. The dearest are said now and then ([`count`]).
#[derive(Default)]
struct Cost {
    times: u64,
    spent: std::time::Duration,
    waited: std::time::Duration,
    asked: [u64; 3],
}

static COST: Mutex<Option<HashMap<String, Cost>>> = Mutex::new(None);

fn cost(feature: &str, spent: std::time::Duration, waited: std::time::Duration, asked: [u64; 3]) {
    let mut all = COST.lock().unwrap_or_else(|e| e.into_inner());
    let all = all.get_or_insert_default();
    if !all.contains_key(feature) {
        all.insert(feature.to_owned(), Cost::default());
    }
    if let Some(one) = all.get_mut(feature) {
        one.times += 1;
        one.spent += spent;
        one.waited += waited;
        for (sum, n) in one.asked.iter_mut().zip(asked) {
            *sum += n;
        }
    }
}

fn say_cost() {
    let all = COST.lock().unwrap_or_else(|e| e.into_inner());
    let Some(all) = all.as_ref() else { return };
    let mut dearest: Vec<_> = all.iter().collect();
    dearest.sort_by_key(|(_, c)| std::cmp::Reverse(c.spent));
    let sum = |f: &dyn Fn(&Cost) -> u64| all.values().map(f).sum::<u64>();
    log::info!(
        "Java mods' features so far: {} ms placing, {} ms waiting for the runtime; asked {} blocks, {} heights, {} biomes; dearest: {}",
        sum(&|c| c.spent.as_millis() as u64),
        sum(&|c| c.waited.as_millis() as u64),
        sum(&|c| c.asked[0]),
        sum(&|c| c.asked[1]),
        sum(&|c| c.asked[2]),
        dearest
            .iter()
            .take(6)
            .map(|(name, c)| format!("{name} {}x {} ms {} blocks", c.times, c.spent.as_millis(), c.asked[0]))
            .collect::<Vec<_>>()
            .join(", ")
    );
}

/// How many placements were asked and how many placed something, said now and then.
fn count(placed: bool) {
    use std::sync::atomic::{AtomicU64, Ordering};
    static ASKED: AtomicU64 = AtomicU64::new(0);
    static PLACED: AtomicU64 = AtomicU64::new(0);
    let asked = ASKED.fetch_add(1, Ordering::Relaxed) + 1;
    let placed = PLACED.fetch_add(u64::from(placed), Ordering::Relaxed) + u64::from(placed);
    if asked.is_power_of_two() || asked.is_multiple_of(1000) {
        log::info!("Java mods' features: {placed} of {asked} placements placed something");
        if asked.is_multiple_of(1000) {
            say_cost();
        }
    }
}

/// Said once per feature: one that fails fails in every chunk.
fn failed_once(feature: &str, e: &str) {
    static SAID: std::sync::Mutex<Option<HashSet<String>>> = std::sync::Mutex::new(None);
    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
    if said
        .get_or_insert_with(HashSet::new)
        .insert(feature.to_owned())
    {
        log::warn!("1.20.1 mods: their feature {feature} was not placed: {e}");
    }
}

/// The region as the runtime's side asks it.
struct Region<'a, 'w> {
    world: &'a mut (dyn ForeignWorld + 'w),
}

impl Region120 for Region<'_, '_> {
    fn block_state(&mut self, x: i32, y: i32, z: i32) -> Option<String> {
        self.world.block([x, y, z])
    }
    fn height(&mut self, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.world.height(heightmap, x, z)
    }
    fn base_height(&mut self, dimension: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        if self.world.dimension() != dimension { None } else { self.world.base_height(heightmap, x, z) }
    }
    fn biome(&mut self, x: i32, y: i32, z: i32) -> Option<String> {
        self.world.biome([x, y, z])
    }
    fn set_block(&mut self, pos: [i32; 3], state: &str) {
        let state = state_from_120(state);
        if !self.world.set_block(pos, &state) {
            static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
            if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
                log::info!("1.20.1 mods: a feature's {state} at {pos:?} was not set (said once)");
            }
        }
    }
    fn set_block_entity(&mut self, pos: [i32; 3], snbt: &str) {
        if let Ok((horizon_core::nbt::Tag::Compound(nbt), _)) =
            horizon_core::nbt::parse_snbt(snbt)
        {
            self.world.set_block_entity(pos, nbt);
        }
    }
}

/// A 1.20.1 state's name as 26.3 names it, through vanilla's own fixes (`minecraft:grass` is
/// `minecraft:short_grass` since 1.20.3).
pub(super) fn state_from_120(state: &str) -> String {
    use horizon_world::datafix::{self, schema::Ty};
    use horizon_core::nbt::Tag;
    let mut tag = Tag::String(state.into());
    datafix::update(
        Ty::FlatBlockState,
        &mut tag,
        DATA_VERSION_120,
        horizon_core::version::DATA_VERSION,
    );
    match tag {
        Tag::String(fixed) => fixed.to_string_lossy(),
        _ => state.to_owned(),
    }
}

/// `loader`'s runtime is up: Horizon's generator hands it its mods' own features from now on,
/// beside the other runtime's.
pub(super) fn install(loader: Loader, runtime: &mut horizon_jvm_remote::boot120::Runtime120) {
    let features: HashSet<String> = match runtime.mod_features() {
        Ok(features) => features.into_iter().collect(),
        Err(e) => {
            log::warn!("1.20.1 mods: their features can't be listed: {e}");
            return;
        }
    };
    log::info!(
        "1.20.1 mods: {} feature(s) of theirs for the generator",
        features.len()
    );
    // The mods' recipes of their own types, for recipe viewers (they're not Horizon's).
    let recipes = match runtime.mod_recipes() {
        Ok(json) => {
            let recipes = foreign_recipes(&json);
            if !recipes.is_empty() {
                log::info!(
                    "1.20.1 mods: {} recipe(s) of their own types for recipe viewers",
                    recipes.len()
                );
            }
            recipes
        }
        Err(e) => {
            log::warn!("1.20.1 mods: their recipes can't be listed: {e}");
            Vec::new()
        }
    };
    let types = runtime.mod_structure_types().unwrap_or_else(|e| {
        log::warn!("1.20.1 mods: their structure types can't be listed: {e}");
        Vec::new()
    });
    let placements = runtime.mod_placement_types().unwrap_or_else(|e| {
        log::warn!("1.20.1 mods: their structure placements can't be listed: {e}");
        Vec::new()
    });
    if !types.is_empty() {
        log::info!(
            "1.20.1 mods: their structure types for the generator: {}",
            types.join(", ")
        );
    }
    if !placements.is_empty() {
        log::info!(
            "1.20.1 mods: their structure placements for the generator: {}",
            placements.join(", ")
        );
    }
    let mut installed = INSTALLED.lock().unwrap_or_else(|e| e.into_inner());
    let all = installed.get_or_insert_with(Installed::default);
    for feature in features {
        all.features.entry(feature).or_insert(loader);
    }
    for t in types {
        all.types.entry(t).or_insert(loader);
    }
    for p in placements {
        all.placements.entry(p).or_insert(loader);
    }
    all.recipes.extend(recipes);
    horizon_world::worldgen::foreign::set_foreign_features(Some(Arc::new(Features120 {
        features: all.features.clone(),
        features_121: all.features_121.clone(),
    })));
    horizon_client::mod_list::set_foreign_recipes(all.recipes.clone());
    if !all.types.is_empty() || !all.placements.is_empty() {
        horizon_world::worldgen::structure::foreign::set_foreign_structures(Some(Arc::new(
            Structures120 {
                types_121: all.types_121.clone(),
                placements_121: all.placements_121.clone(),
                types: all.types.clone(),
                placements: all.placements.clone(),
                answered: Default::default(),
            },
        )));
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_1_20_1_state_is_named_as_26_3_names_it() {
        assert_eq!(
            super::state_from_120("minecraft:grass"),
            "minecraft:short_grass"
        );
        assert_eq!(
            super::state_from_120("farmersdelight:wild_carrots"),
            "farmersdelight:wild_carrots"
        );
        assert_eq!(
            super::state_from_120("minecraft:oak_log[axis=y]"),
            "minecraft:oak_log[axis=y]"
        );
    }
}

/// The 1.21.1 runtime is up: Horizon's generator hands it its mods' own features too.
pub(in crate::game) fn install_121(
    features: Vec<String>,
    types: Vec<String>,
    placements: Vec<String>,
) {
    if features.is_empty() && types.is_empty() && placements.is_empty() {
        return;
    }
    log::info!("1.21.1 mods: {} feature(s) of theirs for the generator", features.len());
    let mut installed = INSTALLED.lock().unwrap_or_else(|e| e.into_inner());
    let all = installed.get_or_insert_with(Installed::default);
    all.features_121.extend(features);
    all.types_121.extend(types);
    all.placements_121.extend(placements);
    horizon_world::worldgen::foreign::set_foreign_features(Some(Arc::new(Features120 {
        features: all.features.clone(),
        features_121: all.features_121.clone(),
    })));
    if !all.types.is_empty() || !all.placements.is_empty() || !all.types_121.is_empty() || !all.placements_121.is_empty() {
        horizon_world::worldgen::structure::foreign::set_foreign_structures(Some(Arc::new(
            Structures120 {
                types_121: all.types_121.clone(),
                placements_121: all.placements_121.clone(),
                types: all.types.clone(),
                placements: all.placements.clone(),
                answered: Default::default(),
            },
        )));
    }
}

/// The chunk being decorated as the 1.21.1 runtime reads it (heights and biomes too).
struct RegionWorld<'a, 'w>(
    std::cell::RefCell<&'a mut (dyn ForeignWorld + 'w)>,
    /// How many blocks, heights and biomes were asked ([`cost`]).
    [std::cell::Cell<u64>; 3],
);

impl horizon_jvm_remote::mirror120::World120 for RegionWorld<'_, '_> {
    fn block_state(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.1[0].set(self.1[0].get() + 1);
        self.0.borrow_mut().block([x, y, z])
    }
    fn heights(&self, dimension: &str, heightmap: &str, chunk: [i32; 2]) -> Option<Vec<i32>> {
        let (x, z) = (chunk[0] << 4, chunk[1] << 4);
        (0..256).map(|i| self.height(dimension, heightmap, x + (i & 15), z + (i >> 4))).collect()
    }
    fn section_numbers(&self, _: &str, corner: [i32; 3], out: &mut [u32; 4096]) -> bool {
        let read = self.0.borrow_mut().section_ids(corner, out);
        self.1[0].set(self.1[0].get() + if read { 4096 } else { 0 });
        read
    }
    fn state_number(&self, _: &str, x: i32, y: i32, z: i32) -> Option<u32> {
        self.1[0].set(self.1[0].get() + 1);
        self.0.borrow_mut().block_id([x, y, z]).map(|id| u32::from(id.0))
    }
    fn height(&self, _: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.1[1].set(self.1[1].get() + 1);
        self.0.borrow_mut().height(heightmap, x, z)
    }
    fn base_height(&self, dimension: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.1[1].set(self.1[1].get() + 1);
        let mut world = self.0.borrow_mut();
        if world.dimension() != dimension { None } else { world.base_height(heightmap, x, z) }
    }
    fn biome(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.1[2].set(self.1[2].get() + 1);
        self.0.borrow_mut().biome([x, y, z])
    }
}

/// One of the 1.21.1 mods' features, placed with their code; what it set goes into the chunks.
fn place_121(placement: &ForeignPlacement<'_>, world: &mut dyn ForeignWorld) -> bool {
    let place = PlaceFeature {
        dimension: world.dimension(),
        feature: placement.feature.to_owned(),
        world_seed: placement.world_seed,
        chunk: placement.chunk,
        index: placement.index,
        step: placement.step,
        origin: placement.origin,
        region: placement.region as i64,
        call: placement.call as i32,
        changed: placement.changed.iter().flat_map(|([x, y, z], call)| [*x, *y, *z, *call as i32]).collect(),
    };
    let result = {
        let region = RegionWorld(std::cell::RefCell::new(&mut *world), Default::default());
        let (started, waited) = (std::time::Instant::now(), j121::waited());
        let result = j121::place_feature(&region, &place);
        let waited = j121::waited().saturating_sub(waited);
        cost(placement.feature, started.elapsed().saturating_sub(waited), waited, region.1.each_ref().map(|n| n.get()));
        result
    };
    let (placed, outcome) = match result {
        Ok(done) => done,
        Err(e) => {
            failed_once(placement.feature, &e);
            return false;
        }
    };
    apply_outcome_121(&outcome, world);
    count(placed);
    placed
}

/// What the 1.21.1 runtime's code set while placing, into the chunks being decorated.
fn apply_outcome_121(outcome: &horizon_jvm_remote::mirror121::Outcome, world: &mut dyn ForeignWorld) {
    for set in &outcome.set {
        world.set_block(set.pos, &state_from_120(&set.state));
    }
    for entity in &outcome.block_entities {
        if let Ok((horizon_core::nbt::Tag::Compound(nbt), _)) =
            horizon_core::nbt::parse_snbt(&entity.snbt)
        {
            world.set_block_entity(entity.pos, nbt);
        }
    }
}

/// A start being made, as the 1.21.1 runtime reads it: heights of Horizon's terrain.
struct StartWorld<'a, 'w>(std::cell::RefCell<&'a mut (dyn ForeignStartWorld + 'w)>);

impl horizon_jvm_remote::mirror120::World120 for StartWorld<'_, '_> {
    fn block_state(&self, _: &str, _: i32, _: i32, _: i32) -> Option<String> {
        None
    }
    fn height(&self, _: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        self.0.borrow_mut().height(heightmap, x, z)
    }
    fn takes_biome(&self, pos: [i32; 3]) -> bool {
        self.0.borrow_mut().takes_biome(pos)
    }
}

/// The 1.21.1 runtime's own-typed recipes (its `modRecipes` answer), added beside the 1.20.1
/// runtimes' for the recipe viewers.
pub(in crate::game) fn add_recipes_121(json: &str) {
    let recipes = foreign_recipes(json);
    if recipes.is_empty() {
        return;
    }
    log::info!(
        "1.21.1 mods: {} recipe(s) of their own types for recipe viewers",
        recipes.len()
    );
    let mut installed = INSTALLED.lock().unwrap_or_else(|e| e.into_inner());
    let all = installed.get_or_insert_with(Installed::default);
    all.recipes.extend(recipes);
    horizon_client::mod_list::set_foreign_recipes(all.recipes.clone());
}

/// The runtime's `modRecipes` answer as recipes; anything unreadable is left out.
fn foreign_recipes(json: &str) -> Vec<horizon_client::mod_list::ForeignRecipe> {
    let Ok(serde_json::Value::Array(all)) = serde_json::from_str::<serde_json::Value>(json) else {
        return Vec::new();
    };
    let text = |v: &serde_json::Value| v.as_str().map(str::to_owned);
    all.iter()
        .filter_map(|r| {
            Some(horizon_client::mod_list::ForeignRecipe {
                id: text(&r["id"])?,
                kind: text(&r["type"])?,
                inputs: r["inputs"]
                    .as_array()?
                    .iter()
                    .map(|slot| {
                        slot.as_array()
                            .map(|items| items.iter().filter_map(text).collect())
                            .unwrap_or_default()
                    })
                    .collect(),
                outputs: r["outputs"]
                    .as_array()?
                    .iter()
                    .filter_map(|o| {
                        Some((text(&o["item"])?, o["count"].as_u64().unwrap_or(1) as u32))
                    })
                    .collect(),
                station: text(&r["station"]),
                ticks: r["time"].as_u64().unwrap_or(0) as u32,
                experience: r["experience"].as_f64().unwrap_or(0.0) as f32,
                container: text(&r["container"]),
            })
        })
        .collect()
}

#[cfg(test)]
mod recipe_tests {
    #[test]
    fn the_runtimes_recipes_are_read_and_bad_ones_left_out() {
        let json = r#"[
            {"id":"farmersdelight:cooking/beef_stew","type":"farmersdelight:cooking",
             "inputs":[["minecraft:beef"],["minecraft:carrot","minecraft:potato"],[]],
             "outputs":[{"item":"farmersdelight:beef_stew","count":2}],
             "station":"farmersdelight:cooking_pot","time":200,"experience":1.0,
             "container":"minecraft:bowl"},
            {"id":"broken","inputs":[]}
        ]"#;
        let recipes = super::foreign_recipes(json);
        assert_eq!(recipes.len(), 1);
        let r = &recipes[0];
        assert_eq!(r.kind, "farmersdelight:cooking");
        assert_eq!(r.inputs[1], ["minecraft:carrot", "minecraft:potato"]);
        assert!(r.inputs[2].is_empty());
        assert_eq!(r.outputs, [("farmersdelight:beef_stew".to_owned(), 2)]);
        assert_eq!(r.station.as_deref(), Some("farmersdelight:cooking_pot"));
        assert_eq!((r.ticks, r.experience), (200, 1.0));
        assert_eq!(r.container.as_deref(), Some("minecraft:bowl"));
        assert!(super::foreign_recipes("not json").is_empty());
    }
}
