//! The 1.7.10 mods' commands (LOTR's `/alignment`): in every player's command tree beside Horizon's own, each a name
//! and the rest of the line (1.7.10's commands say nothing of their arguments), run by the mod's code as the player.
use super::{forge1710, lock_interactive, note};
use crate::game::java_mods_120::commands::{horizons, merged};
use horizon_jvm_remote::wire::Value::{I32, Str};
use std::sync::Mutex;

/// The mods' commands that are not Horizon's, once their runtime has said them (none: not asked yet).
static NAMES: Mutex<Option<Vec<String>>> = Mutex::new(None);

/// The hub's key for a command tree with the 1.7.10 mods' commands merged in.
const KEY_1710: u64 = (1 << 63) | (1 << 60);

fn tree(names: &[String]) -> serde_json::Value {
    let children: serde_json::Map<_, _> = names
        .iter()
        .map(|name| {
            let rest = serde_json::json!({
                "type": "argument", "parser": "brigadier:string", "properties": {"type": "greedy"}, "executable": true,
            });
            (name.clone(), serde_json::json!({"type": "literal", "executable": true, "children": {"args": rest}}))
        })
        .collect();
    serde_json::json!({"type": "root", "children": children})
}

impl super::super::Game<'_> {
    /// The mods' commands into the players' command trees: once, and again when the hub's tree is set anew.
    pub(super) fn java1710_commands(&mut self, runtime: &mut forge1710::Runtime1710) {
        let mut names = NAMES.lock().unwrap_or_else(|e| e.into_inner());
        let names = names.get_or_insert_with(|| {
            let said = runtime.call("commands").unwrap_or_default();
            let names: Vec<String> = said.split(';').filter(|n| !n.is_empty() && !horizons(n)).map(str::to_string).collect();
            note(&format!("their commands: /{}", names.join(", /")));
            names
        });
        if names.is_empty() {
            return;
        }
        if let Some(host) = self.lan.as_mut()
            && host.hub.mod_commands_key() != Some(KEY_1710)
            && let Some(tree) = merged(host.hub.mod_commands(), &tree(names))
        {
            host.hub.set_mod_commands(KEY_1710, tree);
        }
    }

    /// `line` (no slash) from `conn`'s player, when a 1.7.10 mod owns the command: run there as them, at their permission.
    /// What it says comes with the rest of what their code says to the player.
    pub(in crate::game) fn guest_java1710_command(&mut self, conn: u32, line: &str) -> bool {
        let name = line.split_whitespace().next().unwrap_or_default();
        if !NAMES.lock().unwrap_or_else(|e| e.into_inner()).as_ref().is_some_and(|names| names.iter().any(|n| n == name)) {
            return false;
        }
        let Some(permission) = self.hub_host().hub.guest(conn).filter(|g| g.placed).map(|g| i32::from(g.permission)) else {
            return false;
        };
        self.as_guest(conn, |g| {
            let mut guard = lock_interactive()?;
            let runtime = guard.as_mut()?;
            g.java1710_sync_in(runtime);
            if let Err(e) = runtime.call_with("command", &[Str(line.into()), I32(permission)]) {
                log::warn!("1.7.10 mods: /{line} failed: {e}");
            }
            g.java1710_sync_out(runtime);
            Some(())
        });
        true
    }
}
