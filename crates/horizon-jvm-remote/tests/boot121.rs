//! Fabric 1.21.1 booted from Rust through the socket transport, in a child JVM, with the
//! pinned Fabric API and any mods in `HORIZON_121_MODS`. Needs fetch120.py's folder for the
//! `fabric121` runtime (`HORIZON_121_CACHE`, default `~/.cache/horizon-121`) and a JDK 21+;
//! passes without them.
//!   python3 -I tools/java_bridge/fetch120.py --runtime fabric121
//!   cargo test -p horizon-jvm-remote --test boot121 -- --nocapture

mod support;

use horizon_jvm_remote::boot120::{Fabric120, Side};
use horizon_jvm_remote::boot121;
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// The bridge's `remote` and `r121` classes, compiled into the target folder.
fn bridge_classes(name: &str) -> Option<PathBuf> {
    let home = support::java_home()?;
    let manifest = Path::new(env!("CARGO_MANIFEST_DIR"));
    let out = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join(format!("bridge121-classes-{name}"));
    let _ = std::fs::remove_dir_all(&out);
    let mut sources = Vec::new();
    for dir in ["remote", "r121"] {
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

/// fetch120.py's folder for 1.21.1, or `None` (and a note) without one.
fn cache() -> Option<PathBuf> {
    let cache = std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".cache/horizon-121")))?
        .join(boot121::MINECRAFT);
    if !cache.join("launch.json").exists() {
        eprintln!(
            "no {}: run tools/java_bridge/fetch120.py --runtime fabric121 (skipping)",
            cache.display()
        );
        return None;
    }
    Some(cache)
}

type Lines = Arc<std::sync::Mutex<Vec<String>>>;

fn config(cache: PathBuf, bridge: PathBuf, game: PathBuf, lines: Lines) -> Fabric120 {
    Fabric120 {
        // The child's Java: HORIZON_121_JAVA (a `java` executable, 21 or newer), else the best
        // JDK found (25 if there is one: boot121::java).
        java: boot121::java(),
        install: cache,
        bridge,
        game_dir: game,
        mods: None,
        platform: None,
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(move |l: &str| {
            println!("{l}");
            lines.lock().unwrap().push(l.to_string());
        }),
    }
}

#[test]
fn fabric_1_21_1_boots_in_its_own_jvm_and_reports() {
    let Some(cache) = cache() else { return };
    let Some(bridge) = bridge_classes("boots") else {
        eprintln!("no JDK (skipping)");
        return;
    };
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game121");
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    if let Some(dir) = std::env::var_os("HORIZON_121_MODS").map(PathBuf::from) {
        for entry in std::fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            std::fs::copy(&path, game.join("mods").join(path.file_name().unwrap())).unwrap();
        }
    }
    let lines: Lines = Arc::default();
    let config = config(cache, bridge, game, lines.clone());
    let (mut runtime, report) = match boot121::start(&config) {
        Ok(started) => started,
        // A JDK older than 21 cannot run 1.21.1: not a failure of the bridge.
        Err(e) if e.contains("needs Java 21") => {
            eprintln!("{e} (skipping)");
            return;
        }
        Err(e) => panic!("1.21.1 boots: {e}"),
    };
    let r: serde_json::Value = serde_json::from_str(&report).unwrap();

    // Facts of vanilla 1.21.1, known independently of this code.
    assert_eq!(r["minecraft"], "1.21.1");
    // Durability is an item's default data component since 1.20.5.
    assert_eq!(r["items"]["minecraft:diamond_sword"]["damage"], 1561);
    assert_eq!(r["items"]["minecraft:ender_pearl"]["stack"], 16);
    assert_eq!(r["blocks"]["minecraft:oak_stairs"]["states"], 80);
    assert_eq!(r["blocks"]["minecraft:glowstone"]["light"], 15);
    // The crafter (1.20.3) and 1.21's trial chambers blocks exist; 1.20.1 has none of them.
    for block in ["crafter", "trial_spawner", "vault"] {
        assert!(
            r["blocks"][format!("minecraft:{block}")].is_object(),
            "{block}"
        );
    }
    assert_eq!(r["biomes"].as_object().map(|b| b.len()), Some(2));
    assert_eq!(r["problems"], serde_json::json!([]), "{report}");
    assert_eq!(
        runtime.call("ping").expect("answers"),
        "pong",
        "the runtime answers after the boot"
    );
    runtime.stop();
    assert!(
        lines
            .lock()
            .unwrap()
            .iter()
            .any(|l| l.contains("Fabric 1.21.1 ready"))
    );
}

/// `build121.sh`'s platform jar, or `None` (and a note) without one.
fn platform(cache: &Path) -> Option<PathBuf> {
    let jar = cache.join("horizon/platform121.jar");
    if !jar.exists() {
        eprintln!(
            "no {}: run tools/java_bridge/build121.sh (skipping)",
            jar.display()
        );
        return None;
    }
    Some(jar)
}

/// An item's numbers are its default data components in 1.21.1: the facts carry them in the
/// components' own JSON, read from a running game, with vanilla's items for a mod-free check.
#[test]
fn the_content_facts_carry_items_as_their_default_components() {
    let Some(cache) = cache() else { return };
    let Some(platform) = platform(&cache) else {
        return;
    };
    let Some(bridge) = bridge_classes("facts") else {
        return;
    };
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game121-facts");
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    let lines: Lines = Arc::default();
    let mut config = config(cache, bridge, game.clone(), lines);
    config.platform = Some(platform);
    // Vanilla's items too, so there is something to check without a mod.
    config.jvm_args = vec!["-Dhorizon.facts.vanilla_items=true".into()];
    let (mut runtime, _) = match boot121::start(&config) {
        Ok(started) => started,
        Err(e) if e.contains("needs Java 21") => return,
        Err(e) => panic!("1.21.1 boots: {e}"),
    };
    let out = game.join("facts.json");
    runtime.facts(&out).expect("the facts are written");
    runtime.stop();
    let facts: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(&out).unwrap()).unwrap();
    assert_eq!(facts["minecraft"], "1.21.1");
    let sword = &facts["items"]["minecraft:diamond_sword"]["components"];
    assert_eq!(sword["minecraft:max_damage"], 1561);
    assert_eq!(
        sword["minecraft:attribute_modifiers"]["modifiers"][0]["amount"],
        6.0
    );
    let apple = &facts["items"]["minecraft:golden_apple"]["components"];
    assert_eq!(apple["minecraft:food"]["nutrition"], 4);
    assert_eq!(apple["minecraft:rarity"], "rare");
    // A tool's block sets are tags: the codec of the component only encodes them against the
    // built-in registries (against another registry set they are "not valid").
    let pickaxe = &facts["items"]["minecraft:diamond_pickaxe"]["components"]["minecraft:tool"];
    assert_eq!(pickaxe["rules"][1]["blocks"], "#minecraft:mineable/pickaxe");
    assert_eq!(facts["skipped_components"], serde_json::json!({}));
    // Tags as a server's data packs make them (vanilla's TagLoader, tags naming tags resolved):
    // 1.21.1 has 11 planks (a mod such as Tech Reborn adds more), and the pickaxe mines stone.
    assert_eq!(
        facts["tags"]["item"]["minecraft:planks"]
            .as_array()
            .map(|a| a.len()),
        Some(11)
    );
    assert!(
        facts["tags"]["block"]["minecraft:mineable/pickaxe"]
            .as_array()
            .unwrap()
            .contains(&serde_json::json!("minecraft:stone"))
    );
    // Blocks as 1.20.1's facts have them.
    let stairs = &facts["blocks"]["minecraft:oak_stairs"];
    assert_eq!(stairs["states"].as_object().map(|s| s.len()), Some(80));
}

/// The 1.21.1 world as Horizon's (M2): a mirror level made without a server, and blocks placed
/// and read through the game's own `Level.setBlock` and `getBlockState` (the mixins).
#[test]
fn a_mirror_level_places_and_reads_blocks_through_the_games_own_calls() {
    let Some(cache) = cache() else { return };
    let Some(platform) = platform(&cache) else {
        return;
    };
    let Some(bridge) = bridge_classes("mirror") else {
        return;
    };
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game121-mirror");
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    let lines: Lines = Arc::default();
    let mut config = config(cache, bridge, game, lines);
    config.platform = Some(platform);
    let (mut runtime, _) = match boot121::start(&config) {
        Ok(started) => started,
        Err(e) if e.contains("needs Java 21") => return,
        Err(e) => panic!("1.21.1 boots: {e}"),
    };
    runtime.mirror_standalone().unwrap();
    let overworld = "minecraft:overworld";
    assert_eq!(
        runtime.block_at(overworld, [1, 64, 2]).unwrap(),
        "minecraft:air"
    );
    let stairs = "minecraft:oak_stairs[facing=west,half=top,shape=straight,waterlogged=false]";
    assert!(runtime.place(overworld, [1, 64, 2], stairs).unwrap());
    assert_eq!(runtime.block_at(overworld, [1, 64, 2]).unwrap(), stairs);
    // The same state again changes nothing, as vanilla's setBlock answers.
    assert!(!runtime.place(overworld, [1, 64, 2], stairs).unwrap());
    // Out of the build range: nothing is placed.
    assert!(!runtime.place(overworld, [0, 4000, 0], stairs).unwrap());
    // A container block gets its block entity with the block (as a chunk makes it); what a
    // mod's code puts in it is what Horizon would be sent.
    let chest = "minecraft:chest[facing=north,type=single,waterlogged=false]";
    assert!(runtime.place(overworld, [5, 64, 5], chest).unwrap());
    assert!(
        runtime
            .entity_at(overworld, [5, 64, 5])
            .unwrap()
            .contains("minecraft:chest")
    );
    assert!(
        runtime
            .set_slot(overworld, [5, 64, 5], 3, "minecraft:diamond", 7)
            .unwrap()
    );
    let nbt = runtime.entity_at(overworld, [5, 64, 5]).unwrap();
    assert!(
        nbt.contains("minecraft:diamond") && nbt.contains("Slot:3b"),
        "{nbt}"
    );
    assert_eq!(runtime.entity_at(overworld, [6, 64, 5]).unwrap(), "");
    // The server's own data, as vanilla's WorldLoader makes it: recipes, damage types, biomes, tags.
    let data = runtime.server_data(overworld).unwrap();
    assert!(
        data.contains("fall=true") && data.contains("planks=true"),
        "{data}"
    );
    assert!(!data.contains("recipes=0 "), "{data}");
    // A player's click, through vanilla's own game mode: a lever turns on, and the world is
    // Horizon's, so the block read back is the one the player's use wrote.
    let lever = "minecraft:lever[face=floor,facing=north,powered=false]";
    assert!(runtime.place(overworld, [8, 64, 8], lever).unwrap());
    let (code, _, _, _, _) = runtime
        .use_block(overworld, [8, 64, 8], "minecraft:air", 0, false)
        .unwrap();
    assert!(code >= 1, "the lever consumed the click");
    assert!(
        runtime
            .block_at(overworld, [8, 64, 8])
            .unwrap()
            .contains("powered=true")
    );
    // A block entity's tick, from vanilla's own ticker: a furnace given an ore and a fuel starts
    // to burn and lights itself (the recipes are the server's own data).
    let furnace = "minecraft:furnace[facing=north,lit=false]";
    assert!(runtime.place(overworld, [12, 64, 12], furnace).unwrap());
    assert!(
        runtime
            .set_slot(overworld, [12, 64, 12], 0, "minecraft:raw_iron", 1)
            .unwrap()
    );
    assert!(
        runtime
            .set_slot(overworld, [12, 64, 12], 1, "minecraft:coal", 1)
            .unwrap()
    );
    assert_eq!(
        runtime
            .tick_block_entities(overworld, &[[12, 64, 12], [13, 64, 12]])
            .unwrap(),
        1
    );
    assert!(
        runtime
            .block_at(overworld, [12, 64, 12])
            .unwrap()
            .contains("lit=true")
    );
    // A scheduled block tick: a lit lamp with no power switches itself off when its tick runs.
    assert!(
        runtime
            .place(overworld, [16, 64, 16], "minecraft:redstone_lamp[lit=true]")
            .unwrap()
    );
    assert_eq!(
        runtime
            .tick_blocks(overworld, &[[16, 64, 16]], false)
            .unwrap(),
        1
    );
    assert!(
        runtime
            .block_at(overworld, [16, 64, 16])
            .unwrap()
            .contains("lit=false")
    );
    // Random ticks only reach blocks that take them (stone does not).
    assert!(
        runtime
            .place(overworld, [17, 64, 16], "minecraft:stone")
            .unwrap()
    );
    assert_eq!(
        runtime
            .tick_blocks(overworld, &[[17, 64, 16]], true)
            .unwrap(),
        0
    );
    // A click that opens a menu (a chest): its type and title come back for Horizon's screen.
    let (_, _, _, menu, title) = runtime
        .use_block(overworld, [5, 64, 5], "minecraft:air", 0, false)
        .unwrap();
    assert_eq!(menu, "minecraft:generic_9x3");
    assert!(title.contains("container.chest"), "{title}");
    // A shift-click in the open chest menu moves the diamonds out into the player's inventory.
    let slots = runtime.menu_click(3, 0, 1).unwrap();
    assert!(slots.starts_with(",,,,"), "slot 3 is empty now: {slots}");
    assert!(slots.contains("minecraft:diamondx7"), "{slots}");
    assert!(
        !runtime
            .entity_at(overworld, [5, 64, 5])
            .unwrap()
            .contains("diamond")
    );
    // Items a mod drops go to Horizon to spawn, with their components as the game saves them.
    runtime.take_events().unwrap();
    assert!(
        runtime
            .drop_item(overworld, [3.5, 65.0, 3.5], "minecraft:diamond_sword", 1)
            .unwrap()
    );
    let events = runtime.take_events().unwrap();
    assert!(
        events.starts_with("spawnItem[minecraft:overworld, 3.5, 65.0, 3.5"),
        "{events}"
    );
    assert!(events.contains("minecraft:diamond_sword"), "{events}");
    runtime.stop();
}
