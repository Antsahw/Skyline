// game-module-cfg: feature = "java-mods-1710"
//! Forge 1.7.10 mods (docs/java-bridge-1710.md, phase 2 and 3): when `mods-java-1.7.10/` beside
//! `options.txt` holds jars, their blocks, items and recipes become content mods the game loads like
//! any other. The jars run unmodified in a JVM of their own (horizon-jvm-remote's `forge1710`),
//! which says what they register (`content1710`); the result is cached under the jars' stamp, and
//! the JVM is stopped once it is made.
//!
//! Needs, on this machine, `fetch1710.py`'s folder (`HORIZON_1710_CACHE`, default
//! `~/.cache/horizon-1710`) and `build1710.sh`'s platform jar in it. Without them the game says
//! which command to run and starts without the 1.7.10 mods.
//!
//! Not yet: their code running in Horizon's world (the world mirror, phase 3's second half), shapes
//! beyond full cubes (phase 4), screens (phase 5).

use horizon_jvm_remote::{content1710, forge1710};
use horizon_world::registry::BlockStateId;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

#[path = "java_mods_1710/sent.rs"]
pub(in crate::game) mod sent;
#[path = "java_mods_1710/commands.rs"]
mod commands;
#[path = "java_mods_1710/machines.rs"]
pub(in crate::game) mod machines;
#[path = "java_mods_1710/told.rs"]
pub(in crate::game) mod told;

/// The running Forge 1.7.10 with the mods' world (once it is up).
static RUNTIME: Mutex<Option<forge1710::Runtime1710>> = Mutex::new(None);


/// The blocks mapped between Horizon's states and 1.7.10's `registry name|metadata`.
static MAPPING: Mutex<Option<content1710::Mapping>> = Mutex::new(None);

/// Horizon's states of the mods' blocks, as the registry has them (made on the first tick).
struct Link {
    /// Horizon's state to the 1.7.10 block and metadata.
    to_runtime: HashMap<BlockStateId, (String, i64)>,
    /// `registry name|metadata` to Horizon's state.
    to_horizon: HashMap<String, BlockStateId>,
    /// The name of a block of theirs here to the 1.7.10 block and metadata.
    by_name: HashMap<String, (String, i64)>,
    /// The metadata each state stands for, `,`-joined, where that is more than one.
    alike: HashMap<BlockStateId, String>,
    air: BlockStateId,
}
static LINK: Mutex<Option<Link>> = Mutex::new(None);

/// The chunks their generators have run for in this world (read from the world folder's file on first use).
static GENERATED: Mutex<Option<std::collections::HashSet<(i32, i32)>>> = Mutex::new(None);

/// The mods' tile entities' data (chest contents, machines) by position, as the runtime saved it (hex NBT);
/// kept in the world folder's `horizon_1710_tiles.txt` and given back when the block is put in the
/// runtime again.
static TILES: Mutex<Option<HashMap<[i32; 3], String>>> = Mutex::new(None);
/// The runtime's vanilla creatures already made Horizon's own (by their ids there).
static NATIVE: std::sync::LazyLock<Mutex<std::collections::HashSet<i32>>> = std::sync::LazyLock::new(Default::default);
/// Positions where the runtime has a stone standing in for one of Horizon's solid blocks (so its mobs stand on the ground).
static GROUND: std::sync::LazyLock<Mutex<std::collections::HashMap<[i32; 3], u8>>> = std::sync::LazyLock::new(Default::default);
/// The runtime's mob id to the Horizon mob standing in for it.
/// A mob's own model: its texture (the name it was stored under as an image) and its quads, `x, y, z, u, v, nx, ny, nz`
/// per vertex in render space (facing south, feet at 0).
struct MobModel {
    /// One layer a texture the renderer drew with (a ring and its writing): the sprite and its frames, frame 0 at rest,
    /// then the frames of a walk's stride.
    layers: Vec<(String, Vec<Vec<[f32; 9]>>)>,
    /// How far it reaches from its upright axis, and its lowest and highest point: what it fills however it is turned.
    reach: f32,
    low: f32,
    high: f32,
    /// Every quad is followed by its other face (as the runtime writes them): only the one toward the eye is drawn.
    paired: bool,
    /// For a posed (living) model: by layer, the vertices that turn with the head; and the upright
    /// axis they turn about (x, z). Empty when nothing was seen to turn.
    head: Vec<Vec<bool>>,
    neck: [f32; 2],
    /// Per layer, the height above which a quad is a mark floating over the model.
    over: Vec<f32>,
}

/// The frames of a living mob's model (`World1710.drawnModel`): rest, a stride, the head turned a
/// quarter, an arm swing.
const POSED_FRAMES: usize = 13;
const STRIDE_FRAMES: usize = 8;
const HEAD_PROBE: usize = 9;
const SWING_FRAME: usize = 10;
const SWING_FRAMES: usize = 3;
/// How long an arm swing is shown, in ticks.
const SWING_TICKS: i64 = 6;

/// What turns with the head: the vertices that moved between rest and the head turned a quarter
/// (yaw +90, which is `rotation_y(-90)` here), and the axis that turn fits. Nothing when the moved
/// ones don't agree on one axis (the renderer did something else).
fn head_of(layers: &[(String, Vec<Vec<[f32; 9]>>)]) -> (Vec<Vec<bool>>, [f32; 2]) {
    let mut head = Vec::with_capacity(layers.len());
    let (mut count, mut sum, mut low, mut high) = (0usize, [0f32; 2], [f32::MAX; 2], [f32::MIN; 2]);
    for (_, frames) in layers {
        let mut turns = Vec::new();
        if frames.len() == POSED_FRAMES && frames[0].len() == frames[HEAD_PROBE].len() {
            for (a, b) in frames[0].iter().zip(&frames[HEAD_PROBE]) {
                let moved = (0..3).any(|i| (a[i] - b[i]).abs() > 0.005);
                turns.push(moved);
                if moved {
                    // b - c = (-(a.z - c.z), a.x - c.x), solved for c.
                    let c = [(b[0] + a[2] - b[2] + a[0]) / 2.0, (b[0] + a[2] + b[2] - a[0]) / 2.0];
                    count += 1;
                    for i in 0..2 {
                        sum[i] += c[i];
                        low[i] = low[i].min(c[i]);
                        high[i] = high[i].max(c[i]);
                    }
                }
            }
        }
        head.push(turns);
    }
    if count == 0 || (0..2).any(|i| high[i] - low[i] > 0.05) {
        return (Vec::new(), [0.0; 2]);
    }
    (head, [sum[0] / count as f32, sum[1] / count as f32])
}

impl MobModel {
    fn new(layers: Vec<(String, Vec<Vec<[f32; 9]>>)>) -> Self {
        let frames = || layers.iter().flat_map(|(_, frames)| frames);
        let (mut reach, mut low, mut high) = (0f32, f32::MAX, f32::MIN);
        for v in frames().flatten() {
            reach = reach.max(v[0].hypot(v[2]));
            low = low.min(v[1]);
            high = high.max(v[1]);
        }
        let paired = frames().all(|f| {
            f.len() % 8 == 0 && f.chunks_exact(8).all(|q| (0..4).all(|i| q[i][..5] == q[7 - i][..5] && (5..8).all(|n| q[i][n] == -q[7 - i][n])))
        });
        let (head, neck) = head_of(&layers);
        // What floats well over the rest of the model (a quest offer's mark) starts above the top of the other layers.
        let tops: Vec<f32> = layers.iter().map(|(_, f)| f.first().into_iter().flatten().fold(f32::MIN, |t, v| t.max(v[1]))).collect();
        let over = (0..tops.len())
            .map(|i| tops.iter().enumerate().filter(|(j, _)| *j != i).fold(f32::MIN, |t, (_, y)| t.max(*y)))
            .map(|others| if others == f32::MIN { f32::MAX } else { others + 0.4 })
            .collect();
        Self { layers, reach, low, high, paired, head, neck, over }
    }
}

/// A model's vertex as the runtime writes it (`x,y,z,u,v,nx,ny,nz[,abgr]`): the colour it was
/// drawn in kept by its bits, white when it says none.
fn model_vertex(text: &str) -> Option<[f32; 9]> {
    let mut parts = text.split(',');
    let mut v = [0f32; 9];
    for value in &mut v[..8] {
        *value = parts.next()?.parse().ok()?;
    }
    v[8] = f32::from_bits(parts.next().map_or(Some(u32::MAX), |c| c.parse().ok())?);
    Some(v)
}

/// A potion effect of 1.7.10's (`id:ticks:amplifier`) as Horizon's: vanilla's ids 1 to 23. A
/// mod's own potions have none here.
fn their_effect(text: &str) -> Option<(&'static str, i32, i32)> {
    const NAMES: [&str; 23] = [
        "speed", "slowness", "haste", "mining_fatigue", "strength", "instant_health", "instant_damage", "jump_boost",
        "nausea", "regeneration", "resistance", "fire_resistance", "water_breathing", "invisibility", "blindness",
        "night_vision", "hunger", "weakness", "poison", "wither", "health_boost", "absorption", "saturation",
    ];
    let mut parts = text.split(':').map(|p| p.parse::<i32>().ok());
    let (id, ticks, amplifier) = (parts.next()??, parts.next()??, parts.next()??);
    Some((NAMES.get(usize::try_from(id - 1).ok()?)?, ticks, amplifier))
}

/// How a model stands this frame.
#[derive(Clone, Copy, Default)]
struct Pose {
    moving: bool,
    /// Ticks into an arm swing.
    swung: Option<i64>,
    /// The head's yaw off the body's, in degrees.
    head: f32,
}

/// `colour` shaded by `tint`, both ABGR.
fn shade(colour: u32, tint: u32) -> u32 {
    let mut out = 0;
    for shift in [0, 8, 16, 24] {
        out |= (((colour >> shift) & 0xFF) * ((tint >> shift) & 0xFF) / 255) << shift;
    }
    out
}

/// The textures of the models read (`name`, `width`, `height`, `rgba` as base64), for each game to store as it draws.
static IMAGES: Mutex<Vec<serde_json::Value>> = Mutex::new(Vec::new());
/// The textures of their models in `IMAGES`, by sprite: each read from the runtime once.
static STORED: std::sync::LazyLock<Mutex<std::collections::HashSet<String>>> = std::sync::LazyLock::new(Default::default);

/// The models by what the mob is called (none: its renderer or texture could not be read), and which stand-in wears which.
static MODELS: std::sync::LazyLock<Mutex<HashMap<String, Option<Arc<MobModel>>>>> = std::sync::LazyLock::new(Default::default);
/// What the runtime has Horizon show in the world that is no entity (a block a mod's own code draws, a notice floating over a
/// kill), by its number there: drawn where it is, nothing standing in for it.
static SPIN_FROM: std::sync::LazyLock<std::time::Instant> = std::sync::LazyLock::new(std::time::Instant::now);
static SHOWN: std::sync::LazyLock<Mutex<HashMap<i32, ShownThing>>> = std::sync::LazyLock::new(Default::default);

struct ShownThing {
    /** Turned about where it stands, all the time (a spawner's creature). */
    spin: bool,
    at: glam::DVec3,
    yaw: f32,
    /// Its pitch when its model was last asked for: the runtime turns it when the look changed.
    pitch: f64,
    model: Option<Arc<MobModel>>,
}

/// By stand-in: whether its mob was swinging its arm when last told, and when that swing began.
static SWINGS: std::sync::LazyLock<Mutex<HashMap<u32, (bool, i64)>>> = std::sync::LazyLock::new(Default::default);
static WEARING: std::sync::LazyLock<Mutex<HashMap<u32, Arc<MobModel>>>> = std::sync::LazyLock::new(Default::default);
/// The Horizon world the runtime plays the save of (`openWorld`); none after a restart, so it is opened again.
static OPENED: Mutex<Option<PathBuf>> = Mutex::new(None);
/// Whether the mods' client (their HUD and screens) is in the world the runtime plays, and when it was last asked to join.
static JOINED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
static JOIN_ASKED: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(i64::MIN);
/// How the runtime is started (the jars, the install), for a restart after it crashed.
static START: std::sync::OnceLock<fn() -> forge1710::Forge1710> = std::sync::OnceLock::new();
/// Restarts after a crash: how many, and when the last one began.
static RESTARTS: Mutex<(u32, Option<std::time::Instant>)> = Mutex::new((0, None));
/// A mod screen the window closed while the runtime was busy: its own close waits for the next turn.
static CLOSE_PENDING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// What the player wears, as the runtime's items (`name|meta`, boots first as 1.7.10 keeps armour; empty for none):
/// told on each turn, for a hit to be put to the mods' armour (`hurt_player`).
static ARMOR: Mutex<Vec<String>> = Mutex::new(Vec::new());
/// The main-hand slot whose item is in use in the runtime (a bow drawn) and the tick of the last use the client sent.
static USING: Mutex<Option<(usize, i64)>> = Mutex::new(None);
/// Horizon's other players for the next turn (`others`): `uuid,name,dim,x,y,z,yaw,pitch;...`.
static OTHERS: Mutex<Option<String>> = Mutex::new(None);
/// The name of the player whose turn it is, which their runtime's player goes by.
static PLAYER_NAME: Mutex<String> = Mutex::new(String::new());
/// Blows their mobs struck the other players' ghosts, by player, not yet taken here.
static PLAYER_HURTS: Mutex<Vec<(u128, f32)>> = Mutex::new(Vec::new());
/// The look each stand-in's model was read for (`lookOf`: the mob's own skin, what it wears and holds).
static LOOKS: std::sync::LazyLock<Mutex<HashMap<u32, String>>> = std::sync::LazyLock::new(Default::default);

/// The mods' world's vanilla creatures this Horizon world has made its own (their lasting ids), kept beside its save.
static TAKEN: Mutex<Option<(PathBuf, std::collections::HashSet<String>)>> = Mutex::new(None);
const TAKEN_FILE: &str = "java1710-taken.txt";

/// Whether the creature `own` of the world at `root` was taken before.
fn taken(root: &Path, own: &str) -> bool {
    let mut all = TAKEN.lock().unwrap_or_else(|e| e.into_inner());
    if all.as_ref().is_none_or(|(of, _)| of != root) {
        let text = std::fs::read_to_string(root.join(TAKEN_FILE)).unwrap_or_default();
        *all = Some((root.to_path_buf(), text.lines().map(str::to_string).collect()));
    }
    all.as_ref().is_some_and(|(_, ids)| ids.contains(own))
}

/// Notes `own` taken (after [`taken`], which reads the file).
fn take(root: &Path, own: &str) {
    use std::io::Write;
    let mut all = TAKEN.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((of, ids)) = all.as_mut()
        && of == root
        && !own.is_empty()
        && ids.insert(own.to_string())
        && let Ok(mut file) = std::fs::OpenOptions::new().create(true).append(true).open(root.join(TAKEN_FILE))
    {
        let _ = writeln!(file, "{own}");
    }
}

static PROXIES: std::sync::LazyLock<Mutex<HashMap<i32, u32>>> = std::sync::LazyLock::new(Default::default);
/// How large each is there (by Horizon's mob), and a thing's own box from its position with whether the crosshair meets it:
/// the player's game has its own copy of the stand-in, which knows only the stand-in's kind (`own_size`).
static SIZES: std::sync::LazyLock<Mutex<HashMap<u32, OwnSize>>> = std::sync::LazyLock::new(Default::default);

#[derive(Clone, Copy)]
struct OwnSize {
    width: f32,
    height: f32,
    thing: Option<([[f64; 3]; 2], bool)>,
}

/// Gives a stand-in the size its mob or thing has in the mods' world.
pub(in crate::game) fn own_size(m: &mut horizon_client::mobs::Mob) {
    let sizes = SIZES.lock().unwrap_or_else(|e| e.into_inner());
    let Some(own) = sizes.get(&m.id) else {
        return;
    };
    if own.width > 0.05 && own.height > 0.05 {
        let size = [own.width, own.height, own.height * 0.9];
        m.size_answer = Some(crate::pose::SizeAnswer { pose: m.pose(), vanilla: m.vanilla_dims(), size: Some(size) });
    }
    if let Some((own_box, met)) = own.thing {
        m.own_box = Some(own_box);
        // As a spectator: there, and passed by the crosshair.
        m.extra.spectator = !met;
    }
}

/** The stand-ins of things that are not living (a banner, a portal): Horizon's mob id to the runtime's entity id. */
static THINGS: std::sync::LazyLock<Mutex<HashMap<u32, i32>>> = std::sync::LazyLock::new(Default::default);
/// The mods' blocks the runtime's world has been told of, by position.
/// Blocks Horizon's players broke since the last turn. In a dimension of theirs (Middle-earth) the terrain is the
/// runtime's: Horizon tells it only of what its players did, never what its own copy lacks (which may be a tree the
/// runtime grew that has not reached Horizon yet: taking that away took trees away, log by log).
static BROKEN: std::sync::LazyLock<Mutex<std::collections::HashSet<[i32; 3]>>> = std::sync::LazyLock::new(Default::default);

/// The egg of a mod's own that spawns the mobs of type `kind`.
pub(crate) fn egg_of(kind: &str) -> Option<String> {
    MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref()?.eggs.get(kind).cloned()
}

/// A player broke the block at `pos` (`Game::break_block`).
pub(crate) fn broken(pos: [i32; 3]) {
    let mut b = BROKEN.lock().unwrap_or_else(|e| e.into_inner());
    if b.len() < 4096 {
        b.insert(pos);
    }
}

/// What commands put where (`/fill`, `/setblock`), for the mods' own dimensions, whose terrain the runtime has.
static COMMANDED: Mutex<std::collections::VecDeque<([i32; 3], u32)>> = Mutex::new(std::collections::VecDeque::new());

/// A command put `state` at `pos` (`Game::place_state_command`).
pub(crate) fn placed(pos: [i32; 3], state: u32) {
    let mut all = COMMANDED.lock().unwrap_or_else(|e| e.into_inner());
    if all.len() < 100_000 {
        all.push_back((pos, state));
    }
}

/// The data a command summoned a mob with, by the mob's id, until its own is made of it (`java1710_summoned`).
static SUMMONED_WITH: Mutex<Vec<(u32, String)>> = Mutex::new(Vec::new());

/// Mob `id` was just summoned with `nbt` (`Game::summon_with_nbt`): one of the mods' own is made with it.
pub(crate) fn summoned_with(id: u32, nbt: &str) {
    SUMMONED_WITH.lock().unwrap_or_else(|e| e.into_inner()).push((id, nbt.to_owned()));
}

/// The blocks of theirs Horizon has, by place (a map: the scan near the player asks of thousands of places a time).
static KNOWN: std::sync::LazyLock<Mutex<HashMap<[i32; 3], BlockStateId>>> = std::sync::LazyLock::new(Default::default);

/// The folder of the 1.7.10 mods, beside `options.txt`.
pub(in crate::game) const DIR: &str = "mods-java-1.7.10";

fn jars(dir: &Path) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    out.sort();
    if !out.is_empty() {
        super::java_mods_120::owner::require();
    }
    out
}

/// An operation of their client's screen as Horizon draws it: an item (theirs by name, damage and count) as this
/// game's own stack; an item they have no stack here for is left out.
fn java1710_screen_op(mut o: serde_json::Value) -> Option<serde_json::Value> {
    let kind = o.get("op").and_then(serde_json::Value::as_str).unwrap_or_default().to_owned();
    if kind != "item" && kind != "decorations" {
        return Some(o);
    }
    let name = o.get("name").and_then(serde_json::Value::as_str)?.to_owned();
    let meta = o.get("meta").and_then(serde_json::Value::as_i64).unwrap_or(0);
    let count = o.get("count").and_then(serde_json::Value::as_i64).unwrap_or(1).max(1);
    let stack = horizon_stack(&name, meta, count, "")?;
    let tag = horizon_items::item_nbt::item_to_nbt(&stack);
    let map = o.as_object_mut()?;
    map.insert("item".into(), serde_json::Value::String(horizon_world::snbt_text::to_snbt(&tag)));
    if kind == "decorations" {
        // The count drawn over it (their text: a count, or a mod's own).
        match map.remove("text") {
            Some(serde_json::Value::String(text)) => {
                map.insert("count".into(), serde_json::Value::String(text));
            }
            _ => {
                map.remove("count");
            }
        }
    } else {
        map.remove("count");
    }
    map.remove("name");
    map.remove("meta");
    Some(o)
}

/// Old (1.7.10) names of vanilla textures whose files are named otherwise now: `items/` then `blocks/`.
const OLD_ITEMS: &[(&str, &str)] = &[
    ("apple_golden", "golden_apple"), ("beef_cooked", "cooked_beef"), ("beef_raw", "beef"), ("boat", "oak_boat"),
    ("book_enchanted", "enchanted_book"), ("book_normal", "book"), ("book_writable", "writable_book"),
    ("book_written", "written_book"), ("bow_standby", "bow"), ("bucket_empty", "bucket"), ("bucket_lava", "lava_bucket"),
    ("bucket_milk", "milk_bucket"), ("bucket_water", "water_bucket"), ("carrot_golden", "golden_carrot"),
    ("chicken_cooked", "cooked_chicken"), ("chicken_raw", "chicken"), ("door_iron", "iron_door"), ("door_wood", "oak_door"),
    ("dye_powder_black", "ink_sac"), ("dye_powder_blue", "lapis_lazuli"), ("dye_powder_brown", "cocoa_beans"),
    ("dye_powder_cyan", "cyan_dye"), ("dye_powder_gray", "gray_dye"), ("dye_powder_green", "green_dye"),
    ("dye_powder_light_blue", "light_blue_dye"), ("dye_powder_lime", "lime_dye"), ("dye_powder_magenta", "magenta_dye"),
    ("dye_powder_orange", "orange_dye"), ("dye_powder_pink", "pink_dye"), ("dye_powder_purple", "purple_dye"),
    ("dye_powder_red", "red_dye"), ("dye_powder_silver", "light_gray_dye"), ("dye_powder_white", "bone_meal"),
    ("dye_powder_yellow", "yellow_dye"), ("fireball", "fire_charge"), ("fireworks", "firework_rocket"),
    ("fireworks_charge", "firework_star"), ("fish_clownfish_raw", "tropical_fish"), ("fish_cod_cooked", "cooked_cod"),
    ("fish_cod_raw", "cod"), ("fish_pufferfish_raw", "pufferfish"), ("fish_salmon_cooked", "cooked_salmon"),
    ("fish_salmon_raw", "salmon"), ("fishing_rod_uncast", "fishing_rod"), ("gold_axe", "golden_axe"),
    ("gold_hoe", "golden_hoe"), ("gold_pickaxe", "golden_pickaxe"), ("gold_shovel", "golden_shovel"),
    ("gold_sword", "golden_sword"), ("gold_helmet", "golden_helmet"), ("gold_chestplate", "golden_chestplate"),
    ("gold_leggings", "golden_leggings"), ("gold_boots", "golden_boots"), ("gold_horse_armor", "golden_horse_armor"),
    ("wood_axe", "wooden_axe"), ("wood_hoe", "wooden_hoe"), ("wood_pickaxe", "wooden_pickaxe"),
    ("wood_shovel", "wooden_shovel"), ("wood_sword", "wooden_sword"), ("map_empty", "map"), ("map_filled", "filled_map"),
    ("melon", "melon_slice"), ("melon_speckled", "glistering_melon_slice"), ("minecart_normal", "minecart"),
    ("minecart_chest", "chest_minecart"), ("minecart_furnace", "furnace_minecart"), ("minecart_hopper", "hopper_minecart"),
    ("minecart_tnt", "tnt_minecart"), ("minecart_command_block", "command_block_minecart"), ("netherbrick", "nether_brick"),
    ("porkchop_cooked", "cooked_porkchop"), ("porkchop_raw", "porkchop"), ("potato_baked", "baked_potato"),
    ("potato_poisonous", "poisonous_potato"), ("potion_bottle_drinkable", "potion"), ("potion_bottle_empty", "glass_bottle"),
    ("potion_bottle_splash", "splash_potion"), ("redstone_dust", "redstone"), ("reeds", "sugar_cane"),
    ("seeds_melon", "melon_seeds"), ("seeds_pumpkin", "pumpkin_seeds"), ("seeds_wheat", "wheat_seeds"), ("sign", "oak_sign"),
    ("slimeball", "slime_ball"), ("spider_eye_fermented", "fermented_spider_eye"), ("record_13", "music_disc_13"),
    ("record_cat", "music_disc_cat"), ("record_blocks", "music_disc_blocks"), ("record_chirp", "music_disc_chirp"),
    ("record_far", "music_disc_far"), ("record_mall", "music_disc_mall"), ("record_mellohi", "music_disc_mellohi"),
    ("record_stal", "music_disc_stal"), ("record_strad", "music_disc_strad"), ("record_ward", "music_disc_ward"),
    ("record_11", "music_disc_11"), ("record_wait", "music_disc_wait"),
];
const OLD_BLOCKS: &[(&str, &str)] = &[
    ("brick", "bricks"), ("nether_brick", "nether_bricks"), ("stonebrick", "stone_bricks"),
    ("stonebrick_mossy", "mossy_stone_bricks"), ("stonebrick_cracked", "cracked_stone_bricks"),
    ("stonebrick_carved", "chiseled_stone_bricks"), ("cobblestone_mossy", "mossy_cobblestone"), ("sandstone_normal", "sandstone"),
    ("sandstone_carved", "chiseled_sandstone"), ("sandstone_smooth", "cut_sandstone"), ("grass_top", "grass_block_top"),
    ("grass_side", "grass_block_side"), ("grass_side_overlay", "grass_block_side_overlay"), ("grass_side_snowed", "grass_block_snow"),
    ("hardened_clay", "terracotta"), ("furnace_front_off", "furnace_front"), ("flower_rose", "poppy"),
    ("flower_dandelion", "dandelion"), ("flower_blue_orchid", "blue_orchid"), ("flower_allium", "allium"),
    ("flower_houstonia", "azure_bluet"), ("flower_tulip_red", "red_tulip"), ("flower_tulip_orange", "orange_tulip"),
    ("flower_tulip_white", "white_tulip"), ("flower_tulip_pink", "pink_tulip"), ("flower_oxeye_daisy", "oxeye_daisy"),
    ("mushroom_red", "red_mushroom"), ("mushroom_brown", "brown_mushroom"), ("tallgrass", "short_grass"),
    ("deadbush", "dead_bush"), ("reeds", "sugar_cane"), ("pumpkin_face_off", "carved_pumpkin"),
    ("pumpkin_face_on", "jack_o_lantern"), ("torch_on", "torch"), ("redstone_torch_on", "redstone_torch"),
    ("redstone_torch_off", "redstone_torch_off"), ("rail_normal", "rail"), ("trapdoor", "oak_trapdoor"),
    ("door_wood_upper", "oak_door_top"), ("door_wood_lower", "oak_door_bottom"), ("door_iron_upper", "iron_door_top"),
    ("door_iron_lower", "iron_door_bottom"), ("waterlily", "lily_pad"), ("web", "cobweb"), ("mob_spawner", "spawner"),
    ("noteblock", "note_block"), ("anvil_top_damaged_0", "anvil_top"), ("anvil_base", "anvil"),
    ("stone_slab_side", "smooth_stone_slab_side"), ("stone_slab_top", "smooth_stone"), ("quartz_ore", "nether_quartz_ore"),
    ("mycelium_side", "mycelium_side"), ("hay_block_side", "hay_block_side"), ("lapis_block", "lapis_block"),
    ("melon_side", "melon_side"), ("cactus_side", "cactus_side"), ("planks_big_oak", "dark_oak_planks"),
    ("log_big_oak", "dark_oak_log"), ("log_big_oak_top", "dark_oak_log_top"), ("leaves_big_oak", "dark_oak_leaves"),
    ("leaves_big_oak_opaque", "dark_oak_leaves"), ("sapling_roofed_oak", "dark_oak_sapling"), ("wool_colored_silver", "light_gray_wool"),
    ("hardened_clay_stained_silver", "light_gray_terracotta"), ("glass_silver", "light_gray_stained_glass"),
];

/// A PNG's size and RGBA pixels.
fn rgba_of(path: &Path) -> Option<(u32, u32, Vec<u8>)> {
    let mut decoder = png::Decoder::new(std::io::BufReader::new(std::fs::File::open(path).ok()?));
    decoder.set_transformations(png::Transformations::EXPAND | png::Transformations::ALPHA);
    let mut reader = decoder.read_info().ok()?;
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    buf.truncate(info.buffer_size());
    if info.bit_depth != png::BitDepth::Eight {
        return None;
    }
    let rgba = match info.color_type {
        png::ColorType::Rgba => buf,
        png::ColorType::Rgb => buf.chunks_exact(3).flat_map(|p| [p[0], p[1], p[2], 255]).collect(),
        png::ColorType::GrayscaleAlpha => buf.chunks_exact(2).flat_map(|p| [p[0], p[0], p[0], p[1]]).collect(),
        png::ColorType::Grayscale => buf.iter().flat_map(|&g| [g, g, g, 255]).collect(),
        _ => return None,
    };
    Some((info.width, info.height, rgba))
}

/// `resourcepacks/horizon-vanilla/` in their game's folder: the game's own vanilla textures under their 1.7.10 names
/// (each as it is named now, and the renamed ones by [`OLD_ITEMS`]/[`OLD_BLOCKS`] and the wood/colour patterns; the
/// clock's and compass's frames as the one strip each their game animates). Only square textures (or animated ones,
/// with their `.mcmeta`), which their game takes.
fn vanilla_pack(base: &Path, game_dir: &Path) {
    let Some(textures) = [base.join("assets/minecraft/textures"), base.join("minecraft/textures"), base.join("textures")]
        .into_iter()
        .find(|p| p.join("item").is_dir())
    else {
        log::info!("1.7.10 mods: no vanilla textures under {} for their game", base.display());
        return;
    };
    let pack = game_dir.join("resourcepacks").join(forge1710::VANILLA_PACK);
    let out = pack.join("assets/minecraft/textures");
    let _ = std::fs::remove_dir_all(&pack);
    if std::fs::create_dir_all(out.join("items")).is_err() || std::fs::create_dir_all(out.join("blocks")).is_err() {
        return;
    }
    let _ = std::fs::write(pack.join("pack.mcmeta"), "{\"pack\":{\"pack_format\":1,\"description\":\"Horizon's textures\"}}\n");
    // A PNG's size from its header.
    let size = |bytes: &[u8]| -> Option<(u32, u32)> {
        let w = u32::from_be_bytes(bytes.get(16..20)?.try_into().ok()?);
        let h = u32::from_be_bytes(bytes.get(20..24)?.try_into().ok()?);
        Some((w, h))
    };
    let mut copied = 0usize;
    let mut copy = |from_dir: &str, new: &str, to_dir: &str, old: &str| {
        let from = textures.join(from_dir).join(format!("{new}.png"));
        let Ok(bytes) = std::fs::read(&from) else { return };
        let meta = std::fs::read(from.with_extension("png.mcmeta")).ok();
        let Some((w, h)) = size(&bytes) else { return };
        if w != h && meta.is_none() {
            return;
        }
        let to = out.join(to_dir).join(format!("{old}.png"));
        if std::fs::write(&to, &bytes).is_ok() {
            copied += 1;
            if let Some(meta) = meta {
                let _ = std::fs::write(to.with_extension("png.mcmeta"), meta);
            }
        }
    };
    let names = |dir: &str| -> Vec<String> {
        std::fs::read_dir(textures.join(dir))
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| e.file_name().into_string().ok()?.strip_suffix(".png").map(str::to_string))
            .collect()
    };
    for name in names("item") {
        copy("item", &name, "items", &name);
    }
    for name in names("block") {
        copy("block", &name, "blocks", &name);
    }
    for (old, new) in OLD_ITEMS {
        copy("item", new, "items", old);
    }
    for (old, new) in OLD_BLOCKS {
        copy("block", new, "blocks", old);
    }
    // Wood and colour names, by pattern.
    for wood in ["oak", "spruce", "birch", "jungle", "acacia"] {
        for (old, new) in [
            (format!("planks_{wood}"), format!("{wood}_planks")),
            (format!("log_{wood}"), format!("{wood}_log")),
            (format!("log_{wood}_top"), format!("{wood}_log_top")),
            (format!("leaves_{wood}"), format!("{wood}_leaves")),
            (format!("leaves_{wood}_opaque"), format!("{wood}_leaves")),
            (format!("sapling_{wood}"), format!("{wood}_sapling")),
        ] {
            copy("block", &new, "blocks", &old);
        }
    }
    for colour in [
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "cyan", "purple", "blue", "brown", "green",
        "red", "black",
    ] {
        copy("block", &format!("{colour}_wool"), "blocks", &format!("wool_colored_{colour}"));
        copy("block", &format!("{colour}_terracotta"), "blocks", &format!("hardened_clay_stained_{colour}"));
        copy("block", &format!("{colour}_stained_glass"), "blocks", &format!("glass_{colour}"));
    }
    // The clock and the compass: their frames, one strip.
    for (name, frames) in [("clock", 64u32), ("compass", 32)] {
        let mut strip: Vec<u8> = Vec::new();
        let mut side = 0;
        for i in 0..frames {
            let Some((w, h, rgba)) = rgba_of(&textures.join("item").join(format!("{name}_{i:02}.png"))) else {
                strip.clear();
                break;
            };
            if w != h || (side != 0 && w != side) {
                strip.clear();
                break;
            }
            side = w;
            strip.extend_from_slice(&rgba);
        }
        if side == 0 || strip.is_empty() {
            continue;
        }
        let mut png = Vec::new();
        {
            let mut encoder = png::Encoder::new(&mut png, side, side * frames);
            encoder.set_color(png::ColorType::Rgba);
            encoder.set_depth(png::BitDepth::Eight);
            let Ok(mut writer) = encoder.write_header() else { continue };
            if writer.write_image_data(&strip).is_err() {
                continue;
            }
        }
        let to = out.join("items").join(format!("{name}.png"));
        if std::fs::write(&to, &png).is_ok() {
            let _ = std::fs::write(to.with_extension("png.mcmeta"), "{\"animation\":{}}\n");
        }
    }
    log::info!("1.7.10 mods: {copied} of the game's own textures for their game");
}

/// The content mods made from the jars in `mods-java-1.7.10/`: read back from the cache when the
/// jars are the ones they were made from, else made now with a Forge 1.7.10 that is stopped after.
/// Empty when there are no jars or the 1.7.10 install is missing.
pub(in crate::game) fn content(base: &Path) -> Vec<PathBuf> {
    // Made once: the levels the mods register are asked for at startup, before the content root, and both need it.
    static MADE: std::sync::OnceLock<Vec<PathBuf>> = std::sync::OnceLock::new();
    MADE.get_or_init(|| make_content(base)).clone()
}

fn make_content(_base: &Path) -> Vec<PathBuf> {
    let dir = super::Game::options_path().with_file_name(DIR);
    let found = jars(&dir);
    if found.is_empty() {
        return Vec::new();
    }
    log::info!("1.7.10 mods: {} jar(s)", found.len());
    let install = forge1710::default_install();
    let platform = install.join("horizon/platform1710.jar");
    if !install.join("launch.json").exists() || !platform.exists() {
        log::warn!(
            "1.7.10 mods: no {} or no {} (run tools/java_bridge/fetch1710.py --no-assets, then build1710.sh); they are left out",
            install.display(),
            platform.display()
        );
        horizon_jvm_remote::trouble::not_started("forge-1.7.10", &format!("no {} (run tools/)", install.display()));
        return Vec::new();
    }
    let home = super::mods::horizon_cache().join("java-1710");
    // Their game draws Horizon's own textures for the vanilla items and blocks (its screens show them as Horizon does),
    // under the player's 1.7.10 resource packs.
    vanilla_pack(_base, &home.join("game"));
    let config = move || forge1710::Forge1710 {
        java: forge1710::find_java(),
        install: forge1710::default_install(),
        game_dir: super::mods::horizon_cache().join("java-1710").join("game"),
        platform: forge1710::default_install().join("horizon/platform1710.jar"),
        mods: jars(&super::Game::options_path().with_file_name(DIR)),
        max_heap: horizon_jvm_remote::heap::first(jars(&super::Game::options_path().with_file_name(DIR)).len()),
        jvm_args: Vec::new(),
        timeout: Duration::from_secs(900),
        log: Arc::new(|line: &str| horizon_client::mods_log::write("forge-1.7.10", line)),
    };
    let cache = home.join("content");
    let said: horizon_jvm_remote::child::Log = Arc::new(|line: &str| horizon_client::mods_log::write("forge-1.7.10", line));
    match horizon_jvm_remote::heap::start("forge-1.7.10", &said, || content1710::make(&config(), &cache, &|l| horizon_client::mods_log::write("forge-1.7.10", &l))) {
        Ok((folders, runtime)) => {
            log::info!("1.7.10 mods: {} content mod(s)", folders.len());
            *MAPPING.lock().unwrap_or_else(|e| e.into_inner()) = content1710::Mapping::read(&cache);
            // Their bows are the game's own bows to its bow code, each with its draw time and arrow damage.
            if let Some(m) = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
                for (id, (draw, damage)) in &m.bows {
                    let crossbow = m.crossbows.contains(id);
                    horizon_items::mod_bows::register(id, horizon_items::mod_bows::Bow { draw_ticks: *draw as f32, damage: *damage as f32, crossbow });
                }
                for bolt in &m.bolts {
                    horizon_items::mod_bows::register_bolt(bolt);
                }
            }
            // The items their own code draws (a spawner with its creature in it).
            if let Ok(text) = std::fs::read_to_string(cache.join(content1710::DRAWN)) {
                let n = horizon_client::item_render::add_drawn_item_models(&text, content1710::DRAWN_SPRITE);
                log::info!("1.7.10 mods: {n} item(s) drawn as their mods' own code does");
            }
            // The blocks the biome colours (leaves, grass, flowers), for the mesher.
            if let Some(m) = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref()
                && !m.tints.is_empty()
                && let Ok(json) = serde_json::to_string(&m.tints)
            {
                match horizon_client::mesher::set_mod_tints(&json) {
                    Ok(n) => log::info!("1.7.10 mods: tints of {n} block(s)"),
                    Err(e) => log::warn!("1.7.10 mods: their block tints were not read: {e}"),
                }
            }
            // Their levels are a mod's: a world with Middle-earth is not one with experimental settings.
            horizon_client::save::level_mods::add_mod_level_namespace(LEVEL_NAMESPACE);
            {
                let m = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
                match m.as_ref() {
                    Some(m) => println!(
                        "1.7.10 mods: levels {:?}; {} biome(s) with their own data",
                        m.dimensions.iter().map(|(id, name)| format!("{id}={LEVEL_NAMESPACE}:{}", content1710::clean(LEVEL_NAMESPACE, name))).collect::<Vec<_>>(),
                        m.biomes.len()
                    ),
                    None => println!("1.7.10 mods: no mapping was read from {}", cache.display()),
                }
            }
            let _ = START.set(config as fn() -> forge1710::Forge1710);
            match runtime {
                Some(runtime) => *RUNTIME.lock().unwrap_or_else(|e| e.into_inner()) = Some(runtime),
                // From the cache: their code runs beside the game's start.
                None => start_runtime(config),
            }
            folders
        }
        Err(e) => {
            log::warn!("1.7.10 mods: their content was not made: {e}");
            horizon_jvm_remote::trouble::not_started("forge-1.7.10", &e);
            Vec::new()
        }
    }
}

/// The level of the water that `state` is (0 a source, 1 to 7 further from it, from 8 falling); none for anything else.
fn water_level(registry: &horizon_world::registry::BlockRegistry, state: BlockStateId) -> Option<i32> {
    let state = registry.state(state).filter(|s| s.name.as_str() == "minecraft:water")?;
    state.properties.iter().find(|(k, _)| k.as_str() == "level").and_then(|(_, v)| v.as_str().parse().ok())
}

/// Since when the runtime starts; none once it is up, or didn't come up.
static STARTING: Mutex<Option<std::time::Instant>> = Mutex::new(None);

/// Whether their code is about to run: what it draws isn't there yet and a click on it is lost, so a world's loading
/// screen waits for it (a minute at most).
pub(in crate::game) fn starting() -> bool {
    STARTING.lock().unwrap_or_else(|e| e.into_inner()).is_some_and(|since| since.elapsed().as_secs() < 60)
}

/// Starts the runtime on a thread of its own; it is the game's once its world is up.
fn start_runtime(config: fn() -> forge1710::Forge1710) {
    *STARTING.lock().unwrap_or_else(|e| e.into_inner()) = Some(std::time::Instant::now());
    let started = std::thread::Builder::new().name("1.7.10 runtime start".into()).spawn(move || {
        let said: horizon_jvm_remote::child::Log = Arc::new(|line: &str| horizon_client::mods_log::write("forge-1.7.10", line));
        let up = || forge1710::start(&config()).and_then(|(mut runtime, _)| runtime.call("world").map(|_| runtime));
        match horizon_jvm_remote::heap::start("forge-1.7.10", &said, up) {
            Ok(runtime) => {
                log::info!("1.7.10 mods: the runtime is up");
                *RUNTIME.lock().unwrap_or_else(|e| e.into_inner()) = Some(runtime);
            }
            Err(e) => {
                log::warn!("1.7.10 mods: their code doesn't run: {e}");
                horizon_jvm_remote::trouble::not_started("forge-1.7.10", &e);
            }
        }
        *STARTING.lock().unwrap_or_else(|e| e.into_inner()) = None;
    });
    if let Err(e) = started {
        *STARTING.lock().unwrap_or_else(|e| e.into_inner()) = None;
        log::warn!("1.7.10 mods: their code doesn't run: {e}");
    }
}

impl Link {
    fn make(registry: &horizon_world::registry::BlockRegistry) -> Option<Link> {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).clone()?;
        let parse = |name: &str| super::render_control::parse_state(registry, name).ok();
        let mut to_runtime = HashMap::new();
        for (new, (name, meta)) in &mapping.forward {
            if let Some(state) = parse(new) {
                to_runtime.insert(state, (name.clone(), *meta));
            }
        }
        let mut to_horizon = HashMap::new();
        for (key, new) in &mapping.reverse {
            if let Some(state) = parse(new) {
                to_horizon.insert(key.clone(), state);
            }
        }
        for (new, (name, meta)) in &mapping.forward {
            if let Some(state) = parse(new) {
                to_horizon.insert(format!("{name}|{meta}"), state);
            }
        }
        // A block that joins its neighbours (a fence, a pane) has a state per connection: all of them are the
        // same 1.7.10 block and metadata.
        let by_block: HashMap<String, (String, i64)> =
            to_runtime.iter().filter_map(|(state, v)| registry.state(*state).map(|s| (s.name.to_string(), v.clone()))).collect();
        for id in 0..registry.len() as u32 {
            let id = BlockStateId(id);
            if to_runtime.contains_key(&id) {
                continue;
            }
            if let Some(v) = registry.state(id).and_then(|s| by_block.get(s.name.as_str())) {
                to_runtime.insert(id, v.clone());
            }
        }
        let mut metas: HashMap<BlockStateId, std::collections::BTreeSet<&str>> = HashMap::new();
        for (key, state) in &to_horizon {
            if let (Some((name, meta)), Some((of, _))) = (key.rsplit_once('|'), to_runtime.get(state))
                && name == of
            {
                metas.entry(*state).or_default().insert(meta);
            }
        }
        let alike = metas.into_iter().filter(|(_, m)| m.len() > 1).map(|(s, m)| (s, m.into_iter().collect::<Vec<_>>().join(","))).collect();
        Some(Link { to_runtime, to_horizon, alike, by_name: by_block, air: parse("minecraft:air")? })
    }
}

fn ints(args: [i32; 3]) -> [horizon_jvm_remote::wire::Value; 3] {
    use horizon_jvm_remote::wire::Value::I32;
    [I32(args[0]), I32(args[1]), I32(args[2])]
}

impl super::Game<'_> {
    /// Tells the runtime's world of a block of the mods' that is at `pos` now.
    /// The runtime's item frame or painting (`hanging`'s answer) made as Horizon's own; whether it was.
    fn java1710_native_hanging(&mut self, text: &str) -> bool {
        let f: Vec<&str> = text.split('|').collect();
        let (Some(kind), Some(Ok(x)), Some(Ok(y)), Some(Ok(z)), Some(Ok(dir))) =
            (f.first(), f.get(1).map(|v| v.parse::<i32>()), f.get(2).map(|v| v.parse::<i32>()), f.get(3).map(|v| v.parse::<i32>()), f.get(4).map(|v| v.parse::<i32>()))
        else {
            return false;
        };
        // 1.7.10's direction (0 south, 1 west, 2 north, 3 east) and the wall block; this game's block is the one before the wall.
        let dir = dir.rem_euclid(4) as usize;
        let step = [[0, 1], [-1, 0], [0, -1], [1, 0]][dir];
        let (bx, by, bz) = (x + step[0], y, z + step[1]);
        let (cx, cy, cz) = (f64::from(bx) + 0.5, f64::from(by) + 0.5, f64::from(bz) + 0.5);
        let snbt = match *kind {
            "frame" => {
                let facing = [3, 4, 2, 5][dir];
                let item = match (f.get(5), f.get(6).and_then(|m| m.parse::<i64>().ok()), f.get(7).and_then(|c| c.parse::<i64>().ok())) {
                    (Some(name), Some(meta), Some(count)) if !name.is_empty() && count > 0 => horizon_stack(name, meta, count, "")
                        .map(|stack| format!(",Item:{{id:\"{}\",count:{}}}", stack.item, stack.count))
                        .unwrap_or_default(),
                    _ => String::new(),
                };
                let rotation = f.get(8).and_then(|r| r.parse::<i32>().ok()).unwrap_or(0);
                format!(
                    "{{id:\"minecraft:item_frame\",Pos:[{cx}d,{cy}d,{cz}d],Facing:{facing}b,block_pos:[I;{bx},{by},{bz}],ItemRotation:{}b{item}}}",
                    (rotation * 2).rem_euclid(8)
                )
            }
            "painting" => {
                let title = f.get(5).copied().unwrap_or("Kebab");
                let mut motive = String::new();
                for (i, c) in title.chars().enumerate() {
                    if c.is_ascii_uppercase() && i > 0 {
                        motive.push('_');
                    }
                    motive.push(c.to_ascii_lowercase());
                }
                format!("{{id:\"minecraft:painting\",Pos:[{cx}d,{cy}d,{cz}d],facing:{dir}b,block_pos:[I;{bx},{by},{bz}],variant:\"minecraft:{motive}\"}}")
            }
            _ => return false,
        };
        let Ok((tag, _)) = horizon_core::nbt::parse_snbt(&snbt) else {
            return false;
        };
        self.spawn_entity_from_nbt(tag).is_some()
    }

    /// A reed at `pos`: over water, its block that draws the stalk on down into the water; the top of a stack (no reed
    /// above), its block with the heads (LOTR's upper icon); else `state` as it is.
    fn java1710_over_water(&self, pos: [i32; 3], state: BlockStateId) -> BlockStateId {
        let facts = self.res.facts();
        let name = facts.get(state).name.to_string();
        let guard = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        let Some(mapping) = guard.as_ref() else {
            return state;
        };
        let below = facts.get(self.world.block(pos[0], pos[1] - 1, pos[2])).name.to_string();
        let parse = |n: &str| super::render_control::parse_state(self.pack.assets.registry, n).ok();
        if below == "minecraft:water"
            && let Some(water) = mapping.waters.get(&name).and_then(|w| parse(w))
        {
            return water;
        }
        if let Some(top) = mapping.tops.get(&name) {
            let above = facts.get(self.world.block(pos[0], pos[1] + 1, pos[2])).name.to_string();
            let reed_above = above == name || above == *top || mapping.waters.get(&name).is_some_and(|w| *w == above);
            if !reed_above && let Some(top) = parse(top) {
                return top;
            }
        }
        state
    }

    /// After a block was set at `pos`: the reed under it takes its look for what is now above it (a reed that grew
    /// there stops being the top; the top taken away leaves the one under it the top). The state to set there, if it
    /// changes.
    fn java1710_reed_below(&self, pos: [i32; 3]) -> Option<BlockStateId> {
        let facts = self.res.facts();
        let name = facts.get(self.world.block(pos[0], pos[1] - 1, pos[2])).name.to_string();
        let guard = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        let mapping = guard.as_ref()?;
        let (mid, top) = match mapping.tops.get(&name) {
            Some(top) => (name.clone(), top.clone()),
            None => mapping.tops.iter().find(|(_, t)| **t == name).map(|(m, t)| (m.clone(), t.clone()))?,
        };
        let above = facts.get(self.world.block(pos[0], pos[1], pos[2])).name.to_string();
        let reed_above = above == mid || above == top || mapping.waters.get(&mid).is_some_and(|w| *w == above);
        let want = if reed_above { &mid } else { &top };
        if *want == name {
            return None;
        }
        super::render_control::parse_state(self.pack.assets.registry, want).ok()
    }

    /// [`Self::java1710_put`] for a click: only where the runtime was not told of the block yet. What it was told of it has,
    /// or has made something else of since (a sapling a tree), which comes with the next turn: the off hand's click, in the
    /// same tick, put the sapling back in its trunk.
    fn java1710_put_unknown(runtime: &mut forge1710::Runtime1710, link: &Link, pos: [i32; 3], state: BlockStateId) {
        let mut known = KNOWN.lock().unwrap_or_else(|e| e.into_inner());
        if known.get(&pos) != Some(&state) {
            Self::java1710_put(runtime, link, pos, state);
            known.insert(pos, state);
        }
    }

    fn java1710_put(runtime: &mut forge1710::Runtime1710, link: &Link, pos: [i32; 3], state: BlockStateId) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        let Some((name, meta)) = link.to_runtime.get(&state) else {
            return;
        };
        let [x, y, z] = ints(pos);
        let alike = link.alike.get(&state).cloned().unwrap_or_default();
        if let Err(e) = runtime.call_with("set", &[x.clone(), y.clone(), z.clone(), Str(name.clone()), I32(*meta as i32), Str(alike)]) {
            log::warn!("1.7.10 mods: a block of theirs at {pos:?} was not put: {e}");
            return;
        }
        let saved = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|t| t.get(&pos).cloned());
        if let Some(data) = saved {
            let _ = runtime.call_with("setTileDataLater", &[x, y, z, Str(data)]);
        }
    }

    /// Keeps the mods' world and Horizon's level together: what Horizon placed or broke of the
    /// mods' blocks near the player is told to the runtime, the runtime's ticks run, and what its
    /// code changed comes back as Horizon's blocks.
    /// The models' textures this game does not have yet, stored for it to draw with (the window's game, which draws the
    /// mods' models, is not the one that reads them in single player).
    pub(in crate::game) fn java1710_store_images(&mut self) {
        // A server draws nothing and its atlas has no places for them: none would ever count as stored, and all were
        // unpacked again every tick.
        if self.is_logical_server() {
            return;
        }
        // Those of the models shown now only: there are few places for them, and with every texture ever seen wanting one
        // they took each other's by turns (an armour stand's armour, a mob's skin was drawn with none).
        let mut used = std::collections::HashSet::new();
        for shown in SHOWN.lock().unwrap_or_else(|e| e.into_inner()).values() {
            used.extend(shown.model.iter().flat_map(|m| m.layers.iter().map(|l| l.0.clone())));
        }
        for model in WEARING.lock().unwrap_or_else(|e| e.into_inner()).values() {
            for (sprite, _) in &model.layers {
                if !used.contains(sprite) {
                    used.insert(sprite.clone());
                }
            }
        }
        if used.iter().all(|n| self.java_sprite(n).is_some()) {
            return;
        }
        let wanting: Vec<serde_json::Value> = IMAGES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter(|i| i["name"].as_str().is_some_and(|n| used.contains(n) && self.java_sprite(n).is_none()))
            .cloned()
            .collect();
        for image in wanting {
            let side = |k: &str| image[k].as_u64().unwrap_or(0) as u32;
            if self.java_image_room(&used, side("width"), side("height")) {
                self.store_java_image(&image);
            } else {
                static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
                if !SAID.swap(true, std::sync::atomic::Ordering::Relaxed) {
                    note("more textures of their models in sight than there are places for: some are not drawn");
                }
            }
        }
    }

    /// Whose turn a server's is: the mods know one player, who takes the place, the items and the screen of this one.
    /// The one with a screen of theirs open while it is (its frames and what is moved in it are that player's), else the
    /// first.
    fn java1710_turns_player(&self) -> Option<u32> {
        let guests = &self.lan.as_ref()?.hub.guests;
        let at_screen = Self::java1710_screen_open().then(|| *SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner())).flatten();
        guests
            .iter()
            .find(|g| g.placed && Some(g.conn) == at_screen)
            .or_else(|| guests.iter().find(|g| g.placed))
            .map(|g| g.conn)
    }

    pub(in crate::game) fn tick_java1710(&mut self) {
        if self.remote.is_some() {
            return;
        }
        // A server (single player's integrated one too) has no player of its own: its players are guests. The turn is
        // the first player's, in their level, with their state in place (where they stand, their items, their level).
        // The other players (all but the one whose turn it is): ghosts in the mods' world, sent on the turn.
        if self.world.game_time % 5 == 0 {
            let turn = if self.player.is_none() {
                self.java1710_turns_player()
            } else {
                None
            };
            if let Some(name) = self.lan.iter().flat_map(|h| h.hub.guests.iter()).find(|g| Some(g.conn) == turn).map(|g| g.name.clone()) {
                *PLAYER_NAME.lock().unwrap_or_else(|e| e.into_inner()) = name;
            }
            let list: String = self
                .lan
                .as_ref()
                .map(|h| {
                    h.hub
                        .guests
                        .iter()
                        .filter(|g| g.placed && Some(g.conn) != turn)
                        .filter_map(|g| {
                            let dim = self.java1710_dimension_of(&g.dimension);
                            let ([x, y, z], [yaw, pitch]) = g.last_reported;
                            let name: String = g.name.chars().filter(|c| *c != ',' && *c != ';').collect();
                            (dim != i32::MIN).then(|| format!("{:032x},{name},{dim},{x:.3},{y:.3},{z:.3},{yaw:.1},{pitch:.1};", g.uuid))
                        })
                        .collect()
                })
                .unwrap_or_default();
            *OTHERS.lock().unwrap_or_else(|e| e.into_inner()) = Some(list);
        }
        let hurts = std::mem::take(&mut *PLAYER_HURTS.lock().unwrap_or_else(|e| e.into_inner()));
        for (uuid, amount) in hurts {
            let conn = self.lan.as_ref().and_then(|h| h.hub.guests.iter().find(|g| g.placed && g.uuid == uuid).map(|g| g.conn));
            if let Some(conn) = conn {
                let _ = self.for_player(super::commands::Target::Guest(conn), |game| game.hurt_player_by("minecraft:mob_attack", amount));
            }
        }
        if self.player.is_none()
            && let Some(conn) = self.java1710_turns_player()
        {
            let _ = self.for_player(super::commands::Target::Guest(conn), |game| game.tick_java1710_turn());
            self.java1710_send_drawn();
            return;
        }
        self.tick_java1710_turn();
        self.java1710_send_drawn();
    }

    fn tick_java1710_turn(&mut self) {
        use horizon_jvm_remote::wire::Value::I32;
        let mut spans = Spans::new();
        MOB_PARTS.lock().unwrap_or_else(|e| e.into_inner()).clear();
        let travel = TRAVEL.lock().unwrap_or_else(|e| e.into_inner()).take();
        if let Some(command) = travel {
            self.run_command_quietly(&command);
        }
        // A chunk is being made: the next one waits for this turn (their mobs, their items) to have its go.
        let mut got = RUNTIME.try_lock().ok();
        if got.is_none() {
            TURN_WANTS.store(true, std::sync::atomic::Ordering::SeqCst);
            for _ in 0..4 {
                std::thread::sleep(Duration::from_millis(2));
                if let Ok(g) = RUNTIME.try_lock() {
                    got = Some(g);
                    break;
                }
            }
        }
        let Some(mut guard) = got else {
            return;
        };
        TURN_WANTS.store(false, std::sync::atomic::Ordering::SeqCst);
        spans.mark("waiting for the runtime");
        // Its process ended (a crash, killed): let go of it and of what was its (its mobs' stand-ins), and start another,
        // which opens this world's save again. A few times a session, not in a loop.
        if guard.as_mut().is_some_and(|r| !r.child.running()) {
            let last = guard.take().map(|r| r.child.last_lines().join("\n")).unwrap_or_default();
            log::warn!("1.7.10 mods: the runtime ended; its last lines:\n{last}");
            *OPENED.lock().unwrap_or_else(|e| e.into_inner()) = None;
            let gone: Vec<u32> = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).drain().map(|(_, m)| m).collect();
            for mob in gone {
                self.remove_mob_now(mob, true);
            }
            WEARING.lock().unwrap_or_else(|e| e.into_inner()).clear();
            SWINGS.lock().unwrap_or_else(|e| e.into_inner()).clear();
            SHOWN.lock().unwrap_or_else(|e| e.into_inner()).clear();
            LOOKS.lock().unwrap_or_else(|e| e.into_inner()).clear();
            GROUND.lock().unwrap_or_else(|e| e.into_inner()).clear();
            // The next one puts its sheets of textures together anew under the same names: the models and pictures of
            // this one are let go, or its models would be drawn with these pictures.
            MODELS.lock().unwrap_or_else(|e| e.into_inner()).clear();
            IMAGES.lock().unwrap_or_else(|e| e.into_inner()).clear();
            STORED.lock().unwrap_or_else(|e| e.into_inner()).clear();
            self.drop_java_images("forge1710:");
            let mut restarts = RESTARTS.lock().unwrap_or_else(|e| e.into_inner());
            let due = restarts.1.is_none_or(|t| t.elapsed() > Duration::from_secs(30));
            if restarts.0 < 3 && due && let Some(config) = START.get() {
                restarts.0 += 1;
                restarts.1 = Some(std::time::Instant::now());
                log::warn!("1.7.10 mods: starting the runtime again ({} of 3)", restarts.0);
                self.java1710_say("The 1.7.10 mods crashed; starting them again...");
                start_runtime(*config);
            }
            return;
        }
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        let calls_before = runtime.child.peer.stats.calls_out;
        #[cfg(feature = "java-mods-121")]
        let _turn = told::Turn::begin();
        // Each Horizon world is a world of its own to the mods: the runtime plays a save of its own for it.
        if !self.java1710_open_world(runtime) {
            return;
        }
        // A screen closed while the runtime was busy: closed there now.
        if CLOSE_PENDING.swap(false, std::sync::atomic::Ordering::Relaxed) {
            self.java1710_gui_closed(runtime);
        }
        // What the player wears, for the mods' armour to have its say on a hit (`hurt_player`).
        {
            let worn: Vec<String> = self
                .armor
                .iter()
                .rev()
                .map(|s| {
                    s.as_ref()
                        .filter(|s| s.count > 0)
                        .and_then(|s| runtime_item(&s.item))
                        .map_or_else(String::new, |(n, m)| format!("{n}|{m}|{}", s.as_ref().map_or_else(String::new, item_data)))
                })
                .collect();
            *ARMOR.lock().unwrap_or_else(|e| e.into_inner()) = worn;
        }
        // The item in use let go: no repeated use for a few ticks (the key released), or another slot held.
        let released = USING
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_some_and(|(slot, last)| self.world.game_time - last > 6 || slot != self.selected);
        if released {
            *USING.lock().unwrap_or_else(|e| e.into_inner()) = None;
            if runtime.call("useStop").is_ok() {
                self.java1710_sync_out(runtime);
            }
        }
        // Horizon's other players, as ghosts there (their mobs see them).
        if let Some(list) = OTHERS.lock().unwrap_or_else(|e| e.into_inner()).take()
            && let Err(e) = runtime.call_with("async", &[horizon_jvm_remote::wire::Value::Str("others".into()), horizon_jvm_remote::wire::Value::Str(list)])
        {
            log::warn!("1.7.10 mods: the other players not shown to them: {e}");
        }
        {
            // Told once a runtime (by its process) and name.
            static TOLD: Mutex<Option<(u32, String)>> = Mutex::new(None);
            let name = PLAYER_NAME.lock().unwrap_or_else(|e| e.into_inner()).clone();
            let now = Some((runtime.child.id(), name.clone()));
            let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
            if !name.is_empty() && *told != now && runtime.call_with("named", &[horizon_jvm_remote::wire::Value::Str(name)]).is_ok_and(|n| !n.is_empty()) {
                *told = now;
            }
        }
        spans.mark("world, screens, use, others");
        // Horizon's dropped items in the mods' world (their code may look for them, or take them).
        self.java1710_items(runtime);
        spans.mark("items");
        let registry = self.pack.assets.registry;
        let mut link_guard = LINK.lock().unwrap_or_else(|e| e.into_inner());
        if link_guard.is_none() {
            *link_guard = Link::make(registry);
        }
        let Some(link) = link_guard.as_ref() else {
            return;
        };
        let mut known = KNOWN.lock().unwrap_or_else(|e| e.into_inner());
        // The Nether and the End (and any level their world has not): their blocks are Horizon's alone. Kept in step,
        // they went into the overworld at the same place, and what was not there any more was broken in it.
        let elsewhere = self.java1710_dimension() == i32::MIN;
        if elsewhere {
            known.clear();
        }
        Self::java1710_tiles_load((!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_tiles.txt")).as_deref());
        // What is not there any more. Looked at in place (the map is not built again each tick: in Middle-earth it holds
        // every block of theirs around the player), a quarter of it a tick, and every player's break at once.
        let mut removed: Vec<[i32; 3]> = Vec::new();
        let near = self.player.as_ref().map(|p| [p.position.x as i32, p.position.z as i32]);
        // In a dimension of theirs, Horizon's copy follows the runtime's world: a block of theirs changed or gone there
        // was changed by their code (a sapling grown, leaves fallen), only a player's break is Horizon's to tell.
        let own_dim = !matches!(self.java1710_dimension(), 0 | i32::MIN);
        let broken: std::collections::HashSet<[i32; 3]> = std::mem::take(&mut *BROKEN.lock().unwrap_or_else(|e| e.into_inner()));
        {
            // Elsewhere what commands put is found as any other block is. A few hundred a turn: a big `/fill` spreads out.
            use horizon_jvm_remote::wire::Value::{I32, Str};
            let mut all = COMMANDED.lock().unwrap_or_else(|e| e.into_inner());
            if !own_dim {
                all.clear();
            }
            let some = all.len().min(400);
            for (pos, state) in all.drain(..some) {
                let state = BlockStateId(state);
                if !self.world.loaded(pos[0], pos[2]) || self.world.block(pos[0], pos[1], pos[2]) != state {
                    continue;
                }
                let (name, meta) = match link.to_runtime.get(&state) {
                    Some((name, meta)) => (name.clone(), *meta),
                    None if state == link.air => ("minecraft:air".to_owned(), 0),
                    // One 1.7.10 has nothing for: solid, as `java1710_ground` has it.
                    None => ("minecraft:stone".to_owned(), 0),
                };
                let _ = runtime.call_with("set", &[I32(pos[0]), I32(pos[1]), I32(pos[2]), Str(name), I32(meta as i32)]);
            }
        }
        let tick = self.world.game_time;
        // Far from the player, a block of theirs is let go now and then (found again when the player comes back near it):
        // the map stays the size of the land around the player, not of all the land walked.
        let prune = tick % 100 == 0;
        let mut updates: Vec<([i32; 3], Option<BlockStateId>)> = Vec::new();
        let mut gone: Vec<([i32; 3], BlockStateId)> = Vec::new();
        for (pos, state) in known.iter() {
            let (pos, state) = (*pos, *state);
            if prune && near.is_some_and(|[px, pz]| (pos[0] - px).abs() > 96 || (pos[2] - pz).abs() > 96) {
                updates.push((pos, None));
                continue;
            }
            let by_player = broken.contains(&pos);
            if !by_player && i64::from((pos[0] ^ pos[2]).rem_euclid(4)) != tick.rem_euclid(4) {
                continue;
            }
            // (Its chunk not there now: kept as it was.)
            if !self.world.loaded(pos[0], pos[2]) {
                continue;
            }
            let now = self.world.block(pos[0], pos[1], pos[2]);
            if now == state {
                continue;
            }
            if own_dim && !by_player {
                updates.push((pos, link.to_runtime.contains_key(&now).then_some(now)));
                continue;
            }
            // The same block in another state (a bed lain in, a fence joined to its neighbour) is still there.
            if self.res.facts().get(now).name == self.res.facts().get(state).name {
                updates.push((pos, Some(now)));
            } else {
                gone.push((pos, state));
            }
        }
        for (pos, now) in updates {
            match now {
                Some(now) => {
                    known.insert(pos, now);
                }
                None => {
                    known.remove(&pos);
                }
            }
        }
        for (pos, state) in gone {
            known.remove(&pos);
            if let Some(t) = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                t.remove(&pos);
            }
            let [x, y, z] = ints(pos);
            // A block with no item of its own (a mug): what its code makes of it (the drink in it), at its place.
            let tiled = link.to_runtime.get(&state).is_some_and(|(n, _)| MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|m| m.tiled.contains(n)));
            if tiled
                && let Ok(list) = runtime.call_with("breakBlock", &[x.clone(), y.clone(), z.clone()])
            {
                for entry in list.split(';').filter(|e| !e.is_empty()) {
                    let f: Vec<&str> = entry.split(',').collect();
                    let [name, meta, count, data] = f[..] else { continue };
                    if let (Ok(meta), Ok(count)) = (meta.parse::<i64>(), count.parse::<i64>())
                        && let Some(stack) = horizon_stack(name, meta, count, data)
                    {
                        let _ = self.spawn_item_own(stack, [f64::from(pos[0]) + 0.5, f64::from(pos[1]) + 0.3, f64::from(pos[2]) + 0.5], 10);
                    }
                }
            }
            let _ = runtime.call_with("set", &[x, y, z, horizon_jvm_remote::wire::Value::Str("minecraft:air".into()), I32(0)]);
            removed.push(pos);
        }
        // A block with a tile of theirs whose place is empty here, and which was not seen going (taken away just after the
        // world opened, before the blocks around the player were known): gone there too, or it works and is drawn on.
        if tick % 40 == 7 && self.java1710_dimension() == 0 {
            let mut lost: Vec<[i32; 3]> = Vec::new();
            if let Some(t) = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                t.retain(|pos, _| {
                    let gone = !known.contains_key(pos)
                        && self.world.loaded(pos[0], pos[2])
                        && self.world.block(pos[0], pos[1], pos[2]) == link.air;
                    if gone {
                        lost.push(*pos);
                    }
                    !gone
                });
            }
            for pos in lost {
                let [x, y, z] = ints(pos);
                let _ = runtime.call_with("set", &[x, y, z, horizon_jvm_remote::wire::Value::Str("minecraft:air".into()), I32(0)]);
                removed.push(pos);
            }
        }
        // Water around what has a tile of theirs (a water turbine's stream), as it comes, changes and goes.
        if tick % 20 == 3 && self.java1710_dimension() == 0 {
            static WET: Mutex<Option<HashMap<[i32; 3], i32>>> = Mutex::new(None);
            let mut wet = WET.lock().unwrap_or_else(|e| e.into_inner());
            let wet = wet.get_or_insert_with(HashMap::new);
            let tiles = TILES.lock().unwrap_or_else(|e| e.into_inner());
            let mut now: HashMap<[i32; 3], i32> = HashMap::new();
            for pos in tiles.iter().flat_map(|t| t.keys()) {
                if near.is_none_or(|[px, pz]| (pos[0] - px).abs() > 48 || (pos[2] - pz).abs() > 48) {
                    continue;
                }
                for at in (0..27).map(|i| [pos[0] + i % 3 - 1, pos[1] + i / 3 % 3 - 1, pos[2] + i / 9 - 1]) {
                    if self.world.loaded(at[0], at[2])
                        && let Some(level) = water_level(registry, self.world.block(at[0], at[1], at[2]))
                    {
                        now.insert(at, level);
                    }
                }
            }
            drop(tiles);
            let mut told = String::new();
            for (p, level) in now.iter().filter(|(p, level)| wet.get(*p) != Some(*level)) {
                told.push_str(&format!("{},{},{},0,minecraft:water|{level};", p[0], p[1], p[2]));
            }
            for p in wet.keys().filter(|p| !now.contains_key(*p) && self.world.loaded(p[0], p[2])) {
                told.push_str(&format!("{},{},{},0,;", p[0], p[1], p[2]));
            }
            if !told.is_empty() {
                let _ = runtime.call_with("grounds", &[horizon_jvm_remote::wire::Value::Str(told)]);
            }
            *wet = now;
        }
        // A player's break of a block of the game's own in a dimension of theirs (the dirt under their grass, an oak log of
        // their tree): their world has it gone too.
        if own_dim {
            for pos in &broken {
                if self.world.loaded(pos[0], pos[2]) && self.world.block(pos[0], pos[1], pos[2]) == link.air {
                    let [x, y, z] = ints(*pos);
                    let _ = runtime.call_with("set", &[x, y, z, horizon_jvm_remote::wire::Value::Str("minecraft:air".into()), I32(0)]);
                }
            }
        }
        // What holds a block of theirs (the ground under a litter of leaves, the block a plant stands on) is gone: the runtime's
        // world is told, where it has it still, and its own rule (`onNeighborBlockChange`) breaks what cannot stay; that
        // comes back as the change of theirs below. Every block of theirs looks at its six neighbours every 5th tick.
        {
            use std::hash::{Hash, Hasher};
            static SEEN: std::sync::LazyLock<Mutex<HashMap<[i32; 3], u64>>> = std::sync::LazyLock::new(Default::default);
            let mut seen = SEEN.lock().unwrap_or_else(|e| e.into_inner());
            for pos in &removed {
                seen.remove(pos);
            }
            let tick = self.world.game_time as i32;
            let mut changed: Vec<[i32; 3]> = Vec::new();
            // (Not in a dimension of theirs: what is air in Horizon's copy there may be what has not reached it yet.)
            for pos in known.keys().filter(|_| !own_dim) {
                if (pos[0] + pos[2] + tick).rem_euclid(5) != 0 || !self.world.loaded(pos[0], pos[2]) {
                    continue;
                }
                let mut h = std::collections::hash_map::DefaultHasher::new();
                for d in [[0, -1, 0], [0, 1, 0], [1, 0, 0], [-1, 0, 0], [0, 0, 1], [0, 0, -1]] {
                    self.world.block(pos[0] + d[0], pos[1] + d[1], pos[2] + d[2]).hash(&mut h);
                }
                let h = h.finish();
                if seen.insert(*pos, h).is_some_and(|was| was != h) {
                    changed.push(*pos);
                }
            }
            drop(seen);
            for pos in changed {
                for d in [[0, -1, 0], [0, 1, 0], [1, 0, 0], [-1, 0, 0], [0, 0, 1], [0, 0, -1]] {
                    let q = [pos[0] + d[0], pos[1] + d[1], pos[2] + d[2]];
                    if self.world.block(q[0], q[1], q[2]) == link.air {
                        let [qx, qy, qz] = ints(q);
                        // (Set only where it differs there; the set tells the block next to it.)
                        let _ = runtime.call_with("set", &[qx, qy, qz, horizon_jvm_remote::wire::Value::Str("minecraft:air".into()), I32(0)]);
                    }
                }
            }
        }
        // Their code may have taken a neighbour with it (the other half of a bed): that one goes in Horizon too.
        for pos in removed {
            for d in [[1, 0, 0], [-1, 0, 0], [0, 0, 1], [0, 0, -1]] {
                let q = [pos[0] + d[0], pos[1] + d[1], pos[2] + d[2]];
                let here = self.world.block(q[0], q[1], q[2]);
                if known.get(&q) != Some(&here) {
                    continue;
                }
                let [qx, qy, qz] = ints(q);
                if runtime.call_with("get", &[qx, qy, qz]).is_ok_and(|g| g.starts_with("minecraft:air"))
                    && self.world.set(q[0], q[1], q[2], link.air).is_ok()
                {
                    known.remove(&q);
                }
            }
        }
        spans.mark("their blocks kept");
        // What is new, near the player.
        if self.world.game_time % 5 == 0
            && !elsewhere
            && let Some(p) = self.player.as_ref()
        {
            let c = [p.position.x.floor() as i32, p.position.y.floor() as i32, p.position.z.floor() as i32];
            let mut added = Vec::new();
            for x in c[0] - 8..=c[0] + 8 {
                for z in c[2] - 8..=c[2] + 8 {
                    if !self.world.loaded(x, z) {
                        continue;
                    }
                    for y in c[1] - 6..=c[1] + 6 {
                        let state = self.world.block(x, y, z);
                        if link.to_runtime.contains_key(&state) && known.get(&[x, y, z]) != Some(&state) {
                            added.push(([x, y, z], state));
                        }
                    }
                }
            }
            for (pos, state) in added.into_iter().take(512) {
                // The ground under it first: their code breaks a door or a plant it finds nothing to stand on.
                self.java1710_ground(runtime, link, pos);
                Self::java1710_put(runtime, link, pos, state);
                known.insert(pos, state);
            }
        }
        spans.mark("their blocks found");
        self.java1710_redstone(runtime, link, &known);
        if self.world.game_time % 20 == 11 {
            self.java1710_sky(runtime);
            #[cfg(feature = "java-mods-121")]
            told::remember(runtime);
        }
        spans.mark("redstone");
        // Their world generators, a chunk at a time near the player.
        // (Not in the mods' own dimensions: their chunks come populated, ores and all, from the runtime's provider; this
        // one's flat stone base put ores into whatever Horizon had there, lake beds and sea floors.)
        if self.world.game_time % 20 == 7
            && self.java1710_dimension() == 0
            && let Some(p) = self.player.as_ref()
        {
            let here = [(p.position.x.floor() as i32) >> 4, (p.position.z.floor() as i32) >> 4];
            self.java1710_generate(runtime, link, here);
        }
        spans.mark("generators");
        if self.world.game_time % 5 == 4 {
            self.java1710_sides(runtime);
        }
        // Their tile entities' data, kept with the world.
        if self.world.game_time % 100 == 53 {
            self.java1710_tiles(runtime);
        }
        spans.mark("tiles");
        // Their world's player where Horizon's is: their mobs go for it, and the sounds near it are heard.
        if self.world.game_time % 5 == 2 {
            self.java1710_player(runtime);
        }
        // Its look every tick, for what is drawn as it looks (LOTR's compass turns with it): sent with their tick's call
        // at the turn's end, one round trip for both.
        let mut look: Option<Vec<horizon_jvm_remote::wire::Value>> = None;
        if self.world.game_time % 5 != 2
            && let Some(([x, y, z], yaw, pitch)) =
                self.player.as_ref().map(|p| ([p.position.x, p.position.y, p.position.z], self.yaw, self.pitch))
        {
            use horizon_jvm_remote::wire::Value::F64;
            look = Some(vec![F64(x), F64(y), F64(z), F64(f64::from(yaw)), F64(f64::from(pitch))]);
        }
        spans.mark("player");
        // A journey their code took the player on from one of its screens (LOTR's map's fast travel): Horizon's player
        // makes it, into the dimension too.
        // Riding one of their mobs: the rider's keys and look steer their mount (it moves there; the stand-in follows,
        // the rider on it). Off it here (sneaking) is off it there, and thrown off there is off it here.
        let ridden = *RIDDEN.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((runtime_id, mob)) = ridden {
            use horizon_jvm_remote::wire::Value::F64;
            let seated = self.seated_passengers(mob).iter().any(|s| s.2);
            let there = runtime.call_with("riding", &[]).unwrap_or_default();
            if !seated || there != runtime_id.to_string() {
                RIDDEN.lock().unwrap_or_else(|e| e.into_inner()).take();
                let _ = runtime.call_with("unride", &[]);
                if seated {
                    self.java1710_off_mount(mob);
                }
            } else if let Some(r) = self.mobs.iter().find(|m| m.id == mob).and_then(|m| m.rider) {
                let jump = if r.jump > 0.0 { f64::from(r.jump) } else if r.jumping { 1.0 } else { 0.0 };
                let _ = runtime.call_with(
                    "steer",
                    &[F64(f64::from(r.forward)), F64(f64::from(r.strafe)), F64(f64::from(r.yaw)), F64(f64::from(r.pitch)), F64(jump)],
                );
                if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mob)
                    && let Some(rider) = m.rider.as_mut()
                {
                    rider.jump = 0.0;
                }
            }
        }
        // The open screen of their client as it changes (dragged, animated), at the window's size.
        if CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed) {
            if runtime.call("guiScreen").is_ok_and(|s| s.is_empty()) {
                // Closed there: the window's goes too (a frame shown after would open it again, never to close).
                self.java1710_gui_closed(runtime);
                self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
            } else {
                self.java1710_gui_size(runtime);
                if let Ok(frame) = runtime.call_with("guiLatest", &[])
                    && !frame.is_empty()
                {
                    self.java1710_show_gui(&frame);
                }
            }
        }
        let went = if self.world.game_time % 10 == 4 { runtime.call_with("travel", &[]).unwrap_or_default() } else { String::new() };
        let parts: Vec<&str> = went.split('|').collect();
        if let [d, x, y, z] = parts[..]
            && let (Ok(d), Ok(x), Ok(y), Ok(z)) = (d.parse::<i32>(), x.parse::<f64>(), y.parse::<f64>(), z.parse::<f64>())
        {
            let command = if d == self.java1710_dimension() {
                format!("tp @s {x} {y} {z}")
            } else if let Some((level, _)) = dimensions().into_iter().find(|(_, id)| *id == d) {
                format!("execute in {level} run tp @s {x} {y} {z}")
            } else if d == 0 {
                format!("execute in minecraft:overworld run tp @s {x} {y} {z}")
            } else {
                String::new()
            };
            if !command.is_empty() {
                note(&format!("their fast travel took the player to {went}: {command}"));
                // Made at the next turn's start, without the runtime held (the new place's chunks come from it).
                *TRAVEL.lock().unwrap_or_else(|e| e.into_inner()) = Some(command);
            }
        }
        spans.mark("riding, screen, travel");
        if self.world.game_time % 20 == 7 {
            self.java1710_commands(runtime);
        }
        // What their code said to the player (a probe's reading, a trader's words): the game's chat.
        if self.world.game_time % 5 == 1
            && let Ok(said) = runtime.call_with("chat", &[])
        {
            for line in said.lines().filter(|l| !l.is_empty()) {
                self.java1710_say(line);
            }
        }
        // What lies in their world (a killed mob's drops): dropped in Horizon's, near the player; far ones are let go.
        if self.world.game_time % 10 == 3
            && let Ok(lying) = runtime.call_with("drops", &[])
        {
            let near = self.player.as_ref().map(|p| [p.position.x, p.position.z]);
            for entry in lying.split(';').filter(|e| !e.is_empty()) {
                let f: Vec<&str> = entry.split(',').collect();
                let [name, meta, count, x, y, z, data] = f[..] else {
                    continue;
                };
                let (Ok(meta), Ok(count), Ok(x), Ok(y), Ok(z)) =
                    (meta.parse::<i64>(), count.parse::<i64>(), x.parse::<f64>(), y.parse::<f64>(), z.parse::<f64>())
                else {
                    continue;
                };
                if near.is_none_or(|[px, pz]| (x - px).abs() > 48.0 || (z - pz).abs() > 48.0) {
                    continue;
                }
                if let Some(stack) = horizon_stack(name, meta, count, data) {
                    let _ = self.spawn_item_own(stack, [x, y, z], 10);
                }
            }
        }
        // The loot their structures put in chests: the chests near the player, once, get what their code stored.
        if self.world.game_time % 20 == 11 && !matches!(self.java1710_dimension(), 0 | i32::MIN) {
            self.java1710_loot(runtime);
        }
        spans.mark("chat, drops, loot");
        // New mobs where their biomes spawn them.
        if self.world.game_time % 100 == 37 {
            self.java1710_spawn(runtime);
        }
        spans.mark("spawning");
        // Their mobs: where they are every tick (as a mob of Horizon's moves, the players' games smoothing it between).
        if self.world.game_time % 2 == 0 {
            self.java1710_summoned(runtime, link);
        }
        spans.mark("summoned");
        self.java1710_mobs(runtime, link);
        spans.mark("mobs");
        // What their code draws on the HUD (LOTR's alignment bar), to the players' games.
        // Every tick: the HUD moves with the player (LOTR's compass turns as they look).
        {
            self.java1710_hud(runtime);
        }
        // The mods' key bindings to the players' Controls (once each).
        if self.world.game_time % 20 == 7 {
            self.java1710_tell_keys(runtime);
        }
        spans.mark("hud, keys");
        // In a level of their own dimensions (Middle-earth), what their code changed there since Horizon had the chunk.
        if self.world.game_time % 5 == 4 {
            self.java1710_changes(runtime, link);
        }
        spans.mark("changes");
        // Their code's turn, and what it changed.
        spans.calls = runtime.child.peer.stats.calls_out;
        let dirty = match look {
            Some(look) => runtime
                .call_many(&[("look", look), ("tick", vec![I32(1)])])
                .and_then(|mut answers| answers.pop().unwrap_or_else(|| Err("no answer to tick".into()))),
            None => runtime.call_with("tick", &[I32(1)]),
        };
        spans.mark("their tick");
        spans.calls = spans.calls.saturating_sub(calls_before) + 1;
        let dirty = match dirty {
            Ok(d) => d,
            Err(e) => {
                // Said the first time and then now and again: a runtime that is gone fails every tick, with the same last lines.
                static FAILED: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
                if FAILED.fetch_add(1, std::sync::atomic::Ordering::Relaxed) % 200 == 0 {
                    log::warn!("1.7.10 mods: their tick failed: {e}");
                }
                return;
            }
        };
        // So many a tick, the rest at the next ones: their generators change thousands of blocks at once, and what a
        // player placed among them was lost with those past the limit.
        const A_TICK: usize = 4096;
        static WAITING: Mutex<(Option<std::path::PathBuf>, std::collections::VecDeque<String>)> = Mutex::new((None, std::collections::VecDeque::new()));
        let now: Vec<String> = {
            let mut waiting = WAITING.lock().unwrap_or_else(|e| e.into_inner());
            if waiting.0.as_ref() != Some(&self.world_root) {
                *waiting = (Some(self.world_root.clone()), Default::default());
            }
            waiting.1.extend(dirty.split(';').filter(|e| !e.is_empty()).map(str::to_owned));
            let n = waiting.1.len().min(A_TICK);
            waiting.1.drain(..n).collect()
        };
        for entry in now.iter().map(String::as_str) {
            let Some((at, now)) = entry.split_once('=') else {
                continue;
            };
            let parts: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = parts[..] else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            // A bed their code put (the player's placing): the native bed, which is slept in as this game's beds are.
            if let Some(bed) = native_bed(self.pack.assets.registry, now) {
                if self.world.block(x, y, z) != bed {
                    let _ = self.world.set(x, y, z, bed);
                    NATIVE_BEDS.lock().unwrap_or_else(|e| e.into_inner()).push(([x, y, z], bed));
                }
                continue;
            }
            // Light alone, put in the air before a lamp of theirs: this game's own light block, taken away with theirs.
            let registry = self.pack.assets.registry;
            let light = now.strip_prefix("minecraft:light|");
            let lit = registry.state(self.world.block(x, y, z)).is_some_and(|s| s.name.as_str() == "minecraft:light");
            if light.is_some() || lit && now.starts_with("minecraft:air|") {
                let want = match light {
                    Some(level) => super::render_control::parse_state(registry, &format!("minecraft:light[level={level}]")).ok(),
                    None => Some(link.air),
                };
                let here = self.world.block(x, y, z);
                if let Some(want) = want
                    && here != want
                    && (lit || here == link.air)
                {
                    let _ = self.world.set(x, y, z, want);
                }
                continue;
            }
            let want = if now.starts_with("minecraft:air|") {
                Some(link.air)
            } else {
                link.to_horizon.get(now).copied()
            };
            let Some(want) = want else {
                continue;
            };
            // A door's upper half: the upper block of the lower half's shape (`<lower>_up`).
            let want = if now.rsplit('|').next().and_then(|m| m.parse::<i32>().ok()).is_some_and(|m| m & 8 != 0) {
                Self::java1710_upper(self.pack.assets.registry, self.world.block(x, y - 1, z)).unwrap_or(want)
            } else {
                want
            };
            let want = self.java1710_over_water([x, y, z], want);
            let here = self.world.block(x, y, z);
            // Horizon's own blocks stay: only the mods' blocks and air are the runtime's to change.
            if here != want && (want == link.air && link.to_runtime.contains_key(&here) || link.to_runtime.contains_key(&want)) {
                let _ = self.world.set(x, y, z, want);
                // A reed under it takes its look for what is above it now (top or not).
                if let Some(fix) = self.java1710_reed_below([x, y, z]) {
                    let _ = self.world.set(x, y - 1, z, fix);
                    known.insert([x, y - 1, z], fix);
                }
                if want == link.air && let Some(t) = TILES.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
                    t.remove(&[x, y, z]);
                }
                known.remove(&[x, y, z]);
                if want != link.air {
                    known.insert([x, y, z], want);
                }
                // A door's lower half changed (turned, opened): its upper half follows.
                let above = self.world.block(x, y + 1, z);
                if let (Some(up), Some(name)) = (
                    Self::java1710_upper(self.pack.assets.registry, want),
                    self.pack.assets.registry.state(above).map(|s| s.name.to_string()),
                ) && name.ends_with("_up")
                    && up != above
                {
                    let _ = self.world.set(x, y + 1, z, up);
                    known.insert([x, y + 1, z], up);
                }
            }
        }
    }

    /// A chest of their structures beside another of its kind, both single here (across a chunk's edge, or set later):
    /// one double chest, as it is there.
    fn java1710_join_chest(&mut self, at: [i32; 3]) {
        let registry = self.pack.assets.registry;
        let kind = self.res.facts().get(self.world.block(at[0], at[1], at[2])).name.to_string();
        if !matches!(kind.as_str(), "minecraft:chest" | "minecraft:trapped_chest") {
            return;
        }
        let state = |facing: &str, half: &str| super::render_control::parse_state(registry, &format!("{kind}[facing={facing},type={half}]")).ok();
        let single = |b: BlockStateId| [(2, "north"), (3, "south"), (4, "west"), (5, "east")].into_iter().find(|(_, f)| state(f, "single") == Some(b)).map(|(m, _)| m);
        let Some(mine) = single(self.world.block(at[0], at[1], at[2])) else {
            return;
        };
        for [dx, dz] in [[1, 0], [-1, 0], [0, 1], [0, -1]] {
            let to = [at[0] + dx, at[1], at[2] + dz];
            if !self.world.loaded(to[0], to[2]) {
                continue;
            }
            let Some(other) = single(self.world.block(to[0], to[1], to[2])) else {
                continue;
            };
            let ((a, am), (b, bm)) = if dx + dz > 0 { ((at, mine), (to, other)) } else { ((to, other), (at, mine)) };
            let (facing, first, second) = chest_pair(dx != 0, am, bm);
            if let (Some(first), Some(second)) = (state(facing, first), state(facing, second)) {
                self.with_level(|l, level, ticks| {
                    // As a door's halves: set as they are, neither changing the other.
                    for (at, state) in [(a, first), (b, second)] {
                        l.set_block(level, ticks, horizon_core::position::BlockPos::new(at[0], at[1], at[2]), state, 18);
                    }
                });
            }
            return;
        }
    }

    /// The upper half's block for a door's lower half (the block named like it with `_up`), if there is one.
    fn java1710_upper(registry: &horizon_world::registry::BlockRegistry, lower: BlockStateId) -> Option<BlockStateId> {
        let name = registry.state(lower)?.name.to_string();
        if name.ends_with("_up") {
            return None;
        }
        super::render_control::parse_state(registry, &format!("{name}_up")).ok()
    }

    /// A right click on one of the mods' mobs (a trader, a pet): the runtime's player clicks it, and a screen
    /// the click opened is shown. `Some` when the mod used the click.
    pub(in crate::game) fn java1710_interact(&mut self, mob: i32) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::I32;
        if self.remote.is_some() {
            return None;
        }
        let runtime_id = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|(_, m)| **m as i32 == mob).map(|(k, _)| *k)?;
        note(&format!("a click on their mob {runtime_id} (stand-in {mob}), a screen of theirs open: {}", CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed)));
        // A click is heard twice (at a place on the mob, then on it): the first opened its screen.
        if CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed) {
            return Some(true);
        }
        let mut guard = lock_interactive()?;
        let runtime = guard.as_mut()?;
        self.java1710_sync_in(runtime);
        // Their client's player clicks it, holding the player's items: the screen the mob's code opens (a trader's, a
        // quest giver's) is streamed; a click that opened none (a mount, a feed) left the items as they are now.
        self.java1710_gui_size(runtime);
        let own = runtime.call_with("guiEntity", &[I32(runtime_id)]).unwrap_or_default();
        // A mount (a horse, a warg): their player rides it, and the acting player its stand-in.
        if let Some(rode) = own.strip_prefix("ride:") {
            self.java1710_sync_out(runtime);
            if rode == "true" {
                RIDDEN.lock().unwrap_or_else(|e| e.into_inner()).replace((runtime_id, mob as u32));
                drop(guard);
                self.start_riding(mob as u32);
            }
            return Some(true);
        }
        if own == "-" {
            self.java1710_sync_out(runtime);
            return Some(true);
        }
        if (own.starts_with('@') || own.split(',').next().is_some_and(|w| w.parse::<i32>().is_ok())) && self.java1710_show_gui(&own) {
            BLOCK_GUI.store(true, std::sync::atomic::Ordering::Relaxed);
            return Some(true);
        }
        let used = runtime.call_with("interact", &[I32(runtime_id)]).ok()? == "true";
        let mut opened = false;
        if let Ok(container) = runtime.call_with("container", &[])
            && serde_json::from_str::<serde_json::Value>(&container)
                .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
        {
            self.java1710_show(&container);
            opened = true;
        }
        (used || opened).then_some(true)
    }

    /// The faces the mods' six nodes have a part on (Electrical Age's cables and lamps), as their blocks' states: what a
    /// player can aim at.
    fn java1710_sides(&mut self, runtime: &mut forge1710::Runtime1710) {
        if self.java1710_dimension() != 0 {
            return;
        }
        let Ok(told) = runtime.call("sides") else {
            return;
        };
        for entry in told.split(';') {
            let Some((at, faces)) = entry.split_once('=') else {
                continue;
            };
            let at: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = at[..] else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            let now = self.world.block(x, y, z);
            let name = self.res.facts().get(now).name.to_string();
            if !name.ends_with(":six_node") {
                continue;
            }
            let (faces, glow) = faces.split_once(',').unwrap_or((faces, "0"));
            let has = |face: &str| faces.contains(&face[..1]);
            let states: Vec<String> = ["down", "east", "north", "south", "up", "volume", "west"]
                .iter()
                .map(|face| format!("{face}={}", has(face)))
                .chain([format!("glow={glow}")])
                .collect();
            let want = super::render_control::parse_state(self.pack.assets.registry, &format!("{name}[{}]", states.join(",")));
            if let Ok(want) = want
                && want != now
            {
                self.with_level(|b, level, ticks| {
                    b.set_block(level, ticks, horizon_core::position::BlockPos::new(x, y, z), want, 2);
                });
            }
        }
    }

    /// Reads every tile entity's data from the runtime and writes the file when it changed.
    fn java1710_tiles(&mut self, runtime: &mut forge1710::Runtime1710) {
        let file = (!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_tiles.txt"));
        Self::java1710_tiles_load(file.as_deref());
        let mut tiles = TILES.lock().unwrap_or_else(|e| e.into_inner());
        let Some(kept) = tiles.as_mut() else {
            return;
        };
        let Ok(now) = runtime.call_with("tiles", &[]) else {
            return;
        };
        let mut changed = false;
        for entry in now.split(';').filter(|e| !e.is_empty()) {
            if let Some((pos, data)) = Self::java1710_tile_line(entry)
                && kept.get(&pos) != Some(&data)
            {
                kept.insert(pos, data);
                changed = true;
            }
        }
        if changed && let Some(file) = file {
            let text: String = kept
                .iter()
                .map(|(p, d)| format!("{},{},{}={d}\n", p[0], p[1], p[2]))
                .collect();
            if let Err(e) = std::fs::write(&file, text) {
                log::warn!("1.7.10 mods: {} was not written: {e}", file.display());
            }
        }
    }

    /// Reads the world's tile data the first time.
    fn java1710_tiles_load(file: Option<&Path>) {
        let mut tiles = TILES.lock().unwrap_or_else(|e| e.into_inner());
        if tiles.is_none() {
            let text = file.and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
            *tiles = Some(text.lines().filter_map(Self::java1710_tile_line).collect());
        }
    }

    /// `x,y,z=hex` as a position and its data.
    fn java1710_tile_line(line: &str) -> Option<([i32; 3], String)> {
        let (at, data) = line.split_once('=')?;
        let p: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
        let [x, y, z] = p[..] else {
            return None;
        };
        (!data.is_empty()).then(|| ([x, y, z], data.to_string()))
    }

    /// Mirrors Horizon's solid blocks around a runtime mob as stone into the runtime, so it walks on the ground
    /// Horizon has (the runtime knows only the mods' blocks); what is not solid there any more is air again.
    fn java1710_ground(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link, at: [i32; 3]) {
        use horizon_jvm_remote::wire::Value::Str;
        // A dimension of theirs has their terrain, Horizon's a copy of it (behind it at times): nothing to give it.
        if !matches!(self.java1710_dimension(), 0 | i32::MIN) {
            return;
        }
        let mut ground = GROUND.lock().unwrap_or_else(|e| e.into_inner());
        // What the runtime was told of each place (solid or open), so only changes are sent; forgotten when too many.
        if ground.len() > 400_000 {
            ground.clear();
        }
        let mut told: Vec<([i32; 3], u8)> = Vec::new();
        let mut entries = String::new();
        for x in at[0] - 2..=at[0] + 2 {
            for z in at[2] - 2..=at[2] + 2 {
                if !self.world.loaded(x, z) {
                    continue;
                }
                // (Up to what a standing banner on the clicked block reaches.)
                for y in at[1] - 3..=at[1] + 4 {
                    let state = self.world.block(x, y, z);
                    // The mods' blocks are kept in step by themselves; vanilla's are ground, mapped or not (the
                    // runtime's own terrain is not Horizon's: a wall built here is air there, and the reverse).
                    if link.to_runtime.get(&state).is_some_and(|(n, _)| !n.starts_with("minecraft:")) {
                        continue;
                    }
                    let full = self.res.facts().get(state).name.to_string();
                    let name = full.strip_prefix("minecraft:").unwrap_or(&full);
                    // What a mob walks through: air, fluids, plants, snow layers, small things.
                    const SOFT: [&str; 16] = [
                        "air", "cave_air", "void_air", "water", "lava", "short_grass", "tall_grass", "fern", "large_fern", "snow", "fire",
                        "soul_fire", "torch", "wall_torch", "dead_bush", "sugar_cane",
                    ];
                    const SOFT_PARTS: [&str; 22] = [
                        "flower", "poppy", "dandelion", "tulip", "orchid", "allium", "bluet", "daisy", "sapling", "vine", "rail", "sign",
                        "button", "lever", "carpet", "mushroom", "seagrass", "kelp", "bush", "web", "pressure_plate", "crop",
                    ];
                    let solid = state != link.air && !SOFT.contains(&name) && !SOFT_PARTS.iter().any(|n| name.contains(n));
                    // Lava is put there too: their mobs burn in it, and keep out of it, by their own rules.
                    // As the 1.7.10 block it is where that matters (a plant is placed and grows only on grass or dirt).
                    let (kind, as_old) = match name {
                        "lava" => (2, full.as_str()),
                        _ if !solid => (0, "minecraft:stone"),
                        "grass_block" => (3, "minecraft:grass"),
                        "dirt" | "coarse_dirt" | "podzol" => (4, "minecraft:dirt"),
                        "farmland" | "sand" | "gravel" => (5 + (name.len() % 8) as u8, full.as_str()),
                        _ => (1, "minecraft:stone"),
                    };
                    if ground.get(&[x, y, z]) != Some(&kind) {
                        // The runtime keeps what it has there (its own grass under its plants): only open ground is filled.
                        entries.push_str(&format!("{x},{y},{z},{},{as_old};", solid as i32));
                        told.push(([x, y, z], kind));
                    }
                }
            }
        }
        if !entries.is_empty() && runtime.call_with("grounds", &[Str(entries)]).is_ok() {
            ground.extend(told);
        }
    }

    /// The mods' mobs live in the runtime; each has a Horizon mob without AI as its stand-in, which
    /// follows its position and facing, goes when it dies, and whose hurts are forwarded to it.
    /// (The stand-in's looks are a villager, cow, pig or chicken by the mob's size; their own models
    /// are the next step.)
    fn java1710_mobs(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link) {
        use horizon_core::geometry::Vec3;
        use horizon_jvm_remote::wire::Value::I32;
        const FULL: f32 = 1000.0;
        // Where this part's time goes, for a slow turn's line (`MOB_PARTS`).
        let mut took: HashMap<&'static str, Duration> = HashMap::new();
        let mut clock = std::time::Instant::now();
        let mut lap = |what: &'static str, took: &mut HashMap<&'static str, Duration>| {
            let now = std::time::Instant::now();
            *took.entry(what).or_default() += now - clock;
            clock = now;
        };
        let Ok(list) = runtime.call_with("entities", &[]) else {
            return;
        };
        lap("entities", &mut took);
        let mut proxies = PROXIES.lock().unwrap_or_else(|e| e.into_inner());
        let mut seen = Vec::new();
        let mut natives = Vec::new();
        let mut shown_now = std::collections::HashSet::new();
        let mut dying: Vec<u32> = Vec::new();
        let now = self.world.game_time as i64;
        let mut hurts: Vec<(i32, f32, bool, bool)> = Vec::new();
        let mut moves: Vec<(i32, Vec3)> = Vec::new();
        let mut names: Vec<(i32, String)> = Vec::new();
        let mut leads: Vec<(i32, String)> = Vec::new();
        for entry in list.split(';').filter(|e| !e.is_empty()) {
            let f: Vec<&str> = entry.split(',').collect();
            if f.len() < 10 {
                continue;
            }
            let Ok(id) = f[0].parse::<i32>() else {
                continue;
            };
            let v: Vec<f64> = f[2..].iter().filter_map(|n| n.parse().ok()).collect();
            if v.len() < 8 {
                continue;
            }
            // A block their own code draws, or a notice of theirs (`Tiles1710`, `Popups1710`): shown, no entity.
            if f[1].starts_with("horizon.") {
                shown_now.insert(id);
                let had = SHOWN.lock().unwrap_or_else(|e| e.into_inner()).get(&id).map(|s| (s.pitch, s.model.clone()));
                let ask = had.as_ref().is_none_or(|(pitch, model)| model.is_none() || (pitch - v[4]).abs() > 4.0)
                    // (The mods' own particles are one model, another each tick.)
                    || f[1] == "horizon.particles"
                    || (self.world.game_time + i64::from(id)) % 40 == 0;
                let model = if ask { self.java1710_model(runtime, id, f[1], true) } else { None };
                let (pitch, model) = match (ask, had) {
                    (false, Some((pitch, had))) => (pitch, had),
                    (_, had) => (v[4], model.or_else(|| had.and_then(|(_, m)| m))),
                };
                SHOWN.lock().unwrap_or_else(|e| e.into_inner()).insert(id, ShownThing { spin: f[1].starts_with("horizon.spin"), at: glam::DVec3::new(v[0], v[1], v[2]), yaw: v[3] as f32, pitch, model });
                continue;
            }
            // A falling block (sand, gravel): not shown; where it lands comes back as a block of theirs.
            if f[1] == "FallingSand" {
                continue;
            }
            // An item frame or a painting (a structure's): Horizon's own, with what it shows; the runtime's is let go.
            if matches!(f[1], "ItemFrame" | "Painting") {
                let mut done = NATIVE.lock().unwrap_or_else(|e| e.into_inner());
                natives.push(id);
                if !done.contains(&id) {
                    done.insert(id);
                    drop(done);
                    if let Ok(text) = runtime.call_with("hanging", &[I32(id)])
                        && self.java1710_native_hanging(&text)
                    {
                        let _ = runtime.call_with("async", &[horizon_jvm_remote::wire::Value::Str("despawn".into()), I32(id)]);
                    }
                }
                continue;
            }
            // A vanilla creature (sheep, pig, zombie ...): Horizon's own, with its own looks and ways; the runtime's is let go.
            if let Some(kind) = native_mob(f[1]) {
                // Once: the runtime's copy may take a moment to go, and must not make another each time it is seen.
                let mut done = NATIVE.lock().unwrap_or_else(|e| e.into_inner());
                natives.push(id);
                // Their world may not have saved its letting go (the game closed first): one taken before is let go
                // again, not made again.
                let own = f.get(13).copied().unwrap_or("");
                if !done.contains(&id) && (taken(&self.world_root, own) || self.spawn_mob_raw(kind, [v[0], v[1], v[2]], false).is_some()) {
                    take(&self.world_root, own);
                    done.insert(id);
                    let _ = runtime.call_with("async", &[horizon_jvm_remote::wire::Value::Str("despawn".into()), I32(id)]);
                }
                continue;
            }
            seen.push(id);
            // The ground under it, kept in the runtime: every few ticks only (it is many block lookups a mob). A thing flying
            // (a bolt, an arrow) has it every tick, where it is and where it goes next, or it flies through Horizon's ground
            // (the runtime's own terrain is not Horizon's) and never sticks in it.
            let flying = f
                .get(10)
                .is_some_and(|l| *l == "0")
                .then(|| proxies.get(&id).and_then(|mob| self.mobs.iter().find(|m| m.id == *mob)).map(|m| Vec3::new(v[0], v[1], v[2]).subtract(m.position)))
                .flatten()
                .filter(|d| d.length() > 0.05);
            // A mob standing where it stood has the ground it had (sent again now and then, for blocks changed around it).
            static GROUNDED: std::sync::LazyLock<Mutex<HashMap<i32, ([i32; 3], i64)>>> = std::sync::LazyLock::new(Default::default);
            let block = [v[0].floor() as i32, v[1].floor() as i32, v[2].floor() as i32];
            let due = {
                let mut grounded = GROUNDED.lock().unwrap_or_else(|e| e.into_inner());
                if grounded.len() > 4096 {
                    grounded.clear();
                }
                let now = self.world.game_time;
                let due = grounded.get(&id).is_none_or(|(at, when)| *at != block || now - when >= 60);
                if due {
                    grounded.insert(id, (block, now));
                }
                due
            };
            if due || !proxies.contains_key(&id) || flying.is_some() {
                self.java1710_ground(runtime, link, [v[0].floor() as i32, v[1].floor() as i32, v[2].floor() as i32]);
            }
            if let Some(d) = flying {
                let ahead = Vec3::new(v[0], v[1], v[2]).add_vector(d);
                self.java1710_ground(runtime, link, [ahead.x.floor() as i32, ahead.y.floor() as i32, ahead.z.floor() as i32]);
            }
            lap("ground", &mut took);
            let at = Vec3::new(v[0], v[1], v[2]);
            // Not a living thing (a portal, a projectile): drawn by its model only, and nothing to bump into.
            let living = f.get(10).is_none_or(|l| *l != "0");
            let new_here = !proxies.contains_key(&id);
            let mine = match proxies.get(&id).copied() {
                Some(mob) => {
                    if !living {
                        THINGS.lock().unwrap_or_else(|e| e.into_inner()).insert(mob, id);
                    }
                    mob
                }
                None => {
                    // A mob of theirs is shown as its own type (`lotr:hobbit`: its name, its egg, no villager's screen),
                    // a vanilla look-alike only when it has none.
                    let own = living
                        .then(|| {
                            MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|m| {
                                m.entities.iter().find(|(_, n)| n.as_str() == f[1]).map(|(id, _)| id.clone())
                            })
                        })
                        .flatten();
                    let kind = if living { stand_in(f[1], v[6], v[7]) } else { "minecraft:bat" };
                    let spawned = own.as_deref().and_then(|own| self.spawn_mob_raw(own, [v[0], v[1], v[2]], true));
                    let Some(mob) = spawned.or_else(|| self.spawn_mob_raw(kind, [v[0], v[1], v[2]], true)) else {
                        continue;
                    };
                    if !living {
                        note(&format!("a thing of theirs, {}, made at {:.2},{:.2},{:.2} (the runtime's entity)", f[1], v[0], v[1], v[2]));
                    }
                    if living {
                        self.died.insert(mob);
                    }
                    if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mob) {
                        m.no_ai = true;
                        m.silent = true;
                        // Its health is the runtime's mob's, shown as it is. Horizon's damage to it (an arrow, a wolf, an
                        // explosion) is told to the runtime (`SHOWN_HEALTH`); it never dies of it here (no loot, no
                        // experience of Horizon's: `died`), the runtime's mob does.
                        m.health = if living { (v[5] as f32).max(0.5) } else { FULL };
                        if living {
                            SHOWN_HEALTH.lock().unwrap_or_else(|e| e.into_inner()).insert(mob, m.health);
                        }
                        // Not shown until its own model is: no stand-in's look flashes (or stays) in it.
                        // Invisible by itself (no effect on it: no swirls, nothing to drink milk against).
                        m.extra.stand_in = true;
                        m.invisible = true;
                        m.needs_sync = true;
                        // A stand-in is not the mob: it does not burn in the sun (an orc's look is a zombie's) nor take fire's damage.
                        let kind = std::sync::Arc::make_mut(&mut m.kind);
                        kind.flags.fire_immune = true;
                    }
                    proxies.insert(id, mob);
                    mob
                }
            };
            // A thing's look changes as it goes (a portal grows and turns): read again now and then.
            // A projectile's model is drawn at its pitch (an arrow's renderer tilts it as it flies): drawn again as that turns.
            static PITCHES: std::sync::LazyLock<Mutex<HashMap<i32, f64>>> = std::sync::LazyLock::new(Default::default);
            let tilted = !living && {
                let mut pitches = PITCHES.lock().unwrap_or_else(|e| e.into_inner());
                let moved = pitches.get(&id).is_none_or(|p| (p - v[4]).abs() > 4.0);
                if moved {
                    pitches.insert(id, v[4]);
                }
                if pitches.len() > 4096 {
                    pitches.clear();
                }
                moved
            };
            lap("stand-ins", &mut took);
            let refresh = !living && (tilted || (self.world.game_time + i64::from(id)) % 40 == 0);
            let wearing = WEARING.lock().unwrap_or_else(|e| e.into_inner()).contains_key(&mine);
            // One with no model yet (being drawn, or none could be) asks for it every 10th tick, not every tick: each ask is a
            // call or two to the runtime, and a hundred of them a tick added up.
            let wearing = wearing || (self.world.game_time + i64::from(id)) % 10 != 0 && !new_here;
            // A mob's look of its own (one hobbit's skin of the several, an orc's armour and weapon): asked when it comes
            // and every 5 s after (it picks up a sword, puts on a helmet), and read again when it changed.
            let look = (living && (!wearing || (self.world.game_time + i64::from(id)) % 100 == 0))
                .then(|| runtime.call_with("lookOf", &[horizon_jvm_remote::wire::Value::I32(id)]).ok())
                .flatten()
                .filter(|k| !k.is_empty());
            // Their look not made yet (a mob just come): its model waits for it, rather than shown in its kind's look a moment.
            let look_pending = look.as_deref() == Some("?");
            let look = look.filter(|k| k != "?");
            let changed = look.as_ref().is_some_and(|k| LOOKS.lock().unwrap_or_else(|e| e.into_inner()).get(&mine) != Some(k));
            // A thing the crosshair meets has a look of its own (each banner its own arms), not its kind's: a banner whose
            // next look was not drawn yet was shown as the last banner that was.
            let own_look = !living && v.get(15).is_some_and(|met| *met != 0.0);
            let cached_as = match &look {
                Some(k) => format!("{}|{k}", f[1]),
                None if own_look => format!("{}#{id}", f[1]),
                None => f[1].to_string(),
            };
            // A flying thing turned: its model at that tilt, by kind and tilt in 10° steps (each bolt of a kind drawn once a
            // tilt, not each one each time it turns).
            let tilt_key = (tilted && flying.is_some()).then(|| format!("{}@{}", f[1], (v[4] / 10.0).round() as i32));
            if (refresh || !wearing || changed)
                && !look_pending
                && let Some(model) = self.java1710_model(runtime, id, tilt_key.as_deref().unwrap_or(&cached_as), !living && tilt_key.is_none())
            {
                if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mine) {
                    m.invisible = true;
                }
                WEARING.lock().unwrap_or_else(|e| e.into_inner()).insert(mine, model);
                if let Some(k) = look {
                    LOOKS.lock().unwrap_or_else(|e| e.into_inner()).insert(mine, k);
                }
            }
            lap("looks and models", &mut took);
            let mut hurt = false;
            if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mine) {
                // Where the runtime's mob is this tick; unless something here put the stand-in elsewhere since (`/tp`): the
                // runtime's goes there.
                static PUT_AT: std::sync::LazyLock<Mutex<HashMap<u32, Vec3>>> = std::sync::LazyLock::new(Default::default);
                let mut put_at = PUT_AT.lock().unwrap_or_else(|e| e.into_inner());
                if put_at.len() > 4096 {
                    put_at.clear();
                }
                let taken = put_at.get(&mine).is_some_and(|was| m.position.subtract(*was).length() > PUT_ELSEWHERE);
                let at = if taken { m.position } else { at };
                if taken {
                    moves.push((id, at));
                }
                put_at.insert(mine, at);
                drop(put_at);
                m.previous = m.position;
                m.position = at;
                m.velocity = Vec3::new(0.0, 0.0, 0.0);
                // Its look: the head where it looks, the body following as theirs does (`renderYawOffset`).
                let yaw = v[3] as f32;
                m.yaw = yaw;
                m.body_yaw = v.get(9).filter(|_| living).map_or(yaw, |b| *b as f32);
                m.head_yaw = v.get(10).filter(|_| living).map_or(yaw, |h| *h as f32);
                m.head_pitch = v[4] as f32;
                if living {
                    let swinging = v.get(11).is_some_and(|s| *s != 0.0);
                    let mut swings = SWINGS.lock().unwrap_or_else(|e| e.into_inner());
                    let swing = swings.entry(mine).or_insert((false, i64::MIN / 2));
                    if swinging && !swing.0 {
                        swing.1 = now;
                    }
                    swing.0 = swinging;
                }
                m.no_gravity = true;
                m.fire_ticks = 0;
                // A thing (a portal, a banner) is not knocked back nor flashes red when hit: its runtime says what a hit does.
                if !living {
                    m.hurt_time = 0;
                    // Its stand-in is a bat, which hangs from the block over it when it rests: a banner went into the ground.
                    horizon_client::mobs::bat::set_resting(m, false);
                } else {
                    // Hurt in their world (an orc's blow to a hobbit, the player's hit): it flashes red here as it does there.
                    static HEALTH: std::sync::LazyLock<Mutex<HashMap<i32, f64>>> = std::sync::LazyLock::new(Default::default);
                    let mut health = HEALTH.lock().unwrap_or_else(|e| e.into_inner());
                    if health.get(&id).is_some_and(|was| v[5] < *was - 0.01) && m.hurt_time == 0 {
                        m.hurt_time = 10;
                        // The hurt the players' games are told of (the red flash there): a hit of their world's.
                        if m.last_damage.as_ref().is_none_or(|(_, at)| *at != now) {
                            m.last_damage = Some((horizon_client::mobs::Damage::of(horizon_client::mobs::DamageKind::Generic), now));
                        }
                    }
                    health.insert(id, v[5]);
                    // Its health is the runtime's mob's (a health bar shows it); dead there, it dies here: the fall of a
                    // death, with nothing of Horizon's dropped (its drops are the runtime's, `World1710.FELL`).
                    // Damage Horizon dealt it since (not the melee hit, which is the runtime's already): the runtime's mob
                    // takes it. Only what something did to it (a projectile, a mob, an explosion, magic, /kill): its own
                    // fire, water and walls are its world's to deal.
                    let shown = SHOWN_HEALTH.lock().unwrap_or_else(|e| e.into_inner()).get(&mine).copied();
                    if let Some(shown) = shown
                        && m.health < shown - 0.01
                    {
                        use horizon_client::mobs::DamageKind as K;
                        let damage = m.last_damage.as_ref().map(|(d, _)| d);
                        let kill = damage.is_some_and(|d| matches!(d.kind, K::GenericKill | K::OutOfWorld));
                        let dealt = damage.is_some_and(dealt_by_something);
                        if dealt {
                            let by_player = damage.is_some_and(|d| matches!(d.attacker, Some(horizon_client::mobs::Who::Player)));
                            hurts.push((id, shown - m.health, by_player, kill));
                        }
                    }
                    if v[5] > 0.0 {
                        m.health = v[5] as f32;
                        m.death_time = 0;
                    } else {
                        dying.push(mine);
                    }
                    SHOWN_HEALTH.lock().unwrap_or_else(|e| e.into_inner()).insert(mine, m.health.max(0.0));
                    // Its lead here (the player's, or a fence's knot) is its lead there: their mob follows it there.
                    static LEASHED: std::sync::LazyLock<Mutex<HashMap<u32, String>>> = std::sync::LazyLock::new(Default::default);
                    let lead = match m.extra.leash {
                        Some(horizon_client::mobs::leash::Holder::Player) => "p".to_string(),
                        Some(horizon_client::mobs::leash::Holder::Knot([x, y, z])) => format!("k,{x},{y},{z}"),
                        _ => String::new(),
                    };
                    {
                        let mut leashed = LEASHED.lock().unwrap_or_else(|e| e.into_inner());
                        if leashed.get(&mine).map_or(!lead.is_empty(), |was| *was != lead) {
                            leashed.insert(mine, lead.clone());
                            leads.push((id, lead));
                        }
                    }
                    // A name given it here (a name tag) is its name there too (kept, shown as their game shows names).
                    static NAMED: std::sync::LazyLock<Mutex<HashMap<u32, String>>> = std::sync::LazyLock::new(Default::default);
                    if let Some(name) = m.custom_name.clone() {
                        let mut named = NAMED.lock().unwrap_or_else(|e| e.into_inner());
                        if named.get(&mine) != Some(&name) {
                            named.insert(mine, name.clone());
                            names.push((id, name));
                        }
                    }
                }
                // The hitbox of the runtime's entity (a hobbit is not as tall as the villager standing in for it; a banner is
                // a block wide and three high, not a bat).
                let thing = (!living && v.len() >= 16).then(|| ([[v[9], v[10], v[11]], [v[12], v[13], v[14]]], v[15] != 0.0));
                SIZES.lock().unwrap_or_else(|e| e.into_inner()).insert(mine, OwnSize { width: v[6] as f32, height: v[7] as f32, thing });
                own_size(m);
                if !living && m.health < FULL - 0.01 {
                    // (Not what its own place does to the stand-in: one on a wall is half inside it, and "suffocates".)
                    hurt = m.last_damage.as_ref().is_some_and(|(d, _)| dealt_by_something(d));
                    m.health = FULL;
                }
            }
            if hurt {
                match runtime.call_with("attack", &[I32(id)]).ok().and_then(|h| h.parse::<f32>().ok()) {
                    Some(h) if h > 0.0 => {}
                    _ => {
                        self.remove_mob_now(mine, true);
                        proxies.remove(&id);
                    }
                }
            }
        }
        lap("moves", &mut took);
        for (id, lead) in leads {
            let _ = runtime.call_with("leash", &[I32(id), horizon_jvm_remote::wire::Value::Str(lead)]);
        }
        for (id, to) in moves {
            use horizon_jvm_remote::wire::Value::F64;
            // The ground there first, or it falls through it.
            self.java1710_ground(runtime, link, [to.x.floor() as i32, to.y.floor() as i32, to.z.floor() as i32]);
            let _ = runtime.call_with("place", &[I32(id), F64(to.x), F64(to.y), F64(to.z)]);
        }
        for (id, name) in names {
            let _ = runtime.call_with("name", &[I32(id), horizon_jvm_remote::wire::Value::Str(name)]);
        }
        for (id, amount, by_player, kill) in hurts {
            let _ = runtime.call_with("hurt", &[I32(id), horizon_jvm_remote::wire::Value::F64(f64::from(amount)), I32(i32::from(by_player)), I32(i32::from(kill))]);
        }
        for mob in dying {
            // Not killed here (no loot, no experience: `mob_died` is the runtime's), dying as one: twenty ticks down.
            self.died.insert(mob);
            if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mob) {
                m.health = 0.0;
                m.death_time = (m.death_time + 1).min(19);
            }
        }
        NATIVE.lock().unwrap_or_else(|e| e.into_inner()).retain(|id| natives.contains(id));
        // Said now and then, for a log to tell whether mobs exist in the runtime and are shown.
        if self.world.game_time % 1200 == 0 {
            note(&format!("{} entit(ies) in their world, {} shown, level {}, tick {}", seen.len(), proxies.len(), self.dim.id(), self.world.game_time));
        }
        SHOWN.lock().unwrap_or_else(|e| e.into_inner()).retain(|id, _| shown_now.contains(id));
        // Gone from the runtime: dead.
        WEARING.lock().unwrap_or_else(|e| e.into_inner()).retain(|mob, _| proxies.values().any(|p| p == mob));
        LOOKS.lock().unwrap_or_else(|e| e.into_inner()).retain(|mob, _| proxies.values().any(|p| p == mob));
        SIZES.lock().unwrap_or_else(|e| e.into_inner()).retain(|mob, _| proxies.values().any(|p| p == mob));
        let gone: Vec<i32> = proxies.keys().copied().filter(|k| !seen.contains(k)).collect();
        for id in gone {
            if let Some(mob) = proxies.remove(&id) {
                self.remove_mob_now(mob, true);
            }
            let own = format!("#{id}");
            MODELS.lock().unwrap_or_else(|e| e.into_inner()).retain(|name, _| !name.ends_with(&own));
        }
        lap("hurts, leads, gone", &mut took);
        let mut parts: Vec<(&'static str, Duration)> = took.into_iter().collect();
        parts.sort_by(|a, b| b.1.cmp(&a.1));
        *MOB_PARTS.lock().unwrap_or_else(|e| e.into_inner()) = parts;
    }

    /// Whether mob `mob` stands in for one of the runtime's living ones (its hits are the runtime's to deal).
    pub(in crate::game) fn java1710_proxied(&self, mob: u32) -> bool {
        PROXIES.lock().unwrap_or_else(|e| e.into_inner()).values().any(|m| *m == mob)
    }

    /// The player hits the stand-in of a thing of theirs (a banner, a portal): not a mob here (no red flash, no knockback),
    /// the runtime's entity is hit, which says what a hit does (a banner drops as its item). True when it was one.
    pub(in crate::game) fn java1710_hit(&mut self, mob: u32) -> bool {
        use horizon_jvm_remote::wire::Value::I32;
        let thing = THINGS.lock().unwrap_or_else(|e| e.into_inner()).get(&mob).copied();
        let Some(id) = thing else {
            // One of their mobs: the runtime's player hits the runtime's mob (its weapon, its damage, its knockback);
            // the flash, the health and the death come back with the mob's next state.
            let Some(id) = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|(_, m)| **m == mob).map(|(id, _)| *id) else {
                return false;
            };
            let Some(mut guard) = lock_interactive() else {
                return true;
            };
            let Some(runtime) = guard.as_mut() else {
                return true;
            };
            let left = runtime.call_with("attack", &[I32(id)]).ok().and_then(|h| h.parse::<f32>().ok());
            drop(guard);
            let now = self.world.game_time as i64;
            if let Some(m) = self.mobs.iter_mut().find(|m| m.id == mob) {
                if left.is_some_and(|h| h < m.health - 0.01) && m.hurt_time == 0 {
                    m.hurt_time = 10;
                    // The player's hit, as the players' games are told of it (the red flash, the hit's sound).
                    m.last_damage = Some((
                        horizon_client::mobs::Damage {
                            kind: horizon_client::mobs::DamageKind::PlayerAttack,
                            attacker: Some(horizon_client::mobs::Who::Player),
                            from: None,
                            attacker_species: None,
                            direct: false,
                            direct_on_fire: false,
                        },
                        now,
                    ));
                }
                if let Some(h) = left.filter(|h| *h > 0.0) {
                    m.health = h;
                    SHOWN_HEALTH.lock().unwrap_or_else(|e| e.into_inner()).insert(mob, h);
                }
            }
            return true;
        };
        let Some(mut guard) = lock_interactive() else {
            return true;
        };
        let Some(runtime) = guard.as_mut() else {
            return true;
        };
        let alive = runtime.call_with("attack", &[I32(id)]).ok().and_then(|h| h.parse::<f32>().ok()).is_some_and(|h| h > 0.0);
        drop(guard);
        if !alive {
            THINGS.lock().unwrap_or_else(|e| e.into_inner()).remove(&mob);
            PROXIES.lock().unwrap_or_else(|e| e.into_inner()).retain(|_, m| *m != mob);
            self.remove_mob_now(mob, false);
        }
        true
    }

    /// A mod's mob made here (summoned, from an egg): its entity type is a stand-in, and the runtime's entity is the mob, made
    /// where the type stands (then shown as any of theirs).
    fn java1710_summoned(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link) {
        use horizon_jvm_remote::wire::Value::{F64, Str};
        let names = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|m| m.entities.clone()).unwrap_or_default();
        let with = std::mem::take(&mut *SUMMONED_WITH.lock().unwrap_or_else(|e| e.into_inner()));
        if names.is_empty() {
            return;
        }
        // (A mob shown for one of the runtime's is of that type too: not made again.)
        let shown: std::collections::HashSet<u32> = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).values().copied().collect();
        let made: Vec<(u32, String, [f64; 3])> = self
            .mobs
            .iter()
            .filter(|m| !shown.contains(&m.id))
            .filter_map(|m| names.get(&m.kind.id).map(|name| (m.id, name.clone(), [m.position.x, m.position.y, m.position.z])))
            .collect();
        for (id, name, at) in made {
            self.remove_mob_now(id, true);
            // The ground there first, or it falls through it (their own terrain is another).
            self.java1710_ground(runtime, link, at.map(|c| c.floor() as i32));
            let made = {
                let data = with.iter().find(|(of, _)| *of == id).map(|(_, nbt)| nbt.clone()).unwrap_or_default();
                runtime.call_with("spawn", &[Str(name.clone()), F64(at[0]), F64(at[1]), F64(at[2]), Str(data)])
            };
            note(&format!("summoned {name} at {at:?}: the runtime made {made:?}"));
        }
    }

    /// The runtime's dimension of the level Horizon's player is in: the mods' own level's, the overworld's (0), or the one
    /// the level is generated from (a world made as the mods' world type has the mods' dimension as its overworld). `i32::MIN`
    /// for a level the runtime has none for.
    pub(in crate::game) fn java1710_dimension(&self) -> i32 {
        static SEEN: Mutex<Option<(PathBuf, String, i32)>> = Mutex::new(None);
        let here = self.dim.id().to_string();
        if let Some(d) = SEEN.lock().unwrap_or_else(|e| e.into_inner()).as_ref().filter(|(root, level, _)| *root == self.world_root && *level == here).map(|(_, _, d)| *d) {
            return d;
        }
        let dim = self.java1710_dimension_of(&here);
        if !self.world_root.as_os_str().is_empty() {
            *SEEN.lock().unwrap_or_else(|e| e.into_inner()) = Some((self.world_root.clone(), here, dim));
        }
        dim
    }

    /// The 1.7.10 dimension of Horizon's level `here` (a mod's, by its id or its generator; the overworld 0); MIN_VALUE for
    /// none of theirs.
    fn java1710_dimension_of(&self, here: &str) -> i32 {
        let ours = dimensions();
        let from_generator = || -> Option<i32> {
            let settings = horizon_client::save::world_gen_settings(&self.world_root)?;
            let stem = horizon_client::scoreboard::tag_to_json(settings.get("dimensions")?.get(&here)?);
            let generator = stem["generator"]["type"].as_str()?;
            ours.iter().find(|(level, _)| level == generator).map(|(_, d)| *d)
        };
        ours
            .iter()
            .find(|(level, _)| *level == here)
            .map(|(_, d)| *d)
            .or_else(from_generator)
            .unwrap_or(if here == "minecraft:overworld" { 0 } else { i32::MIN })
    }

    /// Natural spawning: now and then a mob their biome spawns (animals by day, monsters in the dark) a little way from the
    /// player, in the dimensions the mods add (Horizon's own overworld has its mobs), up to a few at a time.
    fn java1710_spawn(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::{F64, I32, Str};
        static SEED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0x9E37_79B9_7F4A_7C15);
        let time = self.world.game_time as u64;
        let next = || {
            let mut x = SEED.load(std::sync::atomic::Ordering::Relaxed) ^ time;
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            SEED.store(x, std::sync::atomic::Ordering::Relaxed);
            x
        };
        let Some((px, py, pz)) = self.player.as_ref().map(|p| (p.position.x, p.position.y, p.position.z)) else {
            return;
        };
        let Some(dim) = Some(self.java1710_dimension()).filter(|d| *d != i32::MIN) else {
            return;
        };
        // (Those left far behind stay in their world, saved with its land as in their own game: only their stand-ins go,
        // `java1710_mobs`. Taken out of it one by one before, each waiting for their server's tick, the turn stood still for
        // seconds, and a village left had nobody in it when its player came back.)
        if PROXIES.lock().unwrap_or_else(|e| e.into_inner()).len() >= 12 {
            return;
        }
        let angle = (next() % 3600) as f64 / 3600.0 * std::f64::consts::TAU;
        let distance = 20.0 + (next() % 20) as f64;
        let x = (px + angle.cos() * distance).floor() as i32;
        let z = (pz + angle.sin() * distance).floor() as i32;
        if !self.world.loaded(x, z) {
            return;
        }
        let top = py.floor() as i32 + 16;
        let Some(y) = (top - 32..=top).rev().find(|&y| self.world.block(x, y, z).0 != 0 && self.world.block(x, y + 1, z).0 == 0 && self.world.block(x, y + 2, z).0 == 0) else {
            return;
        };
        let light = self.world.light(x, y + 1, z);
        let dark = (light >> 4).max(light & 15) <= 7;
        let Ok(list) = runtime.call_with("spawnable", &[I32(dim), I32(x), I32(z)]) else {
            return;
        };
        let wanted = if dark { 'm' } else { 'c' };
        let choices: Vec<(&str, u64)> = list
            .split(';')
            .filter_map(|e| {
                let f: Vec<&str> = e.split('|').collect();
                (f.len() == 3 && f[0].starts_with(wanted)).then(|| (f[1], f[2].parse().unwrap_or(1)))
            })
            .collect();
        let total: u64 = choices.iter().map(|c| c.1).sum();
        if total == 0 {
            if self.world.game_time % 1200 == 37 {
                note(&format!("nothing to spawn here ({}): the biome lists {list:?}", if dark { "dark" } else { "light" }));
            }
            return;
        }
        let mut roll = next() % total;
        for (name, weight) in choices {
            if roll < weight {
                let _ = runtime.call_with("spawn", &[Str(name.into()), F64(x as f64 + 0.5), F64(y as f64 + 1.0), F64(z as f64 + 0.5)]);
                return;
            }
            roll -= weight;
        }
    }

    /// The runtime's player takes Horizon's place and look; what its mobs did to it hurts Horizon's, and the sounds their code
    /// played near it (the mods' own) are played here.
    /// What the mods' code changed in their own dimensions' worlds (`changes`), in the level of that dimension when it is
    /// the one in place: there all the terrain is theirs, so every change is.
    fn java1710_changes(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link) {
        let Some(dim) = Some(self.java1710_dimension()).filter(|d| *d != i32::MIN) else {
            return;
        };
        // The native beds their beds became: one broken here is broken in the runtime too (its other half goes with it).
        {
            use horizon_jvm_remote::wire::Value::{I32, Str};
            let mut beds = NATIVE_BEDS.lock().unwrap_or_else(|e| e.into_inner());
            beds.retain_mut(|(at, state)| {
                if !self.world.loaded(at[0], at[2]) {
                    return true;
                }
                // Lain in (`occupied`), it is the same bed: only another block there is a broken one.
                let now = self.world.block(at[0], at[1], at[2]);
                if now == *state || self.res.facts().get(now).name == self.res.facts().get(*state).name {
                    *state = now;
                    return true;
                }
                let _ = runtime.call_with("set", &[I32(at[0]), I32(at[1]), I32(at[2]), Str("minecraft:air".into()), I32(0)]);
                false
            });
        }
        let Ok(changed) = runtime.call("changes") else {
            return;
        };
        // Changes where Horizon's chunk was not there yet (the runtime made and decorated its chunk first, and a
        // plant there that could not stay broke): kept, and made once the chunk is.
        static PENDING: Mutex<Option<std::collections::HashMap<(i32, i32, i32, i32), String>>> = Mutex::new(None);
        let mut entries: Vec<String> = Vec::new();
        {
            let mut pending = PENDING.lock().unwrap_or_else(|e| e.into_inner());
            let pending = pending.get_or_insert_with(Default::default);
            pending.retain(|&(d, x, y, z), now| {
                if d == dim && self.world.loaded(x, z) {
                    entries.push(format!("{d}:{x},{y},{z}={now}"));
                    false
                } else {
                    true
                }
            });
            for entry in changed.split(';').filter(|e| !e.is_empty()) {
                let parsed = entry.split_once('=').and_then(|(at, now)| {
                    let (d, at) = at.split_once(':')?;
                    let p: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
                    Some((d.parse::<i32>().ok()?, *p.first()?, *p.get(1)?, *p.get(2)?, now))
                });
                match parsed {
                    Some((d, x, y, z, now)) if d == dim && !self.world.loaded(x, z) => {
                        if pending.len() < 200_000 {
                            pending.insert((d, x, y, z), now.to_string());
                        }
                    }
                    _ => entries.push(entry.to_string()),
                }
            }
        }
        let registry = self.pack.assets.registry;
        for entry in entries.iter().map(String::as_str) {
            let Some((at, now)) = entry.split_once('=') else {
                continue;
            };
            let Some((d, at)) = at.split_once(':') else {
                continue;
            };
            if d.parse::<i32>().ok() != Some(dim) {
                continue;
            }
            let parts: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = parts[..] else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            // A door of theirs (as its structure put it): Horizon's door, both halves together as one (a half set on its
            // own is no door to the other, which breaks and drops). One Horizon already has is its own to open and close.
            if let Some((wood, meta)) = door_of(now) {
                let lower_y = if meta & 8 != 0 { y - 1 } else { y };
                let facts = self.res.facts();
                let has = |b: BlockStateId| facts.get(b).name.to_string() == wood;
                if has(self.world.block(x, lower_y, z)) && has(self.world.block(x, lower_y + 1, z)) {
                    continue;
                }
                let get = |rt: &mut forge1710::Runtime1710, yy: i32| {
                    use horizon_jvm_remote::wire::Value::I32;
                    rt.call_with("get", &[I32(x), I32(yy), I32(z)]).ok().and_then(|g| door_of(&g))
                };
                let (Some((lw, lmeta)), Some((uw, umeta))) = (get(runtime, lower_y), get(runtime, lower_y + 1)) else {
                    continue;
                };
                if lw != wood || uw != wood || lmeta & 8 != 0 || umeta & 8 == 0 {
                    continue;
                }
                let text = |half: &str| {
                    format!(
                        "{wood}[facing={},half={half},open={},hinge={}]",
                        ["east", "south", "west", "north"][(lmeta & 3) as usize],
                        lmeta & 4 != 0,
                        if umeta & 1 != 0 { "right" } else { "left" }
                    )
                };
                let (Ok(lower), Ok(upper)) = (
                    super::render_control::parse_state(registry, &text("lower")),
                    super::render_control::parse_state(registry, &text("upper")),
                ) else {
                    continue;
                };
                self.with_level(|b, level, ticks| {
                    // UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE: the halves are set as they are, neither breaking the other.
                    b.set_block(level, ticks, horizon_core::position::BlockPos::new(x, lower_y, z), lower, 18);
                    b.set_block(level, ticks, horizon_core::position::BlockPos::new(x, lower_y + 1, z), upper, 18);
                });
                continue;
            }
            let (name, meta) = now.rsplit_once('|').unwrap_or((now, "0"));
            let meta_n: i64 = meta.parse().unwrap_or(0);
            let want = if name == "minecraft:air" {
                Some(link.air)
            } else if let Some((native, facing, part)) = bed_of(now) {
                super::render_control::parse_state(registry, &format!("{native}[facing={facing},part={part}]")).ok()
            } else if let Some(s) = link.to_horizon.get(now) {
                Some(*s)
            } else if name.starts_with("minecraft:") || name.starts_with("horizon.potted/") {
                // As it faces (a torch on its wall, stairs, a chest), as the chunks' blocks are.
                let block = vanilla_block(name, meta_n);
                let text = vanilla_state_text(&block, name.strip_prefix("minecraft:").unwrap_or(name), meta_n).unwrap_or(block);
                super::render_control::parse_state(registry, &text).ok()
            } else {
                None
            };
            let want = want.map(|w| self.java1710_over_water([x, y, z], w));
            if let Some(want) = want
                && self.world.block(x, y, z) != want
            {
                if name.contains("ore") {
                    static ORES: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
                    if ORES.fetch_add(1, std::sync::atomic::Ordering::Relaxed) < 100 {
                        let was = self.res.facts().get(self.world.block(x, y, z)).name.to_string();
                        note(&format!("their code set {now} at {x},{y},{z} (Horizon had {was}), tick {}", self.world.game_time));
                    }
                }
                // A thing their code took away (a plant that "could not stay"): said, for a log to tell why.
                if want == link.air {
                    static SAID: Mutex<Option<std::collections::HashMap<String, u32>>> = Mutex::new(None);
                    let was = self.res.facts().get(self.world.block(x, y, z)).name.to_string();
                    let mut said = SAID.lock().unwrap_or_else(|e| e.into_inner());
                    let n = said.get_or_insert_with(Default::default).entry(was.clone()).or_insert(0);
                    *n += 1;
                    if *n <= 10 {
                        note(&format!("their code removed {was} at {x},{y},{z}"));
                    }
                }
                // As a block set in the level (`Level.setBlock` with its updates): a fence joins what is beside it and
                // its neighbours join it, as their shapes are updated.
                let at = horizon_core::position::BlockPos::new(x, y, z);
                let joins = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|m| {
                    let n = &self.res.facts().get(want).name;
                    join_kind(n, &m.joins).is_some()
                });
                if bed_of(now).is_some() {
                    NATIVE_BEDS.lock().unwrap_or_else(|e| e.into_inner()).push(([x, y, z], want));
                }
                self.with_level(|b, level, ticks| {
                    let state = if joins { b.update_from_neighbour_shapes(level, ticks, at, want) } else { want };
                    // UPDATE_CLIENTS without UPDATE_KNOWN_SHAPE: the neighbours' shapes are updated.
                    b.set_block(level, ticks, at, state, 2);
                });
                // A reed under it takes its look for what is above it now (top or not).
                if let Some(fix) = self.java1710_reed_below([x, y, z]) {
                    let below = horizon_core::position::BlockPos::new(x, y - 1, z);
                    self.with_level(|b, level, ticks| {
                        b.set_block(level, ticks, below, fix, 2);
                    });
                }
            }
        }
    }

    /// The runtime plays this Horizon world's own save (`openWorld`), switching from another's (as the game's client goes
    /// from one single-player world to the next); what Horizon kept of the other world's runtime state is let go. False
    /// while it could not.
    fn java1710_open_world(&mut self, runtime: &mut forge1710::Runtime1710) -> bool {
        use horizon_jvm_remote::wire::Value::Str;
        static FAILED_AT: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(i64::MIN);
        if self.world_root.as_os_str().is_empty() {
            return true;
        }
        let root = self.world_root.clone();
        if OPENED.lock().unwrap_or_else(|e| e.into_inner()).as_ref() == Some(&root) {
            return true;
        }
        let now = self.world.game_time;
        if now.saturating_sub(FAILED_AT.load(std::sync::atomic::Ordering::Relaxed)) < 200 {
            return false;
        }
        // The folder's name (readable) and a hash of its whole path (two worlds of one name elsewhere differ).
        let folder: String = root
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("world")
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
            .take(40)
            .collect();
        let hash = {
            use std::hash::{Hash, Hasher};
            let mut h = std::collections::hash_map::DefaultHasher::new();
            root.to_string_lossy().hash(&mut h);
            h.finish() as u32
        };
        // Kept in the world, so it stays its own when the folder is renamed, and a new world of a deleted one's name
        // doesn't get the old one's blocks. A world from before that has what they wrote in it goes on by its path.
        let kept = root.join("horizon_1710_save.txt");
        let name = std::fs::read_to_string(&kept).ok().map(|n| n.trim().to_owned()).filter(|n| {
            !n.is_empty() && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        });
        let name = name.unwrap_or_else(|| {
            let played = ["horizon_1710_tiles.txt", "horizon_1710_generated.txt"].iter().any(|f| root.join(f).exists());
            let own = if played { hash } else { horizon_client::save::random_uuid()[0] as u32 };
            let name = format!("{folder}-{own:08x}");
            if let Err(e) = std::fs::write(&kept, &name) {
                log::warn!("1.7.10 mods: {} was not written: {e}", kept.display());
            }
            name
        });
        // Opened off the call (their save takes seconds to open): the turn waits a tick at a time until it is.
        let asked = runtime.call_with("openWorldAsk", &[Str(name.clone())]).and_then(|a| match a.strip_prefix('!') {
            Some(failed) => Err(failed.to_string()),
            None => Ok(a),
        });
        if asked.as_deref().is_ok_and(|a| a == "?") {
            return false;
        }
        match asked {
            Ok(answer) => {
                log::info!("1.7.10 mods: their world for this one is the save {name} ({answer})");
                *OPENED.lock().unwrap_or_else(|e| e.into_inner()) = Some(root);
                if answer != "same" {
                    // What was the other world's.
                    KNOWN.lock().unwrap_or_else(|e| e.into_inner()).clear();
                    *GENERATED.lock().unwrap_or_else(|e| e.into_inner()) = None;
                    *TILES.lock().unwrap_or_else(|e| e.into_inner()) = None;
                    GROUND.lock().unwrap_or_else(|e| e.into_inner()).clear();
                    let gone: Vec<u32> = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).drain().map(|(_, m)| m).collect();
                    for mob in gone {
                        self.remove_mob_now(mob, true);
                    }
                    WEARING.lock().unwrap_or_else(|e| e.into_inner()).clear();
            SWINGS.lock().unwrap_or_else(|e| e.into_inner()).clear();
            SHOWN.lock().unwrap_or_else(|e| e.into_inner()).clear();
                    LOOKS.lock().unwrap_or_else(|e| e.into_inner()).clear();
                    // Their client left the other world (`Gui1710.leave`): it joins this one.
                    JOINED.store(false, std::sync::atomic::Ordering::Relaxed);
                    JOIN_ASKED.store(i64::MIN, std::sync::atomic::Ordering::Relaxed);
                }
                true
            }
            Err(e) => {
                log::warn!("1.7.10 mods: their world for this one ({name}) did not open: {e}");
                FAILED_AT.store(now, std::sync::atomic::Ordering::Relaxed);
                false
            }
        }
    }

    /// Horizon's dropped items near its player, as item entities of the mods' world where the runtime's player is (when
    /// that is the level Horizon's player is in); those the mods' code took are gone here too.
    fn java1710_items(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::Str;
        static SENT: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
        let Some(player) = self.player.as_ref().map(|p| p.position) else {
            return;
        };
        let here = self.dim.id().to_string();
        let mirrored = here == "minecraft:overworld" || dimensions().iter().any(|(l, _)| *l == here);
        let mut spec = String::new();
        if mirrored {
            for item in self.dropped.iter().take(256) {
                if (item.position.x - player.x).abs() > 24.0 || (item.position.z - player.z).abs() > 24.0 || (item.position.y - player.y).abs() > 24.0 {
                    continue;
                }
                let Some((name, meta)) = runtime_item(&item.stack.item) else {
                    continue;
                };
                let p = [item.position.x.floor() as i32, item.position.y.floor() as i32, item.position.z.floor() as i32];
                let in_lava = self.world.is_loaded_at(p[0], p[1], p[2])
                    && matches!(self.res.facts().get(self.world.block(p[0], p[1], p[2])).fluid, crate::blocks::Fluid::Lava);
                let burning = item.fire_ticks > 0 || in_lava;
                spec.push_str(&format!(
                    "{},{},{},{},{:.3},{:.3},{:.3},{};",
                    item.id,
                    name,
                    meta,
                    item.stack.count,
                    item.position.x,
                    item.position.y,
                    item.position.z,
                    u8::from(burning)
                ));
            }
        }
        // Nothing to tell when nothing was and nothing is.
        if spec.is_empty() && !SENT.load(std::sync::atomic::Ordering::Relaxed) {
            return;
        }
        SENT.store(!spec.is_empty(), std::sync::atomic::Ordering::Relaxed);
        let Ok(taken) = runtime.call_with("items", &[Str(spec)]) else {
            return;
        };
        let taken: Vec<u32> = taken.split(',').filter_map(|n| n.parse().ok()).collect();
        if !taken.is_empty() {
            self.dropped.retain(|i| !taken.contains(&i.id));
        }
    }

    fn java1710_player(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::{F64, I32};
        let Some(([x, y, z], yaw, pitch)) = self.player.as_ref().map(|p| ([p.position.x, p.position.y, p.position.z], self.yaw, self.pitch)) else {
            return;
        };
        let near_mob = {
            let proxies = PROXIES.lock().unwrap_or_else(|e| e.into_inner());
            self.mobs.iter().any(|m| proxies.values().any(|id| *id == m.id) && (m.position.x - x).abs() < 24.0 && (m.position.z - z).abs() < 24.0)
        };
        // The level Horizon's player is in, as the runtime's dimension (none for a level the runtime has not).
        let dim = self.java1710_dimension();
        if dim != i32::MIN && self.world.game_time % 4 == 0 {
            self.java1710_ghosts(runtime, [x, y, z]);
        }
        // Its game mode: creative (and spectator, which 1.7.10 has not) is let alone by their mobs and takes no harm.
        let mode = i32::from(self.creative || self.spectator());
        if let Ok(answer) = runtime.call_with("playerLater", &[F64(x), F64(y), F64(z), F64(f64::from(yaw)), F64(f64::from(pitch)), I32(dim), I32(mode)]) {
            let f: Vec<&str> = answer.split('|').collect();
            if let Some(Ok(damage)) = f.first().map(|d| d.parse::<f32>())
                && damage > 0.0
                && near_mob
            {
                // By the mob that hit it there (its stand-in here): "slain by" it.
                let by = f.get(6).and_then(|b| b.parse::<i32>().ok()).and_then(|b| PROXIES.lock().unwrap_or_else(|e| e.into_inner()).get(&b).copied());
                match by {
                    Some(mob) => self.hurt_player_by_mob("minecraft:mob_attack", damage, mob),
                    None => self.hurt_player_by("minecraft:mob_attack", damage),
                }
            }
            for (effect, ticks, amplifier) in f.get(7).into_iter().flat_map(|e| e.split(',')).filter_map(their_effect) {
                self.add_player_effect(horizon_client::effects::EffectInstance::new(effect, ticks, amplifier));
            }
            // A mod's code took the player to another dimension (a portal): Horizon's player goes there too.
            if f.len() >= 6 && f[5] == "1"
                && let (Ok(to), Ok(tx), Ok(ty), Ok(tz)) = (f[1].parse::<i32>(), f[2].parse::<f64>(), f[3].parse::<f64>(), f[4].parse::<f64>())
            {
                let level = if to == self.java1710_dimension() {
                    Some(self.dim.id().to_string())
                } else if to == 0 {
                    Some("minecraft:overworld".to_string())
                } else {
                    dimensions().into_iter().find(|(_, d)| *d == to).map(|(l, _)| l)
                };
                match level {
                    Some(level) => {
                        let to = super::Dim::from_id(&level);
                        let target = super::commands::Target::Player;
                        let moved = if to == self.dim {
                            self.teleport_to_in_level(target, [tx, ty, tz], None, [false; 3], false, false);
                            Ok(true)
                        } else {
                            self.teleport_across(target, to, [tx, ty, tz], None, false, crate::game::vehicle_teleport::TeleportMotion::Stop)
                        };
                        if let Err(e) = moved {
                            log::warn!("1.7.10 mods: the move into {level} failed: {e:?}");
                        }
                    }
                    None => log::warn!("1.7.10 mods: the player went to their dimension {to}, which Horizon has no level for"),
                }
            }
        }
        if let Ok(shown) = runtime.call_with("particles", &[]) {
            self.java1710_particles(&shown);
        }
        let Ok(heard) = runtime.call_with("sounds", &[]) else {
            return;
        };
        let dimension = self.dim.id();
        for entry in heard.split(';').filter(|e| !e.is_empty()) {
            let f: Vec<&str> = entry.split(',').collect();
            let [name, sx, sy, sz, volume, pitch] = f[..] else {
                continue;
            };
            // The mods' own sounds, and the vanilla ones their mobs make (a hobbit's hurt is the game's): under their
            // name now. The player's and the vanilla mobs' are Horizon's to play (its own player, its own mobs).
            let name = match name {
                "game.neutral.hurt" | "game.hostile.hurt" => "minecraft:entity.generic.hurt",
                "game.neutral.die" | "game.hostile.die" => "minecraft:entity.generic.death",
                "game.neutral.hurt.fall.small" | "game.hostile.hurt.fall.small" => "minecraft:entity.generic.small_fall",
                "game.neutral.hurt.fall.big" | "game.hostile.hurt.fall.big" => "minecraft:entity.generic.big_fall",
                "game.neutral.swim" | "game.hostile.swim" => "minecraft:entity.generic.swim",
                "random.bow" => "minecraft:entity.arrow.shoot",
                "random.bowhit" => "minecraft:entity.arrow.hit",
                own if own.contains(':') && !own.starts_with("minecraft:") => own,
                _ => continue,
            };
            let (Ok(sx), Ok(sy), Ok(sz), Ok(volume), Ok(pitch)) = (sx.parse::<f64>(), sy.parse::<f64>(), sz.parse::<f64>(), volume.parse::<f32>(), pitch.parse::<f32>()) else {
                continue;
            };
            if (sx - x).abs() > 48.0 || (sz - z).abs() > 48.0 {
                continue;
            }
            self.creatures.lan_sounds.push(super::creatures::NativeSound {
                dimension,
                sound: name.to_lowercase(),
                at: [sx, sy, sz],
                source: 6,
                volume,
                pitch,
                seed: self.lan.as_ref().map_or(0, |h| h.hub.next_sound_seed()),
                except: None,
                entity: None,
            });
        }
    }

    /// The model of the mob `id` (called `name`), read from the runtime once per kind: its renderer's model as a mesh and
    /// its texture as an image of this game's. None when the renderer is not one that has a model.
    fn java1710_model(&mut self, runtime: &mut forge1710::Runtime1710, id: i32, name: &str, fresh: bool) -> Option<Arc<MobModel>> {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        static FAILED: Mutex<Option<HashMap<String, i64>>> = Mutex::new(None);
        let now = self.world.game_time;
        if !fresh && let Some(known) = MODELS.lock().unwrap_or_else(|e| e.into_inner()).get(name) {
            return known.clone();
        }
        // One that could not be read is tried again a while later (it may not have been drawable yet); a thing drawn
        // again as it changes (a projectile as it tilts) is tried each time.
        if !fresh
            && let Some(at) = FAILED.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_with(HashMap::new).get(name)
            && now - at < 100
        {
            return None;
        }
        // Drawn by their game off this call (its render thread's next frame): "?" until it is, and asked again then; a
        // thing meanwhile shows as the last of its kind.
        let asked = runtime.call_with("modelAsk", &[I32(id)]).unwrap_or_default();
        if asked == "?" {
            return if fresh { MODELS.lock().unwrap_or_else(|e| e.into_inner()).get(name).cloned().flatten() } else { None };
        }
        let made = (|| {
            let text = asked;
            let mut layers = Vec::new();
            for layer in text.split('\u{1e}').filter(|l| !l.is_empty()) {
                let Some((texture, quads)) = layer.split_once('|') else {
                    continue;
                };
                let Some((domain, path)) = texture.split_once(':') else {
                    continue;
                };
                let sprite = format!("forge1710:{domain}:{path}");
                let frames: Vec<Vec<[f32; 9]>> = quads
                    .split('#')
                    .map(|frame| {
                        frame
                            .split(';')
                            .filter(|v| !v.is_empty())
                            .filter_map(model_vertex)
                            .collect()
                    })
                    .collect();
                if frames.is_empty() || frames.iter().any(|f| f.is_empty() || f.len() % 4 != 0) {
                    continue;
                }
                // Its texture, read from the mod once.
                if !STORED.lock().unwrap_or_else(|e| e.into_inner()).contains(&sprite) {
                    let Ok(image) = runtime.call_with("texture", &[Str(domain.into()), Str(path.into())]) else {
                        continue;
                    };
                    let mut parts = image.splitn(3, ',');
                    let (Some(Ok(w)), Some(Ok(h)), Some(rgba)) =
                        (parts.next().map(str::parse::<u32>), parts.next().map(str::parse::<u32>), parts.next())
                    else {
                        continue;
                    };
                    // For every game of this process to draw with: in single player the window's game draws, not the server's.
                    IMAGES.lock().unwrap_or_else(|e| e.into_inner()).push(serde_json::json!({"name": sprite, "width": w, "height": h, "rgba": rgba}));
                    STORED.lock().unwrap_or_else(|e| e.into_inner()).insert(sprite.clone());
                }
                layers.push((sprite, frames));
            }
            (!layers.is_empty()).then(|| Arc::new(MobModel::new(layers)))
        })();
        match &made {
            Some(_) => {
                MODELS.lock().unwrap_or_else(|e| e.into_inner()).insert(name.to_string(), made.clone());
            }
            // A thing not drawn this time (its client copy not there yet, a bolt just shot) is shown as the last of its kind.
            None if fresh => return MODELS.lock().unwrap_or_else(|e| e.into_inner()).get(name).cloned().flatten(),
            None => {
                FAILED.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_with(HashMap::new).insert(name.to_string(), now);
            }
        }
        made
    }

    /// The mods' mobs' own models, drawn where their stand-ins are (which are invisible).
    pub(in crate::game) fn java1710_mob_geometry(&self, camera: glam::DVec3, alpha: f64, out: &mut Vec<horizon_client::mesher::Vertex>) {
        for shown in SHOWN.lock().unwrap_or_else(|e| e.into_inner()).values() {
            if let Some(model) = &shown.model {
                if !self.java1710_in_sight(model, shown.at, camera) {
                    continue;
                }
                let light = self.world.light(shown.at.x.floor() as i32, shown.at.y.floor() as i32, shown.at.z.floor() as i32);
                // A spawner's creature turns as in the game's own spawners.
            let yaw = if shown.spin { (SPIN_FROM.elapsed().as_secs_f64() * 200.0 % 360.0) as f32 } else { shown.yaw };
            self.java1710_model_geometry(model, (shown.at - camera).as_vec3(), yaw, light, 0xFFFF_FFFF, Pose::default(), out);
            }
        }
        let wearing = WEARING.lock().unwrap_or_else(|e| e.into_inner());
        if wearing.is_empty() {
            return;
        }
        let scale = self.view_scale();
        for m in &self.mobs {
            let Some(model) = wearing.get(&m.id) else {
                continue;
            };
            let at = glam::DVec3::new(
                m.previous.x + (m.position.x - m.previous.x) * alpha,
                m.previous.y + (m.position.y - m.previous.y) * alpha,
                m.previous.z + (m.position.z - m.previous.z) * alpha,
            );
            // Not behind the player, past where a mob of its size is drawn (Entity.shouldRenderAtSqrDistance), or behind
            // walls: as every mob of this game. Hundreds of them live around the player in Middle-earth.
            let (w, h, _) = m.dims();
            let range = (w + h + w) / 3.0 * 64.0 * scale;
            if (at - camera).length_squared() >= range * range || !self.java1710_in_sight(model, at, camera) {
                continue;
            }
            let (reach, low, high) = (f64::from(model.reach), f64::from(model.low), f64::from(model.high));
            let hidden = self.entity_cull_decision_in_bounds(
                m,
                horizon_core::geometry::Aabb::new(
                    horizon_core::geometry::Vec3::new(at.x - reach, at.y + low, at.z - reach),
                    horizon_core::geometry::Vec3::new(at.x + reach, at.y + high, at.z + reach),
                ),
            );
            if hidden.hides_entity() {
                continue;
            }
            let start = out.len();
            let light = self.world.light(at.x.floor() as i32, (at.y + 0.5).floor() as i32, at.z.floor() as i32);
            // Walking (moved since the last tick): a frame of the stride; else at rest.
            // Hit: red for a moment, as every mob.
            // No red flash on a hit (asked for).
            let tint: u32 = 0xFFFF_FFFF;
            let moving = (m.position.x - m.previous.x).abs() + (m.position.z - m.previous.z).abs() > 0.004;
            let swung = SWINGS.lock().unwrap_or_else(|e| e.into_inner()).get(&m.id).map(|s| self.world.game_time as i64 - s.1);
            let pose = Pose {
                moving,
                swung: swung.filter(|t| (0..SWING_TICKS).contains(t)),
                // As far as a neck goes.
                head: ((m.head_yaw - m.body_yaw + 180.0).rem_euclid(360.0) - 180.0).clamp(-75.0, 75.0),
            };
            self.java1710_model_geometry(model, (at - camera).as_vec3(), m.body_yaw, light, tint, pose, out);
            self.finish_entity_occlusion(hidden, m, out, start);
        }
    }

    /// Whether any of `model`, standing at `at`, can be in the picture.
    fn java1710_in_sight(&self, model: &MobModel, at: glam::DVec3, camera: glam::DVec3) -> bool {
        let at = (at - camera).as_vec3();
        // Half a block more, as for every entity.
        let reach = model.reach + 0.5;
        self.sight(at + glam::vec3(-reach, model.low - 0.5, -reach), at + glam::vec3(reach, model.high + 0.5, reach)).is_some()
    }

    /// One model of theirs at `at` from the camera, facing `yaw`.
    #[allow(clippy::too_many_arguments)]
    fn java1710_model_geometry(&self, model: &MobModel, at: glam::Vec3, yaw: f32, light: u8, tint: u32, pose: Pose, out: &mut Vec<horizon_client::mesher::Vertex>) {
        let packed = (u32::from(light >> 4) * 16) | ((u32::from(light & 15) * 16) << 8);
        // RendererLivingEntity: rotated by 180 - yaw about the vertical.
        let at_feet = at;
        let turn = glam::Mat4::from_translation(at) * glam::Mat4::from_rotation_y((180.0 - yaw).to_radians());
        // Where the eye is in the model's own space. A pack's shadow map sees it from elsewhere: both faces then.
        let eye = turn.inverse().transform_point3(glam::Vec3::ZERO);
        let one_face = model.paired && !self.occlusion.shadow_casters.0;
        // The head's turn about the neck (mc yaw goes the other way round).
        let neck = glam::Vec3::new(model.neck[0], 0.0, model.neck[1]);
        let look = glam::Mat4::from_translation(neck) * glam::Mat4::from_rotation_y((-pose.head).to_radians()) * glam::Mat4::from_translation(-neck);
        for (layer, (sprite, frames)) in model.layers.iter().enumerate() {
            let Some(r) = self.java_sprite(sprite) else {
                continue;
            };
            let posed = frames.len() == POSED_FRAMES;
            let tick = self.world.game_time as usize / 2;
            let frame = match pose.swung {
                Some(t) if posed => SWING_FRAME + (t as usize / 2).min(SWING_FRAMES - 1),
                _ if pose.moving && posed => 1 + tick % STRIDE_FRAMES,
                _ if pose.moving && frames.len() > 1 => 1 + tick % (frames.len() - 1),
                _ => 0,
            };
            let quads = &frames[frame.min(frames.len() - 1)];
            let head = model.head.get(layer).filter(|h| pose.head != 0.0 && h.len() == quads.len());
            for (q, quad) in quads.chunks_exact(4).enumerate() {
                // A mark floating over the model faces the camera (drawn facing the model's front), not the way it stands.
                let mark = quad.iter().all(|v| v[1] > model.over[layer]);
                let (turn, eye) = if mark {
                    let facing = glam::Mat4::from_translation(at_feet) * glam::Mat4::from_rotation_y(at_feet.x.atan2(at_feet.z));
                    (facing, facing.inverse().transform_point3(glam::Vec3::ZERO))
                } else {
                    (turn, eye)
                };
                let turned = head.filter(|h| h[q * 4]).map_or(glam::Mat4::IDENTITY, |_| look);
                let at = |v: &[f32; 9]| turned.transform_point3(glam::Vec3::new(v[0], v[1], v[2]));
                let n = turned.transform_vector3(glam::Vec3::new(quad[0][5], quad[0][6], quad[0][7]));
                // The other face of a quad already drawn, or about to be: in the same place, and lit from the wrong side.
                if one_face && n.dot(at(&quad[0]) - eye) > 0.0 {
                    continue;
                }
                let n = turn.transform_vector3(n).normalize_or_zero();
                let n = [n.x, n.y, n.z].map(|c| (c.clamp(-1.0, 1.0) * 127.0) as i8);
                out.extend(quad.iter().map(|v| horizon_client::mesher::Vertex {
                    pos: turn.transform_point3(at(v)).to_array(),
                    uv: [r.u0 + (r.u1 - r.u0) * v[3], r.v0 + (r.v1 - r.v0) * v[4]],
                    layer: 0,
                    color: shade(v[8].to_bits(), tint),
                    light: packed,
                    normal: [n[0], n[1], n[2], -127],
                    glint_uv: [0.0, 0.0],
                }));
            }
        }
    }

    /// Runs the mods' world generators for the nearest loaded chunk (and its neighbour to the
    /// south-east, where a generator spills over) not done yet in this world, and puts their blocks
    /// in Horizon's terrain where it is solid (ores replace stone, not caves).
    fn java1710_generate(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link, here: [i32; 2]) {
        use horizon_jvm_remote::wire::Value::I32;
        let file = (!self.world_root.as_os_str().is_empty()).then(|| self.world_root.join("horizon_1710_generated.txt"));
        let mut done = GENERATED.lock().unwrap_or_else(|e| e.into_inner());
        if done.is_none() {
            let text = file.as_ref().and_then(|f| std::fs::read_to_string(f).ok()).unwrap_or_default();
            *done = Some(
                text.lines()
                    .filter_map(|l| {
                        let (a, b) = l.split_once(',')?;
                        Some((a.parse().ok()?, b.parse().ok()?))
                    })
                    .collect(),
            );
        }
        let done = done.as_mut().expect("set above");
        let mut next = None;
        'search: for r in 0..=2i32 {
            for dx in -r..=r {
                for dz in -r..=r {
                    let (cx, cz) = (here[0] + dx, here[1] + dz);
                    if done.contains(&(cx, cz)) {
                        continue;
                    }
                    // Both chunks the generators touch have to be there.
                    if (0..=1).all(|a| (0..=1).all(|b| self.world.loaded((cx + a) * 16, (cz + b) * 16))) {
                        next = Some((cx, cz));
                        break 'search;
                    }
                }
            }
        }
        let Some((cx, cz)) = next else {
            return;
        };
        done.insert((cx, cz));
        if let Some(f) = &file
            && let Ok(mut out) = std::fs::OpenOptions::new().create(true).append(true).open(f)
        {
            use std::io::Write;
            let _ = writeln!(out, "{cx},{cz}");
        }
        let blocks = match runtime.call_with("generate", &[I32(cx), I32(cz)]) {
            Ok(b) => b,
            Err(e) => {
                log::warn!("1.7.10 mods: their generators failed at chunk {cx},{cz}: {e}");
                return;
            }
        };
        let mut placed = 0;
        for entry in blocks.split(';').filter(|e| !e.is_empty()) {
            let Some((at, now)) = entry.split_once('=') else {
                continue;
            };
            let parts: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
            let [x, y, z] = parts[..] else {
                continue;
            };
            let Some(want) = link.to_horizon.get(now).copied() else {
                continue;
            };
            if !self.world.loaded(x, z) {
                continue;
            }
            let existing = self.world.block(x, y, z);
            // Only where Horizon has solid ground of its own: not air, fluids or the mods' blocks.
            if existing == link.air || link.to_runtime.contains_key(&existing) || existing == want {
                continue;
            }
            if self.world.set(x, y, z, want).is_ok() {
                placed += 1;
            }
        }
        if placed > 0 {
            log::info!("1.7.10 mods: their generators put {placed} block(s) in chunk {cx},{cz}");
        }
    }

    /// Chests near the player that their code filled (structure loot): copied into Horizon's, once each.
    fn java1710_loot(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_core::geometry::Vec3;
        use horizon_jvm_remote::wire::Value::I32;
        static FILLED: std::sync::LazyLock<Mutex<std::collections::HashSet<(i32, [i32; 3])>>> = std::sync::LazyLock::new(Default::default);
        let dim = self.java1710_dimension();
        let Some(p) = self.player.as_ref().map(|p| [p.position.x.floor() as i32, p.position.y.floor() as i32, p.position.z.floor() as i32]) else {
            return;
        };
        // The food on the plates (shown lying on them, as in an item frame): it drops when the plate is broken, and goes
        // when it was eaten.
        let tracked: Vec<([i32; 3], u32, horizon_items::items::ItemStack)> = PLATES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter(|((d, _), _)| *d == dim)
            .map(|((_, at), (id, stack))| (*at, *id, stack.clone()))
            .collect();
        for (at, id, stack) in tracked {
            if !self.world.loaded(at[0], at[2]) || (at[0] - p[0]).abs() > 24 || (at[2] - p[2]).abs() > 24 {
                continue;
            }
            let here = self.res.facts().get(self.world.block(at[0], at[1], at[2])).name.clone();
            let gone = !here.contains("plate");
            let eaten = !gone && runtime.call_with("contents", &[I32(dim), I32(at[0]), I32(at[1]), I32(at[2])]).is_ok_and(|l| l.trim().is_empty());
            if gone || eaten {
                if self.others.iter().any(|o| o.id == id) {
                    self.kill_target(super::commands::Target::Other(id));
                }
                if gone {
                    let _ = self.spawn_item_own(stack, [f64::from(at[0]) + 0.5, f64::from(at[1]) + 0.2, f64::from(at[2]) + 0.5], 10);
                }
                PLATES.lock().unwrap_or_else(|e| e.into_inner()).remove(&(dim, at));
            }
        }
        let mut found = Vec::new();
        for x in p[0] - 12..=p[0] + 12 {
            for z in p[2] - 12..=p[2] + 12 {
                if !self.world.loaded(x, z) {
                    continue;
                }
                for y in p[1] - 8..=p[1] + 8 {
                    let name = self.res.facts().get(self.world.block(x, y, z)).name.clone();
                    // A block of the game's with a block entity (a furnace, a bed, a barrel) the chunk from their world
                    // came without: made, as when placed.
                    if horizon_client::block_entity_types::type_for(&name).is_some()
                        && self.world.block_entities.get(&(x, y, z)).is_none()
                    {
                        let state = self.world.block(x, y, z);
                        if let Some(entity) = self.new_block_entity_for_state(state) {
                            self.world.block_entities.insert((x, y, z), entity);
                            self.world.modified.insert((x >> 4, z >> 4));
                        }
                    }
                    // A pot of the mod's from before pots were native: the pot with what the runtime's holds.
                    if &*name == "lotr:flower_pot"
                        && let Ok(now) = runtime.call_with("get", &[I32(x), I32(y), I32(z)])
                        && let Some((key, meta)) = now.rsplit_once('|')
                        && (key.starts_with("horizon.potted/") || key == "minecraft:flower_pot")
                    {
                        let text = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|m| m.reverse.get(&now).cloned());
                        let text = text.unwrap_or_else(|| vanilla_block(key, meta.parse().unwrap_or(0)));
                        if let Ok(pot) = super::render_control::parse_state(self.pack.assets.registry, &text) {
                            self.with_level(|b, level, ticks| b.set_block(level, ticks, horizon_core::position::BlockPos::new(x, y, z), pot, 18));
                        }
                    }
                    // A plate (a ceramic or wooden one) shows the food it holds.
                    let plate = name.starts_with("lotr:") && name.contains("plate") && !name.contains("pressure") && !name.contains("armour");
                    // A chest of the mod's (each people's: a container here, a barrel's copy).
                    let chest = name.starts_with("lotr:") && name.contains("chest") && !name.contains("chestnut");
                    // A sign their structure wrote on (its text is the runtime's tile's).
                    let sign = name.starts_with("minecraft:") && name.ends_with("_sign");
                    if (plate || chest || sign || matches!(&*name, "minecraft:chest" | "minecraft:trapped_chest" | "minecraft:barrel" | "minecraft:dispenser" | "minecraft:dropper"))
                        && !FILLED.lock().unwrap_or_else(|e| e.into_inner()).contains(&(dim, [x, y, z]))
                    {
                        found.push([x, y, z]);
                    }
                }
            }
        }
        for at in found.into_iter().take(4) {
            FILLED.lock().unwrap_or_else(|e| e.into_inner()).insert((dim, at));
            // The chunk made from their world has the chest's block but not its block entity (nothing to open, nothing
            // to fill): made now, as a placed chest's is.
            let key = (at[0], at[1], at[2]);
            if self.world.block_entities.get(&key).is_none() {
                let state = self.world.block(at[0], at[1], at[2]);
                if let Some(entity) = self.new_block_entity_for_state(state) {
                    self.world.block_entities.insert(key, entity);
                    self.world.modified.insert((at[0] >> 4, at[2] >> 4));
                }
            }
            self.java1710_join_chest(at);
            let list = match runtime.call_with("contents", &[I32(dim), I32(at[0]), I32(at[1]), I32(at[2])]) {
                Ok(list) => list,
                Err(e) => {
                    // Their server thread busy (a long tick): this chest is filled at a later turn.
                    if e.contains("busy") {
                        FILLED.lock().unwrap_or_else(|e| e.into_inner()).remove(&(dim, at));
                    }
                    continue;
                }
            };
            if let Some(lines) = list.strip_prefix("sign:") {
                let quoted: Vec<String> = lines
                    .split('\u{1f}')
                    .chain(std::iter::repeat(""))
                    .take(4)
                    .map(|l| format!("\"{}\"", l.replace('\\', "\\\\").replace('"', "\\\"")))
                    .collect();
                if lines.split('\u{1f}').any(|l| !l.is_empty()) {
                    let snbt = format!("{{front_text:{{messages:[{}]}},back_text:{{messages:[\"\",\"\",\"\",\"\"]}}}}", quoted.join(","));
                    if let Ok((tag, _)) = horizon_core::nbt::parse_snbt(&snbt) {
                        self.load_block_entity_tag(at, tag);
                    }
                }
                continue;
            }
            {
                static SAID: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
                if SAID.fetch_add(1, std::sync::atomic::Ordering::Relaxed) < 40 {
                    let here = self.res.facts().get(self.world.block(at[0], at[1], at[2])).name.to_string();
                    note(&format!("loot of {here} at {at:?} in dimension {dim}: {} stack(s)", list.split(';').filter(|e| !e.is_empty()).count()));
                }
            }
            for entry in list.split(';').filter(|e| !e.is_empty()) {
                let f: Vec<&str> = entry.split(',').collect();
                let [slot, name, meta, count, data] = f[..] else { continue };
                if let (Ok(slot), Ok(meta), Ok(count)) = (slot.parse::<usize>(), meta.parse::<i64>(), count.parse::<i64>())
                    && let Some(stack) = horizon_stack(name, meta, count, data)
                {
                    let here = self.res.facts().get(self.world.block(at[0], at[1], at[2])).name.clone();
                    if here.contains("plate") {
                        // The food lies flat on the plate: an item display (as an item frame shows its item), not an item.
                        let centre = Vec3::new(f64::from(at[0]) + 0.5, f64::from(at[1]) + 0.14, f64::from(at[2]) + 0.5);
                        let near = |o: &Vec3| (o.x - centre.x).abs() < 0.05 && (o.y - centre.y).abs() < 0.05 && (o.z - centre.z).abs() < 0.05;
                        let shown = self.others.iter().find(|o| o.kind == "minecraft:item_display" && near(&o.position)).map(|o| o.id);
                        let id = shown.or_else(|| {
                            let snbt = format!(
                                "{{id:\"minecraft:item_display\",Pos:[{}d,{}d,{}d],item:{{id:\"{}\",count:1}},item_display:\"fixed\",\
                                 transformation:{{left_rotation:[-0.70710677f,0f,0f,0.70710677f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[0.5f,0.5f,0.5f]}}}}",
                                centre.x, centre.y, centre.z, stack.item
                            );
                            let (tag, _) = horizon_core::nbt::parse_snbt(&snbt).ok()?;
                            self.spawn_entity_from_nbt(tag)?;
                            self.others.iter().find(|o| o.kind == "minecraft:item_display" && near(&o.position)).map(|o| o.id)
                        });
                        if let Some(id) = id {
                            PLATES.lock().unwrap_or_else(|e| e.into_inner()).insert((dim, at), (id, stack));
                        }
                    } else {
                        self.fill_block_slot(at, slot, stack);
                    }
                }
            }
        }
    }

    /// A right click in the air with one of the mods' items (`Item.onItemRightClick`): Some(swing)
    /// when it changed the stack or opened a screen, None to leave the click to the game (food).
    pub(in crate::game) fn java1710_use_item(&mut self, off_hand: bool) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        if self.remote.is_some() {
            return None;
        }
        let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned())?;
        // A mod's bow is the game's own bow: drawn and fired by the game's bow code.
        if horizon_items::mod_bows::get(&held.item).is_some() {
            return None;
        }
        let (name, meta) = runtime_item(&held.item).filter(|(n, _)| !n.starts_with("minecraft:"))?;
        let count = held.count as i32;
        // The use key held: the client repeats the use every few ticks, and the item in use (a bow drawn) goes on.
        let now = self.world.game_time;
        if !off_hand
            && let Some(using) = USING.lock().unwrap_or_else(|e| e.into_inner()).as_mut()
            && using.0 == self.selected
        {
            using.1 = now;
            return Some(false);
        }
        let mut guard = lock_interactive()?;
        let runtime = guard.as_mut()?;
        // The main hand: used where it is in the player's inventory (their code finds the arrows there), and an item that
        // goes into use (a bow) stays in use until the key is let go (`java1710_use_released`).
        let after = if off_hand {
            runtime.call_with("rightClick", &[Str(name.clone()), I32(meta), I32(count)]).ok()?
        } else {
            self.java1710_sync_in(runtime);
            let answer = runtime.call_with("useStart", &[I32(self.selected as i32)]).ok()?;
            if answer == "using" {
                *USING.lock().unwrap_or_else(|e| e.into_inner()) = Some((self.selected, now));
                return Some(false);
            }
            self.java1710_sync_out(runtime);
            // Nothing changed on the server's side: a screen of their client's own (LOTR's red book) opens there.
            if answer == format!("{name},{meta},{count}")
                && let Ok(frame) = runtime.call_with("guiItem", &[Str(name.clone()), I32(meta)])
                && !frame.is_empty()
                && self.java1710_show_gui(&frame)
            {
                return Some(true);
            }
            answer
        };
        let mut used = false;
        // A screen it opened (a pouch): the runtime's container.
        if let Ok(container) = runtime.call_with("container", &[])
            && serde_json::from_str::<serde_json::Value>(&container)
                .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
        {
            self.java1710_sync_in(runtime);
            let container = runtime.call_with("container", &[]).unwrap_or(container);
            self.java1710_show(&container);
            used = true;
        }
        let parts: Vec<&str> = after.splitn(3, ',').collect();
        let now = match parts[..] {
            [n, m, c] => (n.to_string(), m.parse::<i32>().ok()?, c.parse::<i32>().ok()?),
            _ => (String::new(), 0, 0),
        };
        if now != (name.clone(), meta, count) {
            let replaced = if now.2 <= 0 {
                None
            } else {
                // (The main hand's came back with its data already: kept.)
                let data = self.with_hand(hand, |g| g.held().map(item_data)).unwrap_or_default();
                horizon_stack(&now.0, now.1 as i64, now.2 as i64, &data)
            };
            self.with_hand(hand, |g| *g.held_mut() = replaced);
            used = true;
        }
        used.then_some(true)
    }

    /// A right click on one of the mods' blocks: their code's `onBlockActivated`. Some(swing)
    /// when it used the click.
    pub(in crate::game) fn java1710_use_block(&mut self, pos: [i32; 3], face: i32, point: [f64; 3], off_hand: bool) -> Option<bool> {
        use horizon_jvm_remote::wire::Value::{F64, I32, Str};
        // (Not in a level their world has not: a use there would land in the overworld at the same place.)
        if self.remote.is_some() || self.java1710_dimension() == i32::MIN {
            return None;
        }
        let state = self.world.block(pos[0], pos[1], pos[2]);
        let mut guard = lock_interactive()?;
        let runtime = guard.as_mut()?;
        let link_guard = LINK.lock().unwrap_or_else(|e| e.into_inner());
        let link = link_guard.as_ref()?;
        let [x, y, z] = ints(pos);
        let is_mod = link.to_runtime.contains_key(&state);
        // A bed of theirs set before beds were native: made the native bed (both halves), which this game's own use then
        // sleeps in.
        if let Some((name, meta)) = link.to_runtime.get(&state).cloned()
            && let Some(bed) = native_bed(self.pack.assets.registry, &format!("{name}|{meta}"))
        {
            let meta = meta as i64;
            let step = [[0, 1], [-1, 0], [0, -1], [1, 0]][(meta & 3) as usize];
            let sign = if meta & 8 != 0 { -1 } else { 1 };
            let other = [pos[0] + step[0] * sign, pos[1], pos[2] + step[1] * sign];
            let _ = self.world.set(pos[0], pos[1], pos[2], bed);
            NATIVE_BEDS.lock().unwrap_or_else(|e| e.into_inner()).push((pos, bed));
            if let Some(other_bed) = native_bed(self.pack.assets.registry, &format!("{name}|{}", (meta & 3) | (!meta & 8)))
                && link.to_runtime.get(&self.world.block(other[0], other[1], other[2])).is_some_and(|(n, _)| *n == name)
            {
                let _ = self.world.set(other[0], other[1], other[2], other_bed);
                NATIVE_BEDS.lock().unwrap_or_else(|e| e.into_inner()).push((other, other_bed));
            }
            return None;
        }
        // A plant of the mods' for a flower pot: the game's own pot takes it.
        let pot = self.res.facts().get(state).name.to_string();
        if pot.contains(":potted_") {
            return None;
        }
        if pot == "minecraft:flower_pot" {
            let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
            let held = self.with_hand(hand, |g| g.held().map(|h| h.item.to_string()));
            if self.with_level(|b, _, _| b.potted_flower_state(state, held.as_deref()).is_some()) {
                return None;
            }
        }
        // One click asks with the main hand and then the other: what the main hand's use did (a gate opened, a pie
        // bitten) is not done again by the other.
        static USED_AT: Mutex<Option<([i32; 3], i64)>> = Mutex::new(None);
        if is_mod
            && off_hand
            && USED_AT.lock().unwrap_or_else(|e| e.into_inner()).is_some_and(|(at, t)| at == pos && (self.world.game_time - t).abs() <= 2)
        {
            return Some(true);
        }
        if is_mod {
            Self::java1710_put_unknown(runtime, link, pos, state);
            // The runtime's player is as hungry as Horizon's (a pie, a cake of theirs is eaten only by one who is hungry).
            let fed = self.player.as_ref().map(|p| (p.health.food.food, p.health.food.saturation));
            if let Some((food, saturation)) = fed {
                let _ = runtime.call_with("food", &[I32(food), F64(f64::from(saturation))]);
            }
            // Their code looks at what is in the hand (a meter reads the wire, a wrench turns a machine).
            if !off_hand {
                self.java1710_sync_in(runtime);
            }
            let held = if off_hand { -1 } else { self.selected as i32 };
            let used = runtime.call_with("use", &[x.clone(), y.clone(), z.clone(), I32(face), I32(held)]).ok();
            // What the click did to the items (a lamp put in, a tool worn).
            if !off_hand && used.as_deref().is_some_and(|u| u == "true" || u == "gui") {
                self.java1710_sync_out(runtime);
            }
            // What it ate: Horizon's player's hunger as the runtime's is now.
            if fed.is_some()
                && let Ok(now) = runtime.call_with("food", &[I32(-1), F64(0.0)])
                && let Some((food, saturation)) = now.split_once('|')
                && let (Ok(food), Ok(saturation)) = (food.parse::<i32>(), saturation.parse::<f32>())
                && let Some(p) = self.player.as_mut()
                && (food, saturation) != fed.unwrap_or_default()
            {
                p.health.food.food = food;
                p.health.food.saturation = saturation;
            }
            {
                static SAID: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
                if SAID.fetch_add(1, std::sync::atomic::Ordering::Relaxed) < 300 {
                    note(&format!("use of their block {:?} at {pos:?}: {used:?}", link.to_runtime.get(&state)));
                }
            }
            // ("gui": it asked for a screen, which may be one with no container.)
            let asked = used.as_deref() == Some("gui");
            if asked || used.as_deref() == Some("true") {
                *USED_AT.lock().unwrap_or_else(|e| e.into_inner()) = Some((pos, self.world.game_time));
                // A screen the click opened: the mods' container.
                if let Ok(container) = runtime.call_with("container", &[])
                    && (asked
                        || serde_json::from_str::<serde_json::Value>(&container)
                            .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0))
                {
                    // The player's own items go into the runtime's player first: the container's
                    // player slots show them.
                    self.java1710_sync_in(runtime);
                    // The block's own screen, as the mod draws it (LOTR's barrel, its ovens and tables), from the mods'
                    // client; the container drawn here as plain slots only when that client has no screen for it.
                    let _ = runtime.call_with("closeContainer", &[]);
                    self.java1710_gui_size(runtime);
                    let own = runtime.call_with("guiBlock", &[x.clone(), y.clone(), z.clone(), I32(face)]).unwrap_or_default();
                    if (own.starts_with('@') || own.split(',').next().is_some_and(|w| w.parse::<i32>().is_ok())) && self.java1710_show_gui(&own) {
                        BLOCK_GUI.store(true, std::sync::atomic::Ordering::Relaxed);
                        return Some(true);
                    }
                    let _ = runtime.call_with("use", &[x.clone(), y.clone(), z.clone(), I32(face)]);
                    let container = runtime.call_with("container", &[]).unwrap_or(container);
                    if serde_json::from_str::<serde_json::Value>(&container)
                        .is_ok_and(|v| v.get("window").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0)
                    {
                        self.java1710_show(&container);
                    }
                }
                return Some(true);
            }
        }
        // An item of the mods' (a block, a cable, a tool) used on the block: the runtime's own code places or
        // uses it, as the player looks (stairs and logs face by it) and where the click was.
        let hand = if off_hand { super::Hand::Off } else { super::Hand::Main };
        let held = self.with_hand(hand, |g| g.held().cloned())?;
        // A mod's bow is the game's own bow: its use is the game's.
        if horizon_items::mod_bows::get(&held.item).is_some() {
            return None;
        }
        let (name, meta) = runtime_item(&held.item).filter(|(n, _)| !n.starts_with("minecraft:"))?;
        // The ground round the click, as Horizon has it: a bed's head, a banner or a door wants solid ground under its
        // other half too (the runtime knows only the mods' blocks and its own terrain).
        // (Told again for a click: what the runtime has there may have changed since.)
        GROUND
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .retain(|p, _| (p[0] - pos[0]).abs() > 2 || (p[2] - pos[2]).abs() > 2 || (p[1] - pos[1]).abs() > 4);
        self.java1710_ground(runtime, link, pos);
        let (yaw, pitch) = self.player.as_ref().map_or((0.0, 0.0), |p| (p.yaw, p.pitch));
        let frac = |v: f64, base: i32| (v - f64::from(base)).clamp(0.0, 1.0);
        let count = held.count as i32;
        let name_for_log = name.clone();
        let after = runtime
            .call_with(
                "useItem",
                &[
                    x,
                    y,
                    z,
                    I32(face),
                    Str(name),
                    I32(meta),
                    I32(count),
                    F64(frac(point[0], pos[0])),
                    F64(frac(point[1], pos[1])),
                    F64(frac(point[2], pos[2])),
                    F64(f64::from(yaw)),
                    F64(f64::from(pitch)),
                ],
            )
            .ok()?;
        {
            static SAID: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
            if SAID.fetch_add(1, std::sync::atomic::Ordering::Relaxed) < 300 {
                note(&format!("use of {} (their {name_for_log}) on {pos:?} face {face}: {after}", held.item));
            }
        }
        if after == "false" {
            return None;
        }
        let left: i32 = after.parse().ok()?;
        if left != count && self.mode != horizon_client::command::args::GameMode::Creative {
            let replaced = (left > 0).then(|| {
                let mut stack = held.clone();
                stack.count = left as u32;
                stack
            });
            self.with_hand(hand, |g| *g.held_mut() = replaced);
        }
        Some(true)
    }
}

/// The 1.7.10 container screen open now: its slots as the runtime last said, and where the panel is.
static OPEN: Mutex<Option<Open>> = Mutex::new(None);

/// The inventory slots that went into the runtime's player (the rest are Horizon's alone).
static SYNCED: Mutex<Vec<bool>> = Mutex::new(Vec::new());

struct Open {
    /// Slot positions in the panel, in the container's order.
    slots: Vec<(i32, i32)>,
    left: i32,
    top: i32,
}

/// The panel's width (vanilla's inventory screens: 176).
const PANEL_W: i32 = 176;

/// A stack of the runtime's (`[name, meta, count]`) as the item operation's SNBT.
fn stack_snbt(stack: &serde_json::Value) -> Option<String> {
    let name = stack.get(0)?.as_str()?;
    let meta = stack.get(1).and_then(serde_json::Value::as_i64).unwrap_or(0);
    let count = stack.get(2).and_then(serde_json::Value::as_i64).unwrap_or(1).max(1);
    let id = {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        let items = mapping.as_ref().map(|m| &m.items);
        items
            .and_then(|m| m.get(&format!("{name}|{meta}")).or_else(|| m.get(&format!("{name}|0"))))
            .cloned()
            .unwrap_or_else(|| name.to_string())
    };
    let data = stack.get(3).and_then(serde_json::Value::as_str).unwrap_or_default();
    Some(format!("{{id:\"{id}\",count:{count}{}}}", data_snbt(data)))
}

/// Horizon's item id to the 1.7.10 `(name, meta)`, from the mapping's items.
impl super::Game<'_> {
    /// The runtime's particles (`name,x,y,z,ox,oy,oz,speed,count;`), shown to Horizon's players.
    fn java1710_particles(&mut self, list: &str) {
        let dimension = self.dim.id();
        for entry in list.split(';').filter(|e| !e.is_empty()) {
            let mut f = entry.split(',');
            let Some(name) = f.next() else {
                continue;
            };
            let Some(ty) = particle_of(name) else {
                static SAID: std::sync::LazyLock<Mutex<std::collections::HashSet<String>>> = std::sync::LazyLock::new(Default::default);
                if SAID.lock().unwrap_or_else(|e| e.into_inner()).insert(name.to_owned()) {
                    log::warn!("1.7.10 mods: a particle Horizon has none for: {name}");
                }
                continue;
            };
            let n: Vec<f64> = f.filter_map(|v| v.parse().ok()).collect();
            let [x, y, z, ox, oy, oz, speed, count] = n[..] else {
                continue;
            };
            let Some(ty) = horizon_client_core::particle_type::ParticleType::from_name(ty) else {
                continue;
            };
            let mut options = horizon_client::particles::ParticleOptions::simple(ty);
            if matches!(ty, horizon_client_core::particle_type::ParticleType::Dust) {
                // Redstone's red (1.7.10 gives its colour as the velocity, none for red).
                options.color = [1.0, 0.0, 0.0, 1.0];
                options.scale = 1.0;
            }
            self.lan_send_particles(super::lan_particles::QueuedParticle {
                dimension,
                options: options.into(),
                state: None,
                at: [x, y, z],
                spread: [ox, oy, oz],
                speed: [speed; 3],
                count: (count as i32).clamp(0, 100),
                randomization: 0,
                force: false,
            });
        }
    }

    /// A mod's bow or crossbow let go with `ammo` (drawn `charge` ticks; a crossbow fully): shot by the mod's own code in
    /// the runtime (its own projectile: LOTR's crossbow bolt, its poisoned arrow, with the weapon's damage), which its
    /// world draws and sends here. False when the runtime did not shoot (Horizon's own arrow goes then).
    pub(in crate::game) fn java1710_fire(&mut self, weapon: &horizon_client::items::ItemStack, ammo: &horizon_client::items::ItemStack, charge: i32) -> bool {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        if self.remote.is_some() || horizon_items::mod_bows::get(&weapon.item).is_none() {
            return false;
        }
        let (Some((wn, wm)), Some((an, am))) = (runtime_item(&weapon.item), runtime_item(&ammo.item)) else {
            return false;
        };
        let Some(mut guard) = lock_interactive() else {
            return false;
        };
        let Some(runtime) = guard.as_mut() else {
            return false;
        };
        let shot = runtime.call_with("fire", &[Str(wn.clone()), I32(wm), Str(an.clone()), I32(am), I32(charge), Str(item_data(weapon)), Str(item_data(ammo))]);
        note(&format!("{wn} let go with {an} ({charge} ticks): their code shot: {shot:?}"));
        shot.is_ok_and(|a| a == "true")
    }
}

/// 1.7.10's particle name as this version's; None for one it has not (or one that needs a block or an item).
fn particle_of(name: &str) -> Option<&'static str> {
    Some(match name {
        "explode" => "minecraft:poof",
        "largeexplode" => "minecraft:explosion",
        "hugeexplosion" => "minecraft:explosion_emitter",
        "fireworksSpark" => "minecraft:firework",
        "bubble" => "minecraft:bubble",
        "wake" => "minecraft:fishing",
        "splash" => "minecraft:splash",
        "suspended" | "depthsuspend" => "minecraft:underwater",
        "crit" => "minecraft:crit",
        "magicCrit" => "minecraft:enchanted_hit",
        "smoke" => "minecraft:smoke",
        "largesmoke" => "minecraft:large_smoke",
        "spell" | "mobSpell" | "mobSpellAmbient" => "minecraft:effect",
        "instantSpell" => "minecraft:instant_effect",
        "witchMagic" => "minecraft:witch",
        "dripWater" => "minecraft:dripping_water",
        "dripLava" => "minecraft:dripping_lava",
        "angryVillager" => "minecraft:angry_villager",
        "happyVillager" => "minecraft:happy_villager",
        "townaura" => "minecraft:mycelium",
        "note" => "minecraft:note",
        "portal" => "minecraft:portal",
        "enchantmenttable" => "minecraft:enchant",
        "flame" => "minecraft:flame",
        "lava" => "minecraft:lava",
        "cloud" => "minecraft:cloud",
        "reddust" => "minecraft:dust",
        "snowballpoof" | "snowshovel" => "minecraft:item_snowball",
        "slime" => "minecraft:item_slime",
        "heart" => "minecraft:heart",
        _ => return None,
    })
}

fn runtime_item(id: &str) -> Option<(String, i32)> {
    // Horizon's item id to their `name|meta`, made once from the mapping (a search of its thousands of items each time
    // was a search for each dropped item and worn piece each tick); again when the mapping is another.
    static BY_ID: Mutex<Option<(usize, HashMap<String, String>)>> = Mutex::new(None);
    let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(m) = mapping.as_ref() {
        let mut by_id = BY_ID.lock().unwrap_or_else(|e| e.into_inner());
        if by_id.as_ref().is_none_or(|(n, _)| *n != m.items.len()) {
            let mut made = HashMap::with_capacity(m.items.len());
            // The first key for an id, as the search found it.
            for (key, v) in &m.items {
                made.entry(v.clone()).or_insert_with(|| key.clone());
            }
            *by_id = Some((m.items.len(), made));
        }
        if let Some(key) = by_id.as_ref().and_then(|(_, map)| map.get(id)) {
            let (name, meta) = key.rsplit_once('|')?;
            return Some((name.to_string(), meta.parse().ok()?));
        }
    }
    id.starts_with("minecraft:").then(|| content1710::old_item(id).map_or_else(|| (id.to_string(), 0), |(n, m)| (n, m as i32)))
}

/// The 1.7.10 stack back as a Horizon stack.
/// Horizon saved its world for good (save-all, closing): the 1.7.10 server saves too (its players' data and worlds, LOTR's
/// alignment, fast travel and quests with them), at most once every few seconds (a save goes through each level).
pub(crate) fn save_now() {
    static LAST: Mutex<Option<std::time::Instant>> = Mutex::new(None);
    {
        let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
        if last.is_some_and(|t| t.elapsed() < Duration::from_secs(5)) {
            return;
        }
        *last = Some(std::time::Instant::now());
    }
    let Some(mut guard) = lock_interactive() else {
        log::warn!("1.7.10 mods: busy, their world not saved with this one");
        return;
    };
    let Some(runtime) = guard.as_mut() else {
        return;
    };
    match runtime.call_with("saveNow", &[]) {
        Ok(said) => log::info!("1.7.10 mods: their world {said}"),
        Err(e) => log::warn!("1.7.10 mods: their world not saved: {e}"),
    }
}

/// Horizon's player is about to be hurt: wearing a mod's armour, the 1.7.10 game's `LivingAttackEvent` is fired for it
/// (that armour put on their player, the hit's kind as theirs), and a mod that cancels it (LOTR's galvorn against
/// projectiles) cancels the hit here. Never waits for a busy runtime (then the hit goes on).
pub(crate) fn hurt_player(hurting: &horizon_client::health::Hurting<'_>, amount: f32) -> bool {
    use horizon_jvm_remote::wire::Value::{F64, Str};
    let horizon_client::health::Hurting::Player(_, source) = hurting else {
        return false;
    };
    let worn = ARMOR.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if !worn.iter().any(|w| !w.is_empty() && !w.starts_with("minecraft:")) {
        return false;
    }
    let Ok(mut guard) = RUNTIME.try_lock() else {
        return false;
    };
    let Some(runtime) = guard.as_mut() else {
        return false;
    };
    let kind = source.damage_type.strip_prefix("minecraft:").unwrap_or(source.damage_type);
    match runtime.call_with("armorAttack", &[Str(kind.to_string()), F64(f64::from(amount)), Str(worn.join(";"))]) {
        Ok(answer) => answer == "canceled",
        Err(e) => {
            log::warn!("1.7.10 mods: a hit put to their armour: {e}");
            false
        }
    }
}

/// A mod block's drops as the 1.7.10 game rolls them now (`Block.getDrops`, with the tool's fortune): random drops (a
/// leaf's sapling or fruit, a crop's seeds by its age) come out as in 1.7.10, which a loot table sampled once at export
/// can't do. `None` (Horizon's loot table decides): not one of the runtime's mod blocks, one with a drops path of its own
/// (`tiled`), a silk touch tool, or the runtime busy or not in step there.
pub(crate) fn block_drops(
    state: BlockStateId,
    pos: [i32; 3],
    tool: Option<&horizon_items::items::ItemStack>,
) -> Option<Vec<horizon_items::items::ItemStack>> {
    use horizon_jvm_remote::wire::Value::{I32, Str};
    if tool.is_some_and(|t| t.enchantment_level("minecraft:silk_touch") > 0) {
        return None;
    }
    // Never waited for: the runtime's turn holds these while it sets blocks, and a block it breaks that way rolls its
    // drops here, on the same thread (waiting would stop the server). Then Horizon's loot table decides.
    let (name, _) = LINK.try_lock().ok()?.as_ref()?.to_runtime.get(&state).cloned()?;
    if name.starts_with("minecraft:") || MAPPING.try_lock().ok()?.as_ref().is_some_and(|m| m.tiled.contains(&name)) {
        return None;
    }
    let fortune = tool.map_or(0, |t| t.enchantment_level("minecraft:fortune")) as i32;
    // Never a long wait: the turn may hold it on this very thread (a block it set broke another).
    let mut guard = None;
    for _ in 0..4 {
        if let Ok(g) = RUNTIME.try_lock() {
            guard = Some(g);
            break;
        }
        std::thread::sleep(Duration::from_millis(2));
    }
    let mut guard = guard?;
    let runtime = guard.as_mut()?;
    let list = runtime
        .call_with("blockDrops", &[I32(pos[0]), I32(pos[1]), I32(pos[2]), Str(name), I32(fortune)])
        .ok()?;
    if list == "-" {
        return None;
    }
    Some(
        list.split(';')
            .filter_map(|entry| {
                let f: Vec<&str> = entry.split(',').collect();
                let [name, meta, count, data] = f[..] else { return None };
                horizon_stack(name, meta.parse().ok()?, count.parse().ok()?, data)
            })
            .collect(),
    )
}

/// Their stack's own data (`hexOf`: a LOTR modifier, a pouch's contents), kept with Horizon's stack as its custom data.
const ITEM_DATA: &str = "forge1710";

fn item_data(stack: &horizon_items::items::ItemStack) -> String {
    match stack.custom_data().and_then(|c| c.get(&ITEM_DATA.into())) {
        Some(horizon_core::nbt::Tag::String(hex)) => hex.to_string().unwrap_or_default(),
        _ => String::new(),
    }
}

/// The `components` part of an item's SNBT that keeps `data` (nothing for none).
fn data_snbt(data: &str) -> String {
    if data.is_empty() || !data.bytes().all(|b| b.is_ascii_hexdigit()) {
        return String::new();
    }
    format!(",components:{{\"minecraft:custom_data\":{{{ITEM_DATA}:\"{data}\"}}}}")
}

fn horizon_stack(name: &str, meta: i64, count: i64, data: &str) -> Option<horizon_items::items::ItemStack> {
    let id = {
        let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
        mapping
            .as_ref()
            .and_then(|m| m.items.get(&format!("{name}|{meta}")).or_else(|| m.items.get(&format!("{name}|0"))))
            .cloned()
            .or_else(|| content1710::new_item(name, meta))
            .or_else(|| name.starts_with("minecraft:").then(|| name.to_string()))?
    };
    let (tag, _) = horizon_core::nbt::parse_snbt(&format!("{{id:\"{id}\",count:{count}{}}}", data_snbt(data))).ok()?;
    horizon_items::item_nbt::item_from_nbt(&tag)
}

/// What closes their screen in a window (`java_screen::CLIENT_WINDOW`).
const CLOSE_FRAME: &[u8] = br#"{"window":-1,"close":true}"#;
/// Whose stacks those are (`java1710_holder`), once any were put in.
static HOLDER: Mutex<Option<Option<u32>>> = Mutex::new(None);
/// The stacks put into the runtime's player, by slot: each with the metadata and data it was sent as. Their stacks say
/// only name, metadata, count and data, so what comes back is laid over these (enchantments, names, wear stay).
static SENT: Mutex<Vec<Option<(horizon_items::items::ItemStack, i32, String)>>> = Mutex::new(Vec::new());

/// `back` (their stack, of metadata `meta` and `data`) as the sent stack it came from, keeping all Horizon knows of it.
fn keep_own(
    sent: &[Option<(horizon_items::items::ItemStack, i32, String)>],
    slot: usize,
    back: horizon_items::items::ItemStack,
    meta: i64,
    data: &str,
) -> horizon_items::items::ItemStack {
    let same = |s: &&(horizon_items::items::ItemStack, i32, String)| s.0.item == back.item;
    let here = sent.get(slot).and_then(Option::as_ref).filter(same);
    // Its own slot unchanged, else one it was moved or split from, else its own slot with data their game changed.
    let from = here
        .filter(|s| s.2 == data)
        .or_else(|| sent.iter().flatten().find(|s| same(s) && s.2 == data))
        .or(here);
    let Some((own, sent_meta, sent_data)) = from else {
        return back;
    };
    let mut kept = own.clone();
    kept.count = back.count;
    // Metadata is a tool's wear to their game: what it wore there is added.
    let worn = meta - i64::from(*sent_meta);
    if worn != 0 {
        kept.damage = u32::try_from(i64::from(kept.damage) + worn).unwrap_or(0);
    }
    if data != sent_data {
        let custom = back.custom_data().map(|c| horizon_core::nbt::Tag::Compound(c.clone()));
        kept.data_mut().set_other("minecraft:custom_data", custom);
    }
    kept
}

impl super::Game<'_> {
    /// Whose stacks the runtime's player holds: the connection acted for (none: the game's own player).
    fn java1710_holder(&self) -> Option<u32> {
        self.lan_acting
    }

    /// Puts the player's inventory stacks the runtime knows into its player (the rest stay out of
    /// its reach), remembering which slots went.
    fn java1710_sync_in(&mut self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::{I32, Str};
        self.java1710_close_others(runtime);
        let mut synced = vec![false; 36];
        let mut sent = vec![None; 36];
        for slot in 0..36usize {
            let stack = self.inventory.get(slot).and_then(|s| s.as_ref());
            let known = stack.and_then(|s| runtime_item(&s.item).map(|(n, m)| (n, m, s.count as i32)));
            let data = stack.map_or_else(String::new, item_data);
            let call = match known {
                Some((name, meta, count)) => {
                    synced[slot] = true;
                    sent[slot] = stack.map(|s| (s.clone(), meta, data.clone()));
                    runtime.call_with("setSlot", &[I32(slot as i32), Str(name), I32(meta), I32(count), Str(data)])
                }
                None => runtime.call_with("setSlot", &[I32(slot as i32), Str(String::new()), I32(0), I32(0)]),
            };
            if call.as_deref() == Ok("false") {
                // The runtime has no such item: it stays Horizon's, and the runtime's slot is emptied (what it held
                // before would show, and come back as the player's).
                synced[slot] = false;
                sent[slot] = None;
                let _ = runtime.call_with("setSlot", &[I32(slot as i32), Str(String::new()), I32(0), I32(0)]);
            }
        }
        *HOLDER.lock().unwrap_or_else(|e| e.into_inner()) = Some(self.java1710_holder());
        *SYNCED.lock().unwrap_or_else(|e| e.into_inner()) = synced;
        *SENT.lock().unwrap_or_else(|e| e.into_inner()) = sent;
    }

    /// The mods know one player with one screen: one another player has open is closed as they would close it, what they
    /// moved in it theirs, before this player's stacks go in. (Closed later, their items were this one's, and what they had
    /// put in a machine was in their hands as well.)
    fn java1710_close_others(&mut self, runtime: &mut forge1710::Runtime1710) {
        let Some(Some(other)) = *HOLDER.lock().unwrap_or_else(|e| e.into_inner()) else {
            return;
        };
        if self.lan_acting == Some(other)
            || !Self::java1710_screen_open()
            || *SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner()) != Some(other)
        {
            return;
        }
        let closed = self.as_guest(other, |game| {
            if CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed) {
                game.java1710_gui_closed(runtime);
            } else {
                game.java1710_sync_out(runtime);
                *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = None;
                let _ = runtime.call_with("closeContainer", &[]);
            }
            game.java1710_frame_to(other, CLOSE_FRAME);
        });
        if closed.is_some() {
            SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner()).take();
        }
    }

    /// Takes the runtime player's inventory back into the player's: the slots that went in, and
    /// the empty ones the screen's moves put something in.
    fn java1710_sync_out(&mut self, runtime: &mut forge1710::Runtime1710) {
        // Another player's were put in since (they clicked a machine while this one had a screen open): those stay
        // theirs, and this one's go in again. Nothing of this one's waited there: it is taken out after every move.
        if HOLDER.lock().unwrap_or_else(|e| e.into_inner()).is_some_and(|h| h != self.java1710_holder()) {
            self.java1710_sync_in(runtime);
            return;
        }
        let Ok(inv) = runtime.call_with("inventory", &[]) else {
            return;
        };
        let synced = SYNCED.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let sent = SENT.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let mut now: Vec<Option<horizon_items::items::ItemStack>> = vec![None; 36];
        for entry in inv.split(';').filter(|e| !e.is_empty()) {
            let parts: Vec<&str> = entry.splitn(5, ',').collect();
            let [slot, name, meta, count, data] = parts[..] else {
                continue;
            };
            let (Ok(slot), Ok(meta), Ok(count)) = (slot.parse::<usize>(), meta.parse::<i64>(), count.parse::<i64>()) else {
                continue;
            };
            if slot < 36 {
                now[slot] = horizon_stack(name, meta, count, data).map(|s| keep_own(&sent, slot, s, meta, data));
            }
        }
        for (slot, stack) in now.into_iter().enumerate() {
            let Some(here) = self.inventory.get_mut(slot) else {
                continue;
            };
            if synced.get(slot).copied().unwrap_or(false) || (here.is_none() && stack.is_some()) {
                *here = stack;
            }
        }
    }

    /// Whether a 1.7.10 container screen is the open one.
    pub(in crate::game) fn java1710_screen_open() -> bool {
        OPEN.lock().unwrap_or_else(|e| e.into_inner()).is_some() || CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed)
    }

    /// Each player's game is told the mods' key bindings (their rows on its Controls page), once each, as `{"name","category",
    /// "default","label","categoryLabel"}`: `name` is `forge1710.` and the binding's own name, `default` its key as Horizon names
    /// keys.
    fn java1710_tell_keys(&mut self, runtime: &mut forge1710::Runtime1710) {
        static TOLD: Mutex<(Option<String>, Vec<u32>)> = Mutex::new((None, Vec::new()));
        let Some(host) = self.lan.as_ref() else {
            return;
        };
        let placed: Vec<u32> = host.hub.guests.iter().filter(|g| g.placed).map(|g| g.conn).collect();
        let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
        if placed.iter().all(|c| told.1.contains(c)) {
            return;
        }
        if told.0.is_none() {
            let Ok(list) = runtime.call("keyList") else {
                return;
            };
            let Ok(serde_json::Value::Array(list)) = serde_json::from_str::<serde_json::Value>(&list) else {
                return;
            };
            let mut bindings = BINDINGS.lock().unwrap_or_else(|e| e.into_inner());
            bindings.clear();
            let rows: Vec<serde_json::Value> = list
                .iter()
                .filter_map(|b| {
                    let desc = b.get("desc")?.as_str()?;
                    let name = format!("forge1710.{desc}");
                    bindings.push((name.clone(), desc.to_owned()));
                    let code = b.get("code").and_then(serde_json::Value::as_i64).unwrap_or(0) as i32;
                    let default = lwjgl_name(code).unwrap_or("key.keyboard.unknown");
                    let category = b.get("category").and_then(serde_json::Value::as_str).unwrap_or_default();
                    Some(serde_json::json!({
                        "name": name,
                        "category": format!("forge1710:{category}"),
                        "default": default,
                        "label": b.get("label").and_then(serde_json::Value::as_str).unwrap_or(desc),
                        "categoryLabel": b.get("categoryLabel").and_then(serde_json::Value::as_str).unwrap_or(category),
                    }))
                })
                .collect();
            note(&format!("{} key binding(s) of theirs for the Controls", rows.len()));
            told.0 = Some(serde_json::Value::Array(rows).to_string());
        }
        let data = told.0.clone().unwrap_or_default();
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        for conn in placed {
            if told.1.contains(&conn) {
                continue;
            }
            told.1.push(conn);
            host.hub.send_to(
                conn,
                &horizon_protocol::packets::play::Clientbound::CustomPayload(horizon_protocol::packets::configuration::CustomPayload {
                    channel: super::java_screen::KEY_MAPPINGS_1710.into(),
                    data: data.clone().into_bytes(),
                }),
            );
        }
    }

    /// A player's game pressed keys of the mods' bindings (`{"kind":"bind","down":true,"mappings":[names]}`, the rows its
    /// Controls bind to that key): each pressed in the mods' client, in their world; a screen it opens is shown to them.
    pub(in crate::game) fn java1710_bind_input(&mut self, conn: u32, data: &[u8]) {
        let Ok(input) = serde_json::from_slice::<serde_json::Value>(data) else {
            return;
        };
        if input.get("kind").and_then(serde_json::Value::as_str) != Some("bind") {
            return;
        }
        let Some(down) = input.get("down").and_then(serde_json::Value::as_bool) else {
            return;
        };
        let descs: Vec<String> = {
            let bindings = BINDINGS.lock().unwrap_or_else(|e| e.into_inner());
            input
                .get("mappings")
                .and_then(serde_json::Value::as_array)
                .into_iter()
                .flatten()
                .filter_map(serde_json::Value::as_str)
                .filter_map(|m| bindings.iter().find(|(n, _)| n == m).map(|(_, d)| d.clone()))
                .collect()
        };
        if descs.is_empty() {
            return;
        }
        if !down {
            // Let go wherever the player is by now: a key left held goes on acting.
            if let Some(mut guard) = lock_interactive()
                && let Some(runtime) = guard.as_mut()
            {
                for desc in descs {
                    if let Err(e) = runtime.call_with("releaseBinding", &[horizon_jvm_remote::wire::Value::Str(desc)]) {
                        log::warn!("1.7.10 mods: a key let go: {e}");
                    }
                }
            }
            return;
        }
        // The host has no player of its own: the press is the guest's, in their level (as their turn is, `tick_java1710`).
        if self.player.is_none() && self.lan.is_some() {
            let _ = self.for_player(super::commands::Target::Guest(conn), |game| game.java1710_press_bindings(conn, descs));
            return;
        }
        self.java1710_press_bindings(conn, descs);
    }

    fn java1710_press_bindings(&mut self, conn: u32, descs: Vec<String>) {
        use horizon_jvm_remote::wire::Value::Str;
        if self.java1710_dimension() == i32::MIN {
            note("a key binding of theirs pressed outside their world: not pressed");
            return;
        }
        let Some(mut guard) = lock_interactive() else {
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        match runtime.call("join") {
            Ok(r) if r.starts_with("joined") => {}
            _ => return,
        }
        for desc in descs {
            note(&format!("their key binding {desc} pressed"));
            match runtime.call_with("pressBinding", &[Str(desc)]) {
                Ok(frame) if !frame.is_empty() && !frame.starts_with("error") => {
                    self.java1710_gui_size(runtime);
                    *SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner()) = Some(conn);
                    drop(guard);
                    self.java1710_show_gui(&frame);
                    return;
                }
                Ok(_) => {}
                Err(e) => log::warn!("1.7.10 mods: a key binding: {e}"),
            }
        }
    }

    /// Opens one of the 1.7.10 client's own screens (the runtime's hidden window draws it): its picture is shown, and the
    /// clicks and keys go to it.
    fn java1710_open_gui(&mut self, class: &str) -> bool {
        use horizon_jvm_remote::wire::Value::Str;
        let Some(mut guard) = lock_interactive() else {
            return false;
        };
        let Some(runtime) = guard.as_mut() else {
            return false;
        };
        match runtime.call("join") {
            Ok(r) if r.starts_with("joined") => {}
            other => {
                note(&format!("the client of the mods could not join their world for a screen: {other:?}"));
                return false;
            }
        }
        self.java1710_gui_size(runtime);
        match runtime.call_with("gui", &[Str(class.into())]) {
            Ok(frame) => self.java1710_show_gui(&frame),
            Err(e) => {
                log::warn!("1.7.10 mods: the screen {class} did not open: {e}");
                false
            }
        }
    }

    /// A frame of the client's screen (`w,h,scale,rgba`) as the mod screen of the window: the picture, over the whole GUI.
    fn java1710_show_gui(&mut self, frame: &str) -> bool {
        use serde_json::json;
        // The screen as drawing operations (`Recorder1710`): drawn here as the 1.20/1.21 mods' screens are, its items
        // as this game's own.
        if let Some(ops) = frame.strip_prefix('@') {
            let Ok(serde_json::Value::Array(ops)) = serde_json::from_str::<serde_json::Value>(ops) else {
                note("a screen of the client gave operations that don't read");
                return false;
            };
            let ops: Vec<serde_json::Value> = ops.into_iter().filter_map(java1710_screen_op).collect();
            note(&format!("a screen of the client shown as {} operation(s), for connection {:?}", ops.len(), self.lan_acting));
            CLIENT_GUI.store(true, std::sync::atomic::Ordering::Relaxed);
            let frame = json!({"window": super::java_screen::CLIENT_WINDOW, "ops": ops});
            self.java1710_frame_out(frame.to_string().as_bytes());
            return true;
        }
        let mut parts = frame.splitn(4, ',');
        let (Some(w), Some(h), Some(_scale), Some(rgba)) = (parts.next(), parts.next(), parts.next(), parts.next()) else {
            note(&format!("a screen of the client gave no picture: {}", &frame[..frame.len().min(200)]));
            return false;
        };
        if rgba.is_empty() {
            return false;
        }
        // Over the whole window that shows it (its GUI size; this game, acting for that window, may have none).
        let (gw, gh) = WINDOW_GUI.lock().unwrap_or_else(|e| e.into_inner()).unwrap_or_else(|| {
            let (gw, gh) = self.gui_size();
            (gw as i32, gh as i32)
        });
        // Zlib'd pixels ("z:"): passed on as they are, unpacked by the window (`java_screen::image_pixels`).
        let mut image = json!({"op": "image", "name": "horizon:dynamic/forge1710_screen", "width": w.parse::<i64>().unwrap_or(0), "height": h.parse::<i64>().unwrap_or(0)});
        match rgba.strip_prefix("z:") {
            Some(packed) => image["rgbaz"] = json!(packed),
            None => image["rgba"] = json!(rgba),
        }
        let ops = vec![
            image,
            json!({"op": "blit", "texture": "horizon:dynamic/forge1710_screen", "x0": 0, "y0": 0, "x1": gw, "y1": gh}),
        ];
        CLIENT_GUI.store(true, std::sync::atomic::Ordering::Relaxed);
        let frame = json!({"window": super::java_screen::CLIENT_WINDOW, "ops": ops});
        self.java1710_frame_out(frame.to_string().as_bytes());
        true
    }

    /// Input to the open screen of the client: a mouse event at a place of the picture, a key, or closing.
    fn java1710_gui_input(&mut self, input: &serde_json::Value) {
        use horizon_jvm_remote::wire::Value::{F64, I32, Str};
        let kind = input.get("kind").and_then(serde_json::Value::as_str).unwrap_or_default();
        if kind != "move" {
            note(&format!("screen input {input}"));
        }
        let (gw, gh) = WINDOW_GUI.lock().unwrap_or_else(|e| e.into_inner()).map_or_else(
            || {
                let (gw, gh) = self.gui_size();
                (f64::from(gw as i32), f64::from(gh as i32))
            },
            |(w, h)| (f64::from(w), f64::from(h)),
        );
        let at = |key: &str| input.get(key).and_then(serde_json::Value::as_f64).unwrap_or(0.0);
        static DOWN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
        let button = if input.get("button").and_then(serde_json::Value::as_i64) == Some(3) { 1 } else { 0 };
        // Closing always closes the window: with the runtime busy, its own screen is closed on its next turn.
        if kind == "close"
            && let Ok(mut guard) = RUNTIME.try_lock()
            && let Some(runtime) = guard.as_mut()
        {
            self.java1710_gui_closed(runtime);
            drop(guard);
            self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
            return;
        } else if kind == "close" {
            CLIENT_GUI.store(false, std::sync::atomic::Ordering::Relaxed);
            CLOSE_PENDING.store(true, std::sync::atomic::Ordering::Relaxed);
            self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
            return;
        }
        let Some(mut guard) = lock_interactive() else {
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            return;
        };
        let answer = match kind {
            "close" => {
                CLIENT_GUI.store(false, std::sync::atomic::Ordering::Relaxed);
                let _ = runtime.call("guiClose");
                // A block's screen lent the player's items to the mods' client: they come back.
                if BLOCK_GUI.swap(false, std::sync::atomic::Ordering::Relaxed) {
                    self.java1710_sync_out(runtime);
                }
                drop(guard);
                self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
                return;
            }
            "press" | "release" | "move" => {
                let held = input.get("mods").and_then(serde_json::Value::as_i64).unwrap_or(0) as i32 & 7;
                let pressed = kind == "press";
                if pressed || kind == "release" {
                    DOWN.store(pressed, std::sync::atomic::Ordering::Relaxed);
                }
                let sent = if kind == "move" && DOWN.load(std::sync::atomic::Ordering::Relaxed) { "drag" } else { kind };
                runtime.call_with("guiMouse", &[Str(sent.into()), F64(at("x") / gw), F64(at("y") / gh), I32(button | held << 8)])
            }
            "key" => {
                let code = lwjgl_key(input.get("key").and_then(serde_json::Value::as_i64).unwrap_or(-1) as i32);
                match code {
                    // A letter comes as its character (`char`); the rest are keys of their own.
                    Some((code, ch)) if ch == 0 || code == 1 => runtime.call_with("guiKey", &[I32(if code == 1 { 27 } else { 0 }), I32(code)]),
                    _ => return,
                }
            }
            "char" => {
                let ch = input.get("char").and_then(serde_json::Value::as_i64).unwrap_or(0) as i32;
                let lower = char::from_u32(ch as u32).map_or(' ', |c| c.to_ascii_lowercase());
                let code = if lower.is_ascii_lowercase() { LETTERS[(lower as u8 - b'a') as usize] } else { 0 };
                runtime.call_with("guiKey", &[I32(ch), I32(code)])
            }
            _ => return,
        };
        let Ok(frame) = answer else {
            return;
        };
        // A move is not waited for: its frame comes with the next turn's (`guiFrame`).
        if frame.is_empty() {
            return;
        }
        let open = runtime.call("guiScreen").map(|s| !s.is_empty()).unwrap_or(true);
        if !open {
            self.java1710_gui_closed(runtime);
            drop(guard);
            self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
            return;
        }
        drop(guard);
        self.java1710_show_gui(&frame);
    }

    /// Horizon's own mobs near the player as ghosts in their world (`World1710.ghosts`): their mobs see them and
    /// attack them; what they did comes back as hits on Horizon's mobs.
    fn java1710_ghosts(&mut self, runtime: &mut forge1710::Runtime1710, at: [f64; 3]) {
        use horizon_jvm_remote::wire::Value::Str;
        use std::fmt::Write;
        let proxies: std::collections::HashSet<u32> = PROXIES.lock().unwrap_or_else(|e| e.into_inner()).values().copied().collect();
        let mut spec = String::new();
        for m in &self.mobs {
            if m.removed || !m.alive() || proxies.contains(&m.id) || (m.position.x - at[0]).abs() > 48.0 || (m.position.z - at[2]).abs() > 48.0 {
                continue;
            }
            let Some(name) = runtime_vanilla_name(&m.kind.id) else {
                continue;
            };
            let _ = write!(spec, "{},{},{:.3},{:.3},{:.3},{:.1},{:.1};", m.id, name, m.position.x, m.position.y, m.position.z, m.yaw, m.health);
        }
        let Ok(hurts) = runtime.call_with("ghostsLater", &[Str(spec)]) else {
            return;
        };
        for entry in hurts.split(';').filter(|e| !e.is_empty()) {
            let f: Vec<&str> = entry.split(',').collect();
            let [id, amount, x, y, z] = f[..] else {
                continue;
            };
            // Another player's ghost there: theirs to take, on the next turn of the whole game.
            if let Some(uuid) = id.strip_prefix('p') {
                if let (Ok(uuid), Ok(amount)) = (u128::from_str_radix(uuid, 16), amount.parse::<f32>()) {
                    PLAYER_HURTS.lock().unwrap_or_else(|e| e.into_inner()).push((uuid, amount));
                }
                continue;
            }
            let (Ok(id), Ok(amount), Ok(x), Ok(y), Ok(z)) = (id.parse::<u32>(), amount.parse::<f32>(), x.parse::<f64>(), y.parse::<f64>(), z.parse::<f64>()) else {
                continue;
            };
            let damage = horizon_client::mobs::Damage {
                kind: horizon_client::mobs::DamageKind::MobAttack,
                attacker: None,
                from: Some([x, y, z]),
                attacker_species: None,
                direct: false,
                direct_on_fire: false,
            };
            self.command_damage_mob(id, amount, damage);
        }
    }

    /// Every player riding stand-in `mob` gets off it (their mount threw their player off there).
    fn java1710_off_mount(&mut self, mob: u32) {
        if self.riding == Some(mob) {
            self.dismount_mount();
        }
        let conns: Vec<u32> = self
            .lan
            .iter()
            .flat_map(|h| h.hub.guests.iter())
            .filter(|g| g.vehicle == Some(mob))
            .map(|g| g.conn)
            .collect();
        for conn in conns {
            let _ = self.as_guest(conn, |g| g.dismount_mount());
        }
    }

    /// Their client's screen is gone (closed by Escape there, or by their code): so is the window's, and a block's
    /// screen gives the player's items back.
    fn java1710_gui_closed(&mut self, runtime: &mut forge1710::Runtime1710) {
        CLIENT_GUI.store(false, std::sync::atomic::Ordering::Relaxed);
        let _ = runtime.call("guiClose");
        if BLOCK_GUI.swap(false, std::sync::atomic::Ordering::Relaxed) {
            self.java1710_sync_out(runtime);
        }
    }

    /// Shows the container the runtime said (`{"class","window","slots":[[x,y,stack|null]],"cursor"}`)
    /// as a mod screen: a panel, the slots, their items, and the stack on the cursor.
    fn java1710_show(&mut self, container: &str) {
        use serde_json::{Value, json};
        let Ok(v) = serde_json::from_str::<Value>(container) else {
            return;
        };
        // Window 0 is the player's own inventory: no screen of a mod's.
        if v.get("window").and_then(Value::as_i64).unwrap_or(0) == 0 {
            return;
        }
        let Some(list) = v.get("slots").and_then(Value::as_array) else {
            return;
        };
        if list.is_empty() {
            return;
        }
        let (gw, gh) = {
            let (w, h) = self.gui_size();
            (w as i32, h as i32)
        };
        let bottom = list.iter().filter_map(|s| s.get(1)?.as_i64()).max().unwrap_or(0) as i32;
        let height = bottom + 16 + 8;
        // As wide as its slots (a mod's screen can be wider than a chest's).
        let width = (list.iter().filter_map(|s| s.get(0)?.as_i64()).max().unwrap_or(0) as i32 + 16 + 8).max(PANEL_W);
        let (left, top) = ((gw - width) / 2, (gh - height) / 2);
        let mut ops = vec![
            json!({"op": "fill", "x0": left - 1, "y0": top - 1, "x1": left + width + 1, "y1": top + height + 1, "color": 0xFF000000u32 as i64}),
            json!({"op": "fill", "x0": left, "y0": top, "x1": left + width, "y1": top + height, "color": 0xFFC6C6C6u32 as i64}),
        ];
        let mut slots = Vec::new();
        let mut items = Vec::new();
        for slot in list {
            let x = slot.get(0).and_then(Value::as_i64).unwrap_or(0) as i32;
            let y = slot.get(1).and_then(Value::as_i64).unwrap_or(0) as i32;
            slots.push((x, y));
            let (sx, sy) = (left + x, top + y);
            ops.push(json!({"op": "fill", "x0": sx - 1, "y0": sy - 1, "x1": sx + 17, "y1": sy + 17, "color": 0xFF373737u32 as i64}));
            ops.push(json!({"op": "fill", "x0": sx, "y0": sy, "x1": sx + 16, "y1": sy + 16, "color": 0xFF8B8B8Bu32 as i64}));
            if let Some(stack) = slot.get(2).filter(|s| !s.is_null())
                && let Some(snbt) = stack_snbt(stack)
            {
                let count = stack.get(2).and_then(Value::as_i64).unwrap_or(1);
                items.push(json!({"op": "item", "x": sx, "y": sy, "item": snbt}));
                if count > 1 {
                    items.push(json!({"op": "decorations", "x": sx, "y": sy, "item": snbt, "count": count.to_string()}));
                }
            }
        }
        ops.extend(items);
        if let Some(cursor) = v.get("cursor").filter(|c| !c.is_null())
            && let Some(snbt) = stack_snbt(cursor)
        {
            ops.push(json!({"op": "item", "x": 0, "y": 0, "item": snbt, "carried": true}));
        }
        *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = Some(Open { slots, left, top });
        let frame = json!({"window": super::java_screen::CLIENT_WINDOW, "ops": ops});
        self.java1710_frame_out(frame.to_string().as_bytes());
    }

    /// A player's game's input on the mods' screen shown to them (`java_screen::INPUT`): taken as them, so what it moves is
    /// moved between their own items and the machine. False when it is for another bridge's screen.
    pub(in crate::game) fn java1710_screen_packet(&mut self, conn: u32, data: &[u8]) -> bool {
        use serde_json::Value;
        let Ok(input) = serde_json::from_slice::<Value>(data) else {
            return false;
        };
        if input.get("window").and_then(Value::as_i64) != Some(i64::from(super::java_screen::CLIENT_WINDOW))
            || *SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner()) != Some(conn)
        {
            return false;
        }
        let kind = input.get("kind").and_then(Value::as_str).unwrap_or_default();
        if !Self::java1710_screen_open() {
            // Closed there already, and still shown to them.
            if kind == "close" || kind == "key" && input.get("key").and_then(Value::as_i64) == Some(41) {
                self.java1710_frame_to(conn, CLOSE_FRAME);
            }
            return false;
        }
        if kind == "size" {
            let n = |key: &str| input.get(key).and_then(Value::as_i64).unwrap_or(0) as i32;
            if n("width") > 0 && n("height") > 0 {
                Self::java1710_window_seen((n("width"), n("height")), n("scale") as f32);
            }
            return true;
        }
        self.as_guest(conn, |game| game.java1710_screen_input(&input));
        true
    }

    /// Input to the open 1.7.10 container screen (`send_java_screen_input` while it is shown):
    /// a click on a slot is the runtime's `click`; closing releases the container.
    pub(in crate::game) fn java1710_screen_input(&mut self, input: &serde_json::Value) {
        use horizon_jvm_remote::wire::Value::I32;
        self.java1710_note_window();
        // Another player opened a screen of theirs since, on the one player the mods know: this one's is closed.
        let at_screen = *SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner());
        if let (Some(conn), Some(at_screen)) = (self.lan_acting, at_screen)
            && conn != at_screen
        {
            self.java1710_frame_to(conn, CLOSE_FRAME);
            return;
        }
        // Their player holds this one's stacks before anything is moved.
        if HOLDER.lock().unwrap_or_else(|e| e.into_inner()).is_some_and(|h| h != self.java1710_holder())
            && let Ok(mut guard) = RUNTIME.lock()
            && let Some(runtime) = guard.as_mut()
        {
            self.java1710_sync_in(runtime);
        }
        let kind = input.get("kind").and_then(serde_json::Value::as_str).unwrap_or_default();
        // Closing always closes the window's screen, the runtime there or not (one that crashed answers nothing).
        let escape = kind == "key" && input.get("key").and_then(serde_json::Value::as_i64) == Some(41);
        let kind = if escape && !CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed) { "close" } else { kind };
        let closing = kind == "close";
        let close_here = |game: &mut Self| {
            CLIENT_GUI.store(false, std::sync::atomic::Ordering::Relaxed);
            BLOCK_GUI.store(false, std::sync::atomic::Ordering::Relaxed);
            *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = None;
            game.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
        };
        if CLIENT_GUI.load(std::sync::atomic::Ordering::Relaxed) {
            if closing && lock_interactive().is_none_or(|g| g.is_none()) {
                close_here(self);
                return;
            }
            self.java1710_gui_input(input);
            return;
        }
        let Ok(mut guard) = RUNTIME.lock() else {
            if closing {
                close_here(self);
            }
            return;
        };
        let Some(runtime) = guard.as_mut() else {
            drop(guard);
            if closing {
                close_here(self);
            }
            return;
        };
        match kind {
            "close" => {
                self.java1710_sync_out(runtime);
                *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = None;
                let _ = runtime.call_with("closeContainer", &[]);
                drop(guard);
                self.java1710_frame_out(serde_json::json!({"window": super::java_screen::CLIENT_WINDOW, "close": true}).to_string().as_bytes());
            }
            "press" => {
                let at = |key: &str| input.get(key).and_then(serde_json::Value::as_i64).unwrap_or(-1000) as i32;
                let (x, y) = (at("x"), at("y"));
                let right = input.get("button").and_then(serde_json::Value::as_i64) == Some(3);
                let shift = input.get("mods").and_then(serde_json::Value::as_i64).unwrap_or(0) != 0;
                let hit = {
                    let open = OPEN.lock().unwrap_or_else(|e| e.into_inner());
                    open.as_ref().and_then(|o| {
                        o.slots.iter().position(|(sx, sy)| {
                            (o.left + sx..o.left + sx + 16).contains(&x) && (o.top + sy..o.top + sy + 16).contains(&y)
                        })
                    })
                };
                let Some(slot) = hit else {
                    return;
                };
                // ClickType: 0 pick up, 1 quick move (shift).
                let mode = if shift { 1 } else { 0 };
                match runtime.call_with("click", &[I32(slot as i32), I32(right as i32), I32(mode)]) {
                    Ok(container) => self.java1710_show(&container),
                    Err(e) => log::warn!("1.7.10 mods: a click on a slot failed: {e}"),
                }
            }
            _ => {}
        }
    }
}

/// A journey their code took the player on (a fast travel), as the command that makes it here.
static TRAVEL: Mutex<Option<String>> = Mutex::new(None);

/// A block's own screen is open (the player's items lent to the mods' client until it closes).
static BLOCK_GUI: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The native beds set where the runtime has a bed of theirs, as set.
static NATIVE_BEDS: Mutex<Vec<([i32; 3], BlockStateId)>> = Mutex::new(Vec::new());

/// The food lying on the mods' plates: (dimension, plate) to its item.
static PLATES: std::sync::LazyLock<Mutex<HashMap<(i32, [i32; 3]), (u32, horizon_items::items::ItemStack)>>> = std::sync::LazyLock::new(Default::default);

/// Whether a screen of the 1.7.10 client (LOTR's menu, map) is the one shown.
static CLIENT_GUI: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// The health last shown on each of the stand-ins of their living mobs (Horizon's own damage to one is what it lost since).
static SHOWN_HEALTH: std::sync::LazyLock<Mutex<HashMap<u32, f32>>> = std::sync::LazyLock::new(Default::default);
/// A Horizon mob's vanilla kind as their game names it (`EntityList`), for its ghost there.
fn runtime_vanilla_name(kind: &str) -> Option<&'static str> {
    Some(match kind.strip_prefix("minecraft:")? {
        "cow" => "Cow",
        "pig" => "Pig",
        "sheep" => "Sheep",
        "chicken" => "Chicken",
        "wolf" => "Wolf",
        "horse" => "EntityHorse",
        "villager" => "Villager",
        "zombie" => "Zombie",
        "zombie_villager" => "Zombie",
        "skeleton" => "Skeleton",
        "creeper" => "Creeper",
        "spider" => "Spider",
        "cave_spider" => "CaveSpider",
        "enderman" => "Enderman",
        "slime" => "Slime",
        "witch" => "Witch",
        "iron_golem" => "VillagerGolem",
        "snow_golem" => "SnowMan",
        "ocelot" | "cat" => "Ozelot",
        "squid" => "Squid",
        "bat" => "Bat",
        "mooshroom" => "MushroomCow",
        "zombified_piglin" => "PigZombie",
        "blaze" => "Blaze",
        "ghast" => "Ghast",
        "magma_cube" => "LavaSlime",
        "silverfish" => "Silverfish",
        _ => return None,
    })
}

/// The mob of theirs their player rides (its runtime id) and its stand-in here.
static RIDDEN: Mutex<Option<(i32, u32)>> = Mutex::new(None);
/// The connection whose player has the mods' screen open (`java1710_frame_out`).
static SCREEN_CONN: std::sync::Mutex<Option<u32>> = std::sync::Mutex::new(None);
/// The window's size and gui scale (`java1710_note_window`), and its GUI's (in GUI units, as its input comes).
static WINDOW: std::sync::Mutex<Option<(i32, i32, i32)>> = std::sync::Mutex::new(None);
static WINDOW_GUI: std::sync::Mutex<Option<(i32, i32)>> = std::sync::Mutex::new(None);
/// Said by the window drawing the screen itself (`java1710_window_seen`): that one holds.
static WINDOW_SEEN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// LWJGL's key codes of the letters a to z.
const LETTERS: [i32; 26] = [30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44];

/// LWJGL's key code for an SDL scancode, and whether the key types a character (a letter: its `char` carries it).
fn lwjgl_key(scancode: i32) -> Option<(i32, i32)> {
    Some(match scancode {
        4..=29 => (LETTERS[(scancode - 4) as usize], 1),
        41 => (1, 0),
        40 => (28, 0),
        42 => (14, 0),
        43 => (15, 0),
        76 => (211, 0),
        74 => (199, 0),
        77 => (207, 0),
        75 => (201, 0),
        78 => (209, 0),
        79 => (205, 0),
        80 => (203, 0),
        81 => (208, 0),
        82 => (200, 0),
        _ => return None,
    })
}

/// The mods' key bindings told to the players' Controls: Horizon's name (`forge1710.` + theirs) and their own.
static BINDINGS: Mutex<Vec<(String, String)>> = Mutex::new(Vec::new());

/// LWJGL 2's key code as Horizon names the key (`key.keyboard.l`), for a binding's default.
fn lwjgl_name(code: i32) -> Option<&'static str> {
    use winit::keyboard::KeyCode as K;
    const ALL: &[K] = &[
        K::KeyA, K::KeyB, K::KeyC, K::KeyD, K::KeyE, K::KeyF, K::KeyG, K::KeyH, K::KeyI, K::KeyJ, K::KeyK, K::KeyL, K::KeyM,
        K::KeyN, K::KeyO, K::KeyP, K::KeyQ, K::KeyR, K::KeyS, K::KeyT, K::KeyU, K::KeyV, K::KeyW, K::KeyX, K::KeyY, K::KeyZ,
        K::Digit1, K::Digit2, K::Digit3, K::Digit4, K::Digit5, K::Digit6, K::Digit7, K::Digit8, K::Digit9, K::Digit0,
        K::Minus, K::Equal, K::Backspace, K::Tab, K::BracketLeft, K::BracketRight, K::Enter, K::ControlLeft, K::Semicolon,
        K::Quote, K::Backquote, K::ShiftLeft, K::Backslash, K::Comma, K::Period, K::Slash, K::ShiftRight, K::NumpadMultiply,
        K::AltLeft, K::Space, K::CapsLock, K::F1, K::F2, K::F3, K::F4, K::F5, K::F6, K::F7, K::F8, K::F9, K::F10, K::F11,
        K::F12, K::Numpad7, K::Numpad8, K::Numpad9, K::NumpadSubtract, K::Numpad4, K::Numpad5, K::Numpad6, K::NumpadAdd,
        K::Numpad1, K::Numpad2, K::Numpad3, K::Numpad0, K::NumpadDecimal, K::NumpadEnter, K::ControlRight, K::NumpadDivide,
        K::AltRight, K::Home, K::ArrowUp, K::PageUp, K::ArrowLeft, K::ArrowRight, K::End, K::ArrowDown, K::PageDown,
        K::Insert, K::Delete,
    ];
    let key = ALL.iter().copied().find(|k| lwjgl_of(*k) == Some(code))?;
    horizon_client::keybinds::key_name(key)
}

/// A key of the window as LWJGL 2's key code (1.7.10's `Keyboard.KEY_*`).
fn lwjgl_of(key: winit::keyboard::KeyCode) -> Option<i32> {
    use winit::keyboard::KeyCode as K;
    let letters = [
        K::KeyA, K::KeyB, K::KeyC, K::KeyD, K::KeyE, K::KeyF, K::KeyG, K::KeyH, K::KeyI, K::KeyJ, K::KeyK, K::KeyL, K::KeyM,
        K::KeyN, K::KeyO, K::KeyP, K::KeyQ, K::KeyR, K::KeyS, K::KeyT, K::KeyU, K::KeyV, K::KeyW, K::KeyX, K::KeyY, K::KeyZ,
    ];
    if let Some(i) = letters.iter().position(|k| *k == key) {
        return Some(LETTERS[i]);
    }
    Some(match key {
        K::Digit1 => 2, K::Digit2 => 3, K::Digit3 => 4, K::Digit4 => 5, K::Digit5 => 6,
        K::Digit6 => 7, K::Digit7 => 8, K::Digit8 => 9, K::Digit9 => 10, K::Digit0 => 11,
        K::Minus => 12, K::Equal => 13, K::Backspace => 14, K::Tab => 15, K::BracketLeft => 26, K::BracketRight => 27,
        K::Enter => 28, K::ControlLeft => 29, K::Semicolon => 39, K::Quote => 40, K::Backquote => 41, K::ShiftLeft => 42,
        K::Backslash => 43, K::Comma => 51, K::Period => 52, K::Slash => 53, K::ShiftRight => 54, K::NumpadMultiply => 55,
        K::AltLeft => 56, K::Space => 57, K::CapsLock => 58,
        K::F1 => 59, K::F2 => 60, K::F3 => 61, K::F4 => 62, K::F5 => 63, K::F6 => 64, K::F7 => 65, K::F8 => 66,
        K::F9 => 67, K::F10 => 68, K::F11 => 87, K::F12 => 88,
        K::Numpad7 => 71, K::Numpad8 => 72, K::Numpad9 => 73, K::NumpadSubtract => 74, K::Numpad4 => 75, K::Numpad5 => 76,
        K::Numpad6 => 77, K::NumpadAdd => 78, K::Numpad1 => 79, K::Numpad2 => 80, K::Numpad3 => 81, K::Numpad0 => 82,
        K::NumpadDecimal => 83, K::NumpadEnter => 156, K::ControlRight => 157, K::NumpadDivide => 181, K::AltRight => 184,
        K::Home => 199, K::ArrowUp => 200, K::PageUp => 201, K::ArrowLeft => 203, K::ArrowRight => 205, K::End => 207,
        K::ArrowDown => 208, K::PageDown => 209, K::Insert => 210, K::Delete => 211,
        _ => return None,
    })
}

// ---- The mods' dimensions (LOTR's Middle-earth): their chunks are the runtime's. ----

use horizon_world::worldgen::mod_generators::{ChunkAccess, ModChunkGenerator};

/// The levels the mods register: Horizon's level id and the runtime's dimension id (empty until
/// their content was made or read back).
pub(in crate::game) fn dimensions() -> Vec<(String, i32)> {
    // The levels are registered before the content root is made: make the content (once) for them.
    let _ = content(Path::new(""));
    let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
    mapping
        .as_ref()
        .map(|m| {
            m.dimensions
                .iter()
                .map(|(id, name)| (format!("{LEVEL_NAMESPACE}:{}", content1710::clean(LEVEL_NAMESPACE, name)), *id))
                .collect()
        })
        .unwrap_or_default()
}

/// The namespace of the levels the 1.7.10 mods' dimensions become.
pub(in crate::game) const LEVEL_NAMESPACE: &str = "forge1710";

/// The chunk generators of those levels, by level id, for the engine's table.
pub(in crate::game) fn chunk_generators() -> Vec<(String, std::sync::Arc<dyn ModChunkGenerator>)> {
    dimensions()
        .into_iter()
        .map(|(level, dimension)| (level, std::sync::Arc::new(Dimension1710 { dimension }) as std::sync::Arc<dyn ModChunkGenerator>))
        .collect()
}

/// A dimension of the runtime, as terrain: the chunk its provider generates.
struct Dimension1710 {
    dimension: i32,
}

/// The Horizon mob that stands in for a runtime mob: by what it is called, else by its size (a person is a
/// villager, a big beast a cow, a small one a chicken).
/// Horizon's own mob for a vanilla creature of 1.7.10's entity list (its names have no dot; the mods' do).
fn native_mob(name: &str) -> Option<&'static str> {
    Some(match name {
        "Pig" => "minecraft:pig",
        "Sheep" => "minecraft:sheep",
        "Cow" => "minecraft:cow",
        "Chicken" => "minecraft:chicken",
        "MushroomCow" => "minecraft:mooshroom",
        "Wolf" => "minecraft:wolf",
        "Ozelot" => "minecraft:ocelot",
        "EntityHorse" => "minecraft:horse",
        "EntityHorse.Donkey" => "minecraft:donkey",
        "EntityHorse.Mule" => "minecraft:mule",
        "EntityHorse.Zombie" => "minecraft:zombie_horse",
        "EntityHorse.Skeleton" => "minecraft:skeleton_horse",
        "Villager" => "minecraft:villager",
        "Bat" => "minecraft:bat",
        "Squid" => "minecraft:squid",
        "Zombie" => "minecraft:zombie",
        "Skeleton" => "minecraft:skeleton",
        "Creeper" => "minecraft:creeper",
        "Spider" => "minecraft:spider",
        "CaveSpider" => "minecraft:cave_spider",
        "Enderman" => "minecraft:enderman",
        "Witch" => "minecraft:witch",
        "Slime" => "minecraft:slime",
        "Silverfish" => "minecraft:silverfish",
        "PigZombie" => "minecraft:zombified_piglin",
        "Ghast" => "minecraft:ghast",
        "Blaze" => "minecraft:blaze",
        "LavaSlime" => "minecraft:magma_cube",
        "SnowMan" => "minecraft:snow_golem",
        "VillagerGolem" => "minecraft:iron_golem",
        "WitherBoss" => "minecraft:wither",
        "Giant" => "minecraft:giant",
        _ => return None,
    })
}

fn stand_in(name: &str, width: f64, height: f64) -> &'static str {
    let n = name.to_lowercase();
    let has = |words: &[&str]| words.iter().any(|w| n.contains(w));
    if has(&["warg", "wolf", "hound"]) {
        "minecraft:wolf"
    } else if has(&["horse", "pony", "mearas", "rohirric"]) {
        "minecraft:horse"
    } else if has(&["spider", "mirkwood"]) {
        "minecraft:spider"
    } else if has(&["bear"]) {
        "minecraft:polar_bear"
    } else if has(&["camel"]) {
        "minecraft:camel"
    } else if has(&["bird", "crebain", "swan", "seagull", "duck"]) {
        "minecraft:chicken"
    } else if has(&["rabbit", "hare"]) {
        "minecraft:rabbit"
    } else if has(&["deer", "elk", "gemsbok"]) {
        "minecraft:sheep"
    } else if has(&["orc", "uruk", "goblin", "troll", "morgul", "wight", "barrow", "ghost"]) {
        "minecraft:zombie"
    } else if has(&["skeleton"]) {
        "minecraft:skeleton"
    } else if height >= 1.0 && width < 0.8 {
        // Not a villager: its hurt makes the angry-villager particles.
        "minecraft:wandering_trader"
    } else if width >= 1.2 {
        "minecraft:cow"
    } else if height < 0.7 {
        "minecraft:chicken"
    } else {
        "minecraft:pig"
    }
}

/// A vanilla block as 1.7.10 lays it (`block` is the name this game has it by): the way it faces, its half, its axis, by the metadata.
fn vanilla_oriented(chunk: &mut dyn ChunkAccess, block: &str, plain: &str, meta: i64) -> Option<BlockStateId> {
    let (name, props) = vanilla_props(block, plain, meta)?;
    let props: Vec<(&str, &str)> = props.iter().map(|(k, v)| (*k, v.as_str())).collect();
    Some(chunk.state_with(&name, &props))
}

/// The same as a state's text (`minecraft:wall_torch[facing=east]`), for a block set in a level.
fn vanilla_state_text(block: &str, plain: &str, meta: i64) -> Option<String> {
    let (name, props) = vanilla_props(block, plain, meta)?;
    let inner: Vec<String> = props.iter().map(|(k, v)| format!("{k}={v}")).collect();
    Some(if inner.is_empty() { name } else { format!("{name}[{}]", inner.join(",")) })
}

/// A vanilla block's state as 1.7.10 lays it by its metadata: the way it faces, its half, its axis, where it hangs.
/// `block` is this game's name of it, `plain` 1.7.10's (without `minecraft:`).
fn vanilla_props(block: &str, plain: &str, meta: i64) -> Option<(String, Vec<(&'static str, String)>)> {
    let block = block.strip_prefix("minecraft:").unwrap_or(block);
    let side = |names: [&'static str; 4], at: i64| -> &'static str { names[(at & 3) as usize] };
    let by_five = |m: i64| -> Option<&'static str> { [None, None, Some("north"), Some("south"), Some("west"), Some("east")].get((m & 7) as usize).copied().flatten() };
    let name = format!("minecraft:{block}");
    let b = |v: bool| if v { "true".to_string() } else { "false".to_string() };
    let one = |n: String, k: &'static str, v: &str| Some((n, vec![(k, v.to_string())]));
    if block.ends_with("_stairs") {
        let facing = side(["east", "west", "south", "north"], meta);
        return Some((name, vec![("facing", facing.into()), ("half", if meta & 4 != 0 { "top" } else { "bottom" }.into())]));
    }
    if block.ends_with("_log") || block.ends_with("_wood") || block == "hay_block" {
        let axis = match meta & 12 {
            4 => "x",
            8 => "z",
            _ => "y",
        };
        return one(name, "axis", axis);
    }
    if block.ends_with("_slab") && plain != "double_stone_slab" && plain != "double_wooden_slab" {
        return one(name, "type", if meta & 8 != 0 { "top" } else { "bottom" });
    }
    if block.ends_with("_trapdoor") {
        let facing = side(["north", "south", "west", "east"], meta);
        return Some((name, vec![("facing", facing.into()), ("open", b(meta & 4 != 0)), ("half", if meta & 8 != 0 { "top" } else { "bottom" }.into())]));
    }
    if block.ends_with("_fence_gate") {
        let facing = side(["south", "west", "north", "east"], meta);
        return Some((name, vec![("facing", facing.into()), ("open", b(meta & 4 != 0))]));
    }
    if matches!(block, "ladder" | "furnace" | "chest" | "trapped_chest" | "ender_chest" | "dispenser" | "dropper") {
        return one(name, "facing", by_five(meta)?);
    }
    if block == "carved_pumpkin" || block == "jack_o_lantern" {
        return one(name, "facing", side(["south", "west", "north", "east"], meta));
    }
    match plain {
        // A torch on a wall: 1 to 4 lean east, west, south, north (away from the wall); 5 stands.
        "torch" | "redstone_torch" | "unlit_redstone_torch" => {
            let lit = plain != "unlit_redstone_torch";
            let (standing, wall) = if plain == "torch" { ("minecraft:torch", "minecraft:wall_torch") } else { ("minecraft:redstone_torch", "minecraft:redstone_wall_torch") };
            let mut props: Vec<(&'static str, String)> = Vec::new();
            if plain != "torch" {
                props.push(("lit", b(lit)));
            }
            if (1..=4).contains(&meta) {
                props.push(("facing", ["east", "west", "south", "north"][(meta - 1) as usize].into()));
                return Some((wall.into(), props));
            }
            return Some((standing.into(), props));
        }
        "wall_sign" => return one("minecraft:oak_wall_sign".into(), "facing", by_five(meta)?),
        "standing_sign" => return one("minecraft:oak_sign".into(), "rotation", &(meta & 15).to_string()),
        "stone_button" | "wooden_button" => {
            let n = if plain == "stone_button" { "minecraft:stone_button" } else { "minecraft:oak_button" };
            let (face, facing) = match meta & 7 {
                1 => ("wall", "east"),
                2 => ("wall", "west"),
                3 => ("wall", "south"),
                4 => ("wall", "north"),
                5 => ("floor", "north"),
                _ => ("ceiling", "north"),
            };
            return Some((n.into(), vec![("face", face.into()), ("facing", facing.into()), ("powered", b(meta & 8 != 0))]));
        }
        "lever" => {
            let (face, facing) = match meta & 7 {
                1 => ("wall", "east"),
                2 => ("wall", "west"),
                3 => ("wall", "south"),
                4 => ("wall", "north"),
                5 => ("floor", "north"),
                6 => ("floor", "east"),
                7 => ("ceiling", "north"),
                _ => ("ceiling", "east"),
            };
            return Some(("minecraft:lever".into(), vec![("face", face.into()), ("facing", facing.into()), ("powered", b(meta & 8 != 0))]));
        }
        "vine" => {
            return Some((
                "minecraft:vine".into(),
                vec![("south", b(meta & 1 != 0)), ("west", b(meta & 2 != 0)), ("north", b(meta & 4 != 0)), ("east", b(meta & 8 != 0)), ("up", b(meta == 0))],
            ));
        }
        "rail" => {
            let shape = ["north_south", "east_west", "ascending_east", "ascending_west", "ascending_north", "ascending_south", "south_east", "south_west", "north_west", "north_east"]
                .get(meta as usize)
                .copied()
                .unwrap_or("north_south");
            return one("minecraft:rail".into(), "shape", shape);
        }
        "golden_rail" | "detector_rail" | "activator_rail" => {
            let n = if plain == "golden_rail" { "minecraft:powered_rail".to_string() } else { format!("minecraft:{plain}") };
            let shape = ["north_south", "east_west", "ascending_east", "ascending_west", "ascending_north", "ascending_south"].get((meta & 7) as usize).copied().unwrap_or("north_south");
            return Some((n, vec![("shape", shape.into()), ("powered", b(meta & 8 != 0))]));
        }
        "bed" => {
            let facing = ["south", "west", "north", "east"][(meta & 3) as usize];
            return Some(("minecraft:red_bed".into(), vec![("facing", facing.into()), ("part", if meta & 8 != 0 { "head" } else { "foot" }.into())]));
        }
        "hopper" => {
            let facing = if meta & 7 == 0 { "down" } else { by_five(meta)? };
            return one("minecraft:hopper".into(), "facing", facing);
        }
        "pumpkin" | "lit_pumpkin" => {
            let n = if plain == "pumpkin" { "minecraft:carved_pumpkin" } else { "minecraft:jack_o_lantern" };
            return one(n.into(), "facing", side(["south", "west", "north", "east"], meta));
        }
        "anvil" => return one("minecraft:anvil".into(), "facing", side(["east", "south", "west", "north"], meta)),
        // A tripwire hook: the way it faces (away from its wall), whether a wire is attached and pulled.
        "tripwire_hook" => {
            return Some((
                "minecraft:tripwire_hook".into(),
                vec![("facing", side(["south", "west", "north", "east"], meta).into()), ("attached", b(meta & 4 != 0)), ("powered", b(meta & 8 != 0))],
            ));
        }
        "quartz_block" if (3..=4).contains(&meta) => return one("minecraft:quartz_pillar".into(), "axis", if meta == 3 { "x" } else { "z" }),
        _ => {}
    }
    None
}

/// A bed of a mod's (`name|meta`) as the state of its native bed in this game's registry.
fn native_bed(registry: &'static horizon_world::registry::BlockRegistry, key: &str) -> Option<BlockStateId> {
    let (native, facing, part) = bed_of(key)?;
    super::render_control::parse_state(registry, &format!("{native}[facing={facing},part={part}]")).ok()
}

/// What a block joins as (`fence`, `wall`, `pane`, `cable`): a mod's connecting block by the mapping, a vanilla one by its
/// name (true: vanilla's, whose sides are its own properties).
fn join_kind(name: &str, joins: &std::collections::BTreeMap<String, String>) -> Option<(String, bool)> {
    if let Some(kind) = joins.get(name) {
        return Some((kind.clone(), false));
    }
    let plain = name.strip_prefix("minecraft:").unwrap_or(name);
    if name.contains(':') && !name.starts_with("minecraft:") {
        return None;
    }
    let kind = if plain.ends_with("_fence") {
        "fence"
    } else if plain.ends_with("_wall") && !plain.ends_with("_sign") {
        "wall"
    } else if plain.ends_with("_pane") || plain == "iron_bars" {
        "pane"
    } else {
        return None;
    };
    Some((kind.to_string(), true))
}

/// A bed of a mod's (`name|meta`) as its native bed: the block and its state's properties.
fn bed_of(key: &str) -> Option<(String, &'static str, &'static str)> {
    let (name, meta) = key.rsplit_once('|')?;
    let meta: i64 = meta.parse().ok()?;
    let native = MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref()?.beds.get(name)?.clone();
    Some((native, ["south", "west", "north", "east"][(meta & 3) as usize], if meta & 8 != 0 { "head" } else { "foot" }))
}

/// LOTR's copies of the vanilla doors (its structures use them): the wood and the metadata of one.
fn door_of(key: &str) -> Option<(String, i64)> {
    let (name, meta) = key.rsplit_once('|')?;
    let wood = match name {
        "lotr:tile.doorSpruce" => "minecraft:spruce_door".to_string(),
        "lotr:tile.doorBirch" => "minecraft:birch_door".to_string(),
        "lotr:tile.doorJungle" => "minecraft:jungle_door".to_string(),
        "lotr:tile.doorAcacia" => "minecraft:acacia_door".to_string(),
        "lotr:tile.doorDarkOak" => "minecraft:dark_oak_door".to_string(),
        "minecraft:wooden_door" => "minecraft:oak_door".to_string(),
        "minecraft:iron_door" => "minecraft:iron_door".to_string(),
        // A mod's own door: the native-style block the exporter made for it.
        _ => MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref()?.doors.get(name)?.clone(),
    };
    Some((wood, meta.parse().ok()?))
}

/// A door's block in this game, by its 1.7.10 metadata: the lower half has the way it faces and whether it is open, the
/// upper the hinge (`lower` is the lower half's metadata, for the upper).
fn door_block(chunk: &mut dyn ChunkAccess, wood: &str, meta: i64, lower: i64, hinge_right: bool) -> BlockStateId {
    let facing = ["east", "south", "west", "north"][(lower & 3) as usize];
    let open = if lower & 4 != 0 { "true" } else { "false" };
    let half = if meta & 8 != 0 { "upper" } else { "lower" };
    let hinge = if hinge_right { "right" } else { "left" };
    chunk.state_with(wood, &[("facing", facing), ("half", half), ("open", open), ("hinge", hinge)])
}

/// 1.7.10's vanilla blocks under the names the game has them by (what the terrain is made of).
fn vanilla_known(name: &str, meta: i64) -> &'static str {
    match (name, meta) {
        ("minecraft:grass", _) => "grass_block",
        ("minecraft:dirt", 1) => "coarse_dirt",
        ("minecraft:dirt", 2) => "podzol",
        ("minecraft:flowing_water", _) | ("minecraft:water", _) => "water",
        ("minecraft:flowing_lava", _) | ("minecraft:lava", _) => "lava",
        ("minecraft:sand", 1) => "red_sand",
        ("minecraft:stone", 1) | ("minecraft:stone", 2) => "granite",
        ("minecraft:stone", 3) | ("minecraft:stone", 4) => "diorite",
        ("minecraft:stone", 5) | ("minecraft:stone", 6) => "andesite",
        ("minecraft:snow", _) => "snow_block",
        ("minecraft:snow_layer", _) => "snow",
        ("minecraft:log", m) | ("minecraft:log2", m) => match (name, m & 3) {
            ("minecraft:log", 0) => "oak_log",
            ("minecraft:log", 1) => "spruce_log",
            ("minecraft:log", 2) => "birch_log",
            ("minecraft:log", _) => "jungle_log",
            (_, 0) => "acacia_log",
            _ => "dark_oak_log",
        },
        ("minecraft:leaves", m) | ("minecraft:leaves2", m) => match (name, m & 3) {
            ("minecraft:leaves", 0) => "oak_leaves",
            ("minecraft:leaves", 1) => "spruce_leaves",
            ("minecraft:leaves", 2) => "birch_leaves",
            ("minecraft:leaves", _) => "jungle_leaves",
            (_, 0) => "acacia_leaves",
            _ => "dark_oak_leaves",
        },
        ("minecraft:tallgrass", 2) => "fern",
        ("minecraft:tallgrass", _) => "short_grass",
        ("minecraft:planks", 1) => "spruce_planks",
        ("minecraft:planks", 2) => "birch_planks",
        ("minecraft:planks", 3) => "jungle_planks",
        ("minecraft:planks", _) => "oak_planks",
        ("minecraft:stonebrick", _) => "stone_bricks",
        ("minecraft:mossy_cobblestone", _) => "mossy_cobblestone",
        ("minecraft:red_flower", m) => {
            ["poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy"][(m & 15).min(8) as usize]
        }
        ("minecraft:yellow_flower", _) => "dandelion",
        ("minecraft:deadbush", _) => "dead_bush",
        ("minecraft:reeds", _) => "sugar_cane",
        ("minecraft:clay", _) => "clay",
        ("minecraft:ice", _) => "ice",
        _ => match name.strip_prefix("minecraft:") {
            // Same name in both: stone, bedrock, gravel, sandstone, cobblestone, air, ores...
            Some("air") => "air",
            Some("stone") => "stone",
            Some("bedrock") => "bedrock",
            Some("sand") => "sand",
            Some("gravel") => "gravel",
            Some("sandstone") => "sandstone",
            Some("cobblestone") => "cobblestone",
            Some("coal_ore") => "coal_ore",
            Some("iron_ore") => "iron_ore",
            Some("gold_ore") => "gold_ore",
            Some("diamond_ore") => "diamond_ore",
            Some("lapis_ore") => "lapis_ore",
            Some("redstone_ore") => "redstone_ore",
            Some("obsidian") => "obsidian",
            Some("packed_ice") => "packed_ice",
            Some("mycelium") => "mycelium",
            Some("netherrack") => "netherrack",
            _ => "",
        },
    }
}

/// Two chests side by side (`along_x`: the second is east of the first, else south of it) with their 1.7.10 metadata: the way
/// the double chest faces, and which half each is (a left half has the other clockwise of its front).
fn chest_pair(along_x: bool, first: i64, second: i64) -> (&'static str, &'static str, &'static str) {
    let ways: [(i64, &str, bool); 2] = if along_x { [(2, "north", true), (3, "south", false)] } else { [(4, "west", false), (5, "east", true)] };
    let (_, facing, first_left) = ways.into_iter().find(|w| w.0 == first).or_else(|| ways.into_iter().find(|w| w.0 == second)).unwrap_or(ways[1]);
    if first_left { (facing, "left", "right") } else { (facing, "right", "left") }
}

/// 1.7.10's vanilla block under the name Horizon has it by: the renamed ones by their metadata, the rest by the same name
/// (a block neither has, or one without a state, is air).
fn vanilla_block(name: &str, meta: i64) -> String {
    // A flower pot with a plant of the game's in it (`World1710.potted`; the mods' own are the mapping's).
    if let Some(plant) = name.strip_prefix("horizon.potted/") {
        let plant = vanilla_block(plant, meta);
        const POTTED: [&str; 24] = [
            "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy", "dandelion",
            "oak_sapling", "spruce_sapling", "birch_sapling", "jungle_sapling", "acacia_sapling", "dark_oak_sapling", "red_mushroom", "brown_mushroom",
            "dead_bush", "fern", "cactus", "cornflower", "lily_of_the_valley", "bamboo",
        ];
        return if POTTED.contains(&plant.as_str()) { format!("potted_{plant}") } else { "flower_pot".into() };
    }
    let known = vanilla_known(name, meta);
    if !known.is_empty() {
        return known.to_string();
    }
    const COLOURS: [&str; 16] = [
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
    ];
    const WOODS: [&str; 6] = ["oak", "spruce", "birch", "jungle", "acacia", "dark_oak"];
    let plain = name.strip_prefix("minecraft:").unwrap_or(name);
    let colour = COLOURS[(meta & 15) as usize];
    let wood = WOODS[(meta & 7).min(5) as usize];
    match plain {
        "wool" | "carpet" | "stained_glass" | "stained_glass_pane" => format!("{colour}_{}", if plain == "wool" { "wool" } else { plain }),
        "stained_hardened_clay" => format!("{colour}_terracotta"),
        "hardened_clay" => "terracotta".into(),
        "fence" => "oak_fence".into(),
        "fence_gate" => "oak_fence_gate".into(),
        "web" => "cobweb".into(),
        "waterlily" => "lily_pad".into(),
        "brick_block" => "bricks".into(),
        "stone_stairs" => "cobblestone_stairs".into(),
        "melon_block" => "melon".into(),
        "mob_spawner" => "spawner".into(),
        "noteblock" => "note_block".into(),
        "wooden_door" => "oak_door".into(),
        "trapdoor" => "oak_trapdoor".into(),
        "wooden_pressure_plate" => "oak_pressure_plate".into(),
        "monster_egg" => "stone".into(),
        "lit_pumpkin" => "jack_o_lantern".into(),
        "lit_furnace" => "furnace".into(),
        "sapling" => format!("{wood}_sapling"),
        "double_wooden_slab" => format!("{wood}_planks"),
        "wooden_slab" => format!("{wood}_slab"),
        "double_stone_slab" => "stone".into(),
        "stone_slab" => match meta & 7 {
            1 => "sandstone_slab",
            3 => "cobblestone_slab",
            4 => "brick_slab",
            5 => "stone_brick_slab",
            6 => "nether_brick_slab",
            7 => "quartz_slab",
            _ => "smooth_stone_slab",
        }
        .into(),
        // The upper half of a tall plant is the lower one's other half: left to it.
        "double_plant" if meta & 8 != 0 => "air".into(),
        "double_plant" => match meta & 7 {
            0 => "sunflower",
            1 => "lilac",
            2 => "tall_grass",
            3 => "large_fern",
            4 => "rose_bush",
            _ => "peony",
        }
        .into(),
        other => other.into(),
    }
}

impl ModChunkGenerator for Dimension1710 {
    fn waits_outside(&self) -> bool {
        true
    }
    fn build_terrain(&self, chunk: &mut dyn ChunkAccess) {
        use horizon_jvm_remote::wire::Value::I32;
        let pos = chunk.pos();
        let min_y = chunk.min_y();
        // Their code may still be starting beside the game's: this chunk waits for it.
        // Asked for, and asked again until made: the runtime's connection is held for each short ask only, never while
        // their server makes the chunk (the game's turn and the other chunks' asks go on meanwhile).
        let data = {
            let mut waited = 0;
            let started = std::time::Instant::now();
            loop {
                let answer = {
                    let mut guard = lock_for_terrain();
                    guard.as_mut().map(|runtime| runtime.call_with("chunkAsk", &[I32(self.dimension), I32(pos.x), I32(pos.z)]))
                };
                match answer {
                    Some(Ok(text)) if text == "?" => {
                        if started.elapsed() > Duration::from_secs(60) {
                            log::warn!("1.7.10 mods: chunk {} {} of dimension {} was not made in a minute", pos.x, pos.z, self.dimension);
                            return;
                        }
                        // (Not sooner: several workers ask, and each ask takes the connection from the game's turn.)
                        std::thread::sleep(Duration::from_millis(10));
                    }
                    Some(other) => break other,
                    None => {
                        waited += 1;
                        if waited > 600 {
                            log::warn!("1.7.10 mods: their runtime is not up; a chunk of dimension {} stays empty", self.dimension);
                            return;
                        }
                        std::thread::sleep(Duration::from_millis(200));
                    }
                }
            }
        };
        let data = match data {
            Ok(d) => d,
            Err(e) => {
                log::warn!("1.7.10 mods: chunk {} {} of dimension {}: {e}", pos.x, pos.z, self.dimension);
                return;
            }
        };
        let Some((palette, columns)) = data.split_once('#') else {
            return;
        };
        // The mapping's reverse names and door tops, made once for every chunk (copied out of the mapping for each chunk
        // before: thousands of names a chunk), again only when the mapping is another.
        struct TerrainMaps {
            reverse: std::collections::BTreeMap<String, String>,
            ups: std::collections::HashSet<String>,
            mapping: content1710::Mapping,
        }
        static TERRAIN_MAPS: Mutex<Option<(usize, Arc<TerrainMaps>)>> = Mutex::new(None);
        let maps: Arc<TerrainMaps> = {
            let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
            let size = mapping.as_ref().map_or(0, |m| m.reverse.len() + m.forward.len());
            let mut cached = TERRAIN_MAPS.lock().unwrap_or_else(|e| e.into_inner());
            match cached.as_ref() {
                Some((n, maps)) if *n == size => maps.clone(),
                _ => {
                    let made = Arc::new(TerrainMaps {
                        reverse: mapping.as_ref().map(|m| m.reverse.clone()).unwrap_or_default(),
                        ups: mapping.as_ref().map(|m| m.forward.keys().filter(|n| n.ends_with("_up")).cloned().collect()).unwrap_or_default(),
                        mapping: mapping.as_ref().cloned().unwrap_or_default(),
                    });
                    *cached = Some((size, made.clone()));
                    made
                }
            }
        };
        let (reverse, ups) = (&maps.reverse, &maps.ups);
        // The palette's blocks by name, for a door's upper half to be put on its lower one.
        let names: Vec<String> = palette
            .split(';')
            .map(|key| reverse.get(key).cloned().unwrap_or_default())
            .collect();
        let mut blocks: Vec<String> = Vec::new();
        let keys: Vec<&str> = palette.split(';').collect();
        let states: Vec<Option<BlockStateId>> = palette
            .split(';')
            .map(|key| {
                // A mod's bed: its native bed (slept in, broken as one).
                if let Some((native, facing, part)) = bed_of(key) {
                    blocks.push(native.clone());
                    return Some(chunk.state_with(&native, &[("facing", facing), ("part", part)]));
                }
                // LOTR's copy of a vanilla door: the door of this game.
                if let Some((wood, meta)) = door_of(key) {
                    blocks.push(wood.clone());
                    return Some(door_block(chunk, &wood, meta, meta, false));
                }
                let (name, meta) = key.rsplit_once('|').unwrap_or((key, "0"));
                let meta: i64 = meta.parse().unwrap_or(0);
                let block = match reverse.get(key) {
                    Some(modded) => modded.clone(),
                    None if name.starts_with("minecraft:") || name.starts_with("horizon.potted/") => vanilla_block(name, meta),
                    None => {
                        blocks.push(String::new());
                        return None;
                    }
                };
                blocks.push(block.clone());
                if block != "air"
                    && name.starts_with("minecraft:")
                    && let Some(state) = vanilla_oriented(chunk, &block, name.strip_prefix("minecraft:").unwrap_or(name), meta)
                {
                    return Some(state);
                }
                (block != "air").then(|| chunk.state(&block))
            })
            .collect();
        // What the connecting blocks join: their own kind and solid blocks (as their tag says).

        let content1710::Mapping { joins, solids, waters, tops, .. } = &maps.mapping;
        let any_joins = blocks.iter().any(|b| join_kind(b, &joins).is_some());
        let height = chunk.height().max(0) as usize;
        let mut grid: Vec<u16> = if any_joins { vec![0; 16 * 16 * height] } else { Vec::new() };
        let cell = |x: i32, y: i32, z: i32| (y as usize * 16 + z as usize) * 16 + x as usize;
        let mut chests: Vec<([i32; 3], u16)> = Vec::new();
        for (column, runs) in columns.split('|').enumerate() {
            let (x, z) = ((column / 16) as i32, (column % 16) as i32);
            let mut y = 0;
            let mut below: Option<usize> = None;
            let run_list: Vec<&str> = runs.split(',').collect();
            for (run_at, run) in run_list.iter().copied().enumerate() {
                let Some((index, count)) = run.split_once(':') else {
                    continue;
                };
                let (Ok(index), Ok(count)) = (index.parse::<usize>(), count.parse::<i32>()) else {
                    continue;
                };
                let mut state = states.get(index).copied().flatten();
                // A door's upper half over its lower one: the upper block of that shape.
                if let (Some(low), Some(up)) = (below, names.get(index))
                    && up.ends_with("_up")
                    && let Some(lower) = names.get(low)
                    && !lower.ends_with("_up")
                    && ups.contains(&format!("{lower}_up"))
                {
                    state = Some(chunk.state(&format!("{lower}_up")));
                }
                // A vanilla tall plant's upper half: the lower half's plant, as its upper half (1.7.10 keeps the kind below).
                if keys.get(index).is_some_and(|k| k.starts_with("minecraft:double_plant|"))
                    && let Some(lower) = below.and_then(|b| blocks.get(b))
                    && ["sunflower", "lilac", "tall_grass", "large_fern", "rose_bush", "peony"].contains(&lower.trim_start_matches("minecraft:"))
                {
                    state = Some(chunk.state_with(lower, &[("half", "upper")]));
                }
                // A vanilla door's upper half: its hinge, and the lower half's, from the upper's metadata.
                if let (Some((wood, meta)), Some(low)) = (keys.get(index).and_then(|k| door_of(k)), below)
                    && meta & 8 != 0
                    && let Some((lwood, lmeta)) = keys.get(low).and_then(|k| door_of(k))
                    && lwood == wood
                    && lmeta & 8 == 0
                {
                    let right = meta & 1 != 0;
                    let lower = door_block(chunk, &wood, lmeta, lmeta, right);
                    chunk.set_block([pos.x * 16 + x, min_y + y - 1, pos.z * 16 + z], lower);
                    state = Some(door_block(chunk, &wood, meta, lmeta, right));
                }
                // A reed over water: its block that draws the stalk on down into the water.
                let over_water = below.and_then(|b| blocks.get(b)).is_some_and(|b| b == "water" || b == "minecraft:water")
                    && blocks.get(index).and_then(|n| waters.get(n)).is_some();
                if keys.get(index).is_some_and(|k| k.starts_with("minecraft:chest|") || k.starts_with("minecraft:trapped_chest|")) {
                    chests.extend((0..count).map(|dy| ([x, y + dy, z], index as u16)));
                }
                if let Some(state) = state {
                    for dy in 0..count {
                        let state = if dy == 0 && over_water {
                            blocks.get(index).and_then(|n| waters.get(n)).map(|w| chunk.state(w)).unwrap_or(state)
                        } else if dy == count - 1
                            && let Some(top) = blocks.get(index).and_then(|n| tops.get(n))
                            && run_list
                                .get(run_at + 1)
                                .and_then(|r| r.split_once(':'))
                                .and_then(|(i, _)| i.parse::<usize>().ok())
                                .and_then(|i| blocks.get(i))
                                != blocks.get(index)
                        {
                            // The top of a stack of reeds: the heads.
                            chunk.state(top)
                        } else {
                            state
                        };
                        chunk.set_block([pos.x * 16 + x, min_y + y + dy, pos.z * 16 + z], state);
                        if any_joins && ((y + dy) as usize) < height {
                            grid[cell(x, y + dy, z)] = index as u16 + 1;
                        }
                    }
                }
                below = Some(index);
                y += count;
            }
        }
        // Two chests side by side are one double chest in 1.7.10, by being beside each other; here each half says so.
        for kind in ["chest", "trapped_chest"] {
            let of = |index: u16| keys.get(index as usize).and_then(|k| k.strip_prefix("minecraft:")?.strip_prefix(kind)?.strip_prefix('|')?.parse::<i64>().ok());
            let at: HashMap<[i32; 3], i64> = chests.iter().filter_map(|(at, index)| Some((*at, of(*index)?))).collect();
            for (&[x, y, z], &meta) in &at {
                for [dx, dz] in [[1, 0], [0, 1]] {
                    if let Some(other) = at.get(&[x + dx, y, z + dz]) {
                        let (facing, first, second) = chest_pair(dx == 1, meta, *other);
                        for (at, half) in [([x, y, z], first), ([x + dx, y, z + dz], second)] {
                            let state = chunk.state_with(kind, &[("facing", facing), ("type", half)]);
                            chunk.set_block([pos.x * 16 + at[0], min_y + at[1], pos.z * 16 + at[2]], state);
                        }
                    }
                }
            }
        }
        // Connecting blocks (fences, walls, panes) join their neighbours in this chunk: generated terrain gets no
        // neighbour updates, so they are told here. (The chunk's edge waits for a neighbour's update.)
        // The edge: what is across it is the runtime's (its chunk is loaded, as this one's ring was).
        let mut across: HashMap<(i32, i32, i32), String> = HashMap::new();
        if any_joins {
            let mut asked: Vec<(i32, i32, i32)> = Vec::new();
            for y in 0..height as i32 {
                for z in 0..16 {
                    for x in 0..16 {
                        if (x != 0 && x != 15 && z != 0 && z != 15) || grid[cell(x, y, z)] == 0 {
                            continue;
                        }
                        let Some(kind) = join_kind(&blocks[grid[cell(x, y, z)] as usize - 1], &joins) else { continue };
                        let _ = kind;
                        for (dx, dz) in [(-1, 0), (1, 0), (0, -1), (0, 1)] {
                            let (nx, nz) = (x + dx, z + dz);
                            if !(0..16).contains(&nx) || !(0..16).contains(&nz) {
                                asked.push((pos.x * 16 + nx, min_y + y, pos.z * 16 + nz));
                            }
                        }
                    }
                }
            }
            asked.sort_unstable();
            asked.dedup();
            if !asked.is_empty() {
                let list = asked.iter().map(|(x, y, z)| format!("{x},{y},{z}")).collect::<Vec<_>>().join(";");
                let said = {
                    let mut guard = lock_for_terrain();
                    guard.as_mut().and_then(|r| r.call_with("blocksAt", &[I32(self.dimension), horizon_jvm_remote::wire::Value::Str(list)]).ok())
                };
                if let Some(said) = said {
                    for (at, key) in asked.iter().zip(said.split(';')) {
                        if key.is_empty() {
                            continue;
                        }
                        let name = match reverse.get(key) {
                            Some(modded) => modded.clone(),
                            None => match key.rsplit_once('|') {
                                Some((n, m)) if n.starts_with("minecraft:") => vanilla_block(n, m.parse().unwrap_or(0)),
                                _ => continue,
                            },
                        };
                        across.insert(*at, name);
                    }
                }
            }
        }
        if any_joins {
            const SIDES: [(&str, i32, i32, i32); 6] =
                [("north", 0, 0, -1), ("east", 1, 0, 0), ("south", 0, 0, 1), ("west", -1, 0, 0), ("up", 0, 1, 0), ("down", 0, -1, 0)];
            for y in 0..height as i32 {
                for z in 0..16 {
                    for x in 0..16 {
                        let here = grid[cell(x, y, z)] as usize;
                        if here == 0 {
                            continue;
                        }
                        let name = &blocks[here - 1];
                        let Some((kind, vanilla)) = join_kind(name, &joins) else { continue };
                        let mut props: Vec<(&str, &str)> = Vec::new();
                        // A vanilla fence, wall or pane joins sideways only; a wall's side is low.
                        let joined = if vanilla && kind == "wall" { "low" } else { "true" };
                        for (side, dx, dy, dz) in SIDES {
                            if vanilla && dy != 0 {
                                continue;
                            }
                            let (nx, ny, nz) = (x + dx, y + dy, z + dz);
                            if !(0..height as i32).contains(&ny) {
                                continue;
                            }
                            let n = if (0..16).contains(&nx) && (0..16).contains(&nz) {
                                let other = grid[cell(nx, ny, nz)] as usize;
                                if other == 0 {
                                    continue;
                                }
                                &blocks[other - 1]
                            } else if let Some(n) = across.get(&(pos.x * 16 + nx, min_y + ny, pos.z * 16 + nz)) {
                                n
                            } else {
                                continue;
                            };
                            let solid = solids.contains(n)
                                || ((n.starts_with("minecraft:") || !n.contains(':')) && ["planks", "log", "stone", "dirt", "sand", "grass_block", "cobble", "brick"].iter().any(|w| n.contains(w)));
                            let gate = (kind == "fence" || kind == "wall") && n.contains("fence_gate");
                            if n == name || gate || join_kind(n, &joins).is_some_and(|(k, _)| k == kind) || (kind != "cable" && solid) {
                                props.push((side, joined));
                            }
                        }
                        // A vanilla wall has its post where it does not run straight through (two opposite sides only).
                        if vanilla && kind == "wall" {
                            let has = |side: &str| props.iter().any(|(s, _)| *s == side);
                            let straight = props.len() == 2 && ((has("north") && has("south")) || (has("east") && has("west")));
                            props.push(("up", if straight { "false" } else { "true" }));
                        }
                        if !props.is_empty() {
                            let state = chunk.state_with(name, &props);
                            chunk.set_block([pos.x * 16 + x, min_y + y, pos.z * 16 + z], state);
                        }
                    }
                }
            }
        }
    }
}

// ---- The mods' dimensions' biomes: the runtime's biome provider, as Horizon's biome source. ----

use horizon_world::worldgen::mod_biome_sources::ModBiomeSource;

/// The vanilla biomes a 1.7.10 biome becomes, in the order `Biomes1710::possible_biomes` lists them.
const BIOMES: [&str; 16] = [
    "minecraft:plains",
    "minecraft:forest",
    "minecraft:desert",
    "minecraft:taiga",
    "minecraft:snowy_plains",
    "minecraft:swamp",
    "minecraft:savanna",
    "minecraft:jungle",
    "minecraft:river",
    "minecraft:ocean",
    "minecraft:badlands",
    "minecraft:birch_forest",
    "minecraft:windswept_hills",
    "minecraft:beach",
    "minecraft:snowy_taiga",
    "minecraft:dark_forest",
];

/// The biomes of the 4x4 quart columns of a chunk's quart cell, by dimension and the quart cell's origin.
static BIOME_CACHE: std::sync::LazyLock<Mutex<HashMap<(i32, i32, i32), [u16; 16]>>> = std::sync::LazyLock::new(Default::default);

/// A 1.7.10 biome (its name, temperature and rainfall) as an index into [`BIOMES`]: by what it is called, else by climate.
fn biome_index(name: &str, temperature: f64, rainfall: f64) -> u16 {
    let n = name.to_lowercase();
    let has = |words: &[&str]| words.iter().any(|w| n.contains(w));
    if has(&["ocean", "sea"]) {
        9
    } else if has(&["river", "lake", "water"]) {
        8
    } else if has(&["beach", "shore"]) {
        13
    } else if has(&["swamp", "marsh", "mere", "fen", "bog", "mire"]) {
        5
    } else if has(&["desert", "dune"]) {
        2
    } else if has(&["badlands", "mesa"]) {
        10
    } else if has(&["jungle", "tauredain", "rainforest"]) {
        7
    } else if has(&["savanna", "harondor", "harad"]) {
        6
    } else if has(&["ice", "snow", "forodwaith", "frozen", "glacier"]) {
        4
    } else if has(&["forochel", "taiga"]) {
        if temperature < 0.2 { 14 } else { 3 }
    } else if has(&["mirkwood", "dark", "fangorn", "dol guldur", "dolguldur"]) {
        15
    } else if has(&["birch", "lothlorien", "lorien", "wood", "forest", "eryn"]) {
        if has(&["birch", "lothlorien", "lorien"]) { 11 } else { 1 }
    } else if has(&["mountain", "hill", "ered", "misty", "peak", "alps", "ridge", "downs", "wold"]) {
        12
    } else if has(&["shire", "plain", "field", "rohan", "gondor", "anorien", "dale", "meadow", "pasture", "land"]) {
        0
    } else if temperature < 0.15 {
        4
    } else if temperature < 0.3 {
        3
    } else if temperature > 1.5 && rainfall < 0.2 {
        2
    } else if rainfall > 0.6 {
        1
    } else {
        0
    }
}

/// A dimension of the runtime as a biome source: one runtime call per chunk's quart cell, kept.
struct Biomes1710 {
    dimension: i32,
    names: Vec<String>,
    /// The runtime's biome id to its place in `names` (after the 16 vanilla ones): the biomes of the content, with their colours.
    own: HashMap<i32, u16>,
}

impl ModBiomeSource for Biomes1710 {
    fn possible_biomes(&self) -> &[String] {
        &self.names
    }
    fn noise_biome(&self, quart: [i32; 3], _seed: i64) -> u16 {
        use horizon_jvm_remote::wire::Value::I32;
        let (origin_x, origin_z) = (quart[0].div_euclid(4) * 4, quart[2].div_euclid(4) * 4);
        let key = (self.dimension, origin_x, origin_z);
        let slot = (quart[0] - origin_x) as usize * 4 + (quart[2] - origin_z) as usize;
        if let Some(found) = BIOME_CACHE.lock().unwrap_or_else(|e| e.into_inner()).get(&key) {
            return found[slot];
        }
        // Not asked yet: the runtime says the whole cell, and its code may still be starting (plains until it is up).
        let said = {
            let mut guard = lock_for_terrain();
            let Some(runtime) = guard.as_mut() else {
                return 0;
            };
            runtime.call_with("biomes", &[I32(self.dimension), I32(origin_x), I32(origin_z)])
        };
        let Ok(said) = said else {
            return 0;
        };
        let mut cell = [0u16; 16];
        for (i, entry) in said.split(';').take(16).enumerate() {
            let mut parts = entry.split('|');
            let name = parts.next().unwrap_or_default();
            let temperature = parts.next().and_then(|t| t.parse().ok()).unwrap_or(0.5);
            let rainfall = parts.next().and_then(|t| t.parse().ok()).unwrap_or(0.5);
            let id: Option<i32> = parts.next().and_then(|t| t.parse().ok());
            cell[i] = id.and_then(|id| self.own.get(&id).copied()).unwrap_or_else(|| biome_index(name, temperature, rainfall));
        }
        BIOME_CACHE.lock().unwrap_or_else(|e| e.into_inner()).insert(key, cell);
        cell[slot]
    }
}

/// The biome sources of the mods' dimensions, by the id their level stems name (the level's own id).
pub(in crate::game) fn biome_sources() -> Vec<(String, std::sync::Arc<dyn ModBiomeSource>)> {
    dimensions()
        .into_iter()
        .map(|(level, dimension)| {
            let mut names: Vec<String> = BIOMES.iter().map(|b| (*b).to_string()).collect();
            let mut own = HashMap::new();
            let mapping = MAPPING.lock().unwrap_or_else(|e| e.into_inner());
            for (id, biome) in mapping.as_ref().map(|m| m.biomes.clone()).unwrap_or_default() {
                own.insert(id, names.len() as u16);
                names.push(biome);
            }
            (level, std::sync::Arc::new(Biomes1710 { dimension, names, own }) as std::sync::Arc<dyn ModBiomeSource>)
        })
        .collect()
}

/// Whether a stand-in's damage is something's doing (a hit, a projectile, an explosion, magic, a command), which the
/// runtime's own takes; not the fire, water and walls it stands in, which are its world's to deal.
fn dealt_by_something(damage: &horizon_client::mobs::Damage) -> bool {
    use horizon_client::mobs::DamageKind as K;
    damage.attacker.is_some()
        || matches!(
            damage.kind,
            K::Generic
                | K::Arrow
                | K::Thrown
                | K::Fireball
                | K::Explosion
                | K::Magic
                | K::IndirectMagic
                | K::Thorns
                | K::SonicBoom
                | K::LightningBolt
                | K::Fireworks
                | K::FallingAnvil
                | K::Spit
                | K::GenericKill
                | K::OutOfWorld
        )
}

/// Further than a push or a blow takes a stand-in in a tick: something put it there.
const PUT_ELSEWHERE: f64 = 2.0;

/// Whether `kind` is one of the mods' own mob types.
pub(in crate::game) fn is_kind(kind: &str) -> bool {
    MAPPING.lock().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|m| m.entities.contains_key(kind))
}

/// Whether Horizon's mob `id` stands in for a mob of the mods' world (not saved with Horizon's world: theirs keeps it).
pub(in crate::game) fn is_stand_in(id: u32) -> bool {
    PROXIES.lock().unwrap_or_else(|e| e.into_inner()).values().any(|m| *m == id)
}

/// Says a line in the 1.7.10 mods' log (`logs/forge-1.7.10.log`).
pub(super) fn note(line: &str) {
    horizon_client::mods_log::write("forge-1.7.10", &format!("1.7.10 mods: {line}"));
}

/// Set while a game turn found the runtime busy with terrain: the terrain's next call lets it go first.
static TURN_WANTS: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The runtime for a click of the player's (a gate, a banner, a bed, a screen): the terrain threads hold it while they make
/// chunks, so it waits its turn (they let it go first) instead of dropping the click.
/// Where a turn's time went: marked as it goes, said when the whole took long (`HORIZON_1710_SLOW` ms, 30 by default),
/// so a lag spike names its part (their tick, the mobs, a scan) in the log.
struct Spans {
    start: std::time::Instant,
    last: std::time::Instant,
    parts: Vec<(&'static str, Duration)>,
    /// The calls made to the runtime in the turn (set before their tick's call).
    calls: u64,
}

/// Where the mobs' part of the last turn went (`java1710_mobs`), for a slow turn's line.
static MOB_PARTS: Mutex<Vec<(&'static str, Duration)>> = Mutex::new(Vec::new());

impl Spans {
    fn new() -> Self {
        let now = std::time::Instant::now();
        Self { start: now, last: now, parts: Vec::new(), calls: 0 }
    }

    fn mark(&mut self, what: &'static str) {
        let now = std::time::Instant::now();
        self.parts.push((what, now - self.last));
        self.last = now;
    }
}

impl Drop for Spans {
    fn drop(&mut self) {
        static SLOW: std::sync::OnceLock<u128> = std::sync::OnceLock::new();
        let slow = *SLOW.get_or_init(|| std::env::var("HORIZON_1710_SLOW").ok().and_then(|v| v.parse().ok()).unwrap_or(30));
        let total = self.start.elapsed();
        if total.as_millis() < slow {
            return;
        }
        let mut parts = std::mem::take(&mut self.parts);
        parts.push(("rest", self.last.elapsed()));
        parts.sort_by(|a, b| b.1.cmp(&a.1));
        let said: Vec<String> = parts.iter().filter(|p| p.1.as_micros() >= 500).map(|(w, d)| format!("{w} {:.1}", d.as_secs_f64() * 1000.0)).collect();
        let mobs: Vec<String> = std::mem::take(&mut *MOB_PARTS.lock().unwrap_or_else(|e| e.into_inner()))
            .iter()
            .filter(|p| p.1.as_micros() >= 500)
            .map(|(w, d)| format!("{w} {:.1}", d.as_secs_f64() * 1000.0))
            .collect();
        note(&format!(
            "a slow turn: {:.1} ms ({}); {} calls; mobs: {}",
            total.as_secs_f64() * 1000.0,
            said.join(", "),
            self.calls,
            mobs.join(", ")
        ));
    }
}

fn lock_interactive() -> Option<std::sync::MutexGuard<'static, Option<forge1710::Runtime1710>>> {
    TURN_WANTS.store(true, std::sync::atomic::Ordering::SeqCst);
    let mut got = None;
    for _ in 0..1000 {
        match RUNTIME.try_lock() {
            Ok(g) => {
                got = Some(g);
                break;
            }
            Err(std::sync::TryLockError::Poisoned(e)) => {
                got = Some(e.into_inner());
                break;
            }
            Err(_) => std::thread::sleep(Duration::from_millis(2)),
        }
    }
    TURN_WANTS.store(false, std::sync::atomic::Ordering::SeqCst);
    got
}

/// The runtime for a terrain call (a chunk, a cell's biomes): after the game's turn that was waiting for it, which a long
/// run of chunks would otherwise starve (their mobs and items are the turn's).
fn lock_for_terrain() -> std::sync::MutexGuard<'static, Option<forge1710::Runtime1710>> {
    for _ in 0..40 {
        if !TURN_WANTS.load(std::sync::atomic::Ordering::SeqCst) {
            break;
        }
        std::thread::sleep(Duration::from_millis(5));
    }
    RUNTIME.lock().unwrap_or_else(|e| e.into_inner())
}

impl super::Game<'_> {
    /// The mods' client's window as this one (its pixels and gui scale): their screens laid out and as sharp as here.
    /// (The game acting for the window's player has no window of its own: the window's game says its size here.)
    fn java1710_gui_size(&self, runtime: &mut forge1710::Runtime1710) {
        use horizon_jvm_remote::wire::Value::I32;
        self.java1710_note_window();
        let (w, h, scale) = WINDOW.lock().unwrap_or_else(|e| e.into_inner()).unwrap_or((1280, 720, 2));
        let _ = runtime.call_with("guiSize", &[I32(w), I32(h), I32(scale)]);
    }

    /// The window drawing the mods' screen: its GUI size (GUI units) and scale, as it draws.
    pub(in crate::game) fn java1710_window_seen(size: (i32, i32), scale: f32) {
        let k = scale.round().max(1.0) as i32;
        *WINDOW.lock().unwrap_or_else(|e| e.into_inner()) = Some((size.0 * k, size.1 * k, k));
        *WINDOW_GUI.lock().unwrap_or_else(|e| e.into_inner()) = Some(size);
        WINDOW_SEEN.store(true, std::sync::atomic::Ordering::Relaxed);
    }

    /// This game's window (its pixels and gui scale), when it has one: the size the mods' client draws its screens at.
    pub(in crate::game) fn java1710_note_window(&self) {
        if WINDOW_SEEN.load(std::sync::atomic::Ordering::Relaxed) {
            return;
        }
        if let Some(r) = self.renderer.as_ref() {
            let scale = self.gui_scale().unwrap_or(2) as i32;
            *WINDOW.lock().unwrap_or_else(|e| e.into_inner()) = Some((r.config.width as i32, r.config.height as i32, scale));
        }
    }

    /// A frame of a 1.7.10 screen to the player it is for: the window's own game draws it, or, when this game acts for a
    /// player's game (`lan_acting`: the window's player is a connection of the game's own server too), it goes to that
    /// game on the screens' channel, as the other bridges' do.
    /// The mods' HUD (the part of the client's they draw; vanilla's is Horizon's own) to every player in the world, when it
    /// changed, and now and again for a player who joined after.
    fn java1710_hud(&mut self, runtime: &mut forge1710::Runtime1710) {
        use super::java_screen::{HudPart, send_hud_part_with};
        static LAST: Mutex<(String, i64)> = Mutex::new((String::new(), i64::MIN));
        // The hidden client draws it at the window's size, once it is known.
        if WINDOW_SEEN.load(std::sync::atomic::Ordering::Relaxed) && self.world.game_time % 80 == 2 {
            self.java1710_gui_size(runtime);
        }
        // The client of the mods joins their world once the player is in a dimension of theirs, so the HUD (LOTR's
        // alignment bar, in Middle-earth) is there without opening a screen first.
        if !JOINED.load(std::sync::atomic::Ordering::Relaxed) {
            if self.java1710_dimension() == i32::MIN {
                return;
            }
            // Joining takes seconds (their client logs in to their server): made on a thread of the runtime's own
            // (`async`), and looked for now and then, never waited for by the game's tick.
            let asked = JOIN_ASKED.load(std::sync::atomic::Ordering::Relaxed);
            let now = self.world.game_time;
            if asked == i64::MIN || now - asked > 600 {
                JOIN_ASKED.store(now, std::sync::atomic::Ordering::Relaxed);
                if let Err(e) = runtime.call_with("async", &[horizon_jvm_remote::wire::Value::Str("join".into())]) {
                    note(&format!("the client of the mods could not join their world for the HUD: {e}"));
                }
                return;
            }
            if now % 10 != 0 || !runtime.call("joined").is_ok_and(|r| r.starts_with("joined")) {
                return;
            }
            JOINED.store(true, std::sync::atomic::Ordering::Relaxed);
            self.java1710_gui_size(runtime);
        }
        let Ok(frame) = runtime.call_with("hudLatest", &[]) else {
            return;
        };
        let now = self.world.game_time;
        // The images the HUD draws from are kept here and go to each player's game until it holds them (a frame sent before
        // the game was there would otherwise lose them for good: a frame carries each image only once).
        static IMAGES: Mutex<Vec<(String, String)>> = Mutex::new(Vec::new());
        static HELD: Mutex<Vec<(u32, String)>> = Mutex::new(Vec::new());
        let text = match frame.strip_prefix('@').map(serde_json::from_str::<serde_json::Value>) {
            Some(Ok(serde_json::Value::Array(ops))) => {
                let mut shapes = Vec::new();
                {
                    let mut images = IMAGES.lock().unwrap_or_else(|e| e.into_inner());
                    for op in ops.into_iter().filter_map(java1710_screen_op) {
                        if op.get("op").and_then(serde_json::Value::as_str) == Some("image") {
                            let name = op.get("name").and_then(serde_json::Value::as_str).unwrap_or_default().to_owned();
                            images.retain(|(n, _)| *n != name);
                            // A name drawn again with new pixels goes again to every game.
                            HELD.lock().unwrap_or_else(|e| e.into_inner()).retain(|(_, n)| *n != name);
                            images.push((name, op.to_string()));
                        } else {
                            shapes.push(op);
                        }
                    }
                }
                Some(serde_json::Value::Array(shapes).to_string())
            }
            _ => None,
        };
        let text = {
            let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
            match text {
                Some(text) => {
                    *last = (text.clone(), now);
                    text
                }
                // Nothing new: the last one again, now and again.
                None if now.saturating_sub(last.1) >= 100 && !last.0.is_empty() => {
                    last.1 = now;
                    last.0.clone()
                }
                None => return,
            }
        };
        let Some(host) = self.lan.as_mut() else {
            return;
        };
        let conns: Vec<u32> = host.hub.guests.iter().filter(|g| g.placed).map(|g| g.conn).collect();
        // It is of the player whose turn it is (their alignment, their compass); a game it was drawn on when the turn was
        // that player's has it taken down.
        static ON: Mutex<Vec<u32>> = Mutex::new(Vec::new());
        let owner = self.lan_acting.or_else(|| conns.first().copied());
        let mut on = ON.lock().unwrap_or_else(|e| e.into_inner());
        for other in on.iter().filter(|c| Some(**c) != owner && conns.contains(c)) {
            send_hud_part_with(host, *other, HudPart::Mods1710, "[]", "[]");
        }
        *on = owner.into_iter().collect();
        drop(on);
        for conn in conns.into_iter().filter(|c| Some(*c) == owner) {
            let extra = {
                let images = IMAGES.lock().unwrap_or_else(|e| e.into_inner());
                let mut held = HELD.lock().unwrap_or_else(|e| e.into_inner());
                let missing: Vec<&str> = images
                    .iter()
                    .filter(|(name, _)| !held.iter().any(|(c, n)| *c == conn && n == name))
                    .map(|(_, op)| op.as_str())
                    .collect();
                let names: Vec<String> = images
                    .iter()
                    .filter(|(name, _)| !held.iter().any(|(c, n)| *c == conn && n == name))
                    .map(|(name, _)| name.clone())
                    .collect();
                for name in names {
                    held.push((conn, name));
                }
                format!("[{}]", missing.join(","))
            };
            send_hud_part_with(host, conn, HudPart::Mods1710, &text, &extra);
        }
    }

    /// A line for the chat of the player their runtime stands for now, else the first in this world. (This is the
    /// server's half: its own chat is seen by nobody.)
    fn java1710_say(&mut self, line: &str) {
        use horizon_protocol::packets::play::{Clientbound, SystemChat};
        let Some(host) = self.lan.as_mut() else {
            self.chat_line(horizon_client::text::Text::literal(line));
            return;
        };
        let conn = self.lan_acting.or_else(|| host.hub.guests.iter().find(|g| g.placed && host.hub.here(g)).map(|g| g.conn));
        if let Some(conn) = conn {
            host.hub.send_to(conn, &Clientbound::SystemChat(SystemChat { content: horizon_client::lan::data::component_nbt(&serde_json::json!({"text": line})), overlay: false }));
        }
    }

    fn java1710_frame_out(&mut self, data: &[u8]) {
        // The connection the screen is shown on: the one this game acts for now, else the one it was opened for (a
        // frame sent from the game's own turn, as it changes, or as it closes).
        if let Some(conn) = self.lan_acting {
            let before = SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner()).replace(conn);
            // The mods know one player, with one screen: whoever had it before has it no more.
            if let Some(before) = before.filter(|b| *b != conn) {
                self.java1710_frame_to(before, CLOSE_FRAME);
            }
        }
        let conn = self.lan_acting.or_else(|| self.lan.as_ref().and(*SCREEN_CONN.lock().unwrap_or_else(|e| e.into_inner())));
        if let Some(conn) = conn
            && self.lan.is_some()
        {
            self.java1710_frame_to(conn, data);
            return;
        }
        self.remote_java_screen(data);
    }

    fn java1710_frame_to(&mut self, conn: u32, data: &[u8]) {
        if let Some(host) = self.lan.as_mut() {
            host.hub.send_to(
                conn,
                &horizon_protocol::packets::play::Clientbound::CustomPayload(horizon_protocol::packets::configuration::CustomPayload {
                    channel: super::java_screen::CHANNEL.into(),
                    data: data.to_vec(),
                }),
            );
        }
    }
}
