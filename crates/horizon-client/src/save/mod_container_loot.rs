use crate::containers::BlockEntity;
use horizon_core::nbt::Tag;

/// Declared slot count of a mod block's container (via a native part's
/// `block_entity_container` or a content mod's block menu declaration).
pub fn mod_container_slots(block: &str) -> Option<usize> {
    if block.starts_with("minecraft:") {
        return None;
    }
    mod_api::__private::parts_installation::block_container(block)
        .map(|c| c.slots.min(256))
        .or_else(|| {
            let menu = crate::containers::mod_block_menu(block)?;
            crate::containers::MOD_MENUS
                .iter()
                .find(|(id, _)| *id == menu)
                .map(|(_, size)| *size)
                .or_else(|| crate::containers::mod_menu_type(menu).map(|m| m.slots))
        })
        .filter(|&slots| slots > 0)
}

/// Whether `entity` at `block` is a randomizable container (`RandomizableContainer`):
/// vanilla's chest-family containers (`Chest`) and any mod block entity whose block
/// declares container slots.
pub fn randomizable_container(entity: &BlockEntity, block: &str) -> bool {
    match entity {
        BlockEntity::Chest(_) => true,
        BlockEntity::Mod(m) if !m.id().is_empty() => mod_container_slots(block).is_some(),
        _ => false,
    }
}

/// Decode an entity at a known block, refusing undeclared IDs and invalid native membership.
/// Canonical membership wins; blocks absent from the table use vanilla membership.
pub fn decode_block_entity_for_block(
    tag: &Tag,
    block: &str,
) -> Option<((i32, i32, i32), BlockEntity)> {
    let mut decoded = java_mods_own(super::decode_block_entity(tag)?, tag, block);
    let saved_id = super::text(tag.get("id"))?;
    let valid = match &decoded.1 {
        // A block the table doesn't know: a Java mod's (the bridges' content mods declare
        // none), whose block entity is its own type in its own namespace (a cooking pot's, a
        // machine's). Refused, its contents were lost at every load.
        BlockEntity::Mod(m) => crate::block_entity_types::valid(block, m.id())
            .unwrap_or_else(|| java_mod_block_entity(block, m.id()) || kept_as_the_mods(m.id())),
        _ => crate::block_entity_types::valid(block, &saved_id)
            .unwrap_or_else(|| decoded.1.fits(block)),
    };
    if !valid {
        return None;
    }
    if let BlockEntity::Mod(m) = &mut decoded.1
        && mod_container_slots(block).is_some()
    {
        // Only the table moves to pending_loot. Mod containers fill around saved stacks.
        m.nbt.remove(&"LootTable".into());
        m.nbt.remove(&"LootTableSeed".into());
    }
    Some(decoded)
}

/// Whether `kind` is a block entity type a Java mod's `block` has: both in one namespace, not
/// vanilla's.
fn java_mod_block_entity(block: &str, kind: &str) -> bool {
    match (block.split_once(':'), kind.split_once(':')) {
        (Some((a, _)), Some((b, _))) => a == b && a != "minecraft",
        _ => false,
    }
}

/// Vanilla's block entity types a Java mod's block may have that Horizon draws and reads by
/// vanilla's block names alone.
fn kept_as_the_mods(kind: &str) -> bool {
    matches!(kind, "minecraft:skull" | "minecraft:banner")
}

/// A decoded block entity of `block`: a Java mod's block whose type is vanilla's (a head of
/// another mob) is the mod's to draw and tick, kept as its NBT.
pub fn java_mods_own(
    decoded: ((i32, i32, i32), BlockEntity),
    tag: &Tag,
    block: &str,
) -> ((i32, i32, i32), BlockEntity) {
    let (pos, entity) = decoded;
    if matches!(entity, BlockEntity::Skull(_) | BlockEntity::Banner(_))
        && !block.starts_with("minecraft:")
        && !entity.fits(block)
        && let Some(own) = super::decode_mod_block_entity(entity.id().to_owned(), tag)
    {
        return (pos, BlockEntity::Mod(Box::new(own)));
    }
    (pos, entity)
}
