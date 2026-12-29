//! The game tests mods bring (Fabric API's `-testmod`), run in the 1.20.1 mirror of an empty world
//! (`GameTests120`). As gametests121.rs, with the mods' folder in `HORIZON_120_GAMETESTS`.

mod support;

use horizon_jvm_remote::boot120::{self, Fabric120, Side};
use horizon_jvm_remote::mirror120::World120;
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// The bridge's `remote` and `r120` classes, compiled into the target folder.
fn bridge_classes() -> Option<PathBuf> {
    static CLASSES: std::sync::OnceLock<Option<PathBuf>> = std::sync::OnceLock::new();
    CLASSES.get_or_init(compile_bridge).clone()
}

fn compile_bridge() -> Option<PathBuf> {
    let home = support::java_home()?;
    let manifest = Path::new(env!("CARGO_MANIFEST_DIR"));
    let out = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("bridge120-classes");
    let _ = std::fs::remove_dir_all(&out);
    let mut sources = Vec::new();
    for dir in ["remote", "r120"] {
        let dir = manifest
            .join("../horizon-jvm/java/dev/horizonlab/bridge")
            .join(dir);
        for entry in std::fs::read_dir(dir).ok()? {
            let path = entry.ok()?.path();
            if path.extension().is_some_and(|e| e == "java") {
                sources.push(path);
            }
        }
    }
    let status = std::process::Command::new(home.join("bin/javac"))
        .args(["--release", "17", "-proc:none", "-nowarn", "-d"])
        .arg(&out)
        .args(&sources)
        .status()
        .ok()?;
    assert!(status.success(), "javac failed");
    Some(out)
}

/// fetch120.py's folder, or `None` (and a note) without one.
fn cache() -> Option<PathBuf> {
    let cache = std::env::var_os("HORIZON_120_CACHE")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".cache/horizon-120")))?
        .join("1.20.1");
    if !cache.join("launch.json").exists() {
        eprintln!(
            "no {}: run tools/java_bridge/fetch120.py (skipping)",
            cache.display()
        );
        return None;
    }
    Some(cache)
}

/// Air everywhere.
struct Empty;

impl World120 for Empty {
    fn block_state(&self, _: &str, _: i32, _: i32, _: i32) -> Option<String> {
        Some("minecraft:air".into())
    }
}

/// What no mirror can pass, and why.
const NOT_OURS: &[(&str, &str)] = &[
    (
        "Comparator",
        "a comparator is vanilla's block: Horizon ticks it, and none is behind this",
    ),
    (
        "ExampleTestSuite.diamond",
        "its structure is a file of Fabric's own build",
    ),
    (
        "conditionalRecipes",
        "expects a world with the bundle experiment on",
    ),
];

#[test]
fn the_mods_own_game_tests_pass() {
    let Some(mods) = std::env::var_os("HORIZON_120_GAMETESTS").map(PathBuf::from) else {
        eprintln!("HORIZON_120_GAMETESTS isn't set (skipping)");
        return;
    };
    let Some(cache) = cache() else { return };
    let platform = cache.join("horizon/platform120.jar");
    let Some(bridge) = bridge_classes() else {
        return;
    };
    if !platform.exists() {
        return;
    }
    let config = Fabric120 {
        java: support::java_home().unwrap().join("bin/java"),
        platform: Some(platform),
        install: cache,
        bridge,
        game_dir: PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game120-gametests"),
        mods: Some(mods),
        side: Side::Client,
        max_heap: "2G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|line: &str| eprintln!("{line}")),
    };
    let (mut runtime, _) = boot120::start(&config).unwrap_or_else(|e| panic!("boots: {e}"));
    let only = std::env::var("HORIZON_GAMETEST").unwrap_or_default();
    let said = runtime.game_tests(&Empty, &only).unwrap();
    for line in &said {
        println!("{line}");
    }
    let failed: Vec<&String> = said
        .iter()
        .filter(|l| l.starts_with("FAIL"))
        .filter(|l| !NOT_OURS.iter().any(|(name, _)| l.contains(name)))
        .collect();
    println!("{} tests, {} failed", said.len(), failed.len());
    assert!(!said.is_empty(), "the mods bring no game test");
    assert!(failed.is_empty(), "{failed:#?}");
}
