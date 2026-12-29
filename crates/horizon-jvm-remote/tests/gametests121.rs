//! The game tests mods bring (Fabric API's `-testmod`), run in the standalone 1.21.1 mirror
//! (`GameTests121`). Needs the cache and platform jar as boot121.rs, and the mods' folder in
//! `HORIZON_121_GAMETESTS` (Fabric API and its test mod); passes without them. `HORIZON_GAMETEST`
//! runs only those with that in their name.

mod support;

use horizon_jvm_remote::boot120::{Fabric120, Side};
use horizon_jvm_remote::boot121;
use std::path::PathBuf;
use std::sync::Arc;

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
        "featuresEnabled",
        "expects a world with the bundle experiment on",
    ),
    ("conditionalRecipes", "the same"),
];

#[test]
fn the_mods_own_game_tests_pass() {
    let Some(mods) = std::env::var_os("HORIZON_121_GAMETESTS").map(PathBuf::from) else {
        eprintln!("HORIZON_121_GAMETESTS isn't set (skipping)");
        return;
    };
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_default();
    let cache = std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .unwrap_or_else(|| home.join(".cache/horizon-121"))
        .join(boot121::MINECRAFT);
    if !cache.join("launch.json").exists() || !cache.join("horizon/platform121.jar").exists() {
        eprintln!("no 1.21.1 cache or platform jar (skipping)");
        return;
    }
    let Some(bridge) = support::bridge_classes_121("gametests") else {
        return;
    };
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game121-gametests");
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    let config = Fabric120 {
        java: boot121::java(),
        platform: Some(cache.join("horizon/platform121.jar")),
        install: cache,
        bridge,
        game_dir: game,
        mods: Some(mods),
        max_heap: "2G".into(),
        jvm_args: vec![],
        side: Side::Client,
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|line: &str| eprintln!("{line}")),
    };
    let (mut runtime, _) = boot121::start(&config).unwrap_or_else(|e| panic!("boots: {e}"));
    let only = std::env::var("HORIZON_GAMETEST").unwrap_or_default();
    let said = runtime.game_tests(&only).unwrap();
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
