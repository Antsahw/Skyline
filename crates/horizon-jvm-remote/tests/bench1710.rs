//! What a turn of Horizon's game with the 1.7.10 mods costs, without the game: the calls its tick makes (`java_mods_1710.rs`),
//! 20 a second, in Middle-earth among `BENCH_MOBS` of LOTR's people, and what the runtime's process costs the machine.
//!   HORIZON_1710_BENCH=<folder of jars, LOTR's among them> cargo test -p horizon-jvm-remote --test bench1710 -- --nocapture
//! Says: each call's time (median, 99th, longest), how evenly their world's steps reach Horizon's ticks (`fresh`: a tick that
//! saw exactly one step of theirs; `same` none; `skipped` more than one: a mob stands, then jumps), and the threads' CPU.
use horizon_jvm_remote::forge1710::{self, Forge1710};
use horizon_jvm_remote::wire::Value::{F64, I32, Str};
use std::collections::BTreeMap;
use std::time::{Duration, Instant};

fn threads(pid: u32) -> BTreeMap<String, u64> {
    let mut out = BTreeMap::new();
    for t in std::fs::read_dir(format!("/proc/{pid}/task")).into_iter().flatten().flatten() {
        let Ok(stat) = std::fs::read_to_string(t.path().join("stat")) else { continue };
        let (Some(a), Some(b)) = (stat.find('('), stat.rfind(')')) else { continue };
        let f: Vec<&str> = stat[b + 2..].split(' ').collect();
        let ticks = f[11].parse::<u64>().unwrap_or(0) + f[12].parse::<u64>().unwrap_or(0);
        *out.entry(stat[a + 1..b].to_string()).or_default() += ticks;
    }
    out
}

#[test]
fn a_turn_among_middle_earths_people() {
    let Some(mods) = std::env::var_os("HORIZON_1710_BENCH") else {
        eprintln!("HORIZON_1710_BENCH is not set: skipped");
        return;
    };
    let number = |name: &str, or: u64| std::env::var(name).ok().and_then(|v| v.parse().ok()).unwrap_or(or);
    let (count, seconds) = (number("BENCH_MOBS", 50), number("BENCH_SECONDS", 30));
    let install = forge1710::default_install();
    let root = std::env::temp_dir().join("horizon-bench1710");
    let config = Forge1710 {
        java: forge1710::find_java(),
        platform: install.join("horizon/platform1710.jar"),
        install,
        game_dir: root.join("game"),
        mods: std::fs::read_dir(mods).unwrap().map(|e| e.unwrap().path()).collect(),
        max_heap: "3G".into(),
        jvm_args: std::env::var("BENCH_JVM").map(|a| a.split(' ').map(str::to_string).collect()).unwrap_or_default(),
        timeout: Duration::from_secs(600),
        log: std::sync::Arc::new(|l: &str| println!("{l}")),
    };
    let (mut r, _) = forge1710::start(&config).expect("the runtime");
    let pid = r.child.hello.pid as u32;
    r.call_with("openWorld", &[Str("bench".into())]).expect("a world");
    let at = r.call_with("spawnpoint", &[I32(100)]).expect("Middle-earth");
    let p: Vec<f64> = at.split(',').filter_map(|n| n.parse().ok()).collect();
    let (x, y, z) = (p[0], p[1], p[2]);
    println!("BENCH at {at}");
    if std::env::var_os("BENCH_THINGS").is_some() {
        // A banner put on the ground: where it is and what box it has, tick by tick.
        for _ in 0..200 {
            let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
            let _ = r.call_with("tick", &[I32(1)]);
            std::thread::sleep(Duration::from_millis(50));
        }
        'place: for dx in 2..12 {
            for dz in -6..6 {
                let (bx, bz) = (x.floor() as i32 + dx, z.floor() as i32 + dz);
                let mut by = 130;
                while by > 1 && r.call_with("get", &[I32(bx), I32(by), I32(bz)]).is_ok_and(|b| b.starts_with("minecraft:air")) {
                    by -= 1;
                }
                let at = r.call_with("get", &[I32(bx), I32(by), I32(bz)]);
                let used = r.call_with("useItem", &[I32(bx), I32(by), I32(bz), I32(1), Str("lotr:item.banner".into()), I32(14), I32(1)]);
                if used.as_deref().is_ok_and(|u| u != "false") {
                    println!("BENCH ground {bx},{by},{bz} {at:?} used {used:?}");
                    break 'place;
                }
            }
        }
        for n in 0..60 {
            let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
            let _ = r.call_with("tick", &[I32(1)]);
            std::thread::sleep(Duration::from_millis(50));
            let list = r.call("entities").unwrap_or_default();
            if n < 4 || n % 20 == 0 {
                println!("BENCH {n}: {:?}", list.split(';').filter(|e| e.contains("anner")).collect::<Vec<_>>());
            }
            if n == 30
                && let Some(id) = list.split(';').find(|e| e.contains("anner")).and_then(|e| e.split(',').next()?.parse::<i32>().ok())
            {
                let mut text = String::from("?");
                for _ in 0..60 {
                    text = r.call_with("modelAsk", &[I32(id)]).unwrap_or_default();
                    if text != "?" {
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(50));
                }
                for layer in text.split('\u{1e}').filter_map(|l| l.split_once('|')) {
                    let ys: Vec<f32> = layer.1.split([';', '#']).filter_map(|v| v.split(',').nth(1)?.parse().ok()).collect();
                    println!("BENCH layer {} y {:?} to {:?}", layer.0, ys.iter().copied().reduce(f32::min), ys.iter().copied().reduce(f32::max));
                }
            }
        }
        return;
    }
    if std::env::var_os("BENCH_STAND").is_some() {
        // LOTR's armour stand, with armour put on it by its container: what its look is drawn with, before and after.
        let step = |r: &mut forge1710::Runtime1710, n: usize| {
            for _ in 0..n {
                let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
                let _ = r.call_with("tick", &[I32(1)]);
                std::thread::sleep(Duration::from_millis(50));
            }
        };
        println!("BENCH join {:?}", r.call_with("async", &[Str("join".into())]));
        step(&mut r, 500);
        println!("BENCH joined {:?}", r.call("joined"));
        let mut stand = None;
        'place: for dx in 2..5 {
            for dz in -4..4 {
                let (bx, bz) = (x.floor() as i32 + dx, z.floor() as i32 + dz);
                let mut by = 130;
                while by > 1 && r.call_with("get", &[I32(bx), I32(by), I32(bz)]).is_ok_and(|b| b.starts_with("minecraft:air")) {
                    by -= 1;
                }
                let used = r.call_with("useItem", &[I32(bx), I32(by), I32(bz), I32(1), Str("lotr:item.armorStand".into()), I32(0), I32(1)]);
                if used.as_deref().is_ok_and(|u| u != "false") {
                    println!("BENCH stand on {bx},{by},{bz} used {used:?}");
                    stand = (by..by + 3).find(|y| r.call_with("get", &[I32(bx), I32(*y), I32(bz)]).is_ok_and(|b| b.contains("armorStand"))).map(|y| (bx, y, bz));
                    break 'place;
                }
            }
        }
        let (bx, by, bz) = stand.expect("a stand");
        let look = |r: &mut forge1710::Runtime1710, when: &str| {
            let list = r.call("entities").unwrap_or_default();
            for id in list.split(';').filter(|e| e.contains("horizon.tile")).filter_map(|e| e.split(',').next()?.parse::<i32>().ok()) {
                let text = r.call_with("modelAsk", &[I32(id)]).unwrap_or_default();
                let layers: Vec<String> = text.split('\u{1e}').map(|l| format!("{} ({} chars)", l.split('|').next().unwrap_or(""), l.len())).collect();
                println!("BENCH {when}: {id} {layers:?}");
            }
        };
        step(&mut r, 60);
        look(&mut r, "bare");
        for (slot, item) in ["helmetGondor", "bodyGondor", "legsGondor", "bootsGondor"].iter().enumerate() {
            println!("BENCH set {:?}", r.call_with("setSlot", &[I32(slot as i32), Str(format!("lotr:item.{item}")), I32(0), I32(1)]));
        }
        println!("BENCH use {:?}", r.call_with("use", &[I32(bx), I32(by), I32(bz), I32(3), F64(0.5), F64(0.5), F64(0.5)]));
        println!("BENCH container {:?}", r.call("container"));
        for slot in 0..45 {
            let _ = r.call_with("click", &[I32(slot), I32(0), I32(1)]);
        }
        println!("BENCH container {:?}", r.call("container"));
        step(&mut r, 60);
        look(&mut r, "armoured");
        let data = r.call_with("tileData", &[I32(bx), I32(by), I32(bz)]).unwrap_or_default();
        // Taken off again, and given back as Horizon gives a saved block its data.
        for slot in 0..4 {
            let _ = r.call_with("click", &[I32(slot), I32(0), I32(1)]);
        }
        step(&mut r, 60);
        look(&mut r, "taken off");
        println!("BENCH back {:?}", r.call_with("setTileData", &[I32(bx), I32(by), I32(bz), Str(data)]));
        step(&mut r, 60);
        look(&mut r, "given back");
        return;
    }
    if std::env::var_os("BENCH_CHUNKS").is_some() {
        // New land of Middle-earth asked for as Horizon's workers ask (eight at a time, nearest first), at twenty ticks a second.
        let radius = number("BENCH_RADIUS", 8) as i32;
        let settle = Instant::now();
        while settle.elapsed() < Duration::from_secs(number("BENCH_SETTLE", 25)) {
            let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
            let _ = r.call_with("tick", &[I32(1)]);
            std::thread::sleep(Duration::from_millis(50));
        }
        let (ox, oz) = ((x.floor() as i32 >> 4) + 40, z.floor() as i32 >> 4);
        let mut wanted: Vec<(i32, i32)> = (-radius..=radius).flat_map(|a| (-radius..=radius).map(move |b| (a, b))).collect();
        wanted.sort_by_key(|(a, b)| a * a + b * b);
        let total = wanted.len();
        let mut wanted = wanted.into_iter();
        let mut asking: Vec<(i32, i32)> = wanted.by_ref().take(8).collect();
        let (before, begun, mut ticked, mut done, mut sum) = (threads(pid), Instant::now(), Instant::now(), 0, 0u64);
        let mut answers = BTreeMap::new();
        let mut told: BTreeMap<String, String> = BTreeMap::new();
        let hear = |r: &mut forge1710::Runtime1710, told: &mut BTreeMap<String, String>| {
            for entry in r.call("changes").unwrap_or_default().split(';') {
                if let Some((at, now)) = entry.split_once('=') {
                    told.insert(at.to_string(), now.to_string());
                }
            }
        };
        while !asking.is_empty() && begun.elapsed() < Duration::from_secs(400) {
            if ticked.elapsed() >= Duration::from_millis(50) {
                ticked = Instant::now();
                hear(&mut r, &mut told);
                let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
                let _ = r.call_with("tick", &[I32(1)]);
            }
            asking.retain(|(a, b)| match r.call_with("chunkAsk", &[I32(100), I32(ox + a), I32(oz + b)]) {
                Ok(text) if text == "?" => true,
                Ok(text) => {
                    done += 1;
                    sum += text.len() as u64;
                    answers.insert((*a, *b), text);
                    false
                }
                Err(e) => panic!("{e}"),
            });
            asking.extend(wanted.by_ref().take(8 - asking.len()));
            std::thread::sleep(Duration::from_millis(10));
        }
        let took = begun.elapsed().as_secs_f64();
        // What Horizon has (each chunk as it was handed over, and the changes told since) against what is there now.
        let blocks = |text: &str| -> Vec<String> {
            let (palette, columns) = text.split_once('#').unwrap_or_default();
            let palette: Vec<&str> = palette.split(';').collect();
            columns.split('|').flat_map(|c| c.split(',')).filter_map(|run| run.split_once(':')).flat_map(|(i, n)| {
                std::iter::repeat_n(palette[i.parse::<usize>().unwrap()].to_string(), n.parse().unwrap())
            }).collect()
        };
        for _ in 0..40 {
            let _ = r.call_with("tick", &[I32(1)]);
            std::thread::sleep(Duration::from_millis(50));
            hear(&mut r, &mut told);
        }
        let (mut later, mut missed, mut kinds) = (0, 0, BTreeMap::<String, u32>::new());
        for ((a, b), first) in &answers {
            let now = r.call_with("chunk", &[I32(100), I32(ox + a), I32(oz + b)]).unwrap_or_default();
            hear(&mut r, &mut told);
            for (i, (was, is)) in blocks(first).iter().zip(blocks(&now)).enumerate() {
                if *was == is {
                    continue;
                }
                later += 1;
                let at = format!("100:{},{},{}", (ox + a) * 16 + (i / 4096) as i32, i % 256, (oz + b) * 16 + (i / 256 % 16) as i32);
                if told.get(&at) != Some(&is) {
                    missed += 1;
                    *kinds.entry(format!("{was} -> {is}")).or_default() += 1;
                }
            }
        }
        let mut kinds: Vec<_> = kinds.into_iter().collect();
        kinds.sort_by_key(|k| std::cmp::Reverse(k.1));
        println!("BENCH {later} blocks changed after their chunk was handed over, {missed} of them never told: {:?}", &kinds[..kinds.len().min(8)]);
        println!("BENCH roads {:?}", r.call_with("roadsCheck", &[I32(20000)]));
        println!("BENCH {done} of {total} chunks in {took:.1} s: {:.1} a second; {} KB each", f64::from(done) / took, sum / 1024 / done.max(1) as u64);
        let mut used: Vec<(f64, String)> =
            threads(pid).iter().map(|(k, v)| ((v - before.get(k).copied().unwrap_or(0).min(*v)) as f64 / took, k.clone())).collect();
        used.sort_by(|a, b| b.0.total_cmp(&a.0));
        for (share, name) in used.iter().take(8) {
            println!("BENCH   {share:5.1}%  {name}");
        }
        // Left alone for a while: what is not near the player goes, and comes back as it was when asked for again.
        for n in 0..number("BENCH_LEAVE", 0) * 20 {
            let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
            let _ = r.call_with("tick", &[I32(1)]);
            std::thread::sleep(Duration::from_millis(50));
            if n % 200 == 0 {
                println!("BENCH loaded after {} s: {:?}", n / 20, r.call("chunksLoaded"));
            }
        }
        if let Some(file) = std::env::var_os("BENCH_LAND") {
            let text: String = answers.iter().map(|((a, b), t)| format!("{a},{b} {t}\n")).collect();
            std::fs::write(file, text).unwrap();
        }
        r.stop();
        return;
    }
    if std::env::var_os("BENCH_ARRIVE").is_some() {
        // Entering Middle-earth, twenty ticks a second: how long a call that waits for their server thread waits.
        let begun = Instant::now();
        let (mut waited, mut worst) = (Vec::new(), Vec::new());
        while begun.elapsed() < Duration::from_secs(seconds) {
            let turn = Instant::now();
            let _ = r.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
            let _ = r.call_with("tick", &[I32(1)]);
            let asked = Instant::now();
            let _ = r.call_with("get", &[I32(x as i32), I32(y as i32 - 1), I32(z as i32)]);
            let took = asked.elapsed().as_secs_f64() * 1e3;
            waited.push(took);
            if took > 200.0 {
                worst.push(format!("{:.1} s in: {:.0} ms", begun.elapsed().as_secs_f64(), took));
            }
            std::thread::sleep(Duration::from_millis(50).saturating_sub(turn.elapsed()));
        }
        waited.sort_by(f64::total_cmp);
        println!("BENCH arrive: {} ticks, waits p50 {:.1} p99 {:.1} max {:.0} ms; {worst:?}", waited.len(), waited[waited.len() / 2], waited[waited.len() * 99 / 100], waited[waited.len() - 1]);
        return;
    }
    let _ = r.call_with("player", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
    for i in 0..30 {
        std::thread::sleep(Duration::from_millis(500));
        let _ = r.call_with("player", &[F64(x), F64(y), F64(z), F64(0.0), F64(0.0), I32(100), I32(1)]);
        let _ = r.call_with("tick", &[I32(1)]);
        if i == 10 {
            println!("BENCH join {:?}", r.call_with("async", &[Str("join".into())]));
        }
    }
    const KINDS: [&str; 6] = ["Hobbit", "GondorSoldier", "MordorOrc", "RohanMan", "DwarfWarrior", "ShirePony"];
    let mut made = 0;
    for i in 0..count {
        let (a, d) = (i as f64 * 2.4, 6.0 + (i % 20) as f64);
        let kind = format!("lotr.{}", KINDS[i as usize % KINDS.len()]);
        made += usize::from(r.call_with("spawn", &[Str(kind), F64(x + a.cos() * d), F64(y + 1.0), F64(z + a.sin() * d)]).is_ok_and(|s| !s.is_empty()));
    }
    println!("BENCH draws on {:?}", r.call("gpu"));
    println!("BENCH {made} of {count} spawned; joined {:?}", r.call("joined").map(|s| s.chars().take(60).collect::<String>()));
    // What its people are drawn with: quads each, and whether every one has its other face right after it.
    let ids: Vec<i32> = r
        .call("entities")
        .unwrap_or_default()
        .split(';')
        .filter_map(|e| e.split(',').next()?.parse().ok())
        .take(40)
        .collect();
    let (mut models, mut quads, mut paired) = (0, 0, 0);
    for id in ids {
        let mut text = String::from("?");
        for _ in 0..100 {
            text = r.call_with("modelAsk", &[I32(id)]).unwrap_or_default();
            if text != "?" {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        for layer in text.split('\u{1e}').filter_map(|l| l.split_once('|')) {
            for frame in layer.1.split('#').take(1) {
                let v: Vec<Vec<f32>> =
                    frame.split(';').filter(|v| !v.is_empty()).map(|v| v.split(',').filter_map(|n| n.parse().ok()).collect()).collect();
                quads += v.len() / 4;
                paired += v
                    .chunks_exact(8)
                    .filter(|q| (0..4).all(|i| q[i][..5] == q[7 - i][..5] && (5..8).all(|n| q[i][n] == -q[7 - i][n])))
                    .count()
                    * 2;
            }
        }
        models += usize::from(text.len() > 1);
    }
    println!("BENCH {models} models, {quads} quads, {paired} of them in pairs");
    let mut calls: BTreeMap<&str, Vec<f64>> = BTreeMap::new();
    let mut turns = Vec::new();
    let (mut fresh, mut same) = (0, 0);
    let mut last = String::new();
    let mut gaps = Vec::new();
    let mut changed_at = Instant::now();
    let warm = number("BENCH_WARM", 20) * 20;
    let mut before = threads(pid);
    let mut began = Instant::now();
    let mut due = Instant::now();
    let mut entities = 0;
    for n in 0..warm + seconds * 20 {
        if n == warm {
            calls.clear();
            turns.clear();
            gaps.clear();
            (fresh, same) = (0, 0);
            before = threads(pid);
            began = Instant::now();
        }
        let turn = Instant::now();
        let mut call = |name: &'static str, args: &[horizon_jvm_remote::wire::Value]| {
            let t = Instant::now();
            let out = r.call_with(name, args).unwrap_or_default();
            calls.entry(name).or_default().push(t.elapsed().as_secs_f64() * 1000.0);
            out
        };
        let yaw = (n % 360) as f64;
        if n % 5 == 2 {
            call("playerLater", &[F64(x), F64(y), F64(z), F64(yaw), F64(0.0), I32(100), I32(1)]);
        } else {
            call("look", &[F64(x), F64(y), F64(z), F64(yaw), F64(0.0)]);
        }
        let list = call("entities", &[]);
        entities = list.matches(';').count();
        // Their places only (what a step of theirs moves).
        if list == last {
            same += 1;
        } else {
            fresh += 1;
            gaps.push(changed_at.elapsed().as_secs_f64() * 1000.0);
            changed_at = Instant::now();
        }
        last = list;
        if n % 10 == 4 { call("travel", &[]); }
        if n % 5 == 1 { call("chat", &[]); }
        if n % 10 == 3 { call("drops", &[]); }
        call("hudLatest", &[]);
        if n % 5 == 4 { call("changes", &[]); }
        call("tick", &[I32(1)]);
        turns.push(turn.elapsed().as_secs_f64() * 1000.0);
        due += Duration::from_millis(50);
        std::thread::sleep(due.saturating_duration_since(Instant::now()));
    }
    let took = began.elapsed().as_secs_f64();
    let after = threads(pid);
    let line = |name: &str, v: &mut Vec<f64>| {
        v.sort_by(f64::total_cmp);
        let q = |p: f64| v[((v.len() - 1) as f64 * p) as usize];
        println!("BENCH {name:12} n {:5}  p50 {:7.2}  p90 {:7.2}  p99 {:7.2}  max {:7.2} ms", v.len(), q(0.5), q(0.9), q(0.99), q(1.0));
    };
    println!("BENCH {entities} entities; ticks that saw a step {fresh}, none {same}");
    line("whole turn", &mut turns);
    line("step gap", &mut gaps);
    for (name, v) in &mut calls {
        line(name, v);
    }
    let mut used: Vec<(f64, String)> = after
        .iter()
        .map(|(k, v)| ((v - before.get(k).copied().unwrap_or(0).min(*v)) as f64 / took, k.clone()))
        .collect();
    used.sort_by(|a, b| b.0.total_cmp(&a.0));
    println!("BENCH the process: {:.0}% of a core", used.iter().map(|u| u.0).sum::<f64>());
    for (share, name) in used.iter().take(10) {
        println!("BENCH   {share:5.1}%  {name}");
    }
    let status = std::fs::read_to_string(format!("/proc/{pid}/smaps_rollup")).unwrap_or_default();
    println!("BENCH memory {:?}", status.lines().filter(|l| l.starts_with("Pss:") || l.starts_with("Rss:")).collect::<Vec<_>>());
    if let Ok(s) = r.call("bench") {
        println!("BENCH {s}");
    }
    r.stop();
}
