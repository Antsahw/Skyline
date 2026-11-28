// game-module-cfg: feature = "java-mods-121"
//! Fabric 1.21.1 mods (docs/java-bridge-121.md): when `mods-java-fabric-1.21.1/` beside `options.txt` holds
//! jars, their blocks, items and assets become content mods the game loads like any other. The jars
//! run unmodified in a JVM of their own (horizon-jvm-remote's `boot121`), which writes what they
//! register (`content121`); the result is cached under the jars' stamp. The runtime stays up after
//! (or starts beside the game's start when the content came from the cache) for the mods' code to
//! run in Horizon's world (`mirror121`).
//!
//! Needs, on this machine, what Mojang's files make (never shipped): `fetch121.py`'s folder
//! (`HORIZON_121_CACHE`, default `~/.cache/horizon-121`) and `build121.sh`'s platform jar in it.
//! Without them the game says which command to run and starts without the 1.21.1 mods.

use horizon_jvm_remote::boot120::{self, Fabric120, Side};
use horizon_jvm_remote::boot121::{self, Runtime121};
use horizon_jvm_remote::content121;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

/// The folder beside `options.txt` that holds the 1.21.1 Fabric mods.
pub(in crate::game) const DIR: &str = "mods-java-fabric-1.21.1";

/// The running 1.21.1 runtime, once booted.
static RUNTIME: Mutex<Option<Runtime121>> = Mutex::new(None);

/// The namespaces of the 1.21.1 mods' content.
static NAMESPACES: RwLock<Option<HashSet<String>>> = RwLock::new(None);

/// The runtime, once up (None while it boots or when it doesn't run).
pub(in crate::game) fn runtime() -> &'static Mutex<Option<Runtime121>> {
    &RUNTIME
}

/// Whether `id` ("ns:name") belongs to one of the 1.21.1 mods.
pub(in crate::game) fn owns(id: &str) -> bool {
    id.split_once(':').is_some_and(|(ns, _)| {
        NAMESPACES
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .is_some_and(|n| n.contains(ns))
    })
}

fn dir() -> PathBuf {
    super::Game::options_path().with_file_name(DIR)
}

fn jars(dir: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    out.sort();
    out
}

/// fetch121.py's folder for 1.21.1.
fn install() -> PathBuf {
    std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .or_else(|| std::env::var_os("USERPROFILE"))
                .map(|h| PathBuf::from(h).join(".cache").join("horizon-121"))
        })
        .unwrap_or_default()
        .join("1.21.1")
}

fn home() -> PathBuf {
    super::mods::horizon_cache().join("java-121-fabric")
}

fn platform_jar() -> PathBuf {
    install().join("horizon/platform121.jar")
}

/// What the content cache is stamped with: the jars and the bridge's platform jar.
fn stamped(jars: &[PathBuf]) -> Vec<PathBuf> {
    let mut all = jars.to_vec();
    all.push(platform_jar());
    all
}

fn start(dir: &Path, home: &Path) -> Result<(Runtime121, String), String> {
    let install = install();
    if !install.join("launch.json").exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/fetch121.py)",
            install.display()
        ));
    }
    let platform = platform_jar();
    if !platform.exists() {
        return Err(format!(
            "no {} (run tools/java_bridge/build121.sh)",
            platform.display()
        ));
    }
    let bridge = home.join("bridge121.jar");
    horizon_jvm_remote::write_bridge120(&bridge)?;
    boot121::start(&Fabric120 {
        java: boot120::find_java(),
        install,
        bridge,
        game_dir: home.join("game"),
        mods: Some(dir.to_path_buf()),
        platform: Some(platform),
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(|line: &str| log::info!("{line}")),
    })
}

fn keep(mut runtime: Runtime121, resources: &Path) {
    match horizon_jvm_remote::states121::States121::from_facts(resources) {
        Ok(states) => runtime.set_states(states),
        Err(e) => log::warn!("1.21.1 mods: Horizon's block states are not known: {e}"),
    }
    log::info!("1.21.1 mods: their code runs");
    if let Some(old) = RUNTIME
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .replace(runtime)
    {
        old.stop();
    }
}

fn remember_namespaces(folders: &[PathBuf]) {
    let names: HashSet<String> = folders
        .iter()
        .filter_map(|f| f.file_name())
        .map(|n| n.to_string_lossy().into_owned())
        .collect();
    *NAMESPACES.write().unwrap_or_else(|e| e.into_inner()) = Some(names);
}

/// The content mods made from the jars in `mods-java-fabric-1.21.1/`, for the game's content root over
/// `base` (the prepared tables): read back from the cache when the jars are the ones they were
/// made from, else made now with the 1.21.1 runtime (which then stays up).
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    let dir = dir();
    let jars = jars(&dir);
    if jars.is_empty() {
        return Vec::new();
    }
    let home = home();
    let cache = home.join("content");
    let resources = base.to_path_buf();
    if let Some(folders) = content121::cached(&stamped(&jars), &cache) {
        log::info!("1.21.1 mods: {} content mod(s) from the cache", folders.len());
        remember_namespaces(&folders);
        // Their code: the runtime boots beside the game's start (clicks pass until it's up).
        let (dir, home) = (dir.clone(), home.clone());
        let started = std::thread::Builder::new()
            .name("1.21.1 runtime start".into())
            .spawn(move || match start(&dir, &home) {
                Ok((runtime, _)) => keep(runtime, &resources),
                Err(e) => log::warn!("1.21.1 mods: their code doesn't run: {e}"),
            });
        if let Err(e) = started {
            log::warn!("1.21.1 mods: their code doesn't run: {e}");
        }
        return folders;
    }
    let started = std::time::Instant::now();
    log::info!(
        "1.21.1 mods: making the content of {} jar(s) (once for this set of mods)",
        jars.len()
    );
    let made = start(&dir, &home).and_then(|(mut runtime, _)| {
        let built = content121::build(&mut runtime, &jars, Some(base), &cache, &|l| {
            log::info!("{l}")
        });
        keep(runtime, base);
        built
    });
    match made {
        Ok(folders) => {
            let _ = std::fs::write(cache.join("stamp"), content121::stamp(&stamped(&jars)));
            log::info!(
                "1.21.1 mods: {} content mod(s) made in {} ms",
                folders.len(),
                started.elapsed().as_millis()
            );
            remember_namespaces(&folders);
            folders
        }
        Err(e) => {
            log::warn!("1.21.1 mods: their content was not made: {e}");
            Vec::new()
        }
    }
}
