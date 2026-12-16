//! The 1.7.10 mods' blocks and items as Horizon content mods (`docs/java-bridge-1710.md`,
//! phase 2). The running Forge 1.7.10 (platform1710's `Content1710`) says what each block looks
//! like per metadata value and what each item is; the jars give the textures and the names. One
//! content mod folder is made per registry namespace, in the shape `cargo horizon-mod` writes:
//! `horizon-mod.toml`, `assets/` and `data/`.
//!
//! First slice: full cubes (one block per distinct look of a block's metadata values, `name` for
//! the first and `name_<meta>` for the others) with their six faces, and flat items (`name`,
//! `name_<meta>`). What is not a full cube (stairs, plants, machines drawn by code) is counted and
//! left out until phase 4 gives it a shape. Vanilla textures the icons name keep their 1.7.10
//! names: 26.3 renamed many, which a later table maps.

use serde_json::{Value, json};
use std::collections::{BTreeMap, BTreeSet};
use std::io::Read;
use std::path::{Path, PathBuf};

/// What a build made.
#[derive(Debug, Default)]
pub struct Built {
    /// The content mod folders, one per namespace.
    pub mods: Vec<PathBuf>,
    pub blocks: usize,
    pub items: usize,
    /// Blocks left out for their shape, and textures a jar did not have.
    pub shaped: usize,
    /// Crafting and smelting recipes written.
    pub recipes: usize,
    pub missing_textures: usize,
    /// New block id to the 1.7.10 registry name and metadata it stands for.
    pub forward: BTreeMap<String, (String, i64)>,
    /// `"registry name|metadata"` (any of the 16) to the new block id that looks the same.
    pub reverse: BTreeMap<String, String>,
    /// `registry name|metadata` of an item to Horizon's item id.
    pub item_ids: BTreeMap<String, String>,
    /// The runtime's biome id to the biome of the content that has its colours (`lotr:b40`).
    pub biomes: BTreeMap<i32, String>,
    /// The blocks the biome colours: block id to the tint of each tint index (`grass`, `foliage`, `#rrggbb`).
    pub tints: BTreeMap<String, Vec<String>>,
    /// The mods' living entities: Horizon's entity type to the name the runtime spawns it by (`lotr:hobbit`, `lotr.Hobbit`).
    pub entities: BTreeMap<String, String>,
    /// Horizon item ids that carry durability damage in 1.7.10 metadata (`max_damage > 0`).
    pub damageable: BTreeSet<String>,
}

/// What a running game needs of a build to map blocks between Horizon's names and 1.7.10's.
#[derive(Debug, Default, Clone)]
pub struct Mapping {
    pub forward: BTreeMap<String, (String, i64)>,
    pub reverse: BTreeMap<String, String>,
    /// `registry name|metadata` of an item to Horizon's item id.
    pub items: BTreeMap<String, String>,
    /// The dimensions the mods register: the runtime's id and name.
    pub dimensions: Vec<(i32, String)>,
    /// The runtime's biome id to the content's biome.
    pub biomes: BTreeMap<i32, String>,
    /// The blocks the biome colours (`grass`, `foliage` or `#rrggbb` for their tint index 0).
    pub tints: BTreeMap<String, Vec<String>>,
    /// Horizon's entity type of a mod's living entity to the name the runtime spawns it by.
    pub entities: BTreeMap<String, String>,
    /// Horizon item ids whose 1.7.10 metadata is durability damage rather than a subtype.
    pub damageable: BTreeSet<String>,
}

impl Mapping {
    /// Read from the cache folder a build was made in.
    pub fn read(cache: &Path) -> Option<Mapping> {
        let v: Value = serde_json::from_str(&std::fs::read_to_string(cache.join("mapping.json")).ok()?).ok()?;
        let forward = v["forward"]
            .as_object()?
            .iter()
            .filter_map(|(k, e)| Some((k.clone(), (e[0].as_str()?.to_string(), e[1].as_i64()?))))
            .collect();
        let reverse = v["reverse"]
            .as_object()?
            .iter()
            .filter_map(|(k, e)| Some((k.clone(), e.as_str()?.to_string())))
            .collect();
        let items = v["items"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e.as_str()?.to_string()))).collect())
            .unwrap_or_default();
        let dimensions = v["dimensions"]
            .as_array()
            .map(|a| a.iter().filter_map(|e| Some((e[0].as_i64()? as i32, e[1].as_str()?.to_string()))).collect())
            .unwrap_or_default();
        let biomes = v["biomes"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.parse().ok()?, e.as_str()?.to_string()))).collect())
            .unwrap_or_default();
        let tints = v["tints"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e.as_array()?.iter().filter_map(|t| t.as_str().map(str::to_string)).collect()))).collect())
            .unwrap_or_default();
        let entities = v["entities"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e.as_str()?.to_string()))).collect())
            .unwrap_or_default();
        let damageable = v["damageable"]
            .as_array()
            .map(|a| a.iter().filter_map(|e| e.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        Some(Mapping { forward, reverse, items, dimensions, biomes, tints, entities, damageable })
    }
}

/// The version of what this module writes: bump it when the content changes.
const FORMAT: u32 = 33;

/// The stamp of a set of jars (and the platform jar): names, sizes, modification times, [`FORMAT`].
pub fn stamp(jars: &[PathBuf], platform: &Path) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    FORMAT.hash(&mut hasher);
    "1.7.10".hash(&mut hasher);
    let mut all = jars.to_vec();
    all.sort();
    all.push(platform.to_path_buf());
    for jar in &all {
        jar.file_name().hash(&mut hasher);
        if let Ok(meta) = std::fs::metadata(jar) {
            meta.len().hash(&mut hasher);
            // The platform jar is written again by every build: its size is what counts.
            if jar != platform && let Ok(t) = meta.modified() {
                t.hash(&mut hasher);
            }
        }
    }
    format!("{:016x}", hasher.finish())
}

fn folders(cache: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(cache.join("mods"))
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.join("horizon-mod.toml").is_file())
        .collect();
    out.sort();
    out
}

/// The content mod folders of `config.mods` under `cache`: read back when the jars are the ones
/// they were made from (no runtime then), else made now with a booted Forge 1.7.10, which is
/// returned, its world made, to go on running the mods.
pub fn make(
    config: &crate::forge1710::Forge1710,
    cache: &Path,
    log: &dyn Fn(String),
) -> Result<(Vec<PathBuf>, Option<crate::forge1710::Runtime1710>), String> {
    let now = stamp(&config.mods, &config.platform);
    if std::fs::read_to_string(cache.join("stamp")).is_ok_and(|s| s.trim() == now) {
        log(format!("1.7.10 mods: content from the cache ({})", cache.display()));
        return Ok((folders(cache), None));
    }
    let (mut runtime, _report) = crate::forge1710::start(config)?;
    let made = runtime.call("content").and_then(|content| {
        let _ = std::fs::remove_dir_all(cache);
        let built = build(&content, &config.mods, &cache.join("mods"))?;
        log(format!(
            "1.7.10 mods: {} block(s), {} item(s), {} recipe(s) of theirs; {} block(s) without a cube shape, {} texture(s) missing",
            built.blocks, built.items, built.recipes, built.shaped, built.missing_textures
        ));
        // The dimensions the mods register (LOTR's Middle-earth): generated from the runtime as the game opens them.
        let dimensions: Vec<Value> = runtime
            .call("dimensions")
            .unwrap_or_default()
            .split(';')
            .filter_map(|e| {
                let (id, name) = e.split_once(',')?;
                Some(json!([id.parse::<i64>().ok()?, name]))
            })
            .collect();
        // A world type for each dimension the mods register (Middle-earth): its generator as the overworld, in the create
        // screen's list (a content mod's `worldgen/world_preset`).
        if let Some(dir) = built.mods.last() {
            let mod_ns = dir.file_name().and_then(|n| n.to_str()).unwrap_or("forge1710").to_string();
            for entry in &dimensions {
                let (Some(id), Some(name)) = (entry[0].as_i64(), entry[1].as_str()) else { continue };
                if (-1..=1).contains(&id) || name == "Utumno" {
                    continue;
                }
                let path = clean("forge1710", name);
                let level = format!("forge1710:{path}");
                let preset = json!({"dimensions": {"minecraft:overworld": {
                    "type": level,
                    "generator": {"type": level, "settings": "minecraft:overworld", "biome_source": {"type": level}},
                }}});
                let at = dir.join(format!("data/{mod_ns}/worldgen/world_preset/{path}.json"));
                if let Some(parent) = at.parent() {
                    let _ = std::fs::create_dir_all(parent);
                }
                let _ = std::fs::write(&at, preset.to_string());
                // The button's label.
                let lang = dir.join(format!("assets/{mod_ns}/lang/en_us.json"));
                if let Some(mut names) = std::fs::read_to_string(&lang).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) {
                    names[format!("generator.{mod_ns}.{path}")] = json!(name);
                    let _ = std::fs::write(&lang, serde_json::to_vec_pretty(&names).unwrap_or_default());
                }
            }
        }
        let mapping = json!({"forward": built.forward, "reverse": built.reverse, "items": built.item_ids, "dimensions": dimensions, "biomes": built.biomes, "tints": built.tints, "entities": built.entities, "damageable": built.damageable});
        std::fs::write(cache.join("mapping.json"), mapping.to_string()).map_err(|e| format!("mapping: {e}"))?;
        std::fs::write(cache.join("stamp"), &now).map_err(|e| format!("stamp: {e}"))?;
        Ok(built.mods)
    });
    match made {
        // The runtime that made them goes on as the mods' world.
        Ok(folders) => runtime.call("world").map(|_| (folders, Some(runtime))),
        Err(e) => {
            runtime.stop();
            Err(e)
        }
    }
}

/// A name for a registry id's path: lowercase, `[a-z0-9_]`, without the `tile.`/`item.` prefix
/// and the mod's own prefix (`Eln.ghostBlock` is `ghost_block`).
pub fn clean(ns: &str, name: &str) -> String {
    let mut name = name;
    for prefix in ["tile.", "item."] {
        name = name.strip_prefix(prefix).unwrap_or(name);
    }
    let lower_ns = ns.to_lowercase();
    if name.to_lowercase().starts_with(&format!("{lower_ns}.")) {
        name = &name[lower_ns.len() + 1..];
    }
    let mut out = String::new();
    for (i, c) in name.chars().enumerate() {
        if c.is_ascii_uppercase() {
            if i > 0 && out.chars().last().is_some_and(|l| l.is_ascii_lowercase() || l.is_ascii_digit()) {
                out.push('_');
            }
            out.push(c.to_ascii_lowercase());
        } else if c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_' {
            out.push(c);
        } else if !out.ends_with('_') {
            out.push('_');
        }
    }
    let out = out.trim_matches('_').to_string();
    if out.is_empty() { "unnamed".into() } else { out }
}

/// `modid:Name` as namespace and the cleaned name.
pub fn split(id: &str) -> (String, String) {
    let (ns, name) = id.split_once(':').unwrap_or(("minecraft", id));
    (clean_ns(ns), clean(ns, name))
}

fn clean_ns(ns: &str) -> String {
    let n: String = ns
        .to_lowercase()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '_' { c } else { '_' })
        .collect();
    n
}

/// The jars' files by path.
struct Jars {
    files: BTreeMap<String, (usize, String)>,
    archives: Vec<zip::ZipArchive<std::fs::File>>,
}

impl Jars {
    fn open(paths: &[PathBuf]) -> Self {
        let mut files = BTreeMap::new();
        let mut archives = Vec::new();
        for path in paths {
            let Ok(file) = std::fs::File::open(path) else { continue };
            let Ok(zip) = zip::ZipArchive::new(file) else { continue };
            let at = archives.len();
            for name in zip.file_names() {
                files.entry(name.to_lowercase()).or_insert((at, name.to_string()));
            }
            archives.push(zip);
        }
        Jars { files, archives }
    }

    fn read(&mut self, name: &str) -> Option<Vec<u8>> {
        let (at, real) = self.files.get(&name.to_lowercase())?.clone();
        let mut bytes = Vec::new();
        self.archives[at].by_name(&real).ok()?.read_to_end(&mut bytes).ok()?;
        Some(bytes)
    }

    /// Every `en_US.lang` of a namespace, as key to value.
    fn lang(&mut self, ns: &str) -> BTreeMap<String, String> {
        let mut out = BTreeMap::new();
        let names: Vec<String> = self
            .files
            .keys()
            .filter(|n| n.ends_with("en_us.lang") && n.starts_with(&format!("assets/{}/", ns.to_lowercase())))
            .cloned()
            .collect();
        for name in names {
            let Some(bytes) = self.read(&name) else { continue };
            for line in String::from_utf8_lossy(&bytes).lines() {
                let line = line.trim();
                if line.starts_with('#') {
                    continue;
                }
                if let Some((k, v)) = line.split_once('=') {
                    out.insert(k.trim().to_string(), v.trim().to_string());
                }
            }
        }
        out
    }
}

fn title(path: &str) -> String {
    let words: Vec<String> = path
        .split('_')
        .filter(|w| !w.is_empty())
        .map(|w| {
            let mut c = w.chars();
            c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_default()
        })
        .collect();
    words.join(" ")
}

/// Whether the runtime's name for something is a name and not an untranslated key.
fn translated(name: &str) -> bool {
    !name.is_empty() && !name.starts_with("tile.") && !name.starts_with("item.")
}

/// An icon name some mods give with the folder (`textures/blocks/x`).
fn strip_folder(path: &str) -> String {
    let lower = path.to_lowercase();
    for folder in ["textures/blocks/", "textures/items/", "blocks/", "items/"] {
        if let Some(rest) = lower.strip_prefix(folder) {
            return rest.to_string();
        }
    }
    lower
}

/// An icon name (`lotr:rock_gondor`, or `iron_block` for vanilla's) as namespace and path.
fn icon(name: &str) -> (String, String) {
    match name.split_once(':') {
        Some((ns, path)) => (clean_ns(ns), strip_folder(path)),
        None => ("minecraft".into(), strip_folder(name)),
    }
}

/// A torch's model: a post 2x10 (standing), or leaning out from the wall at x = 0 (the wall torches, metadata 1..4).
fn torch_model(texture: &Value, meta: i64) -> Value {
    let faces = json!({
        "north": {"uv": [7, 6, 9, 16], "texture": "#torch"},
        "south": {"uv": [7, 6, 9, 16], "texture": "#torch"},
        "east": {"uv": [7, 6, 9, 16], "texture": "#torch"},
        "west": {"uv": [7, 6, 9, 16], "texture": "#torch"},
        "up": {"uv": [7, 6, 9, 8], "texture": "#torch"},
        "down": {"uv": [7, 14, 9, 16], "texture": "#torch"},
    });
    let element = if (1..=4).contains(&meta) {
        json!({"from": [-1, 3.5, 7], "to": [1, 13.5, 9], "rotation": {"angle": -22.5, "axis": "z", "origin": [0, 3.5, 8]}, "faces": faces})
    } else {
        json!({"from": [7, 0, 7], "to": [9, 10, 9], "faces": faces})
    };
    json!({"parent": "minecraft:block/block", "textures": {"torch": texture, "particle": texture}, "elements": [element]})
}

/// A ladder's model (render 8) and outline box, mounted against the wall for metadata 2..=5 (north, south, west, east).
fn ladder_model_and_box(texture: &Value, meta: i64) -> (Value, Vec<f64>) {
    let (from, to, face_a, face_b, bounds) = match meta {
        3 => ([0.0, 0.0, 0.8], [16.0, 16.0, 0.8], "south", "north", vec![0.0, 0.0, 0.0, 1.0, 1.0, 0.125]),
        4 => ([15.2, 0.0, 0.0], [15.2, 16.0, 16.0], "west", "east", vec![0.875, 0.0, 0.0, 1.0, 1.0, 1.0]),
        5 => ([0.8, 0.0, 0.0], [0.8, 16.0, 16.0], "east", "west", vec![0.0, 0.0, 0.0, 0.125, 1.0, 1.0]),
        _ => ([0.0, 0.0, 15.2], [16.0, 16.0, 15.2], "north", "south", vec![0.0, 0.0, 0.875, 1.0, 1.0, 1.0]),
    };
    let mut faces = serde_json::Map::new();
    faces.insert(face_a.into(), json!({"uv": [0, 0, 16, 16], "texture": "#tex"}));
    faces.insert(face_b.into(), json!({"uv": [16, 0, 0, 16], "texture": "#tex"}));
    let model = json!({
        "parent": "minecraft:block/block",
        "ambientocclusion": false,
        "textures": {"tex": texture, "particle": texture},
        "elements": [{"from": from, "to": to, "shade": false, "faces": faces}]
    });
    (model, bounds)
}

/// A vine's model (render 20) and outline boxes for 1.7.10 bitmask metadata (1=south, 2=west, 4=north, 8=east; 0 defaults to north).
fn vine_model_and_boxes(texture: &Value, meta: i64, tinted: bool) -> (Value, Vec<Vec<f64>>) {
    let mask = if meta & 15 == 0 { 4 } else { meta & 15 };
    let mut face_val = json!({"uv": [0, 0, 16, 16], "texture": "#tex"});
    if tinted {
        face_val["tintindex"] = json!(0);
    }
    let mut elements = Vec::new();
    let mut boxes = Vec::new();
    let walls = [
        (1, [0.0, 0.0, 15.2], [16.0, 16.0, 15.2], "north", "south", vec![0.0, 0.0, 0.9375, 1.0, 1.0, 1.0]),
        (2, [0.8, 0.0, 0.0], [0.8, 16.0, 16.0], "east", "west", vec![0.0, 0.0, 0.0, 0.0625, 1.0, 1.0]),
        (4, [0.0, 0.0, 0.8], [16.0, 16.0, 0.8], "south", "north", vec![0.0, 0.0, 0.0, 1.0, 1.0, 0.0625]),
        (8, [15.2, 0.0, 0.0], [15.2, 16.0, 16.0], "west", "east", vec![0.9375, 0.0, 0.0, 1.0, 1.0, 1.0]),
    ];
    for (bit, from, to, a, b, bx) in walls {
        if mask & bit != 0 {
            let mut faces = serde_json::Map::new();
            faces.insert(a.into(), face_val.clone());
            faces.insert(b.into(), face_val.clone());
            elements.push(json!({"from": from, "to": to, "shade": false, "faces": faces}));
            boxes.push(bx);
        }
    }
    let model = json!({
        "parent": "minecraft:block/block",
        "ambientocclusion": false,
        "textures": {"tex": texture, "particle": texture},
        "elements": elements
    });
    (model, boxes)
}

/// A flat rail model on the floor (render 9).
fn rail_model(texture: &Value) -> Value {
    json!({
        "parent": "minecraft:block/block",
        "ambientocclusion": false,
        "textures": {"rail": texture, "particle": texture},
        "elements": [{
            "from": [0, 1, 0],
            "to": [16, 1, 16],
            "shade": false,
            "faces": {
                "up": {"uv": [0, 0, 16, 16], "texture": "#rail"},
                "down": {"uv": [0, 16, 16, 0], "texture": "#rail"}
            }
        }]
    })
}

/// A fluid block model (render 4 / BlockFluidBase): 14/16 high surface.
fn fluid_model(textures: &serde_json::Map<String, Value>, tinted: bool) -> Value {
    let mut faces = serde_json::Map::new();
    for k in ["down", "up", "north", "south", "west", "east"] {
        let mut face = json!({"texture": format!("#{k}")});
        if tinted {
            face["tintindex"] = json!(0);
        }
        faces.insert(k.into(), face);
    }
    json!({
        "parent": "minecraft:block/block",
        "textures": textures,
        "elements": [{"from": [0, 0, 0], "to": [16, 14, 16], "faces": faces}]
    })
}

/// A horizontal log / pillar model (render 31, metadata axis 4=east-west or 8=north-south), with bark UVs aligned along the axis.
fn horizontal_log_model(textures: &serde_json::Map<String, Value>, axis_ew: bool) -> Value {
    let mut faces = serde_json::Map::new();
    for k in ["down", "up", "north", "south", "west", "east"] {
        let mut face = json!({"texture": format!("#{k}"), "cullface": k});
        let rotate = if axis_ew {
            matches!(k, "up" | "down" | "north" | "south")
        } else {
            matches!(k, "up" | "down" | "west" | "east")
        };
        if rotate {
            face["rotation"] = json!(90);
        }
        faces.insert(k.into(), face);
    }
    json!({
        "parent": "minecraft:block/block",
        "textures": textures,
        "elements": [{"from": [0, 0, 0], "to": [16, 16, 16], "faces": faces}]
    })
}

/// Makes the content mods of `content` (the runtime's JSON) under `out`, with the textures and
/// names of `jars`.
pub fn build(content: &str, jars: &[PathBuf], out: &Path) -> Result<Built, String> {
    let content: Value = serde_json::from_str(content).map_err(|e| format!("the content: {e}"))?;
    let mut jars = Jars::open(jars);
    let mut built = Built::default();
    let mut mods: BTreeMap<String, Mod> = BTreeMap::new();
    let mut used_names: BTreeSet<String> = BTreeSet::new();
    // (registry id, metadata) to the new id: what recipes name.
    let mut ids: BTreeMap<(String, i64), String> = BTreeMap::new();
    let mut pending_loot: Vec<(String, String, Option<Value>)> = Vec::new();
    // The creative tabs: (namespace, 1.7.10's tab label) to the items on it, in order.
    let mut tabs: BTreeMap<(String, String), Vec<String>> = BTreeMap::new();
    let mut mineable: BTreeMap<(String, String), Vec<String>> = BTreeMap::new();
    // The blocks that join each other, by namespace and kind (fence, pane, wall): their block tag.
    // Blocks that need a tool of at least a tier, by tier name (stone, iron, diamond).
    let mut needs: BTreeMap<(String, &'static str), Vec<String>> = BTreeMap::new();
    let mut joins: BTreeMap<(String, String), Vec<String>> = BTreeMap::new();
    // The mods' full cubes, which fences, panes and walls join too.
    let mut solids: BTreeMap<String, Vec<String>> = BTreeMap::new();
    // Climbable blocks (ladders and vines), per namespace -> `data/minecraft/tags/block/climbable.json`.
    let mut climbable: BTreeMap<String, Vec<String>> = BTreeMap::new();
    // Every distinct Horizon item/block id registered for a 1.7.10 registry id (for wildcard 32767 expansion).
    let mut all_variants: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for block in content["blocks"].as_array().into_iter().flatten() {
        let id = block["id"].as_str().unwrap_or_default();
        let (ns, name) = split(id);
        // Render types that draw a plain cube (0; logs 31; the few mods draw as one), and the cross
        // of plants (1).
        let render = block["render"].as_i64().unwrap_or(0);
        let full_block = block["full"].as_bool().unwrap_or(true);
        let is_fluid = render == 4 || block["fluid"].as_bool().unwrap_or(false);
        let is_ladder = render == 8;
        let is_rail = render == 9;
        let is_vine = render == 20;
        let is_gate = render == 21;
        let is_chest = render == 22;
        // A cube-like block that is not a full cube has its bounds by metadata (slabs): a partial box.
        let cube = matches!(render, 0 | 31 | 62 | 72 | 76 | 77) && (full_block || render == 0);
        // Crops (6) are two crossing pairs of planes (`block/crop`), the rest of the plants a cross.
        let crop = render == 6;
        // A plant (a bush's class) drawn by a renderer of the mod's own (a custom render id) is a cross as well.
        // A plant that lies on the ground (a clover: a box that is wide and a few pixels high) is drawn as that box.
        let lying = block["metas"].as_array().and_then(|m| m.first()).and_then(|m| m["boxes"].as_array()).and_then(|b| b.first()).and_then(Value::as_array).is_some_and(|b| {
            let v: Vec<f64> = b.iter().filter_map(Value::as_f64).collect();
            v.len() == 6 && v[4] - v[1] <= 0.25 && v[3] - v[0] >= 0.8 && v[5] - v[2] >= 0.8
        });
        let cross = render == 1 || crop || (block["plant"].as_bool().unwrap_or(false) && render >= 40 && !lying);
        let tint = block["tint"].as_str().map(str::to_string);
        let opaque = block["opaque"].as_bool().unwrap_or(true);
        let special = is_fluid || is_ladder || is_rail || is_vine || is_chest || render == -1;
        // Other render types (stairs, fences, panes, doors, machines...) are drawn as their collision boxes,
        // or as a non-occluding block / stand-in when they have no collision boxes.
        let boxed = !is_fluid && block["metas"].as_array().is_some_and(|m| !m.is_empty());
        if !cube && !cross && !special && !boxed {
            built.shaped += 1;
            continue;
        }
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let lang = m.lang(&mut jars, &ns).clone();
        let unlocalized = format!("tile.{}.name", id.split_once(':').map_or(id, |x| x.1).trim_start_matches("tile."));
        // Synthetic per-orientation variants when the runtime sampled one look without surrounding walls/ground.
        let mut metas: Vec<Value> = block["metas"].as_array().cloned().unwrap_or_default();
        let mut synthetic = 0;
        if render == 2 && metas.len() == 1 {
            let also: Vec<i64> = metas[0]["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect();
            if (1..=4).all(|n| also.contains(&n)) {
                let rest: Vec<i64> = also.iter().copied().filter(|n| !(1..=4).contains(n)).collect();
                for n in 1..=4 {
                    let mut wall = metas[0].clone();
                    wall["meta"] = json!(n);
                    wall["also"] = json!([n]);
                    metas.push(wall);
                    synthetic += 1;
                }
                metas[0]["also"] = json!(rest);
            }
        } else if is_ladder && metas.len() == 1 {
            let also: Vec<i64> = metas[0]["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect();
            if (2..=5).all(|n| also.contains(&n)) {
                let rest: Vec<i64> = also.iter().copied().filter(|n| !(3..=5).contains(n)).collect();
                metas[0]["meta"] = json!(2);
                metas[0]["also"] = json!(rest);
                for n in 3..=5 {
                    let mut wall = metas[0].clone();
                    wall["meta"] = json!(n);
                    wall["also"] = json!([n]);
                    metas.push(wall);
                    synthetic += 1;
                }
            }
        } else if is_vine && metas.len() == 1 {
            let also: Vec<i64> = metas[0]["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect();
            if (1..=15).all(|n| also.contains(&n)) {
                metas[0]["meta"] = json!(0);
                metas[0]["also"] = json!([0, 4]);
                for n in 1..=15 {
                    if n == 4 {
                        continue;
                    }
                    let mut side = metas[0].clone();
                    side["meta"] = json!(n);
                    side["also"] = json!([n]);
                    metas.push(side);
                    synthetic += 1;
                }
            }
        } else if is_rail && metas.len() == 1 {
            let also: Vec<i64> = metas[0]["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect();
            if also.contains(&1) {
                let ew: Vec<i64> = also.iter().copied().filter(|n| matches!(n, 1 | 2 | 3 | 9 | 10 | 11)).collect();
                let ns_metas: Vec<i64> = also.iter().copied().filter(|n| !ew.contains(n)).collect();
                let mut turned = metas[0].clone();
                turned["meta"] = json!(1);
                turned["also"] = json!(ew);
                metas[0]["also"] = json!(ns_metas);
                metas.push(turned);
                synthetic += 1;
            }
        }
        // A door's upper half (metadata 8 and up) was sampled as its lower half (the upper icon is picked with the world
        // around it): one upper block per lower one, with the upper icon and the lower's shape, named after it with `_up`.
        let lower_icons = |m: &Value| {
            let faces = m["faces"].as_array().cloned().unwrap_or_default();
            !faces.is_empty() && faces.iter().all(|f| f.as_str().is_some_and(|f| f.ends_with("_lower")))
        };
        if metas.len() >= 2 && metas.iter().all(lower_icons) && metas[0]["meta"].as_i64() == Some(0) {
            let upper_of = |m: &Value, k: i64| {
                let mut up = m.clone();
                up["faces"] = json!(m["faces"].as_array().into_iter().flatten().map(|f| json!(f.as_str().unwrap_or_default().replace("_lower", "_upper"))).collect::<Vec<_>>());
                up["up_of"] = json!(k);
                up["meta"] = json!(8);
                up["also"] = json!([]);
                up["drop"] = Value::Null;
                up
            };
            let lowers = metas.clone();
            let own: Vec<i64> = lowers[0]["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect();
            let mut first_up = upper_of(&lowers[0], 0);
            first_up["also"] = json!(own.iter().copied().filter(|n| *n >= 8).collect::<Vec<_>>());
            metas[0]["also"] = json!(own.iter().copied().filter(|n| *n < 8).collect::<Vec<_>>());
            metas.push(first_up);
            for m in lowers.iter().skip(1) {
                let k = m["meta"].as_i64().unwrap_or(0);
                metas.push(upper_of(m, k));
            }
            synthetic += 1;
        }
        for (i, meta) in metas.iter().enumerate() {
            let meta_n = meta["meta"].as_i64().unwrap_or(0);
            let up_of = meta["up_of"].as_i64();
            let path = match up_of {
                Some(0) => format!("{name}_up"),
                Some(k) => format!("{name}_{k}_up"),
                None if i == 0 => name.clone(),
                None => format!("{name}_{meta_n}"),
            };
            if !used_names.insert(format!("{ns}:{path}")) {
                continue;
            }
            let faces: Vec<Option<(String, String)>> = meta["faces"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|f| f.as_str().map(icon))
                .collect();
            let mut faces = faces;
            if faces.iter().all(Option::is_none) {
                // Blocks drawn by a TESR / custom renderer (Electrical Age's cables/machines, mod chests, banners)
                // often register no IIcons: use a matching texture in the jar if one exists, else a material stand-in.
                let raw_name = id.split_once(':').map_or(id, |x| x.1).trim_start_matches("tile.");
                let jar_tex = [raw_name, name.as_str()]
                    .into_iter()
                    .find(|cand| jars.files.contains_key(&format!("assets/{ns}/textures/blocks/{}.png", cand.to_lowercase())))
                    .map(|cand| (ns.clone(), cand.to_string()));
                let stand_in = jar_tex.unwrap_or_else(|| {
                    let mat = match block["sound"].as_str() {
                        Some("wood" | "ladder") => "oak_planks",
                        Some("glass") => "glass",
                        Some("cloth") => "white_wool",
                        Some("sand") => "sand",
                        Some("gravel") => "gravel",
                        Some("grass") => "grass_block_top",
                        Some("stone") => "stone",
                        _ if is_fluid => "water_still",
                        _ => "iron_block",
                    };
                    ("minecraft".to_string(), mat.to_string())
                });
                faces = vec![Some(stand_in); 6];
            }
            let mut boxes: Vec<Vec<f64>> = meta["boxes"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|b| b.as_array().map(|b| b.iter().filter_map(Value::as_f64).collect::<Vec<f64>>()).unwrap_or_default())
                .filter(|b| b.len() == 6 && b[0] <= b[3] && b[1] <= b[4] && b[2] <= b[5])
                .collect();
            if is_chest && (boxes.is_empty() || (boxes.len() == 1 && boxes[0][..3].iter().all(|v| *v <= 0.001) && boxes[0][3..].iter().all(|v| *v >= 0.999))) {
                boxes = vec![vec![0.0625, 0.0, 0.0625, 0.9375, 0.875, 0.9375]];
            }
            let is_full = boxes.is_empty()
                || (boxes.len() == 1 && boxes[0][..3].iter().all(|v| *v <= 0.001) && boxes[0][3..].iter().all(|v| *v >= 0.999));
            // Fences (11), panes (18) and walls (32) join their neighbours: Horizon's connecting block
            // (a PipeBlock) with a post and an arm per side.
            let connect = match render {
                // Electrical Age's cable nodes (a tile renderer of their own): a joining cable, to each other.
                _ if id.ends_with("SixNode") => Some(("cable", 4.0)),
                11 if !cross => Some(("fence", 4.0)),
                18 if !cross => Some(("pane", 2.0)),
                32 if !cross => Some(("wall", 8.0)),
                _ => None,
            };
            let torch = render == 2 && !cross;
            let flat_kind = torch || is_ladder || is_vine || is_rail;
            let partial = if !cross && !is_full && connect.is_none() && !flat_kind && !is_fluid {
                Some(boxes.clone())
            } else {
                None
            };
            let fallback = faces.iter().flatten().next().cloned();
            let mut textures = serde_json::Map::new();
            for (side, key) in ["down", "up", "north", "south", "west", "east"].iter().enumerate() {
                let face = faces.get(side).cloned().flatten().or_else(|| fallback.clone());
                if let Some((tns, tpath)) = face {
                    let reference = m.texture(&mut jars, &tns, &tpath, "block", &mut built);
                    textures.insert((*key).into(), json!(reference));
                }
            }
            if let Some(any) = textures.get("north").cloned() {
                textures.insert("particle".into(), any);
            }
            let uniform = ["up", "north", "south", "west", "east"]
                .iter()
                .all(|k| textures.get(*k) == textures.get("down"));
            // Torches (2), ladders (8), vines (20), rails (9), fluids (4), horizontal logs (31).
            let torch = torch && textures.contains_key("north");
            let mut custom_outline: Option<Vec<Vec<f64>>> = None;
            let mut no_collision = false;
            let horiz_log = render == 31 && cube && is_full && matches!(meta_n & 12, 4 | 8);
            let model = if torch {
                torch_model(&textures["north"], meta_n)
            } else if is_ladder && textures.contains_key("north") {
                let (mdl, bx) = ladder_model_and_box(&textures["north"], meta_n);
                custom_outline = Some(vec![bx]);
                mdl
            } else if is_vine && textures.contains_key("north") {
                let (mdl, bxs) = vine_model_and_boxes(&textures["north"], meta_n, tint.is_some());
                custom_outline = Some(bxs);
                no_collision = true;
                mdl
            } else if is_rail && textures.contains_key("north") {
                custom_outline = Some(vec![vec![0.0, 0.0, 0.0, 1.0, 0.125, 1.0]]);
                no_collision = true;
                rail_model(&textures["north"])
            } else if is_fluid {
                custom_outline = Some(Vec::new());
                no_collision = true;
                fluid_model(&textures, tint.is_some())
            } else if let Some((kind, _)) = connect {
                connect_model(kind, &textures, true)
            } else if let Some(list) = &partial {
                if is_gate && (meta_n & 4 != 0) {
                    no_collision = true;
                }
                let mut faces = serde_json::Map::new();
                for k in ["down", "up", "north", "south", "west", "east"] {
                    let mut face = json!({"texture": format!("#{k}")});
                    if tint.is_some() {
                        face["tintindex"] = json!(0);
                    }
                    faces.insert(k.into(), face);
                }
                let elements: Vec<Value> = list
                    .iter()
                    .map(|b| json!({"from": [b[0]*16.0, b[1]*16.0, b[2]*16.0], "to": [b[3]*16.0, b[4]*16.0, b[5]*16.0], "faces": faces.clone()}))
                    .collect();
                json!({"parent": "minecraft:block/block", "textures": textures, "elements": elements})
            } else if cross {
                if crop {
                    json!({"parent": "minecraft:block/crop", "textures": {"crop": textures["north"]}})
                } else {
                    let parent = if tint.is_some() { "minecraft:block/tinted_cross" } else { "minecraft:block/cross" };
                    json!({"parent": parent, "textures": {"cross": textures["north"]}})
                }
            } else if horiz_log && tint.is_none() {
                horizontal_log_model(&textures, (meta_n & 12) == 4)
            } else if let Some(tint_all) = tint.as_ref().map(|_| uniform) {
                // Coloured by the biome (leaves, grass): every face of a uniform block, only the top of one with
                // its own sides (a grass block's sides are not).
                let mut faces = serde_json::Map::new();
                for k in ["down", "up", "north", "south", "west", "east"] {
                    let mut face = json!({"texture": format!("#{k}"), "cullface": k});
                    if tint_all || k == "up" {
                        face["tintindex"] = json!(0);
                    }
                    faces.insert(k.into(), face);
                }
                json!({"parent": "minecraft:block/block", "textures": textures,
                    "elements": [{"from": [0, 0, 0], "to": [16, 16, 16], "faces": faces}]})
            } else if uniform {
                json!({"parent": "minecraft:block/cube_all", "textures": {"all": textures["down"]}})
            } else {
                json!({"parent": "minecraft:block/cube", "textures": textures})
            };
            if let Some(t) = &tint
                && connect.is_none()
                && !torch
                && !is_ladder
                && !is_rail
                && (cross && !crop || cube || partial.is_some() || is_vine || is_fluid)
            {
                built.tints.insert(format!("{ns}:{path}"), vec![t.clone()]);
            }
            m.write(&format!("assets/{ns}/models/block/{path}.json"), &model);
            if let Some((kind, _)) = connect {
                m.write(&format!("assets/{ns}/models/block/{path}_post.json"), &connect_model(kind, &textures, false));
                m.write(&format!("assets/{ns}/models/block/{path}_side.json"), &connect_side(kind, &textures));
                let (post, side) = (format!("{ns}:block/{path}_post"), format!("{ns}:block/{path}_side"));
                m.write(
                    &format!("assets/{ns}/blockstates/{path}.json"),
                    &json!({"multipart": [
                        {"apply": {"model": post}},
                        {"when": {"north": "true"}, "apply": {"model": side, "uvlock": true}},
                        {"when": {"east": "true"}, "apply": {"model": side, "y": 90, "uvlock": true}},
                        {"when": {"south": "true"}, "apply": {"model": side, "y": 180, "uvlock": true}},
                        {"when": {"west": "true"}, "apply": {"model": side, "y": 270, "uvlock": true}},
                        {"when": {"up": "true"}, "apply": {"model": side, "x": 270, "uvlock": true}},
                        {"when": {"down": "true"}, "apply": {"model": side, "x": 90, "uvlock": true}},
                    ]}),
                );
                joins.entry((ns.clone(), kind.to_string())).or_default().push(format!("{ns}:{path}"));
            } else {
                // A wall torch's model leans east (turned to its wall), and an east-west rail turns 90 degrees.
                let turn = if torch {
                    match meta_n {
                        2 => 180,
                        3 => 90,
                        4 => 270,
                        _ => 0,
                    }
                } else if is_rail && matches!(meta_n, 1 | 2 | 3 | 9 | 10 | 11) {
                    90
                } else {
                    0
                };
                let mut variant = json!({"model": format!("{ns}:block/{path}")});
                if turn != 0 {
                    variant["y"] = json!(turn);
                }
                m.write(&format!("assets/{ns}/blockstates/{path}.json"), &json!({"variants": {"": variant}}));
            }
            let flat_item = cross || torch || is_ladder || is_vine || is_rail;
            let mut item_model = json!({"type": "minecraft:model", "model": format!("{ns}:{}/{path}", if flat_item { "item" } else { "block" })});
            // A block the game colours has its item coloured (by the block's `getRenderColor`).
            if let Some(colour) = block["itemColor"].as_i64().filter(|_| tint.is_some() && connect.is_none() && (partial.is_none() || is_vine) && !torch && !is_ladder && !is_rail) {
                item_model["tints"] = json!([{"type": "minecraft:constant", "value": colour & 0xffffff}]);
            }
            m.write(&format!("assets/{ns}/items/{path}.json"), &json!({"model": item_model}));
            if flat_item {
                m.write(
                    &format!("assets/{ns}/models/item/{path}.json"),
                    &json!({"parent": "minecraft:item/generated", "textures": {"layer0": textures["north"]}}),
                );
            }
            let mut properties = serde_json::Map::new();
            if let Some(h) = block["hardness"].as_f64() {
                properties.insert("hardness".into(), json!(h.max(0.0)));
            }
            if let Some(r) = block["resistance"].as_f64() {
                properties.insert("explosion_resistance".into(), json!(r));
            }
            // The block whose sounds it uses: 1.7.10's step sound by name.
            let sounds = match block["sound"].as_str() {
                Some("stone") => Some("minecraft:stone"),
                Some("wood") => Some("minecraft:oak_planks"),
                Some("gravel") => Some("minecraft:gravel"),
                Some("grass") => Some("minecraft:grass_block"),
                Some("metal") => Some("minecraft:iron_block"),
                Some("glass") => Some("minecraft:glass"),
                Some("cloth") => Some("minecraft:white_wool"),
                Some("sand") => Some("minecraft:sand"),
                Some("snow") => Some("minecraft:snow_block"),
                Some("ladder") => Some("minecraft:ladder"),
                Some("anvil") => Some("minecraft:anvil"),
                _ => None,
            };
            if let Some(sounds) = sounds {
                properties.insert("sounds".into(), json!(sounds));
            }
            if let Some(l) = block["light"].as_i64().filter(|&l| l > 0) {
                properties.insert("light".into(), json!(l.min(15)));
            }
            let mut declaration = json!({"template": if cross || torch || is_rail { "minecraft:poppy" } else { "minecraft:stone" }, "properties": properties});
            if let Some((kind, thickness)) = connect {
                declaration["template"] = json!("minecraft:chorus_plant");
                declaration["connects_to"] = json!(format!("#{ns}:{kind}_joins"));
                declaration["thickness"] = json!(thickness);
                declaration["properties"]["occludes"] = json!(false);
            }
            if connect.is_none() {
                if let Some(list) = &partial {
                    declaration["shapes"] = json!({"default": list});
                    declaration["properties"]["occludes"] = json!(false);
                }
                if let Some(outline) = &custom_outline {
                    declaration["shapes"] = json!({"default": outline});
                    declaration["properties"]["occludes"] = json!(false);
                }
                if no_collision {
                    declaration["collision_shapes"] = json!({"default": []});
                    declaration["properties"]["occludes"] = json!(false);
                }
            }
            // Light passes it and the faces of what is next to it are drawn (leaves, glass, ice, non-full custom blocks): not an occluder.
            if (!opaque || !full_block) && !cross {
                declaration["properties"]["occludes"] = json!(false);
            }
            if is_ladder || is_vine {
                climbable.entry(ns.clone()).or_default().push(format!("{ns}:{path}"));
            }
            m.write(&format!("data/{ns}/horizon/block/{path}.json"), &declaration);
            // The loot table is written once the items are known (a drop is often an item of the mod's).
            let drop_spec = if is_fluid { Some(Value::Null) } else { meta.get("drop").cloned() };
            pending_loot.push((ns.clone(), path.clone(), drop_spec));
            // Mineable by: Forge's harvest tool, else by what the block sounds like.
            let tool = block["tool"].as_str().map(str::to_string).or_else(|| {
                match block["sound"].as_str() {
                    Some("stone" | "metal" | "glass") => Some("pickaxe".to_string()),
                    Some("wood" | "ladder") => Some("axe".to_string()),
                    Some("gravel" | "sand" | "grass" | "snow") => Some("shovel".to_string()),
                    _ => None,
                }
            });
            if let Some(tool) = tool.filter(|t| ["pickaxe", "axe", "shovel", "hoe"].contains(&t.as_str())) {
                mineable.entry((ns.clone(), tool)).or_default().push(format!("{ns}:{path}"));
            }
            if let Some(tier) = block["level"].as_i64().and_then(|l| ["stone", "iron", "diamond"].get((l - 1).max(0) as usize).filter(|_| l >= 1)) {
                needs.entry((ns.clone(), tier)).or_default().push(format!("{ns}:{path}"));
            }
            let shown = meta["name"].as_str().filter(|n| translated(n)).map(str::to_string).or_else(|| {
                lang.get(&unlocalized).cloned()
            });
            m.names.insert(format!("block.{ns}.{path}"), shown.unwrap_or_else(|| title(&path)));
            let full_id = format!("{ns}:{path}");
            ids.insert((id.to_string(), meta_n), full_id.clone());
            if synthetic == 0 || i == 0 {
                let list = all_variants.entry(id.to_string()).or_default();
                if !list.contains(&full_id) && up_of.is_none() {
                    list.push(full_id.clone());
                }
            }
            if cube && is_full && connect.is_none() && !cross && !is_fluid {
                solids.entry(ns.clone()).or_default().push(full_id.clone());
            }
            built.forward.insert(full_id.clone(), (id.to_string(), meta_n));
            built.item_ids.insert(format!("{id}|{meta_n}"), full_id.clone());
            for also in meta["also"].as_array().into_iter().flatten().filter_map(Value::as_i64) {
                built.reverse.insert(format!("{id}|{also}"), full_id.clone());
                ids.entry((id.to_string(), also)).or_insert_with(|| full_id.clone());
            }
            if let Some(tab) = block["tab"].as_str().filter(|_| !(synthetic > 0 && i > 0) && up_of.is_none() && !is_fluid) {
                tabs.entry((ns.clone(), tab.to_string())).or_default().push(full_id);
            }
            built.blocks += 1;
        }
    }
    for item in content["items"].as_array().into_iter().flatten() {
        let id = item["id"].as_str().unwrap_or_default();
        let (ns, name) = split(id);
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let variant = item["variant"].as_bool().unwrap_or(false);
        let mut first = !variant;
        for meta in item["metas"].as_array().into_iter().flatten() {
            // A variant without an icon of its own is drawn as a stick.
            let Some(texture) = meta["icon"].as_str().or(if variant || meta["tints"].is_array() { Some("minecraft:stick") } else { None }) else { continue };
            let meta_n = meta["meta"].as_i64().unwrap_or(0);
            let path = if first { name.clone() } else { format!("{name}_{meta_n}") };
            if !used_names.insert(format!("{ns}:{path}")) {
                continue;
            }
            first = false;
            let reference = if texture == "minecraft:stick" && variant {
                "minecraft:item/stick".to_string()
            } else {
                let (tns, tpath) = icon(texture);
                m.texture(&mut jars, &tns, &tpath, "item", &mut built)
            };
            let tints = meta["tints"].as_array().filter(|t| t.len() == 2 && texture == "minecraft:stick");
            if let Some(tints) = tints {
                // Two layers tinted by the item's colours (a spawn egg).
                m.write(
                    &format!("assets/{ns}/models/item/{path}.json"),
                    &json!({"parent": "minecraft:item/generated", "textures": {"layer0": "minecraft:item/spawn_egg", "layer1": "minecraft:item/spawn_egg_overlay"}}),
                );
                let tint = |c: &Value| json!({"type": "minecraft:constant", "value": c.as_i64().unwrap_or(0xffffff) & 0xffffff});
                m.write(
                    &format!("assets/{ns}/items/{path}.json"),
                    &json!({"model": {"type": "minecraft:model", "model": format!("{ns}:item/{path}"), "tints": [tint(&tints[0]), tint(&tints[1])]}}),
                );
            } else {
                m.write(
                    &format!("assets/{ns}/models/item/{path}.json"),
                    &json!({"parent": "minecraft:item/generated", "textures": {"layer0": reference}}),
                );
                m.write(
                    &format!("assets/{ns}/items/{path}.json"),
                    &json!({"model": {"type": "minecraft:model", "model": format!("{ns}:item/{path}")}}),
                );
            }
            let mut components = serde_json::Map::new();
            let mut stack: Option<i64> = None;
            if let Some(max) = item["max"].as_i64().filter(|&m| m != 64 && m > 0) {
                stack = Some(max);
            }
            if let Some(max) = item["damage"].as_i64().filter(|&d| d > 0) {
                components.insert("minecraft:max_damage".into(), json!(max));
                stack = Some(1);
                built.damageable.insert(format!("{ns}:{path}"));
            }
            if let (Some(nutrition), Some(saturation)) = (item["food"][0].as_i64(), item["food"][1].as_f64()) {
                components.insert("minecraft:food".into(), json!({"nutrition": nutrition, "saturation": saturation}));
                components.insert("minecraft:consumable".into(), json!({}));
            }
            let mut template = "minecraft:stick".to_string();
            if let Some(kind) = item["gear"]["kind"].as_str() {
                let gear = &item["gear"];
                template = format!("minecraft:iron_{kind}");
                let slot = match kind {
                    "helmet" => Some("head"),
                    "chestplate" => Some("chest"),
                    "leggings" => Some("legs"),
                    "boots" => Some("feet"),
                    _ => None,
                };
                let mut attributes = Vec::new();
                if let (Some(armor), Some(slot)) = (gear["armor"].as_f64(), slot) {
                    attributes.push(json!({"type": "minecraft:armor", "id": format!("minecraft:armor.{slot}"), "amount": armor, "operation": "add_value", "slot": slot}));
                }
                if let Some(attack) = gear["attack"].as_f64().filter(|_| slot.is_none()) {
                    attributes.push(json!({"type": "minecraft:attack_damage", "id": "minecraft:base_attack_damage", "amount": attack, "operation": "add_value", "slot": "mainhand"}));
                }
                if !attributes.is_empty() {
                    components.insert("minecraft:attribute_modifiers".into(), json!(attributes));
                }
                // The worn model: its two layers as an equipment asset of the mod's.
                if let (Some(worn), Some(slot)) = (gear["worn"].as_str(), slot) {
                    let (domain, rel) = worn.split_once(':').unwrap_or(("minecraft", worn));
                    // `armor/bronze_2.png`, `textures/armor/copper_layer_1.png`: the layer is the last digit before `.png`.
                    let stem = rel.strip_suffix(".png").unwrap_or(rel);
                    if let Some((head, layer)) = stem.rsplit_once('_').filter(|(_, n)| *n == "1" || *n == "2") {
                        let _ = layer;
                        let name: String = head
                            .rsplit('/')
                            .next()
                            .unwrap_or(head)
                            .trim_end_matches("_layer")
                            .to_lowercase()
                            .chars()
                            .map(|c| if c.is_ascii_alphanumeric() || c == '_' { c } else { '_' })
                            .collect();
                        let name = format!("{domain}_{name}").to_lowercase();
                        let read = |jars: &mut Jars, n: u8| {
                            jars.read(&format!("assets/{domain}/{head}_{n}.png"))
                                .or_else(|| jars.read(&format!("assets/{domain}/textures/models/{head}_{n}.png")))
                        };
                        if let (Some(one), Some(two)) = (read(&mut jars, 1), read(&mut jars, 2)) {
                            if !m.files.contains_key(&format!("assets/{ns}/equipment/{name}.json")) {
                                m.files.insert(format!("assets/{ns}/textures/entity/equipment/humanoid/{name}.png"), one);
                                m.files.insert(format!("assets/{ns}/textures/entity/equipment/humanoid_leggings/{name}.png"), two);
                                m.write(
                                    &format!("assets/{ns}/equipment/{name}.json"),
                                    &json!({"layers": {
                                        "humanoid": [{"texture": format!("{ns}:{name}")}],
                                        "humanoid_leggings": [{"texture": format!("{ns}:{name}")}]}}),
                                );
                            }
                            components.insert(
                                "minecraft:equippable".into(),
                                json!({"slot": slot, "asset_id": format!("{ns}:{name}"), "equip_sound": "minecraft:item.armor.equip_iron"}),
                            );
                        }
                    }
                }
                let mineable = match kind {
                    "pickaxe" => Some("pickaxe"),
                    "axe" => Some("axe"),
                    "shovel" => Some("shovel"),
                    _ => None,
                };
                if let (Some(speed), Some(mineable)) = (gear["speed"].as_f64(), mineable) {
                    let incorrect = match gear["tier"].as_i64().unwrap_or(2) {
                        ..=0 => "wooden",
                        1 => "stone",
                        2 => "iron",
                        3 => "diamond",
                        _ => "netherite",
                    };
                    components.insert(
                        "minecraft:tool".into(),
                        json!({"rules": [
                            {"blocks": format!("#minecraft:incorrect_for_{incorrect}_tool"), "correct_for_drops": false},
                            {"blocks": format!("#minecraft:mineable/{mineable}"), "correct_for_drops": true, "speed": speed}
                        ], "default_mining_speed": 1.0, "damage_per_block": 1}),
                    );
                }
            }
            let mut declaration = json!({"template": template, "components": components});
            if let Some(stack) = stack {
                declaration["max_stack_size"] = json!(stack);
            }
            m.write(&format!("data/{ns}/horizon/item/{path}.json"), &declaration);
            let shown = meta["name"].as_str().filter(|n| translated(n)).map(|n| n.replace('_', " "));
            let full_id = format!("{ns}:{path}");
            m.names.insert(format!("item.{ns}.{path}"), shown.unwrap_or_else(|| title(&path)));
            ids.insert((id.to_string(), meta_n), full_id.clone());
            let list = all_variants.entry(id.to_string()).or_default();
            if !list.contains(&full_id) {
                list.push(full_id.clone());
            }
            built.item_ids.insert(format!("{id}|{meta_n}"), full_id.clone());
            if let Some(tab) = item["tab"].as_str() {
                tabs.entry((ns.clone(), tab.to_string())).or_default().push(full_id);
            }
            built.items += 1;
        }
    }
    // The blocks' loot tables: what 1.7.10's block says it drops (an item of the mod's, a vanilla item, nothing), else itself.
    for (ns, path, drop) in pending_loot {
        let own = format!("{ns}:{path}");
        let entries = match &drop {
            Some(Value::Null) => Vec::new(),
            Some(d) if d.is_array() => match recipe_id(&json!([d[0], d[1]]), &ids).filter(|i| i != &own) {
                Some(item) => {
                    let count = d[2].as_i64().unwrap_or(1).max(1);
                    let mut entry = json!({"type": "minecraft:item", "name": item});
                    if count > 1 {
                        entry["modifier"] = json!([{"type": "minecraft:set_count", "count": count}]);
                    }
                    vec![entry]
                }
                None => vec![json!({"type": "minecraft:item", "name": own})],
            },
            _ => vec![json!({"type": "minecraft:item", "name": own})],
        };
        // A block whose drop is not itself (an ore, a leaf) gives itself to a silk touch tool.
        let entries = if entries.len() == 1 && entries[0]["name"] != json!(own) && !matches!(drop, Some(Value::Null)) {
            let silk = json!({"type": "minecraft:item", "name": own, "condition": {"type": "minecraft:match_tool",
                "predicate": {"predicates": {"minecraft:enchantments": [{"enchantments": "minecraft:silk_touch", "levels": {"min": 1}}]}}}});
            let mut other = entries[0].clone();
            // An ore gives more with fortune.
            if path.split('_').any(|w| w == "ore") && other["modifier"].is_null() {
                other["modifier"] = json!([{"type": "minecraft:apply_bonus", "enchantment": "minecraft:fortune", "formula": "minecraft:ore_drops"}]);
            }
            vec![json!({"type": "minecraft:alternatives", "children": [silk, other]})]
        } else {
            entries
        };
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write(
            &format!("data/{ns}/loot_table/blocks/{path}.json"),
            &json!({"type": "minecraft:block", "pools": [{
                "rolls": 1,
                "condition": {"type": "minecraft:survives_explosion"},
                "entries": entries}]}),
        );
    }
    // The creative tabs: one file each, named by the 1.7.10 tab's label.
    for ((ns, label), items) in tabs {
        let name: String = label.to_lowercase().chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '_' }).collect();
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let words: String = label.chars().fold(String::new(), |mut a, c| {
            if c.is_uppercase() && !a.is_empty() {
                a.push(' ');
            }
            a.push(c);
            a
        });
        let shown = words.strip_prefix("lotr Tab ").or_else(|| words.strip_prefix("lotr Tab")).unwrap_or(&words).to_string();
        let shown = if shown.is_empty() { title(&name) } else { shown };
        let icon = items.first().cloned().unwrap_or_default();
        m.write(
            &format!("data/{ns}/horizon/creative_tab/{name}.json"),
            &json!({"title": format!("{} {}", ns.to_uppercase(), shown.trim()).trim().to_string(), "icon": icon, "items": items}),
        );
    }
    // What a tool mines faster: the tags vanilla's tools read.
    for ((ns, tier), blocks) in needs {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write(&format!("data/minecraft/tags/block/needs_{tier}_tool.json"), &json!({"values": blocks}));
    }
    for ((ns, kind), blocks) in joins {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let mut blocks = blocks;
        // A fence, a pane or a wall joins solid blocks as well: the mod's cubes and vanilla's stone and wood.
        if kind != "cable" {
            blocks.extend(solids.get(&ns).into_iter().flatten().cloned());
            blocks.extend(["#minecraft:planks", "#minecraft:logs", "#minecraft:base_stone_overworld", "#minecraft:dirt", "#minecraft:sand"].map(String::from));
        }
        m.write(&format!("data/{ns}/tags/block/{kind}_joins.json"), &json!({"values": blocks}));
    }
    for ((ns, tool), blocks) in mineable {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write(&format!("data/minecraft/tags/block/mineable/{tool}.json"), &json!({"values": blocks}));
    }
    for (ns, blocks) in climbable {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write("data/minecraft/tags/block/climbable.json", &json!({"values": blocks}));
    }
    // Forge's OreDictionary -> convention item tags (`data/c/tags/item/oredict_<name>.json`), plus bridging
    // modded wood/stone groups into vanilla's item/block tags so vanilla recipes (sticks, chests, furnaces, tools)
    // accept 1.7.10 mod planks, logs, saplings, leaves and cobblestone.
    let mut ore_tags: BTreeMap<String, String> = BTreeMap::new();
    let first_mod_ns = mods.keys().next().cloned();
    if let Some(oredict) = content["oredict"].as_object() {
        let mut per_mod_tags: BTreeMap<(String, String), Vec<String>> = BTreeMap::new();
        let mut vanilla_item_tags: BTreeMap<(String, &'static str), Vec<String>> = BTreeMap::new();
        let mut vanilla_block_tags: BTreeMap<(String, &'static str), Vec<String>> = BTreeMap::new();
        for (ore_name, entries) in oredict {
            let tag_path = format!("oredict_{}", clean("", ore_name));
            let mut resolved = Vec::new();
            let mut seen_ids = BTreeSet::new();
            for entry in entries.as_array().into_iter().flatten() {
                for item_id in expand_stack_ids(entry, &ids, &all_variants) {
                    if seen_ids.insert(item_id.clone()) {
                        resolved.push(item_id);
                    }
                }
            }
            if resolved.is_empty() {
                continue;
            }
            let Some(default_ns) = first_mod_ns.as_ref() else {
                continue;
            };
            for item_id in &resolved {
                let item_ns = item_id.split_once(':').map_or("", |(n, _)| n);
                let owner = if mods.contains_key(item_ns) { item_ns } else { default_ns.as_str() };
                per_mod_tags.entry((owner.to_string(), tag_path.clone())).or_default().push(item_id.clone());
                if item_ns != "minecraft" && mods.contains_key(item_ns) {
                    let is_block = built.forward.contains_key(item_id);
                    let bridge = match ore_name.as_str() {
                        "plankWood" => Some(("planks", true)),
                        "logWood" => Some(("logs", true)),
                        "treeSapling" => Some(("saplings", true)),
                        "treeLeaves" => Some(("leaves", true)),
                        "cobblestone" => Some(("stone_crafting_materials", false)),
                        _ => None,
                    };
                    if let Some((vtag, also_block)) = bridge {
                        let list = vanilla_item_tags.entry((item_ns.to_string(), vtag)).or_default();
                        if !list.contains(item_id) {
                            list.push(item_id.clone());
                        }
                        if vtag == "stone_crafting_materials" {
                            let tools = vanilla_item_tags.entry((item_ns.to_string(), "stone_tool_materials")).or_default();
                            if !tools.contains(item_id) {
                                tools.push(item_id.clone());
                            }
                        }
                        if also_block && is_block {
                            let blist = vanilla_block_tags.entry((item_ns.to_string(), vtag)).or_default();
                            if !blist.contains(item_id) {
                                blist.push(item_id.clone());
                            }
                        }
                    }
                }
            }
            ore_tags.insert(ore_name.clone(), format!("#c:{tag_path}"));
        }
        for ((ns, tag_path), values) in per_mod_tags {
            if let Some(m) = mods.get_mut(&ns) {
                m.write(&format!("data/c/tags/item/{tag_path}.json"), &json!({"values": values}));
            }
        }
        for ((ns, vtag), values) in vanilla_item_tags {
            if let Some(m) = mods.get_mut(&ns) {
                m.write(&format!("data/minecraft/tags/item/{vtag}.json"), &json!({"values": values}));
            }
        }
        for ((ns, vtag), values) in vanilla_block_tags {
            if let Some(m) = mods.get_mut(&ns) {
                m.write(&format!("data/minecraft/tags/block/{vtag}.json"), &json!({"values": values}));
            }
        }
    }
    let mut count = 0;
    for recipe in content["recipes"].as_array().into_iter().flatten() {
        let Some((ns, base_path, file)) = recipe_file(recipe, &ids, &all_variants, &ore_tags, &mods) else { continue };
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let mut path = base_path.clone();
        let mut suffix = 2usize;
        while m.files.contains_key(&format!("data/{ns}/recipe/{path}.json")) {
            path = format!("{base_path}_{suffix}");
            suffix += 1;
        }
        m.write(&format!("data/{ns}/recipe/{path}.json"), &file);
        count += 1;
    }
    built.recipes = count;
    // The mods' biomes: each its own, with the colours the runtime gives it, in the namespace its class is in.
    let mut used: std::collections::BTreeSet<String> = Default::default();
    for biome in content["biomes"].as_array().into_iter().flatten() {
        let (Some(id), Some(class)) = (biome["id"].as_i64(), biome["class"].as_str()) else { continue };
        let root = class.split('.').next().unwrap_or_default().to_lowercase();
        let Some(m) = mods.get_mut(&root) else { continue };
        let hex = |key: &str, fallback: i64| format!("#{:06x}", biome[key].as_i64().unwrap_or(fallback) & 0xff_ffff);
        let temperature = biome["temp"].as_f64().unwrap_or(0.5);
        let rain = biome["rain"].as_f64().unwrap_or(0.5);
        let file = json!({
            "attributes": {"minecraft:visual/sky_color": hex("sky", 0x78a7ff)},
            "carvers": ["minecraft:cave"],
            "downfall": rain,
            "effects": {"foliage_color": hex("foliage", 0x48b518), "grass_color": hex("grass", 0x91bd59), "water_color": hex("water", 0x3f76e4)},
            "features": [[], [], [], [], [], [], [], [], [], [], []],
            "has_precipitation": rain > 0.0,
            "temperature": temperature,
        });
        // Named as the biome is (`Shire` is `shire`), with its own words as the language entry; the id only
        // where the name is missing or another biome has it.
        let shown = biome["name"].as_str().unwrap_or_default().trim();
        let mut path: String = shown.to_lowercase().chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '_' }).collect();
        path = path.trim_matches('_').to_string();
        if path.is_empty() || !used.insert(format!("{root}:{path}")) {
            path = format!("{}b{id}", if path.is_empty() { String::new() } else { format!("{path}_") });
            used.insert(format!("{root}:{path}"));
        }
        if !shown.is_empty() {
            m.names.insert(format!("biome.{root}.{path}"), shown.to_string());
        }
        m.write(&format!("data/{root}/worldgen/biome/{path}.json"), &file);
        built.biomes.insert(id as i32, format!("{root}:{path}"));
    }
    // The mods' living entities: an entity type each (a villager's look and nothing of its own: the runtime's entity is the
    // mob, and takes the place of the type's where it is summoned or spawned), so the commands know their names.
    for name in content["entities"].as_array().into_iter().flatten().filter_map(Value::as_str) {
        let Some((prefix, rest)) = name.split_once('.') else { continue };
        let ns = clean_ns(prefix);
        let mut path = String::new();
        let mut before_lower = false;
        for c in rest.chars() {
            if c.is_ascii_uppercase() {
                if before_lower {
                    path.push('_');
                }
                path.push(c.to_ascii_lowercase());
                before_lower = false;
            } else if c.is_ascii_alphanumeric() {
                path.push(c);
                before_lower = true;
            } else {
                path.push('_');
                before_lower = false;
            }
        }
        if path.is_empty() || !mods.contains_key(&ns) {
            continue;
        }
        let id = format!("{ns}:{path}");
        if built.entities.contains_key(&id) {
            continue;
        }
        let Some(m) = mods.get_mut(&ns) else { continue };
        let lang = m.lang(&mut jars, &ns).clone();
        let shown = lang.get(&format!("entity.{name}.name")).cloned().unwrap_or_else(|| title(&path));
        m.names.insert(format!("entity.{ns}.{path}"), shown);
        m.write(&format!("data/{ns}/horizon/entity_type/{path}.json"), &json!({"template": "minecraft:villager"}));
        built.entities.insert(id, name.to_string());
    }
    // The mods' sounds: their `sounds.json` (the names get their namespace) and the files it names.
    for (ns, m) in mods.iter_mut() {
        let Some(text) = jars.read(&format!("assets/{ns}/sounds.json")) else { continue };
        let Ok(raw) = serde_json::from_slice::<Value>(&text) else { continue };
        // Ids are lower case here.
        let mut events = json!({});
        for (event, body) in raw.as_object().into_iter().flatten() {
            events[event.to_lowercase()] = body.clone();
        }
        let mut names: Vec<String> = Vec::new();
        for event in events.as_object_mut().into_iter().flat_map(|e| e.values_mut()) {
            for sound in event["sounds"].as_array_mut().into_iter().flatten() {
                let name = sound.as_str().map(str::to_string).or_else(|| sound["name"].as_str().map(str::to_string));
                let Some(name) = name else { continue };
                let name = name.to_lowercase();
                let (sound_ns, path) = name.split_once(':').unwrap_or((ns.as_str(), name.as_str()));
                names.push(format!("{sound_ns}/{path}"));
                let full = json!(format!("{sound_ns}:{path}"));
                if sound.is_string() {
                    *sound = full;
                } else {
                    sound["name"] = full;
                }
            }
        }
        m.write(&format!("assets/{ns}/sounds.json"), &events);
        names.sort();
        names.dedup();
        for name in names {
            let (sound_ns, path) = name.split_once('/').unwrap_or((ns.as_str(), name.as_str()));
            if let Some(bytes) = jars.read(&format!("assets/{sound_ns}/sounds/{path}.ogg")) {
                m.files.insert(format!("assets/{sound_ns}/sounds/{path}.ogg"), bytes);
            }
        }
    }
    for (ns, m) in mods {
        let dir = out.join(&ns);
        let _ = std::fs::remove_dir_all(&dir);
        m.finish(&dir, &ns)?;
        built.mods.push(dir);
    }
    Ok(built)
}

/// 1.7.10's vanilla items under the names 26.3 has them by: `(id, metadata)`; metadata `-1`
/// is any. Shared by recipes, loot drops, container sync, and world drops.
const VANILLA: &[(&str, i64, &str)] = &[
    ("minecraft:planks", 0, "minecraft:oak_planks"),
    ("minecraft:planks", 1, "minecraft:spruce_planks"),
    ("minecraft:planks", 2, "minecraft:birch_planks"),
    ("minecraft:planks", 3, "minecraft:jungle_planks"),
    ("minecraft:planks", 4, "minecraft:acacia_planks"),
    ("minecraft:planks", 5, "minecraft:dark_oak_planks"),
    ("minecraft:log", 0, "minecraft:oak_log"),
    ("minecraft:log", 1, "minecraft:spruce_log"),
    ("minecraft:log", 2, "minecraft:birch_log"),
    ("minecraft:log", 3, "minecraft:jungle_log"),
    ("minecraft:log2", 0, "minecraft:acacia_log"),
    ("minecraft:log2", 1, "minecraft:dark_oak_log"),
    ("minecraft:wooden_slab", 0, "minecraft:oak_slab"),
    ("minecraft:fence", -1, "minecraft:oak_fence"),
    ("minecraft:fence_gate", -1, "minecraft:oak_fence_gate"),
    ("minecraft:wooden_door", -1, "minecraft:oak_door"),
    ("minecraft:trapdoor", -1, "minecraft:oak_trapdoor"),
    ("minecraft:wooden_button", -1, "minecraft:oak_button"),
    ("minecraft:wooden_pressure_plate", -1, "minecraft:oak_pressure_plate"),
    ("minecraft:sign", -1, "minecraft:oak_sign"),
    ("minecraft:boat", -1, "minecraft:oak_boat"),
    ("minecraft:bed", -1, "minecraft:red_bed"),
    ("minecraft:oak_stairs", -1, "minecraft:oak_stairs"),
    ("minecraft:stone_stairs", -1, "minecraft:cobblestone_stairs"),
    ("minecraft:wool", 0, "minecraft:white_wool"),
    ("minecraft:sapling", 0, "minecraft:oak_sapling"),
    ("minecraft:leaves", 0, "minecraft:oak_leaves"),
    ("minecraft:stonebrick", 0, "minecraft:stone_bricks"),
    ("minecraft:brick_block", -1, "minecraft:bricks"),
    ("minecraft:brick", 0, "minecraft:brick"),
    ("minecraft:netherbrick", 0, "minecraft:nether_brick"),
    ("minecraft:nether_brick", -1, "minecraft:nether_bricks"),
    ("minecraft:quartz_ore", -1, "minecraft:nether_quartz_ore"),
    ("minecraft:reeds", -1, "minecraft:sugar_cane"),
    ("minecraft:waterlily", -1, "minecraft:lily_pad"),
    ("minecraft:deadbush", -1, "minecraft:dead_bush"),
    ("minecraft:yellow_flower", -1, "minecraft:dandelion"),
    ("minecraft:web", -1, "minecraft:cobweb"),
    ("minecraft:grass", -1, "minecraft:grass_block"),
    ("minecraft:snow", -1, "minecraft:snow_block"),
    ("minecraft:snow_layer", -1, "minecraft:snow"),
    ("minecraft:golden_rail", -1, "minecraft:powered_rail"),
    ("minecraft:noteblock", -1, "minecraft:note_block"),
    ("minecraft:mob_spawner", -1, "minecraft:spawner"),
    ("minecraft:glass_pane", 0, "minecraft:glass_pane"),
    ("minecraft:iron_door", -1, "minecraft:iron_door"),
    ("minecraft:lit_pumpkin", -1, "minecraft:jack_o_lantern"),
    ("minecraft:melon_block", -1, "minecraft:melon"),
    ("minecraft:fish", 0, "minecraft:cod"),
    ("minecraft:cooked_fished", 0, "minecraft:cooked_cod"),
    ("minecraft:speckled_melon", 0, "minecraft:glistering_melon_slice"),
    ("minecraft:melon", 0, "minecraft:melon_slice"),
    ("minecraft:wheat_seeds", 0, "minecraft:wheat_seeds"),
    ("minecraft:gunpowder", 0, "minecraft:gunpowder"),
    ("minecraft:dye", 0, "minecraft:ink_sac"),
    ("minecraft:dye", 15, "minecraft:bone_meal"),
    ("minecraft:coal", 0, "minecraft:coal"),
    ("minecraft:coal", 1, "minecraft:charcoal"),
    ("minecraft:golden_apple", 0, "minecraft:golden_apple"),
    ("minecraft:gold_nugget", 0, "minecraft:gold_nugget"),
    ("minecraft:snowball", 0, "minecraft:snowball"),
    ("minecraft:porkchop", 0, "minecraft:porkchop"),
    ("minecraft:beef", 0, "minecraft:beef"),
    ("minecraft:chicken", 0, "minecraft:chicken"),
    ("minecraft:cooked_beef", 0, "minecraft:cooked_beef"),
    ("minecraft:cooked_porkchop", 0, "minecraft:cooked_porkchop"),
    ("minecraft:cooked_chicken", 0, "minecraft:cooked_chicken"),
    ("minecraft:fireworks", -1, "minecraft:firework_rocket"),
    ("minecraft:firework_charge", -1, "minecraft:firework_star"),
    ("minecraft:chain", -1, "minecraft:iron_chain"),
    ("minecraft:record_13", -1, "minecraft:music_disc_13"),
    ("minecraft:record_cat", -1, "minecraft:music_disc_cat"),
    ("minecraft:record_blocks", -1, "minecraft:music_disc_blocks"),
    ("minecraft:record_chirp", -1, "minecraft:music_disc_chirp"),
    ("minecraft:record_far", -1, "minecraft:music_disc_far"),
    ("minecraft:record_mall", -1, "minecraft:music_disc_mall"),
    ("minecraft:record_mellohi", -1, "minecraft:music_disc_mellohi"),
    ("minecraft:record_stal", -1, "minecraft:music_disc_stal"),
    ("minecraft:record_strad", -1, "minecraft:music_disc_strad"),
    ("minecraft:record_ward", -1, "minecraft:music_disc_ward"),
    ("minecraft:record_11", -1, "minecraft:music_disc_11"),
    ("minecraft:record_wait", -1, "minecraft:music_disc_wait"),
];

/// 1.7.10's colours by metadata (wool, glass, clay, carpet), in 26.3's names.
const COLORS: [&str; 16] = [
    "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown",
    "green", "red", "black",
];

const DYES_1710: [&str; 16] = [
    "ink_sac", "red_dye", "green_dye", "cocoa_beans", "lapis_lazuli", "purple_dye", "cyan_dye", "light_gray_dye", "gray_dye",
    "pink_dye", "lime_dye", "yellow_dye", "light_blue_dye", "magenta_dye", "orange_dye", "bone_meal",
];

const WOODS_1710: [&str; 6] = ["oak", "spruce", "birch", "jungle", "acacia", "dark_oak"];

/// A vanilla item whose name 1.7.10 gave by metadata (colours, wood kinds, stone kinds) as 26.3's name, or
/// `None` when the id and metadata are not one of those.
fn flattened(id: &str, meta: i64) -> Option<String> {
    let name = id.strip_prefix("minecraft:")?;
    let color = usize::try_from(meta).ok().filter(|m| *m < 16).map(|m| COLORS[m]);
    let wood = usize::try_from(meta).ok().filter(|m| *m < 6).map(|m| WOODS_1710[m]);
    let by = |names: &[&str]| usize::try_from(meta).ok().and_then(|m| names.get(m)).map(|n| format!("minecraft:{n}"));
    Some(match name {
        "wool" => format!("minecraft:{}_wool", color?),
        "carpet" => format!("minecraft:{}_carpet", color?),
        "stained_glass" => format!("minecraft:{}_stained_glass", color?),
        "stained_glass_pane" => format!("minecraft:{}_stained_glass_pane", color?),
        "stained_hardened_clay" => format!("minecraft:{}_terracotta", color?),
        "hardened_clay" => "minecraft:terracotta".into(),
        "dye" => by(&DYES_1710)?,
        "coal" => by(&["coal", "charcoal"])?,
        "planks" => format!("minecraft:{}_planks", wood?),
        "sapling" => format!("minecraft:{}_sapling", wood?),
        "wooden_slab" => format!("minecraft:{}_slab", wood?),
        "double_wooden_slab" => format!("minecraft:{}_planks", wood?),
        "leaves" => by(&["oak_leaves", "spruce_leaves", "birch_leaves", "jungle_leaves"])?,
        "leaves2" => by(&["acacia_leaves", "dark_oak_leaves"])?,
        "log" => by(&["oak_log", "spruce_log", "birch_log", "jungle_log"])?,
        "log2" => by(&["acacia_log", "dark_oak_log"])?,
        "stone" => by(&["stone", "granite", "polished_granite", "diorite", "polished_diorite", "andesite", "polished_andesite"])?,
        "stonebrick" => by(&["stone_bricks", "mossy_stone_bricks", "cracked_stone_bricks", "chiseled_stone_bricks"])?,
        "sandstone" => by(&["sandstone", "chiseled_sandstone", "cut_sandstone"])?,
        "quartz_block" => by(&["quartz_block", "chiseled_quartz_block", "quartz_pillar"])?,
        "sand" => by(&["sand", "red_sand"])?,
        "dirt" => by(&["dirt", "coarse_dirt", "podzol"])?,
        "cobblestone_wall" => by(&["cobblestone_wall", "mossy_cobblestone_wall"])?,
        "stone_slab" => by(&["smooth_stone_slab", "sandstone_slab", "oak_slab", "cobblestone_slab", "brick_slab", "stone_brick_slab", "nether_brick_slab", "quartz_slab"])?,
        "tallgrass" => by(&["dead_bush", "short_grass", "fern"])?,
        "double_plant" => by(&["sunflower", "lilac", "tall_grass", "large_fern", "rose_bush", "peony"])?,
        "sponge" => by(&["sponge", "wet_sponge"])?,
        "skull" => by(&["skeleton_skull", "wither_skeleton_skull", "zombie_head", "player_head", "creeper_head"])?,
        "monster_egg" => by(&["infested_stone", "infested_cobblestone", "infested_stone_bricks", "infested_mossy_stone_bricks", "infested_cracked_stone_bricks", "infested_chiseled_stone_bricks"])?,
        "fish" => by(&["cod", "salmon", "tropical_fish", "pufferfish"])?,
        "cooked_fished" => by(&["cooked_cod", "cooked_salmon"])?,
        "red_flower" => by(&["poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy"])?,
        "golden_apple" => by(&["golden_apple", "enchanted_golden_apple"])?,
        _ => return None,
    })
}

/// Whether a vanilla 1.7.10 item carries durability damage in its metadata rather than a subtype.
pub fn is_vanilla_damageable(id: &str) -> bool {
    let Some(name) = id.strip_prefix("minecraft:") else {
        return false;
    };
    matches!(
        name,
        "bow" | "flint_and_steel" | "fishing_rod" | "carrot_on_a_stick" | "shears"
    ) || ["_sword", "_pickaxe", "_axe", "_shovel", "_hoe", "_helmet", "_chestplate", "_leggings", "_boots"]
        .iter()
        .any(|s| name.ends_with(s))
}

/// Translates a 1.7.10 vanilla item `(id, meta)` into `(26.3 item id, durability damage)`.
pub fn vanilla_1710_to_263(id: &str, meta: i64) -> Option<(String, u32)> {
    if !id.starts_with("minecraft:") {
        return None;
    }
    if is_vanilla_damageable(id) {
        return Some((id.to_string(), meta.max(0) as u32));
    }
    let lookup_meta = if meta == 32767 { 0 } else { meta };
    if let Some(to) = flattened(id, lookup_meta) {
        return Some((to, 0));
    }
    if let Some((_, _, to)) = VANILLA.iter().find(|(i, m, _)| *i == id && (*m == lookup_meta || *m == -1)) {
        return Some(((*to).into(), 0));
    }
    // Metadata > 0 on a subtype item that out-of-ranged falls back to metadata 0 if known.
    if lookup_meta != 0 {
        if let Some(to) = flattened(id, 0) {
            return Some((to, 0));
        }
        if let Some((_, _, to)) = VANILLA.iter().find(|(i, m, _)| *i == id && (*m == 0 || *m == -1)) {
            return Some(((*to).into(), 0));
        }
    }
    Some((id.to_string(), 0))
}

/// Translates a 26.3 vanilla item `(id, durability_damage)` back into 1.7.10 `(id, meta)`.
pub fn vanilla_263_to_1710(id: &str, damage: u32) -> Option<(String, i32)> {
    let name = id.strip_prefix("minecraft:")?;
    // Modern dyes back to 1.7.10's `minecraft:dye` metadata.
    let dye_alias = match name {
        "black_dye" => Some(0),
        "brown_dye" => Some(3),
        "blue_dye" => Some(4),
        "white_dye" => Some(15),
        _ => DYES_1710.iter().position(|d| *d == name).map(|i| i as i32),
    };
    if let Some(meta) = dye_alias {
        return Some(("minecraft:dye".into(), meta));
    }
    for (c_idx, c) in COLORS.iter().enumerate() {
        let m = c_idx as i32;
        if name == format!("{c}_wool") {
            return Some(("minecraft:wool".into(), m));
        }
        if name == format!("{c}_carpet") {
            return Some(("minecraft:carpet".into(), m));
        }
        if name == format!("{c}_stained_glass") {
            return Some(("minecraft:stained_glass".into(), m));
        }
        if name == format!("{c}_stained_glass_pane") {
            return Some(("minecraft:stained_glass_pane".into(), m));
        }
        if name == format!("{c}_terracotta") {
            return Some(("minecraft:stained_hardened_clay".into(), m));
        }
        if name == format!("{c}_bed") {
            return Some(("minecraft:bed".into(), 0));
        }
    }
    for (w_idx, w) in WOODS_1710.iter().enumerate() {
        let m = w_idx as i32;
        if name == format!("{w}_planks") {
            return Some(("minecraft:planks".into(), m));
        }
        if name == format!("{w}_sapling") {
            return Some(("minecraft:sapling".into(), m));
        }
        if name == format!("{w}_slab") {
            return Some(("minecraft:wooden_slab".into(), m));
        }
        if name == format!("{w}_log") {
            return Some(if m < 4 { ("minecraft:log".into(), m) } else { ("minecraft:log2".into(), m - 4) });
        }
        if name == format!("{w}_leaves") {
            return Some(if m < 4 { ("minecraft:leaves".into(), m) } else { ("minecraft:leaves2".into(), m - 4) });
        }
    }
    for meta in 0..16i64 {
        for base in [
            "minecraft:coal",
            "minecraft:stone",
            "minecraft:stonebrick",
            "minecraft:sandstone",
            "minecraft:quartz_block",
            "minecraft:sand",
            "minecraft:dirt",
            "minecraft:cobblestone_wall",
            "minecraft:stone_slab",
            "minecraft:tallgrass",
            "minecraft:double_plant",
            "minecraft:sponge",
            "minecraft:skull",
            "minecraft:monster_egg",
            "minecraft:fish",
            "minecraft:cooked_fished",
            "minecraft:red_flower",
            "minecraft:golden_apple",
        ] {
            if flattened(base, meta).as_deref() == Some(id) {
                return Some((base.into(), meta as i32));
            }
        }
    }
    if let Some((old, m, _)) = VANILLA.iter().find(|(_, _, new)| *new == id) {
        return Some(((*old).into(), (*m).max(0) as i32));
    }
    if name == "terracotta" {
        return Some(("minecraft:hardened_clay".into(), 0));
    }
    let meta = if is_vanilla_damageable(id) { damage as i32 } else { 0 };
    Some((id.to_string(), meta))
}

/// Maps 1.7.10 vanilla block/item icon paths (`planks_oak`, `stonebrick`, `wood_sword`, `wool_colored_red`...) to 26.3 texture paths.
pub fn vanilla_icon_1710_to_263(kind: &str, path: &str) -> String {
    fn norm_color(c: &str) -> &str {
        if c == "silver" { "light_gray" } else { c }
    }
    if kind == "block" {
        if let Some(wood) = path.strip_prefix("planks_") {
            let w = if wood == "big_oak" { "dark_oak" } else { wood };
            return format!("{w}_planks");
        }
        if let Some(rest) = path.strip_prefix("log_") {
            let (wood, top) = match rest.strip_suffix("_top") {
                Some(w) => (w, "_top"),
                None => (rest, ""),
            };
            let w = if wood == "big_oak" { "dark_oak" } else { wood };
            return format!("{w}_log{top}");
        }
        if let Some(wood) = path.strip_prefix("leaves_") {
            let w = if wood == "big_oak" { "dark_oak" } else { wood };
            return format!("{w}_leaves");
        }
        if let Some(wood) = path.strip_prefix("sapling_") {
            let w = if wood == "roofed_oak" || wood == "big_oak" { "dark_oak" } else { wood };
            return format!("{w}_sapling");
        }
        if let Some(c) = path.strip_prefix("wool_colored_") {
            return format!("{}_wool", norm_color(c));
        }
        if let Some(c) = path.strip_prefix("hardened_clay_stained_") {
            return format!("{}_terracotta", norm_color(c));
        }
        if let Some(c) = path.strip_prefix("glass_pane_top_") {
            return format!("{}_stained_glass_pane_top", norm_color(c));
        }
        if let Some(c) = path.strip_prefix("glass_") && (COLORS.contains(&c) || c == "silver") {
            return format!("{}_stained_glass", norm_color(c));
        }
        return match path {
            "stonebrick" => "stone_bricks",
            "stonebrick_mossy" => "mossy_stone_bricks",
            "stonebrick_cracked" => "cracked_stone_bricks",
            "stonebrick_carved" => "chiseled_stone_bricks",
            "cobblestone_mossy" => "mossy_cobblestone",
            "hardened_clay" => "terracotta",
            "brick" => "bricks",
            "nether_brick" => "nether_bricks",
            "quartz_block_chiseled" => "chiseled_quartz_block",
            "quartz_block_lines" => "quartz_pillar",
            "sandstone_normal" => "sandstone",
            "sandstone_carved" => "chiseled_sandstone",
            "sandstone_smooth" => "cut_sandstone",
            "tallgrass" => "short_grass",
            "deadbush" => "dead_bush",
            "reeds" => "sugar_cane",
            "waterlily" => "lily_pad",
            "web" => "cobweb",
            "flower_rose" => "poppy",
            "flower_dandelion" => "dandelion",
            "flower_blue_orchid" => "blue_orchid",
            "flower_allium" => "allium",
            "flower_houstonia" => "azure_bluet",
            "flower_tulip_red" => "red_tulip",
            "flower_tulip_orange" => "orange_tulip",
            "flower_tulip_white" => "white_tulip",
            "flower_tulip_pink" => "pink_tulip",
            "flower_oxeye_daisy" => "oxeye_daisy",
            "noteblock" => "note_block",
            "mob_spawner" => "spawner",
            "torch_on" => "torch",
            "rail_normal" => "rail",
            "rail_golden" => "powered_rail",
            "piston_top_normal" => "piston_top",
            "grass_top" => "grass_block_top",
            "grass_side" => "grass_block_side",
            "ice_packed" => "packed_ice",
            other => other,
        }
        .to_string();
    }
    if let Some(tool) = path.strip_prefix("wood_") {
        return format!("wooden_{tool}");
    }
    if let Some(tool) = path.strip_prefix("gold_") && matches!(tool, "sword" | "pickaxe" | "axe" | "shovel" | "hoe" | "helmet" | "chestplate" | "leggings" | "boots" | "horse_armor") {
        return format!("golden_{tool}");
    }
    if let Some(c) = path.strip_prefix("dye_powder_") {
        return match norm_color(c) {
            "black" => "ink_sac".into(),
            "white" => "bone_meal".into(),
            "blue" => "lapis_lazuli".into(),
            "brown" => "cocoa_beans".into(),
            other => format!("{other}_dye"),
        };
    }
    match path {
        "reeds" => "sugar_cane",
        "melon" => "melon_slice",
        "melon_speckled" => "glistering_melon_slice",
        "fish_cod_raw" => "cod",
        "fish_cod_cooked" => "cooked_cod",
        "fish_salmon_raw" => "salmon",
        "fish_salmon_cooked" => "cooked_salmon",
        "fish_clownfish_raw" => "tropical_fish",
        "fish_pufferfish_raw" => "pufferfish",
        "porkchop_raw" => "porkchop",
        "porkchop_cooked" => "cooked_porkchop",
        "beef_raw" => "beef",
        "beef_cooked" => "cooked_beef",
        "chicken_raw" => "chicken",
        "chicken_cooked" => "cooked_chicken",
        "potato_baked" => "baked_potato",
        "potato_poisonous" => "poisonous_potato",
        "carrot_golden" => "golden_carrot",
        "apple_golden" => "golden_apple",
        "fireworks" => "firework_rocket",
        "fireworks_charge" => "firework_star",
        "slimeball" => "slime_ball",
        "seeds_wheat" => "wheat_seeds",
        "seeds_pumpkin" => "pumpkin_seeds",
        "seeds_melon" => "melon_seeds",
        "door_wood" => "oak_door",
        "door_iron" => "iron_door",
        "sign" => "oak_sign",
        "boat" => "oak_boat",
        "bed" => "red_bed",
        "book_normal" => "book",
        "book_enchanted" => "enchanted_book",
        "book_writable" => "writable_book",
        "book_written" => "written_book",
        "bucket_empty" => "bucket",
        "bucket_water" => "water_bucket",
        "bucket_lava" => "lava_bucket",
        "bucket_milk" => "milk_bucket",
        "minecart_normal" => "minecart",
        "minecart_chest" => "chest_minecart",
        "minecart_furnace" => "furnace_minecart",
        "minecart_tnt" => "tnt_minecart",
        "minecart_hopper" => "hopper_minecart",
        other => other,
    }
    .to_string()
}

/// Expands a `[id, meta, ...]` stack entry into one or more 26.3 item ids (expanding wildcard `32767` across subtypes).
fn expand_stack_ids(
    entry: &Value,
    ids: &BTreeMap<(String, i64), String>,
    all_variants: &BTreeMap<String, Vec<String>>,
) -> Vec<String> {
    let Some(id) = entry.get(0).and_then(Value::as_str) else {
        return Vec::new();
    };
    let meta = entry.get(1).and_then(Value::as_i64).unwrap_or(0);
    if id.starts_with("minecraft:") {
        if meta == 32767 {
            let mut out = Vec::new();
            for m in 0..16 {
                if let Some(to) = flattened(id, m)
                    && !out.contains(&to)
                {
                    out.push(to);
                }
            }
            if !out.is_empty() {
                return out;
            }
        }
        let lookup = if meta == 32767 { 0 } else { meta };
        if let Some(to) = flattened(id, lookup) {
            return vec![to];
        }
        if let Some((_, _, to)) = VANILLA.iter().find(|(i, m, _)| *i == id && (*m == lookup || *m == -1)) {
            return vec![(*to).into()];
        }
        return if meta == 0 || meta == 32767 || is_vanilla_damageable(id) {
            vec![id.to_string()]
        } else {
            Vec::new()
        };
    }
    if meta == 32767
        && let Some(variants) = all_variants.get(id)
        && !variants.is_empty()
    {
        return variants.clone();
    }
    ids.get(&(id.to_string(), meta))
        .cloned()
        .or_else(|| if meta == 32767 { ids.get(&(id.to_string(), 0)).cloned() } else { None })
        .into_iter()
        .collect()
}

/// The single id a recipe output or loot drop names, in 26.3's names.
fn recipe_id(entry: &Value, ids: &BTreeMap<(String, i64), String>) -> Option<String> {
    let id = entry.get(0)?.as_str()?;
    let meta = entry.get(1).and_then(Value::as_i64).unwrap_or(0);
    if id.starts_with("minecraft:") {
        let lookup = if meta == 32767 { 0 } else { meta };
        if let Some(to) = flattened(id, lookup) {
            return Some(to);
        }
        if let Some((_, _, to)) = VANILLA.iter().find(|(i, m, _)| *i == id && (*m == lookup || *m == -1)) {
            return Some((*to).into());
        }
        return (meta == 0 || meta == 32767 || is_vanilla_damageable(id)).then(|| id.to_string());
    }
    let key = |m| ids.get(&(id.to_string(), m)).cloned();
    key(meta).or_else(|| if meta == 32767 { key(0) } else { None })
}

/// Resolves a recipe input cell (`[id, meta]`, `{"ore": name}`, or `{"any": [...]}`) into a 26.3 ingredient (`"id"`, `"#c:..."`, or `["id", ...]`),
/// along with any direct mod namespace referenced by the input.
fn recipe_ingredient(
    cell: &Value,
    ids: &BTreeMap<(String, i64), String>,
    all_variants: &BTreeMap<String, Vec<String>>,
    ore_tags: &BTreeMap<String, String>,
    mods: &BTreeMap<String, Mod>,
) -> Option<(Value, Option<String>)> {
    if let Some(ore) = cell.get("ore").and_then(Value::as_str) {
        let tag = ore_tags.get(ore)?;
        return Some((json!(tag), None));
    }
    let list = if let Some(any) = cell.get("any").and_then(Value::as_array) {
        let mut out = Vec::new();
        for item in any {
            for id in expand_stack_ids(item, ids, all_variants) {
                if !out.contains(&id) {
                    out.push(id);
                }
            }
        }
        out
    } else {
        expand_stack_ids(cell, ids, all_variants)
    };
    if list.is_empty() {
        return None;
    }
    let mod_ns = list.iter().find_map(|id| {
        let (ns, _) = id.split_once(':')?;
        (ns != "minecraft" && mods.contains_key(ns)).then(|| ns.to_string())
    });
    let value = if list.len() == 1 {
        json!(list.into_iter().next().unwrap())
    } else {
        json!(list)
    };
    Some((value, mod_ns))
}

/// A recipe as a 26.3 recipe file: its namespace, its base file name and the JSON.
fn recipe_file(
    recipe: &Value,
    ids: &BTreeMap<(String, i64), String>,
    all_variants: &BTreeMap<String, Vec<String>>,
    ore_tags: &BTreeMap<String, String>,
    mods: &BTreeMap<String, Mod>,
) -> Option<(String, String, Value)> {
    let out = recipe_id(&recipe["out"], ids)?;
    let count = recipe["out"][2].as_i64().unwrap_or(1).max(1);
    let (out_ns, out_path) = out.split_once(':')?;
    let result = json!({"id": out, "count": count});
    let kind = recipe["kind"].as_str()?;
    let inputs = recipe["in"].as_array()?;
    match kind {
        "smelting" => {
            let (ingredient, in_mod_ns) = recipe_ingredient(inputs.first()?, ids, all_variants, ore_tags, mods)?;
            let target_ns = if out_ns != "minecraft" {
                out_ns.to_string()
            } else {
                in_mod_ns?
            };
            let xp = recipe["xp"].as_f64().filter(|x| x.is_finite() && *x > 0.0).unwrap_or(0.1);
            Some((
                target_ns,
                format!("{out_path}_smelting"),
                json!({"type": "minecraft:smelting", "ingredient": ingredient,
                       "result": {"id": out}, "experience": xp, "cookingtime": 200}),
            ))
        }
        "shapeless" => {
            let mut ingredients = Vec::new();
            let mut first_mod_ns = None;
            for i in inputs.iter().filter(|i| !i.is_null()) {
                let (ing, mns) = recipe_ingredient(i, ids, all_variants, ore_tags, mods)?;
                if first_mod_ns.is_none() {
                    first_mod_ns = mns;
                }
                ingredients.push(ing);
            }
            if ingredients.is_empty() {
                return None;
            }
            let target_ns = if out_ns != "minecraft" {
                out_ns.to_string()
            } else {
                first_mod_ns?
            };
            Some((
                target_ns,
                out_path.into(),
                json!({"type": "minecraft:crafting_shapeless", "ingredients": ingredients, "result": result}),
            ))
        }
        "shaped" => {
            let (w, h) = (recipe["w"].as_u64()? as usize, recipe["h"].as_u64()? as usize);
            if w == 0 || h == 0 || inputs.len() != w * h {
                return None;
            }
            let mut key = serde_json::Map::new();
            let mut letters: BTreeMap<String, char> = BTreeMap::new();
            let mut pattern = Vec::new();
            let mut first_mod_ns = None;
            for row in 0..h {
                let mut line = String::new();
                for col in 0..w {
                    let cell = &inputs[row * w + col];
                    if cell.is_null() {
                        line.push(' ');
                        continue;
                    }
                    let (ing, mns) = recipe_ingredient(cell, ids, all_variants, ore_tags, mods)?;
                    if first_mod_ns.is_none() {
                        first_mod_ns = mns;
                    }
                    let sig = ing.to_string();
                    let next = (b'A' + letters.len() as u8) as char;
                    let letter = *letters.entry(sig).or_insert(next);
                    key.insert(letter.to_string(), ing);
                    line.push(letter);
                }
                pattern.push(line);
            }
            if key.is_empty() {
                return None;
            }
            let target_ns = if out_ns != "minecraft" {
                out_ns.to_string()
            } else {
                first_mod_ns?
            };
            Some((
                target_ns,
                out_path.into(),
                json!({"type": "minecraft:crafting_shaped", "pattern": pattern, "key": key, "result": result}),
            ))
        }
        _ => None,
    }
}

/// One namespace's files before they are written.
struct Mod {
    files: BTreeMap<String, Vec<u8>>,
    names: BTreeMap<String, String>,
    lang: Option<BTreeMap<String, String>>,
    namespaces: BTreeSet<String>,
}

impl Mod {
    fn new(ns: &str) -> Self {
        let mut namespaces = BTreeSet::new();
        namespaces.insert(ns.to_string());
        Mod { files: BTreeMap::new(), names: BTreeMap::new(), lang: None, namespaces }
    }

    fn lang(&mut self, jars: &mut Jars, ns: &str) -> &BTreeMap<String, String> {
        self.lang.get_or_insert_with(|| jars.lang(ns))
    }

    fn write(&mut self, path: &str, value: &Value) {
        self.files.insert(path.into(), serde_json::to_vec_pretty(value).unwrap_or_default());
    }

    /// Copies a texture from the jars (`textures/blocks/` or `textures/items/`) to the mod's
    /// `textures/block/` or `textures/item/`; returns its 26.3 reference.
    fn texture(&mut self, jars: &mut Jars, ns: &str, path: &str, kind: &str, built: &mut Built) -> String {
        if ns == "minecraft" {
            return format!("minecraft:{kind}/{}", vanilla_icon_1710_to_263(kind, path));
        }
        let old = if kind == "block" { "blocks" } else { "items" };
        // The resource path is lowercase letters, digits and `_ - . /`; the jar's file keeps its own name.
        let clean: String = path.to_lowercase().chars().map(|c| if c.is_ascii_alphanumeric() || "_-./".contains(c) { c } else { '_' }).collect();
        // An icon given as a resource path (`textures/items/mugAle_mug`) is the name under the sheet.
        let jar_path = path.strip_prefix(&format!("textures/{old}/")).unwrap_or(path);
        let clean = clean.strip_prefix(&format!("textures/{old}/")).unwrap_or(&clean).to_string();
        let path = clean.as_str();
        let target = format!("assets/{ns}/textures/{kind}/{path}.png");
        if !self.files.contains_key(&target) {
            // A connected texture's generated name (`gate_511`) is its base's texture.
            let base = jar_path.rsplit_once('_').filter(|(_, n)| !n.is_empty() && n.chars().all(|c| c.is_ascii_digit())).map(|(b, _)| b);
            // An item's icon can be on the blocks sheet (a block item's), and a connected texture's base can be `<name>_base`.
            let found = jars
                .read(&format!("assets/{ns}/textures/{old}/{jar_path}.png"))
                .or_else(|| (kind == "item").then(|| jars.read(&format!("assets/{ns}/textures/blocks/{jar_path}.png"))).flatten())
                .or_else(|| base.and_then(|b| jars.read(&format!("assets/{ns}/textures/{old}/{b}.png"))))
                .or_else(|| base.and_then(|b| jars.read(&format!("assets/{ns}/textures/{old}/{b}_base.png"))))
                .or_else(|| drink_in_vessel(jars, ns, old, jar_path));
            match found {
                Some(bytes) => {
                    self.files.insert(target, bytes);
                    if let Some(mcmeta) = jars.read(&format!("assets/{ns}/textures/{old}/{jar_path}.png.mcmeta")) {
                        self.files.insert(format!("assets/{ns}/textures/{kind}/{path}.png.mcmeta"), mcmeta);
                    }
                }
                None => {
                    built.missing_textures += 1;
                    // An item whose icon is made while the game runs (a mug of a liquid in a vessel) shows the stick.
                    if kind == "item" {
                        return "minecraft:item/stick".to_string();
                    }
                }
            }
        }
        self.namespaces.insert(ns.to_string());
        format!("{ns}:{kind}/{path}")
    }

    fn finish(mut self, dir: &Path, ns: &str) -> Result<(), String> {
        let lang = serde_json::to_vec_pretty(&self.names).unwrap_or_default();
        self.files.insert(format!("assets/{ns}/lang/en_us.json"), lang);
        let extra: Vec<String> = self.namespaces.iter().filter(|n| *n != ns).map(|n| format!("{n:?}")).collect();
        let manifest = format!(
            "id = \"{ns}\"\nname = \"{ns} (1.7.10)\"\nversion = \"0.1.0\"\ndescription = \"Blocks and items of a 1.7.10 mod, carried by the Java bridge\"\napi = \"0.2\"\nside = \"both\"\ncapabilities = [\"registries\"]\nnamespaces = [{}]\n",
            extra.join(", ")
        );
        self.files.insert("horizon-mod.toml".into(), manifest.into_bytes());
        for (path, bytes) in &self.files {
            let at = dir.join(path);
            if let Some(parent) = at.parent() {
                std::fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
            }
            std::fs::write(&at, bytes).map_err(|e| format!("{}: {e}", at.display()))?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_made_valid() {
        assert_eq!(split("Eln:Eln.ghostBlock"), ("eln".into(), "ghost_block".into()));
        assert_eq!(split("lotr:tile.oreCopper"), ("lotr".into(), "ore_copper".into()));
        assert_eq!(split("lotr:item.sword-Gondor"), ("lotr".into(), "sword_gondor".into()));
    }

    #[test]
    fn vanilla_1710_and_263_round_trip() {
        assert_eq!(vanilla_1710_to_263("minecraft:planks", 1), Some(("minecraft:spruce_planks".into(), 0)));
        assert_eq!(vanilla_263_to_1710("minecraft:spruce_planks", 0), Some(("minecraft:planks".into(), 1)));
        assert_eq!(vanilla_1710_to_263("minecraft:coal", 1), Some(("minecraft:charcoal".into(), 0)));
        assert_eq!(vanilla_263_to_1710("minecraft:charcoal", 0), Some(("minecraft:coal".into(), 1)));
        assert_eq!(vanilla_1710_to_263("minecraft:dye", 4), Some(("minecraft:lapis_lazuli".into(), 0)));
        assert_eq!(vanilla_263_to_1710("minecraft:lapis_lazuli", 0), Some(("minecraft:dye".into(), 4)));
        assert_eq!(vanilla_1710_to_263("minecraft:iron_sword", 42), Some(("minecraft:iron_sword".into(), 42)));
        assert_eq!(vanilla_263_to_1710("minecraft:iron_sword", 42), Some(("minecraft:iron_sword".into(), 42)));
        assert_eq!(vanilla_icon_1710_to_263("block", "planks_big_oak"), "dark_oak_planks");
        assert_eq!(vanilla_icon_1710_to_263("block", "wool_colored_silver"), "light_gray_wool");
        assert_eq!(vanilla_icon_1710_to_263("item", "wood_pickaxe"), "wooden_pickaxe");
    }

    #[test]
    fn build_covers_oredict_wildcards_dedup_recipes_and_non_cube_blocks() {
        let dir = std::env::temp_dir().join(format!("horizon-content1710-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let sample = json!({
            "blocks": [
                {
                    "id": "demo:tile.planks", "render": 0, "full": true, "opaque": true, "sound": "wood",
                    "metas": [
                        {"meta": 0, "faces": ["planks_oak","planks_oak","planks_oak","planks_oak","planks_oak","planks_oak"], "also": [0], "name": "Shire Planks"},
                        {"meta": 1, "faces": ["planks_spruce","planks_spruce","planks_spruce","planks_spruce","planks_spruce","planks_spruce"], "also": [1], "name": "Mallorn Planks"}
                    ]
                },
                {
                    "id": "demo:tile.oreIron", "render": 0, "full": true, "opaque": true, "sound": "stone",
                    "metas": [{"meta": 0, "faces": ["iron_ore","iron_ore","iron_ore","iron_ore","iron_ore","iron_ore"], "also": [0]}]
                },
                {
                    "id": "demo:tile.ladder", "render": 8, "full": false, "opaque": false, "sound": "ladder",
                    "metas": [{"meta": 0, "faces": ["ladder","ladder","ladder","ladder","ladder","ladder"], "also": [0,1,2,3,4,5]}]
                },
                {
                    "id": "demo:tile.rail", "render": 9, "full": false, "opaque": false, "sound": "metal",
                    "metas": [{"meta": 0, "faces": ["rail_normal","rail_normal","rail_normal","rail_normal","rail_normal","rail_normal"], "also": [0,1,2,3]}]
                },
                {
                    "id": "demo:tile.acid", "render": 4, "fluid": true, "full": false, "opaque": false,
                    "metas": [{"meta": 0, "faces": [null,null,null,null,null,null], "also": [0,1,2,3,4,5,6,7]}]
                },
                {
                    "id": "demo:tile.chest", "render": 22, "full": false, "opaque": false, "sound": "wood",
                    "metas": [{"meta": 0, "faces": [null,null,null,null,null,null], "also": [0,2,3,4,5]}]
                }
            ],
            "items": [
                {
                    "id": "demo:item.blade", "damage": 250, "max": 1,
                    "metas": [{"meta": 0, "icon": "wood_sword", "name": "Demo Blade"}]
                },
                {
                    "id": "demo:item.ingot", "max": 64,
                    "metas": [{"meta": 0, "icon": "iron_ingot", "name": "Demo Ingot"}]
                }
            ],
            "oredict": {
                "plankWood": [["minecraft:planks", 32767, 1], ["demo:tile.planks", 32767, 1]]
            },
            "recipes": [
                {"kind": "shaped", "w": 1, "h": 2, "in": [{"ore": "plankWood"}, ["minecraft:stick", 0, 1]], "out": ["demo:item.blade", 0, 1]},
                {"kind": "shapeless", "w": 0, "h": 0, "in": [["demo:tile.planks", 32767, 1]], "out": ["demo:item.ingot", 0, 1]},
                {"kind": "shapeless", "w": 0, "h": 0, "in": [["demo:tile.oreIron", 0, 1]], "out": ["demo:item.ingot", 0, 2]},
                {"kind": "smelting", "in": [["demo:tile.oreIron", 0, 1]], "out": ["minecraft:iron_ingot", 0, 1], "xp": 0.7}
            ],
            "biomes": [],
            "entities": []
        });
        let built = build(&sample.to_string(), &[], &dir).expect("content builds");
        assert!(built.damageable.contains("demo:blade"));
        // All 4 recipes survive: OreDict recipe, wildcard recipe, deduplicated second ingot recipe, and mod->vanilla smelting.
        assert_eq!(built.recipes, 4);
        let mod_dir = dir.join("demo");
        assert!(mod_dir.join("data/c/tags/item/oredict_plank_wood.json").is_file());
        assert!(mod_dir.join("data/minecraft/tags/item/planks.json").is_file());
        assert!(mod_dir.join("data/minecraft/tags/block/climbable.json").is_file());
        assert!(mod_dir.join("data/demo/recipe/ingot.json").is_file());
        assert!(mod_dir.join("data/demo/recipe/ingot_2.json").is_file());
        assert!(mod_dir.join("data/demo/recipe/iron_ingot_smelting.json").is_file());
        assert!(mod_dir.join("data/demo/horizon/block/acid.json").is_file());
        assert!(mod_dir.join("data/demo/horizon/block/chest.json").is_file());
        let manifest = horizon_mod_package::Manifest::parse(&std::fs::read_to_string(mod_dir.join("horizon-mod.toml")).unwrap()).unwrap();
        horizon_mod_package::Content::read(&mod_dir, &manifest).expect("generated 1.7.10 content passes content fence");
        let _ = std::fs::remove_dir_all(&dir);
    }
}

/// The post and the arm (towards north) of a connecting block, as boxes in 16ths: from x y z, to x y z.
fn connect_boxes(kind: &str) -> (Vec<[f64; 6]>, Vec<[f64; 6]>) {
    match kind {
        "pane" => (vec![[7.0, 0.0, 7.0, 9.0, 16.0, 9.0]], vec![[7.0, 0.0, 0.0, 9.0, 16.0, 7.0]]),
        "cable" => (vec![[6.0, 6.0, 6.0, 10.0, 10.0, 10.0]], vec![[6.0, 6.0, 0.0, 10.0, 10.0, 6.0]]),
        "wall" => (vec![[4.0, 0.0, 4.0, 12.0, 16.0, 12.0]], vec![[5.0, 0.0, 0.0, 11.0, 14.0, 8.0]]),
        _ => (
            vec![[6.0, 0.0, 6.0, 10.0, 16.0, 10.0]],
            vec![[7.0, 6.0, 0.0, 9.0, 9.0, 6.0], [7.0, 12.0, 0.0, 9.0, 15.0, 6.0]],
        ),
    }
}

/// A model of boxes, all faces drawn with the block's first texture.
fn boxes_model(textures: &serde_json::Map<String, Value>, boxes: &[[f64; 6]]) -> Value {
    let texture = textures.get("north").or_else(|| textures.get("down")).cloned().unwrap_or(json!("minecraft:block/stone"));
    let mut faces = serde_json::Map::new();
    for k in ["down", "up", "north", "south", "west", "east"] {
        faces.insert(k.into(), json!({"texture": "#t"}));
    }
    let elements: Vec<Value> = boxes.iter().map(|b| json!({"from": [b[0], b[1], b[2]], "to": [b[3], b[4], b[5]], "faces": faces})).collect();
    json!({"parent": "minecraft:block/block", "textures": {"t": texture.clone(), "particle": texture}, "elements": elements})
}

/// The post alone, or (`inventory`) the post with an arm north and south, for the item.
fn connect_model(kind: &str, textures: &serde_json::Map<String, Value>, inventory: bool) -> Value {
    let (post, arm) = connect_boxes(kind);
    let mut all = post;
    if inventory {
        for b in &arm {
            all.push(*b);
            all.push([b[0], b[1], 16.0 - b[5], b[3], b[4], 16.0 - b[2]]);
        }
    }
    boxes_model(textures, &all)
}

/// One arm, towards north.
fn connect_side(kind: &str, textures: &serde_json::Map<String, Value>) -> Value {
    boxes_model(textures, &connect_boxes(kind).1)
}

/// An icon made while LOTR runs: a drink in its vessel (`mugAle_goblet`): `drink_<vessel>.png` has the liquid's place
/// marked in magenta, and `<drink>_liquid.png` is the liquid's texture, put in that place pixel by pixel.
fn drink_in_vessel(jars: &mut Jars, ns: &str, sheet: &str, name: &str) -> Option<Vec<u8>> {
    let (drink, vessel) = name.rsplit_once('_')?;
    let vessel = jars.read(&format!("assets/{ns}/textures/{sheet}/drink_{vessel}.png"))?;
    let liquid = jars.read(&format!("assets/{ns}/textures/{sheet}/{drink}_liquid.png"))?;
    let (w, h, mut base) = decode_rgba(&vessel)?;
    let (lw, lh, tile) = decode_rgba(&liquid)?;
    for y in 0..h {
        for x in 0..w {
            let i = (y * w + x) * 4;
            let [r, g, b, a] = [base[i], base[i + 1], base[i + 2], base[i + 3]];
            if a > 0 && r > 180 && b > 180 && g < 90 {
                let j = ((y % lh) * lw + (x % lw)) * 4;
                base[i..i + 4].copy_from_slice(&tile[j..j + 4]);
            }
        }
    }
    let mut out = Vec::new();
    let mut encoder = png::Encoder::new(&mut out, w as u32, h as u32);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    encoder.write_header().ok()?.write_image_data(&base).ok()?;
    Some(out)
}

/// A PNG as 8-bit RGBA: width, height, pixels.
fn decode_rgba(bytes: &[u8]) -> Option<(usize, usize, Vec<u8>)> {
    let mut decoder = png::Decoder::new(std::io::Cursor::new(bytes));
    decoder.set_transformations(png::Transformations::EXPAND | png::Transformations::STRIP_16);
    let mut reader = decoder.read_info().ok()?;
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    let (w, h) = (info.width as usize, info.height as usize);
    let data = &buf[..info.buffer_size()];
    let rgba = match info.color_type {
        png::ColorType::Rgba => data.to_vec(),
        png::ColorType::Rgb => data.chunks(3).flat_map(|p| [p[0], p[1], p[2], 255]).collect(),
        png::ColorType::GrayscaleAlpha => data.chunks(2).flat_map(|p| [p[0], p[0], p[0], p[1]]).collect(),
        png::ColorType::Grayscale => data.iter().flat_map(|&p| [p, p, p, 255]).collect(),
        png::ColorType::Indexed => return None,
    };
    Some((w, h, rgba))
}
