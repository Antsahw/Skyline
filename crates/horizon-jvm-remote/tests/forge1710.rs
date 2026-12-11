//! Forge 1.7.10 booted from Rust (docs/java-bridge-1710.md, phase 1): the game in a child JVM
//! under lwjgl3ify, its window hidden, with the platform and any mods in `HORIZON_1710_MODS` (a
//! folder of jars, as `mods-java-1.7.10/`), answering through the socket. Needs fetch1710.py's
//! install, build1710.sh's platform jar and a display (Xvfb will do); passes without them.
//!   python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh
//!   HORIZON_1710_MODS=mods-java-1.7.10 cargo test -p horizon-jvm-remote --test forge1710 -- --nocapture

use horizon_jvm_remote::forge1710::{self, Forge1710};
use std::path::PathBuf;
use std::sync::Arc;

#[test]
fn forge_1710_boots_hidden_and_reports_the_mods_content() {
    let install = forge1710::default_install();
    let platform = install.join("horizon/platform1710.jar");
    if !install.join("launch.json").exists() || !platform.exists() {
        eprintln!("no 1.7.10 install or platform: fetch1710.py, build1710.sh (skipping)");
        return;
    }
    if std::env::var_os("DISPLAY").is_none() && std::env::var_os("WAYLAND_DISPLAY").is_none() {
        eprintln!("no display (skipping)");
        return;
    }
    let mods: Vec<PathBuf> = std::env::var_os("HORIZON_1710_MODS")
        .and_then(|d| std::fs::read_dir(PathBuf::from(d)).ok())
        .map(|r| {
            r.flatten()
                .map(|e| e.path())
                .filter(|p| p.extension().is_some_and(|e| e == "jar"))
                .collect()
        })
        .unwrap_or_default();
    let config = Forge1710 {
        java: forge1710::find_java(),
        install,
        game_dir: std::env::temp_dir().join(format!("horizon-1710-{}", std::process::id())),
        platform,
        mods: mods.clone(),
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|l: &str| println!("{l}")),
    };
    let started = std::time::Instant::now();
    let (mut runtime, report) = forge1710::start(&config).expect("Forge 1.7.10 boots");
    println!("booted in {:?}", started.elapsed());
    if let Some(path) = std::env::var_os("HORIZON_1710_REPORT") {
        std::fs::write(path, &report).expect("the report is written");
    }
    let json: serde_json::Value = serde_json::from_str(&report).expect("the report is JSON");
    let blocks = json["blocks"].as_array().expect("blocks");
    let items = json["items"].as_array().expect("items");
    println!(
        "mods {}, blocks {}, items {}, biomes {}, entities {}",
        json["mods"].as_object().map_or(0, |m| m.len()),
        blocks.len(),
        items.len(),
        json["biomes"].as_array().map_or(0, |b| b.len()),
        json["entities"].as_array().map_or(0, |e| e.len()),
    );
    assert!(json["mods"]["FML"].is_object() || json["mods"]["Forge"].is_object(), "{report:.300}");
    assert!(
        blocks.iter().any(|b| b[1] == "minecraft:stone"),
        "vanilla's blocks are in the registry, by their names"
    );
    assert_eq!(runtime.call("ping").unwrap(), "pong");
    let content = runtime.call("content").expect("the content facts");
    if let Some(path) = std::env::var_os("HORIZON_1710_CONTENT") {
        std::fs::write(path, &content).expect("the content is written");
    }
    assert!(serde_json::from_str::<serde_json::Value>(&content).is_ok(), "{content:.300}");
    if let Some(out) = std::env::var_os("HORIZON_1710_MODS_OUT") {
        let built = horizon_jvm_remote::content1710::build(&content, &mods, std::path::Path::new(&out))
            .expect("the content mods");
        println!("content mods: {built:?}");
        assert!(built.blocks > 0 && built.items > 0, "{built:?}");
    }
    if mods.iter().any(|m| m.to_string_lossy().contains("LOTR")) {
        assert!(json["mods"]["lotr"].is_object(), "LOTR loaded");
        let lotr_blocks = blocks.iter().filter(|b| b[1].as_str().is_some_and(|n| n.starts_with("lotr:"))).count();
        println!("LOTR's blocks: {lotr_blocks}");
        assert!(lotr_blocks > 100, "LOTR's blocks are reported");
    }
    runtime.stop();
}
