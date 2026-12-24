//! NeoForge 1.21.1 booted from Rust (docs/java-bridge-121.md, M7): its client in a child JVM,
//! hidden once loaded, with the platform and any mods in `HORIZON_NEO_MODS` (a folder of jars,
//! as `mods-java-neoforge-1.21.1/`), answering through the socket. Needs fetch121neo.py's install,
//! build121neo.sh's platform jar and a display (Xvfb will do); passes without them.
//!   python3 -I tools/java_bridge/fetch121neo.py && tools/java_bridge/build121neo.sh
//!   cargo test -p horizon-jvm-remote --test neoforge121 -- --nocapture

use horizon_jvm_remote::boot121::Runtime121;
use horizon_jvm_remote::mirror120::World120;
use horizon_jvm_remote::neoforge121::{self, NeoForge121};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;

/// The install, the platform and a display, or `None` (and a note) without one of them.
fn ready() -> Option<(PathBuf, PathBuf)> {
    let cache = std::env::var_os("HORIZON_121_CACHE")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".cache/horizon-121")))?
        .join("1.21.1");
    let platform = cache.join("horizon/platform121-neoforge.jar");
    if !cache.join("neoforge/launch.json").exists() || !platform.exists() {
        eprintln!("no NeoForge install or platform: fetch121neo.py, build121neo.sh (skipping)");
        return None;
    }
    if std::env::var_os("DISPLAY").is_none() && std::env::var_os("WAYLAND_DISPLAY").is_none() {
        eprintln!("no display (skipping)");
        return None;
    }
    Some((cache, platform))
}

fn start(name: &str) -> Option<(Runtime121, String)> {
    let (cache, platform) = ready()?;
    let mods = std::env::var_os("HORIZON_NEO_MODS")
        .map(|d| neoforge121::mod_jars(&PathBuf::from(d)))
        .unwrap_or_default();
    let game = std::env::temp_dir().join(format!("horizon-neo121-{name}-{}", std::process::id()));
    let config = NeoForge121 {
        java: neoforge121::find_java(),
        install: cache,
        game_dir: game,
        platform,
        mods,
        max_heap: "3G".into(),
        jvm_args: vec![],
        timeout: std::time::Duration::from_secs(600),
        log: Arc::new(|l: &str| println!("{l}")),
    };
    let started = std::time::Instant::now();
    let booted = neoforge121::start(&config).expect("NeoForge boots");
    println!("booted in {:?}", started.elapsed());
    Some(booted)
}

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

    fn block_entity(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        ENTITIES.lock().unwrap().as_ref()?.get(&(x, y, z)).cloned()
    }
}

/// Horizon's block entities, as the mods' code set them (tests that keep them put them here).
static ENTITIES: std::sync::Mutex<Option<HashMap<(i32, i32, i32), String>>> =
    std::sync::Mutex::new(None);

fn keep_entities(outcome: &horizon_jvm_remote::mirror121::Outcome) {
    let mut all = ENTITIES.lock().unwrap();
    let all = all.get_or_insert_with(HashMap::new);
    for e in &outcome.block_entities {
        if e.snbt.is_empty() {
            all.remove(&(e.pos[0], e.pos[1], e.pos[2]));
        } else {
            all.insert((e.pos[0], e.pos[1], e.pos[2]), e.snbt.clone());
        }
    }
}

/// The same mirror calls as the Fabric child's (world121.rs), answered by NeoForge's game.
#[test]
fn neoforge_runs_the_mirror_in_horizons_world() {
    let Some((mut runtime, report)) = start("mirror") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    let mut blocks = HashMap::new();
    blocks.insert(
        (1, 64, 1),
        "minecraft:lever[face=floor,facing=north,powered=false]".to_string(),
    );
    blocks.insert((5, 64, 5), "minecraft:farmland[moisture=7]".to_string());
    blocks.insert((5, 65, 5), "minecraft:wheat[age=0]".to_string());
    let delight = json["mods"]["farmersdelight"].is_object();
    let pot = "farmersdelight:cooking_pot[facing=north,support=none,waterlogged=false]";
    let stove = "farmersdelight:stove[facing=north,lit=false]";
    if delight {
        blocks.insert((12, 64, 0), pot.to_string());
        blocks.insert((14, 64, 0), stove.to_string());
    }
    let world = Fake {
        blocks,
        sounds: Default::default(),
    };
    let overworld = "minecraft:overworld";
    let (changed, outcome) = runtime
        .place_in_world(&world, overworld, [0, 64, 0], "minecraft:stone")
        .unwrap();
    assert!(changed);
    assert_eq!(outcome.set[0].state, "minecraft:stone");
    let player = ("11111111-2222-3333-4444-555555555555", "Tester");
    let used = runtime
        .use_block_in_world(
            &world,
            player,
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
    assert!(
        used.outcome.set[0].state.contains("powered=true"),
        "{used:?}"
    );
    assert_eq!(*world.sounds.borrow(), ["minecraft:block.lever.click"]);
    let (result, said, ran) = runtime
        .command_in_world(
            &world,
            player,
            overworld,
            [0.0, 64.0, 0.0],
            4,
            "setblock 3 70 3 minecraft:stone",
        )
        .unwrap();
    assert_eq!(result, 1, "{said:?}");
    assert_eq!(ran.set[0].pos, [3, 70, 3]);
    let mut grown = false;
    for _ in 0..200 {
        let (_, out) = runtime
            .tick_blocks_in_world(&world, overworld, &[[5, 65, 5]], true)
            .unwrap();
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
    runtime.server_tick_in_world(&world, 100).unwrap();
    // A mod's block, placed by its own code, when Create is among the mods.
    if json["mods"]["create"].is_object() {
        let (changed, outcome) = runtime
            .place_in_world(&world, overworld, [8, 64, 8], "create:andesite_casing")
            .unwrap();
        assert!(changed, "{outcome:?}");
        assert_eq!(outcome.set[0].state, "create:andesite_casing");
        let (changed, outcome) = runtime
            .place_in_world(&world, overworld, [9, 64, 8], "create:depot")
            .unwrap();
        assert!(changed, "{outcome:?}");
    }
    // Farmer's Delight: its pot comes with its block entity, opens its own menu, draws its own
    // screen; its stove ticks.
    if delight {
        let (changed, outcome) = runtime
            .place_in_world(&world, overworld, [12, 66, 0], pot)
            .unwrap();
        assert!(changed);
        assert!(
            outcome
                .block_entities
                .iter()
                .any(|e| e.snbt.contains("farmersdelight:cooking_pot")),
            "{outcome:?}"
        );
        let used = runtime
            .use_block_in_world(
                &world,
                player,
                overworld,
                [12, 64, 0],
                1,
                [12.5, 65.0, 0.5],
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
        let none = horizon_jvm_remote::mirror120::inventory_json(&[]);
        let frame = runtime
            .screen_frame(
                &world,
                player.0,
                &none,
                [12.5, 65.0, 2.5],
                (427, 240),
                (10, 10),
            )
            .unwrap()
            .expect("the pot has a screen");
        assert!(frame.contains("farmersdelight"), "{frame}");
        let (ticked, _) = runtime
            .tick_block_entities_in_world(&world, overworld, &[[14, 64, 0]])
            .unwrap();
        assert_eq!(ticked, 1);
    }
    // The content facts, as the carry-over reads them.
    let facts =
        std::env::temp_dir().join(format!("horizon-neo121-facts-{}.json", std::process::id()));
    let namespaces = runtime.facts(&facts).unwrap();
    println!("facts: {namespaces}");
    assert!(
        std::fs::metadata(&facts)
            .map(|m| m.len() > 1000)
            .unwrap_or(false)
    );
    if json["mods"]["create"].is_object() {
        assert!(namespaces.split(',').any(|n| n == "create"), "{namespaces}");
    }
    let _ = std::fs::remove_file(&facts);
    if delight {
        // Farmer's Delight's global loot modifiers on Horizon's rolls: its foods in a dungeon
        // chest, straw from grass cut with a knife (one in five).
        let modifiers = runtime.loot_modifiers().unwrap();
        println!("loot modifiers: {modifiers}");
        assert!(modifiers > 10, "Farmer's Delight's loot modifiers aren't loaded: {modifiers}");
        // Its chest loot rolls by chance: a few chests until one has some.
        let mut chest = Vec::new();
        for _ in 0..20 {
            (chest, _) = runtime
                .modify_loot_in_world(
                    &world,
                    overworld,
                    "minecraft:chests/simple_dungeon",
                    [0.5, 64.5, 0.5],
                    None,
                    None,
                    None,
                    None,
                    None,
                    vec!["{count:2,id:\"minecraft:bone\"}".into()],
                )
                .unwrap();
            if chest.iter().any(|s| s.contains("farmersdelight:")) {
                break;
            }
        }
        println!("a dungeon chest: {chest:?}");
        assert!(chest.iter().any(|s| s.contains("farmersdelight:")), "{chest:?}");
        assert!(chest.iter().any(|s| s.contains("minecraft:bone")), "{chest:?}");
        let mut straw = 0;
        for _ in 0..60 {
            let (grass, _) = runtime
                .modify_loot_in_world(
                    &world,
                    overworld,
                    "minecraft:blocks/short_grass",
                    [3.5, 64.5, 3.5],
                    Some(("minecraft:short_grass", [3, 64, 3])),
                    None,
                    None,
                    Some("farmersdelight:flint_knife"),
                    None,
                    Vec::new(),
                )
                .unwrap();
            straw += grass.iter().filter(|s| s.contains("farmersdelight:straw")).count();
        }
        println!("straw from 60 grass cut with a knife: {straw}");
        assert!(straw > 0, "a knife on grass never gave straw");
    }
    // Horizon's own gameplay told as NeoForge's events: a zombie's death and drops, a crafted
    // and a picked up stack, a tamed wolf.
    let killer = ("11111111-2222-3333-4444-777777777777", "Hunter");
    let (drops, _) = runtime
        .mob_died_in_world(
            &world,
            overworld,
            "minecraft:zombie",
            [2.5, 64.0, 2.5],
            "minecraft:player_attack",
            Some(killer),
            Some("minecraft:iron_sword"),
            vec!["{count:2,id:\"minecraft:rotten_flesh\"}".into()],
        )
        .unwrap();
    println!("a zombie's drops after the mods: {drops:?}");
    assert!(drops.iter().any(|d| d.contains("rotten_flesh")), "{drops:?}");
    runtime
        .player_took_in_world(
            &world,
            overworld,
            "crafted",
            killer,
            "{count:4,id:\"minecraft:oak_planks\"}",
            [0.0; 3],
            vec!["minecraft:oak_log".into(), String::new(), String::new(), String::new()],
        )
        .unwrap();
    runtime
        .player_took_in_world(&world, overworld, "picked", killer, "minecraft:apple", [2.0, 64.0, 2.0], Vec::new())
        .unwrap();
    let (cancelled, _) = runtime
        .animal_tamed_in_world(&world, overworld, "minecraft:wolf", [4.5, 64.0, 4.5], killer)
        .unwrap();
    assert!(!cancelled);
    // Every event Horizon tells, as NeoForge's: each is made and posted without failing.
    let all = [
        "incomingDamage", "damagePre", "damagePost", "attackEntity", "entityInteract", "rightClickBlock",
        "leftClickBlock", "rightClickItem", "blockPlaced", "cropGrowPre", "cropGrowPost", "bonemeal",
        "explosionStart", "explosionDetonate", "xpChange", "xpDrop", "chat", "loggedOut", "respawn",
        "changedDimension", "playerTick", "entityJoin", "finalizeSpawn", "breakSpeed", "harvestCheck",
        "itemToss", "heal", "fall", "jump", "trample", "entityTicks", "chunks",
    ];
    let listened = runtime.listened_events(&all).unwrap();
    println!("events the mods listen to: {listened:?}");
    assert!(!listened.is_empty(), "NeoForge and Create listen to none?");
    let sample = serde_json::json!({
        "player": killer.0, "name": killer.1,
        "entity": "minecraft:zombie", "at": [2.5, 64.0, 2.5],
        "target": "minecraft:cow", "targetAt": [3.5, 64.0, 3.5],
        "pos": [1, 64, 1], "state": "minecraft:wheat[age=3]", "fromState": "minecraft:wheat[age=2]", "from": "minecraft:overworld",
        "against": "minecraft:farmland", "face": 1, "hand": "main", "stack": "minecraft:bone_meal",
        "damage": "minecraft:generic", "amount": 4.0, "original": 5.0, "text": "hello",
        "to": "minecraft:the_nether", "radius": 3.0, "blocks": [[1, 64, 1], [2, 64, 1]],
        "distance": 5.0, "reason": "NATURAL", "success": true, "id": 77, "health": 12.0,
        "mobs": [{"id": 77, "entity": "minecraft:zombie", "at": [2.5, 64.0, 2.5], "health": 12.0}],
        "chunks": [[0, 0, "new"], [1, 0, "load"], [2, 0, "unload"]],
    });
    for name in all {
        let mut json = sample.clone();
        if matches!(name, "xpChange" | "xpDrop") {
            json["amount"] = 7.into();
        }
        let (out, _) = runtime.event_in_world(&world, overworld, name, &json.to_string()).unwrap();
        println!("{name}: {out}");
        assert!(!out.contains("\"error\""), "{name}: {out}");
    }
    // Their blocks' redstone, for Horizon's own: Create's sources, and what a position gives.
    let sources = runtime.signal_sources().unwrap();
    println!("redstone sources of the mods: {} states, e.g. {:?}", sources.len(), sources.first());
    assert!(sources.iter().any(|s| s.starts_with("create:")), "Create has no redstone sources?");
    let mut powered = HashMap::new();
    powered.insert((10, 64, 10), "create:redstone_contact[facing=north,powered=true]".to_owned());
    let lit = Fake { blocks: powered, sounds: Default::default() };
    let signals = runtime.block_signals_in_world(&lit, overworld, &[10, 64, 10, 1, 64, 0]).unwrap();
    println!("a powered redstone contact gives {:?}", signals[0]);
    assert_eq!(signals.len(), 2);
    assert!(signals[0].iter().any(|s| *s > 0), "a powered contact gives nothing: {signals:?}");
    assert_eq!(signals[1], [0; 12]);
    // An advancement their side awards reaches Horizon (a mod's own trigger goes the same way).
    let (_, said, out) = runtime
        .command_in_world(&lit, killer, overworld, [0.0, 64.0, 0.0], 4, "advancement grant @s only farmersdelight:main/root")
        .unwrap();
    println!("advancement grant: {said:?} -> {:?}", out.advancements);
    assert!(
        out.advancements.iter().any(|(p, id, _)| p == killer.0 && id == "farmersdelight:main/root"),
        "{:?}",
        out.advancements
    );
    // The scoreboard their side changes reaches Horizon's as its commands.
    let mut lines = Vec::new();
    for command in ["scoreboard objectives add mined dummy", "scoreboard players set Hunter mined 3"] {
        let (_, _, out) = runtime.command_in_world(&lit, killer, overworld, [0.0, 64.0, 0.0], 4, command).unwrap();
        lines.extend(out.scoreboard);
    }
    println!("scoreboard: {lines:?}");
    assert_eq!(lines, ["scoreboard objectives add mined dummy", "scoreboard players set Hunter mined 3"]);
    // Horizon's own entities as their code finds them in a box, and what it did to them.
    struct Near(Fake);
    impl World120 for Near {
        fn block_state(&self, d: &str, x: i32, y: i32, z: i32) -> Option<String> {
            self.0.block_state(d, x, y, z)
        }
        fn entities_in(&self, _: &str, [x0, y0, z0, x1, y1, z1]: [f64; 6]) -> Vec<horizon_jvm_remote::mirror120::NearEntity> {
            let all = vec![
                horizon_jvm_remote::mirror120::NearEntity {
                    id: 501,
                    kind: "minecraft:item".into(),
                    pos: [1.5, 64.0, 1.5],
                    health: 5.0,
                    stack: "{count:3,id:\"minecraft:apple\"}".into(),
                },
                horizon_jvm_remote::mirror120::NearEntity {
                    id: 502,
                    kind: "minecraft:zombie".into(),
                    pos: [2.5, 64.0, 2.5],
                    health: 20.0,
                    stack: String::new(),
                },
            ];
            all.into_iter()
                .filter(|e| e.pos[0] >= x0 && e.pos[0] <= x1 && e.pos[1] >= y0 && e.pos[1] <= y1 && e.pos[2] >= z0 && e.pos[2] <= z1)
                .collect()
        }
    }
    let near = Near(Fake { blocks: HashMap::new(), sounds: Default::default() });
    let mut changes = Vec::new();
    for command in [
        "damage @e[type=minecraft:zombie,distance=..10,limit=1] 5 minecraft:magic",
        "tp @e[type=minecraft:item,distance=..10,limit=1] 1.5 66 1.5",
        "kill @e[type=minecraft:item,distance=..10]",
    ] {
        let (_, said, out) = runtime.command_in_world(&near, killer, overworld, [1.0, 64.0, 1.0], 4, command).unwrap();
        println!("{command}: {said:?} -> {:?}", out.entities);
        changes.extend(out.entities);
    }
    use horizon_jvm_remote::mirror121::EntityChange;
    assert!(changes.iter().any(|c| matches!(c, EntityChange::Hurt(502, a, _) if (*a - 5.0).abs() < 0.01)), "{changes:?}");
    assert!(changes.iter().any(|c| matches!(c, EntityChange::Moved(501, p, _) if (p[1] - 66.0).abs() < 0.01)), "{changes:?}");
    assert!(changes.iter().any(|c| matches!(c, EntityChange::Removed(501))), "{changes:?}");
    // Horizon replaced one of their blocks (a piston, a fluid): its going runs.
    let (had, _) = runtime
        .removed_in_world(&lit, overworld, [10, 64, 10], "create:redstone_contact[facing=north,powered=true]", "minecraft:water[level=0]", "")
        .unwrap();
    assert!(!had, "the mirror kept no block entity for a contact");
    // A neighbour of theirs changed: the contact hears it.
    let (heard, _) = runtime.neighbours_in_world(&lit, overworld, &[11, 64, 10]).unwrap();
    assert_eq!(heard, 1, "the contact beside the change didn't hear it");
    let (out, _) = runtime.event_in_world(&world, overworld, "explosionDetonate", &sample.to_string()).unwrap();
    assert!(out.contains("[1,64,1]"), "the blocks the explosion keeps: {out}");
    runtime.stop();
}

#[test]
fn neoforge_1_21_1_boots_in_its_own_jvm_and_reports() {
    let Some((mut runtime, report)) = start("boot") else {
        return;
    };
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
}

/// NeoForge's mods carried over as content mods, as the game makes them (`content121::build`):
/// their assets under their own namespaces. Needs `HORIZON_NEO_MODS` with Farmer's Delight.
#[test]
fn neoforge_mods_content_is_carried_with_its_assets() {
    let Some(mods) = std::env::var_os("HORIZON_NEO_MODS").map(PathBuf::from) else {
        eprintln!("HORIZON_NEO_MODS is not set (skipping)");
        return;
    };
    let jars = neoforge121::mod_jars(&mods);
    let Some((mut runtime, report)) = start("content") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    let cache = std::env::temp_dir().join(format!("horizon-neo121-content-{}", std::process::id()));
    let folders = horizon_jvm_remote::content121::build(&mut runtime, &jars, None, None, &cache, &|l| {
        println!("{l}")
    })
    .unwrap();
    runtime.stop();
    println!("content folders: {folders:?}");
    assert!(!folders.is_empty());
    if json["mods"]["farmersdelight"].is_object() {
        let all: Vec<String> = folders
            .iter()
            .flat_map(|f| walk(f))
            .map(|p| p.to_string_lossy().into_owned())
            .collect();
        assert!(
            all.iter().any(
                |p| p.contains("farmersdelight") && p.ends_with("textures/gui/cooking_pot.png")
            ),
            "no Farmer's Delight textures"
        );
        assert!(
            all.iter()
                .any(|p| p.contains("farmersdelight") && p.ends_with("blockstates/stove.json")),
            "no stove block state"
        );
    }
    // A backpack's item, drawn by its code on NeoForge's own atlas: each quad keeps its sprite.
    if json["mods"]["travelersbackpack"].is_object() {
        let model = cache.join(
            "work/mods/travelersbackpack/carry/assets/travelersbackpack/models/item/cactus.json",
        );
        let text = std::fs::read_to_string(&model).unwrap_or_default();
        assert!(
            text.contains("horizon_code/travelersbackpack/block/backpack/cactus"),
            "the cactus backpack's item model isn't drawn with its own texture: {}",
            &text[..text.len().min(300)]
        );
        // Shown as its code shows it: turned in the inventory (its own display transforms).
        assert!(
            text.contains("\"display\"") && text.contains("\"gui\""),
            "the cactus backpack's item has no display transforms: {}",
            &text[..text.len().min(300)]
        );
    }
    if std::env::var_os("HORIZON_KEEP").is_none() {
        let _ = std::fs::remove_dir_all(&cache);
    }
}

fn walk(root: &std::path::Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        for entry in std::fs::read_dir(&dir).into_iter().flatten().flatten() {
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

/// Traveler's Backpack (when among the mods): a backpack in hand opens its own screen, and with
/// Shift held it is placed as a block.
#[test]
fn neoforge_backpack_opens_and_places() {
    let Some((mut runtime, report)) = start("backpack") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["travelersbackpack"].is_object() {
        eprintln!("no Traveler's Backpack among the mods (skipping)");
        runtime.stop();
        return;
    }
    let mut blocks = HashMap::new();
    blocks.insert(
        (20, 63, 20),
        "minecraft:grass_block[snowy=false]".to_string(),
    );
    let world = Fake {
        blocks,
        sounds: Default::default(),
    };
    let overworld = "minecraft:overworld";
    let player = ("11111111-2222-3333-4444-666666666666", "Packer");
    let stance = |sneaking| {
        Some(horizon_jvm_remote::mirror120::Stance {
            feet: [20.5, 64.0, 22.5],
            yaw: 180.0,
            pitch: 45.0,
            sneaking,
        })
    };
    let opened = runtime
        .use_block_in_world(
            &world,
            player,
            overworld,
            [20, 63, 20],
            1,
            [20.5, 64.0, 20.5],
            "travelersbackpack:standard",
            1,
            true,
            stance(false),
        )
        .unwrap();
    println!("opened: {opened:?}");
    let none = horizon_jvm_remote::mirror120::inventory_json(&[]);
    let frame = runtime
        .screen_frame(
            &world,
            player.0,
            &none,
            [20.5, 64.0, 22.5],
            (427, 240),
            (10, 10),
        )
        .unwrap();
    let frame = frame.expect("the backpack has a screen");
    assert!(frame.len() > 100, "{frame}");
    if std::env::var_os("HORIZON_FRAME").is_some() {
        std::fs::write("/tmp/backpack-frame.json", &frame).unwrap();
    }
    let mut held: Vec<Option<(&str, i32, i32)>> = vec![None; 36];
    held[0] = Some(("travelersbackpack:standard", 1, 0));
    let hand = horizon_jvm_remote::mirror120::inventory_json(&held);
    // Opened from the hand and closed (Escape): the backpack stays in the hand, as a stack
    // Horizon reads back.
    let _ = runtime.screen_frame(&world, player.0, &hand, [20.5, 64.0, 22.5], (427, 240), (10, 10));
    let escape = serde_json::json!({"kind": "key", "key": 256, "scancode": 9, "mods": 0}).to_string();
    let closed = runtime.screen_input(&world, player.0, &hand, &escape).unwrap();
    println!("closed from the hand: open {}, slots {:?}", closed.open, closed.slots);
    for (slot, stack) in &closed.slots {
        if *slot == 0 {
            let stack = stack.as_deref().expect("the hand emptied when the backpack closed");
            assert!(stack.contains("travelersbackpack:standard"), "{stack}");
        }
    }
    // Used at nothing (a right-click in the air): it opens all the same, and stays in the hand.
    let in_air = runtime
        .use_item_in_world(&world, player, overworld, false, "travelersbackpack:standard", 1, false, stance(false))
        .unwrap();
    println!("used in the air: result {}, holding {} x{}, menu {:?}", in_air.result, in_air.item, in_air.count, in_air.menu);
    assert!(in_air.menu.is_some(), "{in_air:?}");
    assert!(in_air.item.contains("travelersbackpack:standard") && in_air.count == 1, "{in_air:?}");
    let _ = runtime.screen_input(&world, player.0, &hand, &escape).unwrap();
    let reopened = runtime
        .use_block_in_world(&world, player, overworld, [20, 63, 20], 1, [20.5, 64.0, 20.5], "travelersbackpack:standard", 1, true, stance(false))
        .unwrap();
    assert!(reopened.menu.is_some() || reopened.result != 0, "{reopened:?}");
    let _ = runtime.screen_frame(&world, player.0, &hand, [20.5, 64.0, 22.5], (427, 240), (10, 10));
    // Its Equip button (10x10 at 283, 109 on a 427x240 screen) puts it on the player's back:
    // the hand empties.
    let _ = runtime.screen_frame(
        &world,
        player.0,
        &hand,
        [20.5, 64.0, 22.5],
        (427, 240),
        (288, 114),
    );
    let click = |kind: &str| {
        serde_json::json!({"kind": kind, "x": 288.0, "y": 114.0, "button": 0, "mods": 0})
            .to_string()
    };
    let pressed = runtime
        .screen_input(&world, player.0, &hand, &click("press"))
        .unwrap();
    let released = runtime
        .screen_input(&world, player.0, &hand, &click("release"))
        .unwrap();
    println!("equip: {pressed:?} / {released:?}");
    assert!(
        pressed
            .slots
            .iter()
            .chain(&released.slots)
            .any(|(slot, item)| *slot == 0 && item.is_none()),
        "the Equip button didn't take the backpack from the hand: {pressed:?} {released:?}"
    );
    // The worn backpack is kept with the world: the player's attachments, saved and read back.
    let saved = runtime.save_players().unwrap();
    println!("players: {}", &saved[..saved.len().min(300)]);
    assert!(
        saved.contains(player.0) && saved.contains("travelersbackpack"),
        "the worn backpack isn't in what is saved of the player: {saved}"
    );
    runtime.load_players(&saved).unwrap();
    let placed = runtime
        .use_block_in_world(
            &world,
            player,
            overworld,
            [20, 63, 20],
            1,
            [20.5, 64.0, 20.5],
            "travelersbackpack:standard",
            1,
            true,
            stance(true),
        )
        .unwrap();
    println!("placed: {placed:?}");
    assert!(
        placed
            .outcome
            .set
            .iter()
            .any(|s| s.state.starts_with("travelersbackpack:standard")),
        "{placed:?}"
    );
    let state = placed
        .outcome
        .set
        .iter()
        .find(|s| s.state.starts_with("travelersbackpack:"))
        .unwrap();
    let mut blocks = HashMap::new();
    blocks.insert(
        (state.pos[0], state.pos[1], state.pos[2]),
        state.state.clone(),
    );
    let with_pack = Fake {
        blocks,
        sounds: Default::default(),
    };
    keep_entities(&placed.outcome);
    println!("its block entity: {:?}", ENTITIES.lock().unwrap());
    let quads = runtime
        .render_block_in_world(&with_pack, overworld, state.pos)
        .unwrap();
    println!("the placed backpack: {} quad(s)", quads.len());
    assert!(
        quads
            .iter()
            .any(|q| q.sprite.contains("block/backpack/standard")),
        "the placed backpack isn't drawn with its own texture: {:?}",
        quads
            .iter()
            .map(|q| &q.sprite)
            .collect::<std::collections::BTreeSet<_>>()
    );
    assert!(!quads.is_empty(), "the placed backpack draws nothing");
    // Opened where it stands, a stack put in from the inventory stays in it.
    let mut stones: Vec<Option<(&str, i32, i32)>> = vec![None; 36];
    stones[9] = Some(("minecraft:cobblestone", 5, 0));
    let stones = horizon_jvm_remote::mirror120::inventory_json(&stones);
    let open = runtime
        .use_block_in_world(
            &with_pack,
            player,
            overworld,
            state.pos,
            1,
            [state.pos[0] as f64 + 0.5, state.pos[1] as f64 + 0.5, state.pos[2] as f64 + 0.5],
            "",
            0,
            true,
            stance(false),
        )
        .unwrap();
    keep_entities(&open.outcome);
    println!("opened in place: {open:?}");
    let frame = runtime
        .screen_frame(&with_pack, player.0, &stones, [20.5, 64.0, 22.5], (427, 240), (10, 10))
        .unwrap()
        .expect("the placed backpack opens its screen");
    std::fs::write("/tmp/backpack-placed-frame.json", &frame).unwrap();
    let input = |kind: &str, mods: i32| {
        serde_json::json!({"kind": kind, "x": 141.0, "y": 130.0, "button": 0, "mods": mods})
            .to_string()
    };
    let moved = runtime
        .screen_input(&with_pack, player.0, &stones, &input("press", 1))
        .unwrap();
    keep_entities(&moved.outcome);
    let up = runtime
        .screen_input(&with_pack, player.0, &stones, &input("release", 1))
        .unwrap();
    keep_entities(&up.outcome);
    println!("shift-clicked in: {moved:?} / {up:?}");
    let empty = horizon_jvm_remote::mirror120::inventory_json(&[]);
    let closed = runtime
        .screen_input(&with_pack, player.0, &empty, &input("close", 0))
        .unwrap();
    keep_entities(&closed.outcome);
    let kept = ENTITIES.lock().unwrap().as_ref().unwrap()[&(state.pos[0], state.pos[1], state.pos[2])].clone();
    println!("the backpack's block entity now: {kept}");
    assert!(kept.contains("cobblestone"), "the stack put in isn't kept in the backpack: {kept}");
    // A hopper under it takes from it (NeoForge's item handler capability), one above feeds it.
    let pulled = runtime
        .hopper_extract_in_world(&with_pack, overworld, state.pos, 0, true, "[]")
        .unwrap();
    keep_entities(&pulled.1);
    println!("a hopper pulled: {:?}", pulled.0);
    assert!(
        matches!(&pulled.0, horizon_jvm_remote::mirror120::Hopper::Moved(item) if item.contains("cobblestone")),
        "a hopper can't take out of the backpack: {pulled:?}"
    );
    let pushed = runtime
        .hopper_insert_in_world(&with_pack, overworld, state.pos, 1, r#"[null,["minecraft:cobblestone",3,0]]"#)
        .unwrap();
    keep_entities(&pushed.1);
    assert_eq!(pushed.0, horizon_jvm_remote::mirror120::Hopper::Moved(1), "{pushed:?}");
    // Ticked and opened again, the stack is still in it.
    let ticked = runtime
        .tick_block_entities_in_world(&with_pack, overworld, &[state.pos])
        .unwrap();
    keep_entities(&ticked.1);
    let again = runtime
        .use_block_in_world(
            &with_pack,
            player,
            overworld,
            state.pos,
            1,
            [state.pos[0] as f64 + 0.5, state.pos[1] as f64 + 0.5, state.pos[2] as f64 + 0.5],
            "",
            0,
            true,
            stance(false),
        )
        .unwrap();
    keep_entities(&again.outcome);
    let frame = runtime
        .screen_frame(&with_pack, player.0, &empty, [20.5, 64.0, 22.5], (427, 240), (10, 10))
        .unwrap()
        .expect("it opens again");
    assert!(frame.contains("cobblestone"), "opened again, the backpack is empty");
    let _ = runtime.screen_input(&with_pack, player.0, &empty, &input("close", 0));
    // Another runtime's block, which this runtime reads as air, isn't its to write over: a
    // backpack placed against the ground under it doesn't take its place.
    let mut blocks = HashMap::new();
    blocks.insert(
        (40, 63, 40),
        "minecraft:grass_block[snowy=false]".to_string(),
    );
    blocks.insert((40, 64, 40), "othermod:thing[facing=north]".to_string());
    let foreign = Fake {
        blocks,
        sounds: Default::default(),
    };
    let over = runtime
        .use_block_in_world(
            &foreign,
            player,
            overworld,
            [40, 63, 40],
            1,
            [40.5, 64.0, 40.5],
            "travelersbackpack:standard",
            1,
            true,
            stance(true),
        )
        .unwrap();
    assert!(
        !over.outcome.set.iter().any(|s| s.pos == [40, 64, 40]),
        "another runtime's block was written over: {over:?}"
    );
    // Broken by a survival player with an empty hand: it goes, and drops itself.
    let broke = runtime
        .break_block_in_world(
            &with_pack,
            player,
            overworld,
            state.pos,
            ("minecraft:air", 0, 0, ""),
            false,
            stance(false),
        )
        .unwrap();
    println!("broke: {broke:?}");
    assert!(
        broke.0,
        "a survival player can't break the placed backpack: {broke:?}"
    );
    // The dropped backpack carries the stack in it; placed again as Horizon holds it (the whole
    // stack's SNBT), the placed one still has it.
    let dropped = &broke.2.spawned.first().expect("the broken backpack drops itself").snbt;
    assert!(dropped.contains("cobblestone"), "the drop lost the backpack's contents: {dropped}");
    ENTITIES.lock().unwrap().take();
    // With an item this game doesn't have in it too (another runtime's mod's): the stack still
    // reads, and the item comes back as it was.
    let dropped = &dropped.replacen("{item:{},slot:1}", "{item:{count:1,id:\"othermod:thing\"},slot:1}", 1);
    assert!(dropped.contains("othermod:thing"), "{dropped}");
    let again = runtime
        .use_block_in_world(
            &world,
            player,
            overworld,
            [20, 63, 20],
            1,
            [20.5, 64.0, 20.5],
            dropped,
            1,
            false,
            stance(true),
        )
        .unwrap();
    let placed_again: Vec<_> = again.outcome.block_entities.iter().map(|e| e.snbt.clone()).collect();
    println!("placed again: {placed_again:?}");
    assert!(
        placed_again.iter().any(|e| e.contains("cobblestone")),
        "placed again, the backpack is empty: {again:?}"
    );
    // Placed full, it is drawn with its own texture and, broken, drops its contents again.
    keep_entities(&again.outcome);
    let full = again
        .outcome
        .set
        .iter()
        .find(|s| s.state.starts_with("travelersbackpack:"))
        .expect("placed again");
    let mut blocks = HashMap::new();
    blocks.insert((full.pos[0], full.pos[1], full.pos[2]), full.state.clone());
    let with_full = Fake { blocks, sounds: Default::default() };
    let quads = runtime.render_block_in_world(&with_full, overworld, full.pos).unwrap();
    println!("the full backpack: {} quad(s), sprites {:?}", quads.len(), quads.iter().map(|q| &q.sprite).collect::<std::collections::BTreeSet<_>>());
    assert!(quads.iter().any(|q| q.sprite.contains("block/backpack/standard")), "the full backpack isn't drawn with its texture");
    let broke = runtime
        .break_block_in_world(&with_full, player, overworld, full.pos, ("minecraft:air", 0, 0, ""), false, stance(false))
        .unwrap();
    println!("broke full: {broke:?}");
    assert!(broke.2.spawned.iter().any(|s| s.snbt.contains("cobblestone") && s.snbt.contains("othermod:thing") && !s.snbt.contains("horizon_foreign")), "the full backpack's drop lost its contents: {broke:?}");
    let by_code = runtime.drawn_by_code().unwrap();
    assert!(
        by_code
            .iter()
            .any(|s| s.starts_with("travelersbackpack:standard")),
        "the backpack's model is its code's, so Horizon asks for its quads"
    );
    runtime.stop();
}

/// Create's kinetic parts turn: their renderers go by catnip's tick counter, which the parked
/// client never advances, so the platform sets it from the level's time (Flywheel is off).
#[test]
fn neoforge_create_shafts_turn() {
    let Some((mut runtime, report)) = start("turn") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["create"].is_object() {
        return;
    }
    let mut blocks = HashMap::new();
    blocks.insert((0, 64, 0), "create:creative_motor[facing=east]".to_string());
    blocks.insert((1, 64, 0), "create:shaft[axis=x,waterlogged=false]".to_string());
    let world = Fake {
        blocks,
        sounds: Default::default(),
    };
    let overworld = "minecraft:overworld";
    let ticked = [[0, 64, 0], [1, 64, 0]];
    let positions = [0, 64, 0, 1, 64, 0];
    let mut drawn = Vec::new();
    for time in [100, 107] {
        for t in time - 3..=time {
            keep_entities(&runtime.server_tick_in_world(&world, t).unwrap());
            keep_entities(
                &runtime
                    .tick_block_entities_in_world(&world, overworld, &ticked)
                    .unwrap()
                    .1,
            );
        }
        // One call draws for only so long: the first ones, cold, may not reach both.
        let mut last = String::new();
        for _ in 0..4 {
            last = runtime
                .render_block_entities(&world, overworld, &positions)
                .unwrap();
        }
        drawn.push(last);
    }
    println!("drawn {} and {} bytes", drawn[0].len(), drawn[1].len());
    assert!(drawn[0].contains("1,64,0"), "the shaft isn't drawn: {}", drawn[0]);
    // Turning parts are sent once, with their axis and speed for the game to turn them by.
    assert!(drawn[1].contains("\"r\":["), "nothing turns: {}", drawn[1]);
}
