//! Horizon's side of the 1.21.1 world mirror (docs/java-bridge-121.md, M2): while the runtime
//! runs a call in the world (a block placed, a block used, block entities ticked) it asks
//! Horizon for the blocks and block entities it reads ([`World120`], the same trait as 1.20.1's:
//! the answers are by block state name), and tells it what the mods' code did (blocks set, block
//! entities changed, items dropped), which comes back as an [`Outcome`] for Horizon to apply.
//!
//! The names of states are 1.21.1's (`BlockStateParser`'s spelling); 26.3's are Horizon's own to
//! convert, as they are for 1.20.1.

use crate::boot121::Runtime121;
use crate::mirror120::{PlayedSound, SentParticles, SetBlock, SetBlockEntity, SpawnItem, World120};
use crate::peer::{Handler, Peer};
use crate::wire::Value;

/// What the mods' code did during a call, in order, for Horizon to apply.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Outcome {
    pub set: Vec<SetBlock>,
    pub block_entities: Vec<SetBlockEntity>,
    pub spawned: Vec<SpawnItem>,
    /// Vanilla's other entities the mods put into the world (an arrow, a minecart): the dimension and
    /// the entity as 1.21.1 saves it.
    pub added: Vec<(String, String)>,
    /// The payloads mods sent players (`ServerPlayNetworking.send`), for Horizon to deliver to
    /// their client halves.
    pub packets: Vec<Packet121>,
    /// The payloads the mods' client half sent (`ClientPlayNetworking.send`), for Horizon to give
    /// the receivers of the server half (`player` is empty: whoever's client half it is).
    pub server_packets: Vec<Packet121>,
    /// Advancement criteria the mods' code met for a player (`award`: a mod's own trigger):
    /// the player's UUID, the advancement and the criterion.
    pub advancements: Vec<(String, String, String)>,
    /// What the mods' code did to the scoreboard, as the command that does it in Horizon's
    /// (`scoreboard objectives add`, `scoreboard players set`).
    pub scoreboard: Vec<String>,
    /// What the mods' code did to Horizon's own entities it found (`HorizonEntities121`).
    pub entities: Vec<EntityChange>,
    /// The players on the mods' entities, by UUID, after their tick.
    pub riding: Vec<(String, Riding)>,
    /// Boxes of the mods' entities near the players that they bump into and stand on: the entity
    /// and which of its boxes, and the box now (`Solids121`).
    pub solids: Vec<crate::riding::Solid>,
    /// How far the mods' blocks moved players that stood on them (a belt), by UUID.
    pub carried: Vec<(String, [f64; 3])>,
    /// What the mods' code did to players, by UUID (`PlayerWatch121`'s JSON).
    pub players: Vec<(String, String)>,
}

pub use crate::riding::Riding;

/// A change the mods' code made to one of Horizon's entities, by its id.
#[derive(Clone, Debug, PartialEq)]
pub enum EntityChange {
    /// Gone (taken, discarded).
    Removed(i32),
    /// A dropped item's stack now (SNBT; empty: none left).
    Item(i32, String),
    /// Hurt by this much, of this damage type.
    Hurt(i32, f32, String),
    /// Moved to here, moving so.
    Moved(i32, [f64; 3], [f64; 3]),
}

/// A custom payload a mod sent a player: its channel id and the bytes of the payload as the mod's
/// codec writes them.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Packet121 {
    pub player: String,
    pub channel: String,
    pub body: Vec<u8>,
}

/// What a payload for the mods' server half did.
#[derive(Clone, Debug, PartialEq)]
pub struct Received121 {
    /// Whether a receiver took it.
    pub taken: bool,
    /// The player's inventory slots it changed (as [`ScreenInput121::slots`]; 40 is the off hand).
    pub slots: Vec<(usize, Option<String>)>,
    pub outcome: Outcome,
}

/// `{slot: SNBT, or "" for emptied}`, by slot.
fn changed_slots(json: &str) -> Result<Vec<(usize, Option<String>)>, String> {
    let changed: std::collections::BTreeMap<usize, String> =
        serde_json::from_str(json).map_err(|e| format!("the changed slots don't read: {e}"))?;
    Ok(changed
        .into_iter()
        .map(|(slot, snbt)| (slot, (!snbt.is_empty()).then_some(snbt)))
        .collect())
}

/// What an input on a screen did.
#[derive(Clone, Debug, PartialEq)]
pub struct ScreenInput121 {
    /// Whether the screen is still open.
    pub open: bool,
    /// The player's inventory slots it changed (0 to 35, hotbar first), each the stack now there
    /// as item SNBT, or `None` for a slot it emptied.
    pub slots: Vec<(usize, Option<String>)>,
    /// What the mods' code did in the world.
    pub outcome: Outcome,
}

/// A player's use of an item on a block: the game's result and what the call did.
#[derive(Clone, Debug, PartialEq)]
pub struct Used121 {
    /// The player's other slots it changed (as [`ScreenInput121::slots`]; 36 to 39 the armour from the feet up, 40 the
    /// off hand).
    pub slots: Vec<(usize, Option<String>)>,
    /// 0 passed (Horizon may try the item's own use), 1 consumed, 2 consumed with the arm swung.
    pub result: i32,
    /// The held item after, and its count.
    pub item: String,
    pub count: i32,
    /// The menu the click opened (its type, its title as JSON), if one.
    pub menu: Option<(String, String)>,
    pub outcome: Outcome,
}

fn int(args: &[Value], i: usize) -> Result<i32, String> {
    match args.get(i) {
        Some(Value::I32(v)) => Ok(*v),
        other => Err(format!("argument {i}: an int expected, not {other:?}")),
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

struct InWorld<'a> {
    world: &'a dyn World120,
    out: Outcome,
    log: crate::child::Log,
}

/// A call that reads nothing of Horizon's world (the commands' names).
struct NoWorld;

impl Handler for NoWorld {
    fn call(&mut self, _: &mut Peer, method: &str, _: Vec<Value>) -> Result<Vec<Value>, String> {
        Err(format!("Horizon has no {method} here"))
    }

    fn event(&mut self, _: &mut Peer, _: &str, _: Vec<Value>) {}
}

impl Handler for InWorld<'_> {
    fn call(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) -> Result<Vec<Value>, String> {
        let dimension = text(&args, 0)?;
        match method {
            "blockState" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .block_state(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            "loaded" => match args.get(1) {
                Some(Value::I32s(chunks)) => Ok(vec![Value::I32s(self.world.chunks_loaded(dimension, chunks))]),
                other => Err(format!("loaded: {other:?}")),
            },
            "entitiesTick" => match args.get(1) {
                Some(Value::I32s(chunks)) => Ok(vec![Value::I32s(self.world.entities_tick(dimension, chunks))]),
                other => Err(format!("entitiesTick: {other:?}")),
            },
            "entitiesIn" => {
                let bounds = [
                    float(&args, 1)?,
                    float(&args, 2)?,
                    float(&args, 3)?,
                    float(&args, 4)?,
                    float(&args, 5)?,
                    float(&args, 6)?,
                ];
                let near = self.world.entities_in(dimension, bounds);
                let mut numbers = Vec::with_capacity(near.len() * 4);
                for e in &near {
                    numbers.extend([e.pos[0], e.pos[1], e.pos[2], f64::from(e.health)]);
                }
                Ok(vec![
                    Value::I32s(near.iter().map(|e| e.id).collect()),
                    Value::Strs(near.iter().map(|e| e.kind.clone()).collect()),
                    Value::F64s(numbers),
                    Value::Strs(near.into_iter().map(|e| e.stack).collect()),
                ])
            }
            "light" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                let light = self.world.light(dimension, x, y, z).unwrap_or(0xF0);
                Ok(vec![Value::I32(i32::from(light))])
            }
            "structureTakes" => {
                let pos = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(vec![Value::Bool(self.world.takes_biome(pos))])
            }
            "height" => {
                let heightmap = text(&args, 1)?;
                let (x, z) = (int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .height(dimension, heightmap, x, z)
                        .map_or(Value::Null, Value::I32),
                ])
            }
            "heights" => {
                let chunk = [int(&args, 2)?, int(&args, 3)?];
                Ok(vec![self.world.heights(dimension, text(&args, 1)?, chunk).map_or(Value::Null, Value::I32s)])
            }
            "biome" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .biome(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            "blockStates" => {
                let Some(Value::I32s(positions)) = args.get(1) else {
                    return Err("blockStates: no positions".into());
                };
                let name = |p: &[i32; 3]| self.world.block_state(dimension, p[0], p[1], p[2]).unwrap_or_else(|| "minecraft:air".into());
                // Few kinds in one place: each is named once.
                let mut kinds: Vec<(u32, String)> = Vec::new();
                let states = positions
                    .as_chunks::<3>()
                    .0
                    .iter()
                    .map(|p| {
                        let Some(number) = self.world.state_number(dimension, p[0], p[1], p[2]) else {
                            return name(p);
                        };
                        if let Some((_, known)) = kinds.iter().find(|(n, _)| *n == number) {
                            return known.clone();
                        }
                        let new = name(p);
                        kinds.push((number, new.clone()));
                        new
                    })
                    .collect();
                Ok(vec![Value::Strs(states)])
            }
            "baseHeight" => {
                let Some(Value::Str(kind)) = args.get(1) else {
                    return Err("baseHeight: no heightmap".into());
                };
                Ok(vec![
                    self.world
                        .base_height(dimension, kind, int(&args, 2)?, int(&args, 3)?)
                        .map_or(Value::Null, Value::I32),
                ])
            }
            "structuresAt" => {
                let pos = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                Ok(vec![Value::Strs(self.world.structures_at(dimension, pos))])
            }
            "section" => {
                let at = [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?];
                let mut whole = Box::new([0u32; 4096]);
                let read = self.world.section_numbers(dimension, at, &mut whole);
                // Each kind of block is named once.
                let mut answer = crate::mirror120::section_numbered(
                    at,
                    |x, y, z| match read {
                        true => Some(whole[((y & 15) << 8 | (z & 15) << 4 | x & 15) as usize]),
                        false => self.world.state_number(dimension, x, y, z),
                    },
                    |x, y, z| self.world.block_state(dimension, x, y, z).unwrap_or_else(|| "minecraft:air".into()),
                );
                answer.push(Value::Bool(crate::mirror120::there(self.world, dimension, at)));
                Ok(answer)
            }
            "changed" => {
                let since = match (args.get(1), args.get(2)) {
                    (Some(Value::I64(blocks)), Some(Value::I64(entities))) => [*blocks, *entities],
                    _ => return Err("changed: no numbers".into()),
                };
                let Some(Value::I32s(chunks)) = args.get(3) else {
                    return Err("changed: no chunks".into());
                };
                let Some(changed) = self.world.changed(dimension, since, chunks.as_chunks::<2>().0) else {
                    return Ok(Vec::new());
                };
                Ok(vec![
                    Value::I64(changed.now[0]),
                    Value::I64(changed.now[1]),
                    Value::I32s(changed.chunks.into_flattened()),
                    Value::I32s(changed.ours.into_flattened()),
                    Value::I32s(changed.others.into_flattened()),
                ])
            }
            "blocksAhead" => {
                let Some(Value::I32s(positions)) = args.get(1) else {
                    return Err("blocksAhead: no positions".into());
                };
                let (mut states, mut held) = (Vec::new(), Vec::new());
                for &[x, y, z] in positions.as_chunks::<3>().0 {
                    states.push(
                        self.world
                            .block_state(dimension, x, y, z)
                            .unwrap_or_else(|| "minecraft:air".into()),
                    );
                    held.push(self.world.block_entity(dimension, x, y, z).unwrap_or_default());
                }
                Ok(vec![Value::Strs(states), Value::Strs(held)])
            }
            "worldData" => Ok(vec![Value::Str(self.world.mods_data().unwrap_or_default())]),
            "worldSeed" => Ok(self.world.world_seed().map(Value::I64).into_iter().collect()),
            "blockEntity" => {
                let (x, y, z) = (int(&args, 1)?, int(&args, 2)?, int(&args, 3)?);
                Ok(vec![
                    self.world
                        .block_entity(dimension, x, y, z)
                        .map_or(Value::Null, Value::Str),
                ])
            }
            _ => Err(format!("Horizon has no {method} for 1.21.1 mods yet")),
        }
    }

    fn event(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) {
        let parsed: Result<(), String> = (|| {
            match method {
                "log" => {
                    if let Some(line) = args.first().and_then(Value::as_str) {
                        (self.log)(&format!("[fabric-1.21.1] {line}"));
                    }
                }
                "setBlock" => self.out.set.push(SetBlock {
                    dimension: text(&args, 0)?.to_owned(),
                    pos: [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?],
                    state: text(&args, 4)?.to_owned(),
                    flags: int(&args, 5)?,
                }),
                "objective" => self.out.scoreboard.push(format!(
                    "scoreboard objectives add {} {}",
                    text(&args, 0)?,
                    text(&args, 1)?
                )),
                "score" => self.out.scoreboard.push(format!(
                    "scoreboard players set {} {} {}",
                    quoted_holder(text(&args, 0)?),
                    text(&args, 1)?,
                    int(&args, 2)?
                )),
                "playerCarried" => self.out.carried.push((
                    text(&args, 0)?.to_owned(),
                    [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                )),
                "playerChanged" => self.out.players.push((text(&args, 0)?.to_owned(), text(&args, 1)?.to_owned())),
                "entityRemoved" => self.out.entities.push(EntityChange::Removed(int(&args, 1)?)),
                "entityItem" => self.out.entities.push(EntityChange::Item(int(&args, 1)?, text(&args, 2)?.to_owned())),
                "entityHurt" => self.out.entities.push(EntityChange::Hurt(
                    int(&args, 1)?,
                    float(&args, 2)? as f32,
                    text(&args, 3)?.to_owned(),
                )),
                "entityMoved" => self.out.entities.push(EntityChange::Moved(
                    int(&args, 1)?,
                    [float(&args, 2)?, float(&args, 3)?, float(&args, 4)?],
                    [float(&args, 5)?, float(&args, 6)?, float(&args, 7)?],
                )),
                "message" => self.world.tell(text(&args, 0)?, text(&args, 1)?, int(&args, 2)? != 0),
                "teleport" => crate::mirror120::teleported(&args, &self.log),
                "sleep" => crate::mirror120::slept(&args, &self.log),
                "advancement" => self.out.advancements.push((
                    text(&args, 0)?.to_owned(),
                    text(&args, 1)?.to_owned(),
                    text(&args, 2)?.to_owned(),
                )),
                "setBlockEntity" => self.out.block_entities.push(SetBlockEntity {
                    dimension: text(&args, 0)?.to_owned(),
                    pos: [int(&args, 1)?, int(&args, 2)?, int(&args, 3)?],
                    snbt: text(&args, 4)?.to_owned(),
                }),
                "spawnItem" => self.out.spawned.push(SpawnItem {
                    dimension: text(&args, 0)?.to_owned(),
                    pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                    motion: [float(&args, 4)?, float(&args, 5)?, float(&args, 6)?],
                    snbt: text(&args, 7)?.to_owned(),
                    experience: 0,
                }),
                "forceChunk" => self.world.force_chunk(
                    text(&args, 0)?,
                    [int(&args, 1)?, int(&args, 2)?],
                    matches!(args.get(3), Some(Value::Bool(true))),
                ),
                "addEntity" => self.out.added.push((text(&args, 0)?.to_owned(), text(&args, 1)?.to_owned())),
                "spawnXp" => self.out.spawned.push(SpawnItem {
                    dimension: text(&args, 0)?.to_owned(),
                    pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                    motion: [0.0; 3],
                    snbt: String::new(),
                    experience: u32::try_from(int(&args, 4)?).unwrap_or(0),
                }),
                "serverPacket" => self.out.server_packets.push(Packet121 {
                    player: String::new(),
                    channel: text(&args, 1)?.to_owned(),
                    body: match args.get(2) {
                        Some(Value::Bytes(b)) => b.clone(),
                        other => return Err(format!("argument 2: bytes expected, not {other:?}")),
                    },
                }),
                "packet" => self.out.packets.push(Packet121 {
                    player: text(&args, 0)?.to_owned(),
                    channel: text(&args, 1)?.to_owned(),
                    body: match args.get(2) {
                        Some(Value::Bytes(b)) => b.clone(),
                        other => return Err(format!("argument 2: bytes expected, not {other:?}")),
                    },
                }),
                "cracks" => self.world.block_cracks(
                    text(&args, 0)?,
                    int(&args, 1)?,
                    [int(&args, 2)?, int(&args, 3)?, int(&args, 4)?],
                    int(&args, 5)?,
                ),
                "sound" => self.world.play_sound(&PlayedSound {
                    dimension: text(&args, 0)?.to_owned(),
                    pos: [float(&args, 1)?, float(&args, 2)?, float(&args, 3)?],
                    sound: text(&args, 4)?.to_owned(),
                    source: int(&args, 5)?,
                    volume: float(&args, 6)? as f32,
                    pitch: float(&args, 7)? as f32,
                }),
                "particles" => self.world.send_particles(&SentParticles {
                    dimension: text(&args, 0)?.to_owned(),
                    options: text(&args, 1)?.to_owned(),
                    pos: [float(&args, 2)?, float(&args, 3)?, float(&args, 4)?],
                    count: int(&args, 5)?,
                    spread: [float(&args, 6)?, float(&args, 7)?, float(&args, 8)?],
                    speed: float(&args, 9)?,
                }),
                _ => return Err(format!("nothing of Horizon's takes it: {args:?}").chars().take(200).collect()),
            }
            Ok(())
        })();
        if let Err(e) = parsed {
            (self.log)(&format!("[fabric-1.21.1] a {method} unread: {e}"));
        }
    }
}

impl Runtime121 {
    fn in_world(
        &mut self,
        world: &dyn World120,
        command: &str,
        args: &[Value],
    ) -> Result<(Vec<Value>, Outcome), String> {
        let mut handler = InWorld {
            world,
            out: Outcome::default(),
            log: self.log(),
        };
        let values = self.call_values_with(command, args, &mut handler)?;
        let mut out = handler.out;
        if let Some(states) = &self.states {
            let log = self.log();
            states.filter(&mut out, &mut |line: String| log(&line));
        }
        Ok((values, out))
    }

    /// A mob Horizon runs died: the mods hear it (NeoForge's LivingDeathEvent and
    /// LivingDropsEvent, Fabric's death events) and say what of `drops` (SNBT each) it drops.
    /// `killer`: the player's UUID and name, holding `weapon` (SNBT or id).
    #[allow(clippy::too_many_arguments)]
    pub fn mob_died_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        damage: &str,
        killer: Option<(&str, &str)>,
        weapon: Option<&str>,
        drops: Vec<String>,
    ) -> Result<(Vec<String>, Outcome), String> {
        let (uuid, name) = killer.unwrap_or(("", ""));
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::Str(damage.to_owned()),
            Value::Str(uuid.to_owned()),
            Value::Str(name.to_owned()),
            Value::Str(weapon.unwrap_or_default().to_owned()),
            Value::Strs(drops),
        ];
        let (values, outcome) = self.in_world(world, "mobDied", &args)?;
        match values.into_iter().next() {
            Some(Value::Strs(items)) => Ok((items, outcome)),
            other => Err(format!("mobDied: answer {other:?}")),
        }
    }

    /// A player took what Horizon made: `kind` "crafted" (a crafting grid's result; `grid` its
    /// cells, SNBT or empty), "smelted" (a furnace's) or "picked" (a ground item at `pos`). The
    /// mods hear it (NeoForge's ItemCraftedEvent, ItemSmeltedEvent, ItemEntityPickupEvent.Post).
    #[allow(clippy::too_many_arguments)]
    pub fn player_took_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        player: (&str, &str),
        stack: &str,
        pos: [f64; 3],
        grid: Vec<String>,
    ) -> Result<Outcome, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::Str(player.0.to_owned()),
            Value::Str(player.1.to_owned()),
            Value::Str(stack.to_owned()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::Strs(grid),
        ];
        let (_, outcome) = self.in_world(world, "playerTook", &args)?;
        Ok(outcome)
    }

    /// A player tames an animal Horizon runs (NeoForge's AnimalTameEvent): true when a mod
    /// cancelled it.
    pub fn animal_tamed_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        player: (&str, &str),
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(kind.to_owned()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::Str(player.0.to_owned()),
            Value::Str(player.1.to_owned()),
        ];
        let (values, outcome) = self.in_world(world, "animalTamed", &args)?;
        match values.first() {
            Some(Value::Bool(b)) => Ok((*b, outcome)),
            Some(Value::Str(b)) => Ok((b == "true", outcome)),
            other => Err(format!("animalTamed: answer {other:?}")),
        }
    }

    /// The redstone each block at `positions` (x, y, z each) gives toward each side: per
    /// position `getSignal` for the six sides in vanilla's order (down, up, north, south, west,
    /// east), then `getDirectSignal`.
    pub fn block_signals_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<Vec<[u8; 12]>, String> {
        let args = [Value::Str(dimension.to_owned()), Value::I32s(positions.to_vec())];
        let (values, _) = self.in_world(world, "blockSignals", &args)?;
        let Some(Value::I32s(flat)) = values.first() else {
            return Err(format!("blockSignals: answer 0 is {:?}", values.first()));
        };
        Ok(flat.chunks_exact(12).map(|c| std::array::from_fn(|i| c[i].clamp(0, 15) as u8)).collect())
    }

    /// Of the blocks at `positions`, those whose shape isn't what this last gave: the boxes to aim at
    /// (`getShape`) and to walk into (`getCollisionShape`); `None` where both are their state's own. `states`:
    /// the state id Horizon has at each, which the answer is kept for (given again once it is another).
    #[allow(clippy::type_complexity)]
    pub fn block_shapes_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        states: &[i32],
    ) -> Result<Vec<([i32; 3], Option<[Vec<[f64; 6]>; 2]>)>, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I32s(states.to_vec()),
        ];
        let (values, _) = self.in_world(world, "blockShapes", &args)?;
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

    /// Horizon updated the neighbours of `positions` (x, y, z each): the mods' blocks beside them
    /// hear it (their shape for that side, then `neighborChanged`). How many heard, and what
    /// their code did.
    pub fn neighbours_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        alone: &[i32],
    ) -> Result<(i32, Outcome), String> {
        let args = [Value::Str(dimension.to_owned()), Value::I32s(positions.to_vec()), Value::I32s(alone.to_vec())];
        let (values, out) = self.in_world(world, "neighbours", &args)?;
        match values.first() {
            Some(Value::I32(n)) => Ok((*n, out)),
            other => Err(format!("neighbours: answer 0 is {other:?}")),
        }
    }

    /// Horizon replaced one of the mods' blocks at `pos` (`old`) by `new`: its own going runs
    /// (`onRemove`: a container drops what it holds). Whether the mirror had its block entity,
    /// and what their code did.
    pub fn removed_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        old: &str,
        new: &str,
        entity: &str,
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::Str(old.to_owned()),
            Value::Str(new.to_owned()),
            Value::Str(entity.to_owned()),
        ];
        let (values, out) = self.in_world(world, "removed", &args)?;
        Ok((matches!(values.first(), Some(Value::Bool(true))), out))
    }

    /// The mods' block states that are redstone sources (`isSignalSource`).
    pub fn signal_sources(&mut self) -> Result<Vec<String>, String> {
        let mut handler = NoWorld;
        match self.call_values_with("signalSources", &[], &mut handler)?.into_iter().next() {
            Some(Value::Strs(states)) => Ok(states),
            Some(Value::Null) | None => Ok(Vec::new()),
            other => Err(format!("signalSources: answer {other:?}")),
        }
    }

    /// Which of Horizon's events (`names`: "incomingDamage", "rightClickBlock"...) some mod
    /// listens to (NeoForge's bus; Fabric's runtime says none).
    pub fn listened_events(&mut self, names: &[&str]) -> Result<Vec<String>, String> {
        let mut handler = NoWorld;
        let args = [Value::Strs(names.iter().map(|n| (*n).to_owned()).collect())];
        match self.call_values_with("listened", &args, &mut handler)?.into_iter().next() {
            Some(Value::Strs(names)) => Ok(names),
            Some(Value::Null) | None => Ok(Vec::new()),
            other => Err(format!("listened: answer {other:?}")),
        }
    }

    /// One of Horizon's events told to the mods as their loader's (`Event121`): `json` what
    /// Horizon says of it; the answer what they changed (JSON, `{}` for nothing), and what
    /// their code did to the world.
    pub fn event_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        name: &str,
        json: &str,
    ) -> Result<(String, Outcome), String> {
        let args = [Value::Str(dimension.to_owned()), Value::Str(name.to_owned()), Value::Str(json.to_owned())];
        let (values, outcome) = self.in_world(world, "event", &args)?;
        match values.into_iter().next() {
            Some(Value::Str(out)) => Ok((out, outcome)),
            Some(Value::Null) | None => Ok(("{}".to_owned(), outcome)),
            other => Err(format!("event: answer {other:?}")),
        }
    }

    /// How many global loot modifiers the mods have (NeoForge's; Fabric has none).
    pub fn loot_modifiers(&mut self) -> Result<i32, String> {
        let mut handler = NoWorld;
        match self.call_values_with("lootModifiers", &[], &mut handler)?.first() {
            Some(Value::I32(n)) => Ok(*n),
            other => Err(format!("lootModifiers: answer {other:?}")),
        }
    }

    /// A loot table's roll (`items`, SNBT each) after the mods' global loot modifiers: the
    /// context as the roll's (see platform121's `Mirror121.modifyLoot`).
    #[allow(clippy::too_many_arguments)]
    pub fn modify_loot_in_world(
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
    ) -> Result<(Vec<String>, Outcome), String> {
        let (state, at) = block.unwrap_or(("", [0, 0, 0]));
        let args = [
            Value::Str(dimension.to_owned()),
            Value::Str(table.to_owned()),
            Value::F64(origin[0]),
            Value::F64(origin[1]),
            Value::F64(origin[2]),
            Value::Str(state.to_owned()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::Str(entity.unwrap_or_default().to_owned()),
            Value::Str(player.unwrap_or_default().to_owned()),
            Value::Str(tool.unwrap_or_default().to_owned()),
            Value::F64(explosion.map_or(-1.0, f64::from)),
            Value::Strs(items),
        ];
        let (values, outcome) = self.in_world(world, "modifyLoot", &args)?;
        match values.into_iter().next() {
            Some(Value::Strs(items)) => Ok((items, outcome)),
            other => Err(format!("modifyLoot: answer {other:?}")),
        }
    }

    /// A Horizon hopper (or dropper) pushes one item of `stacks` (its slots in order; the
    /// stacks as [`crate::mirror120::inventory_json`]'s slots: `[id, count, damage(, snbt)]` or
    /// null) into the mods' block at `pos` through `face`: the slot whose item went in.
    pub fn hopper_insert_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        face: u8,
        stacks_json: &str,
    ) -> Result<(crate::mirror120::Hopper<usize>, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::I32(i32::from(face)),
            Value::Str(stacks_json.to_owned()),
        ];
        let (values, outcome) = self.in_world(world, "hopperInsert", &args)?;
        use crate::mirror120::Hopper;
        let hopper = match values.first() {
            Some(Value::I32(i)) if *i >= 0 => Hopper::Moved(*i as usize),
            Some(Value::I32(-1)) => Hopper::Nothing,
            Some(Value::I32(_)) => Hopper::NoStorage,
            other => return Err(format!("hopperInsert: answer 0 is {other:?}")),
        };
        Ok((hopper, outcome))
    }

    /// A Horizon hopper pulls one item out of the mods' block at `pos` through `face`: the
    /// first it offers that fits (`any_room`: an empty slot; else one of `partial_json`'s
    /// stacks). [`crate::mirror120::Hopper::Moved`] carries the item as 1.21.1 SNBT.
    pub fn hopper_extract_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
        face: u8,
        any_room: bool,
        partial_json: &str,
    ) -> Result<(crate::mirror120::Hopper<String>, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
            Value::I32(i32::from(face)),
            Value::Bool(any_room),
            Value::Str(partial_json.to_owned()),
        ];
        let (values, outcome) = self.in_world(world, "hopperExtract", &args)?;
        use crate::mirror120::Hopper;
        let hopper = match (values.first(), values.get(1).and_then(Value::as_str)) {
            (Some(Value::I32(0)), Some(item)) if !item.is_empty() => Hopper::Moved(item.to_owned()),
            (Some(Value::I32(-1)), _) => Hopper::Nothing,
            (Some(Value::I32(_)), _) => Hopper::NoStorage,
            (other, _) => return Err(format!("hopperExtract: answer 0 is {other:?}")),
        };
        Ok((hopper, outcome))
    }

    /// Places a block state (by name) in Horizon's world through the level's own `setBlock`, as a
    /// mod's code does; whether it changed, and what the call did.
    pub fn place_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        at: [i32; 3],
        state: &str,
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::Str(state.into()),
        ];
        let (values, outcome) = self.in_world(world, "place", &args)?;
        match values.as_slice() {
            [Value::Str(changed)] => Ok((changed == "true", outcome)),
            other => Err(format!("place: unexpected answer {other:?}")),
        }
    }

    /// One tick of the block entities at `positions` in Horizon's world, with their blocks' own
    /// tickers; how many were ticked, and what the ticks did.
    pub fn tick_block_entities_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[[i32; 3]],
    ) -> Result<(i32, Outcome), String> {
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let args = [Value::Str(dimension.into()), Value::I32s(flat)];
        let (values, outcome) = self.in_world(world, "tickBlockEntities", &args)?;
        match values.as_slice() {
            [Value::I32(n)] => Ok((*n, outcome)),
            other => Err(format!("tickBlockEntities: unexpected answer {other:?}")),
        }
    }

    /// The mods' blocks Horizon put down itself (a command's): their code hears each is there, and
    /// its block entity reads the data it was given (`data`: SNBT each, "" for none).
    pub fn blocks_placed_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[[i32; 3]],
        data: &[String],
    ) -> Result<Outcome, String> {
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let args = [Value::Str(dimension.into()), Value::I32s(flat), Value::Strs(data.to_vec())];
        self.in_world(world, "blocksPlaced", &args).map(|(_, outcome)| outcome)
    }

    /// Horizon's items and mobs in or on the mods' blocks this tick, each with whether it stands on
    /// the ground: the blocks' own code answers (a basin takes the item that landed in it).
    pub fn entities_touch_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        entities: &[(crate::mirror120::NearEntity, bool)],
        players: &[(crate::mirror120::PlayerHere, u8)],
    ) -> Result<Outcome, String> {
        let numbers = entities
            .iter()
            .flat_map(|(e, ground)| [e.pos[0], e.pos[1], e.pos[2], f64::from(e.health), f64::from(u8::from(*ground))])
            .collect();
        let args = [
            Value::Str(dimension.into()),
            Value::I32s(entities.iter().map(|(e, _)| e.id).collect()),
            Value::Strs(entities.iter().map(|(e, _)| e.kind.clone()).collect()),
            Value::F64s(numbers),
            Value::Strs(entities.iter().map(|(e, _)| e.stack.clone()).collect()),
            Value::Strs(players.iter().map(|(p, _)| p.uuid.clone()).collect()),
            Value::Strs(players.iter().map(|(p, _)| p.name.clone()).collect()),
            Value::F64s(
                players
                    .iter()
                    .flat_map(|(p, is)| [p.pos[0], p.pos[1], p.pos[2], f64::from(*is)])
                    .collect(),
            ),
        ];
        self.in_world(world, "entitiesTouch", &args).map(|(_, outcome)| outcome)
    }

    /// A player uses `item` on the block at `at` (its top face) in Horizon's world, through the
    /// game's own game mode; the result, the menu it opened, and what the call did.
    #[allow(clippy::too_many_arguments)]
    pub fn use_block_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        at: [i32; 3],
        face: i32,
        point: [f64; 3],
        item: &str,
        count: i32,
        creative: bool,
        stance: Option<crate::mirror120::Stance>,
    ) -> Result<Used121, String> {
        // Where the player stands and looks: a placed block faces them (a stove, a chest).
        let sneaking = stance.is_some_and(|s| s.sneaking);
        let (feet, yaw, pitch) = stance.map_or(
            ([f64::from(at[0]) + 0.5, f64::from(at[1]) + 1.0, f64::from(at[2]) + 2.5], 0.0, 0.0),
            |s| (s.feet, f64::from(s.yaw), f64::from(s.pitch)),
        );
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::I32(face),
            Value::F64(point[0]),
            Value::F64(point[1]),
            Value::F64(point[2]),
            Value::I32(0),
            Value::Str(item.into()),
            Value::I32(count),
            Value::Bool(creative),
            Value::F64(feet[0]),
            Value::F64(feet[1]),
            Value::F64(feet[2]),
            Value::F64(yaw),
            Value::F64(pitch),
            Value::Bool(sneaking),
        ];
        let (values, outcome) = self.in_world(world, "useBlock", &args)?;
        match values.as_slice() {
            [
                Value::I32(result),
                Value::Str(item),
                Value::I32(count),
                Value::Str(menu),
                Value::Str(title),
            ] => Ok(Used121 {
                slots: Vec::new(),
                result: *result,
                item: item.clone(),
                count: *count,
                menu: (!menu.is_empty()).then(|| (menu.clone(), title.clone())),
                outcome,
            }),
            other => Err(format!("useBlock: unexpected answer {other:?}")),
        }
    }

    /// A player uses `item` (an id or SNBT, `count` of it, in the off hand when `off_hand`) at
    /// nothing: the item's own use in the runtime (`ServerPlayerGameMode.useItem`). The held
    /// stack after is an id, or SNBT when it has components.
    #[allow(clippy::too_many_arguments)]
    pub fn use_item_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        off_hand: bool,
        item: &str,
        count: i32,
        creative: bool,
        stance: Option<crate::mirror120::Stance>,
    ) -> Result<Used121, String> {
        let sneaking = stance.is_some_and(|s| s.sneaking);
        let (feet, yaw, pitch) = stance.map_or(([0.0, 64.0, 0.0], 0.0, 0.0), |s| (s.feet, f64::from(s.yaw), f64::from(s.pitch)));
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(i32::from(off_hand)),
            Value::Str(item.into()),
            Value::I32(count),
            Value::Bool(creative),
            Value::F64(feet[0]),
            Value::F64(feet[1]),
            Value::F64(feet[2]),
            Value::F64(yaw),
            Value::F64(pitch),
            Value::Bool(sneaking),
        ];
        let (values, outcome) = self.in_world(world, "useItem", &args)?;
        match values.as_slice() {
            [Value::I32(result), Value::Str(item), Value::I32(count), Value::Str(menu), Value::Str(title), Value::Str(slots)] => Ok(Used121 {
                slots: changed_slots(slots)?,
                result: *result,
                item: item.clone(),
                count: *count,
                menu: (!menu.is_empty()).then(|| (menu.clone(), title.clone())),
                outcome,
            }),
            other => Err(format!("useItem: unexpected answer {other:?}")),
        }
    }

    /// A payload the player's client half sent the server (`channel` and the payload's bytes as
    /// the mod's codec reads them), given to the receiver the mod registered. Whether one took
    /// it, and what the receiver did (its answers are in `outcome.packets`).
    /// `state`: the player as [`Self::hud_frame_in_world`]'s, for the receiver to find them with what
    /// they carry; empty, they are as the runtime last had them.
    pub fn receive_packet_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        channel: &str,
        body: &[u8],
        state: &str,
    ) -> Result<Received121, String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::Str(channel.into()),
            Value::Bytes(body.to_vec()),
            Value::Str(state.into()),
        ];
        self.for_id(channel);
        let (values, outcome) = self.in_world(world, "receivePacket", &args)?;
        match values.as_slice() {
            [Value::Str(taken), Value::Str(changed)] => Ok(Received121 {
                taken: taken == "true",
                slots: changed_slots(changed)?,
                outcome,
            }),
            other => Err(format!("receivePacket: unexpected answer {other:?}")),
        }
    }

    /// `player` goes on using `item`, which they hold (a slingshot drawn), or lets go of it: `taken` says whether they
    /// still use it.
    pub fn use_held_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        item: &str,
        state: &str,
        release: bool,
    ) -> Result<Received121, String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::Str(state.into()),
            Value::Bool(release),
        ];
        self.for_id(item);
        let (values, outcome) = self.in_world(world, "useHeld", &args)?;
        match values.as_slice() {
            [Value::Str(using), Value::Str(changed)] => Ok(Received121 {
                taken: using == "true",
                slots: changed_slots(changed)?,
                outcome,
            }),
            other => Err(format!("useHeld: unexpected answer {other:?}")),
        }
    }

    /// A player's click, wheel or key for the mods' client half (`Input121.run`'s JSON): whether a
    /// mod took it, whether the arm swings, and what their code did.
    pub fn client_input_in_world(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        state: &str,
        input: &str,
    ) -> Result<(bool, bool, Outcome), String> {
        let args = [uuid, name, state, input].map(|a| Value::Str(a.into()));
        let (values, outcome) = self.in_world(world, "clientInput", &args)?;
        match values.as_slice() {
            [Value::Bool(taken), Value::Bool(swing)] => Ok((*taken, *swing, outcome)),
            other => Err(format!("clientInput: unexpected answer {other:?}")),
        }
    }

    /// The block and fluid ticks the mods are waiting on in `dimension`, as JSON to keep with the
    /// level (what [`Self::load_ticks`] takes back).
    pub fn save_ticks(&mut self, dimension: &str) -> Result<String, String> {
        self.call_with("saveTicks", &[Value::Str(dimension.into())])
    }

    /// Puts back what [`Self::save_ticks`] wrote (an empty string: none, what the level waited on
    /// before goes).
    pub fn load_ticks(&mut self, dimension: &str, json: &str) -> Result<(), String> {
        self.call_with(
            "loadTicks",
            &[Value::Str(dimension.into()), Value::Str(json.into())],
        )
        .map(|_| ())
    }

    /// What the mods keep on each player (data attachments: a worn backpack), as JSON to keep
    /// with the world (what [`Self::load_players`] takes back).
    pub fn save_players(&mut self) -> Result<String, String> {
        match self.call_answers("savePlayers", &[])?.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("savePlayers: answer 0 is {other:?}")),
        }
    }

    /// Takes back what [`Self::save_players`] gave, applied to each player as they come.
    /// Whoever waited for it joins then, as far as the mods know: what they send is in the answer.
    pub fn load_players(&mut self, world: &dyn World120, json: &str) -> Result<Outcome, String> {
        self.in_world(world, "loadPlayers", &[Value::Str(json.into())]).map(|(_, out)| out)
    }

    /// The world open now keeps the mods' own data (`SavedData`) in `folder`: read from there, and
    /// written there by [`Self::save_world_data_in_world`].
    pub fn open_world_data_in_world(&mut self, world: &dyn World120, folder: &str) -> Result<Outcome, String> {
        self.in_world(world, "openWorldData", &[Value::Str(folder.into())]).map(|(_, out)| out)
    }

    /// Writes the mods' own data of the open world.
    /// Player `uuid` left the game (`Mirror121.playerLeft`): the mods hear it on both halves.
    pub fn player_left_in_world(&mut self, world: &dyn World120, uuid: &str) -> Result<(), String> {
        self.in_world(world, "playerLeft", &[Value::Str(uuid.to_owned())])
            .map(|_| ())
    }

    pub fn save_world_data_in_world(&mut self, world: &dyn World120) -> Result<(), String> {
        self.in_world(world, "saveWorldData", &[]).map(|_| ())
    }

    /// The mods' block states whose look is their code (a model made per position), as Horizon
    /// names states. The first call bakes the client's block models.
    pub fn drawn_by_code(&mut self) -> Result<Vec<String>, String> {
        let answers = self.call_answers("drawnByCode", &[])?;
        match answers.first() {
            Some(Value::Strs(states)) => Ok(states.clone()),
            other => Err(format!("drawnByCode: answer 0 is {other:?}")),
        }
    }

    /// The quads of the block at `pos` as its model draws it there, its block entity and
    /// neighbours read from `world`.
    pub fn render_block_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        pos: [i32; 3],
    ) -> Result<(Vec<crate::mirror120::CodeQuad>, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32(pos[0]),
            Value::I32(pos[1]),
            Value::I32(pos[2]),
        ];
        let (values, outcome) = self.in_world(world, "renderBlock", &args)?;
        let (Some(Value::Strs(sprites)), Some(Value::F64s(corners)), Some(Value::I32s(colors))) =
            (values.first(), values.get(1), values.get(2))
        else {
            return Err(format!("renderBlock: answers {values:?}"));
        };
        if corners.len() != sprites.len() * 20 || colors.len() != sprites.len() * 4 {
            return Err("renderBlock: answers of different lengths".into());
        }
        let quads = sprites
            .iter()
            .enumerate()
            .map(|(q, sprite)| crate::mirror120::CodeQuad {
                sprite: sprite.clone(),
                corners: std::array::from_fn(|c| {
                    std::array::from_fn(|k| corners[q * 20 + c * 5 + k] as f32)
                }),
                colors: std::array::from_fn(|c| colors[q * 4 + c] as u32),
            })
            .collect();
        Ok((quads, outcome))
    }

    /// What the mods' block entities at `positions` (x, y, z each) look like as their renderers
    /// draw them: JSON `{"x,y,z": [{"tex","o","v"}...]}` as the 1.20.1 runtime answers.
    pub fn render_block_entities(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
    ) -> Result<(String, Outcome), String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
        ];
        // A draw may make a block entity (placed by a command): its outcome is to be applied.
        let (values, outcome) = self.in_world(world, "renderBlockEntities", &args)?;
        match values.first() {
            Some(Value::Str(json)) => Ok((json.clone(), outcome)),
            other => Err(format!("renderBlockEntities: answer 0 is {other:?}")),
        }
    }

    /// The mods' entity types (not vanilla's), by id: what `/summon` may make in the runtime.
    pub fn mod_entity_types(&mut self) -> Result<Vec<String>, String> {
        match self.call_answers("modEntityTypes", &[])?.first() {
            Some(Value::Strs(types)) => Ok(types.clone()),
            other => Err(format!("modEntityTypes: answer {other:?}")),
        }
    }

    /// Makes one of the mods' entities as `/summon` does; its id, or `None` when it wasn't made.
    pub fn spawn_entity_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        yaw: f64,
    ) -> Result<(Option<i32>, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::Str(kind.into()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::F64(yaw),
        ];
        let (values, outcome) = self.in_world(world, "spawnEntity", &args)?;
        match values.first() {
            Some(Value::I32(id)) => Ok(((*id >= 0).then_some(*id), outcome)),
            other => Err(format!("spawnEntity: answer 0 is {other:?}")),
        }
    }

    /// A tick of the mods' entities in `dimension` (their AI, paths and physics, on Horizon's
    /// blocks), and where they are after. `others`: where Horizon's own mobs and items are that may
    /// stand on one of theirs.
    pub fn tick_entities_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        players: &[crate::mirror120::PlayerHere],
        others: &[[f64; 3]],
    ) -> Result<(Vec<crate::mirror120::ModEntity>, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::Strs(players.iter().map(|p| p.uuid.clone()).collect()),
            Value::Strs(players.iter().map(|p| p.name.clone()).collect()),
            Value::F64s(players.iter().flat_map(|p| p.pos).collect()),
            Value::F64s(others.concat()),
        ];
        let (values, mut outcome) = self.in_world(world, "tickEntities", &args)?;
        if let Some(Value::Str(json)) = values.get(3) {
            outcome.riding = crate::riding::riding(json)?;
        }
        if let Some(Value::F64s(boxes)) = values.get(4) {
            outcome.solids = crate::riding::solids(boxes);
        }
        let (Some(Value::F64s(numbers)), Some(Value::Strs(kinds)), Some(Value::Strs(categories))) =
            (values.first(), values.get(1), values.get(2))
        else {
            return Err(format!("tickEntities: answers {values:?}"));
        };
        let entities = numbers
            .chunks_exact(11)
            .zip(kinds)
            .zip(categories)
            .map(|((n, kind), category)| crate::mirror120::ModEntity {
                id: n[0] as i32,
                kind: kind.clone(),
                pos: [n[1], n[2], n[3]],
                rot: [n[4] as f32, n[5] as f32, n[6] as f32, n[7] as f32],
                size: [n[8] as f32, n[9] as f32],
                health: (n[10] >= 0.0).then_some(n[10] as f32),
                category: category.split(':').next().unwrap_or_default().to_owned(),
                is_mob: category.contains(':'),
                persistent: category.ends_with(":kept"),
            })
            .collect();
        Ok((entities, outcome))
    }

    /// A player hits (`attack`) or uses one of the mods' entities with `item` in their hand, as
    /// the game's `attack` / `interactOn` would; the result, the hand's stack after, and what the
    /// call did (its loot lands as dropped items).
    #[allow(clippy::too_many_arguments)]
    pub fn entity_action_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        id: i32,
        attack: bool,
        off_hand: bool,
        item: &str,
        count: i32,
        creative: bool,
        sneaking: bool,
        stance: ([f64; 3], f64, f64),
        charged: i32,
    ) -> Result<Used121, String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(id),
            Value::Bool(attack),
            Value::I32(i32::from(off_hand)),
            Value::Str(item.into()),
            Value::I32(count),
            Value::Bool(creative),
            Value::Bool(sneaking),
            Value::F64(stance.0[0]),
            Value::F64(stance.0[1]),
            Value::F64(stance.0[2]),
            Value::F64(stance.1),
            Value::F64(stance.2),
            Value::I32(charged),
        ];
        let (values, outcome) = self.in_world(world, "entityAction", &args)?;
        match values.as_slice() {
            [Value::I32(result), Value::Str(item), Value::I32(count)] => Ok(Used121 {
                slots: Vec::new(),
                result: *result,
                item: item.clone(),
                count: *count,
                menu: None,
                outcome,
            }),
            other => Err(format!("entityAction: unexpected answer {other:?}")),
        }
    }

    /// The mods' entities of `dimension` as 1.21.1 saves them (SNBT, each with its type's id),
    /// for Horizon to keep with the world.
    pub fn save_entities_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<Vec<String>, String> {
        let (values, _) = self.in_world(world, "saveEntities", &[Value::Str(dimension.into())])?;
        match values.into_iter().next() {
            Some(Value::Strs(saved)) => Ok(saved),
            Some(Value::Null) | None => Ok(Vec::new()),
            other => Err(format!("saveEntities: answer {other:?}")),
        }
    }

    /// Entities [`Self::save_entities_in_world`] gave, back into `dimension`; how many came back.
    pub fn load_entities_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        saved: &[String],
    ) -> Result<usize, String> {
        let args = [Value::Str(dimension.into()), Value::Strs(saved.to_vec())];
        let (values, _) = self.in_world(world, "loadEntities", &args)?;
        match values.first() {
            Some(Value::I32(n)) => Ok(usize::try_from(*n).unwrap_or(0)),
            other => Err(format!("loadEntities: answer {other:?}")),
        }
    }

    /// The world closed: every dimension's mod entities go.
    pub fn clear_entities_in_world(&mut self) -> Result<(), String> {
        self.call_with("clearEntities", &[]).map(|_| ())
    }

    /// A natural spawn of one of the mods' types where Horizon's spawner picked it (the type's and
    /// the mob's own checks, then in); `distance` is the squared distance to the nearest player.
    /// What spawned, or `None`.
    pub fn spawn_natural_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        pos: [f64; 3],
        yaw: f32,
        distance: f64,
    ) -> Result<(Option<crate::mirror120::NaturalSpawn>, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::Str(kind.into()),
            Value::F64(pos[0]),
            Value::F64(pos[1]),
            Value::F64(pos[2]),
            Value::F64(f64::from(yaw)),
            Value::F64(distance),
        ];
        let (values, outcome) = self.in_world(world, "spawnNatural", &args)?;
        Ok((
            match values.as_slice() {
                [Value::F64(w), Value::F64(h), Value::I32(max), ..] => Some(crate::mirror120::NaturalSpawn {
                    size: [*w as f32, *h as f32],
                    max_cluster: u32::try_from(*max).unwrap_or(4),
                }),
                _ => None,
            },
            outcome,
        ))
    }

    /// A mod's mob spawned with its chunk as Horizon generates it: whether one spawned.
    pub fn spawn_generated_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        kind: &str,
        column: [i32; 2],
        chunk: (i32, i32),
        yaw: f32,
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::Str(kind.into()),
            Value::I32(column[0]),
            Value::I32(column[1]),
            Value::I32(chunk.0),
            Value::I32(chunk.1),
            Value::F64(f64::from(yaw)),
        ];
        let (values, outcome) = self.in_world(world, "spawnGenerated", &args)?;
        Ok((matches!(values.first(), Some(Value::Str(b)) if b == "true"), outcome))
    }

    /// What the mods draw on `player`'s HUD at a `width`x`height` GUI: the frame's drawing
    /// operations as JSON (`[...]`, empty when they draw nothing). `state` is as the 1.20.1
    /// runtime's: the player as Horizon has them, a JSON object (with `dimension`; `sneaking`,
    /// `creative` and what they carry for the mods' client half, which runs a tick first). One
    /// operation, `world`, is what the mods draw in the world itself: `{op, at, m}`.
    pub fn hud_frame_in_world(
        &mut self,
        world: &dyn World120,
        player: &str,
        name: &str,
        state: &str,
        width: i32,
        height: i32,
    ) -> Result<(String, Outcome), String> {
        let args = [
            Value::Str(player.into()),
            Value::Str(name.into()),
            Value::Str(state.into()),
            Value::I32(width),
            Value::I32(height),
        ];
        let (values, outcome) = self.in_world(world, "hud", &args)?;
        Ok((values.first().and_then(Value::as_str).unwrap_or("[]").to_owned(), outcome))
    }

    /// What the mods add to a stack's tooltip: `(hover, after)`, JSON lists of components as
    /// [`crate::boot120::Runtime120::tooltip`]'s. `snbt` is the stack as 1.21.1 saves it
    /// (`{id, count, components}`); `flags`: 1 F3+H's tooltips, 2 shift held, 4 control, 8 alt.
    pub fn tooltip_in_world(&mut self, world: &dyn World120, snbt: &str, flags: u8) -> Result<(String, String), String> {
        let args = [Value::Str(snbt.into()), Value::I32(i32::from(flags))];
        let (values, _) = self.in_world(world, "tooltip", &args)?;
        match values.as_slice() {
            [Value::Str(hover), Value::Str(after), ..] => Ok((hover.clone(), after.clone())),
            other => Err(format!("tooltip: answer {other:?}")),
        }
    }

    /// [`Self::tooltip_in_world`] as a player holds `key` (GLFW's) over the stack in a screen, one
    /// tick of it (Ponder counts them), and what the mods did (a screen opened). [`Self::for_id`]
    /// says whose stack it is.
    pub fn tooltip_held_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        state: &str,
        snbt: &str,
        flags: u8,
        key: i32,
    ) -> Result<(String, String, Outcome), String> {
        let mut args = [player.0, player.1, state, snbt].map(|a| Value::Str(a.into())).to_vec();
        args.extend([Value::I32(i32::from(flags)), Value::I32(key)]);
        let (values, outcome) = self.in_world(world, "tooltipHeld", &args)?;
        match values.as_slice() {
            [Value::Str(hover), Value::Str(after), ..] => Ok((hover.clone(), after.clone(), outcome)),
            other => Err(format!("tooltipHeld: answer {other:?}")),
        }
    }

    /// The mods' placed features (not vanilla's), which Horizon's generator hands to this side.
    pub fn mod_features_in_world(&mut self, world: &dyn World120) -> Result<Vec<String>, String> {
        let (values, _) = self.in_world(world, "modFeatures", &[])?;
        match values.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modFeatures: answer 0 is {other:?}")),
        }
    }

    /// Places a mod's placed feature in the chunks Horizon is decorating, as vanilla's
    /// `applyBiomeDecoration` would; whether it placed anything, and the blocks it set.
    pub fn place_feature_in_world(
        &mut self,
        world: &dyn World120,
        place: &crate::mirror120::PlaceFeature,
    ) -> Result<(bool, Outcome), String> {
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
            Value::I64(place.region),
            Value::I32(place.call),
            Value::I32s(place.changed.clone()),
        ];
        let (values, outcome) = self.in_world(world, "placeFeature", &args)?;
        match values.as_slice() {
            [Value::Str(placed)] => Ok((placed == "true", outcome)),
            other => Err(format!("placeFeature: unexpected answer {other:?}")),
        }
    }

    /// The structure types of the mods' own structures.
    pub fn mod_structure_types_in_world(&mut self, world: &dyn World120) -> Result<Vec<String>, String> {
        match self.in_world(world, "modStructureTypes", &[])?.0.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modStructureTypes: answer 0 is {other:?}")),
        }
    }

    /// The placement types of the mods' structure sets.
    pub fn mod_placement_types_in_world(&mut self, world: &dyn World120) -> Result<Vec<String>, String> {
        match self.in_world(world, "modPlacementTypes", &[])?.0.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modPlacementTypes: answer 0 is {other:?}")),
        }
    }

    /// Whether a mod's block lasts on that ground, air around it.
    pub fn lasts_on_in_world(&mut self, world: &dyn World120, plant: &str, ground: &str) -> Result<bool, String> {
        let args = [Value::Str(plant.into()), Value::Str(ground.into())];
        match self.in_world(world, "lastsOn", &args)?.0.first() {
            Some(Value::Str(b)) => Ok(b == "true"),
            other => Err(format!("lastsOn: answer 0 is {other:?}")),
        }
    }

    /// Whether a chunk is a start chunk of a mod's structure set.
    pub fn placement_chunk_in_world(
        &mut self,
        world: &dyn World120,
        set: &str,
        world_seed: i64,
        chunk: [i32; 2],
    ) -> Result<bool, String> {
        let args = [Value::Str(set.into()), Value::I64(world_seed), Value::I32(chunk[0]), Value::I32(chunk[1])];
        match self.in_world(world, "placementChunk", &args)?.0.first() {
            Some(Value::Str(b)) => Ok(b == "true"),
            other => Err(format!("placementChunk: answer 0 is {other:?}")),
        }
    }

    /// A mod's structure's start in a chunk (kept under a handle for its placement).
    pub fn structure_start_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        structure: &str,
        world_seed: i64,
        chunk: [i32; 2],
    ) -> Result<Option<crate::mirror120::StructureStart120>, String> {
        let args = [
            Value::Str(dimension.into()),
            Value::Str(structure.into()),
            Value::I64(world_seed),
            Value::I32(chunk[0]),
            Value::I32(chunk[1]),
        ];
        let (values, _) = self.in_world(world, "structureStart", &args)?;
        match values.as_slice() {
            [Value::I64(0), ..] => Ok(None),
            [Value::I64(handle), Value::I32s(at), Value::I32s(boxes)] if at.len() == 3 => {
                Ok(Some(crate::mirror120::StructureStart120 {
                    handle: *handle,
                    position: [at[0], at[1], at[2]],
                    boxes: boxes.chunks_exact(6).map(|b| [b[0], b[1], b[2], b[3], b[4], b[5]]).collect(),
                }))
            }
            other => Err(format!("structureStart: answer {other:?}")),
        }
    }

    /// A kept start placed in a chunk being decorated; what it set comes back as the outcome.
    #[allow(clippy::too_many_arguments)]
    pub fn structure_place_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        handle: i64,
        world_seed: i64,
        chunk: [i32; 2],
        index: i32,
        step: i32,
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::I64(handle),
            Value::I64(world_seed),
            Value::I32(chunk[0]),
            Value::I32(chunk[1]),
            Value::I32(index),
            Value::I32(step),
        ];
        let (values, outcome) = self.in_world(world, "structurePlace", &args)?;
        Ok((matches!(values.first(), Some(Value::Str(b)) if b == "true"), outcome))
    }

    /// The open world's data packs, lowest first: the mods' machines work by their recipes too. How many were read.
    pub fn world_packs_in_world(&mut self, world: &dyn World120, packs: &[String]) -> Result<i32, String> {
        let (values, _) = self.in_world(world, "worldPacks", &[Value::Str(packs.join("\n"))])?;
        match values.first() {
            Some(Value::I32(read)) => Ok(*read),
            other => Err(format!("worldPacks: answer 0 is {other:?}")),
        }
    }

    /// What the machines of `dimension` changed and has not been told yet (`Mirror121.later`), before the world is saved.
    pub fn tell_waiting_in_world(&mut self, world: &dyn World120, dimension: &str) -> Result<Outcome, String> {
        Ok(self.in_world(world, "tellWaiting", &[Value::Str(dimension.to_owned())])?.1)
    }

    /// The mods' recipes of their own types, as JSON (see `Runtime120::mod_recipes`).
    pub fn mod_recipes_in_world(&mut self, world: &dyn World120) -> Result<String, String> {
        let (values, _) = self.in_world(world, "modRecipes", &[])?;
        match values.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("modRecipes: answer 0 is {other:?}")),
        }
    }

    /// The mods with a settings screen: id and name. One opens as the input `{"kind": "config", "mod": id}`
    /// ([`Self::client_input_in_world`]).
    pub fn config_mods_in_world(&mut self, world: &dyn World120) -> Result<std::collections::BTreeMap<String, String>, String> {
        let (values, _) = self.in_world(world, "configMods", &[])?;
        let json = values.first().and_then(Value::as_str).unwrap_or("{}");
        serde_json::from_str(json).map_err(|e| format!("configMods: {e}"))
    }

    /// The players the mods opened a screen for themselves (a payload, a key) since the last call.
    pub fn opened_screens_in_world(&mut self, world: &dyn World120) -> Result<Vec<String>, String> {
        let (values, _) = self.in_world(world, "openedScreens", &[])?;
        Ok(values
            .first()
            .and_then(Value::as_str)
            .unwrap_or("")
            .split(',')
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .collect())
    }

    /// The keys (GLFW's codes) the 1.21.1 mods bind.
    pub fn mod_keys_in_world(&mut self, world: &dyn World120) -> Result<Vec<i32>, String> {
        let (values, _) = self.in_world(world, "modKeys", &[])?;
        match values.first() {
            Some(Value::I32s(keys)) => Ok(keys.clone()),
            other => Err(format!("modKeys: answer 0 is {other:?}")),
        }
    }

    /// A player's key (GLFW's code) went down or up; their next client tick reads it.
    pub fn key_press_in_world(
        &mut self,
        world: &dyn World120,
        uuid: &str,
        name: &str,
        key: i32,
        down: bool,
    ) -> Result<(), String> {
        let args = [
            Value::Str(uuid.into()),
            Value::Str(name.into()),
            Value::I32(key),
            Value::Bool(down),
        ];
        self.in_world(world, "keyPress", &args).map(|_| ())
    }

    /// What the mods' entities in `dimension` look like this tick, as their renderers draw them:
    /// JSON `{id: [{"tex","o","v"}...]}` as the 1.20.1 runtime answers.
    pub fn render_entities_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<String, String> {
        let (values, _) = self.in_world(world, "renderEntities", &[Value::Str(dimension.into())])?;
        match values.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("renderEntities: answer 0 is {other:?}")),
        }
    }

    /// [`Self::render_entities_in_world`], binary (`Mirror120::render_entities_bin`'s format).
    pub fn render_entities_bin_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
    ) -> Result<Vec<u8>, String> {
        let (values, _) = self.in_world(world, "renderEntitiesBin", &[Value::Str(dimension.into())])?;
        match values.into_iter().next() {
            Some(Value::Bytes(bytes)) => Ok(bytes),
            other => Err(format!("renderEntitiesBin: answer 0 is {other:?}")),
        }
    }

    /// A payload Horizon's server half sent the player, for the receiver the mods' client half
    /// registered (`ClientPlayNetworking`). Whether one took it.
    pub fn client_packet(
        &mut self,
        world: &dyn World120,
        player: &str,
        channel: &str,
        body: &[u8],
    ) -> Result<(bool, Outcome), String> {
        let args = [Value::Str(player.into()), Value::Str(channel.into()), Value::Bytes(body.to_vec())];
        let (values, outcome) = self.in_world(world, "clientPacket", &args)?;
        match values.as_slice() {
            [Value::Str(taken)] => Ok((taken == "true", outcome)),
            other => Err(format!("clientPacket: unexpected answer {other:?}")),
        }
    }

    /// A player is about to break the block at `at` (Horizon removes it right after): the mod
    /// block's own going (`playerWillDestroy`, `onRemove`: a container drops what it holds); what
    /// it did.
    pub fn before_break_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        at: [i32; 3],
        creative: bool,
    ) -> Result<Outcome, String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::Bool(creative),
        ];
        let (_, outcome) = self.in_world(world, "beforeBreak", &args)?;
        Ok(outcome)
    }

    /// A player breaks the mod's block at `at` with `held` (item, count, damage, enchantments as
    /// `id=level`), standing as `stance` says: its own `destroyBlock` (its loot with the tool,
    /// the tool worn). Whether it went, the tool after (item, "" for none; count; damage), and
    /// what it did.
    #[allow(clippy::too_many_arguments)]
    pub fn break_block_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        at: [i32; 3],
        held: (&str, i32, i32, &str),
        creative: bool,
        stance: Option<crate::mirror120::Stance>,
    ) -> Result<(bool, (String, i32, i32), Outcome), String> {
        let (feet, yaw, pitch) = stance.map_or(
            ([f64::from(at[0]) + 0.5, f64::from(at[1]) + 1.0, f64::from(at[2]) + 2.5], 0.0, 0.0),
            |s| (s.feet, f64::from(s.yaw), f64::from(s.pitch)),
        );
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::Str(held.0.into()),
            Value::I32(held.1),
            Value::I32(held.2),
            Value::Str(held.3.into()),
            Value::Bool(creative),
            Value::F64(feet[0]),
            Value::F64(feet[1]),
            Value::F64(feet[2]),
            Value::F64(yaw),
            Value::F64(pitch),
        ];
        let (values, outcome) = self.in_world(world, "breakBlock", &args)?;
        match values.as_slice() {
            [Value::I32(goes), Value::Str(item), Value::I32(count), Value::I32(damage)] => {
                Ok((*goes != 0, (item.clone(), *count, *damage), outcome))
            }
            other => Err(format!("breakBlock answered {other:?}")),
        }
    }

    /// Horizon's explosion of `radius` takes the mod's block at `at`: its own code drops what it
    /// drops and removes it. Whether it took one, and what it did.
    pub fn explode_block_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        at: [i32; 3],
        radius: f32,
        decay: bool,
    ) -> Result<(bool, Outcome), String> {
        let args = [
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::F64(f64::from(radius)),
            Value::Bool(decay),
        ];
        let (values, outcome) = self.in_world(world, "explodeBlock", &args)?;
        Ok((matches!(values.as_slice(), [Value::Str(s)] if s == "1"), outcome))
    }

    /// A player broke the block at `at` (it was `state`; Horizon removed it already): Fabric's
    /// `PlayerBlockBreakEvents.AFTER` for the mods listening; what they did.
    pub fn after_break_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        at: [i32; 3],
        state: &str,
        creative: bool,
    ) -> Result<Outcome, String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::Str(state.into()),
            Value::Bool(creative),
        ];
        let (_, outcome) = self.in_world(world, "afterBreak", &args)?;
        Ok(outcome)
    }

    /// Runs a command (no slash) as a player at `at`, with the commands the game and the mods
    /// registered: its result (0 for a failure), what it said to the player (as JSON texts), and
    /// what it did.
    pub fn command_in_world(
        &mut self,
        world: &dyn World120,
        player: (&str, &str),
        dimension: &str,
        at: [f64; 3],
        permission: i32,
        command: &str,
        each: bool,
    ) -> Result<(i32, Vec<String>, Outcome), String> {
        let args = [
            Value::Str(player.0.into()),
            Value::Str(player.1.into()),
            Value::Str(dimension.into()),
            Value::F64(at[0]),
            Value::F64(at[1]),
            Value::F64(at[2]),
            Value::I32(permission),
            Value::Str(command.into()),
        ];
        let (values, outcome) = self.in_world(world, if each { "commandEach" } else { "command" }, &args)?;
        let Some((Value::I32(result), said)) = values.split_first() else {
            return Err(format!("command: unexpected answer {values:?}"));
        };
        let said = said
            .iter()
            .filter_map(|v| match v {
                Value::Str(s) => Some(s.clone()),
                _ => None,
            })
            .collect();
        Ok((*result, said, outcome))
    }

    /// One frame of the screen of the menu `player` has open, drawn at `size` with the mouse at
    /// `mouse`: the operations Horizon's screen drawing reads, as JSON (`[{"op": ...}]`).
    /// `inventory` is the player's 36 main slots ([`crate::mirror120::inventory_json`]) and `at`
    /// where they stand. None when no screen is open (no menu, or its mod registered no screen).
    #[allow(clippy::too_many_arguments)]
    pub fn screen_frame(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        size: (i32, i32),
        mouse: (i32, i32),
    ) -> Result<Option<String>, String> {
        self.frame_by("screenFrame", world, player, inventory, at, size, mouse, &[])
    }

    /// What the mods draw beside Horizon's own inventory (a recipe viewer's list), as a frame of a screen:
    /// `panel` is the inventory's window there (left, top, width, height).
    #[allow(clippy::too_many_arguments)]
    pub fn overlay_frame(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        size: (i32, i32),
        mouse: (i32, i32),
        panel: [i32; 4],
    ) -> Result<Option<String>, String> {
        self.frame_by("overlayFrame", world, player, inventory, at, size, mouse, &panel)
    }

    #[allow(clippy::too_many_arguments)]
    fn frame_by(
        &mut self,
        command: &str,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        at: [f64; 3],
        size: (i32, i32),
        mouse: (i32, i32),
        more: &[i32],
    ) -> Result<Option<String>, String> {
        let mut args = vec![
            Value::Str(player.into()),
            Value::Str(inventory.into()),
            Value::F64(at[0]),
            Value::F64(at[1]),
            Value::F64(at[2]),
            Value::I32(size.0),
            Value::I32(size.1),
            Value::I32(mouse.0),
            Value::I32(mouse.1),
        ];
        args.extend(more.iter().map(|v| Value::I32(*v)));
        match self.in_world(world, command, &args)?.0.as_slice() {
            [Value::Str(json)] => Ok((!json.is_empty()).then(|| json.clone())),
            other => Err(format!("{command}: unexpected answer {other:?}")),
        }
    }

    /// One input of `player`'s on their open screen (`input` is the JSON the screen takes:
    /// `{"kind": "press" | "release" | "drag" | "move" | "scroll" | "key" | "char" | "close", ...}`).
    pub fn screen_input(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput121, String> {
        self.input_by("screenInput", world, player, inventory, input)
    }

    /// An input for what lies beside Horizon's inventory ([`Self::overlay_frame`]).
    pub fn overlay_input(
        &mut self,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput121, String> {
        self.input_by("overlayInput", world, player, inventory, input)
    }

    fn input_by(
        &mut self,
        command: &str,
        world: &dyn World120,
        player: &str,
        inventory: &str,
        input: &str,
    ) -> Result<ScreenInput121, String> {
        let args = [
            Value::Str(player.into()),
            Value::Str(inventory.into()),
            Value::Str(input.into()),
        ];
        let (values, outcome) = self.in_world(world, command, &args)?;
        let open = match values.first() {
            Some(Value::Bool(open)) => *open,
            other => return Err(format!("{command}: answer 0 is {other:?}")),
        };
        let changed = values.get(1).and_then(Value::as_str).unwrap_or("{}");
        let slots = changed_slots(changed)?;
        Ok(ScreenInput121 {
            open,
            slots,
            outcome,
        })
    }

    /// The names of the commands the game and the mods registered.
    pub fn command_names(&mut self) -> Result<Vec<String>, String> {
        match self
            .call_values_with("commandNames", &[], &mut NoWorld)?
            .as_slice()
        {
            [Value::Str(names)] => Ok(names.split_whitespace().map(str::to_owned).collect()),
            other => Err(format!("commandNames: unexpected answer {other:?}")),
        }
    }

    /// `names` as a root of the data generator's commands report (the form Horizon's command
    /// tree is in), their mods' own argument types as greedy strings.
    pub fn command_tree(&mut self, names: &[String]) -> Result<serde_json::Value, String> {
        let args = [Value::Str(names.join(" "))];
        match self
            .call_values_with("commandTree", &args, &mut NoWorld)?
            .as_slice()
        {
            [Value::Str(json)] => serde_json::from_str(json).map_err(|e| e.to_string()),
            other => Err(format!("commandTree: unexpected answer {other:?}")),
        }
    }

    /// Block ticks at `positions` of Horizon's world: `random` false runs the scheduled tick a
    /// block asked for, true the random tick (a crop grows, a sapling tries to); how many ran,
    /// and what they did.
    pub fn tick_blocks_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[[i32; 3]],
        random: bool,
    ) -> Result<(i32, Outcome), String> {
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let args = [
            Value::Str(dimension.into()),
            Value::I32s(flat),
            Value::I32(i32::from(random)),
        ];
        let (values, outcome) = self.in_world(world, "tickBlocks", &args)?;
        match values.as_slice() {
            [Value::I32(n)] => Ok((*n, outcome)),
            other => Err(format!("tickBlocks: unexpected answer {other:?}")),
        }
    }

    /// The mods' fluid blocks (their `LiquidBlock`s), which Horizon's water and lava leave alone.
    pub fn mod_fluid_blocks_in_world(&mut self, world: &dyn World120) -> Result<Vec<String>, String> {
        match self.in_world(world, "modFluidBlocks", &[])?.0.first() {
            Some(Value::Strs(ids)) => Ok(ids.clone()),
            other => Err(format!("modFluidBlocks: answer 0 is {other:?}")),
        }
    }

    /// How the mods' fluids are drawn, as JSON by fluid block id (still, flow, tint, translucent).
    pub fn fluid_looks_in_world(&mut self, world: &dyn World120) -> Result<String, String> {
        match self.in_world(world, "fluidLooks", &[])?.0.first() {
            Some(Value::Str(json)) => Ok(json.clone()),
            other => Err(format!("fluidLooks: answer 0 is {other:?}")),
        }
    }

    /// Blocks changed at or beside `positions` (x, y, z each): the mods' fluids among them are scheduled.
    pub fn fluid_changed_in_world(
        &mut self,
        world: &dyn World120,
        dimension: &str,
        positions: &[i32],
        game_time: i64,
    ) -> Result<Outcome, String> {
        let args = [
            Value::Str(dimension.to_owned()),
            Value::I32s(positions.to_vec()),
            Value::I64(game_time),
        ];
        Ok(self.in_world(world, "fluidChanged", &args)?.1)
    }

    /// One server tick in Horizon's world: Fabric's start and end tick events of the server and its
    /// levels, and the block and fluid ticks the mods scheduled that are due at `game_time`; what they did.
    pub fn server_tick_in_world(
        &mut self,
        world: &dyn World120,
        game_time: i64,
    ) -> Result<Outcome, String> {
        self.server_tick_under(world, game_time, (game_time, 0))
    }

    /// [`Self::server_tick_in_world`] at a time of day, in a weather (1 for rain, 2 for thunder).
    pub fn server_tick_under(
        &mut self,
        world: &dyn World120,
        game_time: i64,
        (day_time, weather): (i64, i32),
    ) -> Result<Outcome, String> {
        let args = [Value::I64(game_time), Value::I64(day_time), Value::I32(weather)];
        let (_, outcome) = self.in_world(world, "serverTick", &args)?;
        Ok(outcome)
    }
}

/// A score holder's name as a command reads it: quoted when it isn't a plain word (a fake
/// player's "#total" or a name with spaces).
fn quoted_holder(name: &str) -> String {
    if !name.is_empty() && name.chars().all(|c| c.is_ascii_alphanumeric() || "_-.+#$".contains(c)) {
        name.to_owned()
    } else {
        format!("\"{}\"", name.replace('\\', "\\\\").replace('"', "\\\""))
    }
}
