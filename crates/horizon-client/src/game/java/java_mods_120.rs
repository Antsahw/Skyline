// game-module-cfg: feature = "java-mods-120"
//! Fabric 1.20.1 mods (docs/java-bridge-120.md, phase 2): when `mods-java-1.20.1/` beside
//! `options.txt` holds jars, their blocks, items and assets become content mods the game loads
//! like any other. The jars run unmodified in a JVM of their own (horizon-jvm-remote's
//! `boot120`), which writes what they register; `content120` turns each jar into a content mod.
//! The result is cached under the jars' stamp, so a start with the same mods starts no Java.
//!
//! Needs, on this machine, what Mojang's files make (never shipped): `fetch120.py`'s folder
//! (`HORIZON_120_CACHE`, default `~/.cache/horizon-120`) and `build120.sh`'s platform jar in it.
//! Without them the game says which command to run and starts without the 1.20.1 mods.
//! Behaviour (phase 3): the runtime stays up after the content is made (or starts in the
//! background when the content came from the cache), and a right-click on one of the mods'
//! blocks, or with one of their items, runs the mods' own code there on this world's blocks
//! (`java120_use_block`, at ServerPlayerGameMode.useItemOn's head), on Horizon's blocks and
//! block entities (phase 3b: a mod's own block entity is kept as opaque NBT). What a mod drops
//! or ejects, ticking machines and menus are the next steps.

use horizon_jvm_remote::boot120::{self, Fabric120, Loader, Runtime120, Side};
use horizon_jvm_remote::mirror120::{SetBlock, SetBlockEntity, SpawnItem, UseBlock, World120};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// The running 1.20.1 runtimes, once booted, by loader (`Loader::index`): Fabric's mods in one
/// JVM, Forge's in another (docs/java-bridge-120-forge.md).
static RUNTIMES: [Mutex<Option<Runtime120>>; 2] = [Mutex::new(None), Mutex::new(None)];

/// The loaders whose mods this game runs, the first being the one a call not routed to either
/// goes to.
static LOADERS: Mutex<Vec<Loader>> = Mutex::new(Vec::new());

thread_local! {
    /// The runtime this thread's calls go to ([`route`]); none: the first of [`LOADERS`].
    static CURRENT: std::cell::Cell<Option<Loader>> = const { std::cell::Cell::new(None) };
}

/// The loaders whose mods this game runs.
pub(in crate::game) fn loaders() -> Vec<Loader> {
    LOADERS.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

/// The runtime this thread's calls go to now: the one [`route`] chose, else the first.
pub(in crate::game) fn runtime() -> &'static Mutex<Option<Runtime120>> {
    &RUNTIMES[current().index()]
}

/// This thread's calls going to `loader`'s runtime while it lives; the one before after.
pub(in crate::game) struct Route(Option<Loader>);

impl Drop for Route {
    fn drop(&mut self) {
        CURRENT.with(|c| c.set(self.0));
    }
}

/// Routes this thread's calls to `loader`'s runtime ([`Route`]).
pub(in crate::game) fn route(loader: Loader) -> Route {
    Route(CURRENT.with(|c| c.replace(Some(loader))))
}

/// Routes this thread's calls to the runtime whose mods own `id` (`ns:path`): its namespace's.
/// An id of neither (vanilla's) leaves them where they were.
pub(in crate::game) fn route_id(id: &str) -> Route {
    match owner(id) {
        Some(loader) => route(loader),
        None => Route(CURRENT.with(|c| c.get())),
    }
}

/// The runtime this thread's calls go to now.
pub(in crate::game) fn current() -> Loader {
    CURRENT
        .with(|c| c.get())
        .or_else(|| loaders().first().copied())
        .unwrap_or(Loader::Fabric)
}

/// Where the Forge runtime's mobs' ids start (`Entities120.FORGE_FIRST_ID`): the upper half of
/// the mods' range (`mobs::IDS`), the Fabric runtime's the lower.
pub(in crate::game) const FORGE_IDS: i32 = 0x7c00_0000;

/// The runtime whose mob entity `id` is.
pub(in crate::game) fn loader_of_entity(id: i32) -> Loader {
    if id >= FORGE_IDS {
        Loader::Forge
    } else {
        Loader::Fabric
    }
}

/// The loader whose mods own `id`'s namespace.
pub(in crate::game) fn owner(id: &str) -> Option<Loader> {
    let (ns, _) = id.split_once(':')?;
    OWNERS
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()?
        .get(ns)
        .copied()
}

/// The 1.20.1 mods' namespaces (their content mods' `assets/`): what routes a click to them.
static NAMESPACES: Mutex<Option<HashSet<String>>> = Mutex::new(None);

/// Which runtime's mods each of those namespaces is.
static OWNERS: Mutex<Option<HashMap<String, Loader>>> = Mutex::new(None);

/// How many ticks each of the mods' blocks with no shape kept has been asked for one since the
/// game started, by dimension: up to [`SHAPE_TRIES`].
static SHAPE_ASKED: Mutex<Option<HashMap<(String, [i32; 3]), u8>>> = Mutex::new(None);
/// The mods' blocks whose kept shape has gone to the clients since the game started.
static SHAPE_SENT: Mutex<Option<HashSet<(String, [i32; 3])>>> = Mutex::new(None);
/// Sends the kept shapes again from the next tick (a player left: the next to join has none).
pub(in crate::game) fn forget_sent_shapes() {
    *SHAPE_SENT.lock().unwrap_or_else(|e| e.into_inner()) = None;
}
/// A second of ticks: a block entity the runtime hasn't read by then has no shape of its own.
const SHAPE_TRIES: u8 = 20;

/// Whether `id` (an item or block) is one of the 1.20.1 mods'.
pub(in crate::game) fn is_mods_id(id: &str) -> bool {
    let namespaces = NAMESPACES.lock().unwrap_or_else(|e| e.into_inner());
    id.split_once(':')
        .is_some_and(|(ns, _)| namespaces.as_ref().is_some_and(|n| n.contains(ns)))
}

/// The folder beside `options.txt` that holds the 1.20.1 Fabric mods.
pub(in crate::game) const DIR: &str = "mods-java-1.20.1";

/// The folder beside `options.txt` that holds the 1.20.1 Forge mods (docs/java-bridge-120-forge.md):
/// they run in a Forge JVM of their own.
pub(in crate::game) const FORGE_DIR: &str = "mods-java-forge-1.20.1";

/// The 1.20.1 loaders whose mods this game runs, and their folders: Fabric's when
/// `mods-java-1.20.1/` has jars, Forge's when `mods-java-forge-1.20.1/` has; each runs in a JVM of
/// its own, both at once.
fn chosen() -> Vec<(Loader, PathBuf)> {
    [(Loader::Fabric, DIR), (Loader::Forge, FORGE_DIR)]
        .into_iter()
        .map(|(loader, dir)| (loader, super::Game::options_path().with_file_name(dir)))
        .filter(|(_, dir)| !jars(dir).is_empty())
        .collect()
}

/// The runtime's own folder under the cache (its game folder, the content it made).
fn runtime_home(loader: Loader) -> PathBuf {
    super::mods::horizon_cache().join(match loader {
        Loader::Fabric => "java-120",
        Loader::Forge => "java-120-forge",
    })
}

/// The bridge's platform jar for `loader` (build120.sh's, build120forge.sh's).
fn platform_jar(loader: Loader) -> PathBuf {
    install().join(match loader {
        Loader::Fabric => "horizon/platform120.jar",
        Loader::Forge => "horizon/platform120-forge.jar",
    })
}

/// The jars in `dir`, sorted.
fn jars(dir: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    out.sort();
    let (kept, left) = horizon_jvm_remote::engine_mods::split(&out);
    static SAID: Mutex<Vec<PathBuf>> = Mutex::new(Vec::new());
    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
    for one in left {
        if !said.contains(&one.jar) {
            log::warn!("1.20.1 mods: {}", one.line());
            said.push(one.jar);
        }
    }
    if !kept.is_empty() {
        owner::require();
    }
    kept
}

/// The folder Fabric reads `dir`'s mods from: itself, or one of links to those not left out ([`jars`]).
fn kept_folder(dir: &Path, home: &Path) -> Result<PathBuf, String> {
    let kept = jars(dir);
    let all = std::fs::read_dir(dir).into_iter().flatten().flatten();
    if all.filter(|e| e.path().extension().is_some_and(|x| x == "jar")).count() == kept.len() {
        return Ok(dir.to_path_buf());
    }
    let folder = home.join("mods-kept");
    let _ = std::fs::remove_dir_all(&folder);
    std::fs::create_dir_all(&folder).map_err(|e| format!("{}: {e}", folder.display()))?;
    for jar in kept {
        let Some(name) = jar.file_name() else {
            continue;
        };
        let to = folder.join(name);
        std::fs::hard_link(&jar, &to)
            .or_else(|_| std::fs::copy(&jar, &to).map(|_| ()))
            .map_err(|e| format!("{}: {e}", to.display()))?;
    }
    Ok(folder)
}

/// fetch120.py's folder for 1.20.1.
fn install() -> PathBuf {
    std::env::var_os("HORIZON_120_CACHE")
        .map(PathBuf::from)
        // fetch120.py's `~/.cache/horizon-120`: Windows has the home in USERPROFILE, not HOME.
        .or_else(|| {
            std::env::var_os("HOME")
                .or_else(|| std::env::var_os("USERPROFILE"))
                .map(|h| PathBuf::from(h).join(".cache").join("horizon-120"))
        })
        .unwrap_or_default()
        .join("1.20.1")
}

/// The content mods made from the jars in `mods-java-1.20.1/`, for the game's content root over
/// `base` (the prepared tables): read back from the cache when the jars are the ones they were
/// made from, else made now with the 1.20.1 runtime (stopped again after).
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    let chosen = chosen();
    *LOADERS.lock().unwrap_or_else(|e| e.into_inner()) = chosen.iter().map(|(l, _)| *l).collect();
    // Each loader's content is made in its own runtime, so the two are made side by side (a
    // Fabric and a Forge set of mods took 21 s + 31 s one after the other). What the game reads
    // from them is taken in the loaders' order after, so it doesn't depend on which was first.
    let made: Vec<(Loader, Vec<PathBuf>)> = std::thread::scope(|scope| {
        let handles: Vec<_> = chosen
            .into_iter()
            .map(|(loader, dir)| {
                let handle = std::thread::Builder::new()
                    .name(format!("1.20.1 content {loader:?}"))
                    .spawn_scoped(scope, move || content_of(loader, dir, base));
                (loader, handle)
            })
            .collect();
        handles
            .into_iter()
            .map(|(loader, handle)| {
                let folders = match handle.map_err(|e| e.to_string()).and_then(|h| {
                    h.join()
                        .map_err(|_| "its content thread panicked".to_string())
                }) {
                    Ok(folders) => folders,
                    Err(e) => {
                        log::warn!("1.20.1 mods ({loader:?}): their content was not made: {e}");
                        not_started(loader, &e);
                        Vec::new()
                    }
                };
                (loader, folders)
            })
            .collect()
    });
    let mut all = Vec::new();
    for (loader, folders) in made {
        if !folders.is_empty() {
            let cache = runtime_home(loader).join("content");
            remember_loot(&cache);
            levels::register(&cache.join(horizon_jvm_remote::content120::WORLDGEN_PACK));
        }
        remember_namespaces(loader, &folders);
        all.extend(folders);
    }
    all
}

/// The player is told that `loader`'s mods don't run (`java_trouble`).
fn not_started(loader: Loader, error: &str) {
    horizon_jvm_remote::trouble::not_started(runtime_name(loader), error);
}

/// The name `loader`'s runtime goes by (its `Config::name`).
fn runtime_name(loader: Loader) -> &'static str {
    match loader {
        Loader::Fabric => "fabric-1.20.1",
        Loader::Forge => "forge-1.20.1",
    }
}

/// The content of `loader`'s mods in `dir`, made or from the cache, and their runtime started.
fn content_of(loader: Loader, dir: PathBuf, base: &Path) -> Vec<PathBuf> {
    let jars = jars(&dir);
    let home = runtime_home(loader);
    let cache = home.join("content");
    if let Some(folders) = horizon_jvm_remote::content120::cached(&stamped(loader, &jars), &cache) {
        remember_tints(&cache);
        remember_blocks(loader, &cache);
        log::info!(
            "1.20.1 mods: {} content mod(s) from the cache",
            folders.len()
        );
        // Their code: the runtime boots beside the game's start (clicks pass until it's up). The
        // generator waits for it (for each runtime starting), so no chunk misses their features.
        foreign_pending(true);
        let (dir, home) = (dir.clone(), home.clone());
        let started = std::thread::Builder::new()
            .name("1.20.1 runtime start".into())
            .spawn(move || {
                match start(loader, &dir, &home) {
                    Ok((runtime, _)) => keep(loader, runtime),
                    Err(e) => {
                        log::warn!("1.20.1 mods: their code doesn't run: {e}");
                        not_started(loader, &e);
                    }
                }
                foreign_pending(false);
            });
        if let Err(e) = started {
            foreign_pending(false);
            log::warn!("1.20.1 mods: their code doesn't run: {e}");
        }
        return folders;
    }
    match make(loader, &dir, &jars, base, &home, &cache) {
        Ok(folders) => {
            remember_tints(&cache);
            remember_blocks(loader, &cache);
            folders
        }
        Err(e) => {
            log::warn!("1.20.1 mods: their content was not made: {e}");
            not_started(loader, &e);
            Vec::new()
        }
    }
}

/// The pools the mods add to loot tables in code, by table (`content120::loot_added`), once the
/// content is ready.
static LOOT_ADDED: std::sync::RwLock<std::collections::BTreeMap<String, Vec<serde_json::Value>>> =
    std::sync::RwLock::new(std::collections::BTreeMap::new());

/// How many runtimes are starting: the generator waits while any is.
static STARTING: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

/// One more runtime starting (`true`) or one done (`false`): the generator's wait for the mods'
/// features lasts while any is.
pub(in crate::game) fn foreign_pending(starting: bool) {
    use std::sync::atomic::Ordering::SeqCst;
    let left = if starting {
        STARTING.fetch_add(1, SeqCst) + 1
    } else {
        STARTING.fetch_sub(1, SeqCst).saturating_sub(1)
    };
    horizon_world::worldgen::foreign::set_foreign_pending(left > 0);
}

/// Hands the mods' block tints in the content cache to the mesher (Simple Farming's fruit
/// leaves take the foliage colour).
/// Declares the regions the mods lay their biomes out in (`horizon_jvm_remote::regions`), as a native mod's are.
pub(super) fn remember_regions(cache: &Path) {
    let regions = horizon_jvm_remote::regions::read(cache);
    let biomes = regions.iter().map(|r| r.points.len()).sum::<usize>();
    if biomes > 0 {
        log::info!("Java mods: {} region(s) of biomes among vanilla's, {biomes} climates", regions.len());
    }
    horizon_client::save::biome_regions::declare_java(regions.into_iter().map(|r| {
        let owner = r.id.split(':').next().unwrap_or_default().to_owned();
        let points = r
            .points
            .into_iter()
            .map(|(biome, p)| mod_api::BiomePoint {
                biome,
                temperature: (p[0], p[1]),
                humidity: (p[2], p[3]),
                continentalness: (p[4], p[5]),
                erosion: (p[6], p[7]),
                depth: (p[8], p[9]),
                weirdness: (p[10], p[11]),
                offset: p[12],
            })
            .collect();
        mod_api::__private::BiomeRegionDeclaration::new(owner, r.id, mod_api::BiomeRegion::new(r.dimension, r.weight, points))
    }));
}

fn remember_tints(cache: &Path) {
    remember_regions(cache);
    #[cfg(feature = "java-mods-121")]
    super::java_mods_121::holding::remember_uses(cache);
    super::java_professions::remember(cache);
    let Ok(json) = std::fs::read_to_string(cache.join(horizon_jvm_remote::content120::BLOCK_TINTS))
    else {
        return;
    };
    match horizon_client::mesher::set_mod_tints(&json) {
        Ok(n) => log::info!("1.20.1 mods: tints of {n} block(s)"),
        Err(e) => log::warn!("1.20.1 mods: their block tints were not read: {e}"),
    }
}

/// Reads the pools the mods add to loot tables from the content cache.
pub(in crate::game) fn remember_loot(cache: &Path) {
    let added: std::collections::BTreeMap<String, Vec<serde_json::Value>> =
        std::fs::read(cache.join(horizon_jvm_remote::content120::LOOT_ADDED))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
    let mut all = LOOT_ADDED.write().unwrap_or_else(|e| e.into_inner());
    for (table, pools) in added {
        all.entry(table).or_default().extend(pools);
    }
}

/// A loot table as it loads (`horizon_world::loot::native_loot_table_load`): the pools the 1.20.1
/// mods add to it in code (Fabric's `LootTableEvents.MODIFY`) after its own, as Fabric adds them.
pub(crate) fn loot_table_load(id: &str, table: &mut serde_json::Value) {
    let added = LOOT_ADDED.read().unwrap_or_else(|e| e.into_inner());
    let Some(pools) = added.get(id) else {
        return;
    };
    let Some(obj) = table.as_object_mut() else {
        return;
    };
    match obj.entry("pools").or_insert_with(|| serde_json::json!([])) {
        serde_json::Value::Array(own) => own.extend(pools.iter().cloned()),
        other => *other = serde_json::Value::Array(pools.clone()),
    }
}

/// The structures the mods in a runtime's converted content add with data alone (jigsaw camps and castles), each mod's
/// folder a pack of which the generator reads only those, as the 26.3 bridge's jars.
/// A folder of the older mods' data as a pack, opened once: the world generation's shared bundle knows a pack by the opened
/// source its templates are read from, and one opened anew at each question was another pack each time.
fn opened(id: &str, dir: &Path) -> horizon_client::datapack::DataPack {
    type Opened = HashMap<(String, PathBuf), (Option<std::time::SystemTime>, horizon_client::datapack::DataPack)>;
    static OPENED: Mutex<Option<Opened>> = Mutex::new(None);
    let made = std::fs::metadata(dir).and_then(|m| m.modified()).ok();
    let mut all = OPENED.lock().unwrap_or_else(|e| e.into_inner());
    let kept = all.get_or_insert_with(HashMap::new).entry((id.to_owned(), dir.to_owned()));
    let kept = kept.or_insert_with(|| (made, horizon_client::datapack::DataPack::folder(id, dir)));
    // Made again meanwhile (another set of mods).
    if kept.0 != made {
        *kept = (made, horizon_client::datapack::DataPack::folder(id, dir));
    }
    kept.1.clone()
}

fn structures_in(content: &Path, version: &str) -> Vec<horizon_client::datapack::DataPack> {
    let mut mods: Vec<PathBuf> = std::fs::read_dir(content.join("work/mods"))
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path().join("carry"))
        .filter(|carry| {
            let spaces = std::fs::read_dir(carry.join("data")).into_iter().flatten().flatten();
            spaces.map(|ns| ns.path()).any(|ns| ns.join("worldgen/structure_set").is_dir())
        })
        .collect();
    mods.sort();
    mods.iter()
        .map(|carry| {
            let id = carry.parent().and_then(|p| p.file_name()).unwrap_or_default().to_string_lossy();
            opened(&format!("mod/{version}/{id}"), carry).structures_only()
        })
        .collect()
}

/// The older mods' own structures ([`structures_in`]), of every runtime chosen.
pub(in crate::game) fn structure_packs() -> Vec<horizon_client::datapack::DataPack> {
    let mut packs: Vec<_> = chosen()
        .into_iter()
        .flat_map(|(loader, _)| {
            let version = match loader {
                Loader::Fabric => "fabric-1.20.1",
                Loader::Forge => "forge-1.20.1",
            };
            structures_in(&runtime_home(loader).join("content"), version)
        })
        .collect();
    #[cfg(feature = "java-mods-121")]
    for (version, home) in super::java_mods_121::homes() {
        packs.extend(structures_in(&home.join("content"), version));
    }
    packs
}

/// The mods' changes to vanilla's world generation as a data pack (`content120::worldgen_pack`:
/// Terralith's overworld), which Horizon's generator and the world's biome table read under the
/// world's own packs, as Fabric adds a mod's data. None when no mod changes it.
pub(in crate::game) fn worldgen_packs() -> Vec<horizon_client::datapack::DataPack> {
    let homes = chosen().into_iter().map(|(loader, _)| {
        let name = match loader {
            Loader::Fabric => "fabric-1.20.1",
            Loader::Forge => "forge-1.20.1",
        };
        (name, runtime_home(loader))
    });
    #[cfg(feature = "java-mods-121")]
    let homes = homes.chain(super::java_mods_121::homes());
    homes
        .filter_map(|(name, home)| {
            let dir = home.join("content").join(horizon_jvm_remote::content120::WORLDGEN_PACK);
            dir.join("pack.mcmeta")
                .is_file()
                .then(|| opened(&format!("mod/{name}"), &dir))
        })
        .collect()
}

/// The namespaces under `loader`'s content mods' `assets/`, but vanilla's: theirs from now on.
fn remember_namespaces(loader: Loader, folders: &[PathBuf]) {
    mobs::remember_old_pictures(folders);
    let names: HashSet<String> = folders
        .iter()
        .flat_map(|f| {
            std::fs::read_dir(f.join("assets"))
                .into_iter()
                .flatten()
                .flatten()
        })
        .filter_map(|e| e.file_name().into_string().ok())
        .filter(|n| n != "minecraft")
        .collect();
    let mut owners = OWNERS.lock().unwrap_or_else(|e| e.into_inner());
    let owners = owners.get_or_insert_with(HashMap::new);
    for name in &names {
        // A namespace both have (a library mod in both folders) stays with the first.
        owners.entry(name.clone()).or_insert(loader);
    }
    NAMESPACES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashSet::new)
        .extend(names);
}

/// The runtime from now on: the mods' code runs in it.
/// The mods' blocks that have a block entity, and its type, from when their runtime started.
static BLOCK_ENTITIES: std::sync::RwLock<std::collections::BTreeMap<String, String>> =
    std::sync::RwLock::new(std::collections::BTreeMap::new());

/// Whether an effect is one of the 1.20.1 mods' own (its namespace is theirs): their code runs
/// it (`effects.rs`).
pub(in crate::game) fn is_effect(id: &str) -> bool {
    id.split_once(':').is_some_and(|(ns, _)| {
        ns != "minecraft"
            && NAMESPACES
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .is_some_and(|n| n.contains(ns))
    })
}

/// The type of the block entity a mod's block has (`EntityBlock.newBlockEntity`), if it has
/// one: Horizon makes it however the block is placed, as a chunk does.
pub(in crate::game) fn block_entity_type(block: &str) -> Option<String> {
    BLOCK_ENTITIES
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .get(block)
        .cloned()
}

fn keep(loader: Loader, mut runtime: Runtime120) {
    log::info!("1.20.1 mods ({loader:?}): their code runs");
    let _route = route(loader);
    worldgen::install(loader, &mut runtime);
    #[cfg(feature = "java-mods-121")]
    told::remember(loader, &mut runtime);
    mobs::know_types(&mut runtime);
    match runtime.mod_block_entity_blocks() {
        Ok(blocks) => {
            log::info!(
                "1.20.1 mods: {} block(s) of theirs with a block entity",
                blocks.len()
            );
            BLOCK_ENTITIES
                .write()
                .unwrap_or_else(|e| e.into_inner())
                .extend(blocks);
        }
        Err(e) => log::warn!("1.20.1 mods: their blocks' block entities can't be listed: {e}"),
    }
    if let Some(old) = RUNTIMES[loader.index()]
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .replace(runtime)
    {
        old.stop();
    }
}

/// What the content cache is stamped with: the mods' jars and the bridge's own platform jar,
/// which writes what the mods register. A new build of either makes the content again.
fn stamped(loader: Loader, jars: &[PathBuf]) -> Vec<PathBuf> {
    let mut all = jars.to_vec();
    all.push(platform_jar(loader));
    all
}

/// Starts the 1.20.1 runtime with the jars in `dir` and the platform jar: the runtime and its
/// report. Again with more memory when it ran out of it.
fn start(loader: Loader, dir: &Path, home: &Path) -> Result<(Runtime120, String), String> {
    let log: horizon_jvm_remote::child::Log = Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line));
    horizon_jvm_remote::heap::start(runtime_name(loader), &log, || start_once(loader, dir, home))
}

fn start_once(loader: Loader, dir: &Path, home: &Path) -> Result<(Runtime120, String), String> {
    let install = install();
    if !install.join("launch.json").exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/fetch120.py)",
            install.display()
        ));
    }
    let platform = platform_jar(loader);
    if !platform.exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/{})",
            platform.display(),
            match loader {
                Loader::Fabric => "build120.sh",
                Loader::Forge => "fetch120forge.py, then build120forge.sh",
            }
        ));
    }
    if loader == Loader::Forge {
        let config = horizon_jvm_remote::forge120::Forge120 {
            java: horizon_jvm_remote::forge120::find_java(),
            install,
            game_dir: home.join("game"),
            platform,
            mods: jars(dir),
            max_heap: horizon_jvm_remote::heap::first(jars(dir).len()),
            jvm_args: Vec::new(),
            timeout: Duration::from_secs(900),
            log: Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line)),
        };
        return horizon_jvm_remote::forge120::start(&config);
    }
    let bridge = home.join("bridge120.jar");
    horizon_jvm_remote::write_bridge120(&bridge)?;
    let config = Fabric120 {
        java: boot120::find_java(),
        install,
        bridge,
        game_dir: home.join("game"),
        mods: Some(kept_folder(dir, home)?),
        platform: Some(platform),
        side: Side::Client,
        max_heap: horizon_jvm_remote::heap::first(jars(dir).len()),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(move |line: &str| horizon_client::mods_log::write(runtime_name(loader), line)),
    };
    boot120::start(&config)
}

fn make(
    loader: Loader,
    dir: &Path,
    jars: &[PathBuf],
    base: &Path,
    home: &Path,
    cache: &Path,
) -> Result<Vec<PathBuf>, String> {
    let started = std::time::Instant::now();
    log::info!(
        "1.20.1 mods: making the content of {} jar(s) (once for this set of mods)",
        jars.len()
    );
    let (mut runtime, report) = start(loader, dir, home)?;
    log::info!(
        "1.20.1 mods: {} mods loaded",
        boot120::report_mods(&report).len()
    );
    let built = horizon_jvm_remote::content120::build(&mut runtime, jars, base, cache, &|l| {
        log::info!("{l}")
    });
    if let Err(e) = &built
        && horizon_jvm_remote::heap::again(runtime_name(loader), e)
    {
        log::info!("1.20.1 mods ({loader:?}): out of memory; made again with more");
        runtime.stop();
        return make(loader, dir, jars, base, home, cache);
    }
    // Kept: the mods' code runs in it from now on.
    keep(loader, runtime);
    let folders = built?;
    let old = horizon_jvm_remote::content120::old_entity_pictures(
        &install().join("versions/1.20.1.jar"),
        base,
        &folders,
    );
    log::info!("1.20.1 mods: {old} entity picture(s) of 1.20.1's that 26.3 has no more");
    let (put, turned) = horizon_jvm_remote::content120::old_block_files(
        &install().join("versions/1.20.1.jar"),
        base,
        &folders,
    );
    log::info!("1.20.1 mods: {put} block and item file(s) of 1.20.1's that 26.3 has no more, {turned} file(s) of theirs name one");
    // Stamped with the platform jar too: a new bridge build (build120.sh) may write more of
    // what the mods register (their creative tabs), so it makes the content again.
    let _ = std::fs::write(
        cache.join("stamp"),
        horizon_jvm_remote::content120::stamp(&stamped(loader, jars)),
    );
    log::info!(
        "1.20.1 mods: {} content mod(s) made in {} ms",
        folders.len(),
        started.elapsed().as_millis()
    );
    Ok(folders)
}

/// Whether `HORIZON_120_TRACE` is set: why a click on one of the mods' blocks went where it
/// did. Off by default (a click is frequent and this says something about every one), on for
/// working out why a mod's block does nothing, which is otherwise invisible: most of the ways
/// a click can miss the runtime leave no trace at all.
fn tracing() -> bool {
    static ON: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    *ON.get_or_init(|| std::env::var_os("HORIZON_120_TRACE").is_some())
}

/// A line for [`tracing`].
macro_rules! trace120 {
    ($($arg:tt)*) => {
        if tracing() {
            log::info!("1.20.1 mods (trace): {}", format_args!($($arg)*));
        }
    };
}

/// How long a click waits for a runtime that is busy with another call before giving up. Long
/// enough for a call on its way out (a feature placement in a chunk being generated takes
/// milliseconds, and the chunk workers step aside for a click: `worldgen_runtime`), short
/// enough that a wedged runtime doesn't hold the server's tick.
const BUSY_WAIT: Duration = Duration::from_millis(250);

/// The runtime, waited for while another call has it. None when it stayed busy: the click
/// passes, and that is said rather than left silent, because a click that quietly does nothing
/// reads as a broken mod.
/// Whether there is any 1.20.1 runtime (one busy with something is one).
pub(in crate::game) fn some_running() -> bool {
    RUNTIMES.iter().any(|r| r.try_lock().map_or(true, |r| r.is_some()))
}

pub(in crate::game) fn wait_for_runtime() -> Option<std::sync::MutexGuard<'static, Option<Runtime120>>> {
    let until = std::time::Instant::now() + BUSY_WAIT;
    // The chunk workers placing the mods' features step aside meanwhile (`worldgen_runtime`):
    // they take it again for every placement, and a lock that isn't fair let them keep it.
    let _waiting = Waiting::new();
    loop {
        match runtime().try_lock() {
            Ok(guard) => return Some(guard),
            // Another thread died holding it: its runtime is still the one to use.
            Err(std::sync::TryLockError::Poisoned(e)) => return Some(e.into_inner()),
            Err(std::sync::TryLockError::WouldBlock) => {
                if std::time::Instant::now() >= until {
                    log::warn!(
                        "1.20.1 mods: their runtime was busy for {} ms; this click did nothing",
                        BUSY_WAIT.as_millis()
                    );
                    return None;
                }
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    }
}

/// How many player-facing calls wait for the runtime now ([`wait_for_runtime`]).
static WAITING: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

/// One call counted in [`WAITING`] while it lives.
struct Waiting;

impl Waiting {
    fn new() -> Self {
        WAITING.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        Waiting
    }
}

impl Drop for Waiting {
    fn drop(&mut self) {
        WAITING.fetch_sub(1, std::sync::atomic::Ordering::SeqCst);
    }
}

/// The runtime for a chunk worker placing the mods' features: after any player-facing call
/// waiting for it (a click, a break), which a person is waiting on, then as
/// [`wait_for_runtime`]. A worker isn't held back longer than a second.
fn worldgen_runtime() -> Option<std::sync::MutexGuard<'static, Option<Runtime120>>> {
    let until = std::time::Instant::now() + Duration::from_secs(1);
    while WAITING.load(std::sync::atomic::Ordering::SeqCst) > 0 && std::time::Instant::now() < until
    {
        std::thread::sleep(Duration::from_millis(1));
    }
    wait_for_runtime_quietly()
}

/// The runtime within `wait`, with the chunk workers stepping aside meanwhile (as for
/// [`wait_for_runtime`]), saying nothing when it stays busy.
fn runtime_ahead_of_worldgen(
    wait: Duration,
) -> Option<std::sync::MutexGuard<'static, Option<Runtime120>>> {
    let _waiting = Waiting::new();
    runtime_within(wait)
}

/// Positions whose shapes and signals weren't asked for because the runtime was busy
/// (`refresh_java120_shapes`), with their dimension: asked again at the next tick.
static RETRY_SHAPES: std::sync::Mutex<Vec<(String, [i32; 3])>> = std::sync::Mutex::new(Vec::new());

/// [`wait_for_runtime`] without counting as a player's call or saying it gave up.
fn wait_for_runtime_quietly() -> Option<std::sync::MutexGuard<'static, Option<Runtime120>>> {
    let until = std::time::Instant::now() + BUSY_WAIT;
    loop {
        match runtime().try_lock() {
            Ok(guard) => return Some(guard),
            Err(std::sync::TryLockError::Poisoned(e)) => return Some(e.into_inner()),
            Err(std::sync::TryLockError::WouldBlock) => {
                if std::time::Instant::now() >= until {
                    return None;
                }
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    }
}

/// The runtime, waiting for it at most `wait`: a tick's work that would rather wait a little
/// than skip the tick (the mods' mobs: a skipped tick freezes them for one on every player's
/// screen) while a chunk worker places a feature with it.
fn runtime_within(wait: Duration) -> Option<std::sync::MutexGuard<'static, Option<Runtime120>>> {
    let until = std::time::Instant::now() + wait;
    loop {
        match runtime().try_lock() {
            Ok(guard) => return Some(guard),
            Err(std::sync::TryLockError::Poisoned(e)) => return Some(e.into_inner()),
            Err(std::sync::TryLockError::WouldBlock) => {
                if std::time::Instant::now() >= until {
                    return None;
                }
                std::thread::sleep(Duration::from_micros(200));
            }
        }
    }
}

fn near_mob(m: &horizon_client::mobs::Mob) -> horizon_jvm_remote::mirror120::NearEntity {
    horizon_jvm_remote::mirror120::NearEntity {
        id: m.id as i32,
        kind: m.kind.id.clone(),
        pos: [m.position.x, m.position.y, m.position.z],
        health: m.health,
        stack: String::new(),
    }
}

/// A dropped item, its stack as 1.20.1 saves one.
/// A cart, for the mods' rails: theirs may put blocks on a plain one nobody sits in. One that carries something
/// says so in place of a stack, as the stand-in has nothing of it.
pub(super) fn near_cart(game: &super::Game<'_>, c: &super::minecarts::Minecart) -> horizon_jvm_remote::mirror120::NearEntity {
    let empty = c.kind == super::minecarts::CartKind::Rideable && game.seated_passengers(c.id).is_empty();
    horizon_jvm_remote::mirror120::NearEntity {
        id: c.id as i32,
        kind: c.kind.id().to_owned(),
        pos: [c.position.x, c.position.y, c.position.z],
        health: 0.0,
        stack: if empty { String::new() } else { "taken".to_owned() },
    }
}

fn near_item(d: &horizon_client::entities::ItemEntity) -> horizon_jvm_remote::mirror120::NearEntity {
    horizon_jvm_remote::mirror120::NearEntity {
        id: d.id as i32,
        kind: "minecraft:item".to_owned(),
        pos: [d.position.x, d.position.y, d.position.z],
        health: d.health as f32,
        stack: breaking::stack_to_120(&d.stack),
    }
}

/// Said once: a tick of the mods' block entities that failed. A tick runs twenty times a
/// second, so the same failure would otherwise fill the log.
fn tick_failed_once(e: &str) {
    static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
        log::warn!("1.20.1 mods: ticking their block entities failed: {e}");
    }
}

/// Said once, the first time a click lands before the runtime is up (it boots in the
/// background, which takes a while for a big pack): after that the clicks pass quietly.
fn booting_once() {
    static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
        log::info!(
            "1.20.1 mods: their code isn't running yet (it starts in the background); \
             clicks on their blocks do nothing until it is"
        );
    }
}

/// 1.20.1's data version (`world_version` of Mojang's 1.20.1 jar): where a stack the runtime
/// saved comes from, for the fixes that bring it here.
const DATA_VERSION_120: i32 = 3465;

/// A stack as the 1.20.1 runtime saved it (`{id,Count,tag}` in SNBT), as one of Horizon's.
///
/// Through vanilla's own fixes from 1.20.1 to this version rather than by hand: the step that
/// matters is 1.20.5's `ItemStackComponentizationFix`, which is what turns `tag` into
/// components, and the chain already has every item fix since. So an enchanted tool a machine
/// spat out keeps its enchantments, and a renamed one its name.
pub(in crate::game) fn stack_from_120(snbt: &str) -> Option<horizon_client::items::ItemStack> {
    use horizon_world::datafix::{self, schema::Ty};
    let (mut tag, _) = match horizon_core::nbt::parse_snbt(snbt) {
        Ok(parsed) => parsed,
        Err(e) => {
            log::warn!("1.20.1 mods: a dropped item was not read: {e}");
            return None;
        }
    };
    datafix::update(
        Ty::ItemStack,
        &mut tag,
        DATA_VERSION_120,
        horizon_core::version::DATA_VERSION,
    );
    stacks::open(&mut tag);
    let stack = horizon_client::save::item_from_nbt(&tag);
    if stack.is_none() {
        log::warn!("1.20.1 mods: a dropped item was not understood: {snbt}");
    }
    stack
}

/// `minecraft:oak_log[axis=y]`: a state's name as both versions write it.
/// The blocks 1.20.1 has, its own and the mods' (the content build's facts), once read.
static BLOCKS_120: [std::sync::OnceLock<HashSet<String>>; 2] =
    [std::sync::OnceLock::new(), std::sync::OnceLock::new()];

/// Reads the blocks 1.20.1 has from the content cache's facts.
fn remember_blocks(loader: Loader, cache: &Path) {
    let blocks = std::fs::read(cache.join("work/oracle/facts.json"))
        .ok()
        .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
        .and_then(|f| f["blocks"].as_object().map(|b| b.keys().cloned().collect()))
        .unwrap_or_default();
    let _ = BLOCKS_120[loader.index()].set(blocks);
}

/// A block of 26.3's that 1.20.1 doesn't have (leaf litter, dry grass, pale moss carpet), as a
/// 1.20.1 block of the same collision for the mods' code: it read as stone, and the mods' mobs
/// stood on leaf litter as on a full block. None for a block 1.20.1 has, or whose shape depends
/// on the world (it stays a full block).
fn stand_in_120(
    name: &str,
    shape: Option<&horizon_core::geometry::VoxelShape>,
) -> Option<&'static str> {
    // The blocks the runtime the call goes to knows: the other runtime's mods' blocks are
    // strangers to it too.
    let loader = current();
    stand_in_among(
        BLOCKS_120[loader.index()].get().filter(|b| !b.is_empty())?,
        name,
        shape,
    )
}

/// A block or an item of 26.3's as 1.20.1 calls it (`Mirror120.old`).
pub(in crate::game) fn old_name(id: &str) -> &str {
    match id {
        "minecraft:short_grass" => "minecraft:grass",
        "minecraft:iron_chain" => "minecraft:chain",
        "minecraft:turtle_scute" => "minecraft:scute",
        other => other,
    }
}

fn stand_in_among(
    known: &HashSet<String>,
    name: &str,
    shape: Option<&horizon_core::geometry::VoxelShape>,
) -> Option<&'static str> {
    let id = name.split('[').next().unwrap_or(name);
    if known.contains(id) || known.contains(old_name(id)) {
        return None;
    }
    let shape = shape?;
    Some(if shape.is_empty() {
        "minecraft:air"
    } else if shape.is_block() {
        "minecraft:stone"
    } else {
        match shape.max(horizon_core::geometry::Axis::Y) {
            top if top <= 0.0625 + 1e-6 => "minecraft:moss_carpet",
            top if top <= 0.5 + 1e-6 => "minecraft:smooth_stone_slab[type=bottom]",
            _ => "minecraft:stone",
        }
    })
}

pub(in crate::game) fn state_name(
    registry: &horizon_world::registry::BlockRegistry,
    state: horizon_world::registry::BlockStateId,
) -> String {
    let Some(s) = registry.state(state) else {
        return "minecraft:air".into();
    };
    if s.properties.is_empty() {
        return s.name.clone();
    }
    let props: Vec<String> = s
        .properties
        .iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect();
    format!("{}[{}]", s.name, props.join(","))
}

/// `UUID.toString()`.
pub(in crate::game) fn uuid_string(u: u128) -> String {
    let h = format!("{u:032x}");
    format!(
        "{}-{}-{}-{}-{}",
        &h[..8],
        &h[8..12],
        &h[12..16],
        &h[16..20],
        &h[20..]
    )
}

/// The level running now, as the 1.20.1 mods' code reads it.
pub(in crate::game) struct Level<'a, 'g>(pub(in crate::game) &'a super::Game<'g>);

impl World120 for Level<'_, '_> {
    /// The blocks alone: the 1.20.1 runtimes keep their block entities themselves.
    fn changed(&self, dimension: &str, since: [i64; 2], chunks: &[[i32; 2]]) -> Option<horizon_jvm_remote::mirror120::Changed> {
        let game = self.0;
        if dimension != game.dim.id() {
            return None;
        }
        let blocks = since[0].max(0) as u64;
        let mark = horizon_client::chunk::BlockRevision::mark();
        Some(horizon_jvm_remote::mirror120::Changed {
            now: [mark as i64, 0],
            // One that isn't loaded is asked for again each time.
            chunks: (chunks.iter().copied())
                .filter(|&[x, z]| game.world.chunks.get(&(x, z)).is_none_or(|c| c.block_revision.get() > blocks))
                .collect(),
            ..Default::default()
        })
    }

    fn world_seed(&self) -> Option<i64> {
        Some(self.0.level.seed)
    }

    fn mods_data(&self) -> Option<String> {
        Some(mobs::world_data_at(&self.0.world_root).display().to_string())
    }

    fn biome(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<String> {
        let game = self.0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        game.biome_name_at_block([x, y, z])
    }

    fn structures_at(&self, dimension: &str, pos: [i32; 3]) -> Vec<String> {
        if dimension != self.0.dim.id() { Vec::new() } else { self.0.structures_at(pos) }
    }

    fn block_state(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<String> {
        let game = self.0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        let state = game.world.block(x, y, z);
        let name = state_name(game.pack.assets.registry, state);
        Some(
            match stand_in_120(&name, game.res.behaviours().collision_shape(state)) {
                Some(stand_in) => stand_in.to_owned(),
                None => name,
            },
        )
    }

    fn block_entity(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<String> {
        let game = self.0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        // `saveWithFullMetadata`: with `id` and the position, without the chunk-only
        // `keepPacked`. A 1.20.1 mod's own block entity is opaque NBT here
        // (`BlockEntity::Mod`), so its items and progress cross as the mod wrote them.
        let mut tag = game.block_entity_nbt([x, y, z])?;
        if let horizon_core::nbt::Tag::Compound(c) = &mut tag {
            c.remove(&"keepPacked".into());
            // Vanilla's block entities are Horizon's, saved as 26.3 saves them: their stacks
            // go down to 1.20.1's form, or they load empty there (a furnace's contents, which
            // Jade shows from the server half).
            let vanilla = matches!(
                c.get(&"id".into()),
                Some(horizon_core::nbt::Tag::String(id)) if id.to_string().is_ok_and(|id| id.starts_with("minecraft:"))
            );
            if vanilla {
                stacks::down_120(&mut tag);
            }
        }
        Some(horizon_jvm_remote::mirror120::old_snbt(horizon_world::snbt_text::to_snbt(&tag)))
    }

    fn play_sound(&self, sound: &horizon_jvm_remote::mirror120::PlayedSound) {
        effects::heard(sound);
    }

    fn block_cracks(&self, dimension: &str, by: i32, pos: [i32; 3], progress: i32) {
        effects::cracked(dimension, by, pos, progress);
    }

    fn send_particles(&self, particles: &horizon_jvm_remote::mirror120::SentParticles) {
        effects::seen(particles);
    }

    fn spawn_entity(&self, dimension: &str, snbt: &str) {
        effects::added(dimension, snbt);
    }

    fn entities_in_120(&self, dimension: &str, [x0, y0, z0, x1, y1, z1]: [f64; 6]) -> Vec<horizon_jvm_remote::mirror120::NearEntity> {
        let game = self.0;
        if dimension != game.dim.id() {
            return Vec::new();
        }
        let inside = |p: &horizon_core::geometry::Vec3| p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1 && p.z >= z0 && p.z <= z1;
        let mobs = game.mobs.iter().filter(|m| !m.removed && inside(&m.position)).take(256).map(near_mob);
        let carts = game.carts.iter().filter(|c| inside(&c.position)).take(256).map(|c| near_cart(game, c));
        mobs.chain(game.dropped.iter().filter(|d| inside(&d.position)).take(256).map(near_item)).chain(carts).collect()
    }

    fn entity_changed(&self, dimension: &str, change: horizon_jvm_remote::mirror121::EntityChange) {
        effects::changed(dimension, change);
    }

    fn chunks_loaded(&self, dimension: &str, chunks: &[i32]) -> Vec<i32> {
        let game = self.0;
        (chunks.chunks_exact(2))
            .map(|c| i32::from(dimension != game.dim.id() || game.world.loaded(c[0] << 4, c[1] << 4)))
            .collect()
    }

    fn entities_tick(&self, dimension: &str, chunks: &[i32]) -> Vec<i32> {
        let game = self.0;
        let levels = game.tickets.levels();
        (chunks.chunks_exact(2))
            .map(|c| {
                // (Another level's: nothing known here to stop them by.)
                let ticks = dimension != game.dim.id()
                    || game.world.loaded(c[0] << 4, c[1] << 4) && levels.entity_ticking(c[0], c[1]);
                i32::from(ticks)
            })
            .collect()
    }

    fn force_chunk(&self, dimension: &str, chunk: [i32; 2], on: bool) {
        effects::forced(dimension, chunk, on);
    }

    fn player_changed(&self, player: &str, json: &str, from_121: bool) {
        player_changes::changed(player, json, from_121);
    }

    fn player_carried(&self, player: &str, by: [f64; 3]) {
        effects::carried(player, by);
    }

    fn tell(&self, player: &str, json: &str, overlay: bool) {
        commands::told(player, json, overlay);
    }

    /// Vanilla's heightmaps, as Horizon's spawner computes them (a mod's mob finding the
    /// surface to spawn on, a flying one its height above ground).
    fn heights(&self, dimension: &str, heightmap: &str, chunk: [i32; 2]) -> Option<Vec<i32>> {
        use horizon_client::mobs::spawn_selection::{Heightmap, NaturalLevel as _};
        let game = self.0;
        let (x, z) = (chunk[0] << 4, chunk[1] << 4);
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        let (level, map) = (game.natural_level(), Heightmap::from_name(heightmap));
        Some((0..256).map(|i| level.heightmap(map, x + (i & 15), z + (i >> 4))).collect())
    }

    fn height(&self, dimension: &str, heightmap: &str, x: i32, z: i32) -> Option<i32> {
        use horizon_client::mobs::spawn_selection::{Heightmap, NaturalLevel as _};
        let game = self.0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        Some(
            game.natural_level()
                .heightmap(Heightmap::from_name(heightmap), x, z),
        )
    }

    fn light(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<u8> {
        let game = self.0;
        if dimension != game.dim.id() || !game.world.loaded(x, z) {
            return None;
        }
        Some(game.world.light(x, y, z))
    }
}

impl super::Game<'_> {
    /// The player acting now, as the runtime knows them (`UUID.toString()`).
    pub(in crate::game) fn java120_actor(&self) -> String {
        let uuid = self.lan_acting_uuid.unwrap_or_else(|| {
            self.level.player_uuid.map_or_else(
                || horizon_protocol::crypto::offline_uuid(super::chat::PLAYER_NAME),
                |[a, b, c, d]| {
                    (u128::from(a as u32) << 96)
                        | (u128::from(b as u32) << 64)
                        | (u128::from(c as u32) << 32)
                        | u128::from(d as u32)
                },
            )
        });
        uuid_string(uuid)
    }

    /// Where the player acting now stands and looks.
    pub(in crate::game) fn java120_stance(&self) -> Option<horizon_jvm_remote::mirror120::Stance> {
        let p = self.player.as_ref()?;
        Some(horizon_jvm_remote::mirror120::Stance {
            feet: [p.position.x, p.position.y, p.position.z],
            yaw: self.yaw,
            pitch: self.pitch,
            sneaking: self.keys.held(horizon_client::actions::Action::Sneak),
        })
    }

    /// The player acting now right-clicks the block at `pos` (face `face`, vanilla's
    /// `Direction` id, hit at `point`): when the block or the held item is a 1.20.1 mod's, the
    /// mods' code runs it (vanilla 1.20.1's useItemOn), and what it set and did to the held
    /// stack lands here. Some(swing) when it was used; None to let the game go on (no 1.20.1
    /// mod involved, the runtime not up yet, or the click passed there).
    pub(in crate::game) fn java120_use_block(
        &mut self,
        pos: [i32; 3],
        face: i32,
        point: [f64; 3],
        off_hand: bool,
    ) -> Option<bool> {
        if self.remote.is_some() {
            // This window is a client of a server (its own server thread included): the click
            // reaches the runtime where that server runs it, not here.
            trace120!("{pos:?}: this side is a client, the server's side takes it");
            return None;
        }
        let hand = if off_hand {
            super::Hand::Off
        } else {
            super::Hand::Main
        };
        let held = self.with_hand(hand, |g| g.held().cloned());
        let registry = self.pack.assets.registry;
        let clicked = state_name(registry, self.world.block(pos[0], pos[1], pos[2]));
        let clicked_is_ours;
        {
            let namespaces = NAMESPACES.lock().unwrap_or_else(|e| e.into_inner());
            let ours = |id: &str| {
                id.split_once(':')
                    .is_some_and(|(ns, _)| namespaces.as_ref().is_some_and(|n| n.contains(ns)))
            };
            clicked_is_ours = ours(&clicked);
            if !clicked_is_ours && !held.as_ref().is_some_and(|h| ours(&h.item)) {
                trace120!(
                    "{pos:?}: neither {clicked} nor the held item is a 1.20.1 mod's ({} known)",
                    namespaces.as_ref().map_or(0, HashSet::len)
                );
                return None;
            }
            trace120!("{pos:?}: {clicked} goes to the mods' code");
        }
        // To the runtime whose mods the block is, else the held item's.
        let _route = if clicked_is_ours {
            route_id(&clicked)
        } else {
            route_id(
                &held
                    .as_ref()
                    .map(|h| h.item.to_string())
                    .unwrap_or_default(),
            )
        };
        let request = UseBlock {
            uuid: self.java120_actor(),
            name: self.acting_player_name().to_owned(),
            dimension: self.dim.id().to_owned(),
            pos,
            face: face.clamp(0, 5) as u8,
            hit: point,
            hand: u8::from(off_hand),
            // One with components goes whole, as 1.20.1 NBT (a belt with its first shaft).
            item: held
                .as_ref()
                .map(|h| match h.extra {
                    Some(_) => breaking::stack_to_120(h),
                    None => h.item.to_string(),
                })
                .unwrap_or_default(),
            count: held.as_ref().map_or(0, |h| h.count as i32),
            damage: held.as_ref().map_or(0, |h| h.damage as i32),
            creative: self.mode == horizon_client::command::args::GameMode::Creative,
            stance: self.java120_stance(),
        };
        let used = {
            // A click is rare and a person is waiting on it, so a runtime that is busy with
            // another call is worth waiting a moment for: passing the click on instead means
            // the mods' block quietly does nothing, which looks like a broken mod and hides
            // itself from a test run. Only a runtime that isn't up yet passes.
            let mut guard = wait_for_runtime()?;
            let Some(runtime) = guard.as_mut() else {
                booting_once();
                return None;
            };
            runtime.use_block(&Level(self), &request)
        };
        trace120!("{pos:?}: answered {used:?}");
        let used = match used {
            Ok(used) => used,
            Err(e) => {
                log::warn!("1.20.1 mods: using {clicked} failed: {e}");
                return None;
            }
        };
        let dimension = self.dim.id().to_owned();
        self.apply_java120(&dimension, &used.set, &used.block_entities, &used.spawned);
        if let Some(opened) = &used.opened {
            // A menu opened (a cooking pot): its screen goes to the player's game.
            self.java120_opened(&request.uuid, &opened.kind);
        }
        // The held stack as the mods' code left it (worn, used up, turned into another).
        let after = (used.item.as_str(), used.count, used.damage);
        let before = held.as_ref().map_or(("minecraft:air", 0, 0), |h| {
            (&*h.item, h.count as i32, h.damage as i32)
        });
        if used.item.starts_with('{') {
            // Its NBT changed: the whole stack.
            if let Some(stack) = stack_from_120(&used.item) {
                self.with_hand(hand, |g| *g.held_mut() = Some(stack));
            }
        } else if after != before {
            self.with_hand(hand, |g| {
                let extra = g.held().and_then(|h| h.extra.clone());
                *g.held_mut() = (used.count > 0 && used.item != "minecraft:air").then(|| {
                    horizon_client::items::ItemStack {
                        item: used.item.as_str().into(),
                        count: used.count as u32,
                        damage: used.damage.max(0) as u32,
                        extra: if used.item == before.0 { extra } else { None },
                        stack_id: horizon_core::provenance::StackId::NONE,
                    }
                });
            });
        }
        // result 2 = SUCCESS (swing), 1 = CONSUME (no swing), 0 = PASS.
        if used.result != 0 {
            return Some(used.result == 2);
        }
        // Passed with an empty hand on one of their blocks: consumed all the same, so the game
        // goes no further. A click sends both hands, and the off hand is usually empty: its
        // pass used to reach the game's own use-item, which, on a block only the 1.20.1 mods
        // know, undid what the main hand had just done (a lit stove went out again).
        //
        // Only with an empty hand. A pass with something held is the mods' code saying it has
        // no use for it here, and the game goes on to place or use it as usual: that path is
        // `BlockItem.place`, so consuming it here would mean nothing could be placed against a
        // 1.20.1 mod's block at all.
        if clicked_is_ours && held.is_none() {
            return Some(false);
        }
        None
    }

    /// One tick of the mods' own block entities in this level: their code runs (a cooking pot
    /// cooks), on Horizon's world, and what it set, changed and dropped lands here.
    ///
    /// A tick is every 50 ms and nobody is waiting on any one of them, so a runtime that is
    /// busy is skipped rather than waited for (unlike a click, which a person is waiting on).
    pub(in crate::game) fn tick_java120_block_entities(&mut self) {
        if self.remote.is_some() {
            return;
        }
        // Without 1.20.1 mods what is left here is the shapes kept in a loaded world, another bridge's too: now and then.
        if !some_running() && !self.ticks.is_multiple_of(5) {
            return;
        }
        self.java120_replaced_tick();
        // Their block entities, which Horizon keeps as `BlockEntity::Mod`: a mod's own type,
        // kept as its NBT. Vanilla's are Horizon's to tick.
        let mut positions: Vec<i32> = Vec::new();
        for ((x, y, z), entity) in &self.world.block_entities {
            if matches!(entity, horizon_client::containers::BlockEntity::Mod(_)) {
                positions.extend([*x, *y, *z]);
            }
        }
        // Those a command put down without one: their side makes it when asked there.
        let placed = drawn::take_placed();
        self.tell_java120_placed(&placed);
        for [x, y, z] in placed {
            if !self.world.block_entities.contains_key(&(x, y, z)) {
                positions.extend([x, y, z]);
            }
        }
        if positions.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        // What a loaded world's block entities kept (their attachments, saved with the chunk),
        // for the game's own window and for walking, before the mods are asked again.
        for p in positions.chunks_exact(3) {
            let pos = [p[0], p[1], p[2]];
            let state = self.world.block(pos[0], pos[1], pos[2]);
            let Some(attachments) = self
                .world
                .block_entities
                .attachments((pos[0], pos[1], pos[2]))
            else {
                continue;
            };
            if horizon_client::collisions::mod_outline(pos, state).is_none()
                && let Some(boxes) = super::mod_block_shape::of(attachments)
                && !boxes.is_empty()
            {
                horizon_client::collisions::set_mod_outline(pos, Some((state, &boxes)));
            }
            if !horizon_client::collisions::has_mod_collision(pos, state)
                && let Ok(Some(solid)) = attachments.peek(&super::mod_block_shape::BLOCK_COLLISION)
            {
                horizon_client::collisions::set_mod_collision(pos, Some((state, &solid)));
            }
        }
        // A mod's block with no shape kept (a world saved before shapes were, or one whose
        // runtime hadn't read the block entity when asked): asked again, for a second.
        // (Nobody to ask in a game without 1.20.1 mods: these are another bridge's.)
        let theirs = some_running();
        let unasked: Vec<[i32; 3]> = if !theirs {
            Vec::new()
        } else {
            let mut once = SHAPE_ASKED.lock().unwrap_or_else(|e| e.into_inner());
            let once = once.get_or_insert_with(HashMap::new);
            positions
                .chunks_exact(3)
                .map(|p| [p[0], p[1], p[2]])
                .filter(|&[x, y, z]| {
                    self.world
                        .block_entities
                        .attachments((x, y, z))
                        .and_then(super::mod_block_shape::of)
                        .is_none()
                })
                .filter(|p| {
                    let tries = once.entry((dimension.clone(), *p)).or_insert(0);
                    *tries = tries.saturating_add(1);
                    if *tries == SHAPE_TRIES {
                        log::info!(
                            "1.20.1 mods: their block at {p:?} gave no shape in {SHAPE_TRIES} ticks; it keeps the registry's"
                        );
                    }
                    *tries <= SHAPE_TRIES
                })
                .collect()
        };
        if !unasked.is_empty() {
            self.refresh_java120_shapes(&dimension, &unasked);
        }
        // A shape kept from before (the world loaded with it) goes to the clients once, as a
        // new one does: the client of this window's own server thread draws the outline from
        // what it was sent, and a value read back from the save had not been.
        let kept: Vec<[i32; 3]> = {
            let mut once = SHAPE_SENT.lock().unwrap_or_else(|e| e.into_inner());
            let once = once.get_or_insert_with(HashSet::new);
            positions
                .chunks_exact(3)
                .map(|p| [p[0], p[1], p[2]])
                .filter(|&[x, y, z]| {
                    self.world
                        .block_entities
                        .attachments((x, y, z))
                        .and_then(super::mod_block_shape::of)
                        .is_some_and(|b| !b.is_empty())
                })
                .filter(|p| once.insert((dimension.clone(), *p)))
                .collect()
        };
        for [x, y, z] in kept {
            if self.world.block_entities.attachments_mut((x, y, z)).is_some()
                && super::mod_block_shape::BLOCK_SHAPE
                    .sync_data(self, horizon_mod_runtime::attachments::Holder::BlockEntity([x, y, z]))
                    .is_ok()
            {
                self.world
                    .attachment_syncs
                    .insert(horizon_mod_runtime::attachments::Holder::BlockEntity([x, y, z]));
            }
        }
        let all: Vec<[i32; 3]> = positions
            .chunks_exact(3)
            .map(|p| [p[0], p[1], p[2]])
            .collect();
        self.tick_java120_touching();
        // Within the simulation distance alone, as vanilla's (`ServerLevel.shouldTickBlocksAt`).
        let levels = self.tickets.levels();
        let all: Vec<[i32; 3]> = all.into_iter().filter(|p| levels.block_ticking(p[0] >> 4, p[2] >> 4)).collect();
        for (loader, group) in self.java120_by_owner(&all) {
            let _route = route(loader);
            let positions: Vec<i32> = group.iter().flatten().copied().collect();
            self.tick_java120_block_entities_of(&dimension, &positions);
            self.java120_shapes_tick(&dimension, &group);
        }
    }

    /// Before a save (`all`), or as chunks leave: the 1.20.1 mods' machines as they are now.
    pub(in crate::game) fn tell_java120_waiting(&mut self, all: bool) {
        if self.remote.is_some() || !some_running() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        for loader in loaders() {
            let _route = route(loader);
            let told = {
                let mut guard = runtime().lock().unwrap_or_else(|e| e.into_inner());
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.tell_waiting(&Level(self), &dimension, all)
            };
            match told {
                Ok(told) => self.apply_java120(&dimension, &told.set, &told.block_entities, &told.spawned),
                Err(e) => log::warn!("1.20.1 mods: their machines before a save: {e}"),
            }
        }
    }

    /// Chunks are about to leave the world: machines of the older versions' mods in them say what they hold first (they tell
    /// it only now and then while they work).
    pub(in crate::game) fn tell_java_departing(&mut self, chunks: &[(i32, i32)]) {
        let machines = self.world.block_entities.iter().any(|((x, _, z), entity)| {
            matches!(entity, horizon_client::containers::BlockEntity::Mod(_)) && chunks.contains(&(x >> 4, z >> 4))
        });
        if machines {
            self.tell_java120_waiting(false);
            #[cfg(feature = "java-mods-121")]
            self.tell_java121_waiting();
        }
    }

    /// Those a command put down: their mods hear of them, with the data it gave.
    fn tell_java120_placed(&mut self, placed: &[[i32; 3]]) {
        let dimension = self.dim.id().to_owned();
        for (loader, group) in self.java120_by_owner(placed) {
            let _route = route(loader);
            let data: Vec<String> = group.iter().map(|&pos| drawn::take_placed_data(pos)).collect();
            let done = {
                let Ok(mut guard) = runtime().try_lock() else {
                    // Busy: at the next tick.
                    for (&pos, snbt) in group.iter().zip(data) {
                        drawn::put_back(pos);
                        if !snbt.is_empty() {
                            drawn::placed_data(pos, snbt);
                        }
                    }
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.blocks_placed(&Level(self), &dimension, &group, &data)
            };
            match done {
                Ok(done) => self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned),
                Err(e) => tick_failed_once(&e),
            }
        }
    }

    /// Horizon's items, mobs and players in or on the 1.20.1 mods' blocks, told to those blocks
    /// before they tick (`HorizonEntities120.touch`).
    fn tick_java120_touching(&mut self) {
        /// More than these at once are left for the next ticks.
        const MOST: usize = 512;
        let touches = |p: [f64; 3], half: f64, tall: f64| {
            let (x0, x1) = ((p[0] - half).floor() as i32, (p[0] + half).floor() as i32);
            let (z0, z1) = ((p[2] - half).floor() as i32, (p[2] + half).floor() as i32);
            let (y0, y1) = ((p[1] - 0.2).floor() as i32, (p[1] + tall).floor() as i32);
            (y0..=y1).any(|y| (x0..=x1).any(|x| (z0..=z1).any(|z| drawn::theirs(self.world.block(x, y, z).0))))
        };
        let at = |p: &horizon_core::geometry::Vec3| [p.x, p.y, p.z];
        let items = self.dropped.iter().filter(|d| touches(at(&d.position), 0.125, 0.25)).map(|d| (near_item(d), d.on_ground));
        let mobs = self
            .mobs
            .iter()
            .filter(|m| !m.removed && touches(at(&m.position), (m.kind.width / 2.0).min(4.0), 1.0))
            .map(|m| (near_mob(m), m.on_ground));
        let carts = self
            .carts
            .iter()
            .filter(|c| touches(at(&c.position), 0.49, 0.7))
            .map(|c| (near_cart(self, c), c.on_ground));
        let entities: Vec<_> = carts.chain(items).chain(mobs).take(MOST).collect();
        let players: Vec<_> = self
            .java120_players_here()
            .into_iter()
            .filter(|p| touches(p.pos, 0.3, 1.8))
            .map(|p| {
                let ground = self
                    .lan
                    .as_ref()
                    .is_some_and(|h| h.hub.guests.iter().any(|g| g.on_ground && uuid_string(g.uuid) == p.uuid));
                (p, ground)
            })
            .collect();
        if entities.is_empty() && players.is_empty() {
            return;
        }
        let dimension = self.dim.id().to_owned();
        for loader in loaders() {
            let _route = route(loader);
            let done = {
                let Ok(mut guard) = runtime().try_lock() else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.entities_touch(&Level(self), &dimension, &entities, &players)
            };
            match done {
                Ok(done) => self.apply_java120(&dimension, &done.set, &done.block_entities, &done.spawned),
                Err(e) => tick_failed_once(&e),
            }
        }
    }

    /// Ticks the block entities at `positions` in the runtime calls go to now, its mods' own.
    fn tick_java120_block_entities_of(&mut self, dimension: &str, positions: &[i32]) {
        let dimension = dimension.to_owned();
        let missing: Vec<i32> = positions
            .chunks_exact(3)
            .filter(|p| !self.world.block_entities.contains_key(&(p[0], p[1], p[2])))
            .flatten()
            .copied()
            .collect();
        let ticked = {
            let Ok(mut guard) = runtime().try_lock() else {
                // Those placed without a block entity are asked for next tick.
                for p in missing.chunks_exact(3) {
                    drawn::put_back([p[0], p[1], p[2]]);
                }
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.tick_block_entities(&Level(self), &dimension, positions, &missing)
        };
        let ticked = match ticked {
            Ok(ticked) => ticked,
            Err(e) => {
                tick_failed_once(&e);
                return;
            }
        };
        self.apply_java120(
            &dimension,
            &ticked.set,
            &ticked.block_entities,
            &ticked.spawned,
        );
    }

    /// What a call in the mods' world left for Horizon: the blocks it set, the block entities
    /// it changed and the items it dropped, in that order (a block entity belongs to the block
    /// that is there once the sets have landed).
    pub(in crate::game) fn apply_java120(
        &mut self,
        dimension: &str,
        set: &[SetBlock],
        block_entities: &[SetBlockEntity],
        spawned: &[SpawnItem],
    ) {
        #[cfg(feature = "java-mods-121")]
        super::java_mods_121::riding::blocks_changed(1 + current().index() as u8, set.iter().map(|s| s.pos));
        let registry = self.pack.assets.registry;
        for s in set {
            if s.dimension != dimension {
                continue;
            }
            // Named as 26.3 names it (`minecraft:grass` is `short_grass` now).
            match super::render_control::parse_state(registry, &worldgen::state_from_120(&s.state))
            {
                Ok(state) => {
                    replaced::handled(s.pos);
                    if let Err(e) = self.place_state(s.pos, state, false, false) {
                        log::warn!("1.20.1 mods: placing {}: {e:?}", s.state);
                    }
                }
                Err(e) => log::warn!("1.20.1 mods: a mod set {}: {e}", s.state),
            }
        }
        for e in block_entities {
            if e.dimension == dimension {
                self.set_block_entity_120(e.pos, &e.snbt);
            }
        }
        for item in spawned {
            if item.dimension != dimension {
                continue;
            }
            if item.experience > 0 {
                self.spawn_orbs(item.pos, item.experience);
                continue;
            }
            let Some(stack) = stack_from_120(&item.snbt) else {
                continue;
            };
            // `ItemEntity.setDefaultPickUpDelay`: 10 ticks before anyone can pick it up.
            self.spawn_item(stack, item.pos, item.motion, 10);
        }
        // Where a mod's block is now, ask it what shape it is: a block whose shape is its
        // block entity's has none in the registry.
        let mut touched: Vec<[i32; 3]> = set
            .iter()
            .filter(|s| s.dimension == dimension)
            .map(|s| s.pos)
            .chain(
                block_entities
                    .iter()
                    .filter(|e| e.dimension == dimension)
                    .map(|e| e.pos),
            )
            .collect();
        touched.sort_unstable();
        touched.dedup();
        self.refresh_java120_shapes(dimension, &touched);
    }

    /// The shapes and signals left unasked last time (`RETRY_SHAPES`), of this level, asked
    /// again. Each tick.
    pub(in crate::game) fn retry_java120_shapes(&mut self) {
        let dimension = self.dim.id().to_owned();
        let mine: Vec<[i32; 3]> = {
            let mut retry = RETRY_SHAPES.lock().unwrap_or_else(|e| e.into_inner());
            if retry.is_empty() {
                return;
            }
            let mut mine = Vec::new();
            retry.retain(|(d, p)| {
                if *d == dimension {
                    mine.push(*p);
                    false
                } else {
                    true
                }
            });
            mine
        };
        let mut mine = mine;
        mine.sort_unstable();
        mine.dedup();
        self.refresh_java120_shapes(&dimension, &mine);
    }

    /// The shape each of `positions` has, asked of the mods at the position and kept on the
    /// block entity as a synced attachment, which is how it reaches the client that aims at it
    /// (`mod_block_shape`). Positions without a mod's block entity are left alone: their shape
    /// is the registry's, like every vanilla block's.
    fn refresh_java120_shapes(&mut self, dimension: &str, positions: &[[i32; 3]]) {
        let is_mod = |g: &Self, [x, y, z]: [i32; 3]| {
            matches!(
                g.world.block_entities.get(&(x, y, z)),
                Some(horizon_client::containers::BlockEntity::Mod(_))
            )
        };
        // A mod's block gone from a position takes what it gave there with it.
        let gone: Vec<[i32; 3]> = positions
            .iter()
            .copied()
            .filter(|p| !is_mod(self, *p))
            .collect();
        for pos in gone {
            horizon_client::collisions::set_mod_collision(pos, None);
            horizon_client::collisions::set_mod_outline(pos, None);
            if redstone::keep(pos, None) {
                self.java120_signal_changed(pos);
            }
        }
        let asked: Vec<[i32; 3]> = positions
            .iter()
            .copied()
            .filter(|p| is_mod(self, *p))
            .collect();
        for (loader, group) in self.java120_by_owner(&asked) {
            let _route = route(loader);
            self.ask_java120_shapes(dimension, &group);
        }
    }

    /// The loader whose mods own the block at `pos` (its namespace's), if either's.
    pub(in crate::game) fn java120_owner_at(&self, [x, y, z]: [i32; 3]) -> Option<Loader> {
        // By the block's namespace: its name only, not the state written out (asked for every mod block each tick).
        owner(
            self.pack
                .assets
                .registry
                .state(self.world.block(x, y, z))
                .map_or("minecraft:air", |s| s.name.as_str()),
        )
    }

    /// `positions` by the runtime whose mods own the block at each: a call about them goes to
    /// each with its own. A block of neither's is left out.
    pub(in crate::game) fn java120_by_owner(
        &self,
        positions: &[[i32; 3]],
    ) -> Vec<(Loader, Vec<[i32; 3]>)> {
        let mut groups: Vec<(Loader, Vec<[i32; 3]>)> = Vec::new();
        for &pos in positions {
            let Some(loader) = self.java120_owner_at(pos) else {
                continue;
            };
            match groups.iter_mut().find(|(l, _)| *l == loader) {
                Some((_, group)) => group.push(pos),
                None => groups.push((loader, vec![pos])),
            }
        }
        groups
    }

    /// Asks the runtime calls go to now for the shapes and signals of its mods' blocks at
    /// `asked` ([`Self::refresh_java120_shapes`]).
    fn ask_java120_shapes(&mut self, dimension: &str, asked: &[[i32; 3]]) {
        if asked.is_empty() {
            return;
        }
        let flat: Vec<i32> = asked.iter().flatten().copied().collect();
        let answers = {
            // Ahead of the chunk workers, which hold the runtime while they place features: a
            // shape or signal not asked for here was lost (a wire powered after it was placed
            // left the lamp beside it dark). Still busy, it's asked again next tick.
            let Some(mut guard) = runtime_ahead_of_worldgen(Duration::from_millis(50)) else {
                RETRY_SHAPES
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .extend(asked.iter().map(|p| (dimension.to_owned(), *p)));
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            if !redstone::sources_known(current()) {
                let registry = self.pack.assets.registry;
                let sources = runtime.signal_sources().unwrap_or_else(|e| {
                    log::warn!("1.20.1 mods: which of their blocks give redstone: {e}");
                    Vec::new()
                });
                redstone::set_sources(
                    current(),
                    sources
                        .iter()
                        .filter_map(|n| {
                            super::render_control::parse_state(
                                registry,
                                &worldgen::state_from_120(n),
                            )
                            .ok()
                            .map(|s| s.0)
                        })
                        .collect(),
                );
            }
            let level = Level(self);
            runtime
                .block_shapes(&level, dimension, &flat)
                .and_then(|shapes| {
                    let solid = runtime.collision_shapes(&level, dimension, &flat)?;
                    let signals = runtime.block_signals(&level, dimension, &flat)?;
                    Ok((shapes, solid, signals))
                })
        };
        let (shapes, solid, signals) = match answers {
            Ok(answers) => answers,
            Err(e) => {
                log::warn!("1.20.1 mods: asking what shape their blocks are: {e}");
                return;
            }
        };
        for ((pos, solid), signals) in asked.iter().copied().zip(solid).zip(signals) {
            let state = self.world.block(pos[0], pos[1], pos[2]);
            horizon_client::collisions::set_mod_collision(pos, Some((state, &solid)));
            if self
                .world
                .block_entities
                .attachments_mut((pos[0], pos[1], pos[2]))
                .is_some()
                && let Err(e) = super::mod_block_shape::BLOCK_COLLISION.set(
                    self,
                    horizon_mod_runtime::attachments::Holder::BlockEntity(pos),
                    solid,
                )
            {
                log::warn!("1.20.1 mods: keeping what is solid of a block at {pos:?}: {e:?}");
            }
            trace120!("{pos:?}: the mods say it gives {signals:?}");
            if redstone::keep(pos, Some((state, signals))) {
                self.java120_signal_changed(pos);
            }
        }
        for ([x, y, z], boxes) in asked.iter().copied().zip(shapes) {
            trace120!("{x} {y} {z}: the mods say its shape is {boxes:?}");
            // Nothing, with the mod's block entity still there: the runtime hasn't read the
            // block entity yet (a world just loaded, its LibMultiPart container still without
            // its parts), not the block gone -- a container left with no parts takes its block
            // away, which `gone` above handles. What was kept stays, and the shape is asked
            // again (`tick_java120_block_entities`) while none is kept.
            if boxes.is_empty() {
                continue;
            }
            let state = self.world.block(x, y, z);
            horizon_client::collisions::set_mod_outline([x, y, z], Some((state, &boxes)));
            if self.world.block_entities.attachments_mut((x, y, z)).is_none() {
                continue;
            }
            if let Err(e) =
                super::mod_block_shape::BLOCK_SHAPE.set(self, horizon_mod_runtime::attachments::Holder::BlockEntity([x, y, z]), boxes)
            {
                log::warn!("1.20.1 mods: keeping a block's shape at {x} {y} {z}: {e:?}");
                continue;
            }
            // Setting a value marks it for sending; the holder has to be queued too, or the
            // next pass never looks at it and the shape stays on the server, where nothing
            // aims at anything.
            self.world
                .attachment_syncs
                .insert(horizon_mod_runtime::attachments::Holder::BlockEntity([x, y, z]));
            self.world.modified.insert((x >> 4, z >> 4));
        }
    }

    /// A 1.20.1 mod's block entity as its code saved it (`saveWithFullMetadata` in SNBT): what
    /// is at `pos` from now on. A mod's own type is kept opaquely (`BlockEntity::Mod`), so it
    /// saves and reloads with the world without Horizon knowing the mod.
    fn set_block_entity_120(&mut self, [x, y, z]: [i32; 3], snbt: &str) {
        let tag = match horizon_core::nbt::parse_snbt(snbt) {
            Ok((tag, _)) => tag,
            Err(e) => {
                log::warn!("1.20.1 mods: a block entity at {x} {y} {z}: {e}");
                return;
            }
        };
        // Vanilla's (a chest beside a machine): its stacks as 26.3 has them, whole. A mod's own is opaque.
        let mut tag = tag;
        if let horizon_core::nbt::Tag::Compound(c) = &mut tag
            && let Some(horizon_core::nbt::Tag::String(id)) = c.get(&"id".into())
            && id.to_string_lossy().starts_with("minecraft:")
        {
            c.values_mut().for_each(stacks::up);
        }
        let Some(decoded) = horizon_client::save::decode_block_entity(&tag) else {
            log::warn!("1.20.1 mods: a block entity at {x} {y} {z} was not read");
            return;
        };
        let state = self.world.block(x, y, z);
        let block = &self.res.facts().get(state).name;
        let (_, entity) = horizon_client::save::java_mods_own(decoded, &tag, block);
        self.world.block_entities.insert((x, y, z), entity);
        // Its chunk is saved again: the block being the same, `set` below doesn't say so.
        self.world.modified.insert((x >> 4, z >> 4));
        // Redraw and resend what shows it.
        let _ = self.world.set(x, y, z, state);
        if let Some(revision) = self.world.block_entities.revision(&(x, y, z)) {
            let mut written = WRITTEN.lock().unwrap_or_else(|e| e.into_inner());
            let here = written.entry(self.dim.id().to_owned()).or_default();
            if here.len() > 100_000 {
                here.clear();
            }
            here.insert([x, y, z], revision);
        }
    }
}

/// Block entities as the mods' calls last wrote them: the revision each had then, by dimension.
type Written = std::collections::HashMap<String, std::collections::HashMap<[i32; 3], u64>>;
static WRITTEN: std::sync::LazyLock<Mutex<Written>> = std::sync::LazyLock::new(Default::default);

/// The revision the block entity at `pos` had once the mods' last write of it was in.
pub(super) fn written_by_mods(dimension: &str, pos: [i32; 3]) -> Option<u64> {
    WRITTEN.lock().unwrap_or_else(|e| e.into_inner()).get(dimension)?.get(&pos).copied()
}

#[cfg(test)]
#[path = "java_mods_120/saved_tests.rs"]
mod saved_tests;

#[cfg(test)]
mod tests {

    #[test]
    fn a_vanilla_block_entitys_stacks_go_down_to_1_20_1() {
        let (mut tag, _) = horizon_core::nbt::parse_snbt(
            r#"{id:"minecraft:furnace",Items:[{Slot:0b,id:"minecraft:iron_ore",count:5},{Slot:1b,id:"minecraft:coal",count:300}],CookTime:3s}"#,
        )
        .expect("snbt");
        super::stacks::down_120(&mut tag);
        let snbt = horizon_world::snbt_text::to_snbt(&tag);
        assert!(
            snbt.contains("Count:5b") && snbt.contains("Count:127b"),
            "{snbt}"
        );
        assert!(!snbt.contains("count:"), "{snbt}");
        assert!(snbt.contains("CookTime:3s"), "the rest stays: {snbt}");
    }
    use super::stack_from_120;

    /// Leaf litter (no collision) is air to the mods' mobs, a carpet's height a carpet, a full
    /// block stone; a block 1.20.1 has is itself.
    #[test]
    fn a_block_1_20_1_lacks_stands_in_by_its_collision() {
        use horizon_core::geometry::VoxelShape;
        let known: std::collections::HashSet<String> = ["minecraft:stone".to_owned()].into();
        let among = |name, shape: &VoxelShape| super::stand_in_among(&known, name, Some(shape));
        assert_eq!(
            among(
                "minecraft:leaf_litter[facing=north,segment_amount=4]",
                &VoxelShape::empty()
            ),
            Some("minecraft:air")
        );
        assert_eq!(
            among("minecraft:crafter", &VoxelShape::block()),
            Some("minecraft:stone")
        );
        // A sixteenth of a block high: the bottom of a 16-high grid.
        let carpet =
            VoxelShape::from_cube([1, 16, 1], &(0..16).map(|y| y == 0).collect::<Vec<_>>())
                .unwrap();
        assert_eq!(
            among("minecraft:pale_moss_carpet", &carpet),
            Some("minecraft:moss_carpet")
        );
        assert_eq!(among("minecraft:stone", &VoxelShape::block()), None);
        assert_eq!(
            super::stand_in_among(&known, "minecraft:vault", None),
            None,
            "a shape of the world's"
        );
    }

    /// A stack the 1.20.1 runtime saved arrives with what is on it, not just its name: the
    /// chain from 1.20.1's data version runs 1.20.5's componentization, so `tag.Enchantments`
    /// becomes the enchantments Horizon reads and `tag.display.Name` its custom name.
    #[test]
    fn a_dropped_stack_keeps_its_enchantments_and_name() {
        let stack = stack_from_120(
            "{id:\"minecraft:diamond_pickaxe\",Count:1b,tag:{Damage:7,RepairCost:3,\
             display:{Name:'{\"text\":\"a good pickaxe\"}'},\
             Enchantments:[{id:\"minecraft:efficiency\",lvl:5s},\
             {id:\"minecraft:unbreaking\",lvl:3s}]}}",
        )
        .expect("a 1.20.1 stack reads");
        assert_eq!(&*stack.item, "minecraft:diamond_pickaxe");
        assert_eq!(stack.count, 1);
        assert_eq!(stack.damage, 7, "Damage becomes the damage component");
        let extra = stack.extra.as_ref().expect("it has components");
        assert_eq!(
            extra.enchantments.as_slice(),
            [
                ("minecraft:efficiency".into(), 5),
                ("minecraft:unbreaking".into(), 3)
            ],
            "the 1.20.1 Enchantments list becomes the enchantments component",
        );
        assert_eq!(extra.repair_cost, 3);
        assert!(
            extra.custom_name.is_some(),
            "display.Name becomes custom_name"
        );
    }

    /// Something the runtime could not have saved is refused rather than spawned as air.
    #[test]
    fn a_stack_that_does_not_read_is_left_alone() {
        assert!(stack_from_120("not nbt at all").is_none());
    }
}

#[path = "java_mods_120/owner.rs"]
pub(in crate::game) mod owner;
#[path = "java_mods_120/player_changes.rs"]
pub(in crate::game) mod player_changes;
#[path = "java_mods_120/block_renders.rs"]
pub(in crate::game) mod block_renders;
#[path = "java_mods_120/breaking.rs"]
pub(in crate::game) mod breaking;
#[path = "java_mods_120/commands.rs"]
pub(in crate::game) mod commands;
#[path = "java_mods_120/fluids.rs"]
mod fluids;
#[path = "java_mods_120/levels.rs"]
mod levels;
pub(in crate::game) use fluids::{changed as fluid_changed, is_fluid};
#[path = "java_mods_120/config.rs"]
pub(in crate::game) mod config;
#[path = "java_mods_120/drawn_sent.rs"]
pub(in crate::game) mod drawn_sent;
#[path = "java_mods_120/drawn.rs"]
pub(in crate::game) mod drawn;
#[path = "java_mods_120/replaced.rs"]
pub(crate) mod replaced;

/// A command put `state` at `pos` (see `drawn::placed`).
pub(in crate::game) fn placed(pos: [i32; 3], state: u32) {
    drawn::placed(pos, state);
}

/// The data that command gave it, as SNBT.
pub(in crate::game) fn placed_data(pos: [i32; 3], snbt: String) {
    drawn::placed_data(pos, snbt);
}
#[path = "java_mods_120/effects.rs"]
mod effects;
#[path = "java_mods_120/mobs.rs"]
pub(in crate::game) mod mobs;
#[path = "java_mods_120/neighbours.rs"]
mod neighbours;
#[path = "java_mods_120/redstone.rs"]
pub(in crate::game) mod redstone;
pub(in crate::game) use breaking::Break120;
#[path = "java_mods_120/hoppers.rs"]
mod hoppers;
#[path = "java_mods_120/hud.rs"]
pub(in crate::game) mod hud;
#[path = "java_mods_120/items.rs"]
pub(in crate::game) mod items;
#[path = "java_mods_120/keys.rs"]
pub(in crate::game) mod keys;
#[path = "java_mods_120/overlay.rs"]
pub(in crate::game) mod overlay;
#[path = "java_mods_120/screens.rs"]
pub(in crate::game) mod screens;

#[path = "java_mods_120/shapes.rs"]
mod shapes;

#[path = "java_mods_120/stacks.rs"]
pub(in crate::game) mod stacks;
#[path = "java_mods_120/ticks.rs"]
mod ticks;
#[path = "java_mods_120/told.rs"]
pub(in crate::game) mod told;
#[path = "java_mods_120/tooltips.rs"]
pub(in crate::game) mod tooltips;
#[path = "java_mods_120/worldgen.rs"]
pub(in crate::game) mod worldgen;

/// The top-level `id` of a stack's or entity's SNBT (`{components:{..},id:"ns:x"}`): not the
/// first `id:` in the text, which a container's contents come before.
pub(in crate::game) fn snbt_id(snbt: &str) -> Option<String> {
    let (tag, _) = horizon_core::nbt::parse_snbt(snbt).ok()?;
    match tag.get("id")? {
        horizon_core::nbt::Tag::String(id) => id.to_string().ok(),
        _ => None,
    }
}

impl super::Game<'_> {
    /// A change the mods' code made to one of Horizon's entities, made here; `read`: a stack as their version saves it.
    pub(in crate::game) fn java_entity_change(
        &mut self,
        change: &horizon_jvm_remote::mirror121::EntityChange,
        read: fn(&str) -> Option<horizon_client::items::ItemStack>,
    ) {
        use horizon_jvm_remote::mirror121::EntityChange;
        let id = |i: &i32| u32::try_from(*i).ok();
        match change {
            EntityChange::Removed(i) => {
                let Some(i) = id(i) else { return };
                if let Some(at) = self.dropped.iter().position(|d| d.id == i) {
                    self.remove_dropped(at);
                } else if self.carts.iter().any(|c| c.id == i) {
                    self.carts.retain(|c| c.id != i);
                } else {
                    self.remove_mob_now(i, false);
                }
            }
            EntityChange::Item(i, snbt) => {
                let Some(i) = id(i) else { return };
                match (snbt.is_empty(), read(snbt)) {
                    (false, Some(stack)) if stack.count > 0 && !stack.item.is_empty() => {
                        if let Some(item) = self.dropped_item_mut(i) {
                            item.stack = stack;
                        }
                    }
                    _ => {
                        if let Some(at) = self.dropped.iter().position(|d| d.id == i) {
                            self.remove_dropped(at);
                        }
                    }
                }
            }
            EntityChange::Hurt(i, amount, kind) => {
                let Some(i) = id(i) else { return };
                if self.mobs.iter().any(|m| m.id == i && !m.removed) {
                    self.hurt_target(super::commands::Target::Mob(i), *amount, kind, None, None, None);
                }
            }
            EntityChange::Moved(i, pos, velocity) => {
                let Some(i) = id(i) else { return };
                let (p, v) = (
                    horizon_core::geometry::Vec3::new(pos[0], pos[1], pos[2]),
                    horizon_core::geometry::Vec3::new(velocity[0], velocity[1], velocity[2]),
                );
                if let Some(item) = self.dropped_item_mut(i) {
                    item.position = p;
                    item.velocity = v;
                } else if let Some(m) = self.mobs.iter_mut().find(|m| m.id == i && !m.removed) {
                    m.position = p;
                    m.velocity = v;
                } else if let Some(at) = self.carts.iter().position(|c| c.id == i) {
                    self.carts.update(at, |c| {
                        c.position = p;
                        c.velocity = v;
                    });
                }
            }
        }
    }
}
