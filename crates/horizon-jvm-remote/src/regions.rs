//! The biomes the mods lay out among vanilla's with TerraBlender (`Regions121`, `Regions120`), for Horizon's generator: the
//! regions as a file the game declares to it as it declares a native mod's ([`read`]), and their surfaces as a data
//! pack's material rule before vanilla's.

use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

use serde_json::Value;

/// The file under the cache holding the regions.
pub const FILE: &str = "biome_regions.json";

/// A region: a biome's bounds are temperature, humidity, continentalness, erosion, depth and weirdness, each its lowest and
/// highest, and the offset.
#[derive(Clone, Debug, PartialEq)]
pub struct Region {
    /// `minecraft:overworld` or `minecraft:nether`.
    pub dimension: String,
    pub id: String,
    pub weight: u32,
    pub points: Vec<(String, [f32; 13])>,
}

/// The regions kept in `cache`.
pub fn read(cache: &Path) -> Vec<Region> {
    let Some(all) = std::fs::read(cache.join(FILE))
        .ok()
        .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
    else {
        return Vec::new();
    };
    all.as_array()
        .into_iter()
        .flatten()
        .filter_map(region)
        .collect()
}

fn region(json: &Value) -> Option<Region> {
    let point = |p: &Value| -> Option<(String, [f32; 13])> {
        let p = p.as_array()?;
        let mut at = [0.0; 13];
        for (to, from) in at.iter_mut().zip(p.get(1..14)?) {
            *to = from.as_f64()? as f32;
        }
        Some((p[0].as_str()?.to_owned(), at))
    };
    Some(Region {
        dimension: json["dimension"].as_str()?.to_owned(),
        id: json["id"].as_str()?.to_owned(),
        weight: json["weight"].as_u64()?.try_into().ok()?,
        points: json["points"]
            .as_array()?
            .iter()
            .filter_map(point)
            .collect(),
    })
}

/// Vanilla's own layout of `dimension`, as a region's points.
fn vanilla_points(resources: &Path, dimension: &str) -> Vec<Value> {
    let path = resources.join(format!(
        "worldgen/biome_parameters/{}.json",
        dimension.trim_start_matches("minecraft:")
    ));
    let list: Value = std::fs::read(path)
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default();
    list["biomes"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(point)
        .collect()
}

/// `{biome, parameters}`, as a data pack's biome source has it, as a region's point.
pub(crate) fn point(json: &Value) -> Option<Value> {
    let mut out = vec![json["biome"].clone()];
    let at = &json["parameters"];
    for key in [
        "temperature",
        "humidity",
        "continentalness",
        "erosion",
        "depth",
        "weirdness",
    ] {
        let (low, high) = match &at[key] {
            Value::Array(both) => (both.first()?.as_f64()?, both.get(1)?.as_f64()?),
            one => (one.as_f64()?, one.as_f64()?),
        };
        out.extend([low.into(), high.into()]);
    }
    out.push(at["offset"].as_f64().unwrap_or(0.0).into());
    Some(Value::Array(out))
}

/// The biomes the carried mods have.
fn biomes(carried: &[PathBuf]) -> BTreeSet<String> {
    fn files(dir: &Path, prefix: &str, out: &mut BTreeSet<String>) {
        for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
            let name = entry.file_name().to_string_lossy().into_owned();
            if entry.path().is_dir() {
                files(&entry.path(), &format!("{prefix}{name}/"), out);
            } else if let Some(name) = name.strip_suffix(".json") {
                out.insert(format!("{prefix}{name}"));
            }
        }
    }
    let mut out = BTreeSet::new();
    for carry in carried {
        for ns in std::fs::read_dir(carry.join("data"))
            .into_iter()
            .flatten()
            .flatten()
        {
            let prefix = format!("{}:", ns.file_name().to_string_lossy());
            files(&ns.path().join("worldgen/biome"), &prefix, &mut out);
        }
    }
    out
}

/// Keeps what the runtime said (`json`) in `cache`: only what names vanilla's biomes and those the carried mods have, as the
/// generator opens no world with another.
pub(crate) fn keep(
    json: &str,
    cache: &Path,
    resources: &Path,
    carried: &[PathBuf],
    version: &str,
    log: &dyn Fn(String),
) -> Result<(), String> {
    let _ = std::fs::remove_file(cache.join(FILE));
    let mut all: Value =
        serde_json::from_str(json).map_err(|e| format!("the mods' biome regions: {e}"))?;
    crate::lithostitched::merge(&mut all, &|dimension| vanilla_points(resources, dimension));
    let own = biomes(carried);
    let there = |biome: &str| biome.starts_with("minecraft:") || own.contains(biome);
    let mut regions = Vec::new();
    for json in all["regions"].as_array().into_iter().flatten() {
        let mut json = json.clone();
        if let Some(points) = json["points"].as_array_mut() {
            points.retain(|p| p[0].as_str().is_some_and(there));
            if !points.is_empty() {
                regions.push(json);
            }
        }
    }
    if !regions.is_empty() {
        log(format!(
            "{version} mods' content: {} region(s) of biomes among vanilla's",
            regions.len()
        ));
        std::fs::write(cache.join(FILE), Value::Array(regions).to_string())
            .map_err(|e| format!("{FILE}: {e}"))?;
    }
    let surfaces = surfaces(
        &all,
        &own,
        &cache.join(crate::content120::WORLDGEN_PACK),
        resources,
    )?;
    if surfaces > 0 {
        log(format!(
            "{version} mods' content: the surface of {surfaces} mod(s)' biomes"
        ));
    }
    Ok(())
}

/// Writes the mods' surfaces into `pack` before the rule its settings name, vanilla's where it has none; how many.
fn surfaces(
    all: &Value,
    own: &BTreeSet<String>,
    pack: &Path,
    resources: &Path,
) -> Result<usize, String> {
    let write = |path: String, json: &Value| -> Result<(), String> {
        let to = pack.join(path);
        if let Some(dir) = to.parent() {
            std::fs::create_dir_all(dir).map_err(|e| format!("{}: {e}", dir.display()))?;
        }
        std::fs::write(&to, json.to_string()).map_err(|e| format!("{}: {e}", to.display()))
    };
    let read = |path: String| -> Option<Value> {
        serde_json::from_slice(&std::fs::read(pack.join(path)).ok()?).ok()
    };
    let vanilla: Value = std::fs::read(resources.join("worldgen/rules.json"))
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default();
    let mut written = 0;
    for (dimension, rules) in all["rules"].as_object().into_iter().flatten() {
        let mut sequence = Vec::new();
        for one in rules.as_array().into_iter().flatten() {
            let Some(rule) = horizon_port_pack::upgrade::material_rule(&one["rule"], own) else {
                continue;
            };
            // One that says itself where it is.
            let Some(biomes) = one["biomes"].as_array() else {
                sequence.push(rule);
                continue;
            };
            let its: Vec<&Value> = biomes
                .iter()
                .filter(|b| b.as_str().is_some_and(|b| own.contains(b)))
                .collect();
            if !its.is_empty() {
                sequence.push(serde_json::json!({"type": "minecraft:condition",
                    "if_true": {"type": "minecraft:biome", "biome_is": its}, "then_run": rule}));
            }
        }
        if sequence.is_empty() {
            continue;
        }
        let path = dimension.trim_start_matches("minecraft:");
        let named = read(format!(
            "data/minecraft/worldgen/noise_settings/{path}.json"
        ))
        .and_then(|s| s["material_rule"].as_str().map(str::to_owned))
        .unwrap_or_else(|| dimension.clone());
        let Some((ns, name)) = named.split_once(':') else {
            continue;
        };
        let file = format!("data/{ns}/worldgen/material_rule/{name}.json");
        let before = read(file.clone()).or_else(|| match &vanilla[&named] {
            Value::String(text) => serde_json::from_str(text).ok(),
            Value::Null => None,
            other => Some(other.clone()),
        });
        let Some(before) = before else {
            continue;
        };
        written += sequence.len();
        // After what is under every surface (the bedrock, the ore veins, which are rules named elsewhere).
        let mut whole = before["sequence"]
            .as_array()
            .cloned()
            .unwrap_or_else(|| vec![before]);
        let at = whole
            .iter()
            .position(|r| !r.is_string())
            .unwrap_or(whole.len());
        whole.splice(at..at, sequence);
        write(
            file,
            &serde_json::json!({"type": "minecraft:sequence", "sequence": whole}),
        )?;
    }
    if written > 0 {
        for (id, noise) in all["noises"].as_object().into_iter().flatten() {
            if let Some((ns, name)) = id.split_once(':') {
                let path = format!("data/{ns}/worldgen/noise/{name}.json");
                // (The mod's own file is there already, brought to 26.3 with the rest.)
                if !pack.join(&path).is_file() {
                    write(path, &horizon_port_pack::upgrade::noise_parameters(noise))?;
                }
            }
        }
        if !pack.join("pack.mcmeta").is_file() {
            write(
                "pack.mcmeta".into(),
                &serde_json::json!({"pack": {"pack_format": horizon_port_pack::upgrade::PACK_FORMAT,
                    "description": "The mods' world generation"}}),
            )?;
        }
    }
    Ok(written)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn regions_and_surfaces_keep_only_what_the_game_has() {
        let root = std::env::temp_dir().join(format!("horizon-regions-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let (cache, resources, carry) = (
            root.join("cache"),
            root.join("resources"),
            root.join("carry"),
        );
        std::fs::create_dir_all(&cache).unwrap();
        std::fs::create_dir_all(resources.join("worldgen")).unwrap();
        std::fs::create_dir_all(carry.join("data/bop/worldgen/biome")).unwrap();
        std::fs::write(carry.join("data/bop/worldgen/biome/field.json"), "{}").unwrap();
        std::fs::write(
            resources.join("worldgen/rules.json"),
            serde_json::json!({"minecraft:overworld": r#"{"type":"minecraft:sequence","sequence":["minecraft:bedrock_floor",{"type":"minecraft:bandlands"},"minecraft:overworld/underground"]}"#}).to_string(),
        )
        .unwrap();
        let bounds: Vec<f32> = (0..12)
            .map(|i| i as f32 / 10.0 - 1.0)
            .chain([0.5])
            .collect();
        let point = |biome: &str| {
            let mut p = vec![serde_json::json!(biome)];
            p.extend(bounds.iter().map(|b| serde_json::json!(b)));
            Value::Array(p)
        };
        let sand = serde_json::json!({"type": "minecraft:block", "result_state": {"Name": "minecraft:sand"}});
        let said = serde_json::json!({
            "regions": [
                {"dimension": "minecraft:overworld", "id": "bop:main", "weight": 8, "points": [point("bop:field"), point("bop:gone"), point("minecraft:plains")]},
                {"dimension": "minecraft:overworld", "id": "bop:none", "weight": 8, "points": [point("bop:gone")]},
            ],
            "rules": {"minecraft:overworld": [{"biomes": ["bop:field", "bop:gone"], "rule": {"type": "minecraft:sequence", "sequence": [
                {"type": "bop:own"},
                {"type": "minecraft:condition", "if_true": {"type": "bop:odd"}, "then_run": sand},
                {"type": "minecraft:condition", "if_true": {"type": "minecraft:biome", "biome_is": ["bop:field", "bop:gone"]}, "then_run": sand},
            ]}}]},
            "noises": {"bop:n": {"firstOctave": -3, "amplitudes": [1.0]}},
        });
        keep(
            &said.to_string(),
            &cache,
            &resources,
            &[carry],
            "1.21.1",
            &|_| {},
        )
        .unwrap();
        let regions = read(&cache);
        assert_eq!(regions.len(), 1);
        assert_eq!((regions[0].id.as_str(), regions[0].weight), ("bop:main", 8));
        assert_eq!(
            regions[0]
                .points
                .iter()
                .map(|p| p.0.as_str())
                .collect::<Vec<_>>(),
            ["bop:field", "minecraft:plains"]
        );
        assert_eq!(regions[0].points[0].1.to_vec(), bounds);
        let pack = cache.join(crate::content120::WORLDGEN_PACK);
        let rule: Value = serde_json::from_slice(
            &std::fs::read(pack.join("data/minecraft/worldgen/material_rule/overworld.json"))
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            rule["sequence"],
            serde_json::json!(["minecraft:bedrock_floor",
                {"type": "minecraft:condition", "if_true": {"type": "minecraft:biome", "biome_is": ["bop:field"]},
                    "then_run": {"type": "minecraft:sequence", "sequence": [
                        {"type": "minecraft:condition", "if_true": {"type": "minecraft:biome", "biome_is": ["bop:field"]},
                            "then_run": {"type": "minecraft:block", "result_state": {"id": "minecraft:sand"}}}]}},
                {"type": "minecraft:bandlands"}, "minecraft:overworld/underground"])
        );
        assert!(pack.join("data/bop/worldgen/noise/n.json").is_file());
        std::fs::remove_dir_all(&root).unwrap();
    }
}
