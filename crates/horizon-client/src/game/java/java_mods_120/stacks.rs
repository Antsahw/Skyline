//! Item stacks on their way to an older version's mods and back, whole. What that version has no
//! word for (1.20.1: a potion's effects, a shulker box's contents, lore; 1.21.1: names and lore, now
//! written another way) goes along sealed in the stack's own data ([`SEAL`]), whatever chest or
//! machine it passes through, and is put back when the stack comes home. What the version does read
//! and a mod may change (damage, enchantments, contents) is as the mods left it.

use horizon_client::items::ItemStack;
use horizon_core::nbt::{Compound, Tag};
use horizon_items::item_nbt::{item_from_nbt, item_to_nbt};

/// The key in a stack's custom data: `{id, components}`, the item's id and what was sealed of it.
const SEAL: &str = "horizon_was";
const CUSTOM: &str = "minecraft:custom_data";
const NAME: &str = "minecraft:custom_name";

/// The components a 1.20.1 stack says itself (`breaking::stack_to_120`).
const READ_120: &[&str] = &[
    "minecraft:damage",
    "minecraft:enchantments",
    "minecraft:stored_enchantments",
    CUSTOM,
    "minecraft:block_entity_data",
    "minecraft:repair_cost",
];

/// Those 1.21.1 reads as 26.3 writes them.
const READ_121: &[&str] = &[
    "minecraft:damage",
    "minecraft:max_damage",
    "minecraft:max_stack_size",
    "minecraft:rarity",
    "minecraft:enchantments",
    "minecraft:stored_enchantments",
    CUSTOM,
    "minecraft:repair_cost",
    "minecraft:potion_contents",
    "minecraft:suspicious_stew_effects",
    "minecraft:fireworks",
    "minecraft:firework_explosion",
    "minecraft:map_id",
    "minecraft:container",
    "minecraft:bundle_contents",
    "minecraft:charged_projectiles",
    "minecraft:block_state",
    "minecraft:block_entity_data",
    "minecraft:banner_patterns",
    "minecraft:base_color",
];

fn compound<'a>(of: &'a Compound, key: &str) -> Option<&'a Compound> {
    match of.get(&key.into()) {
        Some(Tag::Compound(c)) => Some(c),
        _ => None,
    }
}

fn is_stack(c: &Compound) -> bool {
    matches!(c.get(&"id".into()), Some(Tag::String(_)))
        && (c.contains_key(&"count".into()) || c.contains_key(&"Count".into()))
}

/// The stack's vanilla components `read` doesn't name, with its id.
fn sealed(stack: &Compound, read: &[&str]) -> Option<Tag> {
    let kept: Compound = compound(stack, "components")?
        .iter()
        .filter(|(key, _)| {
            let key = key.to_string_lossy();
            key.starts_with("minecraft:") && !read.contains(&&*key)
        })
        .map(|(key, value)| (key.clone(), value.clone()))
        .collect();
    if kept.is_empty() {
        return None;
    }
    let mut seal = Compound::new();
    seal.insert("id".into(), stack.get(&"id".into())?.clone());
    seal.insert("components".into(), Tag::Compound(kept));
    Some(Tag::Compound(seal))
}

/// Text as 1.21.1 has it in a component: JSON. Only plain words; the rest is in the seal.
fn json(text: &Tag) -> Option<Tag> {
    let Tag::String(words) = text else {
        return None;
    };
    let quoted = serde_json::Value::String(words.to_string_lossy()).to_string();
    Some(Tag::String(quoted.as_str().into()))
}

/// Every stack in `tag` (26.3's), itself one or somewhere in it, as 1.21.1's mods read it.
pub(in crate::game) fn down_121(tag: &mut Tag) {
    match tag {
        Tag::List(all) => all.iter_mut().for_each(down_121),
        Tag::Compound(c) => {
            let seal = is_stack(c).then(|| sealed(c, READ_121)).flatten();
            c.values_mut().for_each(down_121);
            let Some(seal) = seal else {
                return;
            };
            let Some(Tag::Compound(components)) = c.get_mut(&"components".into()) else {
                return;
            };
            let name = components.get(&NAME.into()).and_then(json);
            let lore = match components.get(&"minecraft:lore".into()) {
                Some(Tag::List(lines)) => lines.iter().map(json).collect::<Option<Vec<_>>>(),
                _ => None,
            };
            components.retain(|key, _| {
                let key = key.to_string_lossy();
                !key.starts_with("minecraft:") || READ_121.contains(&&*key)
            });
            if let Some(name) = name {
                components.insert(NAME.into(), name);
            }
            if let Some(lore) = lore {
                components.insert("minecraft:lore".into(), Tag::List(lore));
            }
            let custom = components
                .entry(CUSTOM.into())
                .or_insert_with(|| Tag::Compound(Compound::new()));
            if let Tag::Compound(custom) = custom {
                custom.insert(SEAL.into(), seal);
            }
        }
        _ => {}
    }
}

/// What a 1.20.1 stack can't say, for its tag.
pub(super) fn seal_120(stack: &ItemStack) -> Option<Tag> {
    match item_to_nbt(stack) {
        Tag::Compound(c) => sealed(&c, READ_120),
        _ => None,
    }
}

/// Every stack in `tag` (26.3's) as 1.20.1 saves it.
pub(super) fn down_120(tag: &mut Tag) {
    match tag {
        Tag::List(all) => all.iter_mut().for_each(down_120),
        Tag::Compound(c) => {
            if is_stack(c) && !c.contains_key(&"Count".into()) {
                let slot = c.remove(&"Slot".into());
                let count = c.get(&"count".into()).cloned();
                if let Some(stack) = item_from_nbt(&Tag::Compound(c.clone()))
                    && let Ok((Tag::Compound(older), _)) =
                        horizon_core::nbt::parse_snbt(&super::breaking::stack_to_120(&stack))
                {
                    *c = older;
                }
                c.remove(&"count".into());
                if let Some(Tag::Int(count)) = count {
                    c.insert("Count".into(), Tag::Byte(count.clamp(0, 127) as i8));
                }
                if let Some(slot) = slot {
                    c.insert("Slot".into(), slot);
                }
                return;
            }
            c.values_mut().for_each(down_120);
        }
        _ => {}
    }
}

/// The seals in `tag` (26.3's form by now) opened: each stack has again what it couldn't say.
pub(in crate::game) fn open(tag: &mut Tag) {
    match tag {
        Tag::List(all) => all.iter_mut().for_each(open),
        Tag::Compound(c) => {
            if is_stack(c) {
                open_one(c);
            }
            c.values_mut().for_each(open);
        }
        _ => {}
    }
}

fn open_one(stack: &mut Compound) {
    let id = stack.get(&"id".into()).cloned();
    let Some(Tag::Compound(components)) = stack.get_mut(&"components".into()) else {
        return;
    };
    let Some(Tag::Compound(custom)) = components.get_mut(&CUSTOM.into()) else {
        return;
    };
    let Some(seal) = custom.remove(&SEAL.into()) else {
        return;
    };
    if custom.is_empty() {
        components.remove(&CUSTOM.into());
    }
    let Tag::Compound(seal) = seal else {
        return;
    };
    // Made into something else on the way (a copied tag): nothing of the old one's.
    if seal.get(&"id".into()) != id.as_ref() {
        return;
    }
    for (key, was) in compound(&seal, "components").into_iter().flatten() {
        // Renamed meanwhile (an anvil of a mod's): the new name stands.
        let renamed = key.to_string_lossy() == NAME
            && matches!((components.get(key), was), (Some(Tag::String(now)), Tag::String(was)) if now != was);
        if !renamed {
            components.insert(key.clone(), was.clone());
        }
    }
}

/// Every stack in a vanilla block entity as an older version's side wrote it, as 26.3's.
pub(super) fn up(tag: &mut Tag) {
    use horizon_world::datafix::{self, schema::Ty};
    match tag {
        Tag::List(all) => all.iter_mut().for_each(up),
        Tag::Compound(c) => {
            if !is_stack(c) {
                c.values_mut().for_each(up);
                return;
            }
            let slot = c.remove(&"Slot".into());
            let version = if c.contains_key(&"Count".into()) {
                super::DATA_VERSION_120
            } else {
                DATA_VERSION_121
            };
            let mut stack = Tag::Compound(std::mem::take(c));
            datafix::update(
                Ty::ItemStack,
                &mut stack,
                version,
                horizon_core::version::DATA_VERSION,
            );
            open(&mut stack);
            if let Tag::Compound(stack) = stack {
                *c = stack;
            }
            if let Some(slot) = slot {
                c.insert("Slot".into(), slot);
            }
        }
        _ => {}
    }
}

/// 1.21.1's data version.
pub(in crate::game) const DATA_VERSION_121: i32 = 3955;

#[cfg(test)]
mod tests {
    use super::*;

    fn tag(snbt: &str) -> Tag {
        horizon_core::nbt::parse_snbt(snbt).expect("snbt").0
    }

    /// A chest of things neither older version can say all of.
    const CHEST: &str = r#"{id:"minecraft:chest",Items:[
        {Slot:3b,id:"minecraft:diamond_sword",count:1,components:{"minecraft:enchantments":{"minecraft:sharpness":5},"minecraft:custom_name":"Old Friend","minecraft:lore":["a line"],"minecraft:damage":7}},
        {Slot:4b,id:"minecraft:potion",count:1,components:{"minecraft:potion_contents":{potion:"minecraft:strong_healing"}}},
        {Slot:6b,id:"minecraft:white_shulker_box",count:1,components:{"minecraft:container":[{slot:0,item:{id:"minecraft:diamond",count:12,components:{"minecraft:custom_name":"Shiny"}}}]}},
        {Slot:7b,id:"minecraft:dirt",count:64}]}"#;

    #[test]
    fn a_chest_seen_by_older_mods_keeps_all_that_is_in_it() {
        for down in [down_120 as fn(&mut Tag), down_121] {
            let was = tag(CHEST);
            let mut now = was.clone();
            down(&mut now);
            assert_ne!(now, was);
            up(&mut now);
            assert_eq!(now, was);
        }
    }

    #[test]
    fn what_a_mod_changed_stands_and_another_item_takes_nothing_over() {
        let sword = r#"{id:"minecraft:diamond_sword",count:1,components:{"minecraft:custom_name":"Old Friend","minecraft:lore":["a line"],"minecraft:damage":7}}"#;
        let mut worn = tag(sword);
        down_121(&mut worn);
        let Tag::Compound(c) = &mut worn else {
            unreachable!()
        };
        let Some(Tag::Compound(components)) = c.get_mut(&"components".into()) else {
            unreachable!()
        };
        components.insert("minecraft:damage".into(), Tag::Int(9));
        let mut other = worn.clone();
        up(&mut worn);
        assert_eq!(worn, tag(&sword.replace(":7", ":9")));
        let Tag::Compound(c) = &mut other else {
            unreachable!()
        };
        c.insert("id".into(), Tag::String("minecraft:stick".into()));
        up(&mut other);
        let text = horizon_world::snbt_text::to_snbt(&other);
        assert!(
            !text.contains(SEAL) && !text.contains("a line\"],\"minecraft:custom_data"),
            "{text}"
        );
    }
}
