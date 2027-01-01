//! Horizon's world for 1.20.1 mods' code (docs/java-bridge-120.md, phase 3): what Horizon asks
//! the 1.20.1 runtime to do in its world (a right-click on a block), and what the runtime asks
//! back while doing it. platform120's `Mirror120` is the other side: the mods' code runs on a
//! 1.20.1 server level whose blocks are Horizon's ([`World120::block_state`]), and what it sets
//! comes back as [`SetBlock`]s for Horizon to apply when the call returns.
//!
//! Block states cross as their names (`farmersdelight:stove[facing=north,lit=false]`): Horizon's
//! names going in (26.3's), 1.20.1's coming back. A property one side lacks is dropped on the way.

use crate::boot120::Runtime120;
use crate::child::Log;
use crate::peer::{Handler, Peer};
use crate::wire::Value;

/// What the 1.20.1 runtime reads of Horizon's world.
/// [`World120::changed`]'s answer.
#[derive(Default, Debug)]
pub struct Changed {
    /// The numbers to ask from the next time: the blocks', the block entities'.
    pub now: [i64; 2],
    pub chunks: Vec<[i32; 2]>,
    /// Block entities last written by the mods' own calls.
    pub ours: Vec<[i32; 3]>,
    /// Those written by anything else.
    pub others: Vec<[i32; 3]>,
}

/// SNBT as Minecraft before 1.21.5 reads it: in a quoted string only the quote and the backslash are escaped, where
/// Horizon's writes a line break as `\n`.
pub fn old_snbt(text: String) -> String {
    if !text.contains('\\') {
        return text;
    }
    let mut out = String::with_capacity(text.len());
    let mut chars = text.chars();
    while let Some(c) = chars.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        let hex = |chars: &mut std::str::Chars<'_>, n: usize| {
            let digits: String = chars.by_ref().take(n).collect();
            u32::from_str_radix(&digits, 16).ok().and_then(char::from_u32).unwrap_or('\u{fffd}')
        };
        match chars.next() {
            Some('n') => out.push('\n'),
            Some('t') => out.push('\t'),
            Some('r') => out.push('\r'),
            Some('b') => out.push('\u{8}'),
            Some('f') => out.push('\u{c}'),
            Some('s') => out.push(' '),
            Some('x') => out.push(hex(&mut chars, 2)),
            Some('u') => out.push(hex(&mut chars, 4)),
            Some(other) => out.extend(['\\', other]),
            None => out.push('\\'),
        }
    }
    out
}

pub trait World120 {
    /// The block state at a position of `dimension` (`minecraft:overworld`), by name; `None`
    /// where Horizon has no chunk loaded (read as air).
    fn block_state(&self, dimension: &str, x: i32, y: i32, z: i32) -> Option<String>;

    /// The block state's number, the same for the same [`Self::block_state`]; `None` where it isn't told.
    fn state_number(&self, _dimension: &str, _x: i32, _y: i32, _z: i32) -> Option<u32> {
        None
    }
    /// The numbers of a whole section, from its lowest corner by y, z and x, in one pass; false where it isn't read so.
    fn section_numbers(&self, _dimension: &str, _corner: [i32; 3], _out: &mut [u32; 4096]) -> bool {
        false
    }

    /// What changed in `dimension` since the numbers of an earlier answer: of `chunks`, those whose blocks did, and the
    /// block entities. `None` where that isn't known (land being generated): nothing is to be kept.
    fn changed(&self, _dimension: &str, _since: [i64; 2], _chunks: &[[i32; 2]]) -> Option<Changed> {
        None
    }

    /// The block entity at a position as vanilla saves it (`saveWithFullMetadata`: with `id`
    /// and the position), in SNBT; `None` where there is none. A 1.20.1 mod's own block
    /// entity is Horizon's opaque NBT (`BlockEntity::Mod`), so a cooking pot's items and
    /// progress come back as the mod wrote them.
    fn block_entity(&self, _dimension: &str, _x: i32, _y: i32, _z: i32) -> Option<String> {
        None
    }

    /// The folder of what the mods keep in the world that is open (`openWorldData`'s): asked as a mod's block entity
    /// loads, which may look in it, so that it is open before. `None`: nothing to open (a chunk being generated).
    fn mods_data(&self) -> Option<String> {
        None
    }

    /// The open world's seed: mods ask a level for it, and for the noises it makes.
    fn world_seed(&self) -> Option<i64> {
        None
    }

    /// A heightmap's height at a column (`MOTION_BLOCKING`, ...): the y above its top block;
    /// `None` where Horizon doesn't say (the level's bottom, to the mods).
    fn height(&self, _dimension: &str, _heightmap: &str, _x: i32, _z: i32) -> Option<i32> {
        None
    }

    /// A chunk's heightmap whole, its 256 columns by z, then x.
    fn heights(&self, dimension: &str, heightmap: &str, chunk: [i32; 2]) -> Option<Vec<i32>> {
        (0..256)
            .map(|i| self.height(dimension, heightmap, (chunk[0] << 4) + (i & 15), (chunk[1] << 4) + (i >> 4)))
            .collect()
    }

    /// The bare terrain's height at a column anywhere in the level being generated.
    fn base_height(&self, _dimension: &str, _heightmap: &str, _x: i32, _z: i32) -> Option<i32> {
        None
    }

    /// The structures with a piece at a position (`StructureManager.getStructureWithPieceAt`), by id.
    fn structures_at(&self, _dimension: &str, _pos: [i32; 3]) -> Vec<String> {
        Vec::new()
    }

    /// Whether the structure being started may stand in the biome at its position.
    fn takes_biome(&self, _pos: [i32; 3]) -> bool {
        true
    }

    /// A sound the mods' code played (`ServerLevel.playSeededSound`): its event's name, where,
    /// its source (`SoundSource` ordinal: blocks 4, hostile 5, neutral 6...), volume and pitch.
    /// Horizon plays it for the players near.
    fn play_sound(&self, _sound: &PlayedSound) {}

    /// Particles the mods' code sent its players (`ServerLevel.sendParticles`); Horizon sends
    /// them to the players near.
    fn send_particles(&self, _particles: &SentParticles) {}

    /// A vanilla mob the mods' code added to a level (`Level.addFreshEntity`: the cow a sheared
    /// moobloom becomes), as 1.20.1 saves it (SNBT, with `id`). It is Horizon's to keep.
    fn spawn_entity(&self, _dimension: &str, _snbt: &str) {}

    /// Horizon's mobs and dropped items in a box, for the mods' code that looks (`entities_in`
    /// with stacks as 1.20.1 saves them).
    fn entities_in_120(&self, _dimension: &str, _bounds: [f64; 6]) -> Vec<NearEntity> {
        Vec::new()
    }

    /// What the mods' code did to one of those (took the item, hurt the mob); stacks as 1.20.1 saves them.
    fn entity_changed(&self, _dimension: &str, _change: crate::mirror121::EntityChange) {}

    /// The mods' code moved a player this far (a belt).
    fn player_carried(&self, _player: &str, _by: [f64; 3]) {}

    /// The mods' code did something to a player (`PlayerWatch12x`'s JSON); stacks as 1.20.1 saves them, or 1.21.1
    /// (`from_121`).
    fn player_changed(&self, _player: &str, _json: &str, _from_121: bool) {}

    /// The cracks a machine makes in a block (`ServerLevel.destroyBlockProgress`): who breaks it, how far (0 to 9, else none).
    fn block_cracks(&self, _dimension: &str, _by: i32, _pos: [i32; 3], _progress: i32) {}

    /// Whether each of these chunks (x, z each) is loaded.
    fn chunks_loaded(&self, _dimension: &str, chunks: &[i32]) -> Vec<i32> {
        vec![1; chunks.len() / 2]
    }

    /// Whether entities tick in each of these chunks (x, z each; `ServerLevel.isPositionEntityTicking`).
    fn entities_tick(&self, _dimension: &str, chunks: &[i32]) -> Vec<i32> {
        vec![1; chunks.len() / 2]
    }

    /// A mod keeps the chunk loaded, or lets go of it (`ServerLevel.setChunkForced`).
    fn force_chunk(&self, _dimension: &str, _chunk: [i32; 2], _on: bool) {}

    /// A message the mods' code sent a player (`ServerPlayer.sendSystemMessage`: a command's
    /// answer, a mod's notice): the player's id (`UUID.toString()`), the message as 1.20.1's
    /// JSON text, and whether it goes over the hotbar rather than in chat.
    fn tell(&self, _player: &str, _json: &str, _overlay: bool) {}

    /// The light at a position, as sky << 4 | block; `None` where Horizon doesn't say (full
    /// sky light, as an unloaded chunk reads).
    fn light(&self, _dimension: &str, _x: i32, _y: i32, _z: i32) -> Option<u8> {
        None
    }
    /// The biome at a position, by id; `None` where Horizon doesn't say (plains, to the mods).
    fn biome(&self, _dimension: &str, _x: i32, _y: i32, _z: i32) -> Option<String> {
        None
    }
    /// Horizon's own entities (mobs, dropped items) in a box (min x, y, z, max x, y, z), for a
    /// mod's code that looks for them; none where Horizon doesn't say.
    fn entities_in(&self, _dimension: &str, _bounds: [f64; 6]) -> Vec<NearEntity> {
        Vec::new()
    }
}

/// One of Horizon's entities as a mod's code finds it: its id, type, place, health and, for a
/// dropped item, its stack (SNBT as 1.21.1 reads it; empty otherwise).
#[derive(Clone, Debug, PartialEq)]
pub struct NearEntity {
    pub id: i32,
    pub kind: String,
    pub pos: [f64; 3],
    pub health: f32,
    pub stack: String,
}

/// A 16x16x16 section's states (`at` is its lowest corner): the different ones, and which of them each block is (two bytes
/// each, low first; x fastest, then z, then y). A feature that looks through a chunk asks for thousands of blocks, and one
/// answer of them costs little more than one of 64.
pub(crate) fn section(at: [i32; 3], mut state: impl FnMut(i32, i32, i32) -> String) -> Vec<Value> {
    let mut palette: Vec<String> = Vec::new();
    let mut known: std::collections::HashMap<String, u16> = std::collections::HashMap::new();
    let mut blocks = Vec::with_capacity(8192);
    let mut last = 0u16;
    for i in 0..4096 {
        let name = state(at[0] + (i & 15), at[1] + (i >> 8), at[2] + (i >> 4 & 15));
        // Most blocks are the one before.
        if palette.get(usize::from(last)) != Some(&name) {
            last = match known.get(&name) {
                Some(index) => *index,
                None => {
                    let index = palette.len() as u16;
                    known.insert(name.clone(), index);
                    palette.push(name);
                    index
                }
            };
        }
        blocks.extend_from_slice(&last.to_le_bytes());
    }
    vec![Value::Strs(palette), Value::Bytes(blocks)]
}

/// [`section`] of a world that numbers its states: each number is named once, and the rest are only compared. One without a
/// number (outside what is loaded) goes by its name.
pub(crate) fn section_numbered(
    at: [i32; 3],
    number: impl Fn(i32, i32, i32) -> Option<u32>,
    name: impl Fn(i32, i32, i32) -> String,
) -> Vec<Value> {
    let mut palette: Vec<String> = Vec::new();
    let mut numbers: std::collections::HashMap<Option<u32>, u16> = std::collections::HashMap::new();
    let mut blocks = Vec::with_capacity(8192);
    // The number before and its place in the palette: most blocks are the one before.
    let mut last: Option<(u32, u16)> = None;
    for i in 0..4096 {
        let [x, y, z] = [at[0] + (i & 15), at[1] + (i >> 8), at[2] + (i >> 4 & 15)];
        let of = number(x, y, z);
        let index = match (of, last) {
            (Some(n), Some((before, index))) if n == before => index,
            _ => match of.and_then(|_| numbers.get(&of).copied()) {
                Some(index) => index,
                None => {
                    let name = name(x, y, z);
                    let index = palette.iter().position(|p| *p == name).unwrap_or_else(|| {
                        palette.push(name);
                        palette.len() - 1
                    }) as u16;
                    if of.is_some() {
                        numbers.insert(of, index);
                    }
                    index
                }
            },
        };
        last = of.map(|n| (n, index));
        blocks.extend_from_slice(&index.to_le_bytes());
    }
    vec![Value::Strs(palette), Value::Bytes(blocks)]
}

/// The chunks Horizon's generator is decorating, for a mod's feature placed in them
/// ([`Runtime120::place_feature`]). Unlike [`World120`], what the feature sets goes in at once:
/// the feature reads its own blocks and the heightmaps over them as it goes.
pub trait Region120 {
    /// The state at a position, by 26.3's name; `None` outside the region (air, to the mods).
    fn block_state(&mut self, x: i32, y: i32, z: i32) -> Option<String>;
    fn height(&mut self, heightmap: &str, x: i32, z: i32) -> Option<i32>;
    /// The bare terrain's height at a column anywhere in the level being generated.
    fn base_height(&mut self, _dimension: &str, _heightmap: &str, _x: i32, _z: i32) -> Option<i32> {
        None
    }
    /// Whether the structure being started may stand in the biome at its position.
    fn takes_biome(&mut self, _pos: [i32; 3]) -> bool {
        true
    }
    fn biome(&mut self, x: i32, y: i32, z: i32) -> Option<String>;
    /// Sets a state the mod set, by 1.20.1's name.
    fn set_block(&mut self, pos: [i32; 3], state: &str);
    /// Keeps a block entity the mod made, as 1.20.1 saves it (SNBT).
    fn set_block_entity(&mut self, pos: [i32; 3], snbt: &str);
}

/// One quad of a block drawn by its mod's code ([`Runtime120::render_block`]).
#[derive(Clone, Debug, PartialEq)]
pub struct CodeQuad {
    /// Its sprite (`wiredredstone:block/red_alloy_wire`).
    pub sprite: String,
    /// Per corner: x, y, z in the block (0..1), u, v in the sprite (0..1).
    pub corners: [[f32; 5]; 4],
    /// Per corner: ARGB, the mod's tint included.
    pub colors: [u32; 4],
}

/// One of the mods' own entities, as it stands after a tick ([`Runtime120::tick_entities`]).
#[derive(Clone, Debug, PartialEq)]
pub struct ModEntity {
    /// Its id, in the runtime's own range (`Entities120.FIRST_ID` and up).
    pub id: i32,
    /// Its type (`friendsandfoes:moobloom`).
    pub kind: String,
    pub pos: [f64; 3],
    /// Yaw, pitch, head yaw, body yaw, in degrees.
    pub rot: [f32; 4],
    /// Its box's width and height.
    pub size: [f32; 2],
    /// Its health; `None` for one that has none.
    pub health: Option<f32>,
    /// Its type's mob category (`creature`, `monster`, ...).
    pub category: String,
    /// A mob (`Mob`), which the mob caps count unless it is persistent.
    pub is_mob: bool,
    /// A mob that never despawns (named, holding what it picked up...).
    pub persistent: bool,
}

/// A sound the mods' code played ([`World120::play_sound`]).
#[derive(Clone, Debug, PartialEq)]
pub struct PlayedSound {
    pub dimension: String,
    pub pos: [f64; 3],
    /// The sound event's name (`farmersdelight:block.cooking_pot.boil`).
    pub sound: String,
    /// `SoundSource`'s ordinal (the same order as 26.3's).
    pub source: i32,
    pub volume: f32,
    pub pitch: f32,
}

/// Particles the mods' code sent ([`World120::send_particles`]), as the packet carries them.
#[derive(Clone, Debug, PartialEq)]
pub struct SentParticles {
    pub dimension: String,
    /// Vanilla's string of them: the type, then its parameters (`minecraft:block
    /// minecraft:stone`, `minecraft:dust 1.0 0.0 0.0 1.0`).
    pub options: String,
    pub pos: [f64; 3],
    pub count: i32,
    pub spread: [f64; 3],
    pub speed: f64,
}

/// A player of Horizon's in a level, for its mobs to see ([`Runtime120::tick_entities`]).
#[derive(Clone, Debug, PartialEq)]
pub struct PlayerHere {
    pub uuid: String,
    pub name: String,
    pub pos: [f64; 3],
    /// The keys they hold: `ServerboundPlayerInputPacket`'s flags (forward 1, backward 2, left 4, right 8,
    /// jump 16, shift 32).
    pub input: u8,
}

/// One of the mods' mobs a natural spawn made ([`Runtime120::spawn_natural`]).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct NaturalSpawn {
    /// Its box's width and height.
    pub size: [f32; 2],
    /// `Mob.getMaxSpawnClusterSize`: how many of a group may spawn around one start.
    pub max_cluster: u32,
}

/// What a tick of the mods' entities did, and where they are after.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct EntitiesTicked {
    pub entities: Vec<ModEntity>,
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
    /// The players on the mods' entities, by UUID, after their tick.
    pub riding: Vec<(String, crate::riding::Riding)>,
    /// What of the mods' entities players bump into and stand on.
    pub solids: Vec<crate::riding::Solid>,
}

/// Where a mod's placed feature goes ([`Runtime120::place_feature`]): what seeds vanilla's
/// random for it in `applyBiomeDecoration`, and its origin.
#[derive(Clone, Debug, PartialEq)]
pub struct PlaceFeature {
    pub dimension: String,
    pub feature: String,
    pub world_seed: i64,
    pub chunk: [i32; 2],
    pub index: i32,
    pub step: i32,
    pub origin: [i32; 3],
    /// The region's own number, which of its placements this is, and the sections written since the first (x, y, z and the
    /// placement they were last written after): `horizon_world`'s `ForeignPlacement`. 0: nothing is kept for the next.
    pub region: i64,
    pub call: i32,
    pub changed: Vec<i32>,
}

/// A mod's structure's start the runtime keeps ([`Runtime120::structure_start`]).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StructureStart120 {
    pub handle: i64,
    /// `GenerationStub.position`: where the start's biome is checked.
    pub position: [i32; 3],
    /// Each piece's box: min x, y, z, max x, y, z.
    pub boxes: Vec<[i32; 6]>,
}

/// A block the mods' code set, for Horizon to apply.
#[derive(Clone, Debug, PartialEq)]
pub struct SetBlock {
    pub dimension: String,
    pub pos: [i32; 3],
    /// 1.20.1's name of the state.
    pub state: String,
    /// Level.setBlock's flags (1 neighbours, 2 clients, ...).
    pub flags: i32,
}

/// An item (or experience) the mods' code dropped into the world, for Horizon to spawn.
#[derive(Clone, Debug, PartialEq)]
pub struct SpawnItem {
    pub dimension: String,
    /// Where it was dropped, in world coordinates.
    pub pos: [f64; 3],
    /// Its motion when dropped (`Entity.getDeltaMovement`), blocks per tick.
    pub motion: [f64; 3],
    /// The stack as 1.20.1 saves it (`ItemStack.save`), in SNBT: `{id,Count,tag}`. Horizon
    /// reads it with vanilla's own fixes from 1.20.1's data version to its own, so what a mod
    /// put on the stack (an enchantment, a name) arrives with it.
    pub snbt: String,
    /// Experience instead of an item (an `ExperienceOrb` of this value; `snbt` is then empty).
    pub experience: u32,
}

/// A block entity the mods' code changed, as it saved it, for Horizon to keep.
#[derive(Clone, Debug, PartialEq)]
pub struct SetBlockEntity {
    pub dimension: String,
    pub pos: [i32; 3],
    /// `saveWithFullMetadata` in SNBT, with `id` naming the type.
    pub snbt: String,
}

/// A player's right-click on a block, as vanilla's ServerPlayerGameMode.useItemOn gets it.
#[derive(Clone, Debug)]
pub struct UseBlock {
    pub uuid: String,
    pub name: String,
    pub dimension: String,
    pub pos: [i32; 3],
    /// The face hit, as Direction's 3D data value (0 down, 1 up, 2 north, 3 south, 4 west, 5 east).
    pub face: u8,
    /// Where the ray hit, in world coordinates. The mirror player's eyes are put there, so
    /// vanilla's reach check passes (Horizon checked reach already).
    pub hit: [f64; 3],
    /// 0 main hand, 1 off hand.
    pub hand: u8,
    /// The held item's id (`minecraft:flint_and_steel`), "" for none.
    pub item: String,
    pub count: i32,
    pub damage: i32,
    pub creative: bool,
    /// Where the player's feet are, and which way they look (yaw, pitch, in degrees as
    /// Minecraft counts them). A block placed faces the way they look, and is placed only
    /// where they don't stand. `None`: the mirror player's eyes go to `hit`, looking south.
    pub stance: Option<Stance>,
}

/// Where a player stands and looks.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Stance {
    pub feet: [f64; 3],
    pub yaw: f32,
    pub pitch: f32,
    /// Shift is held: a held item's use may differ (a backpack places only then).
    pub sneaking: bool,
}

fn stance_values(stance: Option<Stance>) -> [Value; 5] {
    match stance {
        Some(s) => [
            Value::F64(s.feet[0]),
            Value::F64(s.feet[1]),
            Value::F64(s.feet[2]),
            Value::F64(f64::from(s.yaw)),
            Value::F64(f64::from(s.pitch)),
        ],
        None => [
            Value::F64(f64::NAN),
            Value::F64(f64::NAN),
            Value::F64(f64::NAN),
            Value::F64(f64::NAN),
            Value::F64(f64::NAN),
        ],
    }
}

/// What [`Runtime120::packet_probe`] saw.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PacketProbe {
    pub client_got: Option<i32>,
    pub server_got: Option<i32>,
    pub can_send_down: bool,
    pub can_send_up: bool,
}

static TICKS_ASKED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Whether a mod's block asked for a tick (`scheduleTick`) since this was last asked, or a block
/// entity waits to be told: the next
/// [`Runtime120::server_tick`] is due even when no mod listens to ticks.
pub fn take_ticks_asked() -> bool {
    TICKS_ASKED.swap(false, std::sync::atomic::Ordering::Relaxed) || !left().is_empty()
}

/// What a server tick's events did ([`Runtime120::server_tick`]).
#[derive(Clone, Debug, PartialEq, Default)]
pub struct ServerTicked {
    /// Some mod listens to ticks (Fabric's `ServerTickEvents`).
    pub listening: bool,
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
}

/// A right-click with an item at nothing ([`Runtime120::use_item`]).
#[derive(Clone, Debug)]
pub struct UseItem {
    pub uuid: String,
    pub name: String,
    pub dimension: String,
    pub off_hand: bool,
    /// The held item as 1.20.1 item NBT.
    pub held: String,
    pub creative: bool,
    pub stance: Option<Stance>,
}

/// A player's attack on, or use of, one of the mods' own entities
/// ([`Runtime120::entity_action`]).
#[derive(Clone, Debug)]
pub struct EntityAction {
    pub uuid: String,
    pub name: String,
    pub dimension: String,
    /// The entity's id (the mods' range, `Entities120.FIRST_ID` and up).
    pub id: i32,
    /// An attack (left click); else a use (right click).
    pub attack: bool,
    pub off_hand: bool,
    /// The item in that hand as 1.20.1 item NBT.
    pub held: String,
    pub creative: bool,
    pub sneaking: bool,
    /// Ticks since the player's last blow (how charged this one is).
    pub ticks: i32,
    /// Where on the entity a use is aimed, relative to its position.
    pub location: [f64; 3],
    pub stance: Option<Stance>,
}

/// What a right-click with an item did.
#[derive(Clone, Debug, PartialEq)]
pub struct UsedItem {
    /// 0 passed (Horizon goes on), 1 taken, 2 taken with a swing of the arm.
    pub result: i32,
    /// The held item after, as 1.20.1 item NBT ("" for nothing).
    pub held: String,
    /// A menu, or a screen of the mod's own (`screen:<class>`), opened by it.
    pub opened: Option<OpenedMenu>,
    /// Stacks it put into the player's inventory beside the held one (1.20.1 item NBT): a
    /// mob's milk in creative, a mod's gift. Horizon gives them to its player.
    pub given: Vec<String>,
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
}

/// A player's break of a block ([`Runtime120::break_block`]).
#[derive(Clone, Debug)]
pub struct BreakBlock {
    pub uuid: String,
    pub name: String,
    pub dimension: String,
    pub pos: [i32; 3],
    /// The block that was there, for [`BreakHow::After`] (the block is gone by then).
    pub state: String,
    /// The held item as 1.20.1 item NBT, "" for nothing: a tool's enchantments decide the
    /// drops (silk touch, fortune).
    pub held: String,
    pub creative: bool,
    pub stance: Option<Stance>,
    pub how: BreakHow,
}

/// What a [`BreakBlock`] asks of the mods.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BreakHow {
    /// A 1.20.1 mod's block: 1.20.1's own `ServerPlayerGameMode.destroyBlock` breaks it.
    Theirs,
    /// Another block Horizon is about to break: Fabric's `PlayerBlockBreakEvents.BEFORE`.
    Before,
    /// Another block Horizon just broke: `PlayerBlockBreakEvents.AFTER`.
    After,
}

/// What a break did.
#[derive(Clone, Debug, PartialEq)]
pub struct Broke {
    /// The break goes ahead (or went); false when a mod stopped it.
    pub goes: bool,
    /// The held item after, as 1.20.1 item NBT ("" for nothing): worn by the break.
    pub held: String,
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
}

/// What a tick of the mods' block entities did.
#[derive(Clone, Debug, PartialEq, Default)]
pub struct Ticked {
    /// How many of the positions had a block entity with a ticker that ran.
    pub ticked: i32,
    /// The blocks the ticking code set, in order.
    pub set: Vec<SetBlock>,
    /// The block entities it changed, in order.
    pub block_entities: Vec<SetBlockEntity>,
    /// The items it dropped or ejected, in order.
    pub spawned: Vec<SpawnItem>,
}

/// What a right-click did.
#[derive(Clone, Debug, PartialEq)]
pub struct Used {
    /// 0 passed (nothing used: Horizon may try the item's own use), 1 consumed, 2 consumed
    /// with the arm swung.
    pub result: i32,
    /// The held item after: id, count, damage.
    pub item: String,
    pub count: i32,
    pub damage: i32,
    /// The blocks set, in order.
    pub set: Vec<SetBlock>,
    /// The block entities the mods' code changed, in order.
    pub block_entities: Vec<SetBlockEntity>,
    /// The items the mods' code dropped, in order.
    pub spawned: Vec<SpawnItem>,
    /// The menu the click opened, if it opened one (a cooking pot, a chest): Horizon shows
    /// its screen.
    pub opened: Option<OpenedMenu>,
}

/// What a hopper's ask of a mod's block found ([`Runtime120::hopper_insert`],
/// [`Runtime120::hopper_extract`]).
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Hopper<T> {
    /// The block holds no items on that face (Fabric's `ItemStorage.SIDED` found none), or
    /// its storage threw.
    NoStorage,
    /// It does, and nothing moved.
    Nothing,
    Moved(T),
}

/// A hopper's move, and what it changed besides (the block entity it took from or gave to).
#[derive(Clone, Debug, PartialEq)]
pub struct Moved<T> {
    pub hopper: Hopper<T>,
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
}

/// Stacks as the runtime takes them: `[[id, count, damage] | null, ...]`.
fn stacks_json(stacks: &[Option<(&str, i32, i32)>]) -> String {
    serde_json::Value::Array(
        stacks
            .iter()
            .map(|slot| match slot {
                Some((item, count, damage)) => serde_json::json!([item, count, damage]),
                None => serde_json::Value::Null,
            })
            .collect(),
    )
    .to_string()
}

/// What a command the mods' server ran changed in the world ([`Runtime120::command`]).
#[derive(Debug, Default)]
pub struct CommandRun {
    /// The blocks set, in order.
    pub set: Vec<SetBlock>,
    /// The block entities the command changed, in order.
    pub block_entities: Vec<SetBlockEntity>,
    /// The items, experience and mobs it added.
    pub spawned: Vec<SpawnItem>,
}

/// What an input on a screen did./// What an input on a screen did.
#[derive(Clone, Debug, PartialEq)]
pub struct ScreenInput {
    /// Whether the screen is still open (Escape, the inventory key, or a `close` shut it).
    pub open: bool,
    /// The player's inventory slots it changed (0 to 35, hotbar first), each the stack now
    /// there as 1.20.1 item NBT, or `None` for a slot it emptied.
    pub slots: Vec<(usize, Option<String>)>,
    /// The blocks set, in order.
    pub set: Vec<SetBlock>,
    /// The block entities the mods' code changed, in order (the pot's contents).
    pub block_entities: Vec<SetBlockEntity>,
    /// The items the mods' code dropped, in order.
    pub spawned: Vec<SpawnItem>,
}

/// A player's 36 main inventory slots (hotbar first) as [`Runtime120::screen_frame`] and
/// [`Runtime120::screen_input`] take them: each stack's item, count and damage, or nothing.
pub fn inventory_json(slots: &[Option<(&str, i32, i32)>]) -> String {
    stacks_json(&slots[..slots.len().min(36)])
}

/// A menu a mod opened for a player.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpenedMenu {
    /// The menu's type, as registered: `farmersdelight:cooking_pot`.
    pub kind: String,
    /// Its title as a text component's JSON, as the open-screen packet would carry it. Empty
    /// when the mod gave none.
    pub title: String,
}

/// Horizon's side while the runtime places a feature in the chunks being decorated.
struct InRegion<'a> {
    region: &'a mut dyn Region120,
    log: Log,
}

impl Handler for InRegion<'_> {
    fn call(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) -> Result<Vec<Value>, String> {
        match method {
            "blockState" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.region
                        .block_state(x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            "blockStates" => {
                let positions = ints(&args, 1)?;
                let states = positions
                    .chunks_exact(3)
                    .map(|p| {
                        self.region
                            .block_state(p[0], p[1], p[2])
                            .unwrap_or_default()
                    })
                    .collect();
                Ok(vec![Value::Strs(states)])
            }
            "baseHeight" => {
                let (kind, x, z) = (text(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![self.region.base_height(text(&args, 0)?, kind, x, z).map_or(Value::Null, Value::I32)])
            }
            "section" => {
                let at = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(section(at, |x, y, z| self.region.block_state(x, y, z).unwrap_or_default()))
            }
            // A new chunk has none but what the generator put there, which the mods don't read.
            "blockEntity" => Ok(vec![Value::Null]),
            "worldData" => Ok(vec![Value::Str(String::new())]),
            "structureTakes" => {
                let pos = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(vec![Value::Bool(self.region.takes_biome(pos))])
            }
            "height" => {
                let heightmap = text(&args, 1)?;
                let (x, z) = (int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.region
                        .height(heightmap, x, z)
                        .map_or(Value::Null, Value::I32),
                ])
            }
            "biome" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.region.biome(x, y, z).map_or(Value::Null, Value::Str),
                ])
            }
            // A generating region isn't lit yet: full sky light, as an unlit chunk reads.
            "light" => Ok(vec![Value::I32(0xF0)]),
            _ => Err(format!(
                "Horizon has no {method} for 1.20.1 mods' world generation yet"
            )),
        }
    }

    fn event(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) {
        let at = |args: &[Value]| -> Result<[i32; 3], String> {
            Ok([int(args, 1)?, int(args, 2)?, int(args, 3)?])
        };
        match method {
            "ticksAsked" => TICKS_ASKED.store(true, std::sync::atomic::Ordering::Relaxed),
            "log" => {
                if let Some(line) = args.first().and_then(Value::as_str) {
                    (self.log)(&format!("[fabric-1.20.1] {line}"));
                }
            }
            "teleport" => teleported(&args, &self.log),
            "sleep" => slept(&args, &self.log),
            "setBlock" => match (at(&args), text(&args, 4)) {
                (Ok(pos), Ok(state)) => self.region.set_block(pos, state),
                _ => (self.log)("[fabric-1.20.1] a feature's setBlock unread"),
            },
            "setBlockEntity" => match (at(&args), text(&args, 4)) {
                (Ok(pos), Ok(snbt)) => self.region.set_block_entity(pos, snbt),
                _ => (self.log)("[fabric-1.20.1] a feature's setBlockEntity unread"),
            },
            // Items and the rest have no place in a chunk being generated.
            _ => {}
        }
    }
}

/// A player the mods' code teleported (`Mirror120.teleported`): Horizon moves its player.
#[derive(Clone, Debug, PartialEq)]
pub struct Teleport {
    pub uuid: String,
    pub dimension: String,
    pub pos: [f64; 3],
    pub yaw: f32,
    pub pitch: f32,
}

/// The teleports heard from any runtime, until Horizon takes them ([`take_teleports`]).
static TELEPORTS: std::sync::Mutex<Vec<Teleport>> = std::sync::Mutex::new(Vec::new());

/// The teleports the mods' code made since the last take.
pub fn take_teleports() -> Vec<Teleport> {
    std::mem::take(&mut *TELEPORTS.lock().unwrap_or_else(|e| e.into_inner()))
}

/// The players the mods' code put to bed (`Mirror12x.slept`): the place is the bed's head.
static SLEPT: std::sync::Mutex<Vec<Teleport>> = std::sync::Mutex::new(Vec::new());

/// Those put to bed since the last take.
pub fn take_slept() -> Vec<Teleport> {
    std::mem::take(&mut *SLEPT.lock().unwrap_or_else(|e| e.into_inner()))
}

pub(crate) fn slept(args: &[Value], log: &Log) {
    match placed(args) {
        Ok(t) => SLEPT.lock().unwrap_or_else(|e| e.into_inner()).push(t),
        Err(e) => log(&format!("[mods] a sleeper unread: {e}")),
    }
}

/// A player and a place: uuid, dimension, x, y, z, yaw, pitch.
fn placed(args: &[Value]) -> Result<Teleport, String> {
    Ok(Teleport {
        uuid: text(args, 0)?.to_owned(),
        dimension: text(args, 1)?.to_owned(),
        pos: [float(args, 2)?, float(args, 3)?, float(args, 4)?],
        yaw: float(args, 5)? as f32,
        pitch: float(args, 6)? as f32,
    })
}

/// A `teleport` event's arguments, kept for Horizon ([`take_teleports`]).
pub(crate) fn teleported(args: &[Value], log: &Log) {
    match placed(args) {
        Ok(t) => TELEPORTS.lock().unwrap_or_else(|e| e.into_inner()).push(t),
        Err(e) => log(&format!("[1.20.1] a teleport unread: {e}")),
    }
}

/// Horizon's side while the runtime runs a call in the world.
struct InWorld<'a> {
    world: &'a dyn World120,
    set: Vec<SetBlock>,
    block_entities: Vec<SetBlockEntity>,
    spawned: Vec<SpawnItem>,
    log: Log,
}

/// A block, and its boxes to aim at and to walk into; `None` where both are its state's own.
pub type ShapeTold = ([i32; 3], Option<[Vec<[f64; 6]>; 2]>);

/// Reads `blockShapes`' (1.21.1) and `shapesChanged`'s (1.20.1) answer about `positions`.
pub(crate) fn shapes_told(values: &[Value], positions: &[i32]) -> Result<Vec<ShapeTold>, String> {
    let (Some(Value::I32s(which)), Some(Value::F64s(flat))) = (values.first(), values.get(1)) else {
        return Err("blockShapes: not indices and boxes".into());
    };
    // Each: its index in `positions`, then how many boxes of each kind (-1: its state's own).
    let mut boxes = flat.chunks_exact(6).map(|b| std::array::from_fn(|i| b[i]));
    which
        .chunks_exact(3)
        .map(|w| {
            let at = usize::try_from(w[0]).map_err(|e| e.to_string())? * 3;
            let pos = positions.get(at..at + 3).ok_or("blockShapes: no such position")?;
            let shapes = (w[1] >= 0).then(|| {
                [w[1], w[2]].map(|n| boxes.by_ref().take(usize::try_from(n).unwrap_or(0)).collect())
            });
            Ok(([pos[0], pos[1], pos[2]], shapes))
        })
        .collect()
}

/// Block entities the runtime sent during a call whose answer has no place for them (a shape, a
/// HUD, a signal): its side holds them as told, so they wait here for the next
/// [`Runtime120::server_tick`] of their level. The last of each position.
static LEFT: std::sync::Mutex<Vec<SetBlockEntity>> = std::sync::Mutex::new(Vec::new());

fn left() -> std::sync::MutexGuard<'static, Vec<SetBlockEntity>> {
    LEFT.lock().unwrap_or_else(|e| e.into_inner())
}

impl InWorld<'_> {
    /// The block entities this call sent, for its answer; an older one left at the same place is
    /// out of date.
    fn take_block_entities(&mut self) -> Vec<SetBlockEntity> {
        let taken = std::mem::take(&mut self.block_entities);
        if !taken.is_empty() {
            left().retain(|l| !taken.iter().any(|t| t.pos == l.pos && t.dimension == l.dimension));
        }
        taken
    }
}

impl Drop for InWorld<'_> {
    fn drop(&mut self) {
        let mut left = left();
        for entity in self.block_entities.drain(..) {
            left.retain(|l| l.pos != entity.pos || l.dimension != entity.dimension);
            left.push(entity);
        }
    }
}

fn int(args: &[Value], i: usize) -> Result<i32, String> {
    match args.get(i) {
        Some(Value::I32(v)) => Ok(*v),
        other => Err(format!("argument {i}: an int expected, not {other:?}")),
    }
}

fn ints(args: &[Value], i: usize) -> Result<&[i32], String> {
    match args.get(i) {
        Some(Value::I32s(v)) => Ok(v),
        other => Err(format!(
            "argument {i}: an int array expected, not {other:?}"
        )),
    }
}

fn float(args: &[Value], i: usize) -> Result<f64, String> {
    match args.get(i) {
        Some(Value::F64(v)) => Ok(*v),
        other => Err(format!("argument {i}: a double expected, not {other:?}")),
    }
}

fn text(args: &[Value], i: usize) -> Result<&str, String> {
    args.get(i)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("argument {i}: text expected"))
}

/// Whether the chunk of a section at `corner` is loaded. One that isn't reads as air, and the runtime keeps that for no
/// longer than the call: the chunk may come from the disk with an older number than the air was read at, and its machines
/// stood still ("no block there") until something changed beside them.
pub(crate) fn there(world: &dyn World120, dimension: &str, corner: [i32; 3]) -> bool {
    world.chunks_loaded(dimension, &[corner[0] >> 4, corner[2] >> 4]).first() != Some(&0)
}

impl Handler for InWorld<'_> {
    fn call(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) -> Result<Vec<Value>, String> {
        match method {
            "blockState" => {
                let dimension = text(&args, 0)?;
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .block_state(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            "light" => {
                let dimension = text(&args, 0)?;
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                let light = self.world.light(dimension, x, y, z).unwrap_or(0xF0);
                Ok(vec![Value::I32(i32::from(light))])
            }
            // Many positions in one call. A read costs a round trip whatever it carries, so a
            // mod looking at what is around it pays one instead of one each.
            "blockStates" => {
                let dimension = text(&args, 0)?;
                let positions = ints(&args, 1)?;
                let mut states = Vec::with_capacity(positions.len() / 3);
                for p in positions.chunks_exact(3) {
                    // "" where Horizon has no chunk there, which the other side reads as air.
                    states.push(
                        self.world
                            .block_state(dimension, p[0], p[1], p[2])
                            .unwrap_or_default(),
                    );
                }
                Ok(vec![Value::Strs(states)])
            }
            "structuresAt" => {
                let pos = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(vec![Value::Strs(self.world.structures_at(text(&args, 0)?, pos))])
            }
            "section" => {
                let dimension = text(&args, 0)?;
                let at = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                let mut answer = section(at, |x, y, z| self.world.block_state(dimension, x, y, z).unwrap_or_default());
                answer.push(Value::Bool(there(self.world, dimension, at)));
                Ok(answer)
            }
            // The chunks among these whose blocks changed since an earlier answer's number: the runtime keeps the rest.
            "changed" => {
                let dimension = text(&args, 0)?;
                let (Some(Value::I64(since)), Some(Value::I32s(chunks))) = (args.get(1), args.get(2)) else {
                    return Err("changed: no number or no chunks".into());
                };
                Ok(match self.world.changed(dimension, [*since, i64::MAX], chunks.as_chunks::<2>().0) {
                    Some(changed) => vec![Value::I64(changed.now[0]), Value::I32s(changed.chunks.into_flattened())],
                    None => Vec::new(),
                })
            }
            "worldData" => Ok(vec![Value::Str(self.world.mods_data().unwrap_or_default())]),
            "worldSeed" => Ok(self.world.world_seed().map(Value::I64).into_iter().collect()),
            "blockEntity" => {
                let dimension = text(&args, 0)?;
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .block_entity(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            "structureTakes" => {
                let pos = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(vec![Value::Bool(self.world.takes_biome(pos))])
            }
            "height" => {
                let (dimension, heightmap) = (text(&args, 0)?, text(&args, 1)?);
                let (x, z) = (int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .height(dimension, heightmap, x, z)
                        .map_or(Value::Null, Value::I32),
                ])
            }
            "entitiesIn" => {
                let mut bounds = [0.0; 6];
                for (i, b) in bounds.iter_mut().enumerate() {
                    *b = float(&args, i + 1)?;
                }
                let near = self.world.entities_in_120(text(&args, 0)?, bounds);
                Ok(vec![
                    Value::I32s(near.iter().map(|e| e.id).collect()),
                    Value::Strs(near.iter().map(|e| e.kind.clone()).collect()),
                    Value::F64s(near.iter().flat_map(|e| [e.pos[0], e.pos[1], e.pos[2], f64::from(e.health)]).collect()),
                    Value::Strs(near.into_iter().map(|e| e.stack).collect()),
                ])
            }
            "biome" => {
                let dimension = text(&args, 0)?;
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .biome(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            _ => Err(format!("Horizon has no {method} for 1.20.1 mods yet")),
        }
    }

    fn event(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) {
        match method {
            "ticksAsked" => TICKS_ASKED.store(true, std::sync::atomic::Ordering::Relaxed),
            "log" => {
                if let Some(line) = args.first().and_then(Value::as_str) {
                    (self.log)(&format!("[fabric-1.20.1] {line}"));
                }
            }
            "teleport" => teleported(&args, &self.log),
            "sleep" => slept(&args, &self.log),
            "setBlock" => {
                let parsed = (|| -> Result<SetBlock, String> {
                    Ok(SetBlock {
                        dimension: text(&args, 0)?.to_owned(),
                        pos: [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?],
                        state: text(&args, 4)?.to_owned(),
                        flags: int(&args, 5)?,
                    })
                })();
                match parsed {
                    Ok(set) => self.set.push(set),
                    Err(e) => (self.log)(&format!("[fabric-1.20.1] a setBlock unread: {e}")),
                }
            }
            "setBlockEntity" => {
                let parsed = (|| -> Result<SetBlockEntity, String> {
                    Ok(SetBlockEntity {
                        dimension: text(&args, 0)?.to_owned(),
                        pos: [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?],
                        snbt: text(&args, 4)?.to_owned(),
                    })
                })();
                match parsed {
                    Ok(set) => self.block_entities.push(set),
                    Err(e) => {
                        (self.log)(&format!("[fabric-1.20.1] a setBlockEntity unread: {e}"));
                    }
                }
            }
            "spawnItem" => {
                let parsed = (|| -> Result<SpawnItem, String> {
                    Ok(SpawnItem {
                        dimension: text(&args, 0)?.to_owned(),
                        pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                        motion: [float(&args, 4)?, float(&args, 5)?, float(&args, 6)?],
                        snbt: text(&args, 7)?.to_owned(),
                        experience: 0,
                    })
                })();
                match parsed {
                    Ok(item) => self.spawned.push(item),
                    Err(e) => (self.log)(&format!("[fabric-1.20.1] a spawnItem unread: {e}")),
                }
            }
            "spawnXp" => {
                let parsed = (|| -> Result<SpawnItem, String> {
                    Ok(SpawnItem {
                        dimension: text(&args, 0)?.to_owned(),
                        pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                        motion: [0.0; 3],
                        snbt: String::new(),
                        experience: match args.get(4) {
                            Some(Value::I32(v)) => u32::try_from(*v).unwrap_or(0),
                            other => return Err(format!("value is {other:?}")),
                        },
                    })
                })();
                match parsed {
                    Ok(xp) => self.spawned.push(xp),
                    Err(e) => (self.log)(&format!("[fabric-1.20.1] a spawnXp unread: {e}")),
                }
            }
            "sound" => {
                let parsed = (|| -> Result<PlayedSound, String> {
                    Ok(PlayedSound {
                        dimension: text(&args, 0)?.to_owned(),
                        pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                        sound: text(&args, 4)?.to_owned(),
                        source: int(&args, 5)?,
                        volume: float(&args, 6)? as f32,
                        pitch: float(&args, 7)? as f32,
                    })
                })();
                match parsed {
                    Ok(sound) => self.world.play_sound(&sound),
                    Err(e) => (self.log)(&format!("[fabric-1.20.1] a sound unread: {e}")),
                }
            }
            "message" => match (text(&args, 0), text(&args, 1), int(&args, 2)) {
                (Ok(player), Ok(json), Ok(overlay)) => self.world.tell(player, json, overlay != 0),
                _ => (self.log)("[fabric-1.20.1] a message unread"),
            },
            "entityRemoved" | "entityItem" | "entityHurt" | "entityMoved" => {
                use crate::mirror121::EntityChange;
                let parsed = (|| -> Result<EntityChange, String> {
                    let id = int(&args, 1)?;
                    Ok(match method {
                        "entityRemoved" => EntityChange::Removed(id),
                        "entityItem" => EntityChange::Item(id, text(&args, 2)?.to_owned()),
                        "entityHurt" => EntityChange::Hurt(id, float(&args, 2)? as f32, text(&args, 3)?.to_owned()),
                        _ => EntityChange::Moved(
                            id,
                            [float(&args, 2)?, float(&args, 3)?, float(&args, 4)?],
                            [float(&args, 5)?, float(&args, 6)?, float(&args, 7)?],
                        ),
                    })
                })();
                match (text(&args, 0), parsed) {
                    (Ok(dimension), Ok(change)) => self.world.entity_changed(dimension, change),
                    (_, Err(e)) | (Err(e), _) => (self.log)(&format!("[fabric-1.20.1] an {method} unread: {e}")),
                }
            }
            "forceChunk" => {
                if let (Ok(dimension), Ok(x), Ok(z)) = (text(&args, 0), int(&args, 1), int(&args, 2)) {
                    self.world.force_chunk(dimension, [x, z], matches!(args.get(3), Some(Value::Bool(true))));
                }
            }
            "playerCarried" => {
                if let (Ok(player), Ok(x), Ok(y), Ok(z)) = (text(&args, 0), float(&args, 1), float(&args, 2), float(&args, 3)) {
                    self.world.player_carried(player, [x, y, z]);
                }
            }
            "playerChanged" => {
                if let (Ok(player), Ok(json)) = (text(&args, 0), text(&args, 1)) {
                    self.world.player_changed(player, json, false);
                }
            }
            "spawnEntity" => match (text(&args, 0), text(&args, 1)) {
                (Ok(dimension), Ok(snbt)) => self.world.spawn_entity(dimension, snbt),
                _ => (self.log)("[fabric-1.20.1] a spawnEntity unread"),
            },
            "particles" => {
                let parsed = (|| -> Result<SentParticles, String> {
                    Ok(SentParticles {
                        dimension: text(&args, 0)?.to_owned(),
                        options: text(&args, 1)?.to_owned(),
                        pos: [float(&args, 2)?, float(&args, 3)?, float(&args, 4)?],
                        count: int(&args, 5)?,
                        spread: [float(&args, 6)?, float(&args, 7)?, float(&args, 8)?],
                        speed: float(&args, 9)?,
                    })
                })();
                match parsed {
                    Ok(particles) => self.world.send_particles(&particles),
                    Err(e) => (self.log)(&format!("[fabric-1.20.1] particles unread: {e}")),
                }
            }
            _ => {}
        }
    }
}

/// What the mods' server half did for an input ([`Runtime120::client_input`]).
#[derive(Default)]
pub struct InputDone {
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
}

impl Runtime120 {
    /// One tick of the mods' block entities at `positions` of `dimension`: their own ticking
    /// code (a cooking pot cooking), run in the runtime on `world`. What it set, changed and
    /// dropped comes back for Horizon to apply, as a right-click's does.
    /// `missing`: those of them Horizon has no block entity for, which their side makes anew.
    pub fn tick_block_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        missing: &[i32],
    ) -> Result<Ticked, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I32s(missing.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("tickBlockEntities", &args, &mut handler)?;
        Ok(Ticked {
            ticked: match values.first() {
                Some(Value::I32(v)) => *v,
                other => return Err(format!("tickBlockEntities: answer 0 is {other:?}")),
            },
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// What the mods' machines changed and haven't told yet; `all`: every one of them as it is now (before a save).
    pub fn tell_waiting(&mut self, world: &dyn World120, dimension: &str, all: bool) -> Result<Ticked, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values("tellWaiting", &[Value::Str(dimension.to_owned()), Value::Bool(all)], &mut handler)?;
        Ok(Ticked {
            ticked: 0,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// Horizon's items, mobs and players in or on the mods' blocks this tick, each with whether it
    /// stands on the ground: the blocks' own code answers (a basin takes the item that landed in it).
    pub fn entities_touch(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        entities: &[(NearEntity, bool)],
        players: &[(PlayerHere, bool)],
    ) -> Result<Ticked, String> {
        let on = |ground: bool| f64::from(u8::from(ground));
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(entities.iter().map(|(e, _)| e.id).collect()),
            Value::Strs(entities.iter().map(|(e, _)| e.kind.clone()).collect()),
            Value::F64s(
                entities
                    .iter()
                    .flat_map(|(e, g)| [e.pos[0], e.pos[1], e.pos[2], f64::from(e.health), on(*g)])
                    .collect(),
            ),
            Value::Strs(entities.iter().map(|(e, _)| e.stack.clone()).collect()),
            Value::Strs(players.iter().map(|(p, _)| p.uuid.clone()).collect()),
            Value::Strs(players.iter().map(|(p, _)| p.name.clone()).collect()),
            Value::F64s(players.iter().flat_map(|(p, g)| [p.pos[0], p.pos[1], p.pos[2], on(*g)]).collect()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values("entitiesTouch", &args, &mut handler)?;
        Ok(Ticked {
            ticked: entities.len() as i32,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// Horizon replaced a mod's block at `pos` itself (a command, a piston): its own going runs, with
    /// its block entity as Horizon last held it ("" for none).
    pub fn block_removed(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        old: &str,
        new: &str,
        entity: &str,
    ) -> Result<Ticked, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::Str(old.to_owned()),
            Value::Str(new.to_owned()),
            Value::Str(entity.to_owned()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values("removed", &args, &mut handler)?;
        Ok(Ticked {
            ticked: 1,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// The mods' blocks a command put down at `positions`, each with the data it gave ("" for none):
    /// their code is told, as when a chunk sets one, and their block entities take the data.
    pub fn blocks_placed(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[[i32; 3]],
        data: &[String],
    ) -> Result<Ticked, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.iter().flatten().copied().collect()),
            Value::Strs(data.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values("blocksPlaced", &args, &mut handler)?;
        Ok(Ticked {
            ticked: positions.len() as i32,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// The world open now keeps the mods' own data (`SavedData`) in `folder`: read from there, and
    /// written there by [`Self::save_world_data`].
    pub fn open_world_data(&mut self, world: &dyn World120, folder: &str) -> Result<(), String> {
        self.world_data(world, "openWorldData", &[Value::Str(folder.to_owned())])
    }

    /// Writes the mods' own data of the open world.
    pub fn save_world_data(&mut self, world: &dyn World120) -> Result<(), String> {
        self.world_data(world, "saveWorldData", &[])
    }

    fn world_data(&mut self, world: &dyn World120, command: &str, args: &[Value]) -> Result<(), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values(command, args, &mut handler).map(|_| ())
    }

    /// Horizon updated the neighbours of `positions` (x, y, z each) with a mod's block among
    /// them: the mods' blocks beside them hear it (their shape for that side, then
    /// `neighborChanged`), as vanilla's neighbour updater tells them. What they set and
    /// changed comes back for Horizon to apply.
    pub fn neighbours(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Ticked, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("neighbours", &args, &mut handler)?;
        Ok(Ticked {
            ticked: match values.first() {
                Some(Value::I32(v)) => *v,
                other => return Err(format!("neighbours: answer 0 is {other:?}")),
            },
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// One frame of the screen of the menu `player` has open, drawn at `width` by `height`
    /// with the mouse at (`mouse_x`, `mouse_y`): the operations Horizon's screen drawing reads,
    /// as JSON. `None` when they have no menu open, or its mod registered no screen for it.
    ///
    /// `inventory` is the player's 36 main slots as Horizon has them ([`inventory_json`]): the
    /// screen shows those. `at` is where the player stands: a menu they walked away from, or
    /// whose block is gone, closes, as a server closes it, and the answer is `None`.
    #[allow(clippy::too_many_arguments)]
    pub fn screen_frame(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        width: i32,
        height: i32,
        mouse_x: i32,
        mouse_y: i32,
    ) -> Result<Option<String>, String> {
        self.frame_by("screenFrame", world, player, inventory, at, width, height, mouse_x, mouse_y, &[])
    }

    /// What the mods draw beside Horizon's own inventory (a recipe viewer's list), as a frame of a screen.
    #[allow(clippy::too_many_arguments)]
    pub fn overlay_frame(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        width: i32,
        height: i32,
        mouse_x: i32,
        mouse_y: i32,
        panel: [i32; 4],
    ) -> Result<Option<String>, String> {
        self.frame_by("overlayFrame", world, player, inventory, at, width, height, mouse_x, mouse_y, &panel)
    }

    #[allow(clippy::too_many_arguments)]
    fn frame_by(
        &mut self,
        command: &str,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        width: i32,
        height: i32,
        mouse_x: i32,
        mouse_y: i32,
        more: &[i32],
    ) -> Result<Option<String>, String> {
        let mut args = vec![
            Value::Str(player.to_owned()),
            Value::Str(inventory.to_owned()),
            Value::F64(at[0]),
            Value::F64(at[1]),
            Value::F64(at[2]),
            Value::I32(width),
            Value::I32(height),
            Value::I32(mouse_x),
            Value::I32(mouse_y),
        ];
        args.extend(more.iter().map(|v| Value::I32(*v)));
        // A screen reads the world as it draws (a cooking pot asks whether the block under it
        // is hot, for its flame), so a frame is a call in the world like any other.
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(command, &args, &mut handler)?;
        let frame = values.first().and_then(Value::as_str).unwrap_or_default();
        Ok((!frame.is_empty()).then(|| frame.to_owned()))
    }

    /// What the mods draw on `player`'s HUD at a `width`x`height` GUI (phase 5i): the frame's
    /// drawing operations as JSON (`[...]`, empty when the mods draw nothing). `state` is the
    /// player as Horizon has them, a JSON object: `dimension`, `health`, `max_health`,
    /// `absorption`, `food`, `saturation`, `exhaustion`, `air`, `xp_level`, `xp_progress`
    /// and `hurtable` (survival or adventure: the hearts and food are shown).
    pub fn hud_frame(
        &mut self,
        world: &dyn World120,
        player: &str,
        name: &str,
        state: &str,
        width: i32,
        height: i32,
    ) -> Result<(String, InputDone), String> {
        let args = [
            Value::Str(player.to_owned()),
            Value::Str(name.to_owned()),
            Value::Str(state.to_owned()),
            Value::I32(width),
            Value::I32(height),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("hud", &args, &mut handler)?;
        let frame = values
            .first()
            .and_then(Value::as_str)
            .unwrap_or("[]")
            .to_owned();
        // The client half ticked, and what it sent its server half was done there and then.
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        Ok((frame, done))
    }

    /// One input of `player`'s on their open screen: `input` is a JSON object with `kind`
    /// (`press`, `release`, `drag`, `move`, `scroll`, `key`, `char` or `close`), and as the
    /// kind needs, `x`, `y` (the screen's coordinates), `button` (GLFW's: 0 left, 1 right),
    /// `dx`, `dy`, `v` (the scroll), `key`, `scancode`, `char` and `mods` (GLFW's bits).
    /// `inventory` is the player's 36 main slots as Horizon has them ([`inventory_json`]).
    pub fn screen_input(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput, String> {
        self.input_by("screenInput", world, player, inventory, input)
    }

    /// An input for what lies beside Horizon's inventory ([`Self::overlay_frame`]).
    pub fn overlay_input(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput, String> {
        self.input_by("overlayInput", world, player, inventory, input)
    }

    fn input_by(
        &mut self,
        command: &str,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput, String> {
        let args = [
            Value::Str(player.to_owned()),
            Value::Str(inventory.to_owned()),
            Value::Str(input.to_owned()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(command, &args, &mut handler)?;
        let open = match values.first() {
            Some(Value::Bool(open)) => *open,
            other => return Err(format!("{command}: answer 0 is {other:?}")),
        };
        let changed = values.get(1).and_then(Value::as_str).unwrap_or("{}");
        let changed: serde_json::Map<String, serde_json::Value> = serde_json::from_str(changed)
            .map_err(|e| format!("screenInput: the changed slots don't read: {e}"))?;
        let mut slots: Vec<(usize, Option<String>)> = changed
            .into_iter()
            .filter_map(|(slot, snbt)| {
                let snbt = snbt.as_str()?;
                Some((
                    slot.parse().ok()?,
                    (!snbt.is_empty()).then(|| snbt.to_owned()),
                ))
            })
            .collect();
        slots.sort_by_key(|(slot, _)| *slot);
        Ok(ScreenInput {
            open,
            slots,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// A round trip through the mods' own packets, for tests: the server sends `uuid`'s player
    /// 41, the client half's receiver answers 42, the server's receiver keeps it. What each side
    /// got (`None`: nothing), and whether each side's `canSend` said yes.
    pub fn packet_probe(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
    ) -> Result<PacketProbe, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(
            "packetProbe",
            &[Value::Str(uuid.to_owned()), Value::Str(name.to_owned())],
            &mut handler,
        )?;
        let int = |i: usize| match values.get(i) {
            Some(Value::I32(n)) if *n >= 0 => Some(*n),
            _ => None,
        };
        let yes = |i: usize| matches!(values.get(i), Some(Value::Bool(true)));
        Ok(PacketProbe {
            client_got: int(0),
            server_got: int(1),
            can_send_down: yes(2),
            can_send_up: yes(3),
        })
    }

    /// The mods' fluid blocks (their `LiquidBlock`s: Tech Reborn's oil), which their own code
    /// runs (phase 6e): Horizon's water and lava leave them.
    pub fn mod_fluid_blocks(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modFluidBlocks", &[])?.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modFluidBlocks: answer {other:?}")),
        }
    }

    /// How the mods' fluids are drawn: JSON by fluid block id, `{"still", "flow", "tint",
    /// "translucent"}`, the sprites as texture ids (the 26.3 bridge's fluid looks' form).
    pub fn fluid_looks(&mut self) -> Result<String, String> {
        match self.call_answers("fluidLooks", &[])?.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("fluidLooks: answer {other:?}")),
        }
    }

    /// Horizon changed blocks at or beside `positions` (x, y, z each) with a mod's fluid among
    /// them: their ticks are scheduled at the mod's delay. How many are pending.
    pub fn fluid_changed(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        game_time: i64,
    ) -> Result<i32, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I64(game_time),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        match self
            .call_values("fluidChanged", &args, &mut handler)?
            .first()
        {
            Some(Value::I32(n)) => Ok(*n),
            other => Err(format!("fluidChanged: answer {other:?}")),
        }
    }

    /// The mods' fluid ticks due in `dimension` by `game_time`, each `FluidState.tick` (their
    /// own spread): what they set, and (`ticked`) how many ticks are still pending.
    pub fn fluid_ticks(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        game_time: i64,
    ) -> Result<Ticked, String> {
        let args = [Value::Str(dimension.to_owned()), Value::I64(game_time)];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("fluidTicks", &args, &mut handler)?;
        Ok(Ticked {
            ticked: match values.first() {
                Some(Value::I32(v)) => *v,
                other => return Err(format!("fluidTicks: answer 0 is {other:?}")),
            },
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// One server tick of `dimension` at Horizon's game time: the mods hear it through Fabric
    /// API's tick events (the server's start and level loads first, once). [`ServerTicked`]
    /// says whether any mod listens to ticks at all: when none does, a caller can ask less
    /// often.
    pub fn server_tick(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        game_time: i64,
    ) -> Result<ServerTicked, String> {
        self.server_tick_under(world, dimension, game_time, (game_time, 0))
    }

    /// [`Self::server_tick`] at a time of day, in a weather (1 for rain, 2 for thunder).
    pub fn server_tick_under(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        game_time: i64,
        (day_time, weather): (i64, i32),
    ) -> Result<ServerTicked, String> {
        let args = [Value::Str(dimension.to_owned()), Value::I64(game_time), Value::I64(day_time), Value::I32(weather)];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("serverTick", &args, &mut handler)?;
        let mut block_entities = handler.take_block_entities();
        {
            let mut left = left();
            let (here, others) = left.drain(..).partition(|l| l.dimension == dimension);
            *left = others;
            block_entities.splice(0..0, here);
        }
        let listening = match values.first() {
            Some(Value::Bool(b)) => *b,
            other => return Err(format!("serverTick: answer 0 is {other:?}")),
        };
        Ok(ServerTicked {
            listening,
            set: std::mem::take(&mut handler.set),
            block_entities,
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// The mods' block states whose look is their code (a model made per position:
    /// LibMultipart's container), as Horizon names states. The first call bakes the client's
    /// block models.
    pub fn drawn_by_code(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("drawnByCode", &[])?.first() {
            Some(Value::Strs(states)) => Ok(states.clone()),
            other => Err(format!("drawnByCode: answer 0 is {other:?}")),
        }
    }

    /// The quads of the block at `pos` as its model draws it there, its block entity and
    /// neighbours read from `world`.
    pub fn render_block(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
    ) -> Result<Vec<CodeQuad>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
        ];
        let values = self.call_values("renderBlock", &args, &mut handler)?;
        let (Some(Value::Strs(sprites)), Some(Value::F64s(corners)), Some(Value::I32s(colors))) =
            (values.first(), values.get(1), values.get(2))
        else {
            return Err(format!("renderBlock: answers {values:?}"));
        };
        if corners.len() != sprites.len() * 20 || colors.len() != sprites.len() * 4 {
            return Err("renderBlock: answers of different lengths".into());
        }
        Ok(sprites
            .iter()
            .enumerate()
            .map(|(q, sprite)| CodeQuad {
                sprite: sprite.clone(),
                corners: std::array::from_fn(|c| {
                    std::array::from_fn(|k| corners[q * 20 + c * 5 + k] as f32)
                }),
                colors: std::array::from_fn(|c| colors[q * 4 + c] as u32),
            })
            .collect())
    }

    /// A mod's entity of type `kind` made at `pos`, as `/summon` makes one: its id, or `None`
    /// when there is no such type or it couldn't be made.
    pub fn summon(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        nbt: Option<&str>,
    ) -> Result<Option<i32>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::Str(nbt.unwrap_or_default().to_owned()),
        ];
        match self.call_values("summon", &args, &mut handler)?.first() {
            Some(Value::I32(id)) => Ok((*id >= 0).then_some(*id)),
            other => Err(format!("summon: answer 0 is {other:?}")),
        }
    }

    /// The mods' entities of `dimension` as 1.20.1 saves them (SNBT, each with its type's
    /// id), for Horizon to keep with the world (`Entities120.save`).
    pub fn save_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<Vec<String>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [Value::Str(dimension.to_owned())];
        match self
            .call_values("saveEntities", &args, &mut handler)?
            .into_iter()
            .next()
        {
            Some(Value::Strs(saved)) => Ok(saved),
            Some(Value::Null) | None => Ok(Vec::new()),
            other => Err(format!("saveEntities: answer {other:?}")),
        }
    }

    /// Entities [`Self::save_entities`] gave, back into `dimension`; how many came back
    /// (one whose UUID is there already is left out).
    pub fn load_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        saved: &[String],
    ) -> Result<usize, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Strs(saved.to_vec()),
        ];
        match self
            .call_values("loadEntities", &args, &mut handler)?
            .first()
        {
            Some(Value::I32(n)) => Ok(usize::try_from(*n).unwrap_or(0)),
            other => Err(format!("loadEntities: answer {other:?}")),
        }
    }

    /// The world closed: every dimension's mod entities go (the next world brings its own).
    pub fn clear_entities(&mut self, world: &dyn World120) -> Result<(), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values("clearEntities", &[], &mut handler)
            .map(|_| ())
    }

    /// A natural spawn of one of the mods' types, where Horizon's spawner picked it from a
    /// biome's list (`Mirror120.spawnNatural`): the type's and the mob's own checks, then in.
    /// `distance` is the squared distance to the nearest player. What spawned, or `None`.
    pub fn spawn_natural(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        yaw: f32,
        distance: f64,
    ) -> Result<Option<NaturalSpawn>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::F64(f64::from(yaw)),
            Value::F64(distance),
        ];
        let values = self.call_values("spawnNatural", &args, &mut handler)?;
        Ok(match values.as_slice() {
            [Value::F64(w), Value::F64(h), Value::I32(max), ..] => Some(NaturalSpawn {
                size: [*w as f32, *h as f32],
                max_cluster: u32::try_from(*max).unwrap_or(4),
            }),
            _ => None,
        })
    }

    /// A chunk-generation spawn of one of the mods' types from column `column` of `chunk`
    /// (`Mirror120.spawnGenerated`: `spawnMobsForChunkGeneration`'s attempt). Whether one
    /// spawned.
    pub fn spawn_generated(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        column: [i32; 2],
        chunk: (i32, i32),
        yaw: f32,
    ) -> Result<bool, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::I32(column[0]),
            Value::I32(column[1]),
            Value::I32(chunk.0),
            Value::I32(chunk.1),
            Value::F64(f64::from(yaw)),
        ];
        Ok(matches!(
            self.call_values("spawnGenerated", &args, &mut handler)?
                .first(),
            Some(Value::Bool(true))
        ))
    }

    /// The mods' blocks that have a block entity, each with its block entity's type
    /// (`modBlockEntityBlocks`): Horizon makes one for such a block however it's placed.
    pub fn mod_block_entity_blocks(&mut self) -> Result<Vec<(String, String)>, String> {
        let values = self.call_answers("modBlockEntityBlocks", &[])?;
        match (values.first(), values.get(1)) {
            (Some(Value::Strs(blocks)), Some(Value::Strs(types))) => {
                Ok(blocks.iter().cloned().zip(types.iter().cloned()).collect())
            }
            other => Err(format!("modBlockEntityBlocks: answers {other:?}")),
        }
    }

    /// The mods with a settings screen (Mod Menu's entrypoints): (id, name) each.
    pub fn config_mods(&mut self) -> Result<Vec<(String, String)>, String> {
        let values = self.call_answers("configMods", &[])?;
        match (values.first(), values.get(1)) {
            (Some(Value::Strs(ids)), Some(Value::Strs(names))) => {
                Ok(ids.iter().cloned().zip(names.iter().cloned()).collect())
            }
            other => Err(format!("configMods: answers {other:?}")),
        }
    }

    /// What the mods add to a stack's tooltip (phase 5n): `(hover, after)`, each a JSON list
    /// of components. `hover` is a mod item's own lines (`appendHoverText`, under the name),
    /// `after` what tooltip mods append to any stack (Fabric's `ItemTooltipCallback`). `snbt`
    /// is the stack as 1.20.1 saves it (`{id,Count,tag}`); `flags`: 1 F3+H's tooltips, 2 shift
    /// held, 4 control, 8 alt.
    ///
    /// The third is a mod item's tooltip image (`getTooltipImage`) as JSON `{w, h, ops}`: its
    /// size and the drawing operations of its `renderImage` at the origin; empty when none.
    pub fn tooltip(
        &mut self,
        snbt: &str,
        flags: u8,
    ) -> Result<(String, String, String), String> {
        let answers = self.call_answers(
            "tooltip",
            &[Value::Str(snbt.to_owned()), Value::I32(i32::from(flags))],
        )?;
        match answers.as_slice() {
            [Value::Str(hover), Value::Str(after), Value::Str(image)] => {
                Ok((hover.clone(), after.clone(), image.clone()))
            }
            [Value::Str(hover), Value::Str(after)] => {
                Ok((hover.clone(), after.clone(), String::new()))
            }
            other => Err(format!("tooltip: answer {other:?}")),
        }
    }

    /// The mods' effects due this tick on a player (phase 5k: `applyEffectTick` where
    /// `isDurationEffectTick` says). `state` is as [`Runtime120::hud_frame`]'s, with `effects`
    /// (all the player's: `[{id, duration, amplifier}]`) and `tick` (the mods' ones due:
    /// `[{id, ticks, amplifier}]`). The player's numbers after them, as JSON: `health`,
    /// `absorption`, `food`, `saturation`, `exhaustion`, `air`.
    pub fn effect_ticks(
        &mut self,
        world: &dyn World120,
        player: &str,
        name: &str,
        state: &str,
    ) -> Result<String, String> {
        let args = [
            Value::Str(player.to_owned()),
            Value::Str(name.to_owned()),
            Value::Str(state.to_owned()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("effectTicks", &args, &mut handler)?;
        values
            .first()
            .and_then(Value::as_str)
            .map(str::to_owned)
            .ok_or_else(|| "effectTicks: no answer".to_owned())
    }

    /// Every command the mods' server has, vanilla's included (phase 5j): the caller keeps
    /// the ones that aren't its own.
    pub fn command_names(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("commandNames", &[])?.first() {
            Some(Value::Strs(names)) => Ok(names.clone()),
            other => Err(format!("commandNames: answer {other:?}")),
        }
    }

    /// The commands `names` as a root of the data generator's commands report (JSON:
    /// `{"type": "root", "children": {...}}`), for the players' command trees.
    pub fn command_tree(&mut self, names: &[String]) -> Result<String, String> {
        let names = Value::Str(names.join(" "));
        match self.call_answers("commandTree", &[names])?.first() {
            Some(Value::Str(tree)) => Ok(tree.clone()),
            other => Err(format!("commandTree: answer {other:?}")),
        }
    }

    /// `line` (no slash) run as a player at `permission` (0 to 4) in `dimension`, as a server
    /// runs a player's command. What it says comes to [`World120::tell`]; what it changed in
    /// the world is in the answer, as any call's.
    #[allow(clippy::too_many_arguments)]
    pub fn command(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        dimension: &str,
        permission: i32,
        line: &str,
        each: bool,
    ) -> Result<CommandRun, String> {
        let args = [
            Value::Str(uuid.to_owned()),
            Value::Str(name.to_owned()),
            Value::Str(dimension.to_owned()),
            Value::I32(permission),
            Value::Str(line.to_owned()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        self.call_values(if each { "commandEach" } else { "command" }, &args, &mut handler)?;
        Ok(CommandRun {
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// A mod's settings screen opened for a player (`openConfig`): the kind of what opened
    /// (`screen:<class>`, as a mod's own screen opened by an item reports it), `None` when it
    /// didn't. From then on it draws and takes input as any of the player's screens.
    pub fn open_config(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        id: &str,
    ) -> Result<Option<String>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(uuid.to_owned()),
            Value::Str(name.to_owned()),
            Value::Str(id.to_owned()),
        ];
        let values = self.call_values("openConfig", &args, &mut handler)?;
        let kind = values.first().and_then(Value::as_str).unwrap_or_default();
        Ok((!kind.is_empty()).then(|| kind.to_owned()))
    }

    /// The mods' entity types (not vanilla's), by id: what `/summon` may make in the runtime.
    pub fn mod_entity_types(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modEntityTypes", &[])?.first() {
            Some(Value::Strs(types)) => Ok(types.clone()),
            other => Err(format!("modEntityTypes: answer {other:?}")),
        }
    }

    /// A tick of the mods' own entities in `dimension` (their AI, paths and physics, on
    /// Horizon's blocks), and where they are after.
    pub fn tick_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        players: &[PlayerHere],
        others: &[[f64; 3]],
    ) -> Result<EntitiesTicked, String> {
        self.tick_entities_as("tickEntities", world, dimension, players, others).map(|(ticked, _)| ticked)
    }

    /// [`Self::tick_entities`] and then, when there are any, [`Self::render_entities_bin`]'s looks, in
    /// one round trip (`tickEntitiesAndLooks`).
    pub fn tick_entities_and_looks(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        players: &[PlayerHere],
        others: &[[f64; 3]],
    ) -> Result<(EntitiesTicked, Vec<u8>), String> {
        self.tick_entities_as("tickEntitiesAndLooks", world, dimension, players, others)
    }

    fn tick_entities_as(
        &mut self,
        command: &str,
        world: &dyn World120,
        dimension: &str,
        players: &[PlayerHere],
        others: &[[f64; 3]],
    ) -> Result<(EntitiesTicked, Vec<u8>), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Strs(players.iter().map(|p| p.uuid.clone()).collect()),
            Value::Strs(players.iter().map(|p| p.name.clone()).collect()),
            Value::F64s(players.iter().flat_map(|p| p.pos).collect()),
            Value::I32s(players.iter().map(|p| i32::from(p.input)).collect()),
            Value::F64s(others.concat()),
        ];
        let mut values = self.call_values(command, &args, &mut handler)?;
        let riding = match values.get(3) {
            Some(Value::Str(json)) => crate::riding::riding(json)?,
            _ => Vec::new(),
        };
        let solids = match values.get(4) {
            Some(Value::F64s(boxes)) => crate::riding::solids(boxes),
            _ => Vec::new(),
        };
        let looks = match values.get_mut(5) {
            Some(Value::Bytes(bytes)) => std::mem::take(bytes),
            _ => Vec::new(),
        };
        let (Some(Value::F64s(numbers)), Some(Value::Strs(kinds)), Some(Value::Strs(categories))) =
            (values.first(), values.get(1), values.get(2))
        else {
            return Err(format!("{command}: answers {values:?}"));
        };
        let entities = numbers
            .chunks_exact(12)
            .zip(kinds)
            .zip(categories)
            .map(|((n, kind), category)| ModEntity {
                id: n[0] as i32,
                kind: kind.clone(),
                pos: [n[1], n[2], n[3]],
                rot: [n[4] as f32, n[5] as f32, n[6] as f32, n[7] as f32],
                size: [n[8] as f32, n[9] as f32],
                health: (n[10] >= 0.0).then_some(n[10] as f32),
                category: category.clone(),
                is_mob: n[11] > 0.0,
                persistent: n[11] > 1.5,
            })
            .collect();
        Ok((
            EntitiesTicked {
                riding,
                solids,
                entities,
                set: std::mem::take(&mut handler.set),
                block_entities: handler.take_block_entities(),
                spawned: std::mem::take(&mut handler.spawned),
            },
            looks,
        ))
    }

    /// What the mods' entities in `dimension` look like this tick, as their own renderers draw
    /// them: JSON `{id: [{"tex", "o", "v"}...]}`, each mesh's vertices nine numbers each (x y z
    /// relative to the entity, u v in the texture, the normal, ARGB), "o" its packed overlay.
    pub fn render_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<String, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [Value::Str(dimension.to_owned())];
        match self
            .call_values("renderEntities", &args, &mut handler)?
            .first()
        {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("renderEntities: answer 0 is {other:?}")),
        }
    }

    /// [`Self::render_entities`], binary (`Render120.renderBinary`, little endian): per entity
    /// its id (i32) and its meshes' length (i32), then the meshes: count (u16), and each its
    /// texture (u16 length, UTF-8), overlay (i32), vertex count (i32), a place's and a UV's step
    /// (f32), and per vertex x y z u v (i16 steps), nx ny nz (i8), a pad byte and ARGB (u32).
    pub fn render_entities_bin(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<Vec<u8>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [Value::Str(dimension.to_owned())];
        match self
            .call_values("renderEntitiesBin", &args, &mut handler)?
            .into_iter()
            .next()
        {
            Some(Value::Bytes(bytes)) => Ok(bytes),
            other => Err(format!("renderEntitiesBin: answer 0 is {other:?}")),
        }
    }

    /// What the mods' block entities at `positions` (x, y, z each) look like, as their own
    /// block entity renderers draw them (`Render120.renderBlockEntities`): a line each, `x,y,z`, a
    /// tab and `[{"tex", "o", "r", "v"}...]`, vertices as [`Self::render_entities`]' but relative
    /// to the block's corner; those without a renderer are left out. And what the drawing left for
    /// Horizon (a block entity made there for a block placed without one), to apply.
    pub fn render_block_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<(String, Ticked), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
        ];
        let values = self.call_values("renderBlockEntities", &args, &mut handler)?;
        let lines = match values.first() {
            Some(Value::Str(lines)) => lines.clone(),
            other => return Err(format!("renderBlockEntities: answer 0 is {other:?}")),
        };
        let left = Ticked {
            ticked: 0,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        };
        Ok((lines, left))
    }

    /// `Block.animateTick` of the blocks at `positions` (x, y, z each), as a client calls it on
    /// the blocks around its player (`Mirror120.animateTicks`): the particles and sounds their
    /// client code makes come to `world` ([`World120::send_particles`], [`World120::play_sound`]). So does what the
    /// block entities at `machines` do in a client's tick.
    pub fn animate_ticks(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        machines: &[i32],
    ) -> Result<(), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I32s(machines.to_vec()),
        ];
        self.call_values("animateTicks", &args, &mut handler)
            .map(|_| ())
    }

    /// The mods' placed features (of their own namespaces), which [`Self::place_feature`]
    /// places where Horizon's generator can't.
    pub fn mod_features(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modFeatures", &[])?.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modFeatures: answer 0 is {other:?}")),
        }
    }

    /// The pools the mods add to loot tables in code (Fabric's `LootTableEvents.MODIFY`), as JSON
    /// `{table id: [pool, ...]}` in 1.20.1's form.
    pub fn loot_added(&mut self) -> Result<String, String> {
        match self.call_answers("lootAdded", &[])?.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("lootAdded: answer {other:?}")),
        }
    }

    /// The mods' recipes of their own types (not vanilla's), as JSON: `[{id, type, inputs:
    /// [[item ids]], outputs: [{item, count}]}]`, from the runtime's recipe manager.
    pub fn mod_recipes(&mut self) -> Result<String, String> {
        match self.call_answers("modRecipes", &[])?.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("modRecipes: answer 0 is {other:?}")),
        }
    }

    /// The placement types of the mods' structure sets (not vanilla's): Horizon's generator asks
    /// [`Runtime120::placement_chunk`] for those sets' chunks.
    pub fn mod_placement_types(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modPlacementTypes", &[])?.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modPlacementTypes: answer 0 is {other:?}")),
        }
    }

    /// Whether `chunk` is a start chunk of the mods' structure set `set`, by its placement's own
    /// `isStructureChunk`.
    /// Whether a mod's block lasts on that ground (`canSurvive`), air around it.
    pub fn lasts_on(&mut self, plant: &str, ground: &str) -> Result<bool, String> {
        match self.call_answers("lastsOn", &[Value::Str(plant.to_owned()), Value::Str(ground.to_owned())])?.first() {
            Some(Value::Str(b)) => Ok(b == "true"),
            other => Err(format!("lastsOn: answer 0 is {other:?}")),
        }
    }

    pub fn placement_chunk(
        &mut self,
        set: &str,
        world_seed: i64,
        chunk: [i32; 2],
    ) -> Result<bool, String> {
        let args = [
            Value::Str(set.to_owned()),
            Value::I64(world_seed),
            Value::I32(chunk[0]),
            Value::I32(chunk[1]),
        ];
        match self.call_answers("placementChunk", &args)?.first() {
            Some(Value::Bool(b)) => Ok(*b),
            other => Err(format!("placementChunk: answer 0 is {other:?}")),
        }
    }

    /// The structure types of the mods' own structures (not vanilla's), whose starts Horizon's
    /// generator asks the runtime for ([`Runtime120::structure_start`]).
    pub fn mod_structure_types(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modStructureTypes", &[])?.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modStructureTypes: answer 0 is {other:?}")),
        }
    }

    /// A mod's structure's start in a chunk (`Structure.findValidGenerationPoint` and its
    /// pieces), heights asked of `region` meanwhile: the runtime keeps it under the handle
    /// returned, for [`Runtime120::structure_place`]. `None` when it has no start there.
    pub fn structure_start(
        &mut self,
        region: &mut dyn Region120,
        dimension: &str,
        structure: &str,
        world_seed: i64,
        chunk: [i32; 2],
    ) -> Result<Option<StructureStart120>, String> {
        let mut handler = InRegion {
            region,
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(structure.to_owned()),
            Value::I64(world_seed),
            Value::I32(chunk[0]),
            Value::I32(chunk[1]),
        ];
        let values = self.call_values("structureStart", &args, &mut handler)?;
        match values.as_slice() {
            [Value::I64(0), ..] => Ok(None),
            [Value::I64(handle), Value::I32s(at), Value::I32s(boxes)] if at.len() == 3 => {
                Ok(Some(StructureStart120 {
                    handle: *handle,
                    position: [at[0], at[1], at[2]],
                    boxes: boxes
                        .chunks_exact(6)
                        .map(|b| [b[0], b[1], b[2], b[3], b[4], b[5]])
                        .collect(),
                }))
            }
            other => Err(format!("structureStart: answer {other:?}")),
        }
    }

    /// A kept start placed in the chunk Horizon is decorating (`StructureStart.placeInChunk`,
    /// the decoration random at the structure's index and step), its blocks going to `region`.
    #[allow(clippy::too_many_arguments)]
    pub fn structure_place(
        &mut self,
        region: &mut dyn Region120,
        dimension: &str,
        handle: i64,
        world_seed: i64,
        chunk: [i32; 2],
        index: i32,
        step: i32,
    ) -> Result<bool, String> {
        let mut handler = InRegion {
            region,
            log: self.log.clone(),
        };
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I64(handle),
            Value::I64(world_seed),
            Value::I32(chunk[0]),
            Value::I32(chunk[1]),
            Value::I32(index),
            Value::I32(step),
        ];
        let values = self.call_values("structurePlace", &args, &mut handler)?;
        Ok(matches!(values.first(), Some(Value::Bool(true))))
    }

    /// Places a mod's placed feature in the chunks Horizon's generator is decorating, as
    /// vanilla's `applyBiomeDecoration` would (`PlacedFeature.placeWithBiomeCheck`, its random
    /// seeded as vanilla seeds it): the mod's own feature and placement code. Whether it placed
    /// anything.
    pub fn place_feature(
        &mut self,
        region: &mut dyn Region120,
        place: &PlaceFeature,
    ) -> Result<bool, String> {
        let mut handler = InRegion {
            region,
            log: self.log.clone(),
        };
        let args = [
            Value::Str(place.dimension.clone()),
            Value::Str(place.feature.clone()),
            Value::I64(place.world_seed),
            Value::I32(place.chunk[0]),
            Value::I32(place.chunk[1]),
            Value::I32(place.index),
            Value::I32(place.step),
            Value::I32(place.origin[0]),
            Value::I32(place.origin[1]),
            Value::I32(place.origin[2]),
        ];
        let values = self.call_values("placeFeature", &args, &mut handler)?;
        Ok(matches!(values.first(), Some(Value::Bool(true))))
    }

    /// The keys the 1.20.1 mods' key bindings are set to, as GLFW's key codes.
    pub fn mod_keys(&mut self, world: &dyn World120) -> Result<Vec<i32>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("modKeys", &[], &mut handler)?;
        match values.first() {
            Some(Value::I32s(keys)) => Ok(keys.clone()),
            other => Err(format!("modKeys: answer 0 is {other:?}")),
        }
    }

    /// `uuid`'s player pressed (`down`) or let go of a key the mods bind (GLFW's code), while
    /// playing: their next client tick reads it ([`Runtime120::server_tick`]).
    pub fn key_press(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        key: i32,
        down: bool,
    ) -> Result<(), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(uuid.to_owned()),
            Value::Str(name.to_owned()),
            Value::I32(key),
            Value::Bool(down),
        ];
        self.call_values("keyPress", &args, &mut handler)
            .map(|_| ())
    }

    /// A player's click, wheel or key for the mods' client half (`Input120`), before the game does
    /// anything with it: whether a mod took it, whether the arm swings then, and what its server
    /// half did (`state` and `input` as platform121's).
    pub fn client_input(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        state: &str,
        input: &str,
    ) -> Result<(bool, bool, InputDone), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [uuid, name, state, input].map(|a| Value::Str(a.into()));
        let values = self.call_values("clientInput", &args, &mut handler)?;
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        match values.as_slice() {
            [Value::Bool(taken), Value::Bool(swing)] => Ok((*taken, *swing, done)),
            other => Err(format!("clientInput: unexpected answer {other:?}")),
        }
    }

    /// `player` goes on using what they hold (a bow drawn), or lets go of it: whether they still use it, and the
    /// inventory slots that changed (40 the off hand; `None`: empty).
    #[allow(clippy::type_complexity)]
    /// The tooltip mods' lines ([`Self::tooltip`]) as a player holds `key` (GLFW's) over the stack in a screen, one
    /// tick of it (Ponder counts them).
    pub fn tooltip_held(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        snbt: &str,
        flags: u8,
        key: i32,
    ) -> Result<(String, String, InputDone), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let mut args = [player.0, player.1, dimension, snbt].map(|a| Value::Str(a.into())).to_vec();
        args.extend([Value::I32(i32::from(flags)), Value::I32(key)]);
        let values = self.call_values("tooltipHeld", &args, &mut handler)?;
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        match values.as_slice() {
            [Value::Str(hover), Value::Str(after), ..] => Ok((hover.clone(), after.clone(), done)),
            other => Err(format!("tooltipHeld: answer {other:?}")),
        }
    }

    pub fn use_held(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        state: &str,
        release: bool,
    ) -> Result<(bool, Vec<(usize, Option<String>)>, InputDone), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::Str(state.into()),
            Value::Bool(release),
        ];
        let values = self.call_values("useHeld", &args, &mut handler)?;
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        match values.as_slice() {
            [Value::Str(using), Value::Str(changed)] => {
                let changed: std::collections::BTreeMap<String, String> =
                    serde_json::from_str(changed).map_err(|e| format!("useHeld: {e}"))?;
                let slots = changed
                    .into_iter()
                    .filter_map(|(slot, stack)| Some((slot.parse().ok()?, (!stack.is_empty()).then_some(stack))))
                    .collect();
                Ok((using == "true", slots, done))
            }
            other => Err(format!("useHeld: unexpected answer {other:?}")),
        }
    }

    /// Whether the mods' client half hears clicks, buttons and the wheel.
    pub fn hears_input(&mut self) -> bool {
        matches!(
            self.call_answers("hearsInput", &[]).as_deref(),
            Ok([Value::Bool(true)])
        )
    }

    /// For tests: registers (once) a key binding on K and a client-tick listener counting its
    /// clicks, through Fabric's own API; gives the clicks counted so far.
    pub fn key_probe(&mut self, world: &dyn World120) -> Result<i32, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        match self.call_values("keyProbe", &[], &mut handler)?.first() {
            Some(Value::I32(n)) => Ok(*n),
            other => Err(format!("keyProbe: answer 0 is {other:?}")),
        }
    }

    /// A player is about to be hurt by `damage_type`: what mods inject into its `hurt` (the
    /// library mods' hurt events). True when one canceled the hit. It reads no blocks: it is
    /// asked from inside Horizon's damage code, which holds the world.
    pub fn player_hurt(
        &mut self,
        uuid: &str,
        name: &str,
        dimension: &str,
        damage_type: &str,
        amount: f32,
    ) -> Result<bool, String> {
        let values = self.call_answers(
            "playerHurt",
            &[
                Value::Str(uuid.to_owned()),
                Value::Str(name.to_owned()),
                Value::Str(dimension.to_owned()),
                Value::Str(damage_type.to_owned()),
                Value::F64(f64::from(amount)),
            ],
        )?;
        Ok(matches!(values.first(), Some(Value::Bool(true))))
    }

    /// One of Horizon's vanilla mobs of `kind` at `pos` is about to be hurt by `amount` of
    /// `damage_type` (`by_player`: a player's attack): Fabric's `ALLOW_DAMAGE` and what mods
    /// inject into `hurt`, on a stand-in of the type. `(cancelled, listened)`: `listened` is
    /// false when no mod listens to any mob's hurt.
    #[allow(clippy::too_many_arguments)]
    pub fn mob_hurt(
        &mut self,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        damage_type: &str,
        amount: f32,
        by_player: bool,
    ) -> Result<(bool, bool), String> {
        let values = self.call_answers(
            "mobHurt",
            &[
                Value::Str(dimension.to_owned()),
                Value::Str(kind.to_owned()),
                Value::F64(pos[0]),
                Value::F64(pos[1]),
                Value::F64(pos[2]),
                Value::Str(damage_type.to_owned()),
                Value::F64(f64::from(amount)),
                Value::I32(i32::from(by_player)),
            ],
        )?;
        match values.as_slice() {
            [Value::Bool(cancelled), Value::Bool(listened)] => Ok((*cancelled, *listened)),
            other => Err(format!("mobHurt: answers {other:?}")),
        }
    }

    /// One of Horizon's vanilla mobs of `kind` died at `pos` of `damage_type`, killed by player
    /// `killer` (uuid, name) when there is one: Fabric's `AFTER_DEATH` and what mods inject into
    /// `die`, on a stand-in of the type. What they spawned (drops).
    pub fn mob_died(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        damage_type: &str,
        killer: Option<(&str, &str)>,
    ) -> Result<Vec<SpawnItem>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let (uuid, name) = killer.unwrap_or(("", ""));
        self.call_values(
            "mobDied",
            &[
                Value::Str(dimension.to_owned()),
                Value::Str(kind.to_owned()),
                Value::F64(pos[0]),
                Value::F64(pos[1]),
                Value::F64(pos[2]),
                Value::Str(damage_type.to_owned()),
                Value::Str(uuid.to_owned()),
                Value::Str(name.to_owned()),
            ],
            &mut handler,
        )?;
        Ok(std::mem::take(&mut handler.spawned))
    }

    /// A player died of `damage_type`: what mods inject into its `die`. How many handlers ran.
    pub fn player_died(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        dimension: &str,
        damage_type: &str,
    ) -> Result<i32, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(
            "playerDied",
            &[
                Value::Str(uuid.to_owned()),
                Value::Str(name.to_owned()),
                Value::Str(dimension.to_owned()),
                Value::Str(damage_type.to_owned()),
            ],
            &mut handler,
        )?;
        Ok(match values.first() {
            Some(Value::I32(n)) => *n,
            _ => 0,
        })
    }

    /// Horizon's player `uuid` left the game: their screen closes, the mods hear Fabric's
    /// `ServerPlayConnectionEvents.DISCONNECT`, and the mirror forgets them. False when the
    /// mods never met them.
    /// The game tests the mods bring whose name has `only` in it (`GameTests120`), in `world`, which
    /// should be empty: a line each, `PASS name` or `FAIL name: why`.
    pub fn game_tests(&mut self, world: &dyn World120, only: &str) -> Result<Vec<String>, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values =
            self.call_values("gameTests", &[Value::Str(only.to_owned())], &mut handler)?;
        match values.first() {
            Some(Value::Str(lines)) => Ok(lines.lines().map(str::to_owned).collect()),
            other => Err(format!("gameTests: answer 0 is {other:?}")),
        }
    }

    /// A player goes from one dimension to another: about to (`before`), or there. What the mods made of it, as JSON:
    /// `cancel`, the `slots` they changed, the `mode`.
    pub fn player_travels(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        (from, to): (&str, &str),
        before: bool,
        state: &str,
    ) -> Result<(String, InputDone), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let mut args = [player.0, player.1, from, to].map(|a| Value::Str(a.into())).to_vec();
        args.extend([Value::Bool(before), Value::Str(state.into())]);
        let values = self.call_values("playerTravels", &args, &mut handler)?;
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        match values.into_iter().next() {
            Some(Value::Str(json)) => Ok((json, done)),
            other => Err(format!("playerTravels: answer {other:?}")),
        }
    }

    /// Which of Horizon's events (`names`) some mod listens to.
    pub fn listened_events(&mut self, names: &[&str]) -> Result<Vec<String>, String> {
        match self.call_answers("listened", &[Value::Strs(names.iter().map(|n| (*n).to_owned()).collect())])?.first() {
            Some(Value::Strs(names)) => Ok(names.clone()),
            Some(Value::Null) => Ok(Vec::new()),
            other => Err(format!("listened: answer {other:?}")),
        }
    }

    /// How many global loot modifiers the mods have (Forge's).
    pub fn loot_modifiers(&mut self) -> Result<i32, String> {
        match self.call_answers("lootModifiers", &[])?.first() {
            Some(Value::I32(n)) => Ok(*n),
            other => Err(format!("lootModifiers: answer {other:?}")),
        }
    }

    /// One of Horizon's events told to the mods as their loader's (`Event120`): `json` what Horizon says of it; the answer
    /// what they changed (JSON, `{}` for nothing), and what their code did to the world.
    pub fn event(&mut self, world: &dyn World120, dimension: &str, name: &str, json: &str) -> Result<(String, InputDone), String> {
        let args = [dimension, name, json].map(|a| Value::Str(a.into()));
        let (values, done) = self.doing(world, "event", &args)?;
        match values.into_iter().next() {
            Some(Value::Str(out)) => Ok((out, done)),
            other => Err(format!("event: answer {other:?}")),
        }
    }

    /// Horizon's roll of loot table `table` (`items`, 1.20.1 item NBT) after the mods' global loot modifiers: `block` the
    /// block broken and where, `entity` the mob that died, `player` who did it with `tool`, `explosion` its radius.
    #[allow(clippy::too_many_arguments)]
    pub fn modify_loot(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        table: &str,
        origin: [f64; 3],
        block: Option<(&str, [i32; 3])>,
        entity: Option<&str>,
        player: Option<&str>,
        tool: Option<&str>,
        explosion: Option<f32>,
        items: Vec<String>,
    ) -> Result<(Vec<String>, InputDone), String> {
        let (state, at) = block.unwrap_or(("", [0, 0, 0]));
        let text = |t: Option<&str>| Value::Str(t.unwrap_or_default().to_owned());
        let mut args = vec![text(Some(dimension)), text(Some(table))];
        args.extend(origin.map(Value::F64));
        args.push(text(Some(state)));
        args.extend(at.map(Value::I32));
        args.extend([text(entity), text(player), text(tool)]);
        args.extend([Value::F64(explosion.map_or(-1.0, f64::from)), Value::Strs(items)]);
        let (values, done) = self.doing(world, "modifyLoot", &args)?;
        match values.into_iter().next() {
            Some(Value::Strs(items)) => Ok((items, done)),
            other => Err(format!("modifyLoot: answer {other:?}")),
        }
    }

    /// A call, its answer and what it did to the world.
    fn doing(&mut self, world: &dyn World120, command: &str, args: &[Value]) -> Result<(Vec<Value>, InputDone), String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(command, args, &mut handler)?;
        let done = InputDone {
            set: std::mem::take(&mut handler.set),
            block_entities: std::mem::take(&mut handler.block_entities),
            spawned: std::mem::take(&mut handler.spawned),
        };
        Ok((values, done))
    }

    pub fn player_left(&mut self, world: &dyn World120, uuid: &str) -> Result<bool, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values =
            self.call_values("playerLeft", &[Value::Str(uuid.to_owned())], &mut handler)?;
        Ok(matches!(values.first(), Some(Value::Bool(true))))
    }

    /// A player attacks or uses one of the mods' entities (`Mirror120.entityAction`): the
    /// mods' code runs it as 1.20.1's `ServerPlayer.attack` / `handleInteract` would. The
    /// answer is as a use of an item's: taken or not, the held stack after, what it set and
    /// dropped (a mob's loot, a sheared moobloom's flowers).
    pub fn entity_action(
        &mut self,
        world: &dyn World120,
        a: &EntityAction,
    ) -> Result<UsedItem, String> {
        let args: Vec<Value> = [
            Value::Str(a.uuid.clone()),
            Value::Str(a.name.clone()),
            Value::Str(a.dimension.clone()),
            Value::I32(a.id),
            Value::Bool(a.attack),
            Value::I32(i32::from(a.off_hand)),
            Value::Str(a.held.clone()),
            Value::Bool(a.creative),
            Value::Bool(a.sneaking),
            Value::I32(a.ticks),
            Value::F64(a.location[0]),
            Value::F64(a.location[1]),
            Value::F64(a.location[2]),
        ]
        .into_iter()
        .chain(stance_values(a.stance))
        .collect();
        self.used("entityAction", &args, world)
    }

    /// A player right-clicks with a mod's item at nothing ([`UseItem`]): 1.20.1's own
    /// `ServerPlayerGameMode.useItem`. A use held over many ticks (eating, a bow) is let go and
    /// passed: Horizon runs those itself.
    pub fn use_item(&mut self, world: &dyn World120, u: &UseItem) -> Result<UsedItem, String> {
        let args: Vec<Value> = [
            Value::Str(u.uuid.clone()),
            Value::Str(u.name.clone()),
            Value::Str(u.dimension.clone()),
            Value::I32(i32::from(u.off_hand)),
            Value::Str(u.held.clone()),
            Value::Bool(u.creative),
        ]
        .into_iter()
        .chain(stance_values(u.stance))
        .collect();
        self.used("useItem", &args, world)
    }

    /// A call answered as useItem answers: the result code, the held item after, a menu opened.
    fn used(
        &mut self,
        method: &str,
        args: &[Value],
        world: &dyn World120,
    ) -> Result<UsedItem, String> {
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(method, args, &mut handler)?;
        let result = match values.first() {
            Some(Value::I32(code)) => *code,
            other => return Err(format!("{method}: answer 0 is {other:?}")),
        };
        let text = |i: usize| {
            values
                .get(i)
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_owned()
        };
        let kind = text(2);
        Ok(UsedItem {
            result,
            held: text(1),
            opened: (!kind.is_empty()).then(|| OpenedMenu {
                kind,
                title: text(3),
            }),
            given: match values.get(4) {
                Some(Value::Strs(given)) => given.clone(),
                _ => Vec::new(),
            },
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// A player breaks a block ([`BreakBlock`]): a 1.20.1 mod's, by 1.20.1's own code, or
    /// another, with Fabric's break events around Horizon's own break.
    pub fn break_block(&mut self, world: &dyn World120, b: &BreakBlock) -> Result<Broke, String> {
        let how = match b.how {
            BreakHow::Theirs => 0,
            BreakHow::Before => 1,
            BreakHow::After => 2,
        };
        let args: Vec<Value> = [
            Value::Str(b.uuid.clone()),
            Value::Str(b.name.clone()),
            Value::Str(b.dimension.clone()),
            Value::I32(b.pos[0]),
            Value::I32(b.pos[1]),
            Value::I32(b.pos[2]),
            Value::Str(b.state.clone()),
            Value::Str(b.held.clone()),
            Value::Bool(b.creative),
        ]
        .into_iter()
        .chain(stance_values(b.stance))
        .chain([Value::I32(how)])
        .collect();
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("breakBlock", &args, &mut handler)?;
        let goes = match values.first() {
            Some(Value::I32(code)) => *code != 0,
            other => return Err(format!("breakBlock: answer 0 is {other:?}")),
        };
        Ok(Broke {
            goes,
            held: values
                .get(1)
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_owned(),
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// Horizon's explosion of `radius` takes the mods' block at `pos` (`Mirror120.explodeBlock`):
    /// its own code drops what it drops (a LibMultiPart container its parts) and removes it.
    /// `decay`: the blast decays its loot (`DESTROY_WITH_DECAY`). What it set, changed and
    /// dropped, as a tick's.
    pub fn explode_block(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        radius: f32,
        decay: bool,
    ) -> Result<Ticked, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::F64(f64::from(radius)),
            Value::Bool(decay),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("explodeBlock", &args, &mut handler)?;
        Ok(Ticked {
            ticked: match values.first() {
                Some(Value::I32(n)) => *n,
                _ => 0,
            },
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// A Horizon hopper (or dropper) pushes one item into the mods' block at `pos` through
    /// `face` (`Direction.get3DDataValue`: the side of the block the hopper touches), by the
    /// block's item storage (Fabric Transfer API's `ItemStorage.SIDED`, as its patch of
    /// vanilla's `ejectItems` asks). `stacks` are the hopper's slots in order, each item,
    /// count and damage; [`Hopper::Moved`] carries the index of the slot whose item went in.
    pub fn hopper_insert(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        face: u8,
        stacks: &[Option<(&str, i32, i32)>],
    ) -> Result<Moved<usize>, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::I32(i32::from(face)),
            Value::Str(stacks_json(stacks)),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("hopperInsert", &args, &mut handler)?;
        let hopper = match values.first() {
            Some(Value::I32(i)) if *i >= 0 => Hopper::Moved(*i as usize),
            Some(Value::I32(-1)) => Hopper::Nothing,
            Some(Value::I32(_)) => Hopper::NoStorage,
            other => return Err(format!("hopperInsert: answer 0 is {other:?}")),
        };
        Ok(Moved {
            hopper,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// A Horizon hopper pulls one item out of the mods' block at `pos` through `face`: the
    /// first it offers that the hopper has room for (`any_room`: an empty slot; else one of
    /// `partial`, its stacks not full yet). [`Hopper::Moved`] carries the item as 1.20.1 NBT.
    pub fn hopper_extract(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        face: u8,
        any_room: bool,
        partial: &[(&str, i32, i32)],
    ) -> Result<Moved<String>, String> {
        let partial: Vec<Option<(&str, i32, i32)>> = partial.iter().copied().map(Some).collect();
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::I32(i32::from(face)),
            Value::Bool(any_room),
            Value::Str(stacks_json(&partial)),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("hopperExtract", &args, &mut handler)?;
        let hopper = match (values.first(), values.get(1).and_then(Value::as_str)) {
            (Some(Value::I32(0)), Some(item)) if !item.is_empty() => Hopper::Moved(item.to_owned()),
            (Some(Value::I32(-1)), _) => Hopper::Nothing,
            (Some(Value::I32(_)), _) => Hopper::NoStorage,
            (other, _) => return Err(format!("hopperExtract: answer 0 is {other:?}")),
        };
        Ok(Moved {
            hopper,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
        })
    }

    /// What a screen's drawing records, as the frame JSON Horizon's screen drawing reads.
    /// Proves the recording works: the mixins on `GuiGraphics` bound, and the operations carry
    /// what the drawing needs. No mod, screen or window is involved.
    pub fn screen_probe(&mut self) -> Result<String, String> {
        self.call_with("screenProbe", &[])
    }

    /// The shape of each block at `positions` (x, y, z each), as the mod gives it at that
    /// position: one box list per position, inside the block. Empty where the mod answered
    /// with no shape at all, which is also what a block with nothing there answers.
    ///
    /// A block whose shape is its block entity's (every LibMultiPart container, so every Wired
    /// Redstone cable) has no shape in the registry: the exporter asks each state with no world
    /// and no block entity, and the answer there is nothing. This is how Horizon gets the real
    /// one.
    pub fn block_shapes(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Vec<Vec<[f64; 6]>>, String> {
        self.shapes("blockShapes", world, dimension, positions)
    }

    /// What the block at each of `positions` is to walk into (`getCollisionShape`), as
    /// [`Self::block_shapes`] gives the outline.
    pub fn collision_shapes(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Vec<Vec<[f64; 6]>>, String> {
        self.shapes("collisionShapes", world, dimension, positions)
    }

    /// Of the blocks at `positions`, those whose shape isn't what the runtime last gave, as
    /// [`crate::mirror121::Mirror121::block_shapes_in_world`]. `states`: the state id Horizon has at each.
    pub fn shapes_changed(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        states: &[i32],
    ) -> Result<Vec<ShapeTold>, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I32s(states.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("shapesChanged", &args, &mut handler)?;
        shapes_told(&values, positions)
    }

    /// The redstone the block at each of `positions` gives toward each side: per position
    /// `getSignal` for the six sides in vanilla's order (down, up, north, south, west, east;
    /// the side as vanilla passes it), then `getDirectSignal` for the same.
    pub fn block_signals(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Vec<[u8; 12]>, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("blockSignals", &args, &mut handler)?;
        let Some(Value::I32s(flat)) = values.first() else {
            return Err(format!("blockSignals: answer 0 is {:?}", values.first()));
        };
        Ok(flat
            .chunks_exact(12)
            .map(|c| std::array::from_fn(|i| c[i].clamp(0, 15) as u8))
            .collect())
    }

    /// The mods' block states that are redstone sources (`isSignalSource`).
    pub fn signal_sources(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("signalSources", &[])?.first() {
            Some(Value::Strs(states)) => Ok(states.clone()),
            other => Err(format!("signalSources: answer 0 is {other:?}")),
        }
    }

    fn shapes(
        &mut self,
        call: &str,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Vec<Vec<[f64; 6]>>, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
        ];
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values(call, &args, &mut handler)?;
        let flat = match values.first() {
            Some(Value::F64s(v)) => v,
            other => return Err(format!("blockShapes: answer 0 is {other:?}")),
        };
        let mut out = Vec::with_capacity(positions.len() / 3);
        let mut at = 0usize;
        while at < flat.len() {
            let boxes = flat[at] as usize;
            at += 1;
            let end = at
                .checked_add(boxes.checked_mul(6).ok_or("blockShapes: too many boxes")?)
                .ok_or("blockShapes: too many boxes")?;
            if end > flat.len() {
                return Err("blockShapes: a box list runs past the answer".into());
            }
            out.push(
                flat[at..end]
                    .chunks_exact(6)
                    .map(|b| [b[0], b[1], b[2], b[3], b[4], b[5]])
                    .collect(),
            );
            at = end;
        }
        Ok(out)
    }

    /// A player's right-click on a block, run by the mods' code in the 1.20.1 runtime with
    /// `world` as its world.
    pub fn use_block(&mut self, world: &dyn World120, used: &UseBlock) -> Result<Used, String> {
        let args = [
            Value::Str(used.uuid.clone()),
            Value::Str(used.name.clone()),
            Value::Str(used.dimension.clone()),
            Value::I32(used.pos[0]),
            Value::I32(used.pos[1]),
            Value::I32(used.pos[2]),
            Value::I32(used.face.into()),
            Value::F64(used.hit[0]),
            Value::F64(used.hit[1]),
            Value::F64(used.hit[2]),
            Value::I32(used.hand.into()),
            Value::Str(used.item.clone()),
            Value::I32(used.count),
            Value::I32(used.damage),
            Value::Bool(used.creative),
        ]
        .into_iter()
        .chain(stance_values(used.stance))
        .collect::<Vec<_>>();
        let mut handler = InWorld {
            world,
            set: Vec::new(),
            block_entities: Vec::new(),
            spawned: Vec::new(),
            log: self.log.clone(),
        };
        let values = self.call_values("useBlock", &args, &mut handler)?;
        let int_at = |i: usize| match values.get(i) {
            Some(Value::I32(v)) => Ok(*v),
            other => Err(format!("useBlock: answer {i} is {other:?}")),
        };
        Ok(Used {
            result: int_at(0)?,
            item: values
                .get(1)
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_owned(),
            count: int_at(2)?,
            damage: int_at(3)?,
            set: std::mem::take(&mut handler.set),
            block_entities: handler.take_block_entities(),
            spawned: std::mem::take(&mut handler.spawned),
            opened: values
                .get(4)
                .and_then(Value::as_str)
                .filter(|kind| !kind.is_empty())
                .map(|kind| OpenedMenu {
                    kind: kind.to_owned(),
                    title: values
                        .get(5)
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .to_owned(),
                }),
        })
    }
}

#[cfg(test)]
mod section_tests {
    use super::*;

    /// Each block of the answer is the one that stands there, whatever order the kinds come in.
    #[test]
    fn a_section_names_every_block_of_it() {
        let stands = |x: i32, y: i32, z: i32| match (x, y, z) {
            (-15, 65, 32) => "minecraft:chest[facing=east]".to_owned(),
            (_, y, _) if y < 70 => "minecraft:stone".to_owned(),
            (x, _, z) if (x + z) % 2 == 0 => "minecraft:vine".to_owned(),
            _ => "minecraft:air".to_owned(),
        };
        let [Value::Strs(kinds), Value::Bytes(blocks)] = &section([-16, 64, 32], stands)[..] else {
            panic!("the kinds and the blocks");
        };
        assert_eq!(kinds.len(), 4);
        let mut i = 0;
        for y in 64..80 {
            for z in 32..48 {
                for x in -16..0 {
                    let kind = usize::from(u16::from_le_bytes([blocks[i], blocks[i + 1]]));
                    assert_eq!(kinds[kind], stands(x, y, z), "{x} {y} {z}");
                    i += 2;
                }
            }
        }
        assert_eq!(i, blocks.len());
    }
}

#[cfg(test)]
mod old_snbt_tests {
    #[test]
    fn a_line_break_is_itself_and_the_quote_stays_escaped() {
        let old = |s: &str| super::old_snbt(s.to_owned());
        assert_eq!(old(r#"{text:"a\nb\\n \"c\" \u0041"}"#), "{text:\"a\nb\\\\n \\\"c\\\" A\"}");
        assert_eq!(old("{a:1}"), "{a:1}");
    }
}

#[cfg(test)]
mod numbered_section_tests {
    use super::{section, section_numbered};

    /// A section read by numbers says the same blocks as one read by names, two numbers of one name and places without a
    /// number among them, and asks each number's name once.
    #[test]
    fn a_section_by_numbers_is_the_one_by_names() {
        let number = |x: i32, y: i32, z: i32| (x != 15).then(|| ((x / 3 + y * z) % 5) as u32);
        let name = |x, y, z| match number(x, y, z) {
            None => "minecraft:air".to_owned(),
            Some(n @ 0..=2) => format!("minecraft:block_{n}[axis=y]"),
            Some(_) => "minecraft:stone".to_owned(),
        };
        let asked = std::cell::Cell::new(0);
        let by_numbers = section_numbered([0, 0, 0], number, |x, y, z| {
            asked.set(asked.get() + u32::from(number(x, y, z).is_some()));
            name(x, y, z)
        });
        assert_eq!(by_numbers, section([0, 0, 0], name));
        assert_eq!(asked.get(), 5);
    }
}
