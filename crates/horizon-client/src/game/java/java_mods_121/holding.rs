//! What the older versions' mods' items do while a player holds the use button on them (a slingshot drawn, a bow, a
//! charge), and as it is let go: `LivingEntity`'s tick, which their mirror player has none of, a tick at a time.

use super::super::java_mods_120;
use super::{Level121, RUNTIME};
use crate::game::Game;
use horizon_core::use_animation::UseAnimation;
use std::collections::HashMap;
use std::path::Path;
use std::sync::{Mutex, RwLock};

/// An item in use: which, in which hand, and whether its mod said that the use goes on.
#[derive(Clone)]
struct Held {
    item: String,
    off_hand: bool,
    goes_on: bool,
}

/// Who uses which item, by the player's connection.
static USING: Mutex<Option<HashMap<u32, Held>>> = Mutex::new(None);

/// How the mods' items are held up while used, and for how long at most (`content120::HELD_USES`).
static USES: RwLock<Option<HashMap<String, (UseAnimation, i32)>>> = RwLock::new(None);

/// Takes in what a content cache says of its items' use.
pub(in crate::game) fn remember_uses(cache: &Path) {
    let read: HashMap<String, serde_json::Value> =
        std::fs::read(cache.join(horizon_jvm_remote::content120::HELD_USES))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
    let mut all = USES.write().unwrap_or_else(|e| e.into_inner());
    all.get_or_insert_with(HashMap::new)
        .extend(read.into_iter().filter_map(|(item, held)| {
            let shown = match held["animation"].as_str()? {
                "eat" => UseAnimation::Eat,
                "drink" => UseAnimation::Drink,
                "block" => UseAnimation::Block,
                "bow" => UseAnimation::Bow,
                // Both versions' spear is the trident's pose.
                "spear" => UseAnimation::Trident,
                "crossbow" => UseAnimation::Crossbow,
                "spyglass" => UseAnimation::Spyglass,
                "toot_horn" => UseAnimation::TootHorn,
                "brush" => UseAnimation::Brush,
                // Held as it is, but held: it slows down who uses it.
                _ => UseAnimation::None,
            };
            Some((item, (shown, held["ticks"].as_i64()?.try_into().ok()?)))
        }));
}

/// How a mod's item is held up while used, and for how long at most: Horizon's own rules know nothing of it.
pub(in crate::game) fn use_of(item: &str) -> Option<(UseAnimation, i32)> {
    USES.read()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()?
        .get(item)
        .copied()
}

/// The hand (the off hand?) in which `conn` uses a mod's item, for the players' `LivingEntity` flags.
pub(in crate::game) fn hand_of(conn: u32) -> Option<bool> {
    using(|u| u.get(&conn).filter(|h| h.goes_on).map(|h| h.off_hand))
}

fn using<R>(f: impl FnOnce(&mut HashMap<u32, Held>) -> R) -> R {
    f(USING
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashMap::new))
}

impl Game<'_> {
    /// The acting player's use of `item` began, if it is one that goes on: the next tick finds out.
    pub(in crate::game) fn java121_holding(&mut self, item: &str, off_hand: bool) {
        if let Some(conn) = self.lan_acting {
            using(|u| {
                u.insert(
                    conn,
                    Held {
                        item: item.to_owned(),
                        off_hand,
                        goes_on: false,
                    },
                )
            });
        }
    }

    /// Whether the acting player uses an item already: the button held repeats the click.
    pub(in crate::game) fn java121_holds(&self) -> bool {
        self.lan_acting
            .is_some_and(|conn| using(|u| u.contains_key(&conn)))
    }

    /// Each tick: those who use something go on with it.
    pub(in crate::game) fn tick_java121_holding(&mut self) {
        let conns: Vec<u32> = using(|u| u.keys().copied().collect());
        for conn in conns {
            self.java121_hold(conn, false);
        }
    }

    /// `conn`'s use button went up.
    pub(in crate::game) fn java121_let_go(&mut self, conn: u32) {
        self.java121_hold(conn, true);
    }

    fn java121_hold(&mut self, conn: u32, release: bool) {
        let Some(Held { item, .. }) = using(|u| u.get(&conn).cloned()) else {
            return;
        };
        let still = self
            .as_guest(conn, |g| g.java121_use_held(&item, release))
            .flatten();
        // A busy runtime: the next tick asks again; a release is tried once more then.
        if still == Some(false) || still.is_none() && self.hub_host().hub.guest(conn).is_none() {
            if using(|u| u.remove(&conn)).is_some_and(|h| h.goes_on) {
                self.java121_tell_using(conn, 0);
            }
        } else if still == Some(true) {
            let begun = using(|u| {
                let held = u.get_mut(&conn)?;
                (!std::mem::replace(&mut held.goes_on, true)).then_some(held.off_hand)
            });
            if let Some(off_hand) = begun {
                self.java121_tell_using(conn, if off_hand { 3 } else { 1 });
            }
        }
    }

    /// Their own client learns that the use began or ended (`LivingEntity.DATA_LIVING_ENTITY_FLAGS`): it runs none of the
    /// mod's code, so it can't know by itself whether the click began one.
    fn java121_tell_using(&mut self, conn: u32, flags: i8) {
        use horizon_protocol::entity_data::{Value, serializer};
        use horizon_protocol::packets::play;
        if let Some(guest) = self.hub_host().hub.guest(conn) {
            guest.send(&play::Clientbound::SetEntityData(play::SetEntityData {
                id: guest.entity_id,
                values: vec![(8, serializer::BYTE, Value::Byte(flags))],
            }));
        }
    }

    /// Whether the acting player still uses `item` after this tick; None when it couldn't be asked. Asked before a use
    /// too: what they carry is told with it (a slingshot looks for its stones).
    pub(in crate::game) fn java121_use_held(&mut self, item: &str, release: bool) -> Option<bool> {
        let state = self.java121_state_now()?.to_string();
        let (uuid, name) = (self.java120_actor(), self.acting_player_name().to_owned());
        let dimension = self.dim.id().to_owned();
        if super::owns(item) {
            let done = {
                let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
                let world = Level121(java_mods_120::Level(self));
                guard.as_mut()?.use_held_in_world(
                    &world,
                    (&uuid, &name),
                    &dimension,
                    item,
                    &state,
                    release,
                )
            };
            match done {
                Ok(done) => {
                    self.apply_java121(&dimension, &done.outcome);
                    self.java121_slots_after(&done.slots);
                    return Some(done.taken);
                }
                Err(e) => {
                    log::warn!("1.21.1 mods: {item} in use: {e}");
                    return Some(false);
                }
            }
        }
        self.java120_use_held(item, (&uuid, &name), &dimension, &state, release)
    }
}
