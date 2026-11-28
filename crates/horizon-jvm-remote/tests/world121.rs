//! The 1.21.1 world mirror with Horizon behind it: a fake world answers the runtime's reads
//! (`blockState`, `blockEntity`) and takes what the mods' code did as an outcome. Needs the same
//! cache and platform jar as boot121.rs; passes without them.

mod support;

use horizon_jvm_remote::boot120::{Fabric120, Side};
use horizon_jvm_remote::boot121;
use horizon_jvm_remote::mirror120::World120;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;

struct Fake {
    blocks: HashMap<(i32, i32, i32), String>,
}

impl World120 for Fake {
    fn block_state(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.blocks.get(&(x, y, z)).cloned()
    }
}

#[test]
fn the_runtime_reads_horizons_blocks_and_reports_what_it_set() {
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_default();
    let cache = std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .unwrap_or_else(|| home.join(".cache/horizon-121"))
        .join(boot121::MINECRAFT);
    let platform = cache.join("horizon/platform121.jar");
    if !cache.join("launch.json").exists() || !platform.exists() {
        eprintln!("no 1.21.1 cache or platform jar (skipping)");
        return;
    }
    let Some(bridge) = support::bridge_classes_121("world") else {
        return;
    };
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("game121-world");
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    let config = Fabric120 {
        java: boot121::java(),
        install: cache,
        bridge,
        game_dir: game,
        mods: None,
        platform: Some(platform),
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|l: &str| println!("{l}")),
    };
    let (mut runtime, _) = match boot121::start(&config) {
        Ok(started) => started,
        Err(e) if e.contains("needs Java 21") => return,
        Err(e) => panic!("1.21.1 boots: {e}"),
    };
    let mut blocks = HashMap::new();
    blocks.insert(
        (1, 64, 1),
        "minecraft:lever[face=floor,facing=north,powered=false]".to_string(),
    );
    let world = Fake { blocks };
    let overworld = "minecraft:overworld";
    // A write is an event for Horizon, not a change the runtime keeps.
    let (changed, outcome) = runtime
        .place_in_world(&world, overworld, [0, 64, 0], "minecraft:stone")
        .unwrap();
    assert!(changed);
    assert_eq!(outcome.set.len(), 1);
    assert_eq!(outcome.set[0].pos, [0, 64, 0]);
    assert_eq!(outcome.set[0].state, "minecraft:stone");
    // A click reads Horizon's lever, and the powered state it writes goes back as a set block.
    let used = runtime
        .use_block_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [1, 64, 1],
            "minecraft:air",
            0,
            false,
        )
        .unwrap();
    assert!(used.result >= 1, "{used:?}");
    assert_eq!(used.outcome.set.len(), 1, "{used:?}");
    assert!(used.outcome.set[0].state.contains("powered=true"));
    runtime.stop();
}
