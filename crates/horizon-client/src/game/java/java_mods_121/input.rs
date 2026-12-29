//! A player's clicks, wheel and mod keys told to the 1.21.1 mods' client half before the game does
//! anything with them (`Input121`), and the payloads that half sends back run at once in its server
//! half, with what the player carries.

use super::{
    BUSY_WAIT, Level121, PENDING_SERVER_PACKETS, RUNTIME, events, lock_runtime_for, stack_from_121,
};
use crate::game::{Game, Hand};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Mutex;

/// What the mods last said to a player's click: asked once per click, however many packets it makes.
struct Clicked {
    until: u64,
    kind: &'static str,
    off: bool,
    taken: bool,
}

static CLICKED: Mutex<Option<HashMap<String, Clicked>>> = Mutex::new(None);
/// The wheel turned and a mod took it: until this tick the hotbar stays at that slot.
static KEPT_SLOT: Mutex<Option<HashMap<u32, (u64, i16)>>> = Mutex::new(None);
/// The movement keys each player holds, as their HUD's state last had them.
static HELD_INPUT: Mutex<Option<HashMap<String, Value>>> = Mutex::new(None);

fn with<K, V, R>(map: &Mutex<Option<HashMap<K, V>>>, f: impl FnOnce(&mut HashMap<K, V>) -> R) -> R {
    f(map
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get_or_insert_with(HashMap::new))
}

/// Whether mods of either version listen to that input themselves.
fn hears(kind: &str) -> bool {
    events::listens(kind) || super::super::java_mods_120::keys::hear_input()
}

/// What the client half is told of the player beside their numbers: mode, stance, what they carry.
pub(in crate::game) fn tell_player(game: &Game<'_>, state: &mut serde_json::Map<String, Value>) {
    use horizon_client::command::args::GameMode;
    let stacks = super::super::java_mods_120::screens::inventory_json;
    state.insert("creative".into(), (game.mode == GameMode::Creative).into());
    state.insert(
        "spectator".into(),
        (game.mode == GameMode::Spectator).into(),
    );
    state.insert(
        "sneaking".into(),
        game.player
            .as_ref()
            .is_some_and(|p| p.shift_key_down)
            .into(),
    );
    let uuid = game.java120_actor();
    let permission = game
        .lan
        .as_ref()
        .and_then(|h| {
            h.hub
                .guests
                .iter()
                .find(|g| super::super::java_mods_120::uuid_string(g.uuid) == uuid)
        })
        .map_or(0, |g| g.permission);
    state.insert("permission".into(), permission.into());
    // Every effect they have: a mod's overlay and its code ask for its own and vanilla's.
    let effects: Vec<Value> = game
        .potions
        .effects
        .list
        .iter()
        .map(|e| {
            json!({
                "id": horizon_client_core::potions::namespaced(e.id),
                "duration": e.duration,
                "amplifier": e.amplifier,
            })
        })
        .collect();
    state.insert("effects".into(), effects.into());
    // The armour feet first, as Java's inventory has it.
    let worn: Vec<_> = game.armor.iter().rev().cloned().collect();
    state.insert(
        "carried".into(),
        json!({
            "items": stacks(&game.inventory),
            "armor": stacks(&worn),
            "offhand": stacks(std::slice::from_ref(&game.offhand)),
            "selected": game.selected,
        }),
    );
}

/// The HUD's state holds the movement keys: kept for the clicks between two frames.
pub(super) fn remember_keys(uuid: &str, state: &serde_json::Map<String, Value>) {
    if let Some(keys) = state.get("input") {
        with(&HELD_INPUT, |h| h.insert(uuid.to_owned(), keys.clone()));
    }
}

/// A stack (as 1.21.1 saves it), its tooltip's flags and the mod's key (GLFW's) held over it.
type Held = (String, u8, i32);
static OVER_STACK: Mutex<Option<HashMap<u32, Held>>> = Mutex::new(None);

/// `conn`'s player holds a key over a stack in a screen; None: no more.
pub(in crate::game) fn hold_over_stack(conn: u32, held: Option<Held>) {
    with(&OVER_STACK, |h| match held {
        Some(held) => h.insert(conn, held),
        None => h.remove(&conn),
    });
}

pub(in crate::game) fn held_over_stacks() -> Vec<(u32, Held)> {
    with(&OVER_STACK, |h| {
        h.iter().map(|(conn, held)| (*conn, held.clone())).collect()
    })
}

/// A player left.
pub(in crate::game) fn forget(conn: u32) {
    hold_over_stack(conn, None);
    with(&KEPT_SLOT, |k| k.remove(&conn));
}

impl Game<'_> {
    /// A tick of the acting player holding `key` over `stack`: its tooltip's lines then.
    pub(in crate::game) fn java121_tooltip_held(
        &mut self,
        stack: &str,
        flags: u8,
        key: i32,
    ) -> Option<(String, String)> {
        let state = self.java121_state_now()?.to_string();
        let (uuid, name) = (self.java120_actor(), self.acting_player_name().to_owned());
        let done = {
            let mut guard = lock_runtime_for(super::TICK_WAIT)?;
            let runtime = guard.as_mut()?;
            runtime.for_id(&super::super::java_mods_120::snbt_id(stack).unwrap_or_default());
            runtime.tooltip_held_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                (&uuid, &name),
                &state,
                stack,
                flags,
                key,
            )
        };
        match done {
            Ok((hover, after, out)) => {
                let dimension = self.dim.id().to_owned();
                self.apply_java121(&dimension, &out);
                Some((hover, after))
            }
            Err(e) => {
                super::tick_failed_once(&e);
                None
            }
        }
    }

    /// The player acting now, as the runtime's stand-in client is told of them.
    pub(super) fn java121_state_now(&mut self) -> Option<Value> {
        let uuid = self.java120_actor();
        let (mode, experience, dimension) = (
            self.mode,
            (self.experience.level, self.experience.progress),
            self.dim.id().to_owned(),
        );
        let (yaw, pitch) = (self.yaw, self.pitch);
        let player = self.player.as_mut()?;
        let at = [player.position.x, player.position.y, player.position.z];
        let mut state =
            super::super::java_mods_120::hud::state(&dimension, player, mode, experience);
        let map = state.as_object_mut()?;
        map.insert("pos".into(), json!(at));
        map.insert("yaw".into(), yaw.into());
        map.insert("pitch".into(), pitch.into());
        if let Some(keys) = with(&HELD_INPUT, |h| h.get(&uuid).cloned()) {
            map.insert("input".into(), keys);
        }
        tell_player(self, map);
        Some(state)
    }

    /// An input for the mods' client half (`Input121.run`'s JSON): whether one took it, and whether
    /// the arm swings then. None when it couldn't be asked.
    pub(in crate::game) fn java121_client_input(&mut self, input: &Value) -> Option<(bool, bool)> {
        if self.remote.is_some() {
            return None;
        }
        let state = self.java121_state_now()?.to_string();
        let (uuid, name) = (self.java120_actor(), self.acting_player_name().to_owned());
        // The 1.20.1 mods first: what one takes the others don't see.
        let old = self.java120_client_input(&uuid, &name, &state, &input.to_string());
        if old.is_some_and(|(taken, _)| taken) {
            return old;
        }
        self.java121_only_input(input, &state, (&uuid, &name))
            .or(old)
    }

    /// The acting player asked for a 1.21.1 mod's settings (the Mods page): its screen opens as one of a mod's own does.
    pub(in crate::game) fn java121_open_config(&mut self, id: &str) {
        let Some(state) = self.java121_state_now().map(|s| s.to_string()) else {
            return;
        };
        let (uuid, name) = (self.java120_actor(), self.acting_player_name().to_owned());
        let opened = self.java121_only_input(&json!({"kind": "config", "mod": id}), &state, (&uuid, &name));
        if !opened.is_some_and(|(taken, _)| taken) {
            log::warn!("1.21.1 mods: {id}'s settings didn't open");
        }
    }

    /// Player `uuid` left the game: the 1.21.1 mods hear it.
    pub(in crate::game) fn java121_player_left(&mut self, uuid: &str) {
        let left = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.player_left_in_world(&Level121(super::super::java_mods_120::Level(self)), uuid)
        };
        if let Err(e) = left {
            log::warn!("1.21.1 mods: {uuid} leaving: {e}");
        }
    }

    fn java121_only_input(
        &mut self,
        input: &Value,
        state: &str,
        (uuid, name): (&str, &str),
    ) -> Option<(bool, bool)> {
        let said = {
            let mut guard = lock_runtime_for(BUSY_WAIT)?;
            let runtime = guard.as_mut()?;
            runtime.client_input_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                uuid,
                name,
                state,
                &input.to_string(),
            )
        };
        match said {
            Ok((taken, swing, out)) => {
                let dimension = self.dim.id().to_owned();
                self.apply_java121(&dimension, &out);
                self.java121_run_server_packets();
                Some((taken, swing))
            }
            Err(e) => {
                super::tick_failed_once(&e);
                None
            }
        }
    }

    /// The acting player's click (`use` with a hand, or `attack`), asked of the mods' client half
    /// first as the game's client does: Some(swing) when a mod took it, and nothing else happens.
    pub(in crate::game) fn java121_client_click(
        &mut self,
        kind: &'static str,
        off: bool,
    ) -> Option<bool> {
        self.java121_client_click_on(kind, off, None)
    }

    /// The same for a click on the block at `on`: one of the mods' is told of it whether or not
    /// they listen to clicks, as its own client part may open a screen; a mod's item likewise.
    fn java121_client_click_on(
        &mut self,
        kind: &'static str,
        off: bool,
        on: Option<[i32; 3]>,
    ) -> Option<bool> {
        let hand = if off { Hand::Off } else { Hand::Main };
        let theirs = kind == "use"
            && (on.is_some_and(|[x, y, z]| self.java121_owns(self.world.block(x, y, z)))
                || on.is_some_and(|[x, y, z]| {
                    let state = self.pack.assets.registry.state(self.world.block(x, y, z));
                    state.is_some_and(|s| super::super::java_mods_120::is_mods_id(&s.name))
                })
                || self.with_hand(hand, |g| {
                    g.held().is_some_and(|h| {
                        super::owns(&h.item) || super::super::java_mods_120::is_mods_id(&h.item)
                    })
                }));
        if self.remote.is_some()
            || !(theirs || hears("clientClick"))
            || self.mode == horizon_client::command::args::GameMode::Spectator
        {
            return None;
        }
        let (uuid, tick) = (self.java120_actor(), self.ticks);
        let known = with(&CLICKED, |c| {
            c.get(&uuid)
                .filter(|c| c.kind == kind && tick <= c.until && (c.taken || c.off == off))
                .map(|c| c.taken)
        });
        if let Some(taken) = known {
            return taken.then_some(false);
        }
        let (taken, swing) = self.java121_client_input(&json!({"kind": kind, "off": off}))?;
        with(&CLICKED, |c| {
            c.insert(
                uuid,
                Clicked {
                    until: tick,
                    kind,
                    off,
                    taken,
                },
            )
        });
        taken.then_some(swing)
    }

    /// [`Self::java121_client_click`] for a packet of connection `conn`'s.
    pub(in crate::game) fn java121_click_taken(
        &mut self,
        conn: u32,
        kind: &'static str,
        off: bool,
    ) -> bool {
        if !hears("clientClick") {
            return false;
        }
        let swing = self
            .as_guest(conn, |g| g.java121_client_click(kind, off))
            .flatten();
        if swing == Some(true) {
            self.lan_swing_back(conn, swing);
        }
        swing.is_some()
    }

    /// A mouse button (GLFW's number) of `conn`'s player while playing. A press comes before the
    /// packets it makes: what the mods say to it holds for those.
    pub(in crate::game) fn java121_mouse(&mut self, conn: u32, button: i32, down: bool) {
        let kind = match button {
            0 => Some("attack"),
            1 => Some("use"),
            _ => None,
        };
        let took = hears("clientButton")
            && self
                .as_guest(conn, |g| {
                    g.java121_client_input(
                        &json!({"kind": "button", "button": button, "down": down}),
                    )
                })
                .flatten()
                .is_some_and(|(taken, _)| taken);
        if !down {
            if button == 1 {
                self.java121_let_go(conn);
            }
            return;
        }
        let Some(kind) = kind else {
            return;
        };
        // A click at nothing (a train's controls are no block of the world's) sends no packet a mod
        // could be asked about: asked here.
        let taken = took || self.java121_click_taken(conn, kind, false);
        if !took && !hears("clientClick") {
            return;
        }
        let until = self.ticks + 2;
        self.as_guest(conn, |g| {
            let uuid = g.java120_actor();
            with(&CLICKED, |c| {
                c.insert(
                    uuid,
                    Clicked {
                        until,
                        kind,
                        off: false,
                        taken,
                    },
                )
            });
        });
    }

    /// The wheel turned while playing, the hotbar at `slot` before it: a mod that takes it keeps
    /// the hotbar there.
    pub(in crate::game) fn java121_scroll(&mut self, conn: u32, x: f64, y: f64, slot: i16) {
        if !hears("clientScroll") || !(0..9).contains(&slot) {
            return;
        }
        let taken = self
            .as_guest(conn, |g| {
                g.java121_client_input(&json!({"kind": "scroll", "x": x, "y": y}))
            })
            .flatten()
            .is_some_and(|(taken, _)| taken);
        if taken {
            let until = self.ticks + 3;
            with(&KEPT_SLOT, |k| k.insert(conn, (until, slot)));
            self.java121_send_slot(conn, slot);
        }
    }

    /// `conn`'s game picks a hotbar slot: true when that is only the turn of the wheel a mod took.
    pub(in crate::game) fn java121_slot_kept(&mut self, conn: u32, wanted: i16) -> bool {
        let tick = self.ticks;
        let Some(slot) = with(&KEPT_SLOT, |k| {
            k.get(&conn)
                .filter(|(until, _)| tick <= *until)
                .map(|(_, slot)| *slot)
        }) else {
            return false;
        };
        if wanted != slot {
            self.java121_send_slot(conn, slot);
        }
        wanted != slot
    }

    fn java121_send_slot(&mut self, conn: u32, slot: i16) {
        use horizon_protocol::packets::play::{Clientbound as C, SetHeldSlot};
        if let Some(host) = self.lan.as_mut() {
            host.hub.send_to(
                conn,
                &C::SetHeldSlot(SetHeldSlot {
                    slot: i32::from(slot),
                }),
            );
        }
    }

    /// A mod's key (GLFW's code) of `conn`'s player: told to the mods that listen to the keyboard
    /// itself, beside its key mapping.
    pub(in crate::game) fn java121_raw_key(&mut self, conn: u32, key: i32, down: bool) {
        if hears("clientKey") {
            self.as_guest(conn, |g| {
                g.java121_client_input(&json!({"kind": "key", "key": key, "down": down}))
            });
        }
    }

    /// What the acting player's client half just sent the server: its receivers run now, on the
    /// player as they are, and what they did to the inventory lands in it.
    pub(super) fn java121_run_server_packets(&mut self) {
        let sent = std::mem::take(
            &mut *PENDING_SERVER_PACKETS
                .lock()
                .unwrap_or_else(|e| e.into_inner()),
        );
        for packet in sent {
            let Some(state) = self.java121_state_now() else {
                return;
            };
            let (uuid, name) = (self.java120_actor(), self.acting_player_name().to_owned());
            let dimension = self.dim.id().to_owned();
            let done = {
                let mut guard = RUNTIME.lock().unwrap_or_else(|e| e.into_inner());
                let Some(runtime) = guard.as_mut() else {
                    return;
                };
                runtime.receive_packet_in_world(
                    &Level121(super::super::java_mods_120::Level(self)),
                    (&uuid, &name),
                    &dimension,
                    &packet.channel,
                    &packet.body,
                    &state.to_string(),
                )
            };
            match done {
                Ok(done) => {
                    if !done.taken {
                        log::warn!(
                            "1.21.1 mods: no receiver took the payload {}",
                            packet.channel
                        );
                    }
                    self.apply_java121(&dimension, &done.outcome);
                    self.java121_slots_after(&done.slots);
                }
                Err(e) => log::warn!("1.21.1 mods: the payload {} failed: {e}", packet.channel),
            }
        }
    }

    /// Inventory slots the mods' code changed (0 to 35, 36 to 39 the armour from the feet up, 40 the off hand), as 1.21.1 writes stacks;
    /// those of the player's crafting grid (`CRAFT_SLOTS`) are given back, for `lan_set_craft_grid`.
    pub(in crate::game) fn java121_slots_after(
        &mut self,
        slots: &[(usize, Option<String>)],
    ) -> Vec<(usize, Option<horizon_client::items::ItemStack>)> {
        use super::super::java_mods_120::screens::CRAFT_SLOTS;
        let mut craft = Vec::new();
        for (slot, stack) in slots {
            let stack = match stack {
                None => None,
                // A stack that does not read stays as Horizon had it, rather than vanish.
                Some(snbt) => match stack_from_121(snbt) {
                    Some(stack) => Some(stack),
                    None => {
                        log::warn!("1.21.1 mods: slot {slot}'s stack was not read: {snbt}");
                        continue;
                    }
                },
            };
            if CRAFT_SLOTS.contains(slot) {
                craft.push((slot - CRAFT_SLOTS.start, stack));
            } else if let 36..=39 = *slot {
                // From the feet up, and Horizon's from the head down.
                self.armor[39 - slot] = stack;
            } else if *slot == 40 {
                self.offhand = stack;
            } else if let Some(place) = self.inventory.get_mut(*slot) {
                *place = stack;
            } else {
                log::warn!(
                    "1.21.1 mods: inventory slot {slot} is not Horizon's; its stack is lost"
                );
            }
        }
        craft
    }

    /// [`Self::java121_client_click`] for a use with that hand, on the block at `on` if any.
    pub(in crate::game) fn java121_use_taken(
        &mut self,
        hand: Hand,
        on: Option<[i32; 3]>,
    ) -> Option<bool> {
        self.java121_client_click_on("use", hand == Hand::Off, on)
    }
}
