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
    /// Entity type to the egg item of the mod's own that spawns it (what picking one gives).
    pub eggs: BTreeMap<String, String>,
    /// The connecting blocks (fences, panes, walls, cables): block id to its kind.
    pub joins: BTreeMap<String, String>,
    /// The mods' full cubes, which the connecting blocks join.
    pub solids: Vec<String>,
    /// The registry names of blocks that have no item of their own and drop what their code makes of them (a mug's drink).
    pub tiled: Vec<String>,
    /// A door's registry name to its native-style block (any wood of a mod's own doors).
    pub doors: std::collections::BTreeMap<String, String>,
    /// A bed's registry name to its native bed block.
    pub beds: std::collections::BTreeMap<String, String>,
    /// A block that is drawn on down into the water under it (a reed) to its block for over water.
    pub waters: std::collections::BTreeMap<String, String>,
    /// A reed's block to its block for the top of a stack (nothing of its kind above it: the cattail heads).
    pub tops: std::collections::BTreeMap<String, String>,
    /// A bow's item to its draw ticks and arrow damage factor.
    pub bows: std::collections::BTreeMap<String, (f64, f64)>,
    /// The bows of `bows` that are crossbows.
    pub crossbows: BTreeSet<String>,
    /// The mods' crossbow bolts (what their crossbows load).
    pub bolts: BTreeSet<String>,
    /// The mods' arrows by namespace (put in `#minecraft:arrows`: bows shoot them).
    pub arrows: BTreeMap<String, Vec<String>>,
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
    /// Entity type to the egg item of the mod's own that spawns it (what picking one gives).
    pub eggs: BTreeMap<String, String>,
    /// The connecting blocks: block id to its kind (`fence`, `pane`, `wall`, `cable`).
    pub joins: BTreeMap<String, String>,
    /// The mods' full cubes.
    pub solids: std::collections::HashSet<String>,
    /// The registry names of blocks whose drops the runtime makes (no item of their own).
    pub tiled: std::collections::HashSet<String>,
    pub doors: std::collections::HashMap<String, String>,
    /// A bed's registry name to its native bed block (`facing`, `part`).
    pub beds: std::collections::HashMap<String, String>,
    /// A reed's block to its block for over water (its stalk drawn on down into the water).
    pub waters: std::collections::HashMap<String, String>,
    /// A reed's block to its block for the top of a stack.
    pub tops: std::collections::HashMap<String, String>,
    /// A bow's item to its draw ticks and arrow damage factor.
    pub bows: std::collections::HashMap<String, (f64, f64)>,
    /// The bows that are crossbows.
    pub crossbows: std::collections::HashSet<String>,
    /// The mods' crossbow bolts.
    pub bolts: std::collections::HashSet<String>,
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
        let joins = v["joins"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e.as_str()?.to_string()))).collect())
            .unwrap_or_default();
        let solids = v["solids"].as_array().map(|a| a.iter().filter_map(|e| e.as_str().map(str::to_string)).collect()).unwrap_or_default();
        let tiled = v["tiled"].as_array().map(|a| a.iter().filter_map(|e| e.as_str().map(str::to_string)).collect()).unwrap_or_default();
        let doors = v["doors"].as_object().map(|o| o.iter().filter_map(|(k, e)| e.as_str().map(|e| (k.clone(), e.to_string()))).collect()).unwrap_or_default();
        let beds = v["beds"].as_object().map(|o| o.iter().filter_map(|(k, e)| e.as_str().map(|e| (k.clone(), e.to_string()))).collect()).unwrap_or_default();
        let waters = v["waters"].as_object().map(|o| o.iter().filter_map(|(k, e)| e.as_str().map(|e| (k.clone(), e.to_string()))).collect()).unwrap_or_default();
        let tops = v["tops"].as_object().map(|o| o.iter().filter_map(|(k, e)| e.as_str().map(|e| (k.clone(), e.to_string()))).collect()).unwrap_or_default();
        let bows = v["bows"]
            .as_object()
            .map(|o| {
                o.iter()
                    .filter_map(|(k, e)| Some((k.clone(), (e.get(0)?.as_f64()?, e.get(1)?.as_f64()?))))
                    .collect()
            })
            .unwrap_or_default();
        let set = |key: &str| -> std::collections::HashSet<String> {
            v[key].as_array().into_iter().flatten().filter_map(|e| e.as_str().map(str::to_string)).collect()
        };
        let (crossbows, bolts) = (set("crossbows"), set("bolts"));
        let eggs = v["eggs"].as_object().map(|o| o.iter().filter_map(|(k, e)| Some((k.clone(), e.as_str()?.to_string()))).collect()).unwrap_or_default();
        Some(Mapping { forward, reverse, items, dimensions, biomes, tints, entities, joins, solids, tiled, doors, beds, waters, tops, bows, crossbows, bolts, eggs })
    }
}

/// The version of what this module writes: bump it when the content changes.
const FORMAT: u32 = 70;

/// The stamp of a set of jars (and the platform jar): names, sizes, modification times, [`FORMAT`].
pub fn stamp(jars: &[PathBuf], platform: &Path) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    FORMAT.hash(&mut hasher);
    "1.7.10".hash(&mut hasher);
    let mut all = jars.to_vec();
    all.sort();
    all.extend(resource_packs(jars));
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
        *VANILLA_JAR.lock().unwrap_or_else(|e| e.into_inner()) = Some(config.install.join("versions").join("1.7.10.jar"));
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
                // In the create screen's world types (the `normal` tag its button cycles through, as superflat and amplified are).
                let tag = dir.join("data/minecraft/tags/worldgen/world_preset/normal.json");
                let mut values: Vec<Value> = std::fs::read_to_string(&tag)
                    .ok()
                    .and_then(|t| serde_json::from_str::<Value>(&t).ok())
                    .and_then(|v| v["values"].as_array().cloned())
                    .unwrap_or_default();
                values.push(json!(format!("{mod_ns}:{path}")));
                if let Some(parent) = tag.parent() {
                    let _ = std::fs::create_dir_all(parent);
                }
                let _ = std::fs::write(&tag, json!({"replace": false, "values": values}).to_string());
                // The button's label.
                let lang = dir.join(format!("assets/{mod_ns}/lang/en_us.json"));
                if let Some(mut names) = std::fs::read_to_string(&lang).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) {
                    names[format!("generator.{mod_ns}.{path}")] = json!(name);
                    let _ = std::fs::write(&lang, serde_json::to_vec_pretty(&names).unwrap_or_default());
                }
            }
        }
        // The items the mods' own code draws (a spawner with its creature in it): as it draws them.
        match drawn_items(&mut runtime, &built, cache) {
            Ok(n) => log(format!("1.7.10 mods: {n} item(s) drawn as their mods' own code does")),
            Err(e) => log(format!("1.7.10 mods: the items their mods' own code draws have their icons: {e}")),
        }
        let mapping = json!({"forward": built.forward, "reverse": built.reverse, "items": built.item_ids, "dimensions": dimensions, "biomes": built.biomes, "tints": built.tints, "entities": built.entities, "eggs": built.eggs, "joins": built.joins, "solids": built.solids, "tiled": built.tiled, "doors": built.doors, "beds": built.beds, "waters": built.waters, "tops": built.tops, "bows": built.bows, "crossbows": built.crossbows, "bolts": built.bolts});
        std::fs::write(cache.join("mapping.json"), mapping.to_string()).map_err(|e| format!("mapping: {e}"))?;
        std::fs::write(cache.join("stamp"), &now).map_err(|e| format!("stamp: {e}"))?;
        Ok(built.mods)
    });
    match made {
        // The game starts one of its own, as with content from the cache: what hundreds of mods' renderers, run one
        // after another outside any world, left behind in this one's client is not played with.
        Ok(folders) => {
            runtime.stop();
            Ok((folders, None))
        }
        Err(e) => {
            runtime.stop();
            Err(e)
        }
    }
}

/// The file of the items drawn by the mods' own code, in the content's folder: a line each, the item, a tab, its polygons
/// (`horizon_client::item_render::add_drawn_item_models`).
pub const DRAWN: &str = "drawn_items.txt";
/// The sprites of its sheets: this, and the sheet's number.
pub const DRAWN_SPRITE: &str = "item/drawn1710_";

/// Has the runtime draw the items only a mod's own code draws (`Items1710`), puts their textures in the last content mod and
/// their polygons in [`DRAWN`], and empties the definitions of those items, whose place the polygons take. The number of items.
fn drawn_items(runtime: &mut crate::forge1710::Runtime1710, built: &Built, cache: &Path) -> Result<usize, String> {
    use crate::wire::Value::Str;
    let folder = cache.join("drawn");
    let _ = std::fs::remove_dir_all(&folder);
    runtime.call_with("itemModels", &[Str(folder.display().to_string())])?;
    let text = std::fs::read_to_string(folder.join("models.txt")).map_err(|e| e.to_string())?;
    let home = built.mods.last().ok_or("no content mod")?;
    let ns = home.file_name().and_then(|n| n.to_str()).ok_or("no content mod")?.to_string();
    let textures = home.join(format!("assets/{ns}/textures/item"));
    std::fs::create_dir_all(&textures).map_err(|e| e.to_string())?;
    for sheet in 0.. {
        let from = folder.join(format!("{sheet}.png"));
        if !from.is_file() {
            break;
        }
        std::fs::copy(&from, textures.join(format!("drawn1710_{sheet}.png"))).map_err(|e| e.to_string())?;
    }
    let mut out = format!("{ns}\n");
    let mut items = Vec::new();
    for line in text.lines() {
        let Some((key, polygons)) = line.split_once('\t') else { continue };
        let Some(item) = built.item_ids.get(key).or_else(|| built.reverse.get(key)) else { continue };
        out.push_str(item);
        out.push('\t');
        out.push_str(polygons);
        out.push('\n');
        items.push(item.clone());
    }
    std::fs::write(cache.join(DRAWN), out).map_err(|e| e.to_string())?;
    let mods = cache.join("mods");
    for item in &items {
        let Some((ins, path)) = item.split_once(':') else { continue };
        let at = mods.join(ins).join(format!("assets/{ins}/items/{path}.json"));
        std::fs::write(&at, r#"{"model":{"type":"minecraft:empty"}}"#).map_err(|e| format!("{}: {e}", at.display()))?;
    }
    let _ = std::fs::remove_dir_all(&folder);
    Ok(items.len())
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

/// 1.7.10 resource packs (zips or folders) in `resourcepacks-java-1.7.10/` beside the mods' folder: their files take the
/// jars' place (a pack's textures for the mods' blocks and items), the packs in name order, the first winning.
fn resource_packs(jars: &[PathBuf]) -> Vec<PathBuf> {
    let Some(dir) = jars.first().and_then(|j| j.parent()).and_then(Path::parent).map(|g| g.join("resourcepacks-java-1.7.10")) else {
        return Vec::new();
    };
    let mut packs: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir() || p.extension().is_some_and(|e| e.eq_ignore_ascii_case("zip")))
        .collect();
    packs.sort();
    packs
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
        // The resource packs first: what they have is read instead of the jars' (a folder's files by their own path).
        let packs = resource_packs(paths);
        for pack in packs.iter().filter(|p| p.is_dir()) {
            let mut stack = vec![pack.clone()];
            while let Some(dir) = stack.pop() {
                for entry in std::fs::read_dir(&dir).into_iter().flatten().flatten() {
                    let path = entry.path();
                    if path.is_dir() {
                        stack.push(path);
                    } else if let Ok(rel) = path.strip_prefix(pack) {
                        let name = rel.to_string_lossy().replace('\\', "/");
                        files.entry(name.to_lowercase()).or_insert((usize::MAX, path.to_string_lossy().into_owned()));
                    }
                }
            }
        }
        let zips: Vec<PathBuf> = packs.into_iter().filter(|p| !p.is_dir()).chain(paths.iter().cloned()).collect();
        for path in &zips {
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
        if at == usize::MAX {
            return std::fs::read(real).ok();
        }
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

/// 1.7.10's vanilla texture names under the names this game has them by (`planks_oak` is `oak_planks`).
fn modern_texture(path: &str) -> String {
    const COLOURS: [&str; 16] = ["white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "silver", "cyan", "purple", "blue", "brown", "green", "red", "black"];
    let colour = |name: &'static str| -> &'static str { if name == "silver" { "light_gray" } else { name } };
    for c in COLOURS {
        if path == format!("hardened_clay_stained_{c}") {
            return format!("{}_terracotta", colour(c));
        }
        if path == format!("wool_colored_{c}") {
            return format!("{}_wool", colour(c));
        }
        if path == format!("glass_{c}") {
            return format!("{}_stained_glass", colour(c));
        }
    }
    let wood = |w: &str| if w == "big_oak" { "dark_oak".to_string() } else { w.to_string() };
    for (old, new) in [("planks_", "_planks"), ("log_", "_log"), ("leaves_", "_leaves"), ("sapling_", "_sapling")] {
        if let Some(rest) = path.strip_prefix(old) {
            if !rest.contains('_') || rest == "big_oak" {
                return format!("{}{new}", wood(rest));
            }
        }
    }
    match path {
        "hardened_clay" => "terracotta",
        "stonebrick" => "stone_bricks",
        "brick" => "bricks",
        "grass_side" => "grass_block_side",
        "grass_top" => "grass_block_top",
        "sandstone_normal" => "sandstone",
        "sandstone_top" | "sandstone_bottom" => path,
        "stone_slab_top" => "smooth_stone",
        "stone_slab_side" => "smooth_stone_slab_side",
        "tallgrass" => "short_grass",
        "web" => "cobweb",
        "dirt_podzol_top" => "podzol_top",
        "dirt_podzol_side" => "podzol_side",
        "mycelium_top" => "mycelium_top",
        "netherrack" | "nether_brick" => path,
        "quartz_block_side" => "quartz_block_side",
        "end_stone" => "end_stone",
        "noteblock" => "note_block",
        "melon_side" | "melon_top" => path,
        "hay_block_side" | "hay_block_top" => path,
        "iron_ingot" | "gold_ingot" => path,
        "gold_block" | "iron_block" | "diamond_block" | "emerald_block" | "lapis_block" | "redstone_block" | "coal_block" => path,
        "reeds" => "sugar_cane",
        "fish_cod_raw" => "cod",
        "fish_salmon_raw" => "salmon",
        "beef_raw" => "beef",
        "beef_cooked" => "cooked_beef",
        "porkchop_raw" => "porkchop",
        "porkchop_cooked" => "cooked_porkchop",
        "chicken_raw" => "chicken",
        "chicken_cooked" => "cooked_chicken",
        "mutton_raw" => "mutton",
        "mutton_cooked" => "cooked_mutton",
        "rabbit_raw" => "rabbit",
        "rabbit_cooked" => "cooked_rabbit",
        "potato_baked" => "baked_potato",
        "potato_poisonous" => "poisonous_potato",
        "melon" => "melon_slice",
        "carrots" => "carrot",
        "potatoes" => "potato",
        "wheat" | "bread" | "apple" => path,
        "dye_powder_black" => "ink_sac",
        "dye_powder_brown" => "cocoa_beans",
        "bowl" | "bucket_empty" => path,
        "bucket_milk" => "milk_bucket",
        "bucket_water" => "water_bucket",
        "bucket_lava" => "lava_bucket",
        "slimeball" | "string" | "feather" | "bone" | "leather" | "flint" | "coal" | "stick" | "paper" | "book_normal" => path,
        "clay_ball" => "clay_ball",
        "iron_axe" | "iron_pickaxe" | "iron_sword" | "iron_shovel" | "iron_hoe" => path,
        _ => path,
    }
    .to_string()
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
    let mut pots: BTreeMap<String, Vec<String>> = BTreeMap::new();
    // What stops the rain (1.7.10: a block with a material that stops movement), and leaves, which mobs' ground is not.
    let mut roofs: BTreeMap<(String, bool), Vec<String>> = BTreeMap::new();
    // The mods' fence gates (every look of each), which their fences join.
    let mut gates: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for block in content["blocks"].as_array().into_iter().flatten() {
        let id = block["id"].as_str().unwrap_or_default();
        let (ns, name) = split(id);
        // Render types that draw a plain cube (0; logs 31; the few mods draw as one), and the cross
        // of plants (1).
        let render = block["render"].as_i64().unwrap_or(0);
        let full_block = block["full"].as_bool().unwrap_or(true);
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
        let cross = render == 1 || render == 61 || crop || (block["plant"].as_bool().unwrap_or(false) && render >= 40 && !lying);
        let tint = block["tint"].as_str().map(str::to_string);
        let opaque = block["opaque"].as_bool().unwrap_or(true);
        // Other render types (stairs, fences, panes, doors...) are drawn as the boxes they collide with,
        // when the runtime found any.
        let boxed = render != 4 && block["metas"].as_array().is_some_and(|m| m.iter().any(|e| e["boxes"].is_array()));
        if !cube && !cross && !boxed {
            built.shaped += 1;
            continue;
        }
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let lang = m.lang(&mut jars, &ns).clone();
        let unlocalized = format!("tile.{}.name", id.split_once(':').map_or(id, |x| x.1).trim_start_matches("tile."));
        // A torch's runtime gave one look for all its metadata: the wall torches (1..4) are their own blocks here.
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
        }
        // A door's upper half (metadata 8 and up) was sampled as its lower half (the upper icon is picked with the world
        // around it): one upper block per lower one, with the upper icon and the lower's shape, named after it with `_up`.
        // (A tall plant's the same: its upper half, `_top` over `_bottom`.)
        let lower_icons = |m: &Value| {
            let faces = m["faces"].as_array().cloned().unwrap_or_default();
            !faces.is_empty() && faces.iter().all(|f| f.as_str().is_some_and(|f| f.ends_with("_lower") || f.ends_with("_bottom")))
        };
        if metas.len() >= 2 && metas.iter().all(lower_icons) && metas[0]["meta"].as_i64() == Some(0) {
            let upper_of = |m: &Value, k: i64| {
                let mut up = m.clone();
                up["faces"] = json!(m["faces"].as_array().into_iter().flatten().map(|f| {
                    let f = f.as_str().unwrap_or_default();
                    json!(if f.ends_with("_bottom") { format!("{}_top", f.trim_end_matches("_bottom")) } else { f.replace("_lower", "_upper") })
                }).collect::<Vec<_>>());
                up["up_of"] = json!(k);
                up["meta"] = json!(8);
                up["also"] = json!([]);
                up["drop"] = Value::Null;
                up
            };
            let lowers = metas.clone();
            // Every upper metadata (8 and up), whichever look it was sampled as, is the upper block's.
            let uppers: Vec<i64> = lowers.iter().flat_map(|m| m["also"].as_array().cloned().unwrap_or_default()).filter_map(|v| v.as_i64()).filter(|n| *n >= 8).collect();
            for m in metas.iter_mut() {
                let own: Vec<i64> = m["also"].as_array().into_iter().flatten().filter_map(Value::as_i64).filter(|n| *n < 8).collect();
                m["also"] = json!(own);
            }
            let mut first_up = upper_of(&lowers[0], 0);
            first_up["also"] = json!(uppers);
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
                // A block drawn by a tile renderer (Electrical Age's cables) has no icons: iron stands in.
                if render == -1 {
                    faces = vec![Some(("minecraft".to_string(), "iron_block".to_string())); 6];
                } else {
                    built.shaped += 1;
                    continue;
                }
            }
            let boxes: Vec<Vec<f64>> = meta["boxes"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|b| b.as_array().map(|b| b.iter().filter_map(Value::as_f64).collect::<Vec<f64>>()).unwrap_or_default())
                .filter(|b| b.len() == 6 && b[0] <= b[3] && b[1] <= b[4] && b[2] <= b[5])
                .collect();
            let is_full = boxes.is_empty()
                || (boxes.len() == 1 && boxes[0][..3].iter().all(|v| *v <= 0.001) && boxes[0][3..].iter().all(|v| *v >= 0.999));
            // A block that is not a full cube and has no boxes to draw is left out.
            if !cross && !full_block && is_full && boxes.is_empty() && !id.ends_with("SixNode") {
                built.shaped += 1;
                continue;
            }
            // Fences (11), panes (18) and walls (32) join their neighbours: Horizon's connecting block
            // (a PipeBlock) with a post and an arm per side.
            // Electrical Age's six nodes (a tile renderer of their own): up to six parts in one block, each lying on
            // a face of it. The state says which faces have one (`World1710.sides`), and each is a plate to aim at.
            let sided = id.ends_with("SixNode");
            let connect = match render {
                _ if sided => None,
                11 if !cross => Some(("fence", 4.0)),
                // LOTR's fences have a renderer of their own (54): still a fence.
                _ if !cross && block["class"].as_str().is_some_and(|c| c.ends_with("Fence")) => Some(("fence", 4.0)),
                18 if !cross => Some(("pane", 2.0)),
                // LOTR's glass panes have a renderer of their own (41): still a pane (BlockPane's class).
                _ if !cross && block["class"].as_str().is_some_and(|c| c.ends_with("Pane") || c.ends_with("Bars")) => Some(("pane", 2.0)),
                _ if !cross && block["class"].as_str().is_some_and(|c| c.ends_with("BlockWall")) => Some(("wall", 8.0)),
                32 if !cross => Some(("wall", 8.0)),
                _ => None,
            };
            let partial = if !cross && !is_full && connect.is_none() && !sided && render != 2 { Some(boxes.clone()) } else { None };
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
            // Torches (2): a post for the flame's column, standing or leaning from the wall (metadata 1..4).
            let torch = render == 2 && !cross && textures.contains_key("north");
            // A fence gate: vanilla's gate model in its planks, closed or open (metadata bit 4), turned by its facing.
            let gate = meta["gate"].as_i64();
            if gate.is_some() {
                gates.entry(ns.clone()).or_default().push(format!("{ns}:{path}"));
            }
            // A clover (LOTR's renderer): a short stem with its petals spread flat around the top, tinted like grass.
            let clover = block["class"].as_str().is_some_and(|c| c.ends_with("BlockClover")) && render == 51;
            let stem = if clover {
                let (tns, tpath) = icon(&format!("{}", faces.first().cloned().flatten().map(|f| format!("{}:{}", f.0, f.1)).unwrap_or_default().replace("petal", "stem")));
                Some(m.texture(&mut jars, &tns, &tpath, "block", &mut built))
            } else {
                None
            };
            // A mod's gate (LOTR's) that is open is not drawn: it slides away.
            let hidden = meta["pass"].as_bool().unwrap_or(false) && block["class"].as_str().is_some_and(|c| c.ends_with("BlockGate"));
            // Its item is the same plant twice as large (LOTR's renderer draws it so in a slot and the hand), not a flat picture.
            let clover_item = stem.as_ref().map(|stem| {
                let petal = |angle: f64, y: f64| {
                    let mut e = json!({"from": [0.0, y, 0.0], "to": [16.0, y, 16.0], "shade": false, "faces": {
                        "up": {"uv": [0, 0, 16, 16], "texture": "#petal", "tintindex": 0},
                        "down": {"uv": [0, 0, 16, 16], "texture": "#petal", "tintindex": 0}}});
                    if angle != 0.0 {
                        e["rotation"] = json!({"origin": [8.0, y, 8.0], "axis": "y", "angle": angle});
                    }
                    e
                };
                let blade = |angle: f64| {
                    json!({"from": [-2.2, 0.0, 8.0], "to": [18.2, 16.0, 8.0], "shade": false,
                        "rotation": {"origin": [8.0, 0.0, 8.0], "axis": "y", "angle": angle},
                        "faces": {
                            "north": {"uv": [0, 0, 16, 16], "texture": "#stem", "tintindex": 0},
                            "south": {"uv": [0, 0, 16, 16], "texture": "#stem", "tintindex": 0}}})
                };
                json!({"parent": "minecraft:block/block", "textures": {"petal": textures["north"], "stem": stem, "particle": textures["north"]},
                    "elements": [blade(45.0), blade(-45.0), petal(0.0, 8.0), petal(120.0, 8.04), petal(-120.0, 8.08)]})
            });
            let model = if hidden {
                json!({"parent": "minecraft:block/block", "textures": {"particle": textures["north"]}, "elements": []})
            } else if let Some(stem) = stem {
                // What LOTR's own renderer draws (read from its tessellator): the stem as two crossed planes half a block
                // high, and three petals (half a block square, flat, at a quarter of the height) turned 0 and +-120 degrees (a leaf in each third).
                let petal = |angle: f64, y: f64| {
                    let mut e = json!({"from": [4.0, y, 4.0], "to": [12.0, y, 12.0], "faces": {
                        "up": {"uv": [0, 0, 16, 16], "texture": "#petal", "tintindex": 0},
                        "down": {"uv": [0, 0, 16, 16], "texture": "#petal", "tintindex": 0}}});
                    if angle != 0.0 {
                        e["rotation"] = json!({"origin": [8.0, y, 8.0], "axis": "y", "angle": angle});
                    }
                    e
                };
                let blade = |angle: f64| {
                    json!({"from": [2.9, 0.0, 8.0], "to": [13.1, 8.0, 8.0],
                        "rotation": {"origin": [8.0, 0.0, 8.0], "axis": "y", "angle": angle},
                        "faces": {
                            "north": {"uv": [0, 0, 16, 16], "texture": "#stem", "tintindex": 0},
                            "south": {"uv": [0, 0, 16, 16], "texture": "#stem", "tintindex": 0}}})
                };
                json!({"parent": "minecraft:block/block", "textures": {"petal": textures["north"], "stem": stem, "particle": textures["north"]},
                    "elements": [blade(45.0), blade(-45.0), petal(0.0, 4.0), petal(120.0, 4.04), petal(-120.0, 4.08)]})
            } else if let Some(g) = gate {
                let open = g & 4 != 0;
                json!({"parent": if open { "minecraft:block/template_fence_gate_open" } else { "minecraft:block/template_fence_gate" },
                    "textures": {"texture": textures["north"]}})
            } else if torch {
                torch_model(&textures["north"], meta_n)
            } else if let Some((kind, _)) = connect {
                connect_model(kind, &textures, true)
            } else if let Some(list) = &partial {
                let mut faces = serde_json::Map::new();
                // A side's rows: those of the (first) box's height, from the texture's bottom (a bed's 9 of 16).
                let bed_v = list.first().map_or((0.0, 16.0), |b| (16.0 - b[4] * 16.0, 16.0 - b[1] * 16.0));
                for k in ["down", "up", "north", "south", "west", "east"] {
                    let mut face = json!({"texture": format!("#{k}")});
                    if tint.is_some() {
                        face["tintindex"] = json!(0);
                    }
                    // A bed's top is drawn turned by the way it lies (BlockBed's renderer): the head's end is its far
                    // side, the foot's the near one.
                    // As 1.7.10's RenderBlocks.renderBlockBed lays it (read from its tessellator: a turn and a mirror), the
                    // same for the head and the foot of a direction.
                    if render == 14 && k == "up" {
                        let (turn, uv) = match meta_n & 3 {
                            0 => (90, [0, 16, 16, 0]),
                            1 => (0, [16, 0, 0, 16]),
                            2 => (90, [16, 0, 0, 16]),
                            _ => (0, [0, 16, 16, 0]),
                        };
                        face["uv"] = json!(uv);
                        if turn != 0 {
                            face["rotation"] = json!(turn);
                        }
                    }
                    // A bed's long sides: the leg of both halves' side textures (the foot's at the left, the head's at
                    // the right) goes at the bed's outer ends, so each side's left is towards the foot end (1.7.10's
                    // renderer mirrors them by direction). A side's left, seen from outside: north +x, south -x,
                    // east +z, west -z; the foot end is the way opposite the bed's (south +z, west -x, north -z, east +x).
                    if render == 14 && matches!(k, "north" | "south" | "east" | "west") {
                        let foot_end = match meta_n & 3 {
                            0 => "-z",
                            1 => "+x",
                            2 => "+z",
                            _ => "-x",
                        };
                        let left = match k {
                            "north" => "+x",
                            "south" => "-x",
                            "east" => "+z",
                            _ => "-z",
                        };
                        let along = left.ends_with(foot_end.chars().last().unwrap_or(' '));
                        if along && left != foot_end {
                            face["uv"] = json!([16.0, bed_v.0, 0.0, bed_v.1]);
                        }
                    }
                    // A bed half's face against the other half is not drawn (it shows through under the bed).
                    if render == 14 {
                        let toward = match meta_n & 3 {
                            0 => "south",
                            1 => "west",
                            2 => "north",
                            _ => "east",
                        };
                        let away = match toward {
                            "south" => "north",
                            "west" => "east",
                            "north" => "south",
                            _ => "west",
                        };
                        let seam = if meta_n & 8 != 0 || meta["up_of"].is_number() { away } else { toward };
                        if k == seam {
                            continue;
                        }
                    }
                    faces.insert(k.into(), face);
                }
                // A plant lying on the ground (a clover) is its picture laid flat, seen from above and below: not a thick box.
                let flat = lying && block["plant"].as_bool().unwrap_or(false);
                let elements: Vec<Value> = list
                    .iter()
                    .map(|b| {
                        if flat {
                            let mut sides = serde_json::Map::new();
                            for k in ["up", "down"] {
                                if let Some(f) = faces.get(k) {
                                    let mut f = f.clone();
                                    if let Some(o) = f.as_object_mut() {
                                        o.remove("cullface");
                                    }
                                    sides.insert(k.into(), f);
                                }
                            }
                            json!({"from": [b[0]*16.0, b[4]*16.0, b[2]*16.0], "to": [b[3]*16.0, b[4]*16.0, b[5]*16.0], "faces": sides})
                        } else {
                            json!({"from": [b[0]*16.0, b[1]*16.0, b[2]*16.0], "to": [b[3]*16.0, b[4]*16.0, b[5]*16.0], "faces": faces.clone()})
                        }
                    })
                    .collect();
                // A bed's underside is 3 pixels up, over its legs (as 1.7.10 draws it), not at the ground.
                let elements = if render == 14 {
                    let mut elements = elements;
                    let under = faces.get("down").cloned();
                    for e in elements.iter_mut() {
                        if let Some(f) = e["faces"].as_object_mut() {
                            f.remove("down");
                        }
                    }
                    if let Some(under) = under {
                        elements.push(json!({"from": [0.0, 3.0, 0.0], "to": [16.0, 3.0, 16.0], "faces": {"down": under, "up": under}}));
                    }
                    elements
                } else {
                    elements
                };
                json!({"parent": "minecraft:block/block", "textures": textures, "elements": elements})
            } else if cross {
                if crop {
                    json!({"parent": "minecraft:block/crop", "textures": {"crop": textures["north"]}})
                } else {
                    let parent = if tint.is_some() { "minecraft:block/tinted_cross" } else { "minecraft:block/cross" };
                    json!({"parent": parent, "textures": {"cross": textures["north"]}})
                }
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
                && (cross && !crop || cube || partial.is_some())
            {
                built.tints.insert(format!("{ns}:{path}"), vec![t.clone()]);
            }
            m.write(&format!("assets/{ns}/models/block/{path}.json"), &model);
            // A chest of the mod's (LOTR's stone, basket, mallorn... chests) is drawn by its own chest renderer from a
            // 64x64 chest texture (`item/chest/<name>.png`): the chest's shape with that texture, as 1.7.10's chest model
            // lays it out (lid 14x5x14 at 0,0; base 14x10x14 at 0,19; latch 2x4x1 at 0,0).
            if block["class"].as_str().is_some_and(|c| c.ends_with("Chest")) && !cross {
                let raw = id.rsplit(':').next().unwrap_or(id).trim_start_matches("tile.");
                let stem = raw.trim_start_matches("spawnerChest").trim_start_matches("chest");
                let mut name = stem.to_string();
                if let Some(first) = name.get(0..1) {
                    name = first.to_lowercase() + &name[1..];
                }
                let texture = if name.is_empty() {
                    Some("minecraft:entity/chest/normal".to_string())
                } else {
                    jars.read(&format!("assets/{ns}/item/chest/{name}.png")).map(|png| {
                        let to = format!("{ns}:block/chest_{}", name.to_lowercase());
                        m.files.insert(format!("assets/{ns}/textures/block/chest_{}.png", name.to_lowercase()), png);
                        to
                    })
                };
                if let Some(texture) = texture {
                    // Pixels of the 64x64 texture as the model's 0..16 (and upside down: the model is drawn flipped).
                    let uv = |u0: f64, v0: f64, u1: f64, v1: f64| json!([u0 / 4.0, v1 / 4.0, u1 / 4.0, v0 / 4.0]);
                    let up = |u0: f64, v0: f64, u1: f64, v1: f64| json!([u0 / 4.0, v0 / 4.0, u1 / 4.0, v1 / 4.0]);
                    let face = |uv: Value| json!({"texture": "#chest", "uv": uv});
                    let chest = json!({
                        "parent": "minecraft:block/block",
                        "textures": {"chest": texture, "particle": texture},
                        "elements": [
                            {"from": [1, 0, 1], "to": [15, 10, 15], "faces": {
                                "down": face(up(28.0, 19.0, 42.0, 33.0)),
                                "north": face(uv(14.0, 33.0, 28.0, 43.0)),
                                "south": face(uv(42.0, 33.0, 56.0, 43.0)),
                                "west": face(uv(0.0, 33.0, 14.0, 43.0)),
                                "east": face(uv(28.0, 33.0, 42.0, 43.0))}},
                            {"from": [1, 9, 1], "to": [15, 14, 15], "faces": {
                                "up": face(up(14.0, 0.0, 28.0, 14.0)),
                                "down": face(up(28.0, 0.0, 42.0, 14.0)),
                                "north": face(uv(14.0, 14.0, 28.0, 19.0)),
                                "south": face(uv(42.0, 14.0, 56.0, 19.0)),
                                "west": face(uv(0.0, 14.0, 14.0, 19.0)),
                                "east": face(uv(28.0, 14.0, 42.0, 19.0))}},
                            {"from": [7, 7, 0], "to": [9, 11, 1], "faces": {
                                "north": face(uv(1.0, 1.0, 3.0, 5.0)),
                                "up": face(up(1.0, 0.0, 3.0, 1.0)),
                                "down": face(up(3.0, 0.0, 5.0, 1.0)),
                                "west": face(uv(0.0, 1.0, 1.0, 5.0)),
                                "east": face(uv(3.0, 1.0, 4.0, 5.0))}}
                        ]
                    });
                    m.write(&format!("assets/{ns}/models/block/{path}.json"), &chest);
                }
            }
            if let Some((kind, _)) = connect {
                m.write(&format!("assets/{ns}/models/block/{path}_post.json"), &connect_model(kind, &textures, false));
                m.write(&format!("assets/{ns}/models/block/{path}_side.json"), &connect_side(kind, &textures));
                let (post, side) = (format!("{ns}:block/{path}_post"), format!("{ns}:block/{path}_side"));
                let mut parts = vec![
                    json!({"apply": {"model": post}}),
                    json!({"when": {"north": "true"}, "apply": {"model": side, "uvlock": true}}),
                    json!({"when": {"east": "true"}, "apply": {"model": side, "y": 90, "uvlock": true}}),
                    json!({"when": {"south": "true"}, "apply": {"model": side, "y": 180, "uvlock": true}}),
                    json!({"when": {"west": "true"}, "apply": {"model": side, "y": 270, "uvlock": true}}),
                ];
                // Only a cable goes on up and down: a fence, wall or pane has no arm into the floor or the ceiling.
                if !matches!(kind, "fence" | "wall" | "pane") {
                    parts.push(json!({"when": {"up": "true"}, "apply": {"model": side, "x": 270, "uvlock": true}}));
                    parts.push(json!({"when": {"down": "true"}, "apply": {"model": side, "x": 90, "uvlock": true}}));
                }
                m.write(&format!("assets/{ns}/blockstates/{path}.json"), &json!({"multipart": parts}));
                joins.entry((ns.clone(), kind.to_string())).or_default().push(format!("{ns}:{path}"));
                built.joins.insert(format!("{ns}:{path}"), kind.to_string());
            } else {
                // A wall torch's model leans east: turned to the side it is on.
                let turn = match meta_n {
                    2 => 180,
                    3 => 90,
                    4 => 270,
                    _ => 0,
                };
                let mut variant = json!({"model": format!("{ns}:block/{path}")});
                if torch && turn != 0 {
                    variant["y"] = json!(turn);
                }
                if let Some(g) = gate {
                    variant["y"] = json!([0, 90, 180, 270][(g & 3) as usize]);
                }
                m.write(&format!("assets/{ns}/blockstates/{path}.json"), &json!({"variants": {"": variant}}));
            }
            let mut item_model = json!({"type": "minecraft:model", "model": format!("{ns}:{}/{path}", if cross || torch { "item" } else { "block" })});
            // A block the game colours has its item coloured (by the block's `getRenderColor`).
            // (Without a colour of its own, a grass or foliage item gets the plains' green, not grey.)
            let default_colour = tint.as_deref().and_then(|t| match t {
                "grass" => Some(0x7CBD6B),
                "foliage" => Some(0x48B518),
                hex => i64::from_str_radix(hex.trim_start_matches('#'), 16).ok(),
            });
            if let Some(colour) = block["itemColor"].as_i64().or(default_colour).filter(|_| tint.is_some() && connect.is_none() && partial.is_none() && !torch) {
                item_model["tints"] = json!([{"type": "minecraft:constant", "value": colour & 0xffffff}]);
            }
            // Its item's icon of its own (not the block's look): a flat item.
            let own_icon = meta["itemIcon"].as_str().map(icon);
            if let Some((ins, ipath)) = &own_icon {
                let reference = m.texture(&mut jars, ins, ipath, "item", &mut built);
                m.write(&format!("assets/{ns}/models/item/{path}.json"), &json!({"parent": "minecraft:item/generated", "textures": {"layer0": reference}}));
                item_model = json!({"type": "minecraft:model", "model": format!("{ns}:item/{path}")});
            }
            m.write(&format!("assets/{ns}/items/{path}.json"), &json!({"model": item_model}));
            if (cross || torch) && own_icon.is_none() {
                m.write(
                    &format!("assets/{ns}/models/item/{path}.json"),
                    &clover_item.unwrap_or_else(|| json!({"parent": "minecraft:item/generated", "textures": {"layer0": textures["north"]}})),
                );
            }
            let mut properties = serde_json::Map::new();
            if let Some(h) = block["hardness"].as_f64() {
                properties.insert("hardness".into(), json!(h.max(0.0)));
            }
            if let Some(r) = block["resistance"].as_f64() {
                properties.insert("explosion_resistance".into(), json!(r));
            }
            // Its material needs no tool (leaves, litter, plants): the hand or a sword breaks it as fast as 1.7.10's.
            if block["free"].as_bool().unwrap_or(false) {
                properties.insert("requires_tool".into(), json!(false));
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
            // A plant or a torch is the iron chain's copy (no shape to bump into, and no survival rule of this game's: whether
            // it stays is the runtime's to say, which breaks it in its own world when it cannot stay, as on a mod's ground).
            // (A plant is a carpet's copy: it stays while there is something under it, as the runtime's do on their ground; a
            // torch the chain's, which has no rule at all, as it hangs on a wall.)
            let chest = block["class"].as_str().is_some_and(|c| c.ends_with("Chest")) && !cross;
            let template = if torch {
                "minecraft:iron_chain"
            } else if cross {
                "minecraft:white_carpet"
            } else if chest {
                // A chest of the mod's (LOTR's of each wood and people): a container of this game's (a barrel's 27 slots),
                // drawn as the mod's chest.
                "minecraft:barrel"
            } else {
                "minecraft:stone"
            };
            let mut declaration = json!({"template": template, "properties": properties});
            if (cross || torch) && partial.is_none() {
                let outline = meta["boxes"].as_array().and_then(|b| b.first()).cloned().unwrap_or_else(|| json!([0.1, 0.0, 0.1, 0.9, 0.8, 0.9]));
                declaration["shapes"] = json!({"default": [outline]});
                declaration["collision_shapes"] = json!({"default": []});
                declaration["properties"]["occludes"] = json!(false);
            }
            if let Some((kind, thickness)) = connect {
                declaration["template"] = json!("minecraft:chorus_plant");
                declaration["connects_to"] = json!(format!("#{ns}:{kind}_joins"));
                declaration["thickness"] = json!(thickness);
                declaration["properties"]["occludes"] = json!(false);
            }
            if sided {
                let faces: serde_json::Map<String, Value> =
                    SIDED.iter().map(|(face, _)| ((*face).to_string(), json!({"type": "boolean"}))).collect();
                let mut faces = faces;
                faces.insert("glow".into(), json!({"type": "enum", "values": GLOWS}));
                declaration["state_properties"] = Value::Object(faces);
                let levels: serde_json::Map<String, Value> =
                    GLOWS.iter().map(|g| ((*g).to_string(), json!(g.parse::<u8>().unwrap_or(0)))).collect();
                declaration["state_light"] = json!({"property": "glow", "values": levels, "default": 0});
                declaration["shapes"] = sided_shapes();
                declaration["collision_shapes"] = json!({"default": []});
                declaration["properties"]["occludes"] = json!(false);
            }
            if let Some(list) = &partial {
                declaration["shapes"] = json!({"default": list});
                declaration["properties"]["occludes"] = json!(false);
            }
            // An open gate: drawn as it is, but nothing to bump into.
            if meta["pass"].as_bool().unwrap_or(false) {
                declaration["collision_shapes"] = json!({"default": []});
                declaration["properties"]["occludes"] = json!(false);
            }
            // Light passes it and the faces of what is next to it are drawn (leaves, glass, ice): not an occluder.
            // So of one drawn by a render type of the mod's own (a spawner's cage).
            if !opaque && !cross {
                declaration["properties"]["occludes"] = json!(false);
            }
            // (Its item's alone: the blocks made like it below, a plant's top or a door, have none.)
            let mut with_item = declaration.clone();
            if let Some(ticks) = block["fuel"].as_i64().filter(|&t| t > 0)
                && declaration["item"] != json!(false)
            {
                with_item["components"] = json!({"minecraft:cooking_fuel": {"burn_time": ticks, "speed_multiplier": 1.0}});
            }
            m.write(&format!("data/{ns}/horizon/block/{path}.json"), &with_item);
            if declaration["collision_shapes"].is_null() {
                let leaves = block["class"].as_str().is_some_and(|c| c.contains("Leaves"));
                roofs.entry((ns.clone(), leaves)).or_default().push(format!("{ns}:{path}"));
            }
            // In a flower pot (`World1710.potted`: a structure's pot with it in; the player puts it in one as a vanilla flower).
            let class = block["class"].as_str().unwrap_or_default();
            if cross && !crop && !clover && up_of.is_none() && block["plant"].as_bool().unwrap_or(false) && !["Reed", "Double", "Grass", "Crop"].iter().any(|w| class.contains(w)) {
                let potted = format!("potted_{path}");
                let parent = if tint.is_some() { "minecraft:block/tinted_flower_pot_cross" } else { "minecraft:block/flower_pot_cross" };
                m.write(&format!("assets/{ns}/models/block/{potted}.json"), &json!({"parent": parent, "textures": {"plant": textures["north"]}}));
                m.write(&format!("assets/{ns}/blockstates/{potted}.json"), &json!({"variants": {"": {"model": format!("{ns}:block/{potted}")}}}));
                m.write(
                    &format!("data/{ns}/horizon/block/{potted}.json"),
                    &json!({"template": "minecraft:potted_poppy", "item": false, "pick_item": format!("{ns}:{path}")}),
                );
                let pool = |item: String| {
                    json!({"rolls": 1, "condition": {"type": "minecraft:survives_explosion"}, "entries": [{"type": "minecraft:item", "name": item}]})
                };
                m.write(
                    &format!("data/{ns}/loot_table/blocks/{potted}.json"),
                    &json!({"type": "minecraft:block", "pools": [pool("minecraft:flower_pot".into()), pool(format!("{ns}:{path}"))]}),
                );
                if let Some(t) = &tint {
                    built.tints.insert(format!("{ns}:{potted}"), vec![t.clone()]);
                }
                pots.entry(ns.clone()).or_default().push(format!("{ns}:{potted}"));
                built.reverse.insert(format!("horizon.potted/{id}|{meta_n}"), format!("{ns}:{potted}"));
            }
            // A reed over water (LOTR's renderer draws its stalk on down into the water it stands in): a block of its own,
            // the reed with that lower stalk, which a reed over water is.
            if cross && !crop && up_of.is_none() && block["class"].as_str().is_some_and(|c| c.contains("BlockReed")) {
                let lower_icon = faces.first().cloned().flatten().map(|f| format!("{}:{}", f.0, f.1)).unwrap_or_default().replace("_mid", "_lower");
                let (lns, lpath) = icon(&lower_icon);
                let lower = m.texture(&mut jars, &lns, &lpath, "block", &mut built);
                let water = format!("{path}_water");
                let tinted = tint.is_some();
                let plane = |y0: f64, y1: f64, tex: &str, first: bool| {
                    let face = |t: &str| if tinted { json!({"uv": [0, 0, 16, 16], "texture": t, "tintindex": 0}) } else { json!({"uv": [0, 0, 16, 16], "texture": t}) };
                    let rotation = json!({"origin": [8.0, (y0 + y1) / 2.0, 8.0], "axis": "y", "angle": 45, "rescale": true});
                    if first {
                        json!({"from": [0.8, y0, 8.0], "to": [15.2, y1, 8.0], "rotation": rotation, "shade": false, "faces": {"north": face(tex), "south": face(tex)}})
                    } else {
                        json!({"from": [8.0, y0, 0.8], "to": [8.0, y1, 15.2], "rotation": rotation, "shade": false, "faces": {"west": face(tex), "east": face(tex)}})
                    }
                };
                m.write(
                    &format!("assets/{ns}/models/block/{water}.json"),
                    &json!({"textures": {"cross": textures["north"], "lower": lower, "particle": textures["north"]},
                        "elements": [plane(0.0, 16.0, "#cross", true), plane(0.0, 16.0, "#cross", false), plane(-16.0, 0.0, "#lower", true), plane(-16.0, 0.0, "#lower", false)]}),
                );
                m.write(&format!("assets/{ns}/blockstates/{water}.json"), &json!({"variants": {"": {"model": format!("{ns}:block/{water}")}}}));
                let mut also = declaration.clone();
                also["item"] = json!(false);
                m.write(&format!("data/{ns}/horizon/block/{water}.json"), &also);
                pending_loot.push((ns.clone(), water.clone(), meta.get("drop").cloned()));
                m.names.insert(format!("block.{ns}.{water}"), title(&path));
                if let Some(t) = &tint {
                    built.tints.insert(format!("{ns}:{water}"), vec![t.clone()]);
                }
                built.forward.insert(format!("{ns}:{water}"), (id.to_string(), meta_n));
                built.waters.insert(format!("{ns}:{path}"), format!("{ns}:{water}"));
                // The top of a stack of reeds (nothing of its kind above): LOTR's upper icon, with the cattail heads.
                let upper_icon = faces.first().cloned().flatten().map(|f| format!("{}:{}", f.0, f.1)).unwrap_or_default().replace("_mid", "_upper");
                let (uns, upath) = icon(&upper_icon);
                let upper = m.texture(&mut jars, &uns, &upath, "block", &mut built);
                let top = format!("{path}_top");
                let top_parent = if tint.is_some() { "minecraft:block/tinted_cross" } else { "minecraft:block/cross" };
                m.write(&format!("assets/{ns}/models/block/{top}.json"), &json!({"parent": top_parent, "textures": {"cross": upper, "particle": upper}}));
                m.write(&format!("assets/{ns}/blockstates/{top}.json"), &json!({"variants": {"": {"model": format!("{ns}:block/{top}")}}}));
                let mut top_declaration = declaration.clone();
                top_declaration["item"] = json!(false);
                m.write(&format!("data/{ns}/horizon/block/{top}.json"), &top_declaration);
                pending_loot.push((ns.clone(), top.clone(), meta.get("drop").cloned()));
                m.names.insert(format!("block.{ns}.{top}"), title(&path));
                if let Some(t) = &tint {
                    built.tints.insert(format!("{ns}:{top}"), vec![t.clone()]);
                }
                built.forward.insert(format!("{ns}:{top}"), (id.to_string(), meta_n));
                built.tops.insert(format!("{ns}:{path}"), format!("{ns}:{top}"));
            }
            // The loot table is written once the items are known (a drop is often an item of the mod's).
            // A block with no item that drops "itself" (a mug, a goblet): its drops are the runtime's, from its tile.
            let own_drop = meta["drop"][0].as_str() == Some(id) && block["tab"].is_null() && up_of.is_none();
            // So are those of a block that breaks itself (Electrical Age's parts).
            let runtime_drops = own_drop || meta["ownBreak"].as_bool() == Some(true);
            if runtime_drops && !built.tiled.iter().any(|t| t == id) {
                built.tiled.push(id.to_string());
            }
            pending_loot.push((ns.clone(), path.clone(), if runtime_drops { Some(Value::Null) } else { meta.get("drop").cloned() }));
            // Mineable by: Forge's harvest tool, else by what the block sounds like.
            let tool = block["tool"].as_str().map(str::to_string).or_else(|| {
                match block["sound"].as_str() {
                    Some("stone" | "metal" | "glass") => Some("pickaxe".to_string()),
                    Some("wood") => Some("axe".to_string()),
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
            ids.insert((id.to_string(), meta_n), format!("{ns}:{path}"));
            if cube && is_full && connect.is_none() && !cross {
                solids.entry(ns.clone()).or_default().push(format!("{ns}:{path}"));
                built.solids.push(format!("{ns}:{path}"));
            }
            built.forward.insert(format!("{ns}:{path}"), (id.to_string(), meta_n));
            built.item_ids.insert(format!("{id}|{meta_n}"), format!("{ns}:{path}"));
            for also in meta["also"].as_array().into_iter().flatten().filter_map(Value::as_i64) {
                built.reverse.insert(format!("{id}|{also}"), format!("{ns}:{path}"));
                ids.entry((id.to_string(), also)).or_insert_with(|| format!("{ns}:{path}"));
            }
            // One item for each its own list gives (a ladder once, not once per wall it hangs on).
            let listed = meta["listed"].as_bool().unwrap_or(true);
            if let Some(tab) = block["tab"].as_str().filter(|_| listed && !(synthetic > 0 && i > 0) && up_of.is_none()) {
                tabs.entry((ns.clone(), tab.to_string())).or_default().push(format!("{ns}:{path}"));
            }
            // A mod's own door (LOTR's, a wood each): also a door of this game's own kind (both halves, a hinge, opening as one),
            // which the generated structures use; the player's placing still goes by the runtime's blocks above.
            if up_of.is_none() && i == 0 && block["class"].as_str().is_some_and(|c| c.ends_with("Door")) && render == 73 {
                let native = format!("{name}_native");
                let lower = textures["north"].as_str().unwrap_or_default().to_string();
                let upper = lower.replace("_lower", "_upper");
                let mut states = serde_json::Map::new();
                for (f, turn) in ["east", "south", "west", "north"].iter().zip([0, 90, 180, 270]) {
                    for half in ["lower", "upper"] {
                        for hinge in ["left", "right"] {
                            for open in [false, true] {
                                let shape = format!("door_{}_{hinge}{}", if half == "lower" { "bottom" } else { "top" }, if open { "_open" } else { "" });
                                let y = (turn + if !open { 0 } else if hinge == "left" { 90 } else { 270 }) % 360;
                                states.insert(format!("facing={f},half={half},hinge={hinge},open={open}"), json!({"model": format!("{ns}:block/{name}_{shape}"), "y": y}));
                            }
                        }
                    }
                }
                m.write(&format!("assets/{ns}/blockstates/{native}.json"), &json!({"variants": states}));
                for half in ["bottom", "top"] {
                    for hinge in ["left", "right"] {
                        for open in ["", "_open"] {
                            let shape = format!("door_{half}_{hinge}{open}");
                            m.write(&format!("assets/{ns}/models/block/{name}_{shape}.json"), &json!({"parent": format!("minecraft:block/{shape}"), "textures": {"top": upper, "bottom": lower}}));
                        }
                    }
                }
                let mut door = json!({"template": "minecraft:oak_door", "properties": declaration["properties"].clone()});
                door["properties"]["occludes"] = json!(false);
                door["item"] = json!(false);
                m.write(&format!("data/{ns}/horizon/block/{native}.json"), &door);
                pending_loot.push((ns.clone(), native.clone(), meta.get("drop").cloned()));
                if block["tool"].as_str() == Some("axe") || block["sound"].as_str() == Some("wood") {
                    mineable.entry((ns.clone(), "axe".to_string())).or_default().push(format!("{ns}:{native}"));
                }
                m.names.insert(format!("block.{ns}.{native}"), title(&native));
                built.doors.insert(id.to_string(), format!("{ns}:{native}"));
            }
            built.blocks += 1;
        }
        // A mod's bed: also a bed of this game's own (a head and a foot facing a way, one breaking with the other, slept in),
        // which structures and the player's placing use. Each half is drawn as the mod's block of that metadata.
        if render == 14 && block["class"].as_str().is_some_and(|c| c.ends_with("Bed")) {
            let path_of = |k: i64| built.item_ids.get(&format!("{id}|{k}")).or_else(|| built.reverse.get(&format!("{id}|{k}"))).cloned();
            let base = name.strip_suffix("_bed").unwrap_or(&name);
            let native = format!("{base}_native_bed");
            let mut states = serde_json::Map::new();
            // 1.7.10's direction (0 south, 1 west, 2 north, 3 east) is the way from the foot to the head: this game's facing.
            for (dir, facing) in ["south", "west", "north", "east"].iter().enumerate() {
                for (part, bit) in [("foot", 0), ("head", 8)] {
                    let (from, turn) = (dir as i64, 0);
                    if let Some(model) = path_of(from | bit) {
                        let (mns, mpath) = model.split_once(':').unwrap_or(("minecraft", &model));
                        let mut variant = json!({"model": format!("{mns}:block/{mpath}")});
                        if turn != 0 {
                            variant["y"] = json!(turn);
                        }
                        states.insert(format!("facing={facing},part={part}"), variant);
                    }
                }
            }
            if states.len() == 8 {
                let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
                m.write(&format!("assets/{ns}/blockstates/{native}.json"), &json!({"variants": states}));
                let mut bed = json!({"template": "minecraft:red_bed", "item": false});
                if let Some(h) = block["hardness"].as_f64() {
                    bed["properties"] = json!({"hardness": h.max(0.0)});
                }
                m.write(&format!("data/{ns}/horizon/block/{native}.json"), &bed);
                // Its drop is the mod's bed item (the head drops nothing, as a bed's head in 1.7.10).
                pending_loot.push((ns.clone(), native.clone(), block["metas"].as_array().and_then(|l| l.first()).and_then(|m| m.get("drop")).cloned()));
                m.names.insert(format!("block.{ns}.{native}"), title(&native));
                built.beds.insert(id.to_string(), format!("{ns}:{native}"));
            }
        }
    }
    // The creature (the runtime's name) to the egg that spawns it.
    let mut egg_of: BTreeMap<String, String> = BTreeMap::new();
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
            let mut path = if first { name.clone() } else { format!("{name}_{meta_n}") };
            // Named like a block of the mod (a bed's item beside its block): the item keeps its own, as `<name>_item`.
            if !used_names.insert(format!("{ns}:{path}")) {
                path = format!("{path}_item");
                if !used_names.insert(format!("{ns}:{path}")) {
                    continue;
                }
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
                // Two layers tinted by the item's colours (a spawn egg): 1.7.10's own two pictures (this game has one a creature).
                let mut layer = |name: &str| {
                    let target = format!("assets/{ns}/textures/item/{name}.png");
                    if !m.files.contains_key(&target) {
                        let Some(bytes) = vanilla_file(&format!("assets/minecraft/textures/items/{name}.png")) else {
                            return "minecraft:item/egg".to_string();
                        };
                        m.files.insert(target, bytes);
                    }
                    format!("{ns}:item/{name}")
                };
                let (shell, spots) = (layer("spawn_egg"), layer("spawn_egg_overlay"));
                m.write(
                    &format!("assets/{ns}/models/item/{path}.json"),
                    &json!({"parent": "minecraft:item/generated", "textures": {"layer0": shell, "layer1": spots}}),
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
            // A block's item, whatever its metadata (a mob spawner, one for each creature): the block itself.
            if meta["block"].as_bool() == Some(true)
                && let Some((bns, bpath)) = built.reverse.get(&format!("{id}|0")).and_then(|b| b.split_once(':'))
            {
                m.write(
                    &format!("assets/{ns}/items/{path}.json"),
                    &json!({"model": {"type": "minecraft:model", "model": format!("{bns}:block/{bpath}")}}),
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
            }
            if let (Some(nutrition), Some(saturation)) = (item["food"][0].as_i64(), item["food"][1].as_f64()) {
                components.insert("minecraft:food".into(), json!({"nutrition": nutrition, "saturation": saturation}));
                components.insert("minecraft:consumable".into(), json!({}));
            }
            if let Some(ticks) = item["fuel"].as_i64().filter(|&t| t > 0) {
                components.insert("minecraft:cooking_fuel".into(), json!({"burn_time": ticks, "speed_multiplier": 1.0}));
            }
            let mut template = "minecraft:flint".to_string();
            // A bow: the game's own bow (drawn, fired, held as one), its draw time and damage the mod's, drawn with its
            // own pulling icons as the draw goes on.
            // A crossbow (LOTR's): the game's crossbow, charged with the mod's bolts, shown with its own textures.
            let crossbow = item["gear"]["kind"].as_str() == Some("crossbow");
            if crossbow || item["gear"]["kind"].as_str() == Some("bow") {
                let gear = &item["gear"];
                template = if crossbow { "minecraft:crossbow" } else { "minecraft:bow" }.to_string();
                let held = if crossbow { "minecraft:item/crossbow" } else { "minecraft:item/bow" };
                let draw = gear["draw"].as_f64().filter(|d| *d > 0.0).unwrap_or(20.0);
                built.bows.insert(format!("{ns}:{path}"), (draw, gear["damage"].as_f64().unwrap_or(1.0)));
                if crossbow {
                    built.crossbows.insert(format!("{ns}:{path}"));
                }
                m.write(&format!("assets/{ns}/models/item/{path}.json"), &json!({"parent": held, "textures": {"layer0": reference}}));
                // Its own draw textures from the jar (`large/<icon>_pull_N`, else `<icon>_pull_N`), each with the arrow on the
                // string: the mod's renderer draws that apart in 1.7.10 (not run here), so the vanilla arrow is painted
                // where vanilla's bow has it at that stage.
                let still_icon = meta["icon"].as_str().unwrap_or_default().to_string();
                let (sns, spath) = still_icon.split_once(':').unwrap_or(("minecraft", &still_icon));
                let (sns, spath) = (sns.to_string(), spath.to_string());
                let mut drawn: Vec<String> = Vec::new();
                for i in 0..3 {
                    let Some(bytes) = jars
                        .read(&format!("assets/{sns}/textures/items/large/{spath}_pull_{i}.png"))
                        .or_else(|| jars.read(&format!("assets/{sns}/textures/items/{spath}_pull_{i}.png")))
                    else {
                        break;
                    };
                    // A crossbow's own textures already show its bolt; a bow's get the arrow.
                    let with_arrow = if crossbow { bytes } else { nocked_arrow(&bytes, i).unwrap_or(bytes) };
                    let name = format!("{path}_pulling_{i}");
                    m.files.insert(format!("assets/{ns}/textures/item/{name}.png"), with_arrow);
                    m.write(&format!("assets/{ns}/models/item/{name}.json"), &json!({"parent": held, "textures": {"layer0": format!("{ns}:item/{name}")}}));
                    drawn.push(format!("{ns}:item/{name}"));
                }
                let pulls: Vec<String> = if !drawn.is_empty() { drawn } else { gear["pulls"].as_array().into_iter().flatten().filter_map(Value::as_str).take(3).enumerate().map(|(i, p)| {
                    let (pns, ppath) = icon(p);
                    let texture = m.texture(&mut jars, &pns, &ppath, "item", &mut built);
                    let model = format!("{path}_pulling_{i}");
                    m.write(&format!("assets/{ns}/models/item/{model}.json"), &json!({"parent": held, "textures": {"layer0": texture}}));
                    format!("{ns}:item/{model}")
                }).collect() };
                let still = json!({"type": "minecraft:model", "model": format!("{ns}:item/{path}")});
                let item_model = if pulls.is_empty() {
                    still
                } else if crossbow {
                    // Charging: its stages by the pull; loaded: its last stage; else its still look.
                    let one = |m: &String| json!({"type": "minecraft:model", "model": m});
                    let entries: Vec<Value> = pulls.iter().enumerate().skip(1).map(|(i, m)| json!({"threshold": if i == 1 { 0.58 } else { 1.0 }, "model": one(m)})).collect();
                    json!({"type": "minecraft:condition", "property": "minecraft:using_item",
                        "on_false": {"type": "minecraft:select", "property": "minecraft:charge_type",
                            "cases": [{"when": ["arrow", "rocket"], "model": one(pulls.last().expect("not empty"))}], "fallback": still},
                        "on_true": {"type": "minecraft:range_dispatch", "property": "minecraft:crossbow/pull",
                            "fallback": one(&pulls[0]), "entries": entries}})
                } else {
                    let one = |m: &String| json!({"type": "minecraft:model", "model": m});
                    let entries: Vec<Value> = pulls.iter().enumerate().skip(1).map(|(i, m)| json!({"threshold": if i == 1 { 0.65 } else { 0.9 }, "model": one(m)})).collect();
                    json!({"type": "minecraft:condition", "property": "minecraft:using_item", "on_false": still,
                        "on_true": {"type": "minecraft:range_dispatch", "property": "minecraft:use_duration", "scale": 1.0 / draw,
                            "fallback": one(&pulls[0]), "entries": entries}})
                };
                m.write(&format!("assets/{ns}/items/{path}.json"), &json!({"model": item_model}));
            } else if let Some(kind) = item["gear"]["kind"].as_str() {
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
                if slot.is_none() {
                    // The blows a second: the mod's own timing (LOTR's ticks between blows), else the game's for the kind (a
                    // sword 1.6, an axe 0.9, a pickaxe 1.2, a shovel and a hoe 1.0); the player's base is 4.
                    let per_second = gear["cooldown"].as_f64().filter(|t| *t > 0.0).map(|t| 20.0 / t).unwrap_or(match kind {
                        "sword" => 1.6,
                        "axe" => 0.9,
                        "pickaxe" => 1.2,
                        _ => 1.0,
                    });
                    attributes.push(json!({"type": "minecraft:attack_speed", "id": "minecraft:base_attack_speed", "amount": per_second - 4.0, "operation": "add_value", "slot": "mainhand"}));
                    // Its reach (a spear's longer, a dagger's shorter): of the player's 3 blocks.
                    if let Some(reach) = gear["reach"].as_f64().filter(|r| (*r - 1.0).abs() > 0.01) {
                        attributes.push(json!({"type": "minecraft:entity_interaction_range", "id": "minecraft:base_entity_interaction_range", "amount": 3.0 * (reach - 1.0), "operation": "add_value", "slot": "mainhand"}));
                    }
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
            m.names.insert(format!("item.{ns}.{path}"), shown.unwrap_or_else(|| title(&path)));
            ids.insert((id.to_string(), meta_n), format!("{ns}:{path}"));
            built.item_ids.insert(format!("{id}|{meta_n}"), format!("{ns}:{path}"));
            if let Some(creature) = meta["spawns"].as_str() {
                egg_of.insert(creature.to_string(), format!("{ns}:{path}"));
            }
            match item["ammo"].as_str() {
                Some("bolt") => {
                    built.bolts.insert(format!("{ns}:{path}"));
                }
                Some("arrow") => built.arrows.entry(ns.clone()).or_default().push(format!("{ns}:{path}")),
                _ => {}
            }
            if let Some(tab) = item["tab"].as_str() {
                tabs.entry((ns.clone(), tab.to_string())).or_default().push(format!("{ns}:{path}"));
            }
            built.items += 1;
        }
    }
    // The mods' arrows are arrows: bows (theirs and the game's) shoot them.
    for (ns, arrows) in std::mem::take(&mut built.arrows) {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write("data/minecraft/tags/item/arrows.json", &json!({"replace": false, "values": arrows}));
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
        // A bed drops one item, from its foot (the head drops nothing, as in 1.7.10).
        let condition = if path.ends_with("_native_bed") {
            json!({"type": "minecraft:all_of", "terms": [
                {"type": "minecraft:survives_explosion"},
                {"type": "minecraft:block_state_property", "block": own, "properties": {"part": "foot"}}]})
        } else {
            json!({"type": "minecraft:survives_explosion"})
        };
        m.write(
            &format!("data/{ns}/loot_table/blocks/{path}.json"),
            &json!({"type": "minecraft:block", "pools": [{
                "rolls": 1,
                "condition": condition,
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
        // The tab's own title and icon, as 1.7.10 shows them.
        // (Two mods may have a tab of one label: the one whose icon is of this mod.)
        let info = &content["tabs"][&label];
        let info = if info["icon"][0].as_str().is_some_and(|id| split(id).0 == ns) { info } else { &Value::Null };
        let icon = info["icon"][0]
            .as_str()
            .and_then(|id| {
                let key = format!("{id}|{}", info["icon"][1].as_i64().unwrap_or(0));
                built.item_ids.get(&key).or_else(|| built.reverse.get(&key)).cloned()
            })
            .or_else(|| items.first().cloned())
            .unwrap_or_default();
        let title = info["title"].as_str().map_or_else(|| format!("{} {}", ns.to_uppercase(), shown.trim()).trim().to_string(), str::to_string);
        m.write(
            &format!("data/{ns}/horizon/creative_tab/{name}.json"),
            &json!({"title": title, "icon": icon, "items": items}),
        );
    }
    // This game goes by these tags for where the rain falls, and for the top of the ground: it rained in every house of a
    // mod's blocks.
    for ns in roofs.keys().map(|k| k.0.clone()).collect::<std::collections::BTreeSet<_>>() {
        let of = |leaves: bool| roofs.get(&(ns.clone(), leaves)).cloned().unwrap_or_default();
        let (firm, leaves) = (of(false), of(true));
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        let every = [firm.clone(), leaves].concat();
        m.write("data/minecraft/tags/block/blocks_motion_in_heightmap_no_leaves.json", &json!({"values": firm}));
        m.write("data/minecraft/tags/block/blocks_motion_in_heightmap.json", &json!({"values": every}));
    }
    for (ns, blocks) in pots {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write("data/minecraft/tags/block/flower_pots.json", &json!({"values": blocks}));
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
        // A fence or a wall joins the fence gates (the mod's own, of a wood each, and vanilla's).
        if kind == "fence" || kind == "wall" {
            blocks.extend(gates.get(&ns).into_iter().flatten().cloned());
            blocks.push("#minecraft:fence_gates".into());
        }
        m.write(&format!("data/{ns}/tags/block/{kind}_joins.json"), &json!({"values": blocks}));
    }
    for ((ns, tool), blocks) in mineable {
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        m.write(&format!("data/minecraft/tags/block/mineable/{tool}.json"), &json!({"values": blocks}));
    }
    let mut count = 0;
    for recipe in content["recipes"].as_array().into_iter().flatten() {
        let Some((ns, path, file)) = recipe_file(recipe, &ids) else { continue };
        let m = mods.entry(ns.clone()).or_insert_with(|| Mod::new(&ns));
        if m.files.contains_key(&format!("data/{ns}/recipe/{path}.json")) {
            continue;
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
        // The mob's own type here (`/summon lotr:hobbit`, its egg, and the type its runtime mob is shown as): a giant's
        // copy, the mob with no ways of its own (no goals, conversions, pickups or burning; no screen of its own, as a
        // villager's or a trader's would open), in the body their game gives it (a person's, until measured) and its
        // shadow as wide as it is. Its look, moves, health and what a click does are the runtime's.
        let mut declaration = json!({"template": "minecraft:giant", "width": 0.6, "height": 1.95, "eye_height": 1.74, "shadow_radius": 0.3});
        // Its own body, as their game makes one: hitbox, eyes, health, armour, spawn category and fire.
        if let Some(body) = content["bodies"].get(name).and_then(Value::as_array)
            && let [w, h, eye, health, armour, category, fire, rest @ ..] = body.as_slice()
            && let (Some(w), Some(h), Some(eye)) = (w.as_f64(), h.as_f64(), eye.as_f64())
        {
            declaration["width"] = json!(w);
            declaration["height"] = json!(h);
            declaration["shadow_radius"] = json!((w * 0.5).clamp(0.1, 3.0));
            declaration["eye_height"] = json!(eye.min(h));
            if let Some(category) = category.as_str() {
                declaration["category"] = json!(category);
            }
            if let Some(fire) = fire.as_bool() {
                declaration["fire_immune"] = json!(fire);
            }
            // Where a rider sits (`getMountedYOffset`: a rider's feet half a block under it, as 1.7.10 seats a player;
            // here, above the player's own vehicle attachment of 0.6).
            if let Some(mounted) = rest.first().and_then(Value::as_f64).filter(|v| v.is_finite() && *v > 0.0 && *v < 64.0) {
                declaration["passenger_attachments"] = json!([[0.0, mounted + 0.1, 0.0]]);
            }
            let mut attributes = serde_json::Map::new();
            if let Some(health) = health.as_f64().filter(|v| v.is_finite() && *v > 0.0) {
                attributes.insert("minecraft:max_health".into(), json!(health));
            }
            if let Some(armour) = armour.as_f64().filter(|v| v.is_finite() && *v >= 0.0) {
                attributes.insert("minecraft:armor".into(), json!(armour));
            }
            if !attributes.is_empty() {
                declaration["attributes"] = Value::Object(attributes);
            }
        }
        m.write(&format!("data/{ns}/horizon/entity_type/{path}.json"), &declaration);
        // Its spawn egg (what picking it gives, and what spawns it): the egg's use makes the type, which the runtime then
        // makes as its own mob.
        m.write(&format!("data/{ns}/horizon/item/{path}_spawn_egg.json"), &json!({"template": "minecraft:zombie_spawn_egg", "components": {"minecraft:entity_data": {"id": id}}}));
        // Its own egg, as their game draws it (its colours on the egg and spots), else a villager's.
        let own_egg = content["eggs"].get(name).and_then(Value::as_array).and_then(|e| {
            let (w, h) = (e.first()?.as_u64()? as u32, e.get(1)?.as_u64()? as u32);
            let rgba = base64_decode(e.get(2)?.as_str()?)?;
            if rgba.len() != (w * h * 4) as usize {
                return None;
            }
            let mut out = Vec::new();
            let mut encoder = png::Encoder::new(&mut out, w, h);
            encoder.set_color(png::ColorType::Rgba);
            encoder.set_depth(png::BitDepth::Eight);
            encoder.write_header().ok()?.write_image_data(&rgba).ok()?;
            Some(out)
        });
        if let Some(png) = own_egg {
            m.files.insert(format!("assets/{ns}/textures/item/{path}_spawn_egg.png"), png);
            m.write(
                &format!("assets/{ns}/models/item/{path}_spawn_egg.json"),
                &json!({"parent": "minecraft:item/generated", "textures": {"layer0": format!("{ns}:item/{path}_spawn_egg")}}),
            );
            m.write(
                &format!("assets/{ns}/items/{path}_spawn_egg.json"),
                &json!({"model": {"type": "minecraft:model", "model": format!("{ns}:item/{path}_spawn_egg")}}),
            );
        } else {
        m.write(
                &format!("assets/{ns}/items/{path}_spawn_egg.json"),
                &json!({"model": {"type": "minecraft:model", "model": "minecraft:item/villager_spawn_egg"}}),
            );
        }
        m.names.insert(format!("item.{ns}.{path}_spawn_egg"), format!("{} Spawn Egg", lang.get(&format!("entity.{name}.name")).cloned().unwrap_or_else(|| title(&path))));
        if let Some(egg) = egg_of.get(name) {
            built.eggs.insert(id.clone(), egg.clone());
        }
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

/// A 1.7.10 vanilla item's name in 26.3: None when it is the same.
pub fn new_item(id: &str, meta: i64) -> Option<String> {
    flattened(id, meta).or_else(|| VANILLA.iter().find(|(old, m, _)| *old == id && (*m == -1 || *m == meta)).map(|(_, _, new)| (*new).to_owned()))
}

/// A 26.3 vanilla item's name and metadata in 1.7.10: None when it is the same (or 1.7.10 has none such).
pub fn old_item(id: &str) -> Option<(String, i64)> {
    use std::collections::HashMap;
    static OLD: std::sync::LazyLock<HashMap<String, (String, i64)>> = std::sync::LazyLock::new(|| {
        let mut all = HashMap::new();
        for name in FLATTENED {
            for meta in 0..16 {
                let old = format!("minecraft:{name}");
                if let Some(new) = flattened(&old, meta) {
                    all.entry(new).or_insert((old, meta));
                }
            }
        }
        for (old, meta, new) in VANILLA {
            all.entry((*new).to_owned()).or_insert(((*old).to_owned(), (*meta).max(0)));
        }
        all
    });
    OLD.get(id).cloned()
}

/// The names [`flattened`] knows.
const FLATTENED: [&str; 30] = [
    "wool", "carpet", "stained_glass", "stained_glass_pane", "stained_hardened_clay", "hardened_clay", "dye", "planks", "sapling", "wooden_slab",
    "leaves", "leaves2", "log", "log2", "stone", "stonebrick", "sandstone", "quartz_block", "sand", "dirt", "cobblestone_wall", "stone_slab", "fish",
    "cooked_fished", "red_flower", "golden_apple", "noteblock", "skull", "reeds", "brick_block",
];

#[cfg(test)]
mod name_tests {
    use super::{new_item, old_item};

    #[test]
    fn an_items_name_goes_to_1710_and_comes_back() {
        assert_eq!(old_item("minecraft:spruce_planks"), Some(("minecraft:planks".into(), 1)));
        assert_eq!(old_item("minecraft:red_dye"), Some(("minecraft:dye".into(), 1)));
        assert_eq!(old_item("minecraft:charcoal"), Some(("minecraft:coal".into(), 1)));
        assert_eq!(old_item("minecraft:sugar_cane"), Some(("minecraft:reeds".into(), 0)));
        assert_eq!(old_item("minecraft:diamond"), None);
        for new in ["minecraft:oak_log", "minecraft:acacia_log", "minecraft:light_gray_wool", "minecraft:cod", "minecraft:bone_meal", "minecraft:stone_bricks"] {
            let (old, meta) = old_item(new).expect(new);
            assert_eq!(new_item(&old, meta).as_deref(), Some(new));
        }
    }
}

/// 1.7.10's vanilla items under the names 26.3 has them by: `(id, metadata)`; metadata `-1`
/// is any. What is not here keeps its name when it is the same, and the recipe is left out
/// when the new id is not one of the mods' (checked against `VANILLA`).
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
    ("minecraft:wooden_slab", 0, "minecraft:oak_slab"),
    ("minecraft:fence", 0, "minecraft:oak_fence"),
    ("minecraft:fence_gate", 0, "minecraft:oak_fence_gate"),
    ("minecraft:wooden_door", 0, "minecraft:oak_door"),
    ("minecraft:oak_stairs", 0, "minecraft:oak_stairs"),
    ("minecraft:wool", 0, "minecraft:white_wool"),
    ("minecraft:sapling", 0, "minecraft:oak_sapling"),
    ("minecraft:leaves", 0, "minecraft:oak_leaves"),
    ("minecraft:stonebrick", 0, "minecraft:stone_bricks"),
    ("minecraft:brick_block", 0, "minecraft:bricks"),
    ("minecraft:brick", 0, "minecraft:brick"),
    ("minecraft:netherbrick", 0, "minecraft:nether_brick"),
    ("minecraft:reeds", 0, "minecraft:sugar_cane"),
    ("minecraft:glass_pane", 0, "minecraft:glass_pane"),
    ("minecraft:iron_door", 0, "minecraft:iron_door"),
    ("minecraft:lit_pumpkin", 0, "minecraft:jack_o_lantern"),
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
    ("minecraft:cooked_beef", 0, "minecraft:cooked_beef"),
    ("minecraft:cooked_porkchop", 0, "minecraft:cooked_porkchop"),
    ("minecraft:cooked_chicken", 0, "minecraft:cooked_chicken"),
];

/// 1.7.10's colours by metadata (wool, glass, clay, carpet), in 26.3's names.
const COLORS: [&str; 16] = [
    "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown",
    "green", "red", "black",
];

/// A vanilla item whose name 1.7.10 gave by metadata (colours, wood kinds, stone kinds) as 26.3's name, or
/// `None` when the id and metadata are not one of those.
fn flattened(id: &str, meta: i64) -> Option<String> {
    let name = id.strip_prefix("minecraft:")?;
    let color = usize::try_from(meta).ok().filter(|m| *m < 16).map(|m| COLORS[m]);
    let woods = ["oak", "spruce", "birch", "jungle", "acacia", "dark_oak"];
    let wood = usize::try_from(meta).ok().filter(|m| *m < 6).map(|m| woods[m]);
    let by = |names: &[&str]| usize::try_from(meta).ok().and_then(|m| names.get(m)).map(|n| format!("minecraft:{n}"));
    Some(match name {
        "wool" => format!("minecraft:{}_wool", color?),
        "carpet" => format!("minecraft:{}_carpet", color?),
        "stained_glass" => format!("minecraft:{}_stained_glass", color?),
        "stained_glass_pane" => format!("minecraft:{}_stained_glass_pane", color?),
        "stained_hardened_clay" => format!("minecraft:{}_terracotta", color?),
        "hardened_clay" => "minecraft:terracotta".into(),
        // Dye by its own order: ink, red, green, cocoa, lapis, purple, cyan, light gray, gray, pink, lime, yellow,
        // light blue, magenta, orange, bone meal.
        "dye" => by(&[
            "ink_sac", "red_dye", "green_dye", "cocoa_beans", "lapis_lazuli", "purple_dye", "cyan_dye", "light_gray_dye", "gray_dye",
            "pink_dye", "lime_dye", "yellow_dye", "light_blue_dye", "magenta_dye", "orange_dye", "bone_meal",
        ])?,
        "planks" => format!("minecraft:{}_planks", wood?),
        "sapling" => format!("minecraft:{}_sapling", wood?),
        "wooden_slab" => format!("minecraft:{}_slab", wood?),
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
        "stone_slab" => by(&["smooth_stone_slab", "sandstone_slab", "", "cobblestone_slab", "brick_slab", "stone_brick_slab", "nether_brick_slab", "quartz_slab"])
            .filter(|n| n != "minecraft:")?,
        "fish" => by(&["cod", "salmon", "tropical_fish", "pufferfish"])?,
        "cooked_fished" => by(&["cooked_cod", "cooked_salmon"])?,
        "red_flower" => by(&["poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy"])?,
        "golden_apple" => by(&["golden_apple", "enchanted_golden_apple"])?,
        "noteblock" => "minecraft:note_block".into(),
        // A skull by its kind; any (32767) as the skeleton's, the first.
        "skull" => by(&["skeleton_skull", "wither_skeleton_skull", "zombie_head", "player_head", "creeper_head"])
            .or_else(|| (meta == 32767 || meta < 0).then(|| "minecraft:skeleton_skull".into()))?,
        _ => return None,
    })
}

/// The id a recipe names, in the new names: a mod's from `ids`, vanilla's from [`VANILLA`] or as
/// it is when its metadata does not matter. `None` for what has no id here.
fn recipe_id(entry: &Value, ids: &BTreeMap<(String, i64), String>) -> Option<String> {
    let id = entry[0].as_str()?;
    let meta = entry[1].as_i64().unwrap_or(0);
    if id.starts_with("minecraft:") {
        let meta = if meta == 32767 { 0 } else { meta };
        if let Some(to) = flattened(id, meta) {
            return Some(to);
        }
        if let Some((_, _, to)) = VANILLA.iter().find(|(i, m, _)| *i == id && (*m == meta || *m == -1)) {
            return Some((*to).into());
        }
        return (meta == 0 || meta == 32767).then(|| id.to_string());
    }
    let key = |m| ids.get(&(id.to_string(), m)).cloned();
    key(meta).or_else(|| if meta == 32767 { key(0) } else { None })
}

/// A recipe as a 26.3 recipe file: its namespace, its file name and the JSON.
fn recipe_file(recipe: &Value, ids: &BTreeMap<(String, i64), String>) -> Option<(String, String, Value)> {
    let out = recipe_id(&recipe["out"], ids)?;
    let count = recipe["out"][2].as_i64().unwrap_or(1).max(1);
    let (ns, path) = out.split_once(':')?;
    if ns == "minecraft" {
        return None;
    }
    let result = json!({"id": out, "count": count});
    let kind = recipe["kind"].as_str()?;
    let inputs = recipe["in"].as_array()?;
    match kind {
        "smelting" => {
            let ingredient = recipe_id(&inputs[0], ids)?;
            Some((
                ns.into(),
                format!("{path}_smelting"),
                json!({"type": "minecraft:smelting", "ingredient": ingredient,
                       "result": {"id": out}, "experience": 0.1, "cookingtime": 200}),
            ))
        }
        "shapeless" => {
            let ingredients: Option<Vec<String>> =
                inputs.iter().filter(|i| !i.is_null()).map(|i| recipe_id(i, ids)).collect();
            Some((
                ns.into(),
                path.into(),
                json!({"type": "minecraft:crafting_shapeless", "ingredients": ingredients?, "result": result}),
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
            for row in 0..h {
                let mut line = String::new();
                for col in 0..w {
                    let cell = &inputs[row * w + col];
                    if cell.is_null() {
                        line.push(' ');
                        continue;
                    }
                    let id = recipe_id(cell, ids)?;
                    let next = (b'A' + letters.len() as u8) as char;
                    let letter = *letters.entry(id.clone()).or_insert(next);
                    key.insert(letter.to_string(), json!(id));
                    line.push(letter);
                }
                pattern.push(line);
            }
            Some((
                ns.into(),
                path.into(),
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
            // An item shown as one of vanilla's blocks (LOTR's armour stand, as planks) names it by the blocks' sheet.
            let on = |sheet: &str| vanilla_file(&format!("assets/minecraft/textures/{sheet}/{path}.png")).is_some();
            let kind = if kind == "item" && !on("items") && on("blocks") { "block" } else { kind };
            return format!("minecraft:{kind}/{}", modern_texture(path));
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

/// The faces of a six node, as its state names them, and the plate a part on each is aimed at by. `volume`: the part on
/// the floor fills the block (a tall lamp).
const SIDED: [(&str, [f64; 6]); 7] = [
    ("down", [0.0, 0.0, 0.0, 1.0, 0.1875, 1.0]),
    ("east", [0.8125, 0.0, 0.0, 1.0, 1.0, 1.0]),
    ("north", [0.0, 0.0, 0.0, 1.0, 1.0, 0.1875]),
    ("south", [0.0, 0.0, 0.8125, 1.0, 1.0, 1.0]),
    ("up", [0.0, 0.8125, 0.0, 1.0, 1.0, 1.0]),
    ("volume", [0.0, 0.0, 0.0, 1.0, 1.0, 1.0]),
    ("west", [0.0, 0.0, 0.0, 0.1875, 1.0, 1.0]),
];

/// How bright a six node is (a lamp in it), in the steps its state tells apart.
const GLOWS: [&str; 4] = ["0", "5", "10", "15"];

/// The plates of every combination of faces with a part. With none known (yet) the floor's.
fn sided_shapes() -> Value {
    let mut values = serde_json::Map::new();
    for on in 0..1u32 << SIDED.len() {
        let has = |i: usize| on & (1 << i) != 0;
        let key: Vec<&str> = (0..SIDED.len()).map(|i| if has(i) { "true" } else { "false" }).collect();
        let mut plates: Vec<[f64; 6]> = SIDED.iter().enumerate().filter(|(i, _)| has(*i)).map(|(_, (_, plate))| *plate).collect();
        if plates.is_empty() {
            plates.push(SIDED[0].1);
        }
        values.insert(key.join(","), json!(plates));
    }
    let properties: Vec<&str> = SIDED.iter().map(|(face, _)| *face).collect();
    json!({"properties": properties, "values": values, "default": [SIDED[0].1]})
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

/// Standard base64 (the egg pixels their game sends).
fn base64_decode(text: &str) -> Option<Vec<u8>> {
    let value = |c: u8| -> Option<u32> {
        Some(match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        } as u32)
    };
    let bytes: Vec<u8> = text.bytes().filter(|c| *c != b'=' && !c.is_ascii_whitespace()).collect();
    let mut out = Vec::with_capacity(bytes.len() * 3 / 4);
    for chunk in bytes.chunks(4) {
        let mut n = 0u32;
        for (i, c) in chunk.iter().enumerate() {
            n |= value(*c)? << (18 - 6 * i);
        }
        let take = chunk.len().saturating_sub(1);
        out.extend_from_slice(&n.to_be_bytes()[1..1 + take]);
    }
    Some(out)
}

/// The 1.7.10 game's own jar (its vanilla textures), set before a build.
static VANILLA_JAR: std::sync::Mutex<Option<PathBuf>> = std::sync::Mutex::new(None);

/// A file of the vanilla 1.7.10 jar (one of its textures this game no longer has).
fn vanilla_file(name: &str) -> Option<Vec<u8>> {
    let path = VANILLA_JAR.lock().unwrap_or_else(|e| e.into_inner()).clone()?;
    let mut zip = zip::ZipArchive::new(std::fs::File::open(path).ok()?).ok()?;
    let mut bytes = Vec::new();
    zip.by_name(name).ok()?.read_to_end(&mut bytes).ok()?;
    Some(bytes)
}

/// The vanilla arrow (16x16 RGBA) and where vanilla's bow has it at each of its three draw stages (its offset).
fn vanilla_arrow() -> Option<(Vec<u8>, [(i32, i32); 3])> {
    static MADE: std::sync::OnceLock<Option<(Vec<u8>, [(i32, i32); 3])>> = std::sync::OnceLock::new();
    MADE.get_or_init(|| {
        let path = VANILLA_JAR.lock().unwrap_or_else(|e| e.into_inner()).clone()?;
        let mut zip = zip::ZipArchive::new(std::fs::File::open(path).ok()?).ok()?;
        let mut read = |name: &str| -> Option<(usize, usize, Vec<u8>)> {
            let mut bytes = Vec::new();
            zip.by_name(&format!("assets/minecraft/textures/items/{name}.png")).ok()?.read_to_end(&mut bytes).ok()?;
            decode_rgba(&bytes)
        };
        let (aw, ah, arrow) = read("arrow")?;
        if aw != 16 || ah != 16 {
            return None;
        }
        let shown: usize = arrow.chunks(4).filter(|p| p[3] > 0).count();
        let mut offsets = [(0, 0); 3];
        for (stage, offset) in offsets.iter_mut().enumerate() {
            let (bw, bh, bow) = read(&format!("bow_pulling_{stage}"))?;
            if bw != 16 || bh != 16 {
                return None;
            }
            // The offset at which most of the arrow's pixels are the bow's (same colour, near enough).
            let mut best = (0usize, (0, 0));
            for dy in -8..=8i32 {
                for dx in -8..=8i32 {
                    let mut same = 0;
                    for y in 0..16i32 {
                        for x in 0..16i32 {
                            let a = ((y * 16 + x) * 4) as usize;
                            let (tx, ty) = (x + dx, y + dy);
                            if arrow[a + 3] == 0 || !(0..16).contains(&tx) || !(0..16).contains(&ty) {
                                continue;
                            }
                            let b = ((ty * 16 + tx) * 4) as usize;
                            if bow[b + 3] > 0 && (0..3).all(|c| (i32::from(arrow[a + c]) - i32::from(bow[b + c])).abs() <= 12) {
                                same += 1;
                            }
                        }
                    }
                    if same > best.0 {
                        best = (same, (dx, dy));
                    }
                }
            }
            if best.0 * 2 < shown {
                return None;
            }
            *offset = best.1;
        }
        Some((arrow, offsets))
    })
    .clone()
}

/// A bow's draw texture (`stage` 0..2) with the vanilla arrow painted on where vanilla's bow has it (scaled to the
/// texture's size: LOTR's large bows are 32 pixels).
fn nocked_arrow(bow: &[u8], stage: usize) -> Option<Vec<u8>> {
    let (w, h, mut base) = decode_rgba(bow)?;
    if w != h || w % 16 != 0 {
        return None;
    }
    let (arrow, offsets) = vanilla_arrow()?;
    let scale = w / 16;
    let (dx, dy) = *offsets.get(stage)?;
    for y in 0..16i32 {
        for x in 0..16i32 {
            let a = ((y * 16 + x) * 4) as usize;
            let (tx, ty) = (x + dx, y + dy);
            if arrow[a + 3] == 0 || !(0..16).contains(&tx) || !(0..16).contains(&ty) {
                continue;
            }
            for sy in 0..scale {
                for sx in 0..scale {
                    let i = ((ty as usize * scale + sy) * w + tx as usize * scale + sx) * 4;
                    base[i..i + 4].copy_from_slice(&arrow[a..a + 4]);
                }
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
