// game-module-visibility: pub(crate)
//! The older versions' mods' own villager professions (Immersive Engineering's engineer), beside the native mods' declarations.
//! `content120::professions` wrote them with the content; one the game could not take is left out here, as it would refuse the
//! whole world for it.
#![cfg(feature = "java-mods-121")]

use horizon_client::mobs::villager::ResolvedProfessions;
use horizon_world::chunk::BlockState;
use horizon_world::registry::{BlockStateId, BlockRegistry as Registry};
use serde_json::Value;
use std::path::Path;
use std::sync::Mutex;

type Declared = (String, mod_api::ProfessionDefinition);

/// By the folder their content is in.
static THEIRS: Mutex<Vec<(std::path::PathBuf, Vec<Value>)>> = Mutex::new(Vec::new());

/// Those of the content in `cache`.
pub(super) fn remember(cache: &Path) {
    let read = std::fs::read(cache.join(horizon_jvm_remote::content120::PROFESSIONS)).ok();
    let read: Vec<Value> = read.and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    let mut theirs = THEIRS.lock().unwrap_or_else(|e| e.into_inner());
    theirs.retain(|(from, _)| from != cache);
    theirs.push((cache.to_owned(), read));
}

fn definition(json: &Value) -> Option<mod_api::ProfessionDefinition> {
    let id = |v: &Value| mod_api::Identifier::parse(v.as_str()?).ok();
    let mut workstations = Vec::new();
    for work in json["work"].as_array()? {
        let properties = work["properties"].as_object().into_iter().flatten();
        workstations.push(mod_api::ProfessionWorkstation {
            poi: mod_api::PoiKey(id(&work["poi"])?),
            block: id(&work["block"])?,
            properties: properties.filter_map(|(k, v)| Some((k.clone(), v.as_str()?.to_owned()))).collect(),
        });
    }
    let mut pois: Vec<mod_api::PoiKey> = Vec::new();
    for work in &workstations {
        if !pois.contains(&work.poi) {
            pois.push(work.poi.clone());
        }
    }
    let trades = json["trades"].as_object()?.iter();
    Some(mod_api::ProfessionDefinition {
        key: mod_api::ProfessionKey(id(&json["id"])?),
        workstations,
        held_poi: pois.clone(),
        acquirable_poi: pois,
        requested_items: Vec::new(),
        secondary_blocks: json["secondary"].as_array()?.iter().filter_map(id).collect(),
        // (Vanilla's, only those every version has.)
        work_sound: id(&json["sound"]).filter(|s| s.namespace() != "minecraft" || s.path().starts_with("entity.villager.work_")),
        trades: trades.filter_map(|(level, set)| Some((level.parse().ok()?, mod_api::TradeSetKey(id(set)?)))).collect(),
    })
}

/// The states `definition`'s job sites are, for the check of all together.
fn states(definition: &mod_api::ProfessionDefinition, registry: &Registry) -> Option<Vec<(String, Vec<BlockState>)>> {
    let mut all = Vec::new();
    for work in &definition.workstations {
        let name = work.block.to_string();
        registry.default_state(&name)?;
        let found: Vec<BlockState> = (0..registry.len())
            .filter_map(|i| registry.state(BlockStateId(i as u32)))
            .filter(|s| s.name == name && work.properties.iter().all(|(k, v)| s.properties.get(k) == Some(v)))
            .cloned()
            .collect();
        if found.is_empty() {
            return None;
        }
        all.push((work.poi.0.to_string(), found));
    }
    Some(all)
}

/// Whether profession `id` is one of the Java mods'.
pub(crate) fn is_theirs(id: &str) -> bool {
    let theirs = THEIRS.lock().unwrap_or_else(|e| e.into_inner());
    theirs.iter().flat_map(|(_, all)| all).any(|p| p["id"] == id)
}

/// `declared`, the native mods', with the Java mods' after them: those that go with the ones before.
pub(crate) fn with_theirs(mut declared: Vec<Declared>, registry: &Registry) -> Vec<Declared> {
    let theirs = THEIRS.lock().unwrap_or_else(|e| e.into_inner());
    let mut sites: Vec<(String, Vec<BlockState>)> = declared.iter().filter_map(|(_, d)| states(d, registry)).flatten().collect();
    for json in theirs.iter().flat_map(|(_, all)| all) {
        let Some(mut definition) = definition(json) else { continue };
        definition.secondary_blocks.retain(|b| registry.default_state(&b.to_string()).is_some());
        let key = definition.key.0.to_string();
        let Some(more) = states(&definition, registry) else {
            log::info!("the mods' villager profession {key} has no job site here; left out");
            continue;
        };
        let (mut all, mut with) = (sites.clone(), declared.clone());
        all.extend(more);
        with.push((definition.key.0.namespace().to_owned(), definition));
        let refused = match horizon_world::poi::PoiSnapshot::prepare(all.clone()) {
            Err(e) => Some(e),
            Ok(_) => ResolvedProfessions::prepare(with.clone(), |_, _| true).err().map(|e| format!("{e:?}")),
        };
        if let Some(why) = refused {
            log::info!("the mods' villager profession {key} is left out: {why}");
            continue;
        }
        (sites, declared) = (all, with);
    }
    declared
}
