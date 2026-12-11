// game-module-cfg: feature = "java-mods-1710"
//! Forge 1.7.10 mods (docs/java-bridge-1710.md, phase 2 and 3): when `mods-java-1.7.10/` beside
//! `options.txt` holds jars, their blocks, items and recipes become content mods the game loads like
//! any other. The jars run unmodified in a JVM of their own (horizon-jvm-remote's `forge1710`),
//! which says what they register (`content1710`); the result is cached under the jars' stamp, and
//! the JVM is stopped once it is made.
//!
//! Needs, on this machine, `fetch1710.py`'s folder (`HORIZON_1710_CACHE`, default
//! `~/.cache/horizon-1710`) and `build1710.sh`'s platform jar in it. Without them the game says
//! which command to run and starts without the 1.7.10 mods.
//!
//! Not yet: their code running in Horizon's world (the world mirror, phase 3's second half), shapes
//! beyond full cubes (phase 4), screens (phase 5).

use horizon_jvm_remote::{content1710, forge1710};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

/// The folder of the 1.7.10 mods, beside `options.txt`.
pub(in crate::game) const DIR: &str = "mods-java-1.7.10";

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

/// The content mods made from the jars in `mods-java-1.7.10/`: read back from the cache when the
/// jars are the ones they were made from, else made now with a Forge 1.7.10 that is stopped after.
/// Empty when there are no jars or the 1.7.10 install is missing.
pub(in crate::game) fn content(_base: &Path) -> Vec<PathBuf> {
    let dir = super::Game::options_path().with_file_name(DIR);
    let jars = jars(&dir);
    if jars.is_empty() {
        return Vec::new();
    }
    log::info!("1.7.10 mods: {} jar(s)", jars.len());
    let install = forge1710::default_install();
    let platform = install.join("horizon/platform1710.jar");
    if !install.join("launch.json").exists() || !platform.exists() {
        log::warn!(
            "1.7.10 mods: no {} or no {} (run tools/java_bridge/fetch1710.py --no-assets, then build1710.sh); they are left out",
            install.display(),
            platform.display()
        );
        return Vec::new();
    }
    let home = super::mods::horizon_cache().join("java-1710");
    let config = forge1710::Forge1710 {
        java: forge1710::find_java(),
        install,
        game_dir: home.join("game"),
        platform,
        mods: jars,
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(|line: &str| log::info!("{line}")),
    };
    match content1710::make(&config, &home.join("content"), &|l| log::info!("{l}")) {
        Ok(folders) => {
            log::info!("1.7.10 mods: {} content mod(s)", folders.len());
            folders
        }
        Err(e) => {
            log::warn!("1.7.10 mods: their content was not made: {e}");
            Vec::new()
        }
    }
}
