//! The 1.20.1 mods' blocks, items and assets as Horizon content (docs/java-bridge-120.md,
//! phase 2), as horizon-jvm's `content.rs` makes 26.3 mods': the running 1.20.1 runtime writes
//! the oracle facts of what the mods register (platform120's `Content120`), and
//! `horizon-port-pack`'s carry-over turns each jar into a folder content mod with them: block
//! declarations from the vanilla template of the same class and shapes, the mods' own numbers,
//! models, textures, recipes, loot and tags, upgraded from 1.20.1's formats to 26.3's. The game
//! loads those as it loads any content mod.
//!
//! The result is kept in a cache folder under a stamp of the jars (names, sizes, times) and of
//! this crate's version, so a start with the same mods reads it back without starting Java.

pub(crate) mod code;
pub(crate) use code::code_items;

use std::collections::{HashMap, HashSet};
use crate::boot120::Runtime120;
use crate::wire::Value;
use std::path::{Path, PathBuf};

/// The version of what this module writes: bump it when the facts or the carry-over change.
/// 3: nested mods are inventoried whether or not they ship textures ([`nested_jars`]), so a
/// cache built before this holds none of a library mod's blocks. 5: the mods' Fabric biome
/// changes are written as biome modifiers ([`biome_modifiers`]). 6: the carry-over renames the
/// ids vanilla renamed since 1.20.1 (`minecraft:grass`) in the mods' data. 7: the mods that
/// change vanilla's world generation (Terralith) get it as a data pack ([`worldgen_pack`]). 8: so
/// do the mods with dimensions of their own. 9: the pools they add to loot tables ([`loot_added`]).
/// 10: their spawn eggs drawn as in 1.20.1 ([`spawn_eggs`]). 11: the files their runtime resource
/// packs hold, and their items drawn by code as models ([`code`]). 12: the worldgen pack carries
/// the mods' block tags, and 26.3's shapes of trees, states and noise providers, so Horizon's
/// generator places the mods' data features itself rather than the runtime. 13: a mod's own
/// files for 26.3 (its pack's overlays for 26.3's format: Geophilic's biomes) go in as they are.
/// 14: a creative tab whose icon only code draws takes its first item's. 15: the mods' block
/// tints ([`BLOCK_TINTS`]). 16: their items' tints ([`item_tints`]).
const FORMAT: u32 = 37;

/// The file under the cache holding the pools the mods add to loot tables ([`loot_added`]).
pub const LOOT_ADDED: &str = "loot_added.json";

/// The file under the cache holding the mods' block tints (the runtime's `blockTints`:
/// `{"mod:block": ["foliage", ...]}`, as the mesher's `set_mod_tints` reads them).
pub const BLOCK_TINTS: &str = "block_tints.json";

/// The file under the cache holding how the mods' items are held while used (`{"mod:item": {"animation", "ticks"}}`).
pub const HELD_USES: &str = "held_uses.json";

/// Every item used over time that isn't food, by its id ([`HELD_USES`]).
pub(crate) fn held_uses(facts: &serde_json::Value) -> String {
    let uses: serde_json::Map<String, serde_json::Value> = facts["items"]
        .as_object()
        .into_iter()
        .flatten()
        .filter(|(_, item)| item["use"].is_object() && item["consume"].is_null())
        .map(|(id, item)| (id.clone(), item["use"].clone()))
        .collect();
    serde_json::Value::Object(uses).to_string()
}

/// The folder under the cache holding the mods' world generation as a 26.3 data pack.
pub const WORLDGEN_PACK: &str = "worldgen";

/// The stamp of a set of jars: their names, sizes and modification times, and [`FORMAT`].
pub fn stamp(jars: &[PathBuf]) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    FORMAT.hash(&mut hasher);
    "1.20.1".hash(&mut hasher);
    env!("CARGO_PKG_VERSION").hash(&mut hasher);
    let mut sorted = jars.to_vec();
    sorted.sort();
    for jar in &sorted {
        jar.file_name().hash(&mut hasher);
        // The bridge's own jar is written again by every build120.sh run: by what is in it
        // (each entry's name and CRC), so a rebuild that changed nothing keeps the content.
        if is_platform(jar)
            && let Some(entries) = entries_crc(jar)
        {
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

/// Whether `jar` is one of the bridge's platform jars (`platform120.jar`, `platform120-forge.jar`).
fn is_platform(jar: &Path) -> bool {
    jar.file_name()
        .and_then(|n| n.to_str())
        .is_some_and(|n| n.starts_with("platform120") && n.ends_with(".jar"))
}

/// The names and CRCs of `jar`'s entries, sorted: what is in it, whatever its time.
pub(crate) fn entries_crc(jar: &Path) -> Option<Vec<(String, u32)>> {
    let file = std::fs::File::open(jar).ok()?;
    let mut zip = zip::ZipArchive::new(std::io::BufReader::new(file)).ok()?;
    let mut out = Vec::with_capacity(zip.len());
    for i in 0..zip.len() {
        let entry = zip.by_index_raw(i).ok()?;
        out.push((entry.name().to_string(), entry.crc32()));
    }
    out.sort();
    Some(out)
}

/// The content mod folders built for `jars` under `cache` before, when their stamp matches.
pub fn cached(jars: &[PathBuf], cache: &Path) -> Option<Vec<PathBuf>> {
    if std::fs::read_to_string(cache.join("stamp")).ok()?.trim() != stamp(jars) {
        return None;
    }
    Some(carried(&cache.join("work")))
}

/// The folder content mods under a work folder (`mods/<key>/carry`), in key order. One with
/// nothing in it but its manifest is left out: every nested jar is inventoried now, and Kotlin's
/// standard library carries no blocks, items or textures to give the game.
pub fn carried(work: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(work.join("mods"))
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path().join("carry"))
        .filter(|p| p.join("horizon-mod.toml").is_file() && has_content(p))
        .collect();
    out.sort();
    out
}

/// The mods' blocks that nothing but code draws (invisible in every state of `facts`) and that
/// have no block state file: given one of a model with nothing in it, in the folder that declares
/// them, or they were drawn as stone. How many.
pub fn hide_blocks_without_files(facts: &Path, folders: &[PathBuf]) -> usize {
    let Some(facts) = std::fs::read(facts)
        .ok()
        .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
    else {
        return 0;
    };
    let mut hidden = 0;
    for (id, block) in facts["blocks"].as_object().into_iter().flatten() {
        let Some((ns, path)) = id.split_once(':').filter(|(ns, _)| *ns != "minecraft") else {
            continue;
        };
        let drawn = block["states"].as_object().is_none_or(|s| {
            s.is_empty() || s.values().any(|s| s["invisible"].as_bool() != Some(true))
        });
        let file = |f: &PathBuf| f.join(format!("assets/{ns}/blockstates/{path}.json"));
        if drawn || folders.iter().any(|f| file(f).exists()) {
            continue;
        }
        let Some(folder) = folders
            .iter()
            .find(|f| f.join(format!("data/{ns}/horizon/block/{path}.json")).exists())
        else {
            continue;
        };
        let model = folder.join(format!("assets/{ns}/models/block/horizon_invisible/none.json"));
        let state = format!(r#"{{"variants":{{"":{{"model":"{ns}:block/horizon_invisible/none"}}}}}}"#);
        let put = [(model, r#"{"textures":{"particle":"minecraft:block/stone"}}"#), (file(folder), &state)]
            .into_iter()
            .all(|(to, text)| {
                to.parent().is_some_and(|d| std::fs::create_dir_all(d).is_ok())
                    && std::fs::write(to, text).is_ok()
            });
        hidden += usize::from(put);
    }
    hidden
}

/// Where [`old_entity_pictures`] puts them, under a mod's own `textures/entity/`: a content mod
/// adds nothing among vanilla's.
pub const OLD_PICTURES: &str = "horizon_old";

/// The entity pictures of the mods' game (`vanilla`, its client jar from the player's own install)
/// that `resources`, Horizon's 26.3, has no more (moved or renamed since), put beside the pictures
/// of one of the mods in `folders`: what a mod draws with one of them finds it there. How many.
pub fn old_entity_pictures(vanilla: &Path, resources: &Path, folders: &[PathBuf]) -> usize {
    use std::io::Read;
    const PICTURES: &str = "assets/minecraft/textures/entity/";
    let own = folders.iter().find_map(|f| {
        std::fs::read_dir(f.join("assets")).ok()?.flatten().find_map(|ns| {
            let textures = ns.path().join("textures");
            (ns.file_name() != "minecraft" && textures.is_dir()).then_some(textures)
        })
    });
    let (Some(own), Ok(file)) = (own, std::fs::File::open(vanilla)) else {
        return 0;
    };
    let Ok(mut zip) = zip::ZipArchive::new(std::io::BufReader::new(file)) else {
        return 0;
    };
    let names: Vec<String> = zip
        .file_names()
        .filter(|n| n.starts_with(PICTURES) && n.ends_with(".png") && !n.contains(".."))
        .filter(|n| !resources.join(n).exists())
        .map(str::to_owned)
        .collect();
    let into = own.join("entity").join(OLD_PICTURES);
    let mut put = 0;
    for name in names {
        let mut bytes = Vec::new();
        let read = zip
            .by_name(&name)
            .is_ok_and(|mut e| e.read_to_end(&mut bytes).is_ok());
        let to = into.join(&name[PICTURES.len()..]);
        let made = to.parent().is_some_and(|d| std::fs::create_dir_all(d).is_ok());
        put += usize::from(read && made && std::fs::write(&to, bytes).is_ok());
    }
    put
}

/// The folders of vanilla's pictures and models [`old_block_files`] looks through. (A block's model may name an
/// entity's picture too: Comforts' rope, the knot of a lead.)
const OLD_KINDS: [&str; 6] = ["block", "item", "misc", "particle", "map", "entity"];

/// The block and item pictures and models of the mods' game (`vanilla`, as in
/// [`old_entity_pictures`]) that 26.3 has no more under their names (`block/purpur_pillar`,
/// `block/beehive`; and `misc/white`, which renderers tint), put beside one mod's own, and every
/// model, block state and item of the mods in `folders` that names one turned to it. How many files were put and how many turned.
pub fn old_block_files(vanilla: &Path, resources: &Path, folders: &[PathBuf]) -> (usize, usize) {
    use std::io::Read;
    const ASSETS: &str = "assets/minecraft/";
    let own = folders.iter().find_map(|f| {
        std::fs::read_dir(f.join("assets")).ok()?.flatten().find_map(|ns| {
            let name = ns.file_name().into_string().ok()?;
            (name != "minecraft" && ns.path().join("textures").is_dir()).then(|| (ns.path(), name))
        })
    });
    let (Some((dir, ns)), Ok(file)) = (own, std::fs::File::open(vanilla)) else {
        return (0, 0);
    };
    let Ok(mut zip) = zip::ZipArchive::new(std::io::BufReader::new(file)) else {
        return (0, 0);
    };
    // Their names as they are referred to (`block/chain`), of one kind.
    let gone = |zip: &zip::ZipArchive<_>, kind: &str, suffix: &str| -> HashSet<String> {
        zip.file_names()
            .filter(|n| !n.contains("..") && !resources.join(n).exists())
            .filter_map(|n| n.strip_prefix(ASSETS)?.strip_prefix(kind)?.strip_suffix(suffix))
            .filter(|n| OLD_KINDS.iter().any(|k| n.split_once('/').is_some_and(|(kind, _)| kind == *k)))
            .map(str::to_owned)
            .collect()
    };
    let old = Old {
        pictures: gone(&zip, "textures/", ".png"),
        models: gone(&zip, "models/", ".json"),
        ns,
    };
    let mut read = |name: String| {
        let mut bytes = Vec::new();
        zip.by_name(&name)
            .is_ok_and(|mut e| e.read_to_end(&mut bytes).is_ok())
            .then_some(bytes)
    };
    let write = |to: PathBuf, bytes: &[u8]| {
        to.parent().is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&to, bytes).is_ok()
    };
    let mut put = 0;
    for name in &old.pictures {
        for suffix in ["png", "png.mcmeta"] {
            if let Some(bytes) = read(format!("{ASSETS}textures/{name}.{suffix}")) {
                let to = dir.join("textures").join(format!("{}.{suffix}", old_name(name)));
                put += usize::from(write(to, &bytes));
            }
        }
    }
    let mut turned = 0;
    let mut wanted = Vec::new();
    for folder in folders {
        for ns in std::fs::read_dir(folder.join("assets")).into_iter().flatten().flatten() {
            for kind in ["models", "blockstates", "items"] {
                let mut files = Vec::new();
                code::collect(&ns.path().join(kind), &mut files);
                for file in files {
                    let Ok(text) = std::fs::read_to_string(&file) else {
                        continue;
                    };
                    let Ok(mut json) = serde_json::from_str(&text) else {
                        continue;
                    };
                    if old.turn(&mut json, "", &mut wanted) {
                        turned += usize::from(std::fs::write(&file, json.to_string()).is_ok());
                    }
                }
            }
        }
    }
    // The models they name, and the ones those are made from.
    let mut done = HashSet::new();
    while let Some(name) = wanted.pop() {
        if !done.insert(name.clone()) {
            continue;
        }
        let Some(mut json) = read(format!("{ASSETS}models/{name}.json"))
            .and_then(|b| serde_json::from_slice(&b).ok())
        else {
            continue;
        };
        old.turn(&mut json, "", &mut wanted);
        let to = dir.join("models").join(format!("{}.json", old_name(&name)));
        put += usize::from(write(to, json.to_string().as_bytes()));
    }
    (put, turned)
}

/// Where a mod's folder has vanilla's old `block/x`: `block/horizon_old/x`.
fn old_name(name: &str) -> String {
    let (kind, rest) = name.split_once('/').unwrap_or(("block", name));
    format!("{kind}/{OLD_PICTURES}/{rest}")
}

/// What 26.3 has no more, and the namespace it is put in ([`old_block_files`]).
struct Old {
    pictures: HashSet<String>,
    models: HashSet<String>,
    ns: String,
}

impl Old {
    /// Every reference in `json`, found under `key`, to one of them turned to its new place;
    /// the models met are added to `wanted`. Whether there was any.
    fn turn(&self, json: &mut serde_json::Value, key: &str, wanted: &mut Vec<String>) -> bool {
        use serde_json::Value as Json;
        match json {
            Json::Object(map) => {
                let mut any = false;
                for (k, v) in map.iter_mut() {
                    // A model's `textures` names its own keys: what is in it is a picture.
                    let key = if key == "textures" { key } else { k };
                    any |= self.turn(v, key, wanted);
                }
                any
            }
            Json::Array(list) => list.iter_mut().fold(false, |any, v| self.turn(v, key, wanted) | any),
            Json::String(name) => {
                let path = name.strip_prefix("minecraft:").unwrap_or(name);
                let gone = match key {
                    "textures" => self.pictures.contains(path),
                    "parent" | "model" => self.models.contains(path),
                    _ => false,
                };
                if gone {
                    if key != "textures" {
                        wanted.push(path.to_owned());
                    }
                    *name = format!("{}:{}", self.ns, old_name(path));
                }
                gone
            }
            _ => false,
        }
    }
}

/// The pictures of [`old_entity_pictures`] and [`old_block_files`] in `folders`: vanilla's old name of each
/// (`entity/chicken`) and the one it has there (`create:entity/horizon_old/chicken`).
pub fn old_picture_names(folders: &[PathBuf]) -> Vec<(String, String)> {
    fn walk(dir: &Path, kind: &str, at: &str, ns: &str, out: &mut Vec<(String, String)>) {
        for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
            let Ok(name) = entry.file_name().into_string() else {
                continue;
            };
            if entry.path().is_dir() {
                walk(&entry.path(), kind, &format!("{at}{name}/"), ns, out);
            } else if let Some(name) = name.strip_suffix(".png") {
                out.push((
                    format!("{kind}/{at}{name}"),
                    format!("{ns}:{kind}/{OLD_PICTURES}/{at}{name}"),
                ));
            }
        }
    }
    let mut out = Vec::new();
    for folder in folders {
        for ns in std::fs::read_dir(folder.join("assets")).into_iter().flatten().flatten() {
            if let Ok(name) = ns.file_name().into_string() {
                for kind in OLD_KINDS {
                    let dir = ns.path().join("textures").join(kind).join(OLD_PICTURES);
                    walk(&dir, kind, "", &name, &mut out);
                }
            }
        }
    }
    out
}

/// Whether a carried folder holds anything beside its manifest.
fn has_content(carry: &Path) -> bool {
    for dir in ["assets", "data"] {
        let mut stack = vec![carry.join(dir)];
        while let Some(at) = stack.pop() {
            for entry in std::fs::read_dir(&at).into_iter().flatten().flatten() {
                if entry.path().is_dir() {
                    stack.push(entry.path());
                } else {
                    return true;
                }
            }
        }
    }
    false
}

/// The jars a mod's `fabric.mod.json` carries inside it (`"jars": [{"file": ...}]`), and any under
/// `META-INF/jars/` it does not name. Fabric puts them where it likes: LibMultiPart ships a
/// dependency container whose four jars sit at the jar's root, not under `META-INF/jars/`.
fn carried_jars(zip: &mut zip::ZipArchive<std::io::Cursor<&[u8]>>) -> Vec<String> {
    let mut names: Vec<String> = mod_json(zip)
        .and_then(|j| j["jars"].as_array().cloned())
        .unwrap_or_default()
        .iter()
        .filter_map(|j| j["file"].as_str().map(str::to_owned))
        .collect();
    for name in zip.file_names() {
        // Fabric's, and Forge's Jar-in-Jar.
        if (name.starts_with("META-INF/jars/") || name.starts_with("META-INF/jarjar/"))
            && name.ends_with(".jar")
        {
            names.push(name.to_owned());
        }
    }
    names.sort();
    names.dedup();
    names
}

/// Whether a jar names itself a mod the Forge way (NeoForge's `neoforge.mods.toml`, Forge's
/// `mods.toml`): a `modId` in it. Create's Ponder and Flywheel ride in `META-INF/jarjar/` so.
fn forge_named(zip: &mut zip::ZipArchive<std::io::Cursor<&[u8]>>) -> bool {
    use std::io::Read;
    ["META-INF/neoforge.mods.toml", "META-INF/mods.toml"].iter().any(|name| {
        let mut text = String::new();
        zip.by_name(name)
            .ok()
            .is_some_and(|mut f| f.read_to_string(&mut text).is_ok())
            && text.lines().any(|l| {
                let l = l.trim();
                l.starts_with("modId") && l.split_once('=').is_some_and(|(_, v)| v.trim().trim_matches('"').len() > 0)
            })
    })
}

/// A jar's `fabric.mod.json`, when it has one that reads.
fn mod_json(zip: &mut zip::ZipArchive<std::io::Cursor<&[u8]>>) -> Option<serde_json::Value> {
    use std::io::Read;
    let mut text = String::new();
    zip.by_name("fabric.mod.json")
        .ok()?
        .read_to_string(&mut text)
        .ok()?;
    serde_json::from_str(&text).ok()
}

/// The mods a jar carries inside it (Fabric's jar-in-jar), written into `mods` as mods of their
/// own so the porter inventories them: a nested mod's blocks are only carried over when it has a
/// record there, and a mod that registers blocks in code alone (LibMultiPart's `container`, which
/// every Wired Redstone cable is a part of) has no assets to recognise it by. So every nested jar
/// that names itself a mod is written out, and every one is looked inside whether or not it is --
/// a dependency container is not a mod with content, but it holds four that are.
/// (horizon-jvm's `content.rs` does the same for 26.3's mods.)
pub(crate) fn nested_jars(bytes: &[u8], mods: &Path, depth: u32) {
    use std::io::Read;
    if depth == 0 {
        return;
    }
    let Ok(mut zip) = zip::ZipArchive::new(std::io::Cursor::new(bytes)) else {
        return;
    };
    for name in carried_jars(&mut zip) {
        let mut inner = Vec::new();
        let Ok(mut entry) = zip.by_name(&name) else {
            continue;
        };
        if entry.read_to_end(&mut inner).is_err() {
            continue;
        }
        drop(entry);
        let mut nested = match zip::ZipArchive::new(std::io::Cursor::new(&inner[..])) {
            Ok(nested) => nested,
            Err(_) => continue,
        };
        let named = mod_json(&mut nested)
            .is_some_and(|j| j["id"].as_str().is_some_and(|id| !id.is_empty()))
            || forge_named(&mut nested);
        let file_name = name.rsplit('/').next().unwrap_or(&name);
        let out = mods.join(file_name);
        if named && !out.exists() {
            let _ = std::fs::write(&out, &inner);
        }
        nested_jars(&inner, mods, depth - 1);
    }
}

/// The mods' own creative tabs (the facts' `creative_tabs`, as their own code fills them) as
/// content tabs (`data/<ns>/horizon/creative_tab/<path>.json`: a title, an icon, the items),
/// each in the carried mod that owns its namespace, so the creative menu has a tab per mod
/// beside the 26.3 mods' and vanilla's. The title in English, from the mod's own language file
/// when it is a translation key. How many were written.
pub(crate) fn creative_tabs(facts: &Path, carried: &[PathBuf]) -> usize {
    let Ok(text) = std::fs::read_to_string(facts) else {
        return 0;
    };
    let Ok(facts) = serde_json::from_str::<serde_json::Value>(&text) else {
        return 0;
    };
    let mut written = 0;
    for tab in facts["creative_tabs"].as_array().into_iter().flatten() {
        let Some((ns, path)) = tab["id"].as_str().and_then(|id| id.split_once(':')) else {
            continue;
        };
        let items: Vec<&str> = tab["items"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|i| i.as_str())
            .collect();
        let (Some(icon), false) = (tab["icon"].as_str(), items.is_empty()) else {
            continue;
        };
        // The carried mod with that namespace's files.
        let Some(carry) = carried
            .iter()
            .find(|c| c.join("assets").join(ns).is_dir() || c.join("data").join(ns).is_dir())
        else {
            continue;
        };
        let english = tab["title_key"].as_str().and_then(|key| {
            let lang = std::fs::read(carry.join("assets").join(ns).join("lang/en_us.json")).ok()?;
            let lang: serde_json::Value = serde_json::from_slice(&lang).ok()?;
            lang[key].as_str().map(str::to_owned)
        });
        let title = english
            .or_else(|| tab["title"].as_str().map(str::to_owned))
            .unwrap_or_else(|| path.to_owned());
        // An icon drawn by code alone (`builtin/entity`: Alex's Mobs' `tab_icon`, a turning
        // mob) draws nothing in a tab: the tab's first item stands for it.
        let drawn_by_code = icon.split_once(':').is_some_and(|(ins, ipath)| {
            carried.iter().any(|c| {
                std::fs::read(
                    c.join("assets")
                        .join(ins)
                        .join(format!("models/item/{ipath}.json")),
                )
                .ok()
                .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
                .is_some_and(|m| m["parent"].as_str() == Some("builtin/entity"))
            })
        });
        let icon = if drawn_by_code { items[0] } else { icon };
        let dir = carry.join("data").join(ns).join("horizon/creative_tab");
        let file = serde_json::json!({ "title": title, "icon": icon, "items": items });
        if std::fs::create_dir_all(&dir).is_ok()
            && std::fs::write(
                dir.join(format!("{}.json", path.replace('/', "_"))),
                file.to_string(),
            )
            .is_ok()
        {
            written += 1;
        }
    }
    written
}

/// The carried mod whose files hold namespace `ns`.
fn carrying<'a>(carried: &'a [PathBuf], ns: &str) -> Option<&'a PathBuf> {
    carried
        .iter()
        .find(|c| c.join("assets").join(ns).is_dir() || c.join("data").join(ns).is_dir())
}

/// The mods' own effects (the facts' `mob_effects`: Farmer's Delight's Comfort, Nourishment) as
/// content effects (`data/<ns>/horizon/mob_effect/<path>.json`: a category and a colour), so
/// Horizon has them: given by food and `/effect`, shown on the HUD with the mod's icon, saved.
/// What each does runs in the runtime (`game/java_mods_120/effects.rs`). How many were written.
pub(crate) fn mob_effects(facts: &serde_json::Value, carried: &[PathBuf]) -> usize {
    let mut written = 0;
    for effect in facts["mob_effects"].as_array().into_iter().flatten() {
        let Some((ns, path)) = effect["id"].as_str().and_then(|id| id.split_once(':')) else {
            continue;
        };
        let (Some(category), Some(color)) = (effect["category"].as_str(), effect["color"].as_u64())
        else {
            continue;
        };
        let Some(carry) = carrying(carried, ns) else {
            continue;
        };
        let file = carry
            .join("data")
            .join(ns)
            .join("horizon/mob_effect")
            .join(format!("{path}.json"));
        let json = serde_json::json!({"category": category, "color": color & 0xFF_FFFF});
        if file
            .parent()
            .is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&file, json.to_string()).is_ok()
        {
            written += 1;
        }
    }
    written
}

/// A food of the mods' as 26.3 eats it: its `consume` facts (how long, eaten or drunk, the
/// effects its food gives with their chances, what it leaves) as the `minecraft:consumable` and
/// `minecraft:use_remainder` components, as 1.21.2's datafix turns 1.21.1's food into them.
fn consumable(consume: &serde_json::Value) -> (serde_json::Value, Option<serde_json::Value>) {
    let drink = consume["animation"] == "drink";
    let effects: Vec<serde_json::Value> = consume["effects"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|e| {
            Some(serde_json::json!({
                "type": "minecraft:apply_effects",
                "effects": [{
                    "id": e["id"].as_str()?,
                    "duration": e["duration"].as_i64().unwrap_or(0),
                    "amplifier": e["amplifier"].as_i64().unwrap_or(0),
                }],
                "probability": e["probability"].as_f64().unwrap_or(1.0),
            }))
        })
        .collect();
    let component = serde_json::json!({
        "consume_seconds": consume["seconds"].as_f64().unwrap_or(1.6),
        "animation": if drink { "drink" } else { "eat" },
        "sound": if drink { "minecraft:entity.generic.drink" } else { "minecraft:entity.generic.eat" },
        "has_consume_particles": !drink,
        "on_consume_effects": effects,
    });
    let remainder = consume["remainder"]
        .as_str()
        .map(|id| serde_json::json!({"id": id, "count": 1}));
    (component, remainder)
}

/// How long the wood and wool a mod puts in vanilla's tags burns: those tags are fuel in both versions, and a runtime that
/// has loaded no data yet does not know who is in them.
const FUEL_TAGS: &[(&str, i64)] = &[
    ("logs", 300), ("bamboo_blocks", 300), ("planks", 300), ("wooden_stairs", 300), ("wooden_slabs", 150), ("wooden_trapdoors", 300),
    ("wooden_pressure_plates", 300), ("wooden_fences", 300), ("fence_gates", 300), ("banners", 300), ("signs", 200), ("hanging_signs", 800),
    ("wooden_doors", 200), ("boats", 1200), ("wool", 100), ("wooden_buttons", 100), ("saplings", 100), ("wool_carpets", 67),
];

/// The items in vanilla's item tag `tag`, and in the tags in it, as the carried mods' data has them.
fn tagged(carried: &[PathBuf], tag: &str, seen: &mut HashSet<String>, out: &mut HashSet<String>) {
    if !seen.insert(tag.to_owned()) {
        return;
    }
    let (ns, path) = tag.split_once(':').unwrap_or(("minecraft", tag));
    for carry in carried {
        let file = carry.join("data").join(ns).join("tags/item").join(format!("{path}.json"));
        let values = std::fs::read_to_string(file).ok().and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok());
        for value in values.iter().filter_map(|v| v["values"].as_array()).flatten() {
            let Some(id) = value.as_str().or_else(|| value["id"].as_str()) else { continue };
            match id.strip_prefix('#') {
                Some(inner) => tagged(carried, inner, seen, out),
                None => _ = out.insert(id.to_owned()),
            }
        }
    }
}

/// What an item is in a furnace and a composter, on every item of the mods' and on their blocks' items; and for those, which
/// have no declaration of their own, their stack size, rarity and worn place too (a cooking pot stacked to 64). How many.
pub(crate) fn numbers(facts: &serde_json::Value, carried: &[PathBuf]) -> usize {
    let (mut burning, mut never) = (HashMap::new(), HashSet::new());
    tagged(carried, "minecraft:non_flammable_wood", &mut HashSet::new(), &mut never);
    for (tag, ticks) in FUEL_TAGS {
        let mut items = HashSet::new();
        tagged(carried, &format!("minecraft:{tag}"), &mut HashSet::new(), &mut items);
        for item in items.into_iter().filter(|i| !never.contains(i)) {
            burning.entry(item).or_insert(*ticks);
        }
    }
    let mut written = 0;
    for (id, item) in facts["items"].as_object().into_iter().flatten() {
        let Some((ns, path)) = id.split_once(':').filter(|(ns, _)| *ns != "minecraft") else { continue };
        let Some(data) = carrying(carried, ns).map(|c| c.join("data").join(ns).join("horizon")) else { continue };
        let known = &item["components"];
        let mut own = serde_json::Map::new();
        for name in ["minecraft:cooking_fuel", "minecraft:compostable"] {
            if let Some(value) = known.get(name) {
                own.insert(name.into(), value.clone());
            }
        }
        if let Some(ticks) = burning.get(id)
            && !own.contains_key("minecraft:cooking_fuel")
        {
            own.insert("minecraft:cooking_fuel".into(), serde_json::json!({"burn_time": ticks, "speed_multiplier": 1.0}));
        }
        let mut file = data.join("item").join(format!("{path}.json"));
        if !file.is_file() {
            file = data.join("block").join(format!("{path}.json"));
            for (name, plain) in [("minecraft:max_stack_size", serde_json::json!(64)), ("minecraft:rarity", serde_json::json!("common"))] {
                if let Some(value) = known.get(name).filter(|v| **v != plain) {
                    own.insert(name.into(), value.clone());
                }
            }
            if let Some(value) = known.get("minecraft:equippable") {
                own.insert("minecraft:equippable".into(), value.clone());
            }
        }
        if own.is_empty() {
            continue;
        }
        let Some(mut decl) = std::fs::read_to_string(&file).ok().and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok()) else { continue };
        // (A block with no item has none to give them to.)
        if decl["item"] == false || !decl.is_object() {
            continue;
        }
        let Some(components) = decl["components"].as_object_mut() else {
            decl["components"] = serde_json::Value::Object(own);
            written += usize::from(std::fs::write(&file, serde_json::to_string_pretty(&decl).unwrap_or_default()).is_ok());
            continue;
        };
        for (name, value) in own {
            components.entry(name).or_insert(value);
        }
        written += usize::from(std::fs::write(&file, serde_json::to_string_pretty(&decl).unwrap_or_default()).is_ok());
    }
    written
}

/// Every food of the mods' eaten as in 1.20.1 ([`consumable`]): written over its carried item
/// declaration's components. How many foods.
pub(crate) fn foods(facts: &serde_json::Value, carried: &[PathBuf]) -> usize {
    let mut written = 0;
    for (id, item) in facts["items"].as_object().into_iter().flatten() {
        let Some(consume) = item.get("consume") else {
            continue;
        };
        let Some((ns, path)) = id.split_once(':') else {
            continue;
        };
        let Some(carry) = carrying(carried, ns) else {
            continue;
        };
        let file = carry
            .join("data")
            .join(ns)
            .join("horizon/item")
            .join(format!("{path}.json"));
        let Ok(text) = std::fs::read_to_string(&file) else {
            continue;
        };
        let Ok(mut decl) = serde_json::from_str::<serde_json::Value>(&text) else {
            continue;
        };
        let (component, remainder) = consumable(consume);
        let Some(components) = decl
            .as_object_mut()
            .map(|d| {
                d.entry("components")
                    .or_insert_with(|| serde_json::json!({}))
            })
            .and_then(|c| c.as_object_mut())
        else {
            continue;
        };
        // What 1.21.1 kept in the food itself.
        if let Some(food) = components.get_mut("minecraft:food").and_then(|f| f.as_object_mut()) {
            for old in ["effects", "eat_seconds", "using_converts_to"] {
                food.remove(old);
            }
        }
        components.insert("minecraft:consumable".into(), component);
        if let Some(remainder) = remainder {
            components.insert("minecraft:use_remainder".into(), remainder);
        }
        if std::fs::write(
            &file,
            serde_json::to_string_pretty(&decl).unwrap_or_default(),
        )
        .is_ok()
        {
            written += 1;
        }
    }
    written
}

/// The trades the mods add to villagers and the wandering trader (the facts' `trades`: each
/// listing's offer, as 26.3's `villager_trade` has it) as data: each a `villager_trade` in the
/// carried mod of the namespace it trades in, joined to its level's (or the wandering trader
/// pool's) tag, which the trade sets draw from beside vanilla's. How many trades.
pub(crate) fn trades(facts: &serde_json::Value, carried: &[PathBuf]) -> usize {
    use std::collections::BTreeMap;
    // The tags each carried mod adds to: (carry, set) -> trade ids.
    let mut tags: BTreeMap<(PathBuf, String), Vec<String>> = BTreeMap::new();
    let mut counts: BTreeMap<(String, String), usize> = BTreeMap::new();
    let mut written = 0;
    for trade in facts["trades"].as_array().into_iter().flatten() {
        let (Some(set), Some(offer)) = (trade["set"].as_str(), trade.get("offer")) else {
            continue;
        };
        // The namespace of a mod's item it trades in: the trade is that mod's. A mod's own profession's are its own.
        let (owner, set) = set.split_once(':').map_or((None, set), |(ns, set)| (Some(ns), set));
        let ns = owner.or_else(|| {
            ["gives", "wants", "additional_wants"]
                .iter()
                .filter_map(|k| offer[*k]["id"].as_str())
                .filter_map(|id| id.split_once(':').map(|(ns, _)| ns))
                .find(|ns| *ns != "minecraft" && carrying(carried, ns).is_some())
        });
        let Some(ns) = ns else {
            continue;
        };
        let Some(carry) = carrying(carried, ns) else {
            continue;
        };
        let n = counts.entry((ns.to_owned(), set.to_owned())).or_default();
        *n += 1;
        let path = format!("{set}/{}", n);
        let file = carry
            .join("data")
            .join(ns)
            .join("villager_trade")
            .join(format!("{path}.json"));
        if file
            .parent()
            .is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&file, offer.to_string()).is_ok()
        {
            tags.entry((carry.clone(), owner.map_or_else(|| set.to_owned(), |ns| format!("{ns}:{set}"))))
                .or_default()
                .push(format!("{ns}:{path}"));
            written += 1;
        }
    }
    for ((carry, set), ids) in tags {
        // (A profession of their own: a set of its own, two offers a level as vanilla's.)
        if let Some((ns, set)) = set.split_once(':') {
            let file = carry.join("data").join(ns).join("trade_set").join(format!("{set}.json"));
            let json = serde_json::json!({"amount": 2, "random_sequence": format!("{ns}:trade_set/{set}"), "trades": ids});
            if let Some(dir) = file.parent() {
                let _ = std::fs::create_dir_all(dir);
            }
            let _ = std::fs::write(&file, json.to_string());
            continue;
        }
        let file = carry
            .join("data/minecraft/tags/villager_trade")
            .join(format!("{set}.json"));
        let json = serde_json::json!({"replace": false, "values": ids});
        if let Some(dir) = file.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let _ = std::fs::write(&file, json.to_string());
    }
    written
}

/// The mods' own villager professions, for the game ([`professions`]).
pub const PROFESSIONS: &str = "professions.json";

/// The mods' own villager professions (the facts' `professions`), each with the trade sets [`trades`] wrote for it
/// (`"trades": {"1": set id}`), and their names where the game looks for them. Those with a block to work at.
pub(crate) fn professions(facts: &serde_json::Value, carried: &[PathBuf]) -> Vec<serde_json::Value> {
    let mut all = Vec::new();
    for profession in facts["professions"].as_array().into_iter().flatten() {
        let Some((ns, path)) = profession["id"].as_str().and_then(|id| id.split_once(':')) else { continue };
        let Some(carry) = carrying(carried, ns) else { continue };
        if profession["work"].as_array().is_none_or(Vec::is_empty) {
            continue;
        }
        let mut one = profession.clone();
        let sets: serde_json::Map<String, serde_json::Value> = (1..=5)
            .filter(|level| carry.join("data").join(ns).join("trade_set").join(format!("{path}/level_{level}.json")).exists())
            .map(|level| (level.to_string(), format!("{ns}:{path}/level_{level}").into()))
            .collect();
        one["trades"] = sets.into();
        // Forge's key has the mod's name in it, vanilla's only the profession's.
        let old = [format!("entity.minecraft.villager.{ns}.{path}"), format!("entity.minecraft.villager.{path}")];
        for lang in carried.iter().flat_map(|c| std::fs::read_dir(c.join("assets")).into_iter().flatten().flatten()) {
            for file in std::fs::read_dir(lang.path().join("lang")).into_iter().flatten().flatten() {
                let Ok(text) = std::fs::read_to_string(file.path()) else { continue };
                if !old.iter().any(|key| text.contains(key.as_str())) {
                    continue;
                }
                let Ok(serde_json::Value::Object(mut names)) = serde_json::from_str(&text) else { continue };
                if let Some(name) = old.iter().find_map(|key| names.get(key)).cloned() {
                    names.insert(format!("entity.minecraft.villager.{ns}:{path}"), name);
                    let _ = std::fs::write(file.path(), serde_json::Value::Object(names).to_string());
                }
            }
        }
        all.push(one);
    }
    all
}

/// Vanilla's blocks in the facts as 26.3 has them. The facts are 1.20.1's, and the carry-over
/// borrows vanilla states for mods' shapes (`"shape": "minecraft:piglin_head[rotation=0]"`): a
/// state 26.3 doesn't have (its heads gained `powered`) makes the game refuse every content mod.
/// So a vanilla block 26.3 lacks, or whose property names changed, leaves the facts, and of the
/// others only the states 26.3 has stay. 26.3's states come from the prepared `facts.json`.
pub(crate) fn vanilla_as_in_26_3(facts: &Path, resources: &Path) -> Result<(), String> {
    use serde_json::Value;
    use std::collections::{BTreeMap, BTreeSet};
    let read = |p: &Path| -> Result<Value, String> {
        let text = std::fs::read_to_string(p).map_err(|e| format!("{}: {e}", p.display()))?;
        serde_json::from_str(&text).map_err(|e| format!("{}: {e}", p.display()))
    };
    let prepared = read(&resources.join("facts.json"))?;
    // 26.3: block -> its states as sorted "k=v,..." keys.
    let mut states: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
    for s in prepared["states"].as_array().into_iter().flatten() {
        let Some(id) = s.get(0).and_then(Value::as_str) else {
            continue;
        };
        let key = state_key(s.get(4).and_then(|x| x.get("properties")));
        states.entry(id.to_owned()).or_default().insert(key);
    }
    let mut ours = read(facts)?;
    let Some(blocks) = ours["blocks"].as_object_mut() else {
        return Ok(());
    };
    let vanilla: Vec<String> = blocks
        .keys()
        .filter(|k| k.starts_with("minecraft:"))
        .cloned()
        .collect();
    for id in vanilla {
        let Some(theirs) = states.get(&id) else {
            blocks.remove(&id);
            continue;
        };
        let block = &mut blocks[&id];
        let Some(own) = block["states"].as_object_mut() else {
            continue;
        };
        own.retain(|key, _| theirs.contains(&sorted(key)));
        if own.is_empty() {
            blocks.remove(&id);
        }
    }
    let text = serde_json::to_string(&ours).map_err(|e| e.to_string())?;
    std::fs::write(facts, text).map_err(|e| format!("{}: {e}", facts.display()))
}

/// A state's properties as a key with the names sorted: "a=1,b=x".
fn state_key(properties: Option<&serde_json::Value>) -> String {
    let mut parts: Vec<String> = properties
        .and_then(|p| p.as_object())
        .map(|o| {
            o.iter()
                .map(|(k, v)| format!("{k}={}", v.as_str().unwrap_or_default()))
                .collect()
        })
        .unwrap_or_default();
    parts.sort();
    parts.join(",")
}

/// A facts state key ("rotation=0,powered=true", in the block's property order) sorted.
fn sorted(key: &str) -> String {
    let mut parts: Vec<&str> = key.split(',').filter(|p| !p.is_empty()).collect();
    parts.sort_unstable();
    parts.join(",")
}

/// Builds the content mods of `jars` into `cache` with the running 1.20.1 runtime (booted with
/// these jars and the platform jar), for the prepared game at `resources`: the folders to load.
pub fn build(
    runtime: &mut Runtime120,
    jars: &[PathBuf],
    resources: &Path,
    cache: &Path,
    log: &dyn Fn(String),
) -> Result<Vec<PathBuf>, String> {
    let _ = std::fs::remove_dir_all(cache);
    let work = cache.join("work");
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
    let (loader, loader_version) = runtime.loader.component();
    let pack = serde_json::json!({
        "components": [
            {"uid": "net.minecraft", "version": "1.20.1"},
            {"uid": loader, "version": loader_version},
        ]
    });
    std::fs::write(instance.join("mmc-pack.json"), pack.to_string())
        .map_err(|e| format!("mmc-pack.json: {e}"))?;
    // What the mods make in runtime resource packs (ARRP's): into their jars, carried as theirs.
    let packs = cache.join("runtime_packs");
    let written = runtime.call_with(
        "runtimePacks",
        &[Value::Str(packs.to_string_lossy().into_owned())],
    )?;
    let from_packs = code::add_runtime_packs(&written, &packs, &mods, &|l| {
        log(format!("1.20.1 mods' content: {l}"))
    });
    if from_packs > 0 {
        log(format!(
            "1.20.1 mods' content: {from_packs} file(s) from their runtime resource packs"
        ));
    }
    let log_line = |line: String| log(format!("1.20.1 mods' content: {line}"));
    horizon_port_pack::pipeline::import(&instance, &work, &log_line)?;
    let records = horizon_port_pack::pipeline::inventory(&work, true, &log_line)?;
    let facts = work.join("oracle/facts.json");
    let namespaces =
        runtime.call_with("facts", &[Value::Str(facts.to_string_lossy().into_owned())])?;
    log(format!(
        "1.20.1 mods' content: the mods register in {}",
        if namespaces.is_empty() {
            "no namespace of their own"
        } else {
            &namespaces
        }
    ));
    vanilla_as_in_26_3(&facts, resources)?;
    // Every jar is carried: its assets and data under its own namespaces.
    let all: Vec<String> = records.iter().map(|r| r.key.clone()).collect();
    horizon_port_pack::pipeline::carry(&work, Some(resources), &all, &log_line)?;
    let hidden = hide_blocks_without_files(&facts, &carried(&work));
    if hidden > 0 {
        log(format!("1.20.1 mods' content: {hidden} block(s) only their code draws"));
    }
    let added = loot_added(&runtime.call_with("lootAdded", &[])?);
    let pools: usize = added.values().map(Vec::len).sum();
    if pools > 0 {
        log(format!(
            "1.20.1 mods' content: {pools} loot pool(s) they add to {} table(s)",
            added.len()
        ));
    }
    std::fs::create_dir_all(cache).map_err(|e| format!("{}: {e}", cache.display()))?;
    std::fs::write(
        cache.join(LOOT_ADDED),
        serde_json::to_vec(&added).unwrap_or_default(),
    )
    .map_err(|e| format!("{LOOT_ADDED}: {e}"))?;
    match runtime.call_with("blockTints", &[]) {
        Ok(tints) => std::fs::write(cache.join(BLOCK_TINTS), tints)
            .map_err(|e| format!("{BLOCK_TINTS}: {e}"))?,
        Err(e) => log(format!(
            "1.20.1 mods' content: their block tints were not read: {e}"
        )),
    }
    let changes = runtime.call_with("biomeChanges", &[])?;
    let modifiers = biome_modifiers(&changes, &carried(&work));
    match runtime.call_with("biomeRegions", &[]) {
        Ok(regions) => crate::regions::keep(&regions, cache, resources, &carried(&work), "1.20.1", log)?,
        Err(e) => log(format!("1.20.1 mods' content: their biome regions were not read: {e}")),
    }
    if modifiers > 0 {
        log(format!(
            "1.20.1 mods' content: {modifiers} biome modifier(s) from the mods' Fabric biome changes"
        ));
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
        log(format!("1.20.1 mods' content: {} villager profession(s) of theirs", jobs.len()));
    }
    std::fs::write(cache.join(PROFESSIONS), serde_json::Value::Array(jobs).to_string()).map_err(|e| format!("{PROFESSIONS}: {e}"))?;
    if traded > 0 {
        log(format!(
            "1.20.1 mods' content: {traded} villager trade(s) of theirs"
        ));
    }
    if effects + eaten > 0 {
        log(format!(
            "1.20.1 mods' content: {effects} effect(s) of their own, {eaten} food(s) eaten as in 1.20.1"
        ));
    }
    let worldgen = worldgen_pack(&mods, resources, &cache.join(WORLDGEN_PACK), log)?;
    if worldgen > 0 {
        log(format!(
            "1.20.1 mods' content: {worldgen} world generation file(s) as a data pack"
        ));
    }
    let textures = cache.join("spawn_egg");
    let eggs = runtime.call_with(
        "spawnEggs",
        &[Value::Str(textures.to_string_lossy().into_owned())],
    )?;
    let eggs = spawn_eggs(&eggs, &textures, &carried(&work));
    if eggs > 0 {
        log(format!(
            "1.20.1 mods' content: {eggs} spawn egg(s) drawn as 1.20.1 draws them"
        ));
    }
    match runtime.call_with("itemTints", &[]) {
        Ok(tints) => {
            let tinted = item_tints(&tints, &carried(&work));
            if tinted > 0 {
                log(format!(
                    "1.20.1 mods' content: {tinted} item(s) tinted as their code tints them"
                ));
            }
        }
        Err(e) => log(format!(
            "1.20.1 mods' content: their item tints were not read: {e}"
        )),
    }
    let drawn = cache.join("code_items");
    let items = runtime.call_with(
        "codeItems",
        &[Value::Str(drawn.to_string_lossy().into_owned())],
    )?;
    let items = code::code_items(&items, &drawn, &carried(&work), &|l| {
        log(format!("1.20.1 mods' content: {l}"))
    });
    if items > 0 {
        log(format!(
            "1.20.1 mods' content: {items} item(s) drawn by their code, as models"
        ));
    }
    let tabs = creative_tabs(&facts, &carried(&work));
    if tabs > 0 {
        log(format!(
            "1.20.1 mods' content: {tabs} creative tab(s) of their own"
        ));
    }
    let _ = std::fs::remove_dir_all(&instance);
    std::fs::write(cache.join("stamp"), stamp(jars)).map_err(|e| format!("stamp: {e}"))?;
    Ok(carried(&work))
}

/// Whether a jar's data file is world generation: a level stem, a dimension type, a worldgen
/// registry's file or a worldgen tag (1.20.1's folder names).
fn is_worldgen(name: &str) -> bool {
    let Some((_, path)) = name.strip_prefix("data/").and_then(|r| r.split_once('/')) else {
        return false;
    };
    name.ends_with(".json")
        && [
            "dimension/",
            "dimension_type/",
            "worldgen/",
            "tags/worldgen/",
            // The block tags the features' predicates name (`#terralith:stone`).
            "tags/block/",
            "tags/blocks/",
        ]
        .iter()
        .any(|k| path.starts_with(k))
}

/// The mods' spawn eggs as 1.20.1 draws them. A 1.20.1 egg's model is vanilla's
/// `item/template_spawn_egg`: one egg texture and one of spots, tinted with the egg's two colours
/// in code (`SpawnEggItem.getColor`). 26.3 gives each egg a texture of its own and has neither
/// that model nor its textures, so the eggs drew as nothing. Each such egg gets a model of the two
/// layers (the textures from 1.20.1's own jar, which the runtime wrote into `textures`, copied
/// beside the mod's) and an item definition tinting them with its colours (`eggs`: the runtime's
/// `spawnEggs`, `{item: [egg, spots]}`). An egg with a model of its own keeps it. How many eggs.
pub(crate) fn spawn_eggs(eggs: &str, textures: &Path, carried: &[PathBuf]) -> usize {
    let Ok(serde_json::Value::Object(eggs)) = serde_json::from_str(eggs) else {
        return 0;
    };
    let mut written = 0;
    for (id, colours) in eggs {
        let (Some((ns, path)), Some(egg), Some(spots)) =
            (id.split_once(':'), colours[0].as_i64(), colours[1].as_i64())
        else {
            continue;
        };
        let Some(carry) = carrying(carried, ns) else {
            continue;
        };
        let assets = carry.join("assets").join(ns);
        let model = assets.join("models/item").join(format!("{path}.json"));
        let parent = std::fs::read(&model)
            .ok()
            .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
            .map(|m| m["parent"].as_str().unwrap_or_default().to_owned());
        if parent
            .as_deref()
            .is_some_and(|p| !p.ends_with("template_spawn_egg"))
        {
            continue;
        }
        let item_textures = assets.join("textures/item");
        let copied = ["spawn_egg", "spawn_egg_overlay"].iter().all(|name| {
            let to = item_textures.join(format!("horizon_{name}.png"));
            to.is_file()
                || (std::fs::create_dir_all(&item_textures).is_ok()
                    && std::fs::copy(textures.join(format!("{name}.png")), &to).is_ok())
        });
        if !copied {
            continue;
        }
        let model_json = serde_json::json!({"parent": "minecraft:item/generated", "textures": {
            "layer0": format!("{ns}:item/horizon_spawn_egg"),
            "layer1": format!("{ns}:item/horizon_spawn_egg_overlay")}});
        let tint = |rgb: i64| {
            serde_json::json!({"type": "minecraft:constant",
            "value": (0xFF00_0000_u32 | (rgb as u32 & 0xFF_FFFF)) as i32})
        };
        let definition = serde_json::json!({"model": {"type": "minecraft:model",
            "model": format!("{ns}:item/{path}"), "tints": [tint(egg), tint(spots)]}});
        let definition_file = assets.join("items").join(format!("{path}.json"));
        let ok = model
            .parent()
            .is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&model, model_json.to_string()).is_ok()
            && definition_file
                .parent()
                .is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&definition_file, definition.to_string()).is_ok();
        written += usize::from(ok);
    }
    written
}

/// The mods' items tinted in code (the runtime's `itemTints`: `{item: [ARGB a tint index, -1
/// none]}`, their ItemColors: a leaves item's foliage green). 26.3 tints in the item's
/// definition, so each such item's gets the colours as constants on its model (a definition
/// made for it when the carry-over gave none). How many items.
pub(crate) fn item_tints(tints: &str, carried: &[PathBuf]) -> usize {
    let Ok(serde_json::Value::Object(tints)) = serde_json::from_str(tints) else {
        return 0;
    };
    let mut written = 0;
    for (id, layers) in tints {
        let (Some((ns, path)), Some(layers)) = (id.split_once(':'), layers.as_array()) else {
            continue;
        };
        let Some(carry) = carrying(carried, ns) else {
            continue;
        };
        let file = carry
            .join("assets")
            .join(ns)
            .join("items")
            .join(format!("{path}.json"));
        let mut definition = std::fs::read(&file)
            .ok()
            .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
            .unwrap_or_else(|| {
                serde_json::json!({"model": {"type": "minecraft:model",
                "model": format!("{ns}:item/{path}")}})
            });
        let model = &mut definition["model"];
        // Only a plain model takes tints (one chosen by a condition or a select keeps its own).
        if model["type"].as_str() != Some("minecraft:model") || model.get("tints").is_some() {
            continue;
        }
        let constants: Vec<serde_json::Value> = layers
            .iter()
            .map(|c| {
                serde_json::json!({"type": "minecraft:constant",
                "value": c.as_i64().unwrap_or(-1) as i32})
            })
            .collect();
        model["tints"] = serde_json::Value::Array(constants);
        let ok = file
            .parent()
            .is_some_and(|d| std::fs::create_dir_all(d).is_ok())
            && std::fs::write(&file, definition.to_string()).is_ok();
        written += usize::from(ok);
    }
    written
}

/// The pools the mods add to loot tables in code (the runtime's `lootAdded`: Fabric's
/// `LootTableEvents.MODIFY`, `{table: [pool]}` in 1.20.1's JSON) in 26.3's form, as the carry-over
/// upgrades a 1.20.1 mod's own loot tables, by table id: what Horizon adds when it loads a table.
fn loot_added(json: &str) -> std::collections::BTreeMap<String, Vec<serde_json::Value>> {
    let Ok(serde_json::Value::Object(tables)) = serde_json::from_str(json) else {
        return Default::default();
    };
    tables
        .into_iter()
        .filter_map(|(id, pools)| {
            let mut table = serde_json::json!({ "pools": pools });
            horizon_port_pack::legacy120::loot(&mut table);
            horizon_port_pack::carry::upgrade_loot(&mut table);
            horizon_port_pack::carry::renamed_ids(&mut table);
            match table["pools"].take() {
                serde_json::Value::Array(pools) if !pools.is_empty() => Some((id, pools)),
                _ => None,
            }
        })
        .collect()
}

/// A multi-version data pack's files for 26.3 (Geophilic's `biomes_26_3`, `f26-3`): the overlay
/// folders its `pack.mcmeta` lists for a pack format range holding 26.3's, in their order, each
/// over the ones before. They are under `data/` as a pack's own, world generation and block tags
/// only.
fn native_overlays(
    zip: &mut zip::ZipArchive<std::fs::File>,
) -> std::collections::BTreeMap<String, Vec<u8>> {
    use std::io::Read;
    let mut out = std::collections::BTreeMap::new();
    let mut meta = String::new();
    if !zip
        .by_name("pack.mcmeta")
        .is_ok_and(|mut e| e.read_to_string(&mut meta).is_ok())
    {
        return out;
    }
    let Ok(meta) = serde_json::from_str::<serde_json::Value>(&meta) else {
        return out;
    };
    let format = horizon_port_pack::upgrade::PACK_FORMAT;
    let major = |v: &serde_json::Value| {
        v.as_u64().or_else(|| {
            v.as_array()
                .and_then(|a| a.first())
                .and_then(|x| x.as_u64())
        })
    };
    let dirs: Vec<String> = meta["overlays"]["entries"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|e| {
            let (min, max) = match (e.get("min_format"), e.get("max_format")) {
                (Some(a), Some(b)) => (major(a), major(b)),
                _ => match e.get("formats") {
                    Some(serde_json::Value::Array(a)) if a.len() == 2 => {
                        (major(&a[0]), major(&a[1]))
                    }
                    Some(f) if f.is_u64() => (f.as_u64(), f.as_u64()),
                    Some(f) => (
                        f.get("min_inclusive").and_then(|x| x.as_u64()),
                        f.get("max_inclusive").and_then(|x| x.as_u64()),
                    ),
                    None => (None, None),
                },
            };
            min.zip(max)
                .is_some_and(|(a, b)| a <= format && format <= b)
        })
        .filter_map(|e| e["directory"].as_str().map(str::to_owned))
        .collect();
    for dir in dirs {
        let prefix = format!("{dir}/");
        let names: Vec<String> = zip
            .file_names()
            .filter_map(|n| n.strip_prefix(&prefix))
            .filter(|n| is_worldgen(n))
            .map(str::to_owned)
            .collect();
        for name in names {
            let mut bytes = Vec::new();
            if zip
                .by_name(&format!("{prefix}{name}"))
                .is_ok_and(|mut e| e.read_to_end(&mut bytes).is_ok())
            {
                out.insert(name, bytes);
            }
        }
    }
    out
}

/// Whether a jar entry is a block tag, in 1.20.1's folder or 26.3's.
fn is_block_tag(name: &str) -> bool {
    name.strip_prefix("data/")
        .and_then(|r| r.split_once('/'))
        .is_some_and(|(_, p)| p.starts_with("tags/blocks/") || p.starts_with("tags/block/"))
}

/// Whether a jar's world generation files (`is_worldgen`) need the pack: it changes vanilla's
/// (a file under `minecraft` other than a tag) or adds a dimension of its own, whose level stem
/// the generator reads only from a pack.
fn needs_pack(names: &[String]) -> bool {
    names.iter().filter(|n| !is_block_tag(n)).any(|n| {
        (n.starts_with("data/minecraft/") && !n.starts_with("data/minecraft/tags/"))
            || n.strip_prefix("data/")
                .and_then(|r| r.split_once('/'))
                .is_some_and(|(_, path)| path.starts_with("dimension/"))
    })
}

/// Leaves out the density functions of a mod's own type that no world generation needs (Lithostitched's
/// regions, there for mods that ask for them): Horizon's generator knows vanilla's types alone, and one
/// function it can't read refuses all the rest. With them go those that name them. One a noise setting needs
/// stays, and the generator says so. Their ids, sorted.
fn drop_own_densities(files: &mut std::collections::BTreeMap<String, Vec<u8>>) -> Vec<String> {
    use serde_json::Value as Json;
    use std::collections::{BTreeMap, BTreeSet};
    /// Whether some `type` in it isn't vanilla's; every text in it goes in `named`.
    fn read(v: &Json, named: &mut BTreeSet<String>) -> bool {
        match v {
            Json::String(text) => {
                named.insert(text.clone());
                false
            }
            Json::Array(all) => all.iter().fold(false, |own, v| read(v, named) | own),
            Json::Object(all) => all.iter().fold(false, |own, (key, v)| {
                let theirs = key == "type"
                    && v.as_str().is_some_and(|t| t.contains(':') && !t.starts_with("minecraft:"));
                read(v, named) | theirs | own
            }),
            _ => false,
        }
    }
    let id = |name: &str| {
        let (ns, path) = name.strip_prefix("data/")?.split_once("/worldgen/density_function/")?;
        Some(format!("{ns}:{}", path.strip_suffix(".json")?))
    };
    let (mut functions, mut needed) = (BTreeMap::new(), BTreeSet::new());
    let mut out = BTreeSet::new();
    for (name, bytes) in files.iter() {
        let function = id(name);
        if function.is_none() && !name.contains("/worldgen/noise_settings/") {
            continue;
        }
        let Ok(v) = serde_json::from_slice::<Json>(bytes) else {
            continue;
        };
        let mut named = BTreeSet::new();
        let own = read(&v, &mut named);
        match function {
            Some(function) => {
                if own {
                    out.insert(function.clone());
                }
                functions.insert(function, named);
            }
            None => needed.extend(named),
        }
    }
    // What the settings need, through what those need.
    let mut look: Vec<String> = needed.iter().cloned().collect();
    while let Some(next) = look.pop() {
        for more in functions.get(&next).into_iter().flatten() {
            if needed.insert(more.clone()) {
                look.push(more.clone());
            }
        }
    }
    loop {
        let more: Vec<String> = (functions.iter())
            .filter(|(id, named)| !out.contains(*id) && named.iter().any(|n| out.contains(n)))
            .map(|(id, _)| id.clone())
            .collect();
        if more.is_empty() {
            break;
        }
        out.extend(more);
    }
    out.retain(|id| !needed.contains(id));
    files.retain(|name, _| id(name).is_none_or(|id| !out.contains(&id)));
    out.into_iter().collect()
}

/// Leaves out the carvers of a mod's own type (Deeper and Darker's `noodles`), and the biomes'
/// mentions of them: Horizon's generator carves only vanilla's types, and refuses a world with
/// any other. Their ids, sorted.
fn drop_own_carvers(files: &mut std::collections::BTreeMap<String, Vec<u8>>) -> Vec<String> {
    use serde_json::Value as Json;
    let mut own = Vec::new();
    files.retain(|name, bytes| {
        let Some((ns, path)) = name
            .strip_prefix("data/")
            .and_then(|r| r.split_once("/worldgen/configured_carver/"))
            .and_then(|(ns, p)| Some((ns, p.strip_suffix(".json")?)))
        else {
            return true;
        };
        let vanilla_type = serde_json::from_slice::<Json>(bytes)
            .ok()
            .and_then(|v| v["type"].as_str().map(str::to_owned))
            .is_none_or(|t| !t.contains(':') || t.starts_with("minecraft:"));
        if !vanilla_type {
            own.push(format!("{ns}:{path}"));
        }
        vanilla_type
    });
    if own.is_empty() {
        return own;
    }
    for (name, bytes) in files.iter_mut() {
        if !name.contains("/worldgen/biome/") {
            continue;
        }
        let Ok(mut v) = serde_json::from_slice::<Json>(bytes) else {
            continue;
        };
        let mut changed = false;
        let mut strip = |list: &mut Json| {
            if let Json::Array(ids) = list {
                let before = ids.len();
                ids.retain(|id| id.as_str().is_none_or(|id| !own.iter().any(|o| o == id)));
                changed |= ids.len() != before;
            }
        };
        match &mut v["carvers"] {
            Json::Object(steps) => steps.values_mut().for_each(&mut strip),
            list => strip(list),
        }
        if changed {
            *bytes = serde_json::to_vec(&v).unwrap_or_default();
        }
    }
    own.sort();
    own
}

/// The world generation of the mods that change vanilla's (a level stem or worldgen file under
/// `minecraft`: Terralith's overworld and its noise), as a 26.3 data pack in `out`. The carry-over
/// keeps a mod's files under its own namespaces, so these changes never reached the game; as
/// Fabric adds a mod's data as a pack, Horizon's generator reads this pack under the world's
/// (`java_mods_120::worldgen_packs`). Such a mod's own worldgen comes along (the biomes its
/// overworld names), and every mod's block tags (the features' predicates name them, each entry
/// optional). What 1.20.x wrote differently comes first (`legacy120`: providers, biome
/// effects and carvers, surface rules' unknown biomes, 26.3's feature order, renamed ids), then
/// every file is upgraded as a 26.2 pack is (`upgrade::upgrade_pack`: 26.3's folder names, block
/// states, the noise router). How many files were written; none, and no pack, when no mod
/// changes vanilla's.
pub(crate) fn worldgen_pack(
    mods: &Path,
    resources: &Path,
    out: &Path,
    log: &dyn Fn(String),
) -> Result<usize, String> {
    use std::collections::BTreeMap;
    use std::io::Read;
    let _ = std::fs::remove_dir_all(out);
    let mut jars: Vec<PathBuf> = std::fs::read_dir(mods)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    jars.sort();
    let mut files: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    // The files a mod has for 26.3 itself (`native_overlays`), which go into the pack as they are.
    let mut native: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    for jar in jars {
        let Ok(file) = std::fs::File::open(&jar) else {
            continue;
        };
        let Ok(mut zip) = zip::ZipArchive::new(file) else {
            continue;
        };
        let mut names: Vec<String> = zip
            .file_names()
            .filter(|n| is_worldgen(n))
            .map(str::to_owned)
            .collect();
        let own = native_overlays(&mut zip);
        // Any mod's block tags may be named by another's features (`#c:ores`): those come
        // along from every jar, the rest only from the jars that need the pack.
        let own_names: Vec<String> = own.keys().cloned().collect();
        if !needs_pack(&names) && !needs_pack(&own_names) {
            names.retain(|n| is_block_tag(n));
        } else {
            native.extend(own);
        }
        for name in names {
            let mut bytes = Vec::new();
            let read = zip.by_name(&name).map(|mut e| e.read_to_end(&mut bytes));
            if !matches!(read, Ok(Ok(_))) {
                continue;
            }
            // The generator reads plain JSON, and one file of comments would cost every mod the whole pack.
            if name.ends_with(".json") && serde_json::from_slice::<serde_json::Value>(&bytes).is_err() {
                match horizon_port_pack::carry::lenient_json(&bytes) {
                    Some(plain) => bytes = serde_json::to_vec(&plain).unwrap_or_default(),
                    None => {
                        log(format!("older mods' content: {name} is no JSON: left out"));
                        continue;
                    }
                }
            }
            if let Ok(mut v) = serde_json::from_slice::<serde_json::Value>(&bytes)
                && (horizon_port_pack::legacy120::providers(&mut v)
                    | horizon_port_pack::carry::renamed_ids(&mut v)
                    | (name.contains("/worldgen/biome/")
                        && horizon_port_pack::legacy120::biome(&mut v)))
            {
                bytes = serde_json::to_vec(&v).unwrap_or(bytes);
            }
            // 1.20.1's `tags/blocks/` is 26.3's `tags/block/`. Each entry is optional: a block a
            // mod's tag names that the game lacks (another mod's, not installed) must not take
            // the whole tag away, nor vanilla's that include it.
            let name = horizon_port_pack::legacy120::data_path(&name).unwrap_or(name);
            if is_block_tag(&name)
                && let Ok(mut v) = serde_json::from_slice::<serde_json::Value>(&bytes)
                && let Some(values) = v.get_mut("values").and_then(|x| x.as_array_mut())
            {
                for entry in values.iter_mut() {
                    if let Some(id) = entry.as_str() {
                        *entry = serde_json::json!({"id": id, "required": false});
                    } else if let Some(o) = entry.as_object_mut() {
                        o.insert("required".into(), false.into());
                    }
                }
                bytes = serde_json::to_vec(&v).unwrap_or(bytes);
            }
            files.insert(name, bytes);
        }
    }
    if files.keys().chain(native.keys()).all(|n| is_block_tag(n)) {
        return Ok(0);
    }
    let own_densities = drop_own_densities(&mut files);
    if !own_densities.is_empty() {
        log(format!(
            "older mods' content: density functions of the mods' own types that nothing needs left out: {}",
            own_densities.join(", ")
        ));
    }
    let own_carvers = drop_own_carvers(&mut files);
    if !own_carvers.is_empty() {
        log(format!(
            "1.20.1 mods' content: carvers of the mods' own types left out of their world generation: {}",
            own_carvers.join(", ")
        ));
    }
    // The biomes that exist: vanilla's (26.3's, prepared) and the pack's.
    let biomes: std::collections::HashSet<String> = files
        .keys()
        .chain(native.keys())
        .filter_map(|n| {
            let (ns, rest) = n.strip_prefix("data/")?.split_once('/')?;
            let path = rest
                .strip_prefix("worldgen/biome/")?
                .strip_suffix(".json")?;
            Some(format!("{ns}:{path}"))
        })
        .collect();
    let vanilla = resources.join("data/minecraft/worldgen/biome");
    let exists = |id: &str| {
        biomes.contains(id)
            || id
                .strip_prefix("minecraft:")
                .is_some_and(|p| vanilla.join(format!("{p}.json")).is_file())
    };
    // One order of features for all: 26.3's vanilla biomes', and the mods' where it leaves them free.
    let vanilla_biomes: Vec<serde_json::Value> = std::fs::read_dir(&vanilla)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| serde_json::from_slice(&std::fs::read(e.path()).ok()?).ok())
        .collect();
    let theirs: Vec<serde_json::Value> = (files.iter())
        .filter(|(name, _)| name.contains("/worldgen/biome/"))
        .filter_map(|(_, bytes)| serde_json::from_slice(bytes).ok())
        .collect();
    let order = horizon_port_pack::legacy120::feature_order_with(&vanilla_biomes, &theirs);
    for (name, bytes) in files.iter_mut() {
        let Ok(mut v) = serde_json::from_slice::<serde_json::Value>(bytes) else {
            continue;
        };
        let biome = name.contains("/worldgen/biome/")
            && horizon_port_pack::legacy120::order_features(&mut v, &order);
        if horizon_port_pack::legacy120::biome_conditions(&mut v, &exists) | biome {
            *bytes = serde_json::to_vec(&v).unwrap_or_default();
        }
    }
    let meta = serde_json::json!({"pack": {
        "pack_format": horizon_port_pack::upgrade::PACK_FORMAT,
        "description": "The 1.20.1 mods' world generation",
    }});
    files.insert("pack.mcmeta".into(), meta.to_string().into_bytes());
    let (mut upgraded, report) = horizon_port_pack::upgrade::upgrade_pack(&files);
    if !report.lossy.is_empty() || !report.unknown.is_empty() {
        log(format!(
            "1.20.1 mods' content: their world generation upgraded with losses {:?}, unknown {:?}",
            report.lossy, report.unknown
        ));
    }
    // A mod's own 26.3 files over what was upgraded from its 1.20.1 ones.
    upgraded.extend(native);
    let mut written = 0;
    for (path, bytes) in upgraded {
        if path.split('/').any(|p| p == ".." || p.is_empty()) || path.contains(['\\', ':']) {
            continue;
        }
        let to = out.join(&path);
        if let Some(dir) = to.parent() {
            std::fs::create_dir_all(dir).map_err(|e| format!("{}: {e}", dir.display()))?;
        }
        std::fs::write(&to, bytes).map_err(|e| format!("{}: {e}", to.display()))?;
        written += usize::from(path != "pack.mcmeta");
    }
    Ok(written)
}

/// The namespace a file of `ns` goes under in the carried mod `carry`: the mod's own where it has none of `ns` (vanilla's
/// ore added to a mod's biome), as the game refuses a mod with a file of another's.
fn own_namespace(carry: &Path, ns: &str) -> String {
    if ns != "minecraft" && (carry.join("data").join(ns).is_dir() || carry.join("assets").join(ns).is_dir()) {
        return ns.to_owned();
    }
    std::fs::read_to_string(carry.join("horizon-mod.toml"))
        .ok()
        .and_then(|t| toml::from_str::<toml::Table>(&t).ok())
        .and_then(|t| t.get("id").and_then(|i| i.as_str()).map(str::to_owned))
        .unwrap_or_else(|| ns.to_owned())
}

/// The mods' Fabric biome changes (platform120's `Worldgen120.biomeChanges`: what each biome's
/// feature lists gained and lost, step by step, once Fabric API's biome modifications ran) as
/// NeoForge biome modifiers in the carried mods, which Horizon's content build reads into the
/// biomes' feature lists (`mod_content_biomes.rs`). Biomes given the same features in a step
/// share one modifier, in the order the mods added them. A feature a mod registers in code, so
/// that no carried mod has its file, is written from the runtime's own encoding of it. How many
/// modifiers were written.
pub(crate) fn biome_modifiers(changes: &str, carried: &[PathBuf]) -> usize {
    use std::collections::BTreeMap;
    let Ok(changes) = serde_json::from_str::<serde_json::Value>(changes) else {
        return 0;
    };
    let owner = |ns: &str| {
        carried
            .iter()
            .find(|c| c.join("data").join(ns).is_dir() || c.join("assets").join(ns).is_dir())
            .or_else(|| carried.first())
    };
    let has_file = |kind: &str, id: &str| {
        id.split_once(':').is_some_and(|(ns, path)| {
            carried.iter().any(|c| {
                c.join("data")
                    .join(ns)
                    .join("worldgen")
                    .join(kind)
                    .join(format!("{path}.json"))
                    .is_file()
            })
        })
    };
    // Features only the runtime has as data.
    for (kind, key) in [
        ("placed_feature", "placed"),
        ("configured_feature", "configured"),
    ] {
        for (id, json) in changes[key].as_object().into_iter().flatten() {
            let Some((ns, path)) = id.split_once(':') else {
                continue;
            };
            if ns == "minecraft" || has_file(kind, id) {
                continue;
            }
            let Some(carry) = owner(ns) else { continue };
            let file = carry
                .join("data")
                .join(ns)
                .join("worldgen")
                .join(kind)
                .join(format!("{path}.json"));
            if let Some(dir) = file.parent()
                && std::fs::create_dir_all(dir).is_ok()
            {
                let _ = std::fs::write(&file, json.to_string());
            }
        }
    }
    // (kind, step, features) -> biomes.
    let mut groups: BTreeMap<(&str, String, Vec<String>), Vec<String>> = BTreeMap::new();
    for (kind, key) in [("add_features", "added"), ("remove_features", "removed")] {
        for (biome, steps) in changes[key].as_object().into_iter().flatten() {
            for (step, features) in steps.as_object().into_iter().flatten() {
                let features: Vec<String> = features
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(|f| f.as_str().map(str::to_owned))
                    .collect();
                if !features.is_empty() {
                    groups
                        .entry((kind, step.clone(), features))
                        .or_default()
                        .push(biome.clone());
                }
            }
        }
    }
    let mut written = 0;
    // Mobs the mods add to biomes' spawns, as NeoForge's add_spawns; each spawner says its
    // category (`horizon:category`): Horizon has no row for a mod's own type.
    let mut spawn_groups: BTreeMap<String, (Vec<serde_json::Value>, Vec<String>)> = BTreeMap::new();
    for (biome, spawners) in changes["spawns"].as_object().into_iter().flatten() {
        let Some(list) = spawners.as_array().filter(|l| !l.is_empty()) else {
            continue;
        };
        let key = serde_json::to_string(list).unwrap_or_default();
        spawn_groups
            .entry(key)
            .or_insert_with(|| (list.clone(), Vec::new()))
            .1
            .push(biome.clone());
    }
    for (spawners, biomes) in spawn_groups.into_values() {
        let Some((ns, _)) = spawners[0]["type"].as_str().and_then(|t| t.split_once(':')) else {
            continue;
        };
        let Some(carry) = owner(ns) else { continue };
        let spawners: Vec<serde_json::Value> = spawners
            .iter()
            .map(|s| {
                serde_json::json!({"type": s["type"], "weight": s["weight"],
                    "minCount": s["minCount"], "maxCount": s["maxCount"],
                    "horizon:category": s["category"]})
            })
            .collect();
        let modifier = serde_json::json!({"type": "neoforge:add_spawns", "biomes": biomes,
            "spawners": spawners});
        let dir = carry.join("data").join(own_namespace(carry, ns)).join("neoforge/biome_modifier");
        if std::fs::create_dir_all(&dir).is_ok()
            && std::fs::write(
                dir.join(format!("horizon_120_{written:03}.json")),
                serde_json::to_string_pretty(&modifier).unwrap_or_default(),
            )
            .is_ok()
        {
            written += 1;
        }
    }
    for ((kind, step, features), biomes) in groups {
        let Some((ns, _)) = features[0].split_once(':') else {
            continue;
        };
        let Some(carry) = owner(ns) else { continue };
        let modifier = if kind == "add_features" {
            serde_json::json!({"type": "neoforge:add_features", "biomes": biomes,
                "features": features, "step": step})
        } else {
            serde_json::json!({"type": "neoforge:remove_features", "biomes": biomes,
                "features": features, "steps": [step]})
        };
        let dir = carry.join("data").join(own_namespace(carry, ns)).join("neoforge/biome_modifier");
        if std::fs::create_dir_all(&dir).is_ok()
            && std::fs::write(
                dir.join(format!("horizon_120_{written:03}.json")),
                serde_json::to_string_pretty(&modifier).unwrap_or_default(),
            )
            .is_ok()
        {
            written += 1;
        }
    }
    written
}

#[cfg(test)]
mod tests {
    /// A picture 26.3 moved is found under a name of the mod's own; one it still has isn't taken.
    #[test]
    fn a_picture_26_3_moved_is_kept_beside_the_mods_own() {
        use std::io::Write;
        let dir = std::env::temp_dir().join(format!("horizon-old-pictures-{}", std::process::id()));
        let (jar, now, carry) = (dir.join("old.jar"), dir.join("now"), dir.join("carry"));
        let textures = "assets/minecraft/textures/entity";
        std::fs::create_dir_all(now.join(textures).join("minecart")).unwrap();
        std::fs::create_dir_all(carry.join("assets/create/textures")).unwrap();
        std::fs::write(now.join(textures).join("bat.png"), b"bat").unwrap();
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&jar).unwrap());
        for name in ["bat", "minecart", "signs/oak"] {
            zip.start_file(format!("{textures}/{name}.png"), zip::write::SimpleFileOptions::default())
                .unwrap();
            zip.write_all(name.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
        let folders = [carry.clone()];
        assert_eq!(super::old_entity_pictures(&jar, &now, &folders), 2);
        let mut names = super::old_picture_names(&folders);
        names.sort();
        assert_eq!(
            names,
            [
                ("entity/minecart".to_owned(), "create:entity/horizon_old/minecart".to_owned()),
                ("entity/signs/oak".to_owned(), "create:entity/horizon_old/signs/oak".to_owned()),
            ]
        );
        let kept = carry.join("assets/create/textures/entity/horizon_old/signs/oak.png");
        assert_eq!(std::fs::read(kept).unwrap(), b"signs/oak");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_model_naming_what_26_3_renamed_names_the_kept_one() {
        use std::io::Write;
        let dir = std::env::temp_dir().join(format!("horizon-old-blocks-{}", std::process::id()));
        let (jar, now, carry) = (dir.join("old.jar"), dir.join("now"), dir.join("carry"));
        let mine = carry.join("assets/betterend");
        std::fs::create_dir_all(now.join("assets/minecraft/models/block")).unwrap();
        std::fs::write(now.join("assets/minecraft/models/block/cube.json"), "{}").unwrap();
        std::fs::create_dir_all(mine.join("models/block")).unwrap();
        std::fs::create_dir_all(mine.join("textures")).unwrap();
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&jar).unwrap());
        for (name, bytes) in [
            ("textures/block/purpur_pillar.png", "pillar"),
            ("models/block/cube.json", "{}"),
            ("models/block/beehive.json", r#"{"parent":"block/cube","textures":{"all":"block/purpur_pillar"}}"#),
        ] {
            zip.start_file(format!("assets/minecraft/{name}"), zip::write::SimpleFileOptions::default())
                .unwrap();
            zip.write_all(bytes.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
        let model = mine.join("models/block/pedestal.json");
        std::fs::write(&model, r#"{"parent":"minecraft:block/beehive","textures":{"pillar":"minecraft:block/purpur_pillar","top":"minecraft:block/stone"}}"#).unwrap();
        assert_eq!(super::old_block_files(&jar, &now, &[carry]), (2, 1));
        let read = |p: &std::path::Path| -> serde_json::Value {
            serde_json::from_slice(&std::fs::read(p).unwrap()).unwrap()
        };
        assert_eq!(
            read(&model),
            serde_json::json!({"parent": "betterend:block/horizon_old/beehive", "textures": {
                "pillar": "betterend:block/horizon_old/purpur_pillar", "top": "minecraft:block/stone"}})
        );
        assert_eq!(
            read(&mine.join("models/block/horizon_old/beehive.json")),
            serde_json::json!({"parent": "block/cube", "textures": {"all": "betterend:block/horizon_old/purpur_pillar"}})
        );
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// Farmer's Delight's straw-from-grass pool, as the runtime writes it.
    #[test]
    fn the_pools_mods_add_are_in_26_3s_form() {
        let json = r#"{"minecraft:blocks/grass": [{"rolls": 1.0, "bonus_rolls": 0.0,
            "entries": [{"type": "minecraft:item", "name": "farmersdelight:straw",
                "conditions": [{"condition": "minecraft:match_tool", "predicate":
                    {"items": ["farmersdelight:flint_knife"]}}]}]}],
            "minecraft:chests/simple_dungeon": [{"rolls": 1.0, "entries": [{"type":
                "minecraft:loot_table", "name": "farmersdelight:inject/chests/simple_dungeon"}]}],
            "minecraft:chests/empty": []}"#;
        let added = loot_added(json);
        assert_eq!(added.len(), 2, "a table with no pool added is left out");
        // Farmer's Delight's own table, by its 1.20.1 name: 1.20.5's `value`.
        assert_eq!(
            added["minecraft:chests/simple_dungeon"][0]["entries"][0],
            serde_json::json!({"type": "minecraft:loot_table",
                "value": "farmersdelight:inject/chests/simple_dungeon"})
        );
        let pool = &added["minecraft:blocks/grass"][0];
        assert_eq!(pool["entries"][0]["name"], "farmersdelight:straw");
        assert_eq!(
            pool["entries"][0]["condition"],
            serde_json::json!({"type": "minecraft:match_tool",
                "predicate": {"items": "farmersdelight:flint_knife"}}),
            "1.20.1's item list is a holder set, its condition list 26.3's one condition"
        );
    }

    #[test]
    fn a_tinted_items_definition_takes_its_colours_and_one_is_made_for_an_item_without() {
        let carry = std::env::temp_dir().join(format!("horizon-item-tints-{}", std::process::id()));
        let items = carry.join("assets/simplefarming/items");
        std::fs::create_dir_all(&items).unwrap();
        std::fs::write(
            items.join("apple_leaves.json"),
            r#"{"model":{"type":"minecraft:model","model":"simplefarming:block/apple_leaves"}}"#,
        )
        .unwrap();
        let tints = r#"{"simplefarming:apple_leaves":[-12012264],"simplefarming:plum_leaves":[-12012264,-1]}"#;
        assert_eq!(item_tints(tints, std::slice::from_ref(&carry)), 2);
        let read = |name: &str| -> serde_json::Value {
            serde_json::from_slice(&std::fs::read(items.join(name)).unwrap()).unwrap()
        };
        let apple = read("apple_leaves.json");
        assert_eq!(apple["model"]["model"], "simplefarming:block/apple_leaves");
        assert_eq!(apple["model"]["tints"][0]["value"], -12012264);
        let plum = read("plum_leaves.json");
        assert_eq!(plum["model"]["model"], "simplefarming:item/plum_leaves");
        assert_eq!(plum["model"]["tints"][1]["value"], -1);
        let _ = std::fs::remove_dir_all(&carry);
    }

    #[test]
    fn a_spawn_egg_of_vanillas_template_gets_its_two_tinted_layers() {
        let dir = std::env::temp_dir().join(format!("hz-eggs120-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let carry = dir.join("mods/sup/carry");
        let models = carry.join("assets/sup/models/item");
        std::fs::create_dir_all(&models).unwrap();
        std::fs::write(
            models.join("merchant_spawn_egg.json"),
            r#"{"parent": "item/template_spawn_egg"}"#,
        )
        .unwrap();
        // One with a texture of its own keeps its model.
        std::fs::write(
            models.join("own_spawn_egg.json"),
            r#"{"parent": "item/generated"}"#,
        )
        .unwrap();
        let textures = dir.join("textures");
        std::fs::create_dir_all(&textures).unwrap();
        std::fs::write(textures.join("spawn_egg.png"), b"egg").unwrap();
        std::fs::write(textures.join("spawn_egg_overlay.png"), b"spots").unwrap();
        let eggs =
            r#"{"sup:merchant_spawn_egg": [1981306, 16766720], "sup:own_spawn_egg": [0, 0]}"#;
        assert_eq!(spawn_eggs(eggs, &textures, std::slice::from_ref(&carry)), 1);
        let read = |p: &str| -> serde_json::Value {
            serde_json::from_slice(&std::fs::read(carry.join(p)).unwrap()).unwrap()
        };
        let definition = read("assets/sup/items/merchant_spawn_egg.json");
        assert_eq!(
            definition["model"]["tints"][0]["value"],
            serde_json::json!(0xFF1E_3B7A_u32 as i32)
        );
        assert_eq!(
            definition["model"]["tints"][1]["value"],
            serde_json::json!(0xFFFF_D700_u32 as i32)
        );
        assert_eq!(
            read("assets/sup/models/item/merchant_spawn_egg.json")["textures"]["layer1"],
            "sup:item/horizon_spawn_egg_overlay"
        );
        assert!(
            carry
                .join("assets/sup/textures/item/horizon_spawn_egg.png")
                .is_file()
        );
        assert_eq!(
            read("assets/sup/models/item/own_spawn_egg.json")["parent"],
            "item/generated"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_carver_of_a_mods_own_type_is_left_out_with_its_mentions() {
        let mut files: std::collections::BTreeMap<String, Vec<u8>> = [
            (
                "data/dd/worldgen/configured_carver/noodles.json",
                r#"{"type": "dd:noodles"}"#,
            ),
            (
                "data/dd/worldgen/configured_carver/cave.json",
                r#"{"type": "minecraft:cave"}"#,
            ),
            (
                "data/dd/worldgen/biome/deeplands.json",
                r#"{"carvers": {"air": ["dd:noodles", "dd:cave"]}}"#,
            ),
        ]
        .into_iter()
        .map(|(n, b)| (n.to_owned(), b.as_bytes().to_vec()))
        .collect();
        assert_eq!(drop_own_carvers(&mut files), ["dd:noodles"]);
        assert!(!files.contains_key("data/dd/worldgen/configured_carver/noodles.json"));
        let biome: serde_json::Value =
            serde_json::from_slice(&files["data/dd/worldgen/biome/deeplands.json"]).unwrap();
        assert_eq!(biome["carvers"], serde_json::json!({"air": ["dd:cave"]}));
    }

    #[test]
    fn a_density_function_of_a_mods_own_type_goes_only_where_nothing_needs_it() {
        let own = r#"{"type":"minecraft:mul","left":2,"right":{"type":"lib:fast_noise","y_scale":0}}"#;
        let mut files: std::collections::BTreeMap<String, Vec<u8>> = [
            ("data/lib/worldgen/density_function/region.json", own),
            ("data/lib/worldgen/density_function/on_region.json", r#"{"type":"minecraft:abs","argument":"lib:region"}"#),
            ("data/land/worldgen/density_function/hills.json", r#"{"type":"minecraft:abs","argument":"land:own"}"#),
            ("data/land/worldgen/density_function/own.json", own),
            ("data/land/worldgen/noise_settings/land.json", r#"{"noise_router":{"depth":"land:hills"}}"#),
        ]
        .map(|(name, text)| (name.to_owned(), text.as_bytes().to_vec()))
        .into();
        assert_eq!(drop_own_densities(&mut files), ["lib:on_region", "lib:region"]);
        assert_eq!(files.len(), 3);
    }

    #[test]
    fn a_mod_changing_vanillas_worldgen_or_adding_a_dimension_gets_the_pack() {
        let names = |n: &[&str]| n.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        assert!(needs_pack(&names(&[
            "data/minecraft/dimension/overworld.json"
        ])));
        assert!(needs_pack(&names(&[
            "data/deeperdarker/dimension/otherside.json"
        ])));
        // Its own features and vanilla's tags alone are the carry-over's.
        assert!(!needs_pack(&names(&[
            "data/farmersdelight/worldgen/configured_feature/wild_rice.json",
            "data/minecraft/tags/worldgen/biome/is_forest.json",
        ])));
    }

    #[test]
    fn the_mods_biome_changes_become_biome_modifiers() {
        let dir = std::env::temp_dir().join(format!("content120-biomes-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let fd = dir.join("fd/carry");
        let placed = fd.join("data/fd/worldgen/placed_feature");
        std::fs::create_dir_all(&placed).unwrap();
        std::fs::write(placed.join("wild_carrots.json"), "{}").unwrap();
        let changes = serde_json::json!({
            "added": {
                "minecraft:plains": {"vegetal_decoration": ["fd:wild_carrots"],
                                     "underground_ores": ["fd:ore_salt"]},
                "minecraft:forest": {"vegetal_decoration": ["fd:wild_carrots"]},
            },
            "removed": {"minecraft:desert": {"surface_structures": ["minecraft:desert_well"]}},
            "placed": {"fd:wild_carrots": {"feature": "x"}, "fd:ore_salt": {"feature": "fd:salt"}},
            "configured": {"fd:salt": {"type": "minecraft:ore"}},
        });
        let carried = vec![fd.clone()];
        assert_eq!(super::biome_modifiers(&changes.to_string(), &carried), 3);
        let read = |p: &str| -> serde_json::Value {
            serde_json::from_slice(&std::fs::read(fd.join(p)).unwrap()).unwrap()
        };
        // The carried file stays; the ore only the runtime had is written from its encoding.
        assert_eq!(
            std::fs::read(placed.join("wild_carrots.json")).unwrap(),
            b"{}"
        );
        assert_eq!(
            read("data/fd/worldgen/placed_feature/ore_salt.json")["feature"],
            "fd:salt"
        );
        assert_eq!(
            read("data/fd/worldgen/configured_feature/salt.json")["type"],
            "minecraft:ore"
        );
        // Each in the namespace of its first feature (a vanilla one's under minecraft).
        let modifiers: Vec<serde_json::Value> = (0..3)
            .map(|i| {
                let name = format!("neoforge/biome_modifier/horizon_120_{i:03}.json");
                let at = if fd.join("data/fd").join(&name).is_file() {
                    "data/fd"
                } else {
                    "data/minecraft"
                };
                read(&format!("{at}/{name}"))
            })
            .collect();
        assert!(
            modifiers.contains(&serde_json::json!({"type": "neoforge:add_features",
            "biomes": ["minecraft:forest", "minecraft:plains"],
            "features": ["fd:wild_carrots"], "step": "vegetal_decoration"}))
        );
        assert!(
            modifiers.contains(&serde_json::json!({"type": "neoforge:add_features",
            "biomes": ["minecraft:plains"], "features": ["fd:ore_salt"],
            "step": "underground_ores"}))
        );
        // A vanilla feature taken away goes in the carried mod there is.
        assert!(
            modifiers.contains(&serde_json::json!({"type": "neoforge:remove_features",
            "biomes": ["minecraft:desert"], "features": ["minecraft:desert_well"],
            "steps": ["surface_structures"]}))
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_mods_villager_trades_join_their_levels_pool() {
        let dir = std::env::temp_dir().join(format!("content120-trades-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let carry = dir.join("mods/fd/carry");
        std::fs::create_dir_all(carry.join("assets/farmersdelight")).unwrap();
        let offer = |wants: &str, gives: &str| {
            serde_json::json!({"wants": {"id": wants, "count": 15}, "gives": {"id": gives},
                "max_uses": 16, "xp": 2, "reputation_discount": 0.05})
        };
        let facts = serde_json::json!({"trades": [
            {"set": "farmer/level_1", "offer": offer("farmersdelight:onion", "minecraft:emerald")},
            {"set": "farmer/level_1", "offer": offer("farmersdelight:tomato", "minecraft:emerald")},
            {"set": "wandering_trader/common", "offer": offer("minecraft:emerald", "farmersdelight:rice")},
            // Only vanilla items: no mod of these to carry it.
            {"set": "farmer/level_2", "offer": offer("minecraft:wheat", "minecraft:emerald")},
        ]});
        assert_eq!(trades(&facts, std::slice::from_ref(&carry)), 3);
        let read = |p: &str| -> serde_json::Value {
            serde_json::from_slice(&std::fs::read(carry.join(p)).unwrap()).unwrap()
        };
        assert_eq!(
            read("data/minecraft/tags/villager_trade/farmer/level_1.json"),
            serde_json::json!({"replace": false, "values": [
                "farmersdelight:farmer/level_1/1", "farmersdelight:farmer/level_1/2"]}),
            "added to vanilla's pool, not over it"
        );
        assert_eq!(
            read("data/farmersdelight/villager_trade/farmer/level_1/2.json")["wants"]["id"],
            "farmersdelight:tomato"
        );
        assert_eq!(
            read("data/minecraft/tags/villager_trade/wandering_trader/common.json")["values"][0],
            "farmersdelight:wandering_trader/common/1"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_mods_food_gives_its_own_effects_and_leaves_its_bowl() {
        let dir = std::env::temp_dir().join(format!("content120-foods-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let carry = dir.join("mods/fd/carry");
        let items = carry.join("data/farmersdelight/horizon/item");
        std::fs::create_dir_all(&items).unwrap();
        // As the carry-over declares it: food on bread, its effects left out.
        std::fs::write(
            items.join("beef_stew.json"),
            r#"{"components": {"minecraft:food": {"nutrition": 12, "saturation": 19.2}},
                "max_stack_size": 16, "template": "minecraft:bread"}"#,
        )
        .unwrap();
        let facts = serde_json::json!({
            "mob_effects": [
                {"id": "farmersdelight:comfort", "category": "beneficial", "color": 0x00CD_9A4F},
            ],
            "items": {"farmersdelight:beef_stew": {"consume": {
                "seconds": 1.6, "animation": "eat", "remainder": "minecraft:bowl",
                "effects": [
                    {"id": "farmersdelight:comfort", "duration": 6000, "amplifier": 0, "probability": 1.0},
                    {"id": "minecraft:regeneration", "duration": 100, "amplifier": 1, "probability": 0.3},
                ],
            }}},
        });
        let carried = std::slice::from_ref(&carry);
        assert_eq!(mob_effects(&facts, carried), 1);
        let effect: serde_json::Value = serde_json::from_slice(
            &std::fs::read(carry.join("data/farmersdelight/horizon/mob_effect/comfort.json"))
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            effect,
            serde_json::json!({"category": "beneficial", "color": 0x00CD_9A4F})
        );
        assert_eq!(foods(&facts, carried), 1);
        let stew: serde_json::Value =
            serde_json::from_slice(&std::fs::read(items.join("beef_stew.json")).unwrap()).unwrap();
        let components = &stew["components"];
        assert_eq!(
            components["minecraft:food"]["nutrition"], 12,
            "its food stays"
        );
        assert_eq!(
            components["minecraft:use_remainder"]["id"],
            "minecraft:bowl"
        );
        let effects = components["minecraft:consumable"]["on_consume_effects"]
            .as_array()
            .unwrap();
        // One apply_effects per effect, each with its own chance.
        assert_eq!(effects.len(), 2);
        assert_eq!(effects[0]["effects"][0]["id"], "farmersdelight:comfort");
        assert_eq!(effects[0]["effects"][0]["duration"], 6000);
        assert_eq!(effects[1]["probability"], 0.3);
        assert_eq!(components["minecraft:consumable"]["animation"], "eat");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_mods_own_creative_tab_becomes_its_content_tab_in_english() {
        let dir = std::env::temp_dir().join(format!("content120-tabs-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let carry = dir.join("mods/fd/carry");
        std::fs::create_dir_all(carry.join("assets/farmersdelight/lang")).unwrap();
        std::fs::write(
            carry.join("assets/farmersdelight/lang/en_us.json"),
            r#"{"itemGroup.farmersdelight": "Farmer's Delight"}"#,
        )
        .unwrap();
        let facts = dir.join("facts.json");
        let tab = serde_json::json!({"creative_tabs": [{
            "id": "farmersdelight:farmersdelight", "title_key": "itemGroup.farmersdelight",
            "title": "itemGroup.farmersdelight", "icon": "farmersdelight:stove",
            "items": ["farmersdelight:stove", "farmersdelight:cooking_pot"]}]});
        std::fs::write(&facts, tab.to_string()).unwrap();
        assert_eq!(creative_tabs(&facts, std::slice::from_ref(&carry)), 1);
        let written: serde_json::Value = serde_json::from_slice(
            &std::fs::read(
                carry.join("data/farmersdelight/horizon/creative_tab/farmersdelight.json"),
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(
            written["title"], "Farmer's Delight",
            "its English name, not the key"
        );
        assert_eq!(written["icon"], "farmersdelight:stove");
        assert_eq!(written["items"].as_array().unwrap().len(), 2);
        let _ = std::fs::remove_dir_all(&dir);
    }

    use super::*;

    #[test]
    fn vanilla_states_26_3_lacks_leave_the_facts() {
        let dir = std::env::temp_dir().join(format!("content120-vanilla-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        // 26.3's prepared facts: heads gained `powered`; stone as ever; no `minecraft:grass`.
        let prepared = serde_json::json!({"states": [
            ["minecraft:stone", false, false, "", {"id": "minecraft:stone"}],
            ["minecraft:piglin_head", false, false, "", {"id": "minecraft:piglin_head", "properties": {"rotation": "0", "powered": "false"}}],
            ["minecraft:oak_slab", false, false, "", {"id": "minecraft:oak_slab", "properties": {"type": "top", "waterlogged": "false"}}],
        ], "defaults": {}});
        std::fs::write(dir.join("facts.json"), prepared.to_string()).unwrap();
        let facts = dir.join("oracle-facts.json");
        let ours = serde_json::json!({"blocks": {
            "minecraft:stone": {"states": {"": {}}},
            "minecraft:piglin_head": {"states": {"rotation=0": {}}},
            "minecraft:grass": {"states": {"": {}}},
            "minecraft:oak_slab": {"states": {"waterlogged=false,type=top": {}, "waterlogged=true,type=top": {}}},
            "farmersdelight:stove": {"states": {"facing=north": {}}},
        }});
        std::fs::write(&facts, ours.to_string()).unwrap();
        vanilla_as_in_26_3(&facts, &dir).unwrap();
        let got: serde_json::Value =
            serde_json::from_str(&std::fs::read_to_string(&facts).unwrap()).unwrap();
        let blocks = got["blocks"].as_object().unwrap();
        let ids: Vec<&String> = blocks.keys().collect();
        assert_eq!(
            ids,
            [
                "farmersdelight:stove",
                "minecraft:oak_slab",
                "minecraft:stone"
            ]
        );
        let slab: Vec<&String> = blocks["minecraft:oak_slab"]["states"]
            .as_object()
            .unwrap()
            .keys()
            .collect();
        assert_eq!(slab, ["waterlogged=false,type=top"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// A jar with the given entries.
    #[test]
    fn a_platform_jar_written_again_the_same_keeps_the_stamp() {
        let dir = std::env::temp_dir().join(format!("h120-stamp-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let platform = dir.join("platform120.jar");
        std::fs::write(&platform, jar(&[("a.class", b"one")])).unwrap();
        let first = stamp(std::slice::from_ref(&platform));
        std::thread::sleep(std::time::Duration::from_millis(20));
        std::fs::write(&platform, jar(&[("a.class", b"one")])).unwrap();
        assert_eq!(stamp(std::slice::from_ref(&platform)), first);
        std::fs::write(&platform, jar(&[("a.class", b"two")])).unwrap();
        assert_ne!(stamp(std::slice::from_ref(&platform)), first);
        let _ = std::fs::remove_dir_all(&dir);
    }

    fn jar(entries: &[(&str, &[u8])]) -> Vec<u8> {
        use std::io::Write;
        let mut out = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
        let options: zip::write::FileOptions<'_, ()> =
            zip::write::FileOptions::default().compression_method(zip::CompressionMethod::Stored);
        for (name, body) in entries {
            out.start_file(*name, options).unwrap();
            out.write_all(body).unwrap();
        }
        out.finish().unwrap().into_inner()
    }

    /// LibMultiPart's shape: Wired Redstone carries a dependency container, which is not a mod
    /// with content of its own, and the four mods it holds sit at its root rather than under
    /// `META-INF/jars/`. One of them registers `libmultipart:container` in code and ships no
    /// assets at all, so it has to be written out for the porter to inventory it.
    #[test]
    fn a_dependency_container_does_not_hide_the_mods_inside_it() {
        let base = jar(&[(
            "fabric.mod.json",
            br#"{"schemaVersion":1,"id":"libmultipart","version":"0.11.0"}"#,
        )]);
        let container = jar(&[
            (
                "fabric.mod.json",
                br#"{"schemaVersion":1,"id":"libmultipart_deps_container","version":"0.11.0",
                     "jars":[{"file":"libmultipart-base-0.11.0.jar"}]}"#,
            ),
            ("libmultipart-base-0.11.0.jar", &base),
            ("assets/libmultipart/icon.png", b"not a png"),
        ]);
        let top = jar(&[
            (
                "fabric.mod.json",
                br#"{"schemaVersion":1,"id":"wiredredstone","version":"0.7.8"}"#,
            ),
            ("META-INF/jars/libmultipart-all-0.11.0.jar", &container),
        ]);

        let dir = std::env::temp_dir().join(format!("content120-nested-{}", std::process::id()));
        let mods = dir.join("mods");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&mods).unwrap();
        nested_jars(&top, &mods, 4);
        let mut found: Vec<String> = std::fs::read_dir(&mods)
            .unwrap()
            .flatten()
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .collect();
        found.sort();
        assert_eq!(
            found,
            [
                "libmultipart-all-0.11.0.jar",
                "libmultipart-base-0.11.0.jar"
            ]
        );
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// NeoForge's jar-in-jar: Create's Flywheel and Ponder sit under `META-INF/jarjar/` and name
    /// themselves in `neoforge.mods.toml`, so they are written out as mods of their own.
    #[test]
    fn neoforge_jar_in_jar_mods_are_written_out() {
        let ponder = jar(&[("META-INF/neoforge.mods.toml", b"[[mods]]\nmodId=\"ponder\"\n")]);
        let library = jar(&[("a.class", b"x")]);
        let top = jar(&[
            ("META-INF/neoforge.mods.toml", b"[[mods]]\nmodId=\"create\"\n"),
            ("META-INF/jarjar/ponder-1.0.jar", &ponder),
            ("META-INF/jarjar/lib-1.0.jar", &library),
        ]);
        let dir = std::env::temp_dir().join(format!("content120-jarjar-{}", std::process::id()));
        let mods = dir.join("mods");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&mods).unwrap();
        nested_jars(&top, &mods, 4);
        let found: Vec<String> = std::fs::read_dir(&mods)
            .unwrap()
            .flatten()
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .collect();
        assert_eq!(found, ["ponder-1.0.jar"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// Every nested jar is inventoried, so the ones that carry nothing (Kotlin's standard
    /// library) must not reach the game as content mods of their own.
    #[test]
    fn a_carried_folder_with_nothing_in_it_is_not_a_content_mod() {
        let dir = std::env::temp_dir().join(format!("content120-carried-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mods = dir.join("mods");
        for (key, files) in [
            (
                "libmultipart",
                &["data/libmultipart/horizon/block/container.json"][..],
            ),
            ("kotlin-stdlib", &[][..]),
        ] {
            let carry = mods.join(key).join("carry");
            std::fs::create_dir_all(&carry).unwrap();
            std::fs::write(carry.join("horizon-mod.toml"), "id = \"x\"\n").unwrap();
            for f in files {
                let at = carry.join(f);
                std::fs::create_dir_all(at.parent().unwrap()).unwrap();
                std::fs::write(at, "{}").unwrap();
            }
        }
        let got: Vec<String> = carried(&dir)
            .iter()
            .map(|p| {
                p.parent()
                    .unwrap()
                    .file_name()
                    .unwrap()
                    .to_string_lossy()
                    .into_owned()
            })
            .collect();
        assert_eq!(got, ["libmultipart"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_blocks_item_keeps_its_stack_and_wood_burns_by_its_tag() {
        let dir = std::env::temp_dir().join(format!("horizon-numbers-{}", std::process::id()));
        let write = |path: &str, text: &str| {
            let file = dir.join("data").join(path);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, text).unwrap();
        };
        write("m/horizon/block/pot.json", r#"{"template": "minecraft:stone"}"#);
        write("m/horizon/block/elm_planks.json", r#"{"template": "minecraft:stone"}"#);
        write("m/horizon/block/cursed_planks.json", r#"{"template": "minecraft:stone"}"#);
        write("m/horizon/item/peat.json", r#"{"template": "minecraft:flint", "components": {}}"#);
        write("minecraft/tags/item/planks.json", r##"{"values": ["#m:planks"]}"##);
        write("m/tags/item/planks.json", r#"{"values": ["m:elm_planks", {"id": "m:cursed_planks", "required": false}]}"#);
        write("minecraft/tags/item/non_flammable_wood.json", r#"{"values": ["m:cursed_planks"]}"#);
        let facts = serde_json::json!({"items": {
            "m:pot": {"components": {"minecraft:max_stack_size": 1, "minecraft:rarity": "common"}},
            "m:elm_planks": {"components": {"minecraft:max_stack_size": 64}},
            "m:cursed_planks": {"components": {}},
            "m:peat": {"components": {"minecraft:cooking_fuel": {"burn_time": 800, "speed_multiplier": 1.0}}},
        }});
        assert_eq!(numbers(&facts, std::slice::from_ref(&dir)), 3);
        let read = |path: &str| -> serde_json::Value { serde_json::from_str(&std::fs::read_to_string(dir.join("data/m/horizon").join(path)).unwrap()).unwrap() };
        assert_eq!(read("block/pot.json")["components"], serde_json::json!({"minecraft:max_stack_size": 1}));
        assert_eq!(read("block/elm_planks.json")["components"]["minecraft:cooking_fuel"]["burn_time"], 300);
        assert_eq!(read("item/peat.json")["components"]["minecraft:cooking_fuel"]["burn_time"], 800);
        assert!(read("block/cursed_planks.json")["components"].is_null());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
