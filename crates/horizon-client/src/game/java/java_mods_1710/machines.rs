//! What goes between Horizon's blocks and the 1.7.10 mods' beside them, by the runtime's `Machines1710`: redstone both
//! ways, a hopper's items, bone meal; and what their items say of themselves.

use super::super::java_mods_120::redstone;
use super::super::Game;
use super::{LINK, Link, RUNTIME, forge1710, horizon_stack, ints, item_data, lock_interactive, runtime_item};
use horizon_client::items::ItemStack;
use horizon_core::geometry::Direction;
use horizon_core::position::BlockPos;
use horizon_jvm_remote::wire::Value::{I32, Str};
use horizon_world::registry::BlockStateId;
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

const SIDES: [Direction; 6] = [Direction::Down, Direction::Up, Direction::North, Direction::South, Direction::West, Direction::East];

/// What of redstone this game and the runtime told each other.
#[derive(Default)]
struct Wired {
    /// The runtime's process and the level all of it is of.
    of: Option<(u32, i32)>,
    /// Their states that give redstone, and that look for it.
    gives: HashSet<BlockStateId>,
    looks: HashSet<BlockStateId>,
    /// What each block that looks was last told comes from each side.
    told: HashMap<[i32; 3], [u8; 6]>,
    /// The blocks whose redstone is heard of.
    watched: HashSet<[i32; 3]>,
}

static WIRED: Mutex<Option<Wired>> = Mutex::new(None);

/// Faces a hopper found no items behind: the game time to ask again.
static NO_ITEMS: Mutex<Option<HashMap<([i32; 3], u8), i64>>> = Mutex::new(None);

impl Game<'_> {
    /// Every other tick: what Horizon's redstone gives the mods' blocks that look for it, and what theirs give, for the
    /// blocks of theirs around the player (`known`).
    pub(super) fn java1710_redstone(&mut self, runtime: &mut forge1710::Runtime1710, link: &Link, known: &HashMap<[i32; 3], BlockStateId>) {
        let dim = self.java1710_dimension();
        if dim == i32::MIN || self.world.game_time % 2 != 0 {
            return;
        }
        let mut wired = WIRED.lock().unwrap_or_else(|e| e.into_inner());
        let wired = wired.get_or_insert_with(Wired::default);
        let of = Some((runtime.child.id(), dim));
        if wired.of != of {
            if wired.of.is_none_or(|(process, _)| process != runtime.child.id()) {
                let Ok(said) = runtime.call("redstoneBlocks") else {
                    return;
                };
                let kinds: HashMap<&str, u8> = said.split(';').filter_map(|e| e.split_once('=')).filter_map(|(n, f)| Some((n, f.parse().ok()?))).collect();
                let with = |flag: u8| -> HashSet<BlockStateId> {
                    link.to_runtime.iter().filter(|(_, (name, _))| kinds.get(name.as_str()).is_some_and(|f| f & flag != 0)).map(|(s, _)| *s).collect()
                };
                (wired.gives, wired.looks) = (with(1), with(2));
                redstone::add_sources(wired.gives.iter().map(|s| s.0));
            }
            wired.of = of;
            wired.told.clear();
            wired.watched.clear();
            let _ = runtime.call_with("watch", &[Str(String::new())]);
        }
        // To theirs: from each side what the block there gives, or what it is powered with if it carries it.
        let looking: Vec<[i32; 3]> = known.iter().filter(|(_, s)| wired.looks.contains(s)).map(|(p, _)| *p).collect();
        wired.told.retain(|p, _| known.contains_key(p));
        let mut changed = String::new();
        for p in looking {
            if !self.world.loaded(p[0], p[2]) {
                continue;
            }
            let at = BlockPos::new(p[0], p[1], p[2]);
            let now: [u8; 6] = self.with_level(|b, level, ticks| {
                let signals = b.signals(&*level, &*ticks);
                SIDES.map(|d| {
                    let [x, y, z] = d.normal();
                    signals.signal(at.offset(x, y, z), d).clamp(0, 15) as u8
                })
            });
            if wired.told.get(&p).copied().unwrap_or_default() != now {
                wired.told.insert(p, now);
                let hex: String = now.iter().filter_map(|n| char::from_digit(u32::from(*n), 16)).collect();
                changed.push_str(&format!("{},{},{},{hex};", p[0], p[1], p[2]));
            }
        }
        if !changed.is_empty() {
            let _ = runtime.call_with("powers", &[I32(dim), Str(changed)]);
        }
        // From theirs.
        let giving: HashSet<[i32; 3]> = known.iter().filter(|(_, s)| wired.gives.contains(s)).map(|(p, _)| *p).collect();
        let mut heard: Vec<([i32; 3], Option<[u8; 12]>)> = Vec::new();
        if giving != wired.watched {
            heard.extend(wired.watched.iter().filter(|p| !known.contains_key(*p)).map(|p| (*p, None)));
            let list: Vec<String> = giving.iter().map(|p| format!("{},{},{}", p[0], p[1], p[2])).collect();
            if runtime.call_with("watch", &[Str(list.join(";"))]).is_ok() {
                wired.watched = giving;
            }
        } else if !wired.watched.is_empty()
            && let Ok(said) = runtime.call("signals")
        {
            for (at, given) in said.split(';').filter_map(|e| e.split_once('=')) {
                let at: Vec<i32> = at.split(',').filter_map(|n| n.parse().ok()).collect();
                let given: Vec<u8> = given.chars().filter_map(|c| c.to_digit(16)).map(|n| n as u8).collect();
                if let (&[x, y, z], Ok(given)) = (&at[..], <[u8; 12]>::try_from(given)) {
                    heard.push(([x, y, z], Some(given)));
                }
            }
        }
        for (pos, given) in heard {
            if !self.world.loaded(pos[0], pos[2]) {
                continue;
            }
            let state = self.world.block(pos[0], pos[1], pos[2]);
            if redstone::keep(pos, given.map(|g| (state, g))) {
                self.java120_signal_changed(pos);
            }
        }
    }

    /// Whether the block at `pos` is a 1.7.10 mod's.
    fn java1710_block(&self, pos: [i32; 3]) -> bool {
        self.remote.is_none()
            && self.java1710_dimension() != i32::MIN
            && LINK
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .and_then(|l| l.to_runtime.get(&self.world.block(pos[0], pos[1], pos[2])).map(|(n, _)| !n.starts_with("minecraft:")))
                .unwrap_or(false)
    }

    /// Whether a hopper may ask for items behind `face` of the block at `pos`.
    fn java1710_hopper_asks(&self, pos: [i32; 3], face: Direction) -> bool {
        let waits = NO_ITEMS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .and_then(|m| m.get(&(pos, face as u8)).copied())
            // (Another world's clock may be behind.)
            .is_some_and(|until| (1..=40).contains(&(until - self.world.game_time)));
        !waits && self.java1710_block(pos)
    }

    fn java1710_no_items(&self, pos: [i32; 3], face: Direction) {
        let mut all = NO_ITEMS.lock().unwrap_or_else(|e| e.into_inner());
        let all = all.get_or_insert_with(HashMap::new);
        if all.len() > 4096 {
            all.clear();
        }
        all.insert((pos, face as u8), self.world.game_time + 40);
    }

    /// A hopper pushes one item of its slots into the 1.7.10 mod's block at `pos`: as `java120_hopper_insert`.
    pub(in crate::game) fn java1710_hopper_insert(&mut self, pos: [i32; 3], face: Direction, stacks: &[Option<&ItemStack>]) -> Option<Option<usize>> {
        if !self.java1710_hopper_asks(pos, face) {
            return None;
        }
        let slots: Vec<String> = stacks
            .iter()
            .map(|s| s.and_then(|s| runtime_item(&s.item).map(|(n, m)| format!("{n},{},{}", worn(s, m), item_data(s)))).unwrap_or_default())
            .collect();
        let [x, y, z] = ints(pos);
        let said = {
            let mut guard = RUNTIME.try_lock().ok()?;
            guard.as_mut()?.call_with("hopperInsert", &[x, y, z, I32(face as i32), Str(slots.join(";"))])
        };
        match said.ok()?.parse::<i32>() {
            Ok(slot) => Some(usize::try_from(slot).ok()),
            Err(_) => {
                self.java1710_no_items(pos, face);
                None
            }
        }
    }

    /// A hopper pulls one item out of the 1.7.10 mod's block at `pos`: as `java120_hopper_extract`.
    pub(in crate::game) fn java1710_hopper_extract(&mut self, pos: [i32; 3], face: Direction, any_room: bool, partial: &[&ItemStack]) -> Option<Option<ItemStack>> {
        if !self.java1710_hopper_asks(pos, face) {
            return None;
        }
        let partial: Vec<String> =
            partial.iter().filter_map(|s| runtime_item(&s.item).map(|(n, m)| format!("{n},{},{}", worn(s, m), item_data(s)))).collect();
        let [x, y, z] = ints(pos);
        let said = {
            let mut guard = RUNTIME.try_lock().ok()?;
            guard.as_mut()?.call_with("hopperExtract", &[x, y, z, I32(face as i32), I32(i32::from(any_room)), Str(partial.join(";"))])
        }
        .ok()?;
        if said.is_empty() {
            self.java1710_no_items(pos, face);
            return None;
        }
        let parts: Vec<&str> = said.split(',').collect();
        let [name, meta, count, data] = parts[..] else {
            return Some(None);
        };
        let stack = horizon_stack(name, meta.parse().ok()?, count.parse().ok()?, data);
        if stack.is_none() {
            log::warn!("1.7.10 mods: a hopper pulled {said} out of {pos:?}, which Horizon has no item for");
        }
        Some(stack)
    }

    /// Bone meal from `stack` on the 1.7.10 mods' block at `pos`: whether their code took it (one of the stack is used then);
    /// None for a block that is not theirs.
    pub(in crate::game) fn java1710_bonemeal(&mut self, pos: [i32; 3], stack: &mut ItemStack) -> Option<bool> {
        if !self.java1710_block(pos) {
            return None;
        }
        let state = self.world.block(pos[0], pos[1], pos[2]);
        let taken = {
            let mut guard = lock_interactive()?;
            let runtime = guard.as_mut()?;
            let link = LINK.lock().unwrap_or_else(|e| e.into_inner());
            let link = link.as_ref()?;
            // What a tree may grow through, as Horizon has it.
            for y in [0, 7] {
                for (x, z) in [(0, 0), (-5, 0), (5, 0), (0, -5), (0, 5), (-5, -5), (5, 5), (-5, 5), (5, -5)] {
                    self.java1710_ground(runtime, link, [pos[0] + x, pos[1] + y, pos[2] + z]);
                }
            }
            let [x, y, z] = ints(pos);
            Self::java1710_put_unknown(runtime, link, pos, state);
            runtime.call_with("bonemeal", &[x, y, z]).ok()? == "true"
        };
        if taken {
            stack.count = stack.count.saturating_sub(1);
        }
        Some(taken)
    }

    /// The runtime's overworld has Horizon's hour and weather (crops, solar panels).
    pub(super) fn java1710_sky(&mut self, runtime: &mut forge1710::Runtime1710) {
        if self.java1710_dimension() == 0 {
            let (time, weather) = self.java12x_sky();
            let _ = runtime.call_with("sky", &[I32(time.rem_euclid(24_000 * 8) as i32), I32(weather & 1), I32(weather >> 1)]);
        }
    }
}

/// A stack's metadata: how worn it is, for one that wears.
fn worn(stack: &ItemStack, meta: i32) -> i32 {
    if stack.damage > 0 { stack.damage as i32 } else { meta }
}

/// Whether the 1.7.10 mods answer for the item `id`.
pub(in crate::game) fn owns_item(id: &str) -> bool {
    !id.starts_with("minecraft:") && runtime_item(id).is_some_and(|(n, _)| !n.starts_with("minecraft:"))
}

/// Whether the runtime is up.
pub(in crate::game) fn up() -> bool {
    RUNTIME.try_lock().map_or(true, |r| r.is_some())
}

/// What a 1.7.10 mod's item adds to its tooltip (`{id, Count, tag}`, as `stack_to_120` writes it): its own lines, and
/// those mods add to any item's, as JSON components.
pub(in crate::game) fn tooltip(stack: &str, flags: u8) -> Option<(serde_json::Value, serde_json::Value)> {
    use horizon_core::nbt::Tag;
    let (Tag::Compound(tag), _) = horizon_core::nbt::parse_snbt(stack).ok()? else {
        return None;
    };
    let text = |tag: Option<&Tag>| match tag {
        Some(Tag::String(s)) => s.to_string_lossy(),
        _ => String::new(),
    };
    let (name, mut meta) = runtime_item(&text(tag.get(&"id".into())))?;
    let count = match tag.get(&"Count".into()) {
        Some(Tag::Byte(n)) => i32::from(*n),
        _ => 1,
    };
    let mut data = String::new();
    if let Some(Tag::Compound(own)) = tag.get(&"tag".into()) {
        data = text(own.get(&super::ITEM_DATA.into()));
        if let Some(Tag::Int(damage)) = own.get(&"Damage".into()) {
            meta = *damage;
        }
    }
    let said = {
        let mut guard = lock_interactive()?;
        guard.as_mut()?.call_with("tooltip", &[Str(name), I32(meta), I32(count), Str(data), I32(i32::from(flags))])
    };
    let said = said.map_err(|e| log::warn!("1.7.10 mods: a tooltip failed: {e}")).ok()?;
    let (own, added) = said.split_once("\u{1}\n")?;
    // (Grey where a line has no colour of its own, as the game draws the lines under a name.)
    let lines = |text: &str| -> serde_json::Value { text.lines().map(|l| serde_json::json!({"text": l, "color": "gray"})).collect() };
    Some((lines(own), lines(added)))
}
