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

fn boot(name: &str, mods: Option<PathBuf>) -> Option<horizon_jvm_remote::boot121::Runtime121> {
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
        return None;
    }
    let bridge = support::bridge_classes_121(name)?;
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join(format!("game121-{name}"));
    let _ = std::fs::remove_dir_all(game.join("mods"));
    std::fs::create_dir_all(game.join("mods")).unwrap();
    let config = Fabric120 {
        java: boot121::java(),
        install: cache,
        bridge,
        game_dir: game,
        mods,
        platform: Some(platform),
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|l: &str| println!("{l}")),
    };
    match boot121::start(&config) {
        Ok((runtime, _)) => Some(runtime),
        Err(e) if e.contains("needs Java 21") => None,
        Err(e) => panic!("1.21.1 boots: {e}"),
    }
}

#[test]
fn the_runtime_reads_horizons_blocks_and_reports_what_it_set() {
    let Some(mut runtime) = boot("world", None) else {
        return;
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

/// Real mods in the mirror (`HORIZON_121_MODS`: a folder of 1.21.1 Fabric mods with Farmer's
/// Delight and Tech Reborn among them): their blocks place, open their menus and tick.
#[test]
fn real_mods_blocks_place_open_menus_and_tick() {
    let Some(mods) = std::env::var_os("HORIZON_121_MODS").map(PathBuf::from) else {
        eprintln!("HORIZON_121_MODS is not set (skipping)");
        return;
    };
    let Some(mut runtime) = boot("mods", Some(mods)) else {
        return;
    };
    let pot = "farmersdelight:cooking_pot[facing=north,support=none,waterlogged=false]";
    let furnace = "techreborn:iron_furnace[active=false,facing=north]";
    let stove = "farmersdelight:stove[facing=north,lit=false]";
    // Horizon's world, with the blocks the later calls read (a call's writes are Horizon's to apply).
    let world = Fake {
        blocks: HashMap::from([
            ((0, 64, 0), pot.to_string()),
            ((4, 64, 0), furnace.to_string()),
            ((8, 64, 0), stove.to_string()),
        ]),
    };
    let overworld = "minecraft:overworld";
    let (changed, outcome) = runtime
        .place_in_world(&world, overworld, [12, 64, 0], pot)
        .unwrap();
    assert!(changed);
    // The mod's block comes with its block entity, which Horizon is sent.
    assert!(
        outcome
            .block_entities
            .iter()
            .any(|e| e.snbt.contains("farmersdelight:cooking_pot")),
        "{outcome:?}"
    );
    // The click opens the pot's own menu, its title from the mod.
    let used = runtime
        .use_block_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [0, 64, 0],
            "minecraft:air",
            0,
            false,
        )
        .unwrap();
    let menu = used
        .menu
        .clone()
        .unwrap_or_else(|| panic!("the pot opened a menu: {used:?}"));
    assert_eq!(menu.0, "farmersdelight:cooking_pot");
    // Tech Reborn's iron furnace and Farmer's Delight's stove tick without failing.
    for (state, at) in [(furnace, [4, 64, 0]), (stove, [8, 64, 0])] {
        let (ticked, _) = runtime
            .tick_block_entities_in_world(&world, overworld, &[at])
            .unwrap();
        assert_eq!(ticked, 1, "{state}");
    }
    runtime.stop();
}
