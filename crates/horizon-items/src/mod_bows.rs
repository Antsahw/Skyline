//! Items of a mod that are bows (a 1.7.10 mod's `ItemBow`, LOTR's mallorn bow): drawn, fired and shown as
//! `minecraft:bow` is, with a draw time and an arrow damage of their own. Filled as a mod's content is read; the
//! bow's own code (`minecraft:bow`) asks [`kind`] what an item is.

use std::collections::HashMap;
use std::sync::RwLock;

/// What a mod's bow does unlike the vanilla one.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Bow {
    /// Ticks to full draw (the vanilla bow's 20).
    pub draw_ticks: f32,
    /// What the arrow's damage is multiplied by (the vanilla bow's 1).
    pub damage: f32,
}

static BOWS: RwLock<Option<HashMap<String, Bow>>> = RwLock::new(None);

/// Item `id` is a bow of a mod's.
pub fn register(id: &str, bow: Bow) {
    BOWS.write()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashMap::new)
        .insert(id.to_string(), bow);
}

/// The bow item `id` is, if a mod's.
pub fn get(id: &str) -> Option<Bow> {
    BOWS.read().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|b| b.get(id).copied())
}

/// `minecraft:bow` for a mod's bow (what the game's bow code goes by), else `id` as it is.
pub fn kind(id: &str) -> &str {
    if get(id).is_some() { "minecraft:bow" } else { id }
}

/// The ticks a bow `id` has been drawn, as the vanilla bow's: a bow that draws in 30 ticks is fully drawn at 20.
pub fn vanilla_ticks(id: &str, ticks: i32) -> i32 {
    match get(id) {
        Some(b) if b.draw_ticks > 0.0 => (ticks as f32 * 20.0 / b.draw_ticks) as i32,
        _ => ticks,
    }
}

/// The arrow damage factor of bow `id` (1 for the vanilla bow).
pub fn damage(id: &str) -> f32 {
    get(id).map_or(1.0, |b| b.damage)
}
