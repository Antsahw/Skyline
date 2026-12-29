//! A world's own data packs (`<world>/datapacks`) written for an older Minecraft, in 26.3's formats: the
//! same conversions a mod's data goes through ([`crate::carry`], [`crate::upgrade`]), file by file. A world
//! made in 1.21.1 comes with such packs, and 26.3 refuses to open it with them as they are.
use crate::{carry, legacy120, upgrade};
use serde_json::{Value, json};
use std::collections::BTreeMap;

/// The first data pack format with 1.21's folder names (`recipe/`, not `recipes/`).
const SINGULAR_FOLDERS: i64 = 45;

/// 26.3's special recipes still made in code.
const SPECIAL_RECIPES: [&str; 8] = [
    "bannerduplicate",
    "bookcloning",
    "firework_rocket",
    "firework_star",
    "firework_star_fade",
    "mapextending",
    "repairitem",
    "shielddecoration",
];

/// The files of a pack (`data/...`, `pack.mcmeta`), its overlays already laid over it, written for the data
/// pack format `from`, as 26.3 reads them. What has no 26.3 form stays as it is.
pub fn upgrade_files(files: BTreeMap<String, Vec<u8>>, from: i64) -> BTreeMap<String, Vec<u8>> {
    let mut out = BTreeMap::new();
    for (path, bytes) in files {
        // 1.20.x's folders and shapes; a file already in the new folder wins, and later versions never
        // read the old folders.
        let (path, old) = match legacy120::data_path(&path).filter(|_| from < SINGULAR_FOLDERS) {
            Some(new) if out.contains_key(&new) => continue,
            Some(new) => (new, true),
            None => (path, false),
        };
        let kind = path.split('/').nth(2).unwrap_or_default().to_owned();
        let json = path.starts_with("data/") && path.ends_with(".json");
        let bytes = match json.then(|| serde_json::from_slice::<Value>(&bytes).ok()).flatten() {
            Some(before) => {
                let mut v = before.clone();
                file(&kind, &mut v, old);
                if v == before {
                    bytes
                } else {
                    serde_json::to_vec_pretty(&v).unwrap_or(bytes)
                }
            }
            None => bytes,
        };
        out.insert(path, bytes);
    }
    // World generation, and `pack.mcmeta`.
    let (mut out, _) = upgrade::upgrade_pack(&out);
    if let Some(bytes) = out.get_mut("pack.mcmeta")
        && let Ok(mut meta) = serde_json::from_slice::<Value>(bytes)
        && let Some(o) = meta.as_object_mut()
    {
        o.remove("overlays");
        *bytes = serde_json::to_vec_pretty(&meta).unwrap_or_default();
    }
    out
}

fn file(kind: &str, v: &mut Value, old: bool) {
    match kind {
        "recipe" => {
            if old {
                legacy120::recipe(v);
            }
            carry::renamed_ids(v);
            // A special recipe 26.3 has no code for (`crafting_special_armordye`: packs put it in a recipe's place
            // to take that away) is none, and still hides the one below it.
            let kind = v["type"].as_str().unwrap_or_default();
            if (kind.strip_prefix("minecraft:").unwrap_or(kind).strip_prefix("crafting_special_"))
                .is_some_and(|special| !SPECIAL_RECIPES.contains(&special))
            {
                *v = json!({"type": "minecraft:crafting_shapeless", "neoforge:conditions": [{"type": "neoforge:false"}]});
                return;
            }
            carry::upgrade_recipe(v);
        }
        "loot_table" => {
            if old {
                legacy120::loot(v);
            }
            carry::upgrade_loot(v);
            carry::renamed_ids(v);
        }
        "advancement" => {
            carry::upgrade_advancement(v);
        }
        "predicate" => {
            carry::upgrade_predicate(v);
            carry::renamed_ids(v);
        }
        "item_modifier" => {
            if old {
                legacy120::loot(v);
            }
            carry::upgrade_modifier(v);
            carry::renamed_ids(v);
        }
        "enchantment" => requirements(v),
        "trial_spawner" => {
            crate::processors::upgrade_trial_spawner(v);
        }
        _ => {}
    }
}

/// An enchantment's `requirements` are loot conditions, wherever in its effects.
fn requirements(v: &mut Value) {
    match v {
        Value::Object(o) => {
            for (key, x) in o.iter_mut() {
                if key == "requirements" {
                    carry::upgrade_predicate(x);
                } else {
                    requirements(x);
                }
            }
        }
        Value::Array(a) => a.iter_mut().for_each(requirements),
        _ => {}
    }
}

/// The formats a `pack.mcmeta` says it is for, lowest and highest; `None` when it says none.
pub fn formats(meta: &Value) -> Option<(i64, i64)> {
    let pack = &meta["pack"];
    let major = |v: &Value| v.as_i64().or_else(|| v.get(0)?.as_i64());
    let supported = &pack["supported_formats"];
    let one = major(&pack["pack_format"]);
    let min = major(&pack["min_format"])
        .or_else(|| major(supported))
        .or_else(|| supported["min_inclusive"].as_i64())
        .or(one)?;
    let max = major(&pack["max_format"])
        .or_else(|| supported.get(1)?.as_i64())
        .or_else(|| supported["max_inclusive"].as_i64())
        .or(one)
        .unwrap_or(min);
    Some((min, max.max(min)))
}

/// The format to read an older pack at, when `meta` is one's: the newest it is for, no newer than ours.
/// A pack said to be for every version to come (`999`) was still written for the ones it knew.
pub fn older(meta: &Value) -> Option<i64> {
    const FOREVER: i64 = 500;
    let ours = upgrade::PACK_FORMAT as i64;
    let (min, max) = formats(meta)?;
    (min < ours && (max < ours || max >= FOREVER)).then(|| max.min(ours))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn upgraded(path: &str, v: Value, from: i64) -> BTreeMap<String, Value> {
        let files = BTreeMap::from([(path.to_owned(), v.to_string().into_bytes())]);
        (upgrade_files(files, from).into_iter()).map(|(k, b)| (k, serde_json::from_slice(&b).unwrap())).collect()
    }

    #[test]
    fn a_1_21_1_packs_files_are_26_3s() {
        let smelting = json!({"type": "minecraft:smelting", "ingredient": {"item": "minecraft:basalt"}, "result": {"id": "minecraft:smooth_basalt"}});
        assert_eq!(upgraded("data/a/recipe/x.json", smelting, 48)["data/a/recipe/x.json"]["ingredient"], "minecraft:basalt");
        let modifier = json!([{"function": "minecraft:set_count", "count": 1, "conditions": [{"condition": "minecraft:survives_explosion"}]}]);
        assert_eq!(
            upgraded("data/a/item_modifier/x.json", modifier, 48)["data/a/item_modifier/x.json"][0],
            json!({"type": "minecraft:set_count", "count": 1, "condition": {"type": "minecraft:survives_explosion"}})
        );
        let check = json!({"condition": "minecraft:value_check", "value": {"type": "minecraft:score", "target": {"type": "minecraft:fixed", "name": "&a"}, "score": "b"}, "range": {"min": 1}});
        assert_eq!(
            upgraded("data/a/predicate/x.json", check, 48)["data/a/predicate/x.json"],
            json!({"type": "minecraft:int_value_check", "value": {"type": "minecraft:score", "target": {"type": "minecraft:fixed", "name": "&a"}, "score": "b"}, "test": {"min": 1}})
        );
        let enchantment = json!({"effects": {"minecraft:damage": [{"requirements": {"condition": "minecraft:weather_check", "raining": true}}]}});
        assert_eq!(
            upgraded("data/a/enchantment/x.json", enchantment, 48)["data/a/enchantment/x.json"]["effects"]["minecraft:damage"][0]["requirements"],
            json!({"type": "minecraft:weather_check", "raining": true})
        );
    }

    #[test]
    fn a_1_20_1_packs_folders_are_renamed_and_a_later_packs_are_not() {
        let recipe = json!({"type": "minecraft:stonecutting", "ingredient": {"item": "minecraft:stone"}, "result": "minecraft:gravel", "count": 2});
        let old = upgraded("data/a/recipes/x.json", recipe.clone(), 15);
        assert_eq!(old["data/a/recipe/x.json"]["result"], json!({"id": "minecraft:gravel", "count": 2}));
        assert!(upgraded("data/a/recipes/x.json", recipe, 48).contains_key("data/a/recipes/x.json"));
    }

    #[test]
    fn only_packs_written_before_ours_are_older() {
        let at = |pack: Value| older(&json!({ "pack": pack }));
        assert_eq!(at(json!({"pack_format": 48})), Some(48));
        assert_eq!(at(json!({"pack_format": 71, "supported_formats": [48, 71]})), Some(71));
        assert_eq!(at(json!({"min_format": [88, 0], "max_format": [999, 0]})), Some(121));
        assert_eq!(at(json!({"min_format": 88, "max_format": 121})), None);
        assert_eq!(at(json!({"min_format": 121, "max_format": 121})), None);
        assert_eq!(at(json!({})), None);
    }
}
