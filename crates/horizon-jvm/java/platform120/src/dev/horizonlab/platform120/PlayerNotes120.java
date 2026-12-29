package dev.horizonlab.platform120;

import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;

/**
 * What the mods keep on a player, whatever way they do (a loader's attachments or capabilities, a library's own part of
 * the player's data): all that is in what the player saves and isn't vanilla's, which is Horizon's to keep.
 */
final class PlayerNotes120 {
    private PlayerNotes120() {}

    /** Says that a tag is this class's. */
    static final String MARK = "horizon_notes";

    private static final Set<String> VANILLA = Set.of("""
            Pos Motion Rotation FallDistance Fire Air OnGround Invulnerable PortalCooldown UUID UUIDMost UUIDLeast CustomName
            CustomNameVisible Silent NoGravity Glowing TicksFrozen HasVisualFire Tags Passengers id Team
            Health HurtTime HurtByTimestamp DeathTime AbsorptionAmount Attributes attributes ActiveEffects active_effects
            FallFlying SleepingX SleepingY SleepingZ Brain
            DataVersion Inventory SelectedItem SelectedItemSlot SleepTimer XpP XpLevel XpTotal XpSeed Score foodLevel
            foodTickTimer foodSaturationLevel foodExhaustionLevel abilities EnderItems ShoulderEntityLeft ShoulderEntityRight
            LastDeathLocation current_explosion_impact_pos ignore_fall_damage_from_current_explosion
            current_impulse_context_reset_grace_time warden_spawn_tracker WardenSpawnTracker
            playerGameType previousPlayerGameType enteredNetherPosition seenCredits recipeBook Dimension SpawnX SpawnY SpawnZ
            SpawnForced SpawnAngle SpawnDimension RootVehicle spawn_extra_particles_on_fall raid_omen_position""".strip().split("\\s+"));

    /** It, or null for nothing. */
    static CompoundTag of(ServerPlayer player) {
        var all = player.saveWithoutId(new CompoundTag());
        for (String key : java.util.List.copyOf(all.getAllKeys())) {
            if (VANILLA.contains(key)) all.remove(key);
        }
        if (all.isEmpty()) return null;
        all.putBoolean(MARK, true);
        return all;
    }

    /** Gives it back to `player`, who is otherwise as they are. */
    static void give(ServerPlayer player, CompoundTag notes) {
        var all = player.saveWithoutId(new CompoundTag());
        for (String key : notes.getAllKeys()) {
            if (!key.equals(MARK) && !VANILLA.contains(key)) all.put(key, notes.get(key).copy());
        }
        player.load(all);
    }
}
