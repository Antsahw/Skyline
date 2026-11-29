//! NeoForge 1.21.1 booted from Rust (docs/java-bridge-121.md, M7): its client in a child JVM,
//! hidden once loaded, with the platform and any mods in `HORIZON_NEO_MODS` (a folder of jars,
//! as `mods-java-neoforge-1.21.1/`), answering through the socket. Needs fetch121neo.py's install,
//! build121neo.sh's platform jar and a display (Xvfb will do); passes without them.
//!   python3 -I tools/java_bridge/fetch121neo.py && tools/java_bridge/build121neo.sh
//!   cargo test -p horizon-jvm-remote --test neoforge121 -- --nocapture

use horizon_jvm_remote::neoforge121::{self, NeoForge121};
use std::path::PathBuf;
use std::sync::Arc;

#[test]
fn neoforge_1_21_1_boots_in_its_own_jvm_and_reports() {
    let Some(cache) = std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".cache/horizon-121")))
        .map(|c| c.join("1.21.1"))
    else {
        return;
    };
    let platform = cache.join("horizon/platform121-neoforge.jar");
    if !cache.join("neoforge/launch.json").exists() || !platform.exists() {
        eprintln!("no NeoForge install or platform: fetch121neo.py, build121neo.sh (skipping)");
        return;
    }
    if std::env::var_os("DISPLAY").is_none() && std::env::var_os("WAYLAND_DISPLAY").is_none() {
        eprintln!("no display (skipping)");
        return;
    }
    let mods = std::env::var_os("HORIZON_NEO_MODS")
        .map(|d| neoforge121::mod_jars(&PathBuf::from(d)))
        .unwrap_or_default();
    let game = std::env::temp_dir().join(format!("horizon-neo121-{}", std::process::id()));
    let config = NeoForge121 {
        java: neoforge121::find_java(),
        install: cache,
        game_dir: game.clone(),
        platform,
        mods: mods.clone(),
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|l: &str| println!("{l}")),
    };
    let started = std::time::Instant::now();
    let (mut runtime, report) = neoforge121::start(&config).expect("NeoForge boots");
    println!("booted in {:?}", started.elapsed());
    let json: serde_json::Value = serde_json::from_str(&report).expect("report is JSON");
    assert_eq!(json["loader"], "neoforge");
    for id in ["minecraft", "neoforge", "horizon_platform121"] {
        assert!(json["mods"][id].is_object(), "{id} is loaded");
    }
    // Facts of vanilla 1.21.1 known on their own.
    assert_eq!(json["blocks"]["minecraft:oak_stairs"]["states"], 80);
    assert_eq!(json["blocks"]["minecraft:stone"]["states"], 1);
    let has = |section: &str, id: &str| {
        json[section]
            .as_array()
            .is_some_and(|a| a.iter().any(|v| v == id))
    };
    assert!(has("items", "minecraft:crafter"));
    assert!(has("block_entity_types", "minecraft:vault"));
    println!(
        "{} mods, {} blocks, {} items, {} entity types",
        json["mods"].as_object().map_or(0, |m| m.len()),
        json["blocks"].as_object().map_or(0, |m| m.len()),
        json["items"].as_array().map_or(0, |m| m.len()),
        json["entity_types"].as_array().map_or(0, |m| m.len()),
    );
    assert_eq!(runtime.call("ping").unwrap(), "pong");
    runtime.stop();
    let _ = std::fs::remove_dir_all(&game);
}
