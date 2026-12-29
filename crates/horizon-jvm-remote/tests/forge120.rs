//! Create on 1.20.1, as a player uses it, on both loaders: with `HORIZON_FORGE120_MODS` and
//! `HORIZON_FABRIC120_MODS` each naming a folder with its jar, and the runtimes fetched and built
//! (`tools/java_bridge/fetch120.py`, `fetch120forge.py`, `build120.sh`, `build120forge.sh`).
//! Skipped without them.

use horizon_jvm_remote::Value;
use horizon_jvm_remote::boot120::{self, Fabric120, Runtime120, Side};
use horizon_jvm_remote::forge120::{Forge120, find_java, start};
use horizon_jvm_remote::mirror120::World120;
use std::path::PathBuf;
use std::sync::Arc;

const OVERWORLD: &str = "minecraft:overworld";
const PLAYER: (&str, &str) = ("11111111-2222-3333-4444-999999999999", "Forger");
const CLICK: &str = r#"{"kind":"use","off":false}"#;

/// Stone with two loose blocks of it and a motor over it.
struct Scene;
impl World120 for Scene {
    fn block_state(&self, _: &str, x: i32, y: i32, z: i32) -> Option<String> {
        Some(match (x, y, z) {
            (30 | 31, 64, 30) => "minecraft:stone".into(),
            (50, 64, 50) => "create:creative_motor[facing=west]".into(),
            (_, 63, _) => "minecraft:stone".into(),
            _ => "minecraft:air".into(),
        })
    }
}

fn fabric(game: PathBuf) -> Option<Runtime120> {
    let mods = PathBuf::from(std::env::var_os("HORIZON_FABRIC120_MODS")?);
    let install = PathBuf::from(std::env::var_os("HOME")?).join(".cache/horizon-120/1.20.1");
    let platform = install.join("horizon/platform120.jar");
    if !platform.exists() {
        eprintln!("no {} (skipping)", platform.display());
        return None;
    }
    std::fs::create_dir_all(&game).ok()?;
    let bridge = game.join("bridge120.jar");
    horizon_jvm_remote::write_bridge120(&bridge).ok()?;
    let config = Fabric120 {
        java: boot120::find_java(),
        install,
        bridge,
        game_dir: game,
        mods: Some(mods),
        platform: Some(platform),
        side: Side::Client,
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: std::time::Duration::from_secs(300),
        log: Arc::new(|line: &str| println!("{line}")),
    };
    Some(boot120::start(&config).expect("Fabric's runtime starts").0)
}

fn forge(game: PathBuf) -> Option<Runtime120> {
    let mods = PathBuf::from(std::env::var_os("HORIZON_FORGE120_MODS")?);
    let install = PathBuf::from(std::env::var_os("HOME")?).join(".cache/horizon-120/1.20.1");
    let platform = install.join("horizon/platform120-forge.jar");
    if !platform.exists() {
        eprintln!("no {} (skipping)", platform.display());
        return None;
    }
    let mods = std::fs::read_dir(mods)
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    let config = Forge120 {
        java: find_java(),
        install,
        game_dir: game,
        platform,
        mods,
        max_heap: "3G".into(),
        jvm_args: Vec::new(),
        timeout: std::time::Duration::from_secs(300),
        log: Arc::new(|line: &str| println!("{line}")),
    };
    Some(start(&config).expect("Forge's runtime starts").0)
}

fn state(pos: [f64; 3], yaw: f64, pitch: f64, held: &str) -> String {
    serde_json::json!({
        "dimension": OVERWORLD, "health": 20, "food": 20, "pos": pos, "yaw": yaw, "pitch": pitch,
        "creative": false, "spectator": false, "sneaking": false,
        "carried": {"items": held, "armor": "[]", "offhand": "[null]", "selected": 0},
    })
    .to_string()
}

#[test]
fn create_on_forge_hears_clicks_held_buttons_and_the_players_own_keys() {
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("forge120-game");
    if let Some(runtime) = forge(game) {
        hears_clicks_held_buttons_and_the_players_own_keys(runtime);
    }
}

#[test]
fn create_on_fabric_hears_clicks_held_buttons_and_the_players_own_keys() {
    let game = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("create-fabric120-game");
    if let Some(runtime) = fabric(game) {
        hears_clicks_held_buttons_and_the_players_own_keys(runtime);
    }
}

fn hears_clicks_held_buttons_and_the_players_own_keys(mut runtime: Runtime120) {
    let frame = |runtime: &mut Runtime120, state: &str| {
        runtime
            .hud_frame(&Scene, PLAYER.0, PLAYER.1, state, 427, 240)
            .unwrap()
            .0
    };
    let opened = |runtime: &mut Runtime120| runtime.call_with("openedScreens", &[]).unwrap();
    assert!(runtime.hears_input());
    // The mods' server half is there from its first tick on.
    runtime.server_tick(&Scene, OVERWORLD, 1).unwrap();

    // Super glue: the first corner is taken with nothing done, the second makes one piece of glue.
    let glue = r#"[["create:super_glue",1,0]]"#;
    let feet = [30.5, 64.0, 28.0];
    let (first, second) = (state(feet, 0.0, 14.0, glue), state(feet, -21.8, 13.0, glue));
    for (at, corner) in [(&first, "first"), (&second, "second")] {
        frame(&mut runtime, at);
        let (taken, _, _) = runtime
            .client_input(&Scene, PLAYER.0, PLAYER.1, at, CLICK)
            .unwrap();
        assert!(taken, "the {corner} corner");
    }
    let ticked = runtime.tick_entities(&Scene, OVERWORLD, &[], &[]).unwrap();
    let glued = ticked
        .entities
        .iter()
        .filter(|e| e.kind == "create:super_glue")
        .count();
    assert_eq!(glued, 1, "one click makes one");
    // The selection is drawn in the world before the last click, and the HUD's text with it.
    frame(&mut runtime, &first);
    runtime
        .client_input(&Scene, PLAYER.0, PLAYER.1, &first, CLICK)
        .unwrap();
    assert!(
        frame(&mut runtime, &second).contains(r#""op":"world""#),
        "the outline"
    );

    // The use button held on the motor's value box opens its screen.
    let motor = state([50.5, 64.0, 48.0], 0.0, 26.0, "[null]");
    frame(&mut runtime, &motor);
    opened(&mut runtime);
    runtime
        .key_press(&Scene, PLAYER.0, PLAYER.1, -101, true)
        .unwrap();
    runtime
        .client_input(&Scene, PLAYER.0, PLAYER.1, &motor, CLICK)
        .unwrap();
    for _ in 0..12 {
        frame(&mut runtime, &motor);
    }
    assert_eq!(opened(&mut runtime), PLAYER.0, "the motor's speeds");
    runtime
        .key_press(&Scene, PLAYER.0, PLAYER.1, -101, false)
        .unwrap();

    // The mods' bindings are listed for the Controls, and work on the key the player puts them on.
    let rows: Vec<serde_json::Value> =
        serde_json::from_str(&runtime.call_with("keyMappings", &[]).unwrap()).unwrap();
    let wheel = "create.keyinfo.rotate_menu";
    let row = rows
        .iter()
        .find(|r| r["name"] == wheel)
        .expect("the wrench wheel's");
    assert_eq!(row["default"], "key.keyboard.unknown");
    let held = state([50.5, 64.0, 48.0], 0.0, 26.0, r#"[["create:wrench",1,0]]"#);
    let key = r#"{"kind":"key","key":82,"down":true}"#;
    let mut wheel_opens = |runtime: &mut Runtime120| {
        frame(runtime, &held);
        opened(runtime);
        runtime
            .client_input(&Scene, PLAYER.0, PLAYER.1, &held, key)
            .unwrap();
        opened(runtime) == PLAYER.0
    };
    assert!(!wheel_opens(&mut runtime), "R is nobody's yet");
    let chosen = serde_json::json!({ wheel: "key.keyboard.r" }).to_string();
    runtime
        .call_with(
            "keysChosen",
            &[Value::Str(PLAYER.0.into()), Value::Str(chosen)],
        )
        .unwrap();
    assert!(wheel_opens(&mut runtime), "R is the wrench wheel's");
    runtime.stop();
}
