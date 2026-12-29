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
use std::path::{Path, PathBuf};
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

/// The game folders earlier runs of this test left (200 MB each, in memory where /tmp is): those
/// whose process is gone.
fn clear_old(name: &str) {
    let ours = format!("horizon-neo121-{name}-");
    let folders = std::fs::read_dir(std::env::temp_dir()).into_iter().flatten();
    for folder in folders.flatten() {
        let file = folder.file_name();
        let pid = file.to_str().and_then(|f| f.strip_prefix(&ours));
        if let Some(pid) = pid
            && pid.parse::<u32>().is_ok()
            && Path::new("/proc/self").exists()
            && !Path::new("/proc").join(pid).exists()
        {
            let _ = std::fs::remove_dir_all(folder.path());
        }
    }
}

fn start(name: &str) -> Option<(Runtime121, String)> {
    let mods = std::env::var_os("HORIZON_NEO_MODS")
        .map(|d| neoforge121::mod_jars(&PathBuf::from(d)))
        .unwrap_or_default();
    start_with(name, mods)
}

fn start_with(name: &str, mods: Vec<PathBuf>) -> Option<(Runtime121, String)> {
    let (cache, platform) = ready()?;
    clear_old(name);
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
            "setblock 3 70 3 minecraft:stone", false)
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
        .command_in_world(&lit, killer, overworld, [0.0, 64.0, 0.0], 4, "advancement grant @s only farmersdelight:main/root", false)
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
        let (_, _, out) = runtime.command_in_world(&lit, killer, overworld, [0.0, 64.0, 0.0], 4, command, false).unwrap();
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
        let (_, said, out) = runtime.command_in_world(&near, killer, overworld, [1.0, 64.0, 1.0], 4, command, false).unwrap();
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
    let (heard, _) = runtime.neighbours_in_world(&lit, overworld, &[11, 64, 10], &[]).unwrap();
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
    runtime.load_players(&world, &saved).unwrap();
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
        .unwrap().0;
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
    let quads = runtime.render_block_in_world(&with_full, overworld, full.pos).unwrap().0;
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
    // Horizon has no block entity for either yet (placed by a command): the draw makes them, and
    // Horizon hears of it, or they would never tick.
    let (_, made) = runtime.render_block_entities(&world, overworld, &positions).unwrap();
    assert!(made.block_entities.iter().any(|b| b.pos == [1, 64, 0]), "the made block entity was lost");
    keep_entities(&made);
    let mut drawn = Vec::new();
    // As the game has it: what came as "=" is as it was told before.
    let mut has = std::collections::BTreeMap::new();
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
        for _ in 0..4 {
            let told = runtime.render_block_entities(&world, overworld, &positions).unwrap().0;
            for (at, meshes) in told.lines().filter_map(|l| l.split_once('\t')) {
                if meshes != "=" {
                    has.insert(at.to_owned(), meshes.to_owned());
                }
            }
        }
        drawn.push(has.iter().map(|(at, meshes)| format!("{at}\t{meshes}\n")).collect::<String>());
    }
    println!("drawn {} and {} bytes", drawn[0].len(), drawn[1].len());
    assert!(drawn[0].contains("1,64,0"), "the shaft isn't drawn: {}", drawn[0]);
    // Turning parts are sent once, with their axis and speed for the game to turn them by.
    assert!(drawn[1].contains("\"r\":["), "nothing turns: {}", drawn[1]);
}

/// Create (when among the mods): what an item remembers between two clicks comes back on the
/// held stack (a belt's first shaft), and a tooltip's lines depend on the keys held.
#[test]
fn neoforge_held_item_keeps_what_a_click_wrote_and_tooltips_read_shift() {
    let Some((mut runtime, report)) = start("held") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["create"].is_object() {
        eprintln!("no Create among the mods (skipping)");
        runtime.stop();
        return;
    }
    let shaft = "create:shaft[axis=z,waterlogged=false]".to_string();
    let world = Fake {
        blocks: HashMap::from([((20, 64, 20), shaft.clone()), ((24, 64, 20), shaft)]),
        sounds: Default::default(),
    };
    let player = ("11111111-2222-3333-4444-777777777777", "Belter");
    let stance = Some(horizon_jvm_remote::mirror120::Stance {
        feet: [22.5, 64.0, 17.5],
        yaw: 0.0,
        pitch: 45.0,
        sneaking: false,
    });
    let first = runtime
        .use_block_in_world(
            &world,
            player,
            "minecraft:overworld",
            [20, 64, 20],
            1,
            [20.5, 64.6, 20.5],
            "create:belt_connector",
            1,
            false,
            stance,
        )
        .unwrap();
    assert!(first.item.contains("create:belt_first_shaft"), "{first:?}");
    // A player's HUD frame comes before any tooltip in the game: it makes the client's player.
    let state = r#"{"dimension":"minecraft:overworld","health":20,"food":20}"#;
    runtime.hud_frame_in_world(&world, player.0, player.1, state, 427, 240).unwrap();
    let goggles = "{id:\"create:goggles\",count:1}";
    let (plain, _) = runtime.tooltip_in_world(&world, goggles, 0).unwrap();
    let (shifted, _) = runtime.tooltip_in_world(&world, goggles, 2).unwrap();
    let lines = |json: &str| serde_json::from_str::<Vec<serde_json::Value>>(json).unwrap().len();
    assert!(lines(&plain) > 0, "{plain}");
    assert!(lines(&shifted) > lines(&plain), "{plain} / {shifted}");
    runtime.stop();
}

/// A click a mod's client half takes (Create's super glue picks two corners) reaches its server
/// half, and a player on a mod's entity (its seat) is told where they sit, then where they got off.
#[test]
fn neoforge_client_half_takes_clicks_and_seats_carry_players() {
    let Some((mut runtime, report)) = start("clicks") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["create"].is_object() {
        eprintln!("no Create among the mods (skipping)");
        runtime.stop();
        return;
    }
    let overworld = "minecraft:overworld";
    let world = Fake {
        blocks: HashMap::from([
            ((30, 64, 30), "minecraft:stone".to_string()),
            ((31, 64, 30), "minecraft:stone".to_string()),
            ((40, 64, 40), "create:red_seat[waterlogged=false]".to_string()),
            ((50, 64, 50), "create:creative_motor[facing=west]".to_string()),
            ((60, 64, 60), "create:basin[facing=down]".to_string()),
            ((62, 63, 60), "create:blaze_burner[blaze=kindled,facing=north]".to_string()),
            ((62, 64, 60), "create:basin[facing=down]".to_string()),
        ]),
        sounds: Default::default(),
    };
    let player = ("11111111-2222-3333-4444-888888888888", "Gluer");
    let state = |yaw: f64, pitch: f64, input: i32, held: &str| {
        serde_json::json!({
            "dimension": overworld, "health": 20, "food": 20, "pos": [30.5, 64.0, 28.0], "yaw": yaw, "pitch": pitch,
            "creative": false, "spectator": false, "sneaking": false, "input": input,
            "carried": {"items": held, "armor": "[]", "offhand": "[null]", "selected": 0},
        })
        .to_string()
    };
    // What the player's game is to send: Ponder's W, the use button, the wheel.
    let keys = runtime.mod_keys_in_world(&world).unwrap();
    for wanted in [87, -101, -200] {
        assert!(keys.contains(&wanted), "{wanted} in {keys:?}");
    }
    let glue = r#"[["create:super_glue",1,0]]"#;
    let click = r#"{"kind":"use","off":false}"#;
    let (first, second) = (state(0.0, 14.0, 0, glue), state(-21.8, 13.0, 0, glue));
    // With nothing the mods act on in the hand, the click is the game's.
    let empty = state(0.0, 14.0, 0, "[null]");
    runtime.hud_frame_in_world(&world, player.0, player.1, &empty, 427, 240).unwrap();
    assert!(!runtime.client_input_in_world(&world, player.0, player.1, &empty, click).unwrap().0);
    runtime.hud_frame_in_world(&world, player.0, player.1, &first, 427, 240).unwrap();
    let (taken, _, out) = runtime.client_input_in_world(&world, player.0, player.1, &first, click).unwrap();
    assert!(taken, "the first corner");
    assert!(out.server_packets.is_empty(), "{out:?}");
    runtime.hud_frame_in_world(&world, player.0, player.1, &second, 427, 240).unwrap();
    let (taken, _, out) = runtime.client_input_in_world(&world, player.0, player.1, &second, click).unwrap();
    assert!(taken, "the second corner");
    let [packet] = &out.server_packets[..] else {
        panic!("one payload for the server half: {out:?}");
    };
    let received = runtime
        .receive_packet_in_world(&world, player, overworld, &packet.channel, &packet.body, &second)
        .unwrap();
    assert!(received.taken);
    let (entities, _) = runtime.tick_entities_in_world(&world, overworld, &[], &[]).unwrap();
    assert!(entities.iter().any(|e| e.kind == "create:super_glue"), "{entities:?}");

    // The use button held on a value box opens its screen, by the mod's own client tick; Ponder's
    // key held over a stack opens Ponder's.
    let at_motor = |yaw: f64| {
        let mut s: serde_json::Value = serde_json::from_str(&state(yaw, 26.0, 0, "[null]")).unwrap();
        s["pos"] = serde_json::json!([50.5, 64.0, 48.0]);
        s.to_string()
    };
    let motor = at_motor(0.0);
    runtime.hud_frame_in_world(&world, player.0, player.1, &motor, 427, 240).unwrap();
    runtime.opened_screens_in_world(&world).unwrap();
    runtime.key_press_in_world(&world, player.0, player.1, -101, true).unwrap();
    runtime.client_input_in_world(&world, player.0, player.1, &motor, click).unwrap();
    for _ in 0..12 {
        runtime.hud_frame_in_world(&world, player.0, player.1, &motor, 427, 240).unwrap();
    }
    assert_eq!(runtime.opened_screens_in_world(&world).unwrap(), [player.0], "the motor's speeds");
    runtime.key_press_in_world(&world, player.0, player.1, -101, false).unwrap();
    runtime.screen_input(&world, player.0, "[]", r#"{"kind":"key","key":256,"scancode":1}"#).unwrap();
    runtime.opened_screens_in_world(&world).unwrap();
    let pondered = (0..30).any(|_| {
        runtime.hud_frame_in_world(&world, player.0, player.1, &motor, 427, 240).unwrap();
        runtime
            .tooltip_held_in_world(&world, player, &motor, "{id:\"create:cogwheel\",count:1}", 0, 87)
            .unwrap();
        runtime.opened_screens_in_world(&world).unwrap() == [player.0]
    });
    assert!(pondered, "Ponder opens");
    for tick in 0..5 {
        let frame = runtime.screen_frame(&world, player.0, "[]", [50.5, 64.0, 48.0], (640, 360), (-1, -1)).unwrap();
        let frame = frame.unwrap_or_else(|| panic!("Ponder is still open at tick {tick}"));
        assert!(frame.len() > 100, "Ponder draws: {frame}");
        runtime.hud_frame_in_world(&world, player.0, player.1, &motor, 427, 240).unwrap();
    }

    // Horizon's items on the mods' blocks: a basin takes what landed in it, stone nothing.
    let item = |id: i32, pos: [f64; 3]| {
        let near = horizon_jvm_remote::mirror120::NearEntity {
            id,
            kind: "minecraft:item".into(),
            pos,
            health: 5.0,
            stack: r#"{id:"minecraft:andesite",count:2}"#.into(),
        };
        (near, true)
    };
    let dropped = [item(901, [60.5, 64.125, 60.5]), item(902, [30.5, 65.0, 30.5]), item(903, [62.5, 64.125, 60.5])];
    let out = runtime.entities_touch_in_world(&world, overworld, &dropped, &[]).unwrap();
    use horizon_jvm_remote::mirror121::EntityChange;
    let gone = |id: i32| out.entities.iter().any(|e| matches!(e, EntityChange::Removed(i) if *i == id));
    assert!(gone(901), "the basin takes the item: {:?}", out.entities);
    assert!(!gone(902), "{:?}", out.entities);
    assert!(gone(903), "so does one on a blaze burner: {:?}", out.entities);

    use horizon_jvm_remote::mirror121::Riding;
    let here = [horizon_jvm_remote::mirror120::PlayerHere {
        uuid: player.0.into(),
        name: player.1.into(),
        pos: [40.5, 64.0, 38.5],
        input: 0,
    }];
    runtime
        .use_block_in_world(&world, player, overworld, [40, 64, 40], 1, [40.5, 64.5, 40.5], "minecraft:air", 0, false, None)
        .unwrap();
    let (entities, out) = runtime.tick_entities_in_world(&world, overworld, &here, &[]).unwrap();
    let seat = entities.iter().find(|e| e.kind == "create:seat").expect("a seat").id;
    match &out.riding[..] {
        [(who, Riding::On { id, p, .. })] => {
            assert_eq!((who.as_str(), *id), (player.0, seat));
            assert!((p[0] - 40.5).abs() < 0.01 && (p[2] - 40.5).abs() < 0.01, "{p:?}");
        }
        other => panic!("seated: {other:?}"),
    }
    // Sneaking gets off.
    let sneaking = state(0.0, 0.0, 32, "[null]");
    runtime.hud_frame_in_world(&world, player.0, player.1, &sneaking, 427, 240).unwrap();
    let (_, out) = runtime.tick_entities_in_world(&world, overworld, &here, &[]).unwrap();
    assert!(matches!(&out.riding[..], [(_, Riding::Off { .. })]), "{:?}", out.riding);
    let (entities, out) = runtime.tick_entities_in_world(&world, overworld, &here, &[]).unwrap();
    assert!(out.riding.is_empty());
    assert!(!entities.iter().any(|e| e.kind == "create:seat"), "an empty seat goes");
    runtime.stop();
}

/// A backpack opened from the hand, at a block and in the air: what is shift-clicked into it is on
/// the stack in the hand after, and what is taken out again is there once.
#[test]
fn neoforge_backpack_in_the_hand_keeps_what_is_put_in() {
    let Some((mut runtime, report)) = start("inhand") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["travelersbackpack"].is_object() {
        eprintln!("no Traveler's Backpack among the mods (skipping)");
        runtime.stop();
        return;
    }
    let world = Fake {
        blocks: HashMap::from([((20, 63, 20), "minecraft:grass_block[snowy=false]".to_string())]),
        sounds: Default::default(),
    };
    let player = ("11111111-2222-3333-4444-999999999999", "Stower");
    let stance = Some(horizon_jvm_remote::mirror120::Stance {
        feet: [20.5, 64.0, 22.5],
        yaw: 180.0,
        pitch: 45.0,
        sneaking: false,
    });
    let backpack = "travelersbackpack:standard";
    // Slots as Horizon keeps and tells them: [id, count, damage, whole stack if it has components].
    let told = |slots: &[Option<(String, i32)>]| {
        let all: Vec<serde_json::Value> = slots
            .iter()
            .map(|s| match s {
                None => serde_json::Value::Null,
                Some((item, n)) if item.starts_with('{') => serde_json::json!(["travelersbackpack:standard", n, 0, item]),
                Some((item, n)) => serde_json::json!([item, n, 0]),
            })
            .collect();
        serde_json::Value::Array(all).to_string()
    };
    for (selected, in_air) in [(3usize, false), (3, true), (0, false)] {
        let mut slots: Vec<Option<(String, i32)>> = vec![None; 36];
        slots[selected] = Some((backpack.into(), 1));
        slots[12] = Some(("minecraft:dirt".into(), 5));
        let mut shift_click_dirt = |runtime: &mut Runtime121, slots: &mut Vec<Option<(String, i32)>>, open: bool| {
            let held = slots[selected].clone().unwrap().0;
            if open {
                let state = serde_json::json!({
                    "dimension": "minecraft:overworld", "health": 20, "food": 20, "pos": [20.5, 64.0, 22.5], "yaw": 180.0,
                    "pitch": 45.0, "creative": false, "spectator": false, "sneaking": false, "input": 0,
                    "carried": {"items": told(slots), "armor": "[]", "offhand": "[null]", "selected": selected},
                });
                runtime.hud_frame_in_world(&world, player.0, player.1, &state.to_string(), 427, 240).unwrap();
                let menu = if in_air {
                    let used = runtime.use_item_in_world(&world, player, "minecraft:overworld", false, &held, 1, false, stance).unwrap();
                    used.menu
                } else {
                    let at = [20.5, 64.0, 20.5];
                    let used = runtime.use_block_in_world(&world, player, "minecraft:overworld", [20, 63, 20], 1, at, &held, 1, false, stance).unwrap();
                    used.menu
                };
                assert!(menu.is_some(), "it opens (slot {selected}, in the air {in_air})");
            }
            let frame = runtime
                .screen_frame(&world, player.0, &told(slots), [20.5, 64.0, 22.5], (427, 240), (10, 10))
                .unwrap()
                .expect("its screen");
            let ops: Vec<serde_json::Value> = serde_json::from_str(&frame).unwrap();
            let dirt = ops.iter().find(|o| o["op"] == "item" && o["item"].as_str().is_some_and(|i| i.contains("minecraft:dirt")));
            let dirt = dirt.unwrap_or_else(|| panic!("no dirt drawn: {frame}"));
            let (x, y) = (dirt["x"].as_f64().unwrap() + 8.0, dirt["y"].as_f64().unwrap() + 8.0);
            for kind in ["press", "release"] {
                let input = serde_json::json!({"kind": kind, "x": x, "y": y, "button": 0, "mods": 1}).to_string();
                let done = runtime.screen_input(&world, player.0, &told(slots), &input).unwrap();
                println!("{kind}: {:?}", done.slots);
                for (i, stack) in done.slots {
                    let count = |s: &str| s.split("count:").nth(1).and_then(|n| n.split(|c: char| !c.is_ascii_digit()).next()?.parse().ok()).unwrap_or(1);
                    slots[i as usize] = stack.map(|s| if s.contains("travelersbackpack") { (s, 1) } else { ("minecraft:dirt".to_string(), count(&s)) });
                }
            }
        };
        let dirt_out = |slots: &[Option<(String, i32)>]| -> i32 { slots.iter().flatten().filter(|s| s.0 == "minecraft:dirt").map(|s| s.1).sum() };
        shift_click_dirt(&mut runtime, &mut slots, true);
        assert_eq!(dirt_out(&slots), 0, "put in (slot {selected}, in the air {in_air}): {slots:?}");
        let inside = slots[selected].clone().unwrap().0;
        assert!(inside.contains("minecraft:dirt"), "the backpack in the hand holds it (slot {selected}, in the air {in_air}): {inside}");
        let escape = serde_json::json!({"kind": "key", "key": 256, "scancode": 9, "mods": 0}).to_string();
        for (i, stack) in runtime.screen_input(&world, player.0, &told(&slots), &escape).unwrap().slots {
            slots[i as usize] = stack.map(|s| (s, 1));
        }
        assert!(slots[selected].clone().unwrap().0.contains("minecraft:dirt"), "still, once closed: {slots:?}");
        shift_click_dirt(&mut runtime, &mut slots, true);
        assert_eq!(dirt_out(&slots), 5, "taken out: {slots:?}");
        let inside = slots[selected].clone().unwrap().0;
        assert!(!inside.contains("minecraft:dirt"), "and in it no more: {inside}");
        let _ = runtime.screen_input(&world, player.0, &told(&slots), &escape).unwrap();
    }
    runtime.stop();
}

/// Mods that ask who watches a chunk before they send it something go on (Mekanism's networks,
/// Sophisticated Storage's lids), and a machine passes energy along a cable.
#[test]
fn neoforge_mekanism_cable_carries_energy() {
    let Some((mut runtime, report)) = start("mekanism") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["mekanism"].is_object() {
        eprintln!("no Mekanism among the mods (skipping)");
        runtime.stop();
        return;
    }
    *ENTITIES.lock().unwrap() = None;
    let overworld = "minecraft:overworld";
    // Put down as a player does: the chamber, a cable beside it, then the cube facing the cable (it
    // gives at its front).
    let player = ("11111111-2222-3333-4444-121212121212", "Sparks");
    let mut blocks: HashMap<(i32, i32, i32), String> = HashMap::new();
    for x in 0..9 {
        blocks.insert((x, 63, 5), "minecraft:stone".into());
    }
    for (item, x, yaw) in [("mekanism:enrichment_chamber", 5, 0.0), ("mekanism:basic_universal_cable", 4, 0.0), ("mekanism:creative_energy_cube", 3, 90.0)] {
        let stance = Some(horizon_jvm_remote::mirror120::Stance { feet: [4.5, 64.0, 5.5], yaw, pitch: 60.0, sneaking: false });
        let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
        let used = runtime
            .use_block_in_world(&world, player, overworld, [x, 63, 5], 1, [f64::from(x) + 0.5, 64.0, 5.5], item, 1, false, stance)
            .unwrap();
        for set in &used.outcome.set {
            blocks.insert((set.pos[0], set.pos[1], set.pos[2]), set.state.clone());
        }
        keep_entities(&used.outcome);
        println!("{item}: {:?}", blocks.get(&(x, 64, 5)));
    }
    let world = Fake { blocks, sounds: Default::default() };
    let at = [[3, 64, 5], [4, 64, 5], [5, 64, 5]];
    // As from the creative inventory, which has it full.
    let full = r#"{energy_containers:[{container:0b,stored:9000000000000000000L}]}"#;
    keep_entities(&runtime.blocks_placed_in_world(&world, overworld, &at[..1], &[full.to_string()]).unwrap());
    for t in 0..60 {
        keep_entities(&runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1);
        keep_entities(&runtime.server_tick_in_world(&world, 1000 + t).unwrap());
    }
    let all = ENTITIES.lock().unwrap().clone().unwrap_or_default();
    println!("cube {:?}", all.get(&(3, 64, 5)));
    println!("cable {:?}", all.get(&(4, 64, 5)));
    println!("chamber {:?}", all.get(&(5, 64, 5)));
    let chamber = all.get(&(5, 64, 5)).expect("the chamber keeps its data");
    assert!(chamber.contains("energy_containers") && chamber.contains("stored:"), "energy came to it: {chamber}");
    runtime.stop();
}

/// A model baked by a mod's own code that asks the client for its item renderer as it gives its
/// quads (Sophisticated Storage's barrel) draws, from its own pictures.
#[test]
fn neoforge_barrel_draws_by_its_code() {
    let Some((mut runtime, report)) = start("barrel") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["sophisticatedstorage"].is_object() {
        eprintln!("no Sophisticated Storage among the mods (skipping)");
        runtime.stop();
        return;
    }
    let mut blocks = HashMap::new();
    blocks.insert((3, 64, 5), "sophisticatedstorage:barrel[facing=north,flat_top=false,opaque=true,open=false,ticking=false]".to_string());
    let world = Fake { blocks, sounds: Default::default() };
    let (quads, _) = runtime.render_block_in_world(&world, "minecraft:overworld", [3, 64, 5]).unwrap();
    assert!(!quads.is_empty());
    for quad in &quads {
        assert!(quad.sprite.starts_with("sophisticatedstorage:block/"), "{}", quad.sprite);
    }
    // Its chest is drawn by a renderer, from the chests' own atlas.
    let mut blocks = HashMap::new();
    blocks.insert((3, 64, 5), "sophisticatedstorage:chest[facing=north,ticking=false,type=single,waterlogged=false]".to_string());
    let world = Fake { blocks, sounds: Default::default() };
    let (drawn, _) = runtime.render_block_entities(&world, "minecraft:overworld", &[3, 64, 5]).unwrap();
    let textures: Vec<&str> = drawn.split("\"tex\":\"").skip(1).filter_map(|t| t.split('"').next()).collect();
    assert!(!textures.is_empty(), "{drawn}");
    for texture in textures {
        assert!(texture.starts_with("sophisticatedstorage:textures/entity/chest/"), "{texture}");
    }
    runtime.stop();
}

/// Two of Create's crushing wheels turning towards each other switch on what is between them.
#[test]
fn neoforge_crushing_wheels_crush() {
    let Some((mut runtime, report)) = start("crush") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["create"].is_object() {
        runtime.stop();
        return;
    }
    *ENTITIES.lock().unwrap() = None;
    let overworld = "minecraft:overworld";
    let mut blocks: HashMap<(i32, i32, i32), String> = HashMap::new();
    let mut put = |runtime: &mut Runtime121, pos: [i32; 3], state: &str, data: &str, blocks: &mut HashMap<(i32, i32, i32), String>| {
        blocks.insert((pos[0], pos[1], pos[2]), state.to_string());
        let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
        let out = runtime.blocks_placed_in_world(&world, overworld, &[pos], &[data.to_string()]).unwrap();
        for set in &out.set {
            blocks.insert((set.pos[0], set.pos[1], set.pos[2]), set.state.clone());
        }
        keep_entities(&out);
    };
    for x in [2, 4] {
        put(&mut runtime, [x, 64, 5], "create:crushing_wheel[axis=z]", "", &mut blocks);
    }
    let at = [[2, 64, 5], [4, 64, 5], [2, 64, 4], [4, 64, 4], [3, 64, 5]];
    for t in 0..80 {
        // They stand a second before anything turns them.
        if t == 20 {
            put(&mut runtime, [2, 64, 4], "create:creative_motor[facing=south]", "{ScrollValue:-64}", &mut blocks);
            put(&mut runtime, [4, 64, 4], "create:creative_motor[facing=south]", "{ScrollValue:64}", &mut blocks);
        }
        let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
        for out in [runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1, runtime.server_tick_in_world(&world, 1000 + t).unwrap()] {
            for set in &out.set {
                blocks.insert((set.pos[0], set.pos[1], set.pos[2]), set.state.clone());
            }
            keep_entities(&out);
        }
    }
    let between = blocks.get(&(3, 64, 5)).cloned().unwrap_or_default();
    assert!(between.contains("valid=true"), "{between}");
    // Ore that lies on them goes in, and comes out crushed.
    let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
    let mut ore = horizon_jvm_remote::mirror120::NearEntity {
        id: 901,
        kind: "minecraft:item".into(),
        pos: [3.5, 64.8125, 5.5],
        health: 5.0,
        stack: r#"{id:"minecraft:raw_iron",count:4}"#.into(),
    };
    let mut crushed = Vec::new();
    let mut taken = false;
    for t in 0..200 {
        let dropped = if taken { Vec::new() } else { vec![(ore.clone(), true)] };
        let out = runtime.entities_touch_in_world(&world, overworld, &dropped, &[]).unwrap();
        keep_entities(&out);
        for out in [runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1, runtime.server_tick_in_world(&world, 1080 + t).unwrap()] {
            for change in &out.entities {
                match change {
                    horizon_jvm_remote::mirror121::EntityChange::Removed(901) => taken = true,
                    horizon_jvm_remote::mirror121::EntityChange::Moved(901, to, _) => ore.pos = *to,
                    _ => {}
                }
            }
            crushed.extend(out.spawned.iter().map(|s| format!("{s:?}")));
            keep_entities(&out);
        }
    }
    assert!(taken, "the ore stays on the wheels: {:?}", ENTITIES.lock().unwrap().as_ref().and_then(|e| e.get(&(3, 64, 5)).cloned()));
    assert!(crushed.iter().any(|s| s.contains("create:crushed_raw_iron")), "{crushed:?}");

    // A player on a turning drill is hurt: told to Horizon, whose player it is.
    put(&mut runtime, [10, 64, 5], "create:creative_motor[facing=up]", "", &mut blocks);
    put(&mut runtime, [10, 65, 5], "create:mechanical_drill[facing=up]", "", &mut blocks);
    let at = [[10, 64, 5], [10, 65, 5]];
    let player = horizon_jvm_remote::mirror120::PlayerHere {
        uuid: "6a0f2f3c-0c3b-4b57-9d6b-5a1f4d1e7a11".into(),
        name: "Driller".into(),
        pos: [10.5, 65.75, 5.5],
        input: 0,
    };
    let mut hurt = Vec::new();
    for t in 0..40 {
        let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
        keep_entities(&runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1);
        keep_entities(&runtime.server_tick_in_world(&world, 1300 + t).unwrap());
        let out = runtime.entities_touch_in_world(&world, overworld, &[], &[(player.clone(), 1)]).unwrap();
        hurt.extend(out.players);
    }
    let (who, what) = hurt.first().expect("the drill hurts nobody");
    assert_eq!(*who, player.uuid);
    assert!(what.contains("\"hurt\":") && what.contains("create:mechanical_drill"), "{what}");
    runtime.stop();
}

/// Create's windmill starts when its bearing is clicked with an empty hand: the block entity
/// only notes it, for its next tick.
#[test]
fn neoforge_windmill_starts_when_clicked() {
    let Some((mut runtime, report)) = start("windmill") else {
        return;
    };
    let json: serde_json::Value = serde_json::from_str(&report).unwrap();
    if !json["mods"]["create"].is_object() {
        runtime.stop();
        return;
    }
    *ENTITIES.lock().unwrap() = None;
    let overworld = "minecraft:overworld";
    let mut blocks: HashMap<(i32, i32, i32), String> = HashMap::new();
    blocks.insert((4, 64, 5), "create:windmill_bearing[facing=up]".into());
    blocks.insert((4, 65, 5), "minecraft:oak_planks".into());
    for d in 1..4 {
        for (x, z) in [(4 + d, 5), (4 - d, 5), (4, 5 + d), (4, 5 - d)] {
            blocks.insert((x, 65, z), "create:white_sail[facing=up]".into());
        }
    }
    let at = [[4, 64, 5]];
    let world = Fake { blocks: blocks.clone(), sounds: Default::default() };
    keep_entities(&runtime.blocks_placed_in_world(&world, overworld, &at, &[String::new()]).unwrap());
    for t in 0..30 {
        keep_entities(&runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1);
        keep_entities(&runtime.server_tick_in_world(&world, 1000 + t).unwrap());
    }
    let player = ("11111111-2222-3333-4444-131313131313", "Miller");
    let stance = Some(horizon_jvm_remote::mirror120::Stance { feet: [4.5, 63.0, 3.0], yaw: 0.0, pitch: 0.0, sneaking: false });
    // Beside the box in its middle, which sets the way it turns.
    let used = runtime.use_block_in_world(&world, player, overworld, [4, 64, 5], 2, [4.1, 64.1, 5.0], "", 0, false, stance).unwrap();
    keep_entities(&used.outcome);
    let mut gone = Vec::new();
    for t in 0..5 {
        let out = runtime.tick_block_entities_in_world(&world, overworld, &at).unwrap().1;
        gone.extend(out.set.iter().filter(|s| s.state.starts_with("minecraft:air")).map(|s| s.pos));
        keep_entities(&out);
        keep_entities(&runtime.server_tick_in_world(&world, 1030 + t).unwrap());
        if !gone.is_empty() {
            break;
        }
    }
    assert!(gone.contains(&[4, 65, 5]), "its blocks became what turns: {gone:?}");
    runtime.stop();
}

/// Vanilla's entities a mod's code puts into the world (an arrow, lit TNT, a minecart) go to
/// Horizon whole; they aren't left out, nor kept in the mirror.
#[test]
fn neoforge_vanilla_entities_go_to_horizon() {
    let Some((mut runtime, _)) = start("vanilla-entities") else {
        return;
    };
    let world = Fake { blocks: HashMap::new(), sounds: Default::default() };
    let overworld = "minecraft:overworld";
    let player = ("11111111-2222-3333-4444-141414141414", "Archer");
    for (what, id) in [
        ("summon minecraft:arrow 1.5 70 1.5 {Motion:[0.0,1.0,0.0]}", "minecraft:arrow"),
        ("summon minecraft:tnt 2.5 70 1.5 {fuse:40}", "minecraft:tnt"),
        ("summon minecraft:chest_minecart 3.5 70 1.5", "minecraft:chest_minecart"),
        ("summon minecraft:lightning_bolt 4.5 70 1.5", "minecraft:lightning_bolt"),
        ("summon minecraft:zombie 5.5 70 1.5", "minecraft:zombie"),
    ] {
        let (_, said, out) = runtime.command_in_world(&world, player, overworld, [0.0, 70.0, 0.0], 4, what, false).unwrap();
        assert_eq!(out.added.len(), 1, "{what}: {said:?}");
        let (dimension, snbt) = &out.added[0];
        assert_eq!(dimension, overworld);
        assert!(snbt.contains(&format!("id:\"{id}\"")) && snbt.contains("Pos:["), "{snbt}");
    }
    runtime.stop();
}

/// What NeoForge's own tests ask that no mirror can give, and why.
const NOT_OURS: &[(&str, &str)] = &[
    // Horizon runs vanilla's blocks, and none is behind this mirror.
    ("PistonTests", "a piston moves"),
    ("OnDestroyedByPush", "a piston moves"),
    ("IngredientTests", "a crafter crafts"),
    ("createFluidSourceEvent", "water flows"),
    ("customMobBucket", "a dispenser dispenses"),
    ("vanillaGameEvent", "a dispenser dispenses"),
    ("neighborNotifyEvent", "redstone is told on"),
    ("HangingMangrovePropagule", "a plant breaks with what held it"),
    ("testCauldronCapability", "asked again once more than vanilla needs"),
    ("levelSensitiveLight", "the light engine, Horizon's"),
    // A player of the test's own, whom nobody ticks and who has a connection of their own.
    ("woodlessFenceGate", "a sound to that player"),
    ("testAttachmentSync", "a packet to that player"),
    ("customSpawnLogic", "a packet to that player"),
    ("playerRespawn", "that player respawns"),
    ("customRespawnTest", "that player respawns"),
    ("playerPickupXp", "that player ticks"),
    ("itemPickupEvent", "that player ticks"),
    ("itemAttributeModifier", "that player ticks"),
    ("customGameRule", "that player ticks"),
    ("renameTest", "that player's anvil"),
    ("permissionsChangedEvent", "who is an operator is Horizon's to say"),
    ("livingDamageSequenceEvents", "how much armour takes, by that player's"),
];

/// NeoForge's own game tests (its repository's `tests`, built with its `testframework`), run in the
/// standalone mirror (`GameTests121`), from the mods' folder in `HORIZON_NEO_GAMETESTS`.
#[test]
fn neoforges_own_game_tests_pass() {
    let Some(mods) = std::env::var_os("HORIZON_NEO_GAMETESTS") else {
        eprintln!("HORIZON_NEO_GAMETESTS isn't set (skipping)");
        return;
    };
    let mods = neoforge121::mod_jars(&PathBuf::from(mods));
    let Some((mut runtime, _)) = start_with("gametests", mods) else {
        return;
    };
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

/// Armour put on with a right click leaves the hand and comes back in its own slot: the hand alone was told, and it was
/// gone.
#[test]
fn neoforge_armour_put_on_from_the_hand_is_told() {
    let Some((mut runtime, _)) = start("worn") else {
        return;
    };
    let world = Fake { blocks: HashMap::new(), sounds: Default::default() };
    let player = ("00000000-0000-0000-0000-0000000000a7", "Wearer");
    let mut wear = |item: &str| {
        let used = runtime.use_item_in_world(&world, player, "minecraft:overworld", false, item, 1, false, None).expect("used");
        println!("{item}: result {}, holding {} x{}, slots {:?}", used.result, used.item, used.count, used.slots);
        used
    };
    let used = wear("minecraft:iron_chestplate");
    assert!(used.result > 0 && used.count == 0, "{used:?}");
    let [(38, Some(worn))] = used.slots.as_slice() else {
        panic!("not worn: {:?}", used.slots);
    };
    assert!(worn.contains("minecraft:iron_chestplate"), "{worn}");
    // Another one: the first comes to the hand.
    let used = wear("minecraft:diamond_chestplate");
    assert!(used.item.contains("minecraft:iron_chestplate") && used.count == 1, "{used:?}");
    assert!(matches!(used.slots.as_slice(), [(38, Some(worn))] if worn.contains("diamond_chestplate")), "{:?}", used.slots);
}

/// What a mod's plant says of the grounds it may stand on (`HORIZON_NEO_PLANT`, of the mods in `HORIZON_NEO_MODS`): not air, nor
/// a leaf.
#[test]
fn neoforge_plants_say_where_they_last() {
    let Ok(plant) = std::env::var("HORIZON_NEO_PLANT") else {
        return;
    };
    let Some((mut runtime, _)) = start("plants") else {
        return;
    };
    let world = Fake { blocks: HashMap::new(), sounds: Default::default() };
    let mut on = |ground: &str| {
        let said = runtime.lasts_on_in_world(&world, &plant, ground);
        println!("{plant} on {ground}: {said:?}");
        said.unwrap()
    };
    assert!(on("minecraft:grass_block[snowy=false]"));
    assert!(!on("minecraft:air"));
    assert!(!on("minecraft:oak_leaves[distance=1,persistent=true,waterlogged=false]"));
}

/// A mod's plant of two blocks stays where it was put when its neighbours are told (`HORIZON_NEO_TALL`: the block on the
/// ground it stands on, as `mod:plant>minecraft:sand`).
#[test]
fn neoforge_a_tall_plant_stays_where_it_was_put() {
    let Ok(tall) = std::env::var("HORIZON_NEO_TALL") else {
        return;
    };
    let Some((mut runtime, _)) = start("tall") else {
        return;
    };
    let (plant, ground) = tall.split_once('>').unwrap();
    let blocks = HashMap::from([
        ((5, 63, 5), ground.to_string()),
        ((5, 64, 5), format!("{plant}[half=lower]")),
        ((5, 65, 5), format!("{plant}[half=upper]")),
    ]);
    let world = Fake { blocks, sounds: Default::default() };
    for changed in [[5, 63, 5], [5, 64, 5], [5, 65, 5], [6, 64, 5], [5, 66, 5]] {
        let (_, out) = runtime.neighbours_in_world(&world, "minecraft:overworld", &changed, &[]).unwrap();
        println!("{changed:?} changed: {:?}", out.set);
        assert!(out.set.is_empty(), "{changed:?} took it away");
    }
}

/// A mod's mob goes on moving about by itself as long as a player is near, and goes away far from everybody
/// (`HORIZON_NEO_FISH`: one that lives in water, of the mods in `HORIZON_NEO_MODS`).
#[test]
fn neoforge_a_fish_keeps_swimming_beside_a_player() {
    let Ok(fish) = std::env::var("HORIZON_NEO_FISH") else {
        return;
    };
    let Some((mut runtime, _)) = start("fish") else {
        return;
    };
    let mut blocks = HashMap::new();
    for (x, y, z) in (0..24).flat_map(|x| (56..68).flat_map(move |y| (0..24).map(move |z| (x, y, z)))) {
        let wall = x == 0 || x == 23 || z == 0 || z == 23 || y == 56;
        let block = if y > 65 { "minecraft:air" } else if wall { "minecraft:stone" } else { "minecraft:water[level=0]" };
        blocks.insert((x, y, z), block.to_string());
    }
    let world = Fake { blocks, sounds: Default::default() };
    let overworld = "minecraft:overworld";
    let (id, _) = runtime.spawn_entity_in_world(&world, overworld, &fish, [12.5, 60.0, 12.5], 0.0).unwrap();
    let id = id.expect("the fish");
    let player = |pos| horizon_jvm_remote::mirror120::PlayerHere {
        uuid: "11111111-2222-3333-4444-999999999999".into(),
        name: "Swimmer".into(),
        pos,
        input: 0,
    };
    let mut far = [0.0f64; 6];
    let mut last = [12.5, 60.0, 12.5];
    for tick in 0..1200 {
        let (all, _) = runtime.tick_entities_in_world(&world, overworld, &[player([12.5, 66.0, 20.5])], &[]).unwrap();
        let now = all.iter().find(|e| e.id == id).expect("still there").pos;
        far[tick / 200] += (0..3).map(|i| (now[i] - last[i]).powi(2)).sum::<f64>().sqrt();
        last = now;
    }
    println!("{fish}: blocks swum in each ten seconds: {far:.1?}");
    assert!(far[2..].iter().sum::<f64>() > 5.0, "it stopped: {far:?}");
    let mut left = 0;
    while left < 4000 {
        let (all, _) = runtime.tick_entities_in_world(&world, overworld, &[player([400.5, 66.0, 20.5])], &[]).unwrap();
        if all.iter().all(|e| e.id != id) {
            break;
        }
        left += 1;
    }
    println!("{fish}: gone {left} ticks after the player went");
    assert!(left < 4000, "it never goes");
}

/// The colours a mod gives its blocks and items as the client starts, straight to the running client's (Architectury's way),
/// are known (`HORIZON_NEO_TINTED`: one of its items, of the mods in `HORIZON_NEO_MODS`).
#[test]
fn neoforge_colours_registered_with_the_client_are_known() {
    let Ok(tinted) = std::env::var("HORIZON_NEO_TINTED") else {
        return;
    };
    let Some((mut runtime, _)) = start("tints") else {
        return;
    };
    // As the mods' content is made: their models first, for which the bridge puts a client of its own in the loaded one's place.
    runtime.call_with("borrowedModels", &[]).unwrap();
    for command in ["itemTints", "blockTints"] {
        let tints: serde_json::Value = serde_json::from_str(&runtime.call_with(command, &[]).unwrap()).unwrap();
        println!("{command}: {tinted}: {}, of {}", tints[&tinted], tints.as_object().unwrap().len());
        assert!(tints[&tinted].is_array(), "{command}");
    }
}

/// A mod's free camera (Freecam's F4) is told as it leaves the player and as it comes back; and what draws after the whole HUD
/// (Jade's box over what is looked at) is drawn.
#[test]
fn neoforge_free_camera_is_told_and_the_hud_has_its_end() {
    let Some((mut runtime, report)) = start("camera") else {
        return;
    };
    let mods = serde_json::from_str::<serde_json::Value>(&report).unwrap()["mods"].clone();
    let world = Fake {
        blocks: HashMap::from([((30, 65, 30), "minecraft:furnace[facing=north,lit=false]".to_string())]),
        sounds: Default::default(),
    };
    let player = ("11111111-2222-3333-4444-999999999999", "Flyer");
    let state = serde_json::json!({
        "dimension": "minecraft:overworld", "health": 20, "food": 20, "pos": [30.5, 64.0, 28.0], "yaw": 0.0, "pitch": 0.0,
        "creative": false, "spectator": false, "sneaking": false, "input": 0,
        "carried": {"items": "[null]", "armor": "[]", "offhand": "[null]", "selected": 0},
    })
    .to_string();
    let mut told = Vec::new();
    let mut frame = String::new();
    let mut ticks = |runtime: &mut Runtime121, n: usize| {
        for _ in 0..n {
            let (ops, out) = runtime.hud_frame_in_world(&world, player.0, player.1, &state, 427, 240).unwrap();
            told.extend(out.players.into_iter().map(|(_, json)| json).filter(|json| json.contains("camera")));
            frame = ops;
        }
    };
    ticks(&mut runtime, 12);
    if mods["freecam"].is_object() {
        for _ in 0..2 {
            for down in [true, false] {
                runtime.key_press_in_world(&world, player.0, player.1, 293, down).unwrap();
                ticks(&mut runtime, 2);
            }
            ticks(&mut runtime, 4);
        }
    }
    println!("told {told:?}");
    println!("frame {}", frame.get(..700).unwrap_or(&frame));
    if mods["freecam"].is_object() {
        assert_eq!(told, [r#"{"camera":true}"#, r#"{"camera":false}"#]);
    }
    if mods["jade"].is_object() {
        assert!(frame.contains("Furnace"), "what is looked at");
    }
}
