//! What the older versions' mods do to Horizon's players from anywhere in their code (`PlayerWatch12x`): healed, fed,
//! hurt, given an effect, experience or an item, pushed. It waits here for the server's tick.

use super::super::Game;
use horizon_client::effects::EffectInstance;
use horizon_protocol::packets::play::{self, Clientbound as C};
use serde_json::Value;
use std::sync::Mutex;

/// By UUID, the change, and whether its stacks are as 1.21.1 writes them.
static WAITING: Mutex<Vec<(String, String, bool)>> = Mutex::new(Vec::new());

pub(in crate::game) fn changed(player: &str, json: &str, from_121: bool) {
    WAITING.lock().unwrap_or_else(|e| e.into_inner()).push((
        player.to_owned(),
        json.to_owned(),
        from_121,
    ));
}

fn number(json: &Value, key: &str) -> Option<f32> {
    json[key]
        .as_f64()
        .map(|n| n as f32)
        .filter(|n| n.is_finite())
}

fn point(json: &Value) -> Option<[f64; 3]> {
    Some([json[0].as_f64()?, json[1].as_f64()?, json[2].as_f64()?])
}

impl Game<'_> {
    /// Each server tick: those changes, to the players they are of.
    pub(in crate::game) fn tick_java_player_changes(&mut self) {
        let waiting = std::mem::take(&mut *WAITING.lock().unwrap_or_else(|e| e.into_inner()));
        for (player, json, from_121) in waiting {
            #[cfg(feature = "java-mods-121")]
            if let Some(away) = serde_json::from_str::<Value>(&json).ok().and_then(|j| j["camera"].as_bool()) {
                super::super::java_mods_121::view::camera_away(&player, away);
                continue;
            }
            let conn = self.lan.as_ref().and_then(|host| {
                host.hub
                    .guests
                    .iter()
                    .find(|g| super::uuid_string(g.uuid) == player)
                    .map(|g| g.conn)
            });
            let (Some(conn), Ok(json)) = (conn, serde_json::from_str::<Value>(&json)) else {
                continue;
            };
            if let Some(motion) = point(&json["motion"])
                && let Some(guest) = self.hub_host().hub.guest(conn)
            {
                // As vanilla's server tells a client its player's motion: it moves from there by itself.
                guest.send(&C::SetEntityMotion(play::SetEntityMotion {
                    id: guest.entity_id,
                    velocity: motion,
                }));
            }
            #[cfg(feature = "java-mods-121")]
            if let Some(through) = json["through"].as_array() {
                let at: Vec<f64> = through.iter().filter_map(Value::as_f64).collect();
                let open: Vec<[f64; 6]> = (at.chunks_exact(3))
                    .map(|p| [p[0], p[1], p[2], p[0] + 1.0, p[1] + 1.0, p[2] + 1.0])
                    .collect();
                self.java121_let_player(conn, &open);
            }
            #[cfg(feature = "java-mods-121")]
            if let Some(push) = point(&json["push"]) {
                self.java121_push_player(conn, push);
            }
            self.as_guest_in_own_level(conn, |g| g.java_player_change(&json, from_121));
        }
    }

    /// One change to the acting player.
    fn java_player_change(&mut self, json: &Value, from_121: bool) {
        if let Some(amount) = number(json, "hurt") {
            let kind = json["type"].as_str().unwrap_or("minecraft:generic");
            let from = point(&json["from"]);
            // A type of a mod's own is a mob's attack, or generic damage when it came from nowhere.
            let kind = if self.motion.health.damage.id(kind).is_some() {
                kind
            } else if from.is_some() {
                "minecraft:mob_attack"
            } else {
                "minecraft:generic"
            };
            self.combat.projectile_direct = json["by"]
                .as_str()
                .map(|by| horizon_client::text::Text::literal(by.to_owned()));
            self.hurt_player_from(amount, from, kind, Some(None), false);
            self.combat.projectile_direct = None;
        }
        if let Some(player) = self.player.as_mut() {
            let dead = player.health.health() <= 0.0;
            if let Some(by) = number(json, "health").filter(|_| !dead) {
                let now = player.health.health() + by;
                if let Err(e) = player.set_health(now.max(0.0), false) {
                    log::warn!("a mod's change of a player's health: {e}");
                }
            }
            if let Some(now) = number(json, "absorption") {
                let _ = player.set_health(now.max(0.0), true);
            }
            let food = &mut player.health.food;
            if let Some(by) = json["food"].as_i64() {
                food.food = (food.food + by as i32).clamp(0, 20);
            }
            if let Some(by) = number(json, "saturation") {
                food.saturation = (food.saturation + by).clamp(0.0, food.food as f32);
            }
            if let Some(air) = json["air"].as_i64() {
                player.air = air as i32;
            }
        }
        if let [Some(level), Some(progress), Some(to), Some(at)] =
            [0, 1, 2, 3].map(|i| json["xp"][i].as_f64())
        {
            let mine = &mut self.experience;
            // As the mod left it, unless more was picked up meanwhile: then as many levels more or less.
            if mine.level == level as i32 && (mine.progress - progress as f32).abs() < 0.001 {
                mine.level = (to as i32).max(0);
                mine.progress = (at as f32).clamp(0.0, 1.0);
            } else {
                mine.level = (mine.level + to as i32 - level as i32).max(0);
            }
        }
        for id in json["cured"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
        {
            let index = self
                .potions
                .effects
                .list
                .iter()
                .find(|e| horizon_client_core::potions::namespaced(e.id) == id)
                .and_then(|e| e.registry_index);
            if let Some(index) = index {
                self.remove_player_effects(Some(index));
            }
        }
        for effect in json["effects"].as_array().into_iter().flatten() {
            let Some(id) = effect["id"]
                .as_str()
                .and_then(super::super::potions::mob_effect_id)
            else {
                continue;
            };
            let int = |key: &str| effect[key].as_i64().unwrap_or(0) as i32;
            let on = |key: &str| effect[key].as_bool().unwrap_or(true);
            let instance = EffectInstance::new(id, int("duration"), int("amplifier"))
                .with_flags(effect["ambient"].as_bool().unwrap_or(false), on("visible"));
            self.add_player_effect_by(instance, "mod");
        }
        #[cfg(feature = "java-mods-121")]
        let read = |snbt: &str| {
            if from_121 {
                super::super::java_mods_121::stack_from_121(snbt)
            } else {
                super::stack_from_120(snbt)
            }
        };
        #[cfg(not(feature = "java-mods-121"))]
        let read = |snbt: &str| (!from_121).then(|| super::stack_from_120(snbt)).flatten();
        if let Some(stack) = json["give"].as_str().and_then(read) {
            self.give_or_drop(stack);
        }
        if let Some(stack) = json["take"].as_str().and_then(read) {
            let mut left = stack.count;
            for slot in self
                .inventory
                .iter_mut()
                .chain(self.armor.iter_mut())
                .chain(std::iter::once(&mut self.offhand))
            {
                let Some(held) = slot
                    .as_mut()
                    .filter(|held| left > 0 && held.item == stack.item)
                else {
                    continue;
                };
                let some = held.count.min(left);
                held.count -= some;
                left -= some;
                if held.count == 0 {
                    *slot = None;
                }
            }
        }
    }
}
