//! Forge 1.7.10 booted from Rust (docs/java-bridge-1710.md, phase 1): the game in a child JVM
//! under lwjgl3ify, its window hidden, with the platform and any mods in `HORIZON_1710_MODS` (a
//! folder of jars, as `mods-java-1.7.10/`), answering through the socket. Needs fetch1710.py's
//! install, build1710.sh's platform jar and a display (Xvfb will do); passes without them.
//!   python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh
//!   HORIZON_1710_MODS=mods-java-1.7.10 cargo test -p horizon-jvm-remote --test forge1710 -- --nocapture

use horizon_jvm_remote::forge1710::{self, Forge1710};
use horizon_jvm_remote::wire::Value::F64;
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
    // The world: a block set and read back, its tile entity, a tick, a click, a break.
    {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        let pick = json["blocks"].as_array().unwrap().iter().filter_map(|b| b[1].as_str()).find(|n| n.starts_with("lotr:tile.brick")).unwrap_or("minecraft:stone").to_string();
        assert_eq!(runtime.call("world").unwrap(), "ok");
        let set = runtime.call_with("set", &[I32(3), I32(70), I32(5), Str(pick.clone()), I32(2)]).unwrap();
        let got = runtime.call_with("get", &[I32(3), I32(70), I32(5)]).unwrap();
        println!("world: set {pick} -> {set}, got {got}");
        assert_eq!(got, format!("{pick}|2"));
        let tile = runtime.call_with("tile", &[I32(3), I32(70), I32(5)]).unwrap();
        println!("world: tile {tile:?}");
        let ticked = runtime.call_with("tick", &[I32(5)]).unwrap();
        println!("world: dirty after ticks {ticked:?}");
        let used = runtime.call_with("use", &[I32(3), I32(70), I32(5), I32(1)]).unwrap();
        println!("world: used {used}");
        let drops = runtime.call_with("break", &[I32(3), I32(70), I32(5)]).unwrap();
        println!("world: drops {drops}");
        let after = runtime.call_with("get", &[I32(3), I32(70), I32(5)]).unwrap();
        assert!(after.starts_with("minecraft:air"), "{after}");
        // Placing from a stack: LOTR's brick on a stone.
        runtime.call_with("set", &[I32(20), I32(69), I32(20), Str("minecraft:stone".into()), I32(0)]).unwrap();
        let placed = runtime.call_with("useItem", &[I32(20), I32(69), I32(20), I32(1), Str(pick.clone()), I32(1), I32(3)]).unwrap();
        let above = runtime.call_with("get", &[I32(20), I32(70), I32(20)]).unwrap();
        println!("world: placed {placed}, above {above}");
        assert_eq!(placed, "2", "one of three used");
        assert!(above.starts_with(&pick), "{above}");
        // The mods' world generators: LOTR's ores and trees around some chunks.
        let mut generated = 0;
        for (cx, cz) in (0..24).map(|i| (30 + i * 3, 50 + i * 2)) {
            let g = runtime.call_with("generate", &[I32(cx), I32(cz)]).unwrap();
            let n = g.split(';').filter(|e| !e.is_empty()).count();
            if n > 0 { println!("world: generate {cx},{cz}: {n} block(s) of the mods, e.g. {:?}", g.split(';').next()); }
            generated += n;
        }
        println!("world: generated {generated} mod blocks in total");
        println!("world: dimensions {:?}", runtime.call_with("dimensions", &[]));
        // A chunk of Middle-earth (LOTR's dimension 100) and of the overworld.
        for dim in [0, 100, 100, 100] {
            let started = std::time::Instant::now();
            match runtime.call_with("chunk", &[I32(dim), I32(10), I32(10)]) {
                Ok(c) => {
                    let (palette, columns) = c.split_once('#').unwrap_or(("", ""));
                    println!("world: dimension {dim} chunk: {} block kinds ({}), {} chars, {:?}", palette.split(';').count(), &palette[..palette.len().min(300)], columns.len(), started.elapsed());
                }
                Err(e) => println!("world: dimension {dim} chunk failed: {}", &e[..e.len().min(600)]),
            }
        }
        // Chunks asked for in walking order, then again: a difference is a chunk handed over before its structures were complete.
        {
            let mut first = std::collections::HashMap::new();
            for cx in 20..26 {
                for cz in 20..26 {
                    first.insert((cx, cz), runtime.call_with("chunk", &[I32(100), I32(cx), I32(cz)]).unwrap_or_default());
                }
            }
            let mut changed = 0;
            for (&(cx, cz), old) in &first {
                let again = runtime.call_with("chunk", &[I32(100), I32(cx), I32(cz)]).unwrap_or_default();
                if &again != old {
                    changed += 1;
                    let cells = |c: &str| -> Vec<String> {
                        let (pal, cols) = c.split_once('#').unwrap_or(("", ""));
                        let pal: Vec<&str> = pal.split(';').collect();
                        let mut out = Vec::new();
                        for (i, col) in cols.split('|').enumerate() {
                            let mut y = 0;
                            for run in col.split(',') {
                                let (a, n) = run.split_once(':').unwrap_or(("0", "0"));
                                let n: usize = n.parse().unwrap_or(0);
                                for _ in 0..n { out.push(format!("{} {} {} {}", i / 16, y, i % 16, pal.get(a.parse::<usize>().unwrap_or(0)).unwrap_or(&"?"))); y += 1; }
                            }
                        }
                        out
                    };
                    let (a, b) = (cells(old), cells(&again));
                    let mut shown = 0;
                    for (x, y) in a.iter().zip(b.iter()) {
                        if x != y && shown < 6 { shown += 1; println!("world: chunk {cx},{cz} cell {x} -> {}", y.rsplit(' ').next().unwrap_or("")); }
                    }
                }
            }
            println!("world: chunk recheck: {changed} of {} differ", first.len());
        }
        for (qx, qz) in [(0, 0), (400, 0), (-800, 300), (2000, 2000)] {
            println!("world: biomes at quart {qx},{qz}: {:?}", runtime.call_with("biomes", &[I32(100), I32(qx), I32(qz)]).map(|b| b.split(';').take(3).collect::<Vec<_>>().join(" ; ")));
        }
        println!("world: spawnable {:?} / {:?}", runtime.call_with("spawnable", &[I32(0), I32(8), I32(8)]), runtime.call_with("spawnable", &[I32(100), I32(1000), I32(1000)]));
        if let Ok(cow) = runtime.call_with("spawn", &[Str("Cow".into()), F64(14.5), F64(66.0), F64(14.5)]) {
            if let Ok(id) = cow.parse::<i32>() {
                println!("world: despawn {:?}", runtime.call_with("despawn", &[I32(id)]));
                let _ = runtime.call_with("tick", &[I32(2)]);
                println!("world: cow gone {}", !runtime.call_with("entities", &[]).unwrap_or_default().contains(&format!("{id},")));
            }
        }
        println!("world: player {:?}, sounds {:?}", runtime.call_with("player", &[F64(10.0), F64(70.0), F64(10.0), F64(90.0), F64(0.0)]), runtime.call_with("sounds", &[]));
        for name in ["lotr.Banner", "Banner", "lotr.banner"] {
            if let Ok(id) = runtime.call_with("spawn", &[Str(name.into()), F64(13.5), F64(72.0), F64(13.5)]) {
                println!("world: banner spawn {name} -> {id:?}");
                if let Ok(i) = id.parse::<i32>() {
                    let _ = runtime.call_with("tick", &[I32(4)]);
                    println!("world: banner hit {:?}", runtime.call_with("attack", &[I32(i)]));
                    let _ = runtime.call_with("tick", &[I32(4)]);
                    println!("world: banner after {:?}", runtime.call_with("entities", &[]).map(|l| l.split(';').filter(|e| e.starts_with(&format!("{i},"))).count()));
                    break;
                }
            }
        }
        for (name, meta) in [("lotr:tile.clover", 0), ("lotr:tile.reeds", 0)] {
            let q = runtime.call_with("quads", &[Str(name.into()), I32(meta)]);
            println!("world: quads {name} {}", q.as_ref().map(|q| q.replace(';', "\n   ")).unwrap_or_else(|e| e[..e.len().min(400)].to_string()));
        }
        // A hit pushes the mob away (1.7.10's knockback is velocity the mob's own tick turns into movement).
        for kind in ["Pig", "lotr.Hobbit", "lotr.AngmarOrc"] { if let Ok(pig) = runtime.call_with("spawn", &[Str(kind.into()), F64(11.5), F64(71.0), F64(10.5)]) {
            println!("world: knockback kind {kind}");
            if let Ok(id) = pig.parse::<i32>() {
                macro_rules! at { () => { runtime.call_with("entities", &[]).unwrap_or_default().split(';').find(|e| e.starts_with(&format!("{id},"))).map(|e| e.split(',').skip(2).take(3).collect::<Vec<_>>().join(",")).unwrap_or_default() }; }
                let _ = runtime.call_with("tick", &[I32(40)]);
                println!("world: knockback before {}", at!());
                println!("world: knockback hit {:?}", runtime.call_with("attack", &[I32(id)]));
                for n in 0..4 { let _ = runtime.call_with("tick", &[I32(2)]); println!("world: knockback +{} {}", (n + 1) * 2, at!()); }
            }
        }
        }
        // A mod's code sees Horizon's dropped items: the One Ring burning by the player opens LOTR's own portal, which
        // takes the player to Middle-earth (dimension 100).
        {
            for _ in 0..40 {
                let taken = runtime.call_with("items", &[Str("7,lotr:item.goldRing,0,1,12.5,70,10.5,1".into())]).unwrap_or_default();
                let _ = runtime.call_with("player", &[F64(10.0), F64(70.0), F64(10.0), F64(0.0), F64(0.0)]);
                if taken.split(',').any(|t| t == "7") {
                    println!("world: the ring was taken by the mods' code");
                    break;
                }
                std::thread::sleep(std::time::Duration::from_millis(150));
            }
            println!("world: items after {:?}", runtime.call_with("items", &[Str(String::new())]));
            let list = runtime.call_with("entities", &[]).unwrap_or_default();
            let portal = list.split(';').find(|e| e.to_lowercase().contains("portal")).map(str::to_string);
            println!("world: portal entity {portal:?}");
            if let Some(p) = portal {
                let f: Vec<&str> = p.split(',').collect();
                let model = runtime.call_with("model", &[I32(f[0].parse().unwrap())]);
                if let Ok(m) = &model { let _ = std::fs::write("/tmp/portal_model.txt", m); }
                println!("world: portal model layers {:?}", model.as_ref().map(|m| m.split('\u{1e}').map(|l| (l.split('|').next().unwrap_or("").to_string(), l.len())).collect::<Vec<_>>()));
                let (x, y, z): (f64, f64, f64) = (f[2].parse().unwrap(), f[3].parse().unwrap(), f[4].parse().unwrap());
                let mut went = String::new();
                // (The portal takes a player who has stood in it for five seconds of the game's ticks: one a turn.)
                for _ in 0..400 {
                    let _ = runtime.call("tick");
                    went = runtime.call_with("player", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(0)]).unwrap_or_default();
                    // `damage|dim|x|y|z|moved|...`: asked again with the old level, it would be taken back there.
                    if went.split('|').nth(5) == Some("1") { break; }
                    std::thread::sleep(std::time::Duration::from_millis(50));
                }
                println!("world: through the portal {went:?}");
                assert!(went.starts_with("0.0|100|") || went.contains("|100|"), "LOTR's portal takes the player to Middle-earth");
                std::thread::sleep(std::time::Duration::from_millis(1500));
                let changed = runtime.call("changes").unwrap_or_default();
                println!("world: changes in other dimensions {} e.g. {:?}", changed.split(';').filter(|e| !e.is_empty()).count(), changed.split(';').next());
                let there = runtime.call_with("entities", &[]).unwrap_or_default();
                println!("world: entities where the player is now {}, portal {:?}", there.split(';').filter(|e| !e.is_empty()).count(), there.split(';').find(|e| e.contains("Portal")));
                let back = runtime.call_with("player", &[F64(10.0), F64(70.0), F64(10.0), F64(0.0), F64(0.0), I32(0)]);
                println!("world: back to the overworld {back:?}");
                // Another Horizon world is another save of the runtime: to the mods another world (a new portal there).
                println!("world: open another world {:?}", runtime.call_with("openWorld", &[Str("world_b".into())]));
                let mut again = None;
                for _ in 0..40 {
                    let _ = runtime.call("tick");
                    let _ = runtime.call_with("items", &[Str("8,lotr:item.goldRing,0,1,12.5,70,10.5,1".into())]);
                    let _ = runtime.call_with("player", &[F64(10.0), F64(70.0), F64(10.0), F64(0.0), F64(0.0), I32(0)]);
                    std::thread::sleep(std::time::Duration::from_millis(150));
                    let list = runtime.call_with("entities", &[]).unwrap_or_default();
                    again = list.split(';').find(|e| e.contains("Portal")).map(str::to_string);
                    if again.is_some() { break; }
                }
                println!("world: a portal in the other world {again:?}");
                assert!(again.is_some(), "the other save is another world to the mods");
                println!("world: back to the first {:?}", runtime.call_with("openWorld", &[Str("horizon".into())]));
            }
        }
        println!("world: spawnpoint {:?}", runtime.call_with("spawnpoint", &[horizon_jvm_remote::wire::Value::I32(0)]));
        let _ = runtime.call_with("sound", &[Str("lotr:orc.say".into()), F64(12.0), F64(70.0), F64(12.0)]);
        let _ = runtime.call_with("tick", &[I32(1)]);
        println!("world: played sound {:?}", runtime.call_with("sounds", &[]));
        // A pig killed in the runtime: its drops are items lying in the world.
        if let Ok(pig) = runtime.call_with("spawn", &[Str("Pig".into()), F64(12.5), F64(66.0), F64(12.5)]) {
            if let Ok(id) = pig.parse::<i32>() {
        if let Ok(list) = runtime.call_with("entities", &[]) {
            for e in list.split(';').filter(|e| !e.is_empty()).take(3) {
                let id: i32 = e.split(',').next().unwrap().parse().unwrap();
                let m = runtime.call_with("model", &[I32(id)]).unwrap_or_default();
                let (tex, quads) = m.split_once('|').unwrap_or(("", ""));
                println!("world: model of {e:.30}: texture {tex}, {} frames, vertices {:?}, first {:?}", quads.split('#').count(), quads.split('#').map(|f| f.split(';').filter(|v| !v.is_empty()).count()).collect::<Vec<_>>(), quads.split(';').next());
                { let f: Vec<&str> = quads.split('#').collect(); println!("world: frames differ: {}", f.len() > 3 && f[0] != f[3]); }
                if let Some((d, p)) = tex.split_once(':') {
                    let t = runtime.call_with("texture", &[Str(d.into()), Str(p.into())]).unwrap_or_default();
                    println!("world: texture {tex}: {:?}", t.split(',').take(2).collect::<Vec<_>>());
                }
            }
        }
                for _ in 0..30 {
                    let _ = runtime.call_with("attack", &[I32(id)]);
                }
                let _ = runtime.call_with("tick", &[I32(2)]);
                println!("world: pig drops {:?}", runtime.call_with("drops", &[]));
                println!("world: pig sounds {:?}", runtime.call_with("sounds", &[]));
            }
        }
        let facts: serde_json::Value = serde_json::from_str(&content).unwrap();
        let gear: Vec<&serde_json::Value> = facts["items"].as_array().unwrap().iter().filter(|i| i["gear"].is_object()).collect();
        println!("world: {} items with gear, e.g. {:?}", gear.len(), gear.iter().take(6).map(|i| (i["id"].as_str(), i["gear"].to_string())).collect::<Vec<_>>());
        assert!(!gear.is_empty());
        // Tile data: the alloy forge's tile, saved, cleared by replacing the block and given back.
        {
            let forge_block = json["blocks"].as_array().unwrap().iter().filter_map(|b| b[1].as_str()).find(|n| n.contains("alloyForge")).map(str::to_string);
            if let Some(name) = forge_block {
                runtime.call_with("set", &[I32(40), I32(70), I32(40), Str("minecraft:stone".into()), I32(0)]).unwrap();
                runtime.call_with("set", &[I32(40), I32(70), I32(40), Str(name.clone()), I32(0)]).unwrap();
                let saved = runtime.call_with("tileData", &[I32(40), I32(70), I32(40)]).unwrap();
                println!("world: tile data of {name}: {} hex chars", saved.len());
                assert!(!saved.is_empty(), "a tile with data");
                runtime.call_with("set", &[I32(40), I32(70), I32(40), Str("minecraft:stone".into()), I32(0)]).unwrap();
                runtime.call_with("set", &[I32(40), I32(70), I32(40), Str(name.clone()), I32(0)]).unwrap();
                let back = runtime.call_with("setTileData", &[I32(40), I32(70), I32(40), Str(saved.clone())]).unwrap();
                let again = runtime.call_with("tileData", &[I32(40), I32(70), I32(40)]).unwrap();
                println!("world: tile data given back {back}, same {}", again == saved);
                assert_eq!(back, "true");
                let all = runtime.call_with("tiles", &[]).unwrap();
                println!("world: tiles {} entries, has the forge: {}", all.split(';').filter(|e| !e.is_empty()).count(), all.contains(&format!("40,70,40={saved}")));
                assert!(all.contains("40,70,40="));
            }
        }
        // A block placed by the mod's own code is oriented by where the player looks (stairs).
        {
            use horizon_jvm_remote::wire::Value::F64;
            let mut metas = Vec::new();
            for (n, yaw) in [0.0, 90.0, 180.0, 270.0].into_iter().enumerate() {
                let x = 20 + n as i32 * 4;
                runtime.call_with("set", &[I32(x), I32(69), I32(20), Str("minecraft:stone".into()), I32(0)]).unwrap();
                let r = runtime.call_with("useItem", &[I32(x), I32(69), I32(20), I32(1), Str("lotr:tile.stairsPine".into()), I32(0), I32(1), F64(0.5), F64(1.0), F64(0.5), F64(yaw), F64(0.0)]);
                for _ in 0..2 { runtime.call_with("tick", &[]).unwrap(); }
                let placed = runtime.call_with("get", &[I32(x), I32(70), I32(20)]).unwrap();
                println!("world: stairs yaw {yaw}: {r:?} -> {placed}");
                metas.push(placed);
            }
            metas.sort();
            metas.dedup();
            assert!(metas.len() >= 3, "the stairs face where the player looks: {metas:?}");
        }
        // Mobs: spawn vanilla and LOTR ones, tick, read them back, hit one.
        // The player is back in the overworld (spawns are made in the level the player is in).
        for _ in 0..3 {
            let _ = runtime.call_with("player", &[F64(10.0), F64(70.0), F64(10.0), F64(0.0), F64(0.0), I32(0)]);
            runtime.call_with("tick", &[]).unwrap();
        }
        for name in ["Pig", "Zombie", "lotr.Hobbit", "lotr.Orc", "NoSuchMob"] {
            let r = runtime.call_with("spawn", &[Str(name.into()), F64(4.5), F64(66.0), F64(4.5)]);
            println!("world: spawn {name}: {r:?}");
            assert!(r.is_ok(), "{r:?}");
        }
        for _ in 0..40 { runtime.call_with("tick", &[]).unwrap(); }
        // A bed breaks in one piece: its other half goes with the first one the mod's code is told of.
        runtime.call_with("set", &[I32(20), I32(66), I32(20), Str("lotr:tile.elvenBed".into()), I32(0)]).unwrap();
        runtime.call_with("set", &[I32(20), I32(66), I32(21), Str("lotr:tile.elvenBed".into()), I32(8)]).unwrap();
        for _ in 0..3 { runtime.call_with("tick", &[]).unwrap(); }
        println!("world: bed halves {:?} {:?}", runtime.call_with("get", &[I32(20), I32(66), I32(20)]), runtime.call_with("get", &[I32(20), I32(66), I32(21)]));
        runtime.call_with("set", &[I32(20), I32(66), I32(20), Str("minecraft:air".into()), I32(0)]).unwrap();
        for _ in 0..3 { runtime.call_with("tick", &[]).unwrap(); }
        println!("world: bed after {:?}", runtime.call_with("get", &[I32(20), I32(66), I32(21)]));
        // A hobbit gate opens when used (the player's click), on its own or beside others.
        for (gx, name) in [(30, "lotr:tile.gateHobbitGreen"), (34, "lotr:tile.gateWooden")] {
            runtime.call_with("set", &[I32(gx), I32(66), I32(30), Str("minecraft:stone".into()), I32(0)]).unwrap();
            runtime.call_with("set", &[I32(gx), I32(67), I32(30), Str(name.into()), I32(2)]).unwrap();
            for _ in 0..3 { runtime.call_with("tick", &[]).unwrap(); }
            let before = runtime.call_with("get", &[I32(gx), I32(67), I32(30)]);
            let used = runtime.call_with("use", &[I32(gx), I32(67), I32(30), I32(1)]);
            for _ in 0..3 { runtime.call_with("tick", &[]).unwrap(); }
            println!("world: gate {name} before {before:?} used {used:?} after {:?}", runtime.call_with("get", &[I32(gx), I32(67), I32(30)]));
        }
        // A spawn egg used on a block (LOTR's egg 2 is a Hobbit).
        runtime.call_with("set", &[I32(8), I32(69), I32(8), Str("minecraft:stone".into()), I32(0)]).unwrap();
        let egg = runtime.call_with("useItem", &[I32(8), I32(69), I32(8), I32(1), Str("lotr:item.spawnEgg".into()), I32(2), I32(1)]);
        println!("world: spawn egg used: {egg:?}");
        // (The list is made anew at the end of each of their ticks.)
        let mut mobs = String::new();
        for _ in 0..40 {
            runtime.call_with("tick", &[]).unwrap();
            mobs = runtime.call_with("entities", &[]).unwrap();
            if mobs.matches("lotr.Hobbit").count() >= 2 { break; }
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        println!("world: entities {mobs}");
        assert!(mobs.matches("lotr.Hobbit").count() >= 2, "the egg spawned a Hobbit: {mobs}");
        println!("world: lotr entity names {:?}", json["entities"].as_array().unwrap().iter().filter(|e| e.to_string().contains("lotr") || e.to_string().contains("LOTR")).take(8).collect::<Vec<_>>());
        assert!(mobs.contains("Pig") && mobs.contains("lotr.Hobbit"), "{mobs}");
        for id in mobs.split(';').filter(|e| e.contains("lotr.Hobbit")).filter_map(|e| e.split(',').next()?.parse::<i32>().ok()).take(1) {
            println!("world: interact {id}: {:?}", runtime.call_with("interact", &[I32(id)]));
            println!("world: say {:?} -> chat {:?}", runtime.call_with("say", &[Str("\u{a7}6Voltage 42 V".into())]), runtime.call_with("chat", &[]));
            println!("world: chat after interact: {:?}", runtime.call_with("chat", &[]));
        }
        if let Some(id) = mobs.split(';').next().and_then(|e| e.split(',').next()).and_then(|i| i.parse::<i32>().ok()) {
            println!("world: attack {id}: {:?}", runtime.call_with("attack", &[I32(id)]));
        }
        // A mod's command, run by the player: an operator's, and refused to anyone else.
        let _ = runtime.call_with("named", &[Str("Tester".into())]);
        assert!(runtime.call("commands").unwrap().split(';').any(|n| n == "alignment"), "LOTR's commands are known");
        let _ = runtime.call_with("chat", &[]);
        let mut said = |line: &str, level: i32| {
            let ran = runtime.call_with("command", &[Str(line.into()), I32(level)]);
            (ran, runtime.call_with("chat", &[]).unwrap_or_default())
        };
        let refused = said("alignment set HOBBIT 250", 0);
        let allowed = said("alignment set HOBBIT 250", 4);
        println!("world: command refused {refused:?}, allowed {allowed:?}");
        assert!(allowed.1.contains("250") && !refused.1.contains("250"), "{refused:?} {allowed:?}");
        // An item used in the air.
        let lotr_items: Vec<String> = json["items"].as_array().unwrap().iter().filter_map(|b| b[1].as_str()).filter(|n| n.starts_with("lotr:")).map(str::to_string).collect();
        for name in lotr_items.iter().filter(|n| n.contains("pouch") || n.contains("mango") || n.contains("bow")).take(3) {
            let after = runtime.call_with("rightClick", &[Str(name.clone()), I32(0), I32(2)]);
            println!("world: right click {name}: {after:?}");
            assert!(after.is_ok(), "{after:?}");
        }
        // Electrical Age: a cable placed by its item, its simulator running on the tick events.
        let items: Vec<String> = json["items"].as_array().unwrap().iter().filter_map(|b| b[1].as_str()).filter(|n| n.starts_with("Eln:")).map(str::to_string).collect();
        println!("world: eln items {}: {:?}", items.len(), &items[..items.len().min(12)]);
        if let Some(cable) = items.iter().find(|n| n.contains("SixNode") || n.contains("Cable")) {
            runtime.call_with("set", &[I32(20), I32(69), I32(22), Str("minecraft:stone".into()), I32(0)]).unwrap();
            let r = runtime.call_with("useItem", &[I32(20), I32(69), I32(22), I32(1), Str(cable.clone()), I32(2052), I32(1)]).unwrap();
            let t = runtime.call_with("tick", &[I32(40)]).unwrap();
            let subs = runtime.call_with("subItems", &[Str(cable.clone())]).unwrap();
            println!("world: eln subitems {}", &subs[..subs.len().min(1500)]);
            for (x, meta) in [(21, 192), (22, 2052), (23, 2052)] {
                runtime.call_with("set", &[I32(x), I32(69), I32(22), Str("minecraft:stone".into()), I32(0)]).unwrap();
                let r = runtime.call_with("useItem", &[I32(x), I32(69), I32(22), I32(1), Str(cable.clone()), I32(meta), I32(1)]).unwrap();
                println!("world: eln circuit part {meta} at {x}: {r}");
            }
            let t = runtime.call_with("tick", &[I32(200)]).unwrap();
            println!("world: eln circuit ticks {} chars", t.len());
            let at = runtime.call_with("get", &[I32(20), I32(70), I32(22)]).unwrap();
            let tile = runtime.call_with("tile", &[I32(20), I32(70), I32(22)]).unwrap();
            println!("world: eln {cable} placed {r}, above {at:?}, tile {tile:?}, ticks -> {t:?}");
        }
        // A block with a tile entity: LOTR's alloy forge.
        if let Some(forge) = json["blocks"].as_array().unwrap().iter().filter_map(|b| b[1].as_str()).find(|n| n.contains("alloyForge")) {
            runtime.call_with("set", &[I32(8), I32(70), I32(8), Str(forge.into()), I32(0)]).unwrap();
            let t = runtime.call_with("tile", &[I32(8), I32(70), I32(8)]).unwrap();
            println!("world: {forge} tile {t:?}");
            let t2 = runtime.call_with("tick", &[I32(20)]).unwrap();
            println!("world: forge ticked {t2:?}");
            runtime.call_with("setSlot", &[I32(3), Str("minecraft:iron_ingot".into()), I32(0), I32(7)]).unwrap();
            let inv = runtime.call_with("inventory", &[]).unwrap();
            println!("world: inventory {inv:?}");
            assert!(inv.contains("3,minecraft:iron_ingot,0,7,;"), "{inv}");
            // Its screen: right click opens a container, its slots and a click on them.
            let used = runtime.call_with("use", &[I32(8), I32(70), I32(8), I32(1)]).unwrap();
            let c = runtime.call_with("container", &[]).unwrap();
            println!("world: forge used {used}, container {}", &c[..c.len().min(500)]);
            runtime.call_with("give", &[Str("minecraft:iron_ingot".into()), I32(0), I32(5)]).unwrap();
            let c = runtime.call_with("container", &[]).unwrap();
            println!("world: with an ingot given {}", &c[c.len().saturating_sub(600)..]);
            runtime.call_with("closeContainer", &[]).unwrap();
        }
    }
    if let Some(out) = std::env::var_os("HORIZON_1710_MODS_OUT") {
        let built = horizon_jvm_remote::content1710::build(&content, &mods, std::path::Path::new(&out))
            .expect("the content mods");
        println!("content mods: {built:?}");
        assert!(built.blocks > 0 && built.items > 0, "{built:?}");
        assert!(built.forward.len() == built.blocks && built.reverse.len() >= built.blocks, "mapping");
        println!("mapping sample: {:?}", built.reverse.iter().take(3).collect::<Vec<_>>());
    }
    if mods.iter().any(|m| m.to_string_lossy().contains("LOTR")) {
        assert!(json["mods"]["lotr"].is_object(), "LOTR loaded");
        let lotr_blocks = blocks.iter().filter(|b| b[1].as_str().is_some_and(|n| n.starts_with("lotr:"))).count();
        println!("LOTR's blocks: {lotr_blocks}");
        assert!(lotr_blocks > 100, "LOTR's blocks are reported");
    }
    runtime.stop();
}
