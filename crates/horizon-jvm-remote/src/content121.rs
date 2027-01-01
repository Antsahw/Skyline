//! The 1.21.1 mods' blocks, items and assets as Horizon content (`docs/java-bridge-121.md`, M2),
//! as [`crate::content120`] does for 1.20.1's: the running 1.21.1 runtime writes the oracle
//! facts of what the mods register (platform121's `Content121`), and `horizon-port-pack`'s
//! carry-over turns each jar into a folder content mod with them.
//!
//! What 1.21.1 changes for the carry-over: a jar's data is in 1.21's own folders (`recipe/`,
//! `loot_table/`, `tags/item/`), so the 1.20.1 renaming step finds nothing to rename, and an
//! item's numbers arrive as its default data components, which is the form 26.3 has.
//!
//! First slice: import, inventory, facts, carry, then what the facts give directly (creative
//! tabs, effects, foods, trades). Not yet: what the 1.20.1 side asks the running game for (loot
//! pools mods add, block and item tints, spawn eggs, items drawn by code, biome changes, runtime
//! resource packs, world generation as a data pack): the 1.21.1 mirror has not got those calls.

use crate::boot121::Runtime121;
use crate::content120::{
    BLOCK_TINTS, HELD_USES, LOOT_ADDED, PROFESSIONS, professions, biome_modifiers, carried, code_items, creative_tabs, entries_crc, held_uses,
    foods, item_tints, mob_effects, nested_jars, numbers, spawn_eggs, trades, vanilla_as_in_26_3,
};
use crate::wire::Value;
use std::path::{Path, PathBuf};

/// The version of what this module writes: bump it when the facts or the carry-over change, in the platform's Java too
/// (`Oracle121`, `Tints121`, `Render121`'s items...): another platform jar alone makes nothing again.
const FORMAT: u32 = 27;

/// The stamp of a set of jars: their names, sizes and modification times, and [`FORMAT`]. Not the bridge's own
/// platform jar: a big pack takes minutes to make again, and most of what changes there makes no content.
pub fn stamp(jars: &[PathBuf]) -> String {
    stamp_of(jars, false)
}

fn stamp_of(jars: &[PathBuf], with_platform: bool) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    FORMAT.hash(&mut hasher);
    "1.21.1".hash(&mut hasher);
    env!("CARGO_PKG_VERSION").hash(&mut hasher);
    let mut sorted = jars.to_vec();
    sorted.sort();
    for jar in &sorted {
        let platform = jar
            .file_name()
            .and_then(|n| n.to_str())
            .is_some_and(|n| n.starts_with("platform121") && n.ends_with(".jar"));
        if platform && !with_platform {
            continue;
        }
        jar.file_name().hash(&mut hasher);
        if platform && let Some(entries) = entries_crc(jar) {
            entries.hash(&mut hasher);
            continue;
        }
        if let Ok(meta) = std::fs::metadata(jar) {
            meta.len().hash(&mut hasher);
            if let Ok(t) = meta.modified() {
                t.hash(&mut hasher);
            }
        }
    }
    format!("{:016x}", hasher.finish())
}

/// The content mod folders built for `jars` under `cache` before, when their stamp matches.
pub fn cached(jars: &[PathBuf], cache: &Path) -> Option<Vec<PathBuf>> {
    let made = std::fs::read_to_string(cache.join("stamp")).ok()?;
    // The one of before 2026-12-28, which held the platform jar too: made with this very jar.
    if made.trim() != stamp(jars) {
        if made.trim() != stamp_of(jars, true) {
            return None;
        }
        let _ = std::fs::write(cache.join("stamp"), stamp(jars));
    }
    Some(carried(&cache.join("work")))
}

/// Builds the content mods of `jars` into `cache` with the running 1.21.1 runtime (booted with
/// these jars and the platform jar). `resources` is Horizon's prepared 26.3 folder
/// (`.local/horizon-client/26.3`): with it, vanilla's blocks are matched to 26.3's states and the
/// carry-over can use the game's own templates; without it the carry-over still runs, with
/// the facts as the runtime wrote them. Returns the folders to load.
pub fn build(
    runtime: &mut Runtime121,
    jars: &[PathBuf],
    resources: Option<&Path>,
    loader_jar: Option<&Path>,
    cache: &Path,
    log: &dyn Fn(String),
) -> Result<Vec<PathBuf>, String> {
    let _ = std::fs::remove_dir_all(cache);
    let work = cache.join("work");
    // NeoForge's convention tags (`c:barrels`...) are in its own jar, which the carry-over reads
    // from here: a mod's tags include them.
    if let Some(jar) = loader_jar {
        let dir = work.join("loader");
        std::fs::create_dir_all(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
        std::fs::copy(jar, dir.join("loader.jar"))
            .map_err(|e| format!("{}: {e}", jar.display()))?;
    }
    // An instance folder as the porter imports one: the jars in mods/, the game and loader named.
    let instance = cache.join("instance");
    let mods = instance.join("mods");
    std::fs::create_dir_all(&mods).map_err(|e| format!("{}: {e}", mods.display()))?;
    for jar in jars {
        let name = jar.file_name().ok_or("a jar without a name")?;
        std::fs::copy(jar, mods.join(name)).map_err(|e| format!("{}: {e}", jar.display()))?;
        let bytes = std::fs::read(jar).map_err(|e| format!("{}: {e}", jar.display()))?;
        nested_jars(&bytes, &mods, 4);
    }
    let loader = if runtime.is_neoforge() {
        serde_json::json!({"uid": "net.neoforged", "version": "21.1.268"})
    } else {
        serde_json::json!({"uid": "net.fabricmc.fabric-loader", "version": "0.20.1"})
    };
    let pack = serde_json::json!({
        "components": [
            {"uid": "net.minecraft", "version": crate::boot121::MINECRAFT},
            loader,
        ]
    });
    std::fs::write(instance.join("mmc-pack.json"), pack.to_string())
        .map_err(|e| format!("mmc-pack.json: {e}"))?;
    let log_line = |line: String| log(format!("1.21.1 mods' content: {line}"));
    // What the mods make in code (Moonlight's packs: Every Compat's blocks): into the jars' copies here, carried as theirs.
    let packs = cache.join("runtime_packs");
    match runtime.call_with("runtimePacks", &[Value::Str(packs.to_string_lossy().into_owned())]) {
        Ok(written) => {
            let made = crate::content120::code::add_runtime_packs(&written, &packs, &mods, &log_line);
            if made > 0 {
                log(format!("1.21.1 mods' content: {made} file(s) the mods make in code"));
            }
        }
        Err(e) => log(format!("1.21.1 mods' content: what the mods make in code is left out: {e}")),
    }
    horizon_port_pack::pipeline::import(&instance, &work, &log_line)?;
    let records = horizon_port_pack::pipeline::inventory(&work, true, &log_line)?;
    let facts = work.join("oracle/facts.json");
    let namespaces = runtime.facts(&facts)?;
    log(format!(
        "1.21.1 mods' content: the mods register in {}",
        if namespaces.is_empty() {
            "no namespace of their own"
        } else {
            &namespaces
        }
    ));
    let mapped = data_map_items(&facts, jars);
    if mapped > 0 {
        log(format!(
            "1.21.1 mods' content: {mapped} fuel or compost value(s) from their data maps"
        ));
    }
    if let Some(resources) = resources {
        vanilla_as_in_26_3(&facts, resources)?;
    }
    // Every jar is carried: its assets and data under its own namespaces.
    let all: Vec<String> = records.iter().map(|r| r.key.clone()).collect();
    horizon_port_pack::pipeline::carry(&work, resources, &all, &log_line)?;
    if let Some(resources) = resources {
        match runtime.call_with("borrowedModels", &[]) {
            Ok(json) => {
                let worn = wear_borrowed_models(&json, resources, &carried(&work));
                if worn > 0 {
                    log(format!("1.21.1 mods' content: {worn} block(s) wear another block's model by code"));
                }
            }
            Err(e) => log(format!("1.21.1 mods' content: models borrowed by code: {e}")),
        }
    }
    let hidden = crate::content120::hide_blocks_without_files(&facts, &carried(&work));
    if hidden > 0 {
        log(format!("1.21.1 mods' content: {hidden} block(s) only their code draws"));
    }
    // Their changes to vanilla's world generation (Terralith's overworld), as the 1.20.1 mods'.
    if let Some(resources) = resources {
        let pack = cache.join(crate::content120::WORLDGEN_PACK);
        let written = crate::content120::worldgen_pack(&mods, resources, &pack, log)?;
        if written > 0 {
            log(format!("1.21.1 mods' content: {written} world generation file(s) as a data pack"));
        }
    }
    let facts_json: serde_json::Value = std::fs::read_to_string(&facts)
        .ok()
        .and_then(|t| serde_json::from_str(&t).ok())
        .unwrap_or_default();
    let effects = mob_effects(&facts_json, &carried(&work));
    let _ = std::fs::create_dir_all(cache);
    std::fs::write(cache.join(HELD_USES), held_uses(&facts_json)).map_err(|e| format!("{HELD_USES}: {e}"))?;
    let eaten = foods(&facts_json, &carried(&work));
    numbers(&facts_json, &carried(&work));
    let traded = trades(&facts_json, &carried(&work));
    let jobs = professions(&facts_json, &carried(&work));
    if !jobs.is_empty() {
        log(format!("1.21.1 mods' content: {} villager profession(s) of theirs", jobs.len()));
    }
    std::fs::write(cache.join(PROFESSIONS), serde_json::Value::Array(jobs).to_string()).map_err(|e| format!("{PROFESSIONS}: {e}"))?;
    if traded > 0 {
        log(format!(
            "1.21.1 mods' content: {traded} villager trade(s) of theirs"
        ));
    }
    if effects + eaten > 0 {
        log(format!(
            "1.21.1 mods' content: {effects} effect(s) of their own, {eaten} food(s)"
        ));
    }
    let tabs = creative_tabs(&facts, &carried(&work));
    if tabs > 0 {
        log(format!(
            "1.21.1 mods' content: {tabs} creative tab(s) of their own"
        ));
    }
    // The pools the mods add to loot tables in code (Fabric's LootTableEvents.MODIFY).
    match runtime.call_with("lootAdded", &[]) {
        Ok(json) => {
            let added = loot_added(&json);
            let pools: usize = added.values().map(Vec::len).sum();
            if pools > 0 {
                log(format!(
                    "1.21.1 mods' content: {pools} loot pool(s) they add to {} table(s)",
                    added.len()
                ));
            }
            std::fs::write(
                cache.join(LOOT_ADDED),
                serde_json::to_vec(&added).unwrap_or_default(),
            )
            .map_err(|e| format!("{LOOT_ADDED}: {e}"))?;
        }
        Err(e) => log(format!(
            "1.21.1 mods' content: their loot pools were not read: {e}"
        )),
    }
    // Their spawn eggs, drawn as 1.21.1 draws them (26.3 has no template egg).
    let textures = cache.join("spawn_egg");
    match runtime.call_with(
        "spawnEggs",
        &[Value::Str(textures.to_string_lossy().into_owned())],
    ) {
        Ok(eggs) => {
            let eggs = spawn_eggs(&eggs, &textures, &carried(&work));
            if eggs > 0 {
                log(format!(
                    "1.21.1 mods' content: {eggs} spawn egg(s) drawn as 1.21.1 draws them"
                ));
            }
        }
        Err(e) => log(format!(
            "1.21.1 mods' content: their spawn eggs were not read: {e}"
        )),
    }
    // The mods' Fabric biome changes, as NeoForge biome modifiers in the carried mods.
    match runtime.call_with("biomeChanges", &[]) {
        Ok(changes) => {
            let modifiers = biome_modifiers(&changes, &carried(&work));
            if modifiers > 0 {
                log(format!(
                    "1.21.1 mods' content: {modifiers} biome modifier(s) from the mods' Fabric biome changes"
                ));
            }
        }
        Err(e) => log(format!(
            "1.21.1 mods' content: their biome changes were not read: {e}"
        )),
    }
    // The biomes they lay out among vanilla's with TerraBlender, and those biomes' surfaces.
    if let Some(resources) = resources {
        match runtime.call_with("biomeRegions", &[]) {
            Ok(regions) => crate::regions::keep(&regions, cache, resources, &carried(&work), "1.21.1", log)?,
            Err(e) => log(format!("1.21.1 mods' content: their biome regions were not read: {e}")),
        }
    }
    // Their items drawn by code (shields, chests as items), as models made of flat elements.
    let drawn = cache.join("code_items");
    match runtime.call_with(
        "codeItems",
        &[Value::Str(drawn.to_string_lossy().into_owned())],
    ) {
        Ok(items) => {
            let items = code_items(&items, &drawn, &carried(&work), &|l| {
                log(format!("1.21.1 mods' content: {l}"))
            });
            if items > 0 {
                log(format!(
                    "1.21.1 mods' content: {items} item(s) drawn by their code, as models"
                ));
            }
        }
        Err(e) => log(format!(
            "1.21.1 mods' content: their code-drawn items were not read: {e}"
        )),
    }
    // The colours the mods tint their blocks and items with (Fabric's ColorProviderRegistry).
    match runtime.call_with("blockTints", &[]) {
        Ok(tints) => std::fs::write(cache.join(BLOCK_TINTS), tints)
            .map_err(|e| format!("{BLOCK_TINTS}: {e}"))?,
        Err(e) => log(format!(
            "1.21.1 mods' content: their block tints were not read: {e}"
        )),
    }
    match runtime.call_with("itemTints", &[]) {
        Ok(tints) => {
            let tinted = item_tints(&tints, &carried(&work));
            if tinted > 0 {
                log(format!(
                    "1.21.1 mods' content: {tinted} item(s) tinted as their code tints them"
                ));
            }
        }
        Err(e) => log(format!(
            "1.21.1 mods' content: their item tints were not read: {e}"
        )),
    }
    let _ = std::fs::remove_dir_all(&instance);
    std::fs::write(cache.join("stamp"), stamp(jars)).map_err(|e| format!("stamp: {e}"))?;
    Ok(carried(&work))
}

/// The blocks in `json` (the runtime's `borrowedModels`) given a block state file that names what
/// the other block's file names for the state each of theirs wears. How many.
fn wear_borrowed_models(json: &str, resources: &Path, folders: &[PathBuf]) -> usize {
    let Ok(serde_json::Value::Object(blocks)) = serde_json::from_str(json) else {
        return 0;
    };
    let read = |id: &str| -> Option<serde_json::Value> {
        let (ns, path) = id.split_once(':')?;
        let file = format!("assets/{ns}/blockstates/{path}.json");
        folders
            .iter()
            .map(|f| f.join(&file))
            .chain([resources.join(&file)])
            .find_map(|p| serde_json::from_slice(&std::fs::read(p).ok()?).ok())
    };
    let mut worn = 0;
    for (id, states) in &blocks {
        let Some((ns, path)) = id.split_once(':') else {
            continue;
        };
        let variants: Option<serde_json::Map<String, serde_json::Value>> = states
            .as_object()
            .into_iter()
            .flatten()
            .map(|(key, from)| {
                let file = read(from[0].as_str()?)?;
                Some((key.clone(), variant_of(&file, &from[1])?.clone()))
            })
            .collect();
        let Some(folder) = folders
            .iter()
            .find(|f| f.join(format!("data/{ns}/horizon/block/{path}.json")).exists())
        else {
            continue;
        };
        if let Some(variants) = variants.filter(|v| !v.is_empty()) {
            let to = folder.join(format!("assets/{ns}/blockstates/{path}.json"));
            let text = serde_json::json!({ "variants": variants }).to_string();
            let put = to.parent().is_some_and(|d| std::fs::create_dir_all(d).is_ok())
                && std::fs::write(to, text).is_ok();
            worn += usize::from(put);
        }
    }
    worn
}

/// The entry of a block state file's `variants` for a state's properties.
fn variant_of<'a>(file: &'a serde_json::Value, properties: &serde_json::Value) -> Option<&'a serde_json::Value> {
    file["variants"].as_object()?.iter().find_map(|(key, variant)| {
        key.split(',')
            .filter_map(|part| part.split_once('='))
            .all(|(name, value)| properties[name].as_str() == Some(value))
            .then_some(variant)
    })
}

/// The pools the mods add to loot tables in code (the runtime's `lootAdded`, `{table: [pool]}` in
/// 1.21.1's JSON) in 26.3's form, as the carry-over upgrades a mod's own loot tables, by table id.
fn loot_added(json: &str) -> std::collections::BTreeMap<String, Vec<serde_json::Value>> {
    let Ok(serde_json::Value::Object(tables)) = serde_json::from_str(json) else {
        return Default::default();
    };
    tables
        .into_iter()
        .filter_map(|(id, pools)| {
            let mut table = serde_json::json!({ "pools": pools });
            horizon_port_pack::carry::upgrade_loot(&mut table);
            horizon_port_pack::carry::renamed_ids(&mut table);
            match table["pools"].take() {
                serde_json::Value::Array(pools) if !pools.is_empty() => Some((id, pools)),
                _ => None,
            }
        })
        .collect()
}

/// NeoForge's item data maps that 26.3 keeps as item components, read from the jars (the
/// runtime's are filled only once a world's data loads, after the facts are written): a mod's
/// `furnace_fuels` (`minecraft:cooking_fuel`) and `compostables` (`minecraft:compostable`) of
/// its items, written into their facts where the runtime gave none. Tag keys are left out.
/// How many values were written.
pub(crate) fn data_map_items(facts: &Path, jars: &[PathBuf]) -> usize {
    use std::io::Read;
    let Some(mut json) = std::fs::read_to_string(facts)
        .ok()
        .and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok())
    else {
        return 0;
    };
    let mut values: Vec<(String, &'static str, serde_json::Value)> = Vec::new();
    for jar in jars {
        let Ok(bytes) = std::fs::read(jar) else {
            continue;
        };
        let Ok(mut zip) = zip::ZipArchive::new(std::io::Cursor::new(bytes)) else {
            continue;
        };
        let names: Vec<String> = zip
            .file_names()
            .filter(|n| {
                n.starts_with("data/")
                    && (n.ends_with("/data_maps/item/furnace_fuels.json")
                        || n.ends_with("/data_maps/item/compostables.json"))
            })
            .map(str::to_owned)
            .collect();
        for name in names {
            let mut text = String::new();
            let Ok(mut entry) = zip.by_name(&name) else {
                continue;
            };
            if entry.read_to_string(&mut text).is_err() {
                continue;
            }
            let Ok(map) = serde_json::from_str::<serde_json::Value>(&text) else {
                continue;
            };
            let fuel = name.ends_with("furnace_fuels.json");
            let mut take = |id: &str, v: &serde_json::Value| {
                if id.starts_with('#') {
                    return;
                }
                let value = if fuel {
                    v.get("burn_time").and_then(serde_json::Value::as_i64).map(|t| {
                        serde_json::json!({"burn_time": t, "speed_multiplier": 1.0})
                    })
                } else {
                    v.get("chance")
                        .and_then(serde_json::Value::as_f64)
                        .map(|c| serde_json::json!({"layers": c}))
                };
                if let Some(value) = value {
                    let component = if fuel { "minecraft:cooking_fuel" } else { "minecraft:compostable" };
                    values.push((id.to_owned(), component, value));
                }
            };
            match map.get("values") {
                Some(serde_json::Value::Object(entries)) => {
                    for (id, v) in entries {
                        take(id, v);
                    }
                }
                Some(serde_json::Value::Array(entries)) => {
                    for e in entries {
                        if let (Some(id), Some(v)) = (e.get("id").and_then(|i| i.as_str()), e.get("value")) {
                            take(id, v);
                        }
                    }
                }
                _ => {}
            }
        }
    }
    let mut written = 0;
    let Some(items) = json.get_mut("items").and_then(serde_json::Value::as_object_mut) else {
        return 0;
    };
    for (id, component, value) in values {
        let Some(components) = items
            .get_mut(&id)
            .and_then(|i| i.get_mut("components"))
            .and_then(serde_json::Value::as_object_mut)
        else {
            continue;
        };
        if !components.contains_key(component) {
            components.insert(component.to_owned(), value);
            written += 1;
        }
    }
    if written > 0 {
        let _ = std::fs::write(facts, json.to_string());
    }
    written
}

#[cfg(test)]
mod data_map_tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn fuels_and_compostables_from_a_jars_data_maps_become_components() {
        let dir = std::env::temp_dir().join(format!("horizon-datamaps-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let jar = dir.join("mod.jar");
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&jar).unwrap());
        let options = zip::write::SimpleFileOptions::default();
        zip.start_file("data/m/data_maps/item/furnace_fuels.json", options).unwrap();
        zip.write_all(br##"{"values": {"m:peat": {"burn_time": 800}, "#c:logs": {"burn_time": 300}}}"##)
            .unwrap();
        zip.start_file("data/m/data_maps/item/compostables.json", options).unwrap();
        zip.write_all(br#"{"values": [{"id": "m:leaf", "value": {"chance": 0.3}}]}"#).unwrap();
        zip.finish().unwrap();
        let facts = dir.join("facts.json");
        std::fs::write(
            &facts,
            r#"{"items": {"m:peat": {"components": {}}, "m:leaf": {"components": {}}}}"#,
        )
        .unwrap();
        assert_eq!(data_map_items(&facts, &[jar]), 2);
        let json: serde_json::Value =
            serde_json::from_str(&std::fs::read_to_string(&facts).unwrap()).unwrap();
        assert_eq!(json["items"]["m:peat"]["components"]["minecraft:cooking_fuel"]["burn_time"], 800);
        assert_eq!(json["items"]["m:leaf"]["components"]["minecraft:compostable"]["layers"], 0.3);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
