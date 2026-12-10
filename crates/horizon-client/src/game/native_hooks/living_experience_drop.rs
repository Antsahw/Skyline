use super::*;

/// The hook points. Each does nothing in Horizon.
impl Game<'_> {
    /// A dying mob or player `entity` of `kind` is about to drop `original`
    /// points of experience; the vanilla conditions have been checked.
    /// `attacking_player` is the player who last hurt it, if any. Change
    /// `amount` (0 or less drops nothing), or set `cancel` to drop none. A
    /// sculk catalyst that takes the experience does not call this.
    /// Server-side.
    pub(in crate::game) fn native_living_experience_drop(
        &mut self,
        entity: u32,
        kind: &str,
        attacking_player: Option<u128>,
        original: i32,
        amount: &mut i32,
        cancel: &mut bool,
    ) {
        // The 1.21.1 mods' LivingExperienceDropEvent (java_mods_121/events.rs).
        #[cfg(feature = "java-mods-121")]
        if crate::game::java_mods_121::events::listens("xpDrop") {
            let mut json = serde_json::json!({"entity": kind, "amount": *amount});
            json["id"] = entity.into();
            if let Some(at) = self.java121_mob_at(entity as i32) {
                json["at"] = serde_json::json!(at);
                self.java121_mob_fields(entity as i32, "", &mut json);
            }
            if let Some(player) = attacking_player {
                json["player"] = crate::game::java_mods_120::uuid_string(player).into();
                json["name"] = self.acting_player_name().into();
            }
            if let Some(answer) = self.java121_event("xpDrop", json) {
                use crate::game::java_mods_121::events::{canceled, number};
                if canceled(&answer) {
                    *cancel = true;
                    return;
                }
                if let Some(n) = number(&answer, "amount") {
                    *amount = n as i32;
                }
            }
        }
        self.fire_living_experience_drop(entity, kind, attacking_player, original, amount, cancel);
    }
}
