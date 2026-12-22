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
    if let Ok(s) = r.call("bench") {
        println!("BENCH {s}");
    }
    r.stop();
}
