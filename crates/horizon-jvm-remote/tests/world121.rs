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
    sounds: std::cell::RefCell<Vec<String>>,
}

impl World120 for Fake {
    fn block_state(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        self.blocks.get(&(x, y, z)).cloned()
    }

    fn play_sound(&self, sound: &horizon_jvm_remote::mirror120::PlayedSound) {
        self.sounds.borrow_mut().push(sound.sound.clone());
    }
}

/// Flat ground: grass at y 63, stone under it, air above, plains everywhere (a generating chunk).
struct Flat;

impl World120 for Flat {
    fn block_state(&self, _: &str, _: i32, y: i32, _: i32) -> Option<String> {
        Some(
            match y {
                ..=62 => "minecraft:stone",
                63 => "minecraft:grass_block[snowy=false]",
                _ => "minecraft:air",
            }
            .to_string(),
        )
    }

    fn height(&self, _: &str, _: &str, _: i32, _: i32) -> Option<i32> {
        Some(64)
    }

    fn biome(&self, _: &str, _: i32, _: i32, _: i32) -> Option<String> {
        Some("minecraft:plains".to_string())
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
    blocks.insert(
        (2, 64, 2),
        "minecraft:stone_button[face=floor,facing=north,powered=false]".to_string(),
    );
    blocks.insert((5, 64, 5), "minecraft:farmland[moisture=7]".to_string());
    blocks.insert((5, 65, 5), "minecraft:wheat[age=0]".to_string());
    let world = Fake {
        blocks,
        sounds: Default::default(),
    };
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
            1,
            [1.5, 65.0, 1.5],
            "minecraft:air",
            0,
            false,
            None,
        )
        .unwrap();
    assert!(used.result >= 1, "{used:?}");
    assert_eq!(used.outcome.set.len(), 1, "{used:?}");
    assert!(used.outcome.set[0].state.contains("powered=true"));
    // The lever's click is a sound for Horizon to play.
    assert_eq!(*world.sounds.borrow(), ["minecraft:block.lever.click"]);
    // The game's own commands run in Horizon's world: a command's blocks and words come back.
    let (result, said, ran) = runtime
        .command_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [0.0, 64.0, 0.0],
            4,
            "setblock 3 70 3 minecraft:stone", false)
        .unwrap();
    assert_eq!(result, 1, "{said:?}");
    assert_eq!(ran.set.len(), 1, "{ran:?}");
    assert_eq!(ran.set[0].pos, [3, 70, 3]);
    let (failed, said, _) = runtime
        .command_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [0.0, 64.0, 0.0],
            4,
            "nonsense", false)
        .unwrap();
    assert_eq!(failed, 0);
    assert!(!said.is_empty());
    // The command tree Horizon merges into its own.
    let names = runtime.command_names().unwrap();
    assert!(names.iter().any(|n| n == "setblock"), "{names:?}");
    let tree = runtime.command_tree(&["setblock".to_string()]).unwrap();
    assert_eq!(tree["type"], "root");
    assert!(tree["children"]["setblock"].is_object(), "{tree}");
    // A random tick on a block that has none does nothing; on the lever (no random tick) neither.
    let (ran, _) = runtime
        .tick_blocks_in_world(&world, overworld, &[[1, 64, 1]], true)
        .unwrap();
    assert_eq!(ran, 0);
    // A crop's random tick runs the block's own code: it grows, as a set block for Horizon.
    let mut grown = false;
    for _ in 0..200 {
        let (ran, out) = runtime
            .tick_blocks_in_world(&world, overworld, &[[5, 65, 5]], true)
            .unwrap();
        assert_eq!(ran, 1);
        if out
            .set
            .iter()
            .any(|s| s.state.starts_with("minecraft:wheat[age="))
        {
            grown = true;
            break;
        }
    }
    assert!(grown, "wheat never grew");
    // A scheduled tick: pressing a button asks for one 20 ticks on, which runs when due and
    // lets the button out again.
    runtime.server_tick_in_world(&world, 100).unwrap();
    let pressed = runtime
        .use_block_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [2, 64, 2],
            1,
            [2.5, 65.0, 2.5],
            "minecraft:air",
            0,
            false,
            None,
        )
        .unwrap();
    assert!(
        pressed
            .outcome
            .set
            .iter()
            .any(|s| s.state.contains("powered=true")),
        "{pressed:?}"
    );
    let mut held = HashMap::new();
    held.insert(
        (2, 64, 2),
        "minecraft:stone_button[face=floor,facing=north,powered=true]".to_string(),
    );
    let held = Fake {
        blocks: held,
        sounds: Default::default(),
    };
    let early = runtime.server_tick_in_world(&held, 110).unwrap();
    assert!(early.set.is_empty(), "{early:?}");
    // Saved with the level and read back (as after a restart), the tick still waits.
    let saved = runtime.save_ticks(overworld).unwrap();
    assert!(saved.contains("minecraft:stone_button"), "{saved}");
    runtime.load_ticks(overworld, "").unwrap();
    runtime.load_ticks(overworld, &saved).unwrap();
    let due = runtime.server_tick_in_world(&held, 121).unwrap();
    assert!(
        due.set.iter().any(|s| s.state.contains("powered=false")),
        "{due:?}"
    );
    // A menu's screen: a stonecutter opens, and its screen draws into the recorder.
    let mut cutter = HashMap::new();
    cutter.insert((3, 64, 3), "minecraft:stonecutter".to_string());
    let cutter = Fake {
        blocks: cutter,
        sounds: Default::default(),
    };
    let player = "11111111-2222-3333-4444-555555555555";
    let opened = runtime
        .use_block_in_world(
            &cutter,
            (player, "Tester"),
            overworld,
            [3, 64, 3],
            1,
            [3.5, 65.0, 3.5],
            "minecraft:air",
            0,
            false,
            None,
        )
        .unwrap();
    assert_eq!(
        opened.menu.as_ref().map(|m| m.0.as_str()),
        Some("minecraft:stonecutter"),
        "{opened:?}"
    );
    // Two cobblestone in the first inventory slot, and a click on the stonecutter's input slot
    // with it in hand: the stonecutter takes it, and the inventory slot empties.
    let inventory =
        horizon_jvm_remote::mirror120::inventory_json(&[Some(("minecraft:cobblestone", 2, 0))]);
    let frame = runtime
        .screen_frame(
            &cutter,
            player,
            &inventory,
            [3.5, 65.0, 5.5],
            (320, 240),
            (100, 100),
        )
        .unwrap()
        .expect("a screen for the stonecutter");
    let ops: Vec<serde_json::Value> = serde_json::from_str(&frame).unwrap();
    println!("{frame}");
    assert!(
        ops.iter().any(|o| o["op"] == "blit"
            && o["texture"]
                .as_str()
                .is_some_and(|t| t.contains("stonecutter"))),
        "{frame}"
    );
    assert!(ops.iter().any(|o| o["op"] == "text"), "{frame}");
    // The cobblestone is drawn in its slot; a shift-click on it moves it into the stonecutter
    // (the click runs on the menu), which empties the inventory slot.
    let stone = ops
        .iter()
        .find(|o| {
            o["op"] == "item"
                && o["item"]
                    .as_str()
                    .is_some_and(|i| i.contains("cobblestone"))
        })
        .unwrap_or_else(|| panic!("no cobblestone drawn: {frame}"));
    let (x, y) = (
        stone["x"].as_i64().unwrap() + 8,
        stone["y"].as_i64().unwrap() + 8,
    );
    let click =
        |kind: &str| format!(r#"{{"kind": "{kind}", "x": {x}, "y": {y}, "button": 0, "mods": 1}}"#);
    let pressed = runtime
        .screen_input(&cutter, player, &inventory, &click("press"))
        .unwrap();
    runtime
        .screen_input(&cutter, player, &inventory, &click("release"))
        .unwrap();
    assert!(pressed.open, "{pressed:?}");
    assert_eq!(
        pressed.slots.first().map(|s| (s.0, s.1.is_none())),
        Some((0, true)),
        "{pressed:?}"
    );
    let closed = runtime
        .screen_input(&cutter, player, &inventory, r#"{"kind": "close"}"#)
        .unwrap();
    assert!(!closed.open, "{closed:?}");
    // A break event with no listener changes nothing.
    let broke = runtime
        .after_break_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [1, 64, 1],
            "minecraft:lever[face=floor,facing=north,powered=false]",
            false,
        )
        .unwrap();
    assert!(broke.set.is_empty(), "{broke:?}");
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
        sounds: Default::default(),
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
    // A blast takes the mod's stove by the stove's own code: it goes, and drops itself.
    let (took, blast) = runtime
        .explode_block_in_world(&world, overworld, [8, 64, 0], 3.0, false)
        .unwrap();
    assert!(took, "{blast:?}");
    assert!(
        blast
            .set
            .iter()
            .any(|s| s.pos == [8, 64, 0] && s.state.contains("air")),
        "{blast:?}"
    );
    assert!(
        blast
            .spawned
            .iter()
            .any(|i| i.snbt.contains("farmersdelight:stove")),
        "{blast:?}"
    );
    // The click opens the pot's own menu, its title from the mod.
    let used = runtime
        .use_block_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [0, 64, 0],
            1,
            [0.5, 65.0, 0.5],
            "minecraft:air",
            0,
            false,
            None,
        )
        .unwrap();
    let menu = used
        .menu
        .clone()
        .unwrap_or_else(|| panic!("the pot opened a menu: {used:?}"));
    assert_eq!(menu.0, "farmersdelight:cooking_pot");
    // And the mod's own screen draws it: its texture, in the frame.
    let none = horizon_jvm_remote::mirror120::inventory_json(&[]);
    let frame = runtime
        .screen_frame(
            &world,
            "11111111-2222-3333-4444-555555555555",
            &none,
            [0.5, 65.0, 2.5],
            (427, 240),
            (10, 10),
        )
        .unwrap()
        .expect("the pot has a screen");
    println!("pot screen: {frame}");
    assert!(frame.contains("farmersdelight"), "{frame}");
    // Tech Reborn's iron furnace opens its menu too; its screen needs RebornCore's theme, a
    // client resource the headless client does not reload yet (docs/java-bridge-121.md, M6).
    let furnace_used = runtime
        .use_block_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [4, 64, 0],
            1,
            [4.5, 65.0, 0.5],
            "minecraft:air",
            0,
            false,
            None,
        )
        .unwrap();
    assert_eq!(
        furnace_used.menu.as_ref().map(|m| m.0.as_str()),
        Some("techreborn:iron_furnace"),
        "{furnace_used:?}"
    );
    // Tech Reborn's iron furnace and Farmer's Delight's stove tick without failing.
    for (state, at) in [(furnace, [4, 64, 0]), (stove, [8, 64, 0])] {
        let (ticked, _) = runtime
            .tick_block_entities_in_world(&world, overworld, &[at])
            .unwrap();
        assert_eq!(ticked, 1, "{state}");
    }
    // The furnace has ticked (its slot configuration is made then), and with the mods' client reload run RebornCore's theme is there and the furnace's screen draws.
    let furnace_frame = runtime
        .screen_frame(
            &world,
            "11111111-2222-3333-4444-555555555555",
            &none,
            [4.5, 65.0, 0.5],
            (427, 240),
            (10, 10),
        )
        .unwrap()
        .expect("the furnace has a screen");
    println!(
        "furnace screen: {}",
        &furnace_frame[..furnace_frame.len().min(400)]
    );
    assert!(
        furnace_frame.contains("techreborn") || furnace_frame.contains("reborncore"),
        "{furnace_frame}"
    );
    // The client's block models bake, and the mods' states drawn by code are found.
    let drawn = runtime.drawn_by_code().unwrap();
    println!(
        "drawn by code: {} state(s), e.g. {:?}",
        drawn.len(),
        drawn.first()
    );
    if let Some(state) = drawn.first() {
        let id = state.split('[').next().unwrap().to_owned();
        let world = Fake {
            blocks: HashMap::from([((20, 64, 0), state.clone())]),
            sounds: Default::default(),
        };
        let quads = runtime
            .render_block_in_world(&world, overworld, [20, 64, 0])
            .unwrap().0;
        println!("{id}: {} quad(s)", quads.len());
    }
    // Every kind of block drawn by code, alone in the world with no block entity: how many give quads.
    let mut seen = std::collections::HashSet::new();
    let (mut tried, mut with_quads, mut failed) = (0, 0, 0);
    for state in &drawn {
        let id = state.split('[').next().unwrap().to_owned();
        if !seen.insert(id.clone()) {
            continue;
        }
        let alone = Fake {
            blocks: HashMap::from([((20, 64, 0), state.clone())]),
            sounds: Default::default(),
        };
        tried += 1;
        match runtime.render_block_in_world(&alone, overworld, [20, 64, 0]) {
            Ok((q, _)) if !q.is_empty() => with_quads += 1,
            Ok(_) => {}
            Err(e) => {
                failed += 1;
                println!("code-drawn {id}: {e}");
            }
        }
    }
    println!("code-drawn blocks alone: {tried} kinds, {with_quads} with quads, {failed} failed");
    assert_eq!(failed, 0);
    // The mods' block entity renderers draw what's at the positions (those with none are left out).
    let drawn_entities = runtime
        .render_block_entities(&world, overworld, &[0, 64, 0, 4, 64, 0])
        .unwrap().0;
    println!(
        "block entity renderers: {}",
        &drawn_entities[..drawn_entities.len().min(300)]
    );
    // Blocks of Supplementaries whose block entity has a renderer, each alone in the world.
    let candidates = [
        "supplementaries:pedestal",
        "supplementaries:jar",
        "supplementaries:globe",
        "supplementaries:wind_vane",
        "supplementaries:clock_block",
        "supplementaries:blackboard",
        "supplementaries:notice_board",
        "supplementaries:sign_post",
        "supplementaries:flag_white",
        "supplementaries:bellows",
        "supplementaries:crank",
        "supplementaries:cannon",
        "supplementaries:item_shelf",
        "supplementaries:sconce",
    ];
    let mut drew = Vec::new();
    for (n, id) in candidates.iter().enumerate() {
        let alone = Fake {
            blocks: HashMap::from([((40 + n as i32 * 2, 64, 0), (*id).to_string())]),
            sounds: Default::default(),
        };
        let json = runtime
            .render_block_entities(&alone, overworld, &[40 + n as i32 * 2, 64, 0])
            .unwrap().0;
        // A line each: the position, a tab and its meshes.
        if json.lines().any(|l| l.contains("\t[{")) {
            drew.push(*id);
        }
    }
    println!("block entities drawn by their renderers: {drew:?}");
    // Mod Menu's screen opens with `/modmenu` and draws.
    let me = "11111111-2222-3333-4444-555555555555";
    let (result, _, _) = runtime
        .command_in_world(
            &world,
            (me, "Tester"),
            overworld,
            [0.5, 65.0, 0.5],
            4,
            "modmenu", false)
        .unwrap();
    println!("/modmenu: {result}");
    assert_eq!(result, 1);
    assert_eq!(runtime.opened_screens_in_world(&world).unwrap(), [me]);
    let menu = runtime
        .screen_frame(&world, me, "[]", [0.0; 3], (427, 240), (-1, -1))
        .unwrap()
        .unwrap();
    println!("mod menu frame: {}", &menu[..menu.len().min(300)]);
    assert!(
        menu.contains("\"text\"") || menu.contains("\"fill\""),
        "{menu}"
    );
    let _ = runtime.screen_input(&world, me, "[]", r#"{"kind":"key","key":256,"scancode":1}"#);
    // The mods' entity types are known, and one of them lives and ticks in the mirror level.
    let kinds = runtime.mod_entity_types().unwrap();
    println!("mod entity types: {} e.g. {:?}", kinds.len(), kinds.first());
    assert!(!kinds.is_empty());
    let mut made = 0;
    for kind in kinds.iter().take(40) {
        let (id, _) = runtime
            .spawn_entity_in_world(&world, overworld, kind, [8.5, 65.0, 8.5], 0.0)
            .unwrap();
        if id.is_some() {
            made += 1;
        }
    }
    println!("entities made: {made}");
    assert!(made > 0);
    let mut last = Vec::new();
    for _ in 0..5 {
        last = runtime
            .tick_entities_in_world(&world, overworld, &[], &[])
            .unwrap()
            .0;
    }
    println!(
        "entities after 5 ticks: {}, e.g. {:?}",
        last.len(),
        last.first().map(|e| (&e.kind, e.pos, e.health))
    );
    let alive: std::collections::HashSet<_> = last.iter().map(|e| e.kind.clone()).collect();
    println!(
        "not alive after 5 ticks: {:?}",
        kinds
            .iter()
            .filter(|k| !alive.contains(*k))
            .collect::<Vec<_>>()
    );
    assert!(last.len() <= made && !last.is_empty());
    let looks = runtime.render_entities_in_world(&world, overworld).unwrap();
    let parsed: serde_json::Value = serde_json::from_str(&looks).unwrap();
    let drawn = parsed
        .as_object()
        .unwrap()
        .values()
        .filter(|m| m.as_array().is_some_and(|a| !a.is_empty()))
        .count();
    println!("entities drawn: {drawn} of {}", last.len());
    assert!(drawn > 0, "{}", &looks[..looks.len().min(300)]);
    // A natural spawn is asked of the runtime for each type; the call itself must not fail.
    let mut naturally = 0;
    for kind in kinds.iter().take(40) {
        let (spawned, _) = runtime
            .spawn_natural_in_world(&world, overworld, kind, [30.5, 65.0, 30.5], 0.0, 100.0)
            .unwrap();
        if spawned.is_some() {
            naturally += 1;
        }
    }
    println!("natural spawns that took: {naturally}");
    let mut with_chunk = 0;
    for kind in kinds.iter().take(40) {
        let (spawned, _) = runtime
            .spawn_generated_in_world(&world, overworld, kind, [40, 40], (2, 2), 0.0)
            .unwrap();
        if spawned {
            with_chunk += 1;
        }
    }
    println!("chunk-generation spawns that took: {with_chunk}");
    assert!(with_chunk > 0);
    // The mods' HUD: a frame is asked as a client draws one (what the mods' callbacks draw).
    let state = r#"{"dimension":"minecraft:overworld","health":20.0,"max_health":20.0,"absorption":0.0,"food":18,"saturation":2.5,"exhaustion":0.0,"air":300,"xp_level":3,"xp_progress":0.5,"hurtable":true}"#;
    let (hud, _) = runtime
        .hud_frame_in_world(
            &world,
            "11111111-2222-3333-4444-555555555555",
            "Tester",
            state,
            427,
            240,
        )
        .unwrap();
    println!(
        "hud frame: {} chars, e.g. {}",
        hud.len(),
        &hud[..hud.len().min(160)]
    );
    assert!(hud.starts_with('['));
    // The mods' recipes of their own types are listed for the recipe viewers.
    let recipes = runtime.mod_recipes_in_world(&world).unwrap();
    let parsed: serde_json::Value = serde_json::from_str(&recipes).unwrap();
    println!("mod recipes: {}", parsed.as_array().map_or(0, Vec::len));
    assert!(
        parsed.as_array().is_some_and(|r| !r.is_empty()),
        "no recipes of the mods' own types"
    );
    // The mods' own placed features are listed, and one places with the mods' own code on flat
    // ground (heights and biomes from Horizon).
    let types = runtime.mod_structure_types_in_world(&world).unwrap();
    let placements = runtime.mod_placement_types_in_world(&world).unwrap();
    println!("mod structure types: {types:?}, placement types: {placements:?}");
    let fluids = runtime.mod_fluid_blocks_in_world(&world).unwrap();
    println!("mod fluid blocks: {fluids:?}");
    let looks = runtime.fluid_looks_in_world(&world).unwrap();
    println!("fluid looks: {looks}");
    assert!(
        runtime
            .fluid_changed_in_world(&Flat, "minecraft:overworld", &[0, 64, 0], 10)
            .is_ok()
    );
    for t in &types {
        let r = runtime.structure_start_in_world(&Flat, "minecraft:overworld", t, 1234, [3, 4]);
        println!("structure start {t}: {r:?}");
        assert!(r.is_ok(), "structure start {t}: {r:?}");
    }
    let features = runtime.mod_features_in_world(&world).unwrap();
    println!("mod features: {}", features.len());
    assert!(!features.is_empty());
    let flat = Flat;
    let mut placed_any = 0;
    let mut blocks_set = 0;
    for (n, feature) in features.iter().enumerate() {
        let place = horizon_jvm_remote::mirror120::PlaceFeature {
            dimension: "minecraft:overworld".into(),
            feature: feature.clone(),
            world_seed: 1234,
            chunk: [0, 0],
            index: n as i32,
            step: 9,
            origin: [8, 64, 8],
            region: 0,
            call: 0,
            changed: Vec::new(),
        };
        let (placed, out) = runtime.place_feature_in_world(&flat, &place).unwrap();
        if placed {
            placed_any += 1;
            blocks_set += out.set.len();
            if placed_any <= 3 {
                println!(
                    "placed {feature}: {} blocks, e.g. {:?}",
                    out.set.len(),
                    out.set.first()
                );
            }
        }
    }
    println!(
        "features that placed: {placed_any} of {} ({blocks_set} blocks)",
        features.len()
    );
    assert!(placed_any > 0, "no mod feature placed on flat ground");
    // Their key bindings (the modded ones) are listed, and a press is taken.
    let keys = runtime.mod_keys_in_world(&world).unwrap();
    println!("mod keys: {keys:?}");
    runtime
        .key_press_in_world(
            &world,
            "11111111-2222-3333-4444-555555555555",
            "Tester",
            keys.first().copied().unwrap_or(75),
            true,
        )
        .unwrap();
    // They are saved and, the runtime cleared, come back.
    let saved = runtime.save_entities_in_world(&world, overworld).unwrap();
    assert!(!saved.is_empty());
    runtime.clear_entities_in_world().unwrap();
    assert!(
        runtime
            .tick_entities_in_world(&world, overworld, &[], &[])
            .unwrap()
            .0
            .is_empty()
    );
    let back = runtime
        .load_entities_in_world(&world, overworld, &saved)
        .unwrap();
    println!("entities saved {} back {back}", saved.len());
    assert!(back > 0);
    let last = runtime
        .tick_entities_in_world(&world, overworld, &[], &[])
        .unwrap()
        .0;
    // A player hits a living one of them: its health falls.
    if let Some(mob) = last.iter().find(|e| e.health.is_some()) {
        let before = mob.health.unwrap();
        let hit = runtime
            .entity_action_in_world(
                &world,
                ("11111111-2222-3333-4444-555555555555", "Tester"),
                overworld,
                mob.id,
                true,
                false,
                r#"{count:1,id:"minecraft:netherite_sword",components:{"minecraft:enchantments":{levels:{"minecraft:sharpness":5}}}}"#,
                1,
                false,
                false,
                ([mob.pos[0], mob.pos[1], mob.pos[2] + 1.5], 180.0, 0.0),
                100,
            )
            .unwrap();
        assert_eq!(hit.result, 2);
        let after = runtime
            .tick_entities_in_world(&world, overworld, &[], &[])
            .unwrap()
            .0;
        let now = after.iter().find(|e| e.id == mob.id).and_then(|e| e.health);
        println!("{} health {before} -> {now:?}", mob.kind);
        assert!(now.is_none_or(|h| h < before), "{before} -> {now:?}");
        // Eight for the sword and three for its enchantment, not a bare hand's one (armour takes some).
        assert!(now.is_none_or(|h| h <= 0.0 || h <= before - 5.0), "a sword's blow: {before} -> {now:?}");
    }
    // A break: the mod's block goes as the game's destroyBlock runs it (onRemove), without error.
    runtime
        .before_break_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [0, 64, 0],
            false,
        )
        .unwrap();
    // A mod's spawn egg used on the ground makes its mob in the runtime.
    let ground = Fake { blocks: HashMap::from([((20, 63, 20), "minecraft:stone".to_string())]), sounds: Default::default() };
    let plunderers = |all: &[horizon_jvm_remote::mirror120::ModEntity]| all.iter().filter(|e| e.kind == "supplementaries:plunderer").count();
    let before = plunderers(&runtime.tick_entities_in_world(&ground, overworld, &[], &[]).unwrap().0);
    let egg = runtime
        .use_block_in_world(
            &ground,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            overworld,
            [20, 63, 20],
            1,
            [20.5, 64.0, 20.5],
            "supplementaries:plunderer_spawn_egg",
            1,
            false,
            None,
        )
        .unwrap();
    let after = runtime.tick_entities_in_world(&ground, overworld, &[], &[]).unwrap().0;
    println!("the spawn egg: result {}, plunderers {} -> {}", egg.result, before, plunderers(&after));
    assert_eq!(plunderers(&after), before + 1, "the egg made no plunderer: {egg:?}");
    // Horizon replaced the pot (a piston, a fluid): its going runs with the block entity the
    // mirror kept from the click.
    // Horizon's copy holds a stack: the pot drops it as it goes.
    let held = r#"{id:"farmersdelight:cooking_pot",Inventory:{Items:[{Slot:0b,count:3,id:"minecraft:carrot"}]}}"#;
    let (had, gone) = runtime.removed_in_world(&world, overworld, [0, 64, 0], pot, "minecraft:air", held).unwrap();
    println!("the pot's going: kept {had}, {gone:?}");
    assert!(had, "the pot's block entity wasn't made");
    assert!(gone.spawned.iter().any(|i| i.snbt.contains("minecraft:carrot")), "{gone:?}");
    // Horizon's events as Fabric API's: which have handlers, and each told without failing.
    let all = [
        "incomingDamage", "damagePost", "attackEntity", "entityInteract", "rightClickBlock",
        "leftClickBlock", "rightClickItem", "respawn", "loggedOut", "changedDimension", "entityJoin", "chunks",
    ];
    println!("Fabric events the mods listen to: {:?}", runtime.listened_events(&all).unwrap());
    let sample = serde_json::json!({
        "player": "11111111-2222-3333-4444-555555555555", "name": "Tester",
        "entity": "minecraft:zombie", "at": [2.5, 64.0, 2.5],
        "target": "minecraft:cow", "targetAt": [3.5, 64.0, 3.5],
        "pos": [1, 64, 1], "face": 1, "hand": "main", "stack": "minecraft:stick",
        "damage": "minecraft:generic", "amount": 4.0, "original": 5.0,
        "from": "minecraft:overworld", "to": "minecraft:the_nether", "id": 77,
        "chunks": [[0, 0, "new"], [2, 0, "unload"]],
    });
    for name in all {
        let (out, _) = runtime.event_in_world(&world, overworld, name, &sample.to_string()).unwrap();
        println!("{name}: {out}");
        assert!(!out.contains("\"error\""), "{name}: {out}");
    }
    runtime.stop();
}

/// Payload networking (M3): a mod's receiver gets what the client half sends, and what it sends
/// back comes out as a packet for Horizon to deliver. Uses the `hello121` fixture mod, built by
/// `tools/java_bridge/build121_mod.sh` (skipped when that can't run).
#[test]
fn a_mods_payloads_go_both_ways() {
    let manifest = std::path::Path::new(env!("CARGO_MANIFEST_DIR"));
    let root = manifest.join("../..");
    let mods = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("mods121-fixture");
    let _ = std::fs::remove_dir_all(&mods);
    std::fs::create_dir_all(&mods).unwrap();
    let built = std::process::Command::new(root.join("tools/java_bridge/build121_mod.sh"))
        .arg(root.join("crates/horizon-jvm/java/fixtures/hello121"))
        .arg(mods.join("hello121.jar"))
        .output();
    if !built.as_ref().is_ok_and(|o| o.status.success()) {
        eprintln!("the fixture mod can't be built (skipping)");
        return;
    }
    let Some(mut runtime) = boot("net", Some(mods)) else {
        return;
    };
    let world = Fake {
        blocks: HashMap::new(),
        sounds: Default::default(),
    };
    // The payload's body as the mod's codec writes it: a length-prefixed string.
    let text = "hi";
    let mut body = vec![text.len() as u8];
    body.extend_from_slice(text.as_bytes());
    let (taken, outcome) = runtime
        .receive_packet_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            "minecraft:overworld",
            "hello121:echo",
            &body,
            "",
        )
        .map(|r| (r.taken, r.outcome))
        .unwrap();
    assert!(taken);
    // The player joined the server as a player does: the mod's JOIN listener welcomed them, then
    // its receiver echoed what they sent.
    assert_eq!(outcome.packets.len(), 2, "{outcome:?}");
    assert_eq!(outcome.packets[0].channel, "hello121:echo");
    assert_eq!(outcome.packets[0].body[1..], *b"joined:Tester");
    assert_eq!(outcome.packets[1].channel, "hello121:echo");
    assert_eq!(
        outcome.packets[1].body,
        [7, b'e', b'c', b'h', b'o', b':', b'h', b'i']
    );
    // Fabric's tick events fire from a server tick: the mod's END_SERVER_TICK listener sends the
    // players a packet on the first one only.
    let first = runtime.server_tick_in_world(&world, 1).unwrap();
    assert_eq!(first.packets.len(), 1, "{first:?}");
    assert_eq!(first.packets[0].body[1..], *b"tick");
    assert!(
        runtime
            .server_tick_in_world(&world, 2)
            .unwrap()
            .packets
            .is_empty()
    );
    // What the server sent the player reaches the mods' client half: its receiver takes it.
    let (taken, from_client) = runtime
        .client_packet(
            &world,
            "11111111-2222-3333-4444-555555555555",
            "hello121:echo",
            &[4, b't', b'i', b'c', b'k'],
        )
        .unwrap();
    assert!(taken);
    // The client half answered the tick by sending the server a payload of its own.
    assert_eq!(from_client.server_packets.len(), 1, "{from_client:?}");
    assert_eq!(from_client.server_packets[0].channel, "hello121:echo");
    assert_eq!(from_client.server_packets[0].body[1..], *b"reply");
    assert!(
        !runtime
            .client_packet(
                &world,
                "11111111-2222-3333-4444-555555555555",
                "hello121:nobody",
                &[0]
            )
            .unwrap()
            .0
    );
    // A screen the client half opens itself (a config screen) is drawn and closes as one.
    let me = "11111111-2222-3333-4444-555555555555";
    assert!(
        runtime
            .client_packet(
                &world,
                me,
                "hello121:echo",
                &[6, b's', b'c', b'r', b'e', b'e', b'n']
            )
            .unwrap()
            .0
    );
    assert_eq!(runtime.opened_screens_in_world(&world).unwrap(), [me]);
    let panel = runtime
        .screen_frame(&world, me, "[]", [0.0; 3], (427, 240), (-1, -1))
        .unwrap()
        .unwrap();
    println!("free screen: {panel}");
    assert!(panel.contains("\"fill\""), "{panel}");
    let esc = runtime
        .screen_input(&world, me, "[]", r#"{"kind":"key","key":256,"scancode":1}"#)
        .unwrap();
    assert!(!esc.open, "Escape closes it");
    assert!(
        runtime
            .screen_frame(&world, me, "[]", [0.0; 3], (427, 240), (-1, -1))
            .unwrap()
            .is_none()
    );
    // A channel nobody registered is not taken.
    let (taken, _) = runtime
        .receive_packet_in_world(
            &world,
            ("11111111-2222-3333-4444-555555555555", "Tester"),
            "minecraft:overworld",
            "nobody:there",
            &[],
            "",
        )
        .map(|r| (r.taken, r.outcome))
        .unwrap();
    assert!(!taken);
    runtime.stop();
}

/// The real mods' content as Horizon content folders (M4): each jar carried with its models,
/// textures, lang and data under its own namespace. Needs `HORIZON_121_MODS` like the test above.
#[test]
fn real_mods_content_is_carried_with_its_assets() {
    let Some(mods) = std::env::var_os("HORIZON_121_MODS").map(PathBuf::from) else {
        eprintln!("HORIZON_121_MODS is not set (skipping)");
        return;
    };
    let jars: Vec<PathBuf> = std::fs::read_dir(&mods)
        .unwrap()
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.extension().is_some_and(|x| x == "jar"))
        .collect();
    let Some(mut runtime) = boot("mods-content", Some(mods)) else {
        return;
    };
    let cache = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("content121");
    let folders = horizon_jvm_remote::content121::build(&mut runtime, &jars, None, None, &cache, &|l| {
        println!("{l}")
    })
    .unwrap();
    println!("content folders: {folders:?}");
    runtime.stop();
    assert!(!folders.is_empty());
    let find = |name: &str| {
        folders
            .iter()
            .find(|f| f.to_string_lossy().contains(name))
            .unwrap_or_else(|| panic!("no content folder for {name}: {folders:?}"))
    };
    let tints = std::fs::read_to_string(cache.join(horizon_jvm_remote::content120::BLOCK_TINTS))
        .expect("the mods' block tints were written");
    let tints: serde_json::Value = serde_json::from_str(&tints).unwrap();
    println!("block tints: {tints}");
    let delight = find("farmersdelight");
    let has = |root: &PathBuf, tail: &str| {
        walk(root)
            .iter()
            .any(|p| p.to_string_lossy().ends_with(tail))
    };
    assert!(
        has(delight, "models/block/stove.json") || has(delight, "blockstates/stove.json"),
        "no stove model in {delight:?}"
    );
    assert!(
        has(delight, "textures/block/stove_top.png")
            || has(delight, "textures/gui/cooking_pot.png"),
        "no textures in {delight:?}"
    );
}

fn walk(root: &std::path::Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(read) = std::fs::read_dir(&dir) else {
            continue;
        };
        for entry in read.flatten() {
            let path = entry.path();
            if path.is_dir() {
                stack.push(path);
            } else {
                out.push(path);
            }
        }
    }
    out
}

/// A zoom mod's field of view (Zoomify's, its key held) is in the HUD's frame, and gone again when the key is let go. Needs
/// `HORIZON_121_ZOOM`, a folder with it and what it needs.
#[test]
fn a_zoom_mods_field_of_view_is_told() {
    let Some(mods) = std::env::var_os("HORIZON_121_ZOOM").map(PathBuf::from) else {
        return;
    };
    let Some(mut runtime) = boot("zoom", Some(mods)) else {
        return;
    };
    let world = Fake { blocks: Default::default(), sounds: Default::default() };
    let player = ("11111111-2222-3333-4444-777777777777", "Zoomer");
    let state = serde_json::json!({
        "dimension": "minecraft:overworld", "health": 20, "food": 20, "pos": [30.5, 64.0, 28.0], "yaw": 0.0, "pitch": 0.0,
        "creative": false, "spectator": false, "sneaking": false, "input": 0,
        "carried": {"items": "[null]", "armor": "[]", "offhand": "[null]", "selected": 0},
    })
    .to_string();
    let mut factor = |runtime: &mut horizon_jvm_remote::boot121::Runtime121| {
        let mut last = 1.0;
        for _ in 0..40 {
            let frame = runtime.hud_frame_in_world(&world, player.0, player.1, &state, 427, 240).unwrap().0;
            let ops: serde_json::Value = serde_json::from_str(&frame).unwrap();
            last = ops.as_array().unwrap().iter().find(|o| o["op"] == "fov").map_or(1.0, |o| o["factor"].as_f64().unwrap());
        }
        last
    };
    let before = factor(&mut runtime);
    runtime.key_press_in_world(&world, player.0, player.1, 67, true).unwrap();
    let held = factor(&mut runtime);
    runtime.key_press_in_world(&world, player.0, player.1, 67, false).unwrap();
    let after = factor(&mut runtime);
    println!("field of view x{before}, held x{held}, after x{after}");
    runtime.stop();
    assert!((before - 1.0).abs() < 0.01 && held < 0.5 && (after - 1.0).abs() < 0.01);
}
