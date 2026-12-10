use super::*;

impl Game<'_> {
    /// Finish all useOn handlers, including placement, before entering Item.use.
    pub(in crate::game) fn use_target_then_item(
        &mut self,
        hit: &crate::game::Hit,
    ) -> horizon_client::Result<bool> {
        self.guest_use = Some(crate::game::GuestUse::OnBlock(self.hand));
        let result = self.with_block_use_original(self.hand, |g| {
            let result = g.use_hand(Some(hit));
            if matches!(result, Ok(true)) && !g.use_failed {
                g.finish_block_use(hit.pos, g.hand);
            }
            result
        });
        self.guest_use = None;
        if result? {
            return Ok(true);
        }
        self.use_hand(None)
    }

    pub(in crate::game) fn use_item_fallthrough(
        &mut self,
        stack: &ItemStack,
        on_block: bool,
    ) -> Option<bool> {
        if on_block {
            return None;
        }
        if let Some(answer) = self.right_click_item(self.hand, stack) {
            if answer == mod_api::InteractionResult::SuccessServer {
                self.swing_arm();
            }
            return Some(answer.consumes_action());
        }
        self.use_item_in_hand(stack)
    }

    /// Item.use after the same hand's target passed, or for a server UseItem packet.
    pub(in crate::game) fn right_click_item(
        &mut self,
        hand: Hand,
        stack: &ItemStack,
    ) -> Option<mod_api::InteractionResult> {
        // The 1.21.1 mods' RightClickItem (java_mods_121/events.rs).
        #[cfg(feature = "java-mods-121")]
        if crate::game::java_mods_121::events::listens("rightClickItem") {
            let mut json = serde_json::json!({
                "hand": if matches!(hand, Hand::Off) { "off" } else { "main" },
                "stack": crate::game::java_mods_120::screens::stack_snbt(stack),
            });
            self.java121_actor_json(&mut json);
            if let Some(answer) = self.java121_event("rightClickItem", json)
                && crate::game::java_mods_121::events::canceled(&answer)
            {
                return Some(match answer.get("result").and_then(|r| r.as_str()) {
                    Some("SUCCESS") => mod_api::InteractionResult::Success,
                    Some("CONSUME") | Some("SUCCESS_NO_ITEM_USED") => mod_api::InteractionResult::Consume,
                    Some("FAIL") => mod_api::InteractionResult::Fail,
                    _ => mod_api::InteractionResult::Pass,
                });
            }
        }
        if !mod_api::__private::listened(mod_api::HookId::RightClickItem) {
            return None;
        }
        let pos = self
            .target_position(crate::game::commands::Target::Player)?
            .map(|v| v.floor() as i32);
        let (player, player_entity_id) = self.native_clicker();
        let snapshot = stack.try_into_api().ok()?;
        let click = ItemClick::from(mod_api::__private::built::ItemClick {
            side: if self.remote.is_some() {
                LogicalSide::Client
            } else {
                LogicalSide::Server
            },
            dimension: self.dim.level(),
            pos,
            hand,
            stack: &snapshot,
            player,
            player_entity_id,
        });
        let instant = self.use_duration(stack) <= 0;
        let (mut result, mut canceled) = (mod_api::InteractionResult::Pass, false);
        self.native_right_click_item(&click, &mut result, &mut canceled);
        if canceled && instant && result.consumes_action() {
            self.with_hand(hand, |game| game.apply_after_use_components(stack));
        }
        canceled.then_some(result)
    }
}
