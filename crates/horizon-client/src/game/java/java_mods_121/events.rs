//! What Horizon runs itself, told to the 1.21.1 mods as their loader tells it: a mob's death
//! and drops (NeoForge's LivingDeathEvent and LivingDropsEvent, Fabric's death events), a
//! crafting grid's or a furnace's result taken (ItemCraftedEvent, ItemSmeltedEvent), a ground
//! item picked up (ItemEntityPickupEvent.Post), an animal tamed (AnimalTameEvent). The mods
//! run in their runtime; what they did lands here as every call's changes do.

use super::super::java_mods_120::told;
use super::{BUSY_WAIT, Level121, lock_runtime_for, stack_from_121};
use horizon_client::items::ItemStack;
use horizon_jvm_remote::boot120::Loader;

fn snbt(stack: &ItemStack) -> String {
    super::super::java_mods_120::screens::stack_snbt_121(stack)
}

impl super::super::Game<'_> {
    /// Whether a 1.21.1 runtime runs (on the server).
    pub(in crate::game) fn java121_up(&self) -> bool {
        self.remote.is_none() && super::NAMESPACES.read().unwrap_or_else(|e| e.into_inner()).is_some()
    }

    /// A mob Horizon runs died (`kind` its type, `damage` its damage type, `killer` the player
    /// holding `weapon`): `drops` as the mods leave them.
    #[allow(clippy::too_many_arguments)]
    pub(in crate::game) fn java121_mob_died(
        &mut self,
        kind: &str,
        pos: [f64; 3],
        damage: &str,
        killer: Option<u128>,
        weapon: Option<&ItemStack>,
        drops: &mut Vec<ItemStack>,
    ) {
        if told::listens("livingDrops") {
            let items: Vec<String> = drops.iter().map(super::super::java_mods_120::breaking::stack_to_120).collect();
            let mut json = serde_json::json!({"entity": kind, "at": pos, "damage": damage, "items": items});
            if let Some(killer) = killer {
                json["attacker"] = super::super::java_mods_120::uuid_string(killer).into();
                json["attackerName"] = self.acting_player_name().into();
            }
            let dimension = self.dim.id().to_owned();
            let answer = self.java120_event(&dimension, "livingDrops", &json, &[]);
            if let Some(left) = answer.as_ref().and_then(|a| a.get("items")).and_then(serde_json::Value::as_array) {
                let left: Vec<String> = left.iter().filter_map(|s| s.as_str().map(str::to_owned)).collect();
                *drops = told::changed(&items, &left, std::mem::take(drops));
            }
        }
        if !self.java121_up() {
            return;
        }
        let items: Vec<String> = drops.iter().map(snbt).collect();
        let killer = killer.map(|k| (super::super::java_mods_120::uuid_string(k), self.acting_player_name().to_owned()));
        let weapon = weapon.map(snbt);
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.mob_died_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                pos,
                damage,
                killer.as_ref().map(|(u, n)| (u.as_str(), n.as_str())),
                weapon.as_deref(),
                items.clone(),
            )
        };
        match answer {
            Ok((out, outcome)) => {
                self.apply_java121(&dimension, &outcome);
                if out != items {
                    *drops = out.iter().filter(|s| !s.is_empty()).filter_map(|s| stack_from_121(s)).collect();
                }
            }
            Err(e) => log::warn!("1.21.1 mods: a {kind}'s death: {e}"),
        }
    }

    /// The acting player took `stack`: `kind` "crafted" (with the grid's cells), "smelted" or
    /// "picked" (at `pos`).
    pub(in crate::game) fn java121_player_took(
        &mut self,
        kind: &str,
        player: u128,
        stack: &ItemStack,
        pos: [f64; 3],
        grid: &[Option<ItemStack>],
    ) {
        if told::listens(kind) {
            let grid: Vec<String> = grid.iter().map(|c| c.as_ref().map(snbt).unwrap_or_default()).collect();
            let json = serde_json::json!({
                "player": super::super::java_mods_120::uuid_string(player),
                "name": self.acting_player_name(),
                "stack": snbt(stack),
                "grid": grid,
            });
            let dimension = self.dim.id().to_owned();
            self.java120_event(&dimension, kind, &json, &[]);
        }
        if !self.java121_up() {
            return;
        }
        let uuid = super::super::java_mods_120::uuid_string(player);
        let name = self.acting_player_name().to_owned();
        let grid: Vec<String> = grid.iter().map(|c| c.as_ref().map(snbt).unwrap_or_default()).collect();
        let stack = snbt(stack);
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Ok(mut guard) = super::RUNTIME.try_lock() else {
                return;
            };
            let Some(runtime) = guard.as_mut() else {
                return;
            };
            runtime.player_took_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                (&uuid, &name),
                &stack,
                pos,
                grid,
            )
        };
        match answer {
            Ok(outcome) => self.apply_java121(&dimension, &outcome),
            Err(e) => log::warn!("1.21.1 mods: a player's {kind} take: {e}"),
        }
    }

    /// A player tames an animal Horizon runs: true when a mod cancelled it.
    pub(in crate::game) fn java121_animal_tamed(&mut self, kind: &str, pos: [f64; 3], player: u128) -> bool {
        if told::listens("animalTame") {
            let json = serde_json::json!({
                "entity": kind,
                "at": pos,
                "player": super::super::java_mods_120::uuid_string(player),
                "name": self.acting_player_name(),
            });
            let dimension = self.dim.id().to_owned();
            if self.java120_event(&dimension, "animalTame", &json, &[]).is_some_and(|a| canceled(&a)) {
                return true;
            }
        }
        if !self.java121_up() {
            return false;
        }
        let uuid = super::super::java_mods_120::uuid_string(player);
        let name = self.acting_player_name().to_owned();
        let dimension = self.dim.id().to_owned();
        let answer = {
            let Some(mut guard) = lock_runtime_for(BUSY_WAIT) else {
                return false;
            };
            let Some(runtime) = guard.as_mut() else {
                return false;
            };
            runtime.animal_tamed_in_world(
                &Level121(super::super::java_mods_120::Level(self)),
                &dimension,
                kind,
                pos,
                (&uuid, &name),
            )
        };
        match answer {
            Ok((cancelled, outcome)) => {
                self.apply_java121(&dimension, &outcome);
                cancelled
            }
            Err(e) => {
                log::warn!("1.21.1 mods: taming a {kind}: {e}");
                false
            }
        }
    }
}

// ---- Horizon's events, told as the mods' loader's (NeoEvents121) ----

/// The events Horizon can tell the 1.21.1 mods, by the names `NeoEvents121` knows them.
const EVENTS: &[&str] = &[
    "incomingDamage", "damagePre", "damagePost", "attackEntity", "entityInteract", "rightClickBlock",
    "leftClickBlock", "rightClickItem", "blockPlaced", "cropGrowPre", "cropGrowPost", "bonemeal", "anvilUpdate",
    "explosionStart", "explosionDetonate", "xpChange", "xpDrop", "chat", "loggedOut", "respawn", "wakeUp",
    "changedDimension", "travel", "playerTick", "entityJoin", "finalizeSpawn", "breakSpeed", "harvestCheck",
    "itemToss", "heal", "fall", "jump", "trample", "entityTicks", "chunks",
    "clientClick", "clientButton", "clientScroll", "clientKey",
];

/// Which of [`EVENTS`] some mod listens to, once the runtime said; `None` until then.
static LISTENED: std::sync::RwLock<Option<std::collections::HashSet<&'static str>>> = std::sync::RwLock::new(None);

/// The players whose departure to another dimension a version's mods heard, until they arrive.
static LEFT: std::sync::Mutex<Vec<(String, String)>> = std::sync::Mutex::new(Vec::new());

/// What the mods did in events told with no game at hand (a hit in the middle of a mob's
/// tick): applied at the next tick of their level.
static PENDING: std::sync::Mutex<Vec<(String, horizon_jvm_remote::mirror121::Outcome)>> = std::sync::Mutex::new(Vec::new());

/// The players Horizon runs, by entity id: their UUID, name and dimension, for events told
/// with no game at hand.
static PLAYERS: std::sync::Mutex<Option<std::collections::HashMap<i32, (String, String, String)>>> =
    std::sync::Mutex::new(None);

/// Horizon's mobs here by entity id: their type, where they stand and their health, for events
/// whose hook names only the id (a heal, a trample). Kept while a mod listens to one.
static MOBS: std::sync::Mutex<Option<std::collections::HashMap<u32, (String, [f64; 3], f32)>>> =
    std::sync::Mutex::new(None);

/// Chunks loaded ("new", "load") and unloaded ("unload") since their level's last tick, told
/// to the mods together then.
static CHUNKS: std::sync::Mutex<Vec<(String, i32, i32, &'static str)>> = std::sync::Mutex::new(Vec::new());

/// Chunk `chunk` of `dimension` loaded (`new`: just generated) or unloaded (`load` false),
/// for the mods' chunk events at the next tick.
pub(in crate::game) fn chunk_changed(dimension: &str, chunk: [i32; 2], load: bool, new: bool) {
    if listens_121("chunks") {
        let what = if !load { "unload" } else if new { "new" } else { "load" };
        CHUNKS.lock().unwrap_or_else(|e| e.into_inner()).push((dimension.to_owned(), chunk[0], chunk[1], what));
    }
}

/// Forgets which events have listeners (a runtime started again).
pub(in crate::game) fn forget_listened() {
    *LISTENED.write().unwrap_or_else(|e| e.into_inner()) = None;
}

/// Whether some mod of 1.21.1 or 1.20.1 listens to event `name` (false until their runtimes said).
pub(crate) fn listens(name: &str) -> bool {
    listens_121(name) || told::listens(name)
}

fn listens_121(name: &str) -> bool {
    LISTENED
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()
        .is_some_and(|names| names.contains(name))
}

/// Asks the runtime which events have listeners, once.
pub(in crate::game) fn remember_listened(runtime: &mut horizon_jvm_remote::boot121::Runtime121) -> bool {
    if LISTENED.read().unwrap_or_else(|e| e.into_inner()).is_some() {
        return false;
    }
    match runtime.listened_events(EVENTS) {
        Ok(names) => {
            let set: std::collections::HashSet<&'static str> =
                EVENTS.iter().copied().filter(|e| names.iter().any(|n| n == e)).collect();
            if !set.is_empty() {
                log::info!("1.21.1 mods listen to: {}", set.iter().copied().collect::<Vec<_>>().join(", "));
            }
            *LISTENED.write().unwrap_or_else(|e| e.into_inner()) = Some(set);
        }
        Err(e) => {
            log::warn!("1.21.1 mods: which events they listen to: {e}");
            *LISTENED.write().unwrap_or_else(|e| e.into_inner()) = Some(Default::default());
        }
    }
    true
}

/// Player entity `id` as the mods know them: UUID, name and dimension.
pub(crate) fn known_player(id: i32) -> Option<(String, String, String)> {
    PLAYERS.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|p| p.get(&id).cloned())
}

/// The mods' answer to an event, as JSON: `cancel` and the event's own fields.
pub(crate) type Answer = serde_json::Map<String, serde_json::Value>;

/// Whether an answer cancels.
pub(crate) fn canceled(answer: &Answer) -> bool {
    answer.get("cancel").and_then(serde_json::Value::as_bool).unwrap_or(false)
}

/// A number the mods answered for `key`.
pub(crate) fn number(answer: &Answer, key: &str) -> Option<f64> {
    answer.get(key).and_then(serde_json::Value::as_f64).filter(|n| n.is_finite())
}

pub(in crate::game) fn parse(out: &str) -> Answer {
    match serde_json::from_str::<serde_json::Value>(out) {
        Ok(serde_json::Value::Object(map)) => map,
        _ => Answer::new(),
    }
}

/// No world to read: an event told in the middle of something that holds the world.
struct Unread;

impl horizon_jvm_remote::mirror120::World120 for Unread {
    fn block_state(&self, _: &str, _: i32, _: i32, _: i32) -> Option<String> {
        None
    }
}

/// Event `name` told with no game at hand, in `dimension`: the mods read no blocks, and what
/// their code did lands at the next tick. `None` when no mod listens or the runtime is busy.
pub(in crate::game) fn event_detached(dimension: &str, name: &str, mut json: serde_json::Value) -> Option<Answer> {
    if !listens(name) {
        return None;
    }
    let first = event_detached_121(dimension, name, &json);
    if let Some(answer) = &first {
        told::follow(&mut json, answer);
    }
    both(first, told::detached(&Unread, dimension, name, &json))
}

/// What the 1.21.1 mods answered to an event, and the 1.20.1 ones after them.
fn both(first: Option<Answer>, then: Option<Answer>) -> Option<Answer> {
    match (first, then) {
        (Some(mut all), Some(more)) => {
            told::join(&mut all, more);
            Some(all)
        }
        (first, then) => first.or(then),
    }
}

fn event_detached_121(dimension: &str, name: &str, json: &serde_json::Value) -> Option<Answer> {
    if !listens_121(name) {
        return None;
    }
    let mut guard = super::RUNTIME.try_lock().ok()?;
    let runtime = guard.as_mut()?;
    match runtime.event_in_world(&Unread, dimension, name, &json.to_string()) {
        Ok((out, outcome)) => {
            drop(guard);
            PENDING.lock().unwrap_or_else(|e| e.into_inner()).push((dimension.to_owned(), outcome));
            Some(parse(&out))
        }
        Err(e) => {
            log::warn!("1.21.1 mods: the {name} event: {e}");
            None
        }
    }
}

impl super::super::Game<'_> {
    /// Event `name` told to the 1.21.1 mods as their loader's: `json` what Horizon says of it
    /// (`Event121`'s keys). What their code did lands here; the answer is what they changed.
    /// `None` when no mod listens, on a client, or with the runtime busy past a moment.
    pub(in crate::game) fn java121_event(&mut self, name: &str, json: serde_json::Value) -> Option<Answer> {
        let dimension = self.dim.id().to_owned();
        self.java121_event_in(dimension, name, json)
    }

    /// [`Self::java121_event`] in another level than the one in place (a command runs in the one it names).
    fn java121_event_in(&mut self, dimension: String, name: &str, json: serde_json::Value) -> Option<Answer> {
        self.java_event_to(dimension, name, json, false, &[])
    }

    /// Event `name` told to the 1.21.1 mods (not with `skip_121`) and then to the 1.20.1 ones but the loaders of `skip`.
    fn java_event_to(&mut self, dimension: String, name: &str, mut json: serde_json::Value, skip_121: bool, skip: &[Loader]) -> Option<Answer> {
        if self.remote.is_some() || !listens(name) {
            return None;
        }
        let first = if skip_121 { None } else { self.java121_event_of(&dimension, name, &json) };
        if let Some(answer) = &first {
            told::follow(&mut json, answer);
        }
        both(first, self.java120_event(&dimension, name, &json, skip))
    }

    fn java121_event_of(&mut self, dimension: &str, name: &str, json: &serde_json::Value) -> Option<Answer> {
        if !self.java121_up() || !listens_121(name) {
            return None;
        }
        let answer = {
            let mut guard = lock_runtime_for(BUSY_WAIT)?;
            let runtime = guard.as_mut()?;
            runtime.event_in_world(&Level121(super::super::java_mods_120::Level(self)), dimension, name, &json.to_string())
        };
        match answer {
            Ok((out, outcome)) => {
                self.apply_java121(dimension, &outcome);
                Some(parse(&out))
            }
            Err(e) => {
                log::warn!("1.21.1 mods: the {name} event: {e}");
                None
            }
        }
    }

    /// The acting player as events name them: `player` and `name`.
    pub(in crate::game) fn java121_actor_json(&self, json: &mut serde_json::Value) {
        json["player"] = self.java120_actor().into();
        json["name"] = self.acting_player_name().into();
    }

    /// The players here, remembered for events told with no game at hand, and what such
    /// events' code did, applied. Each tick of the mods' level.
    pub(in crate::game) fn java121_events_tick(&mut self) {
        let dimension = self.dim.id().to_owned();
        {
            let mut players = PLAYERS.lock().unwrap_or_else(|e| e.into_inner());
            let players = players.get_or_insert_with(Default::default);
            if let Some(p) = self.player.as_ref() {
                let owner = self.level.player_uuid.map_or_else(
                    || horizon_protocol::crypto::offline_uuid(super::super::chat::PLAYER_NAME),
                    |[a, b, c, d]| {
                        (u128::from(a as u32) << 96)
                            | (u128::from(b as u32) << 64)
                            | (u128::from(c as u32) << 32)
                            | u128::from(d as u32)
                    },
                );
                players.insert(
                    p.entity_id,
                    (
                        super::super::java_mods_120::uuid_string(owner),
                        super::super::chat::PLAYER_NAME.to_owned(),
                        dimension.clone(),
                    ),
                );
            }
            if let Some(host) = self.lan.as_ref() {
                for g in &host.hub.guests {
                    players.insert(
                        g.entity_id,
                        (super::super::java_mods_120::uuid_string(g.uuid), g.name.clone(), dimension.clone()),
                    );
                }
            }
        }
        // Horizon's mobs by id, for the events whose hooks name only an id.
        if listens("heal") || listens("trample") {
            let map = self
                .mobs
                .iter()
                .map(|m| (m.id, (m.kind.id.clone(), [m.position.x, m.position.y, m.position.z], m.health)))
                .collect();
            *MOBS.lock().unwrap_or_else(|e| e.into_inner()) = Some(map);
        }
        // Behind a feature that takes long all of this waits for the next tick, rather than the game for it: what is
        // queued stays queued.
        if lock_runtime_for(super::TICK_WAIT).is_none() {
            return;
        }
        // The chunks loaded and unloaded here since the last tick, in one call.
        let chunks: Vec<serde_json::Value> = {
            let mut all = CHUNKS.lock().unwrap_or_else(|e| e.into_inner());
            let (here, elsewhere): (Vec<_>, Vec<_>) = all.drain(..).partition(|c| c.0 == dimension);
            *all = elsewhere;
            here.into_iter().map(|(_, x, z, what)| serde_json::json!([x, z, what])).collect()
        };
        if !chunks.is_empty() {
            self.java121_event("chunks", serde_json::json!({"chunks": chunks}));
        }
        // NeoForge's EntityTickEvent for Horizon's mobs, in one call (told after they ticked:
        // a cancel can't stop a tick that happened).
        if listens("entityTicks") && !self.mobs.is_empty() {
            let mobs: Vec<serde_json::Value> = self
                .mobs
                .iter()
                .map(|m| {
                    serde_json::json!({
                        "id": m.id,
                        "entity": m.kind.id,
                        "at": [m.position.x, m.position.y, m.position.z],
                        "health": m.health,
                    })
                })
                .collect();
            self.java121_event("entityTicks", serde_json::json!({"mobs": mobs}));
        }
        // NeoForge's PlayerTickEvent, for each player here.
        if listens("playerTick") {
            let here: Vec<(String, String)> = PLAYERS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .map(|p| p.values().filter(|(_, _, d)| *d == dimension).map(|(u, n, _)| (u.clone(), n.clone())).collect())
                .unwrap_or_default();
            for (uuid, name) in here {
                self.java121_event("playerTick", serde_json::json!({"player": uuid, "name": name}));
            }
        }
        self.java120_told_tick();
        let pending: Vec<_> = {
            let mut pending = PENDING.lock().unwrap_or_else(|e| e.into_inner());
            let (here, elsewhere): (Vec<_>, Vec<_>) = pending.drain(..).partition(|(d, _)| *d == dimension);
            *pending = elsewhere;
            here
        };
        for (dimension, outcome) in pending {
            self.apply_java121(&dimension, &outcome);
        }
    }
}

/// A hit Horizon's damage code runs (`Hurting`), told as NeoForge's damage event `name`
/// ("incomingDamage", "damagePre", "damagePost") with the damage it started with and what it
/// is now. No game is at hand: told detached ([`event_detached`]).
pub(in crate::game) fn hurt_event(
    name: &str,
    hurting: &horizon_client::health::Hurting<'_>,
    attack: &horizon_client::health::Attack,
    original: f32,
    amount: f32,
) -> Option<Answer> {
    use horizon_client::health::Hurting;
    if !listens(name) {
        return None;
    }
    let mob_source;
    let mut mob_fields = Vec::new();
    let (kind, source, pos, player) = match hurting {
        Hurting::Player(id, source) => ("minecraft:player", source, None, Some(*id)),
        Hurting::Mob(mob, damage) => {
            mob_source = horizon_client::health::mob_source(damage, attack);
            mob_fields.push(("health", serde_json::json!(mob.health)));
            mob_fields.push(("id", serde_json::json!(mob.id)));
            if let Some(name) = &mob.custom_name {
                mob_fields.push(("customName", serde_json::json!(name)));
            }
            (mob.kind.id.as_str(), &mob_source, Some([mob.position.x, mob.position.y, mob.position.z]), None)
        }
        Hurting::Dragon(_, source) => ("minecraft:ender_dragon", source, None, None),
        Hurting::ArmorStand(_, source) => ("minecraft:armor_stand", source, None, None),
        Hurting::Entity(_, kind, source) => (*kind, source, None, None),
    };
    let mut json = serde_json::json!({
        "entity": kind,
        "damage": source.damage_type,
        "amount": amount,
        "original": original,
    });
    for (k, v) in mob_fields {
        json[k] = v;
    }
    let mut dimension = super::super::java_mods_120::items::ticking_dimension();
    if let Some(id) = player {
        let (uuid, name, at) = known_player(id)?;
        json["player"] = uuid.into();
        json["name"] = name.into();
        dimension = at;
    }
    if let Some(pos) = pos.or(source.position) {
        json["at"] = serde_json::json!(pos);
    }
    if let Some((uuid, name, _)) = (source.causing != 0).then(|| known_player(source.causing)).flatten() {
        json["attacker"] = uuid.into();
        json["attackerName"] = name.into();
    }
    if dimension.is_empty() {
        return None;
    }
    event_detached(&dimension, name, json)
}

/// `Direction.from3DDataValue`'s normal.
pub(in crate::game) fn face_normal(index: i32) -> [i32; 3] {
    match index {
        0 => [0, -1, 0],
        2 => [0, 0, -1],
        3 => [0, 0, 1],
        4 => [-1, 0, 0],
        5 => [1, 0, 0],
        _ => [0, 1, 0],
    }
}

/// A face's normal as `Direction.get3DDataValue` numbers it: down, up, north, south, west, east.
pub(in crate::game) fn face_index(normal: [i32; 3]) -> i32 {
    match normal {
        [0, -1, 0] => 0,
        [0, 1, 0] => 1,
        [0, 0, -1] => 2,
        [0, 0, 1] => 3,
        [-1, 0, 0] => 4,
        [1, 0, 0] => 5,
        _ => 1,
    }
}

impl super::super::Game<'_> {
    /// A player's click on a block with `stack` in a hand (`off`: the off hand), as NeoForge's
    /// `RightClickBlock`/`LeftClickBlock` (`name`): the mods' answer.
    pub(in crate::game) fn java121_block_click(
        &mut self,
        name: &str,
        pos: [i32; 3],
        face: [i32; 3],
        off: bool,
        stack: Option<&ItemStack>,
    ) -> Option<Answer> {
        if !listens(name) {
            return None;
        }
        // A use of a mod's own block runs in its runtime, events and all (1.20.1's: of its item too); a hit is only this.
        let used = name == "rightClickBlock";
        let skip_121 = used && self.java121_owns(self.world.block(pos[0], pos[1], pos[2]));
        let skip: Vec<Loader> = (used.then(|| self.java120_owner_at(pos)).flatten().into_iter())
            .chain(stack.filter(|_| used).and_then(|s| super::super::java_mods_120::owner(&s.item)))
            .collect();
        let mut json = serde_json::json!({
            "pos": pos,
            "face": face_index(face),
            "hand": if off { "off" } else { "main" },
            "stack": stack.map(snbt).unwrap_or_default(),
        });
        self.java121_actor_json(&mut json);
        let dimension = self.dim.id().to_owned();
        self.java_event_to(dimension, name, json, skip_121, &skip)
    }
}

impl super::super::Game<'_> {
    /// The block state at `pos` by name, as the mods read one.
    pub(in crate::game) fn java121_state_at(&self, pos: [i32; 3]) -> String {
        super::super::java_mods_120::state_name(self.pack.assets.registry, self.world.block(pos[0], pos[1], pos[2]))
    }

    /// An anvil made `update` of what the acting player put in: their `AnvilUpdateEvent`, which makes something else of the
    /// two stacks or stops it. True when a mod stopped it.
    pub(in crate::game) fn java121_anvil_update(&mut self, update: &mut crate::menu::AnvilUpdate) -> bool {
        if !listens("anvilUpdate") {
            return false;
        }
        let mut json = serde_json::json!({
            "left": snbt(&update.left),
            "right": update.right.as_ref().map(snbt).unwrap_or_default(),
            "rename": update.name.clone().unwrap_or_default(),
        });
        self.java121_actor_json(&mut json);
        let Some(answer) = self.java121_event("anvilUpdate", json) else { return false };
        if canceled(&answer) {
            return true;
        }
        let output = answer.get("output").and_then(serde_json::Value::as_str).filter(|s| !s.is_empty());
        if let Some(output) = output.and_then(super::super::java_mods_120::told::stack_from_either) {
            let whole = |key: &str| number(&answer, key).map_or(0, |n| n as i32);
            (update.xp_cost, update.material_cost) = (whole("cost"), whole("materialCost"));
            update.output = Some(output);
        }
        false
    }

    /// Bone meal from `stack` used on `pos` (by the acting player when `by_player`), as
    /// NeoForge's `BonemealEvent`: `Some(successful)` when a mod canceled it.
    pub(in crate::game) fn java121_bonemeal(&mut self, pos: [i32; 3], by_player: bool, stack: &ItemStack) -> Option<bool> {
        if !listens("bonemeal") {
            return None;
        }
        let mut json = serde_json::json!({"pos": pos, "state": self.java121_state_at(pos), "stack": snbt(stack)});
        if by_player {
            self.java121_actor_json(&mut json);
        }
        let answer = self.java121_event("bonemeal", json)?;
        canceled(&answer).then(|| answer.get("successful").and_then(serde_json::Value::as_bool).unwrap_or(false))
    }
}

impl super::super::Game<'_> {
    /// The acting player is about to set `state` at `pos` against `against`, as NeoForge's
    /// `BlockEvent.EntityPlaceEvent`: true when a mod canceled it.
    pub(in crate::game) fn java121_player_placed(
        &mut self,
        pos: horizon_core::position::BlockPos,
        state: horizon_world::registry::BlockStateId,
        against: horizon_world::registry::BlockStateId,
    ) -> bool {
        let registry = self.pack.assets.registry;
        let replaced = self.world.block(pos.x, pos.y, pos.z);
        let mut json = serde_json::json!({
            "pos": [pos.x, pos.y, pos.z],
            "replaced": super::super::java_mods_120::state_name(registry, replaced),
            "state": super::super::java_mods_120::state_name(registry, state),
            "against": super::super::java_mods_120::state_name(registry, against),
        });
        self.java121_actor_json(&mut json);
        self.java121_event("blockPlaced", json).is_some_and(|a| canceled(&a))
    }
}

impl super::super::Game<'_> {
    /// Event `name` about player `player` (`player_name`), with `extra`'s keys.
    pub(in crate::game) fn java121_player_event(
        &mut self,
        name: &str,
        player: u128,
        player_name: &str,
        mut extra: serde_json::Value,
    ) -> Option<Answer> {
        if !listens(name) {
            return None;
        }
        extra["player"] = super::super::java_mods_120::uuid_string(player).into();
        extra["name"] = player_name.into();
        self.java121_event(name, extra)
    }

    /// [`Self::java121_player_event`] of the acting player whose mods may give them another inventory (one for each
    /// dimension): they see all that the player has, and it is then as they left it.
    /// `dimension` is the one the player is in.
    pub(in crate::game) fn java121_whole_player_event(&mut self, dimension: &str, name: &str, mut extra: serde_json::Value) -> Option<Answer> {
        if !listens(name) {
            return None;
        }
        let mut state = self.java121_state_now()?;
        state["dimension"] = dimension.into();
        state["ender"] = super::super::java_mods_120::screens::inventory_json(&self.ender_items).into();
        extra["whole"] = state;
        self.java121_actor_json(&mut extra);
        let answer = self.java121_event_in(dimension.to_owned(), name, extra)?;
        self.java_whole_player_after(&answer, super::stack_from_121);
        Some(answer)
    }

    /// The acting player goes from one dimension to another (`before`: is about to): the mods of every older version
    /// hear it, and may give them another inventory. Whether one refuses.
    pub(in crate::game) fn java_player_travels(&mut self, from: &str, to: &str, before: bool) -> bool {
        use super::super::java_mods_120;
        let (at, name) = if before { (from, "travel") } else { (to, "changedDimension") };
        let uuid = self.java120_actor();
        if before {
            LEFT.lock().unwrap_or_else(|e| e.into_inner()).retain(|(who, _)| *who != uuid);
        }
        // They hear of an arrival only when they heard of the departure: a mod that keeps an inventory at the one and
        // gives another at the other would else take one it never kept (their code was busy, or not up yet). A respawn
        // elsewhere is no journey, in vanilla neither.
        let heard = |of: &str| {
            let mut left = LEFT.lock().unwrap_or_else(|e| e.into_inner());
            let known = left.len();
            left.retain(|(who, whose)| *who != uuid || whose != of);
            left.len() < known
        };
        if before && !listens_121("travel") {
            // Nobody asks about departures: none is missed.
            LEFT.lock().unwrap_or_else(|e| e.into_inner()).push((uuid.clone(), "1.21.1".to_owned()));
        }
        if before || heard("1.21.1") {
            let answer = self.java121_whole_player_event(at, name, serde_json::json!({"from": from, "to": to}));
            if let Some(answer) = answer {
                if canceled(&answer) {
                    return true;
                }
                if before {
                    LEFT.lock().unwrap_or_else(|e| e.into_inner()).push((uuid.clone(), "1.21.1".to_owned()));
                }
            }
        }
        for loader in java_mods_120::loaders() {
            let whose = format!("1.20.1 {loader:?}");
            if !before && !heard(&whose) {
                continue;
            }
            let _route = java_mods_120::route(loader);
            let Some(mut state) = self.java121_state_now() else {
                return false;
            };
            state["dimension"] = at.into();
            state["ender"] = java_mods_120::screens::inventory_json(&self.ender_items).into();
            let who = self.acting_player_name().to_owned();
            let done = {
                let Some(mut guard) = java_mods_120::wait_for_runtime() else {
                    continue;
                };
                let Some(runtime) = guard.as_mut() else {
                    continue;
                };
                runtime.player_travels(&java_mods_120::Level(self), (&uuid, &who), (from, to), before, &state.to_string())
            };
            match done {
                Ok((json, done)) => {
                    self.apply_java120(at, &done.set, &done.block_entities, &done.spawned);
                    let answer = parse(&json);
                    self.java_whole_player_after(&answer, java_mods_120::stack_from_120);
                    if canceled(&answer) {
                        return true;
                    }
                    if before {
                        LEFT.lock().unwrap_or_else(|e| e.into_inner()).push((uuid.clone(), whose));
                    }
                }
                Err(e) => log::warn!("1.20.1 mods: a player's journey: {e}"),
            }
        }
        false
    }

    /// The acting player's slots and mode as mods left them (`slots`: 0 to 35, 36 to 39 the armour from the feet up,
    /// 40 the off hand, e0 to e26 the ender chest).
    fn java_whole_player_after(&mut self, answer: &Answer, read: fn(&str) -> Option<horizon_client::items::ItemStack>) {
        for (at, stack) in answer.get("slots").and_then(serde_json::Value::as_object).into_iter().flatten() {
            let Some(snbt) = stack.as_str() else {
                continue;
            };
            let place = if let Some(at) = at.strip_prefix('e') {
                at.parse::<usize>().ok().and_then(|i| self.ender_items.get_mut(i))
            } else {
                match at.parse::<usize>() {
                    Ok(i @ 0..=35) => self.inventory.get_mut(i),
                    // Horizon keeps the armour from the head down.
                    Ok(i @ 36..=39) => self.armor.get_mut(39 - i),
                    Ok(40) => Some(&mut self.offhand),
                    _ => None,
                }
            };
            let Some(place) = place else {
                continue;
            };
            if snbt.is_empty() {
                *place = None;
            } else if let Some(stack) = read(snbt) {
                *place = Some(stack);
            } else {
                log::warn!("a stack the mods gave a player wasn't read: {snbt}");
            }
        }
        if let Some(mode) = answer.get("mode").and_then(serde_json::Value::as_str) {
            use horizon_client::command::args::GameMode;
            let mode = match mode {
                "creative" => GameMode::Creative,
                "adventure" => GameMode::Adventure,
                "spectator" => GameMode::Spectator,
                _ => GameMode::Survival,
            };
            self.set_game_mode_because(mode, "plugin");
        }
    }

    /// Whether the mods let the player with entity id `id` travel to the level `to`; anything else may.
    pub(in crate::game) fn java121_may_travel(&mut self, id: u32, to: &str) -> bool {
        let conn = self.lan.as_ref().and_then(|host| host.hub.guests.iter().find(|g| g.entity_id as u32 == id).map(|g| (g.conn, g.dimension)));
        let Some((conn, from)) = conn else {
            return true;
        };
        !self.as_guest_here(conn, |g| g.java_player_travels(&from, to, true)).unwrap_or(false)
    }

    /// Where mob `id` stands, if Horizon runs it.
    pub(in crate::game) fn java121_mob_at(&self, id: i32) -> Option<[f64; 3]> {
        self.mobs.iter().find(|m| m.id as i32 == id).map(|m| [m.position.x, m.position.y, m.position.z])
    }

    /// Mob `id`'s health and name, as `Event121` makes its stand-in (keys `prefix`ed: "target").
    pub(in crate::game) fn java121_mob_fields(&self, id: i32, prefix: &str, json: &mut serde_json::Value) {
        let Some(mob) = self.mobs.iter().find(|m| m.id as i32 == id) else {
            return;
        };
        let key = |k: &str| if prefix.is_empty() { k.to_owned() } else { format!("{prefix}{}{}", k[..1].to_uppercase(), &k[1..]) };
        json[key("health")] = mob.health.into();
        json[key("id")] = mob.id.into();
        if let Some(name) = &mob.custom_name {
            json[key("customName")] = name.clone().into();
        }
    }

    /// Event `name` about the acting player and entity `id` of type `kind` (`target`).
    pub(in crate::game) fn java121_target_event(
        &mut self,
        name: &str,
        id: i32,
        kind: &str,
        at: Option<[f64; 3]>,
        mut extra: serde_json::Value,
    ) -> Option<Answer> {
        if !listens(name) {
            return None;
        }
        extra["target"] = kind.into();
        self.java121_mob_fields(id, "target", &mut extra);
        if let Some(at) = at.or_else(|| self.java121_mob_at(id)) {
            extra["targetAt"] = serde_json::json!(at);
        }
        self.java121_actor_json(&mut extra);
        self.java121_event(name, extra)
    }
}

impl super::super::Game<'_> {
    /// The acting player mining `pos` (`state`) with what they hold: NeoForge's
    /// `PlayerEvent.BreakSpeed` ("breakSpeed", `amount` the speed) or `HarvestCheck`
    /// ("harvestCheck", `success` whether it drops).
    pub(in crate::game) fn java121_mining(
        &mut self,
        name: &str,
        pos: [i32; 3],
        state: horizon_world::registry::BlockStateId,
        mut extra: serde_json::Value,
    ) -> Option<Answer> {
        if !listens(name) {
            return None;
        }
        extra["pos"] = serde_json::json!(pos);
        extra["state"] = super::super::java_mods_120::state_name(self.pack.assets.registry, state).into();
        extra["stack"] = self.held().map(snbt).unwrap_or_default().into();
        self.java121_actor_json(&mut extra);
        self.java121_event(name, extra)
    }
}

/// Who mines which block faster than their own game knows: it runs none of the mods' code, and says it is done when the
/// block would be without them.
static FASTER: std::sync::Mutex<Vec<(String, [i32; 3])>> = std::sync::Mutex::new(Vec::new());

/// Player `uuid` mines the block at `pos`, by a mod's word `faster` than without it.
pub(in crate::game) fn mines_faster(uuid: String, pos: [i32; 3], faster: bool) {
    let mut all = FASTER.lock().unwrap_or_else(|e| e.into_inner());
    all.retain(|(who, _)| *who != uuid);
    if faster {
        all.push((uuid, pos));
    }
}

/// Whether the server is to break the block itself once it is done ([`mines_faster`]).
pub(in crate::game) fn breaks_early(uuid: u128, pos: [i32; 3]) -> bool {
    let all = FASTER.lock().unwrap_or_else(|e| e.into_inner());
    !all.is_empty() && all.iter().any(|(who, at)| *at == pos && *who == super::super::java_mods_120::uuid_string(uuid))
}

/// Event `name` about living entity `entity` (`kind` when Horizon knows it; a player it knows
/// by id is told as the player), with `extra`'s keys, told detached: these come from deep in
/// Horizon's movement and health code. `None` without a listener or an entity to name.
pub(crate) fn living_event_detached(
    name: &str,
    entity: u32,
    kind: Option<&str>,
    mut extra: serde_json::Value,
) -> Option<Answer> {
    if !listens(name) {
        return None;
    }
    let mut dimension = super::super::java_mods_120::items::ticking_dimension();
    if let Some((uuid, player, at)) = known_player(entity as i32) {
        extra["entity"] = "minecraft:player".into();
        extra["player"] = uuid.into();
        extra["name"] = player.into();
        dimension = at;
    } else if let Some((mob_kind, at, health)) =
        MOBS.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|m| m.get(&entity).cloned())
    {
        extra["entity"] = mob_kind.into();
        extra["id"] = entity.into();
        extra["at"] = serde_json::json!(at);
        extra["health"] = health.into();
    } else {
        extra["entity"] = kind.filter(|k| *k != "minecraft:player")?.into();
    }
    if dimension.is_empty() {
        return None;
    }
    event_detached(&dimension, name, extra)
}
