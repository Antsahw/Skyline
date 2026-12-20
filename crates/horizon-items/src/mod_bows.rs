//! Items of a mod that are bows or crossbows (a 1.7.10 mod's `ItemBow`, LOTR's mallorn bow and bronze crossbow):
//! drawn, fired and shown as `minecraft:bow` or `minecraft:crossbow` are, with a draw time and an arrow damage of
//! their own, and a mod's crossbow loading the mod's bolts. Filled as a mod's content is read; the game's bow and
//! crossbow code asks [`kind`] what an item is.

use std::collections::{HashMap, HashSet};
use std::sync::RwLock;

/// What a mod's bow does unlike the vanilla one.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Bow {
    /// Ticks to full draw (the vanilla bow's 20).
    pub draw_ticks: f32,
    /// What the arrow's damage is multiplied by (the vanilla bow's 1).
    pub damage: f32,
    /// A crossbow (charged, then fired on the next use), loading the mod's bolts.
    pub crossbow: bool,
}

static BOWS: RwLock<Option<HashMap<String, Bow>>> = RwLock::new(None);
static BOLTS: RwLock<Option<HashSet<String>>> = RwLock::new(None);

/// Item `id` is a bow (or crossbow) of a mod's.
pub fn register(id: &str, bow: Bow) {
    BOWS.write()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashMap::new)
        .insert(id.to_string(), bow);
}

/// Item `id` is a mod's crossbow bolt (what its crossbows load).
pub fn register_bolt(id: &str) {
    BOLTS.write().unwrap_or_else(|e| e.into_inner()).get_or_insert_with(HashSet::new).insert(id.to_string());
}

/// The bow item `id` is, if a mod's.
pub fn get(id: &str) -> Option<Bow> {
    BOWS.read().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|b| b.get(id).copied())
}

/// `minecraft:bow` or `minecraft:crossbow` for a mod's bow or crossbow (what the game's code goes by), else `id`.
pub fn kind(id: &str) -> &str {
    match get(id) {
        Some(b) if b.crossbow => "minecraft:crossbow",
        Some(_) => "minecraft:bow",
        None => id,
    }
}

/// Whether item `id` is a mod's crossbow bolt.
pub fn is_bolt(id: &str) -> bool {
    BOLTS.read().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|b| b.contains(id))
}

/// What weapon `weapon` loads, when a mod's crossbow: only its bolts (`Some(whether ammo is one)`); `None` for any
/// other weapon (the game's own rules: arrows, and rockets for a crossbow).
pub fn loads(weapon: &str, ammo: &str) -> Option<bool> {
    get(weapon).filter(|b| b.crossbow).map(|_| is_bolt(ammo))
}

/// The ticks a bow `id` has been drawn, as the vanilla bow's: a bow that draws in 30 ticks is fully drawn at 20.
pub fn vanilla_ticks(id: &str, ticks: i32) -> i32 {
    match get(id) {
        Some(b) if b.draw_ticks > 0.0 && !b.crossbow => (ticks as f32 * 20.0 / b.draw_ticks) as i32,
        _ => ticks,
    }
}

/// The arrow damage factor of bow `id` (1 for the vanilla bow).
pub fn damage(id: &str) -> f32 {
    get(id).map_or(1.0, |b| b.damage)
}
