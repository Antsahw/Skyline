package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.item.ItemStack;

/**
 * What the mods' code does to Horizon's players, whoever runs it (a machine, an entity, an event): health, food,
 * experience, effects, air, a push, damage, items. The mirror's players are copies: as a call ends, what differs from
 * what Horizon gave is told to it as a difference, since the copy may be some ticks old.
 */
public final class PlayerWatch120 {
    private PlayerWatch120() {}

    private record Was(float health, float absorption, int food, float saturation, int level, float progress, int air,
            Map<String, int[]> effects) {}

    private static final Map<ServerPlayer, Was> WAS = new java.util.WeakHashMap<>();
    /** The inventories as this call began, of the players whose calls don't answer with their slots. */
    private static Map<ServerPlayer, ItemStack[]> items;
    /** Set while the bridge itself asks what a hurt would do. */
    static boolean asking;

    private static Was now(ServerPlayer player) {
        var effects = new HashMap<String, int[]>();
        for (var e : player.getActiveEffectsMap().entrySet()) {
            effects.put(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getKey(e.getKey())), new int[] {e.getValue().getDuration(), e.getValue().getAmplifier()});
        }
        var food = player.getFoodData();
        return new Was(player.getHealth(), player.getAbsorptionAmount(), food.getFoodLevel(), food.getSaturationLevel(),
                player.experienceLevel, player.experienceProgress, player.getAirSupply(), effects);
    }

    /** Horizon just said how `player` is: what differs from this later is a mod's doing. */
    static synchronized void given(ServerPlayer player) {
        WAS.put(player, now(player));
    }

    /** `run`, watching what it puts into the players' inventories and takes from them. */
    static <T> T withItems(java.util.Collection<ServerPlayer> players, java.util.function.Supplier<T> run) {
        if (items != null) return run.get();
        items = new java.util.IdentityHashMap<>();
        for (ServerPlayer player : players) watch(player);
        try {
            return run.get();
        } finally {
            var had = items;
            items = null;
            for (var one : had.entrySet()) if (one.getValue() != null) gained(one.getKey(), one.getValue());
        }
    }

    private static void watch(ServerPlayer player) {
        // An open menu works on Horizon's own slots, and tells of them itself.
        if (player.containerMenu != player.inventoryMenu) return;
        var had = new ItemStack[player.getInventory().getContainerSize()];
        for (int i = 0; i < had.length; i++) had[i] = player.getInventory().getItem(i).copy();
        items.put(player, had);
    }

    /**
     * What `player` holds, as Horizon says it: put there, and known to be theirs. Set in the middle of a call that watches
     * the inventory it looked like a mod's gift, and they got the stack they held a second time (and lost what was here
     * before, that they had long put away).
     */
    static void holds(ServerPlayer player, net.minecraft.world.InteractionHand hand, ItemStack stack) {
        player.setItemInHand(hand, stack);
        var had = items == null ? null : items.get(player);
        if (had == null) return;
        int slot = hand == net.minecraft.world.InteractionHand.OFF_HAND ? net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND : player.getInventory().selected;
        if (slot >= 0 && slot < had.length) had[slot] = stack.copy();
    }

    /** This call answers with `player`'s slots itself. */
    static void counted(ServerPlayer player) {
        if (items != null) items.put(player, null);
    }

    /** The difference, whichever slots it is in: a stack moved from one to another is none. */
    private static void gained(ServerPlayer player, ItemStack[] had) {
        if (player.containerMenu != player.inventoryMenu) return;
        var changed = new ArrayList<ItemStack>();
        var by = new ArrayList<int[]>();
        for (int i = 0; i < had.length; i++) {
            ItemStack now = player.getInventory().getItem(i);
            if (now.getCount() == had[i].getCount() && ItemStack.isSameItemSameTags(now, had[i])) continue;
            count(changed, by, had[i], -had[i].getCount());
            count(changed, by, now, now.getCount());
        }
        for (int i = 0; i < changed.size(); i++) {
            int n = by.get(i)[0];
            if (n == 0) continue;
            while (n != 0) {
                int some = Math.max(-64, Math.min(64, n));
                n -= some;
                ItemStack stack = changed.get(i).copy();
                stack.setCount(Math.abs(some));
                var o = new JsonObject();
                o.addProperty(some > 0 ? "give" : "take", stack.save(new net.minecraft.nbt.CompoundTag()).toString());
                Mirror120.emit("playerChanged", new Object[] {player.getUUID().toString(), o.toString()});
            }
        }
    }

    private static void count(List<ItemStack> of, List<int[]> by, ItemStack stack, int n) {
        if (stack.isEmpty()) return;
        for (int i = 0; i < of.size(); i++) {
            if (ItemStack.isSameItemSameTags(of.get(i), stack)) {
                by.get(i)[0] += n;
                return;
            }
        }
        of.add(stack.copy());
        by.add(new int[] {n});
    }

    /**
     * `join`, the mods hearing that `player` joined. What they give there (a starter book) reaches Horizon's player only if
     * `keep`: their own note that they gave it was read back, so it isn't given again each session.
     */
    static void joining(ServerPlayer player, boolean keep, Runnable join) {
        var outer = items;
        var had = new ItemStack[player.getInventory().getContainerSize()];
        for (int i = 0; i < had.length; i++) had[i] = player.getInventory().getItem(i).copy();
        given(player);
        try {
            join.run();
        } finally {
            items = outer;
            if (keep) {
                gained(player, had);
                flush(List.of(player));
            }
            // Horizon's own slots come with the next call that has them.
            for (int i = 0; i < had.length; i++) player.getInventory().setItem(i, had[i]);
            given(player);
        }
    }

    /** The call is over. */
    static synchronized void flush(java.util.Collection<ServerPlayer> players) {
        for (ServerPlayer player : List.copyOf(players)) {
            Was was = WAS.get(player), now = now(player);
            if (was == null) {
                WAS.put(player, now);
                continue;
            }
            var o = new JsonObject();
            if (now.health() != was.health()) o.addProperty("health", now.health() - was.health());
            if (now.absorption() != was.absorption()) o.addProperty("absorption", now.absorption());
            if (now.food() != was.food()) o.addProperty("food", now.food() - was.food());
            if (now.saturation() != was.saturation()) o.addProperty("saturation", now.saturation() - was.saturation());
            if (now.air() != was.air()) o.addProperty("air", now.air());
            if (now.level() != was.level() || now.progress() != was.progress()) {
                var xp = new JsonArray();
                for (Number n : new Number[] {was.level(), was.progress(), now.level(), now.progress()}) xp.add(n);
                o.add("xp", xp);
            }
            var added = new JsonArray();
            for (var e : player.getActiveEffectsMap().entrySet()) {
                String id = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getKey(e.getKey()));
                int[] had = was.effects().get(id);
                var is = e.getValue();
                if (had != null && had[1] == is.getAmplifier() && (had[0] == -1 || is.getDuration() != -1 && is.getDuration() <= had[0])) continue;
                var one = new JsonObject();
                one.addProperty("id", id);
                one.addProperty("duration", is.getDuration());
                one.addProperty("amplifier", is.getAmplifier());
                one.addProperty("ambient", is.isAmbient());
                one.addProperty("visible", is.isVisible());
                added.add(one);
            }
            if (!added.isEmpty()) o.add("effects", added);
            var gone = new JsonArray();
            for (String id : was.effects().keySet()) if (!now.effects().containsKey(id)) gone.add(id);
            if (!gone.isEmpty()) o.add("cured", gone);
            if (player.hurtMarked) {
                player.hurtMarked = false;
                var push = new JsonArray();
                var motion = player.getDeltaMovement();
                for (double d : new double[] {motion.x, motion.y, motion.z}) push.add(d);
                o.add("motion", push);
            }
            if (o.size() == 0) continue;
            WAS.put(player, now);
            Mirror120.emit("playerChanged", new Object[] {player.getUUID().toString(), o.toString()});
        }
    }

    /** `player.hurt(source, amount)`: Horizon hurts its own (armour, shields, totems, death). False: not one of its players. */
    public static boolean hurt(ServerPlayer player, DamageSource source, float amount) {
        if (asking || !Mirror120.isPlayer(player)) return false;
        var o = new JsonObject();
        o.addProperty("hurt", amount);
        o.addProperty("type", source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("minecraft:generic"));
        var from = source.getSourcePosition();
        if (from != null) {
            var at = new JsonArray();
            for (double d : new double[] {from.x, from.y, from.z}) at.add(d);
            o.add("from", at);
        }
        if (source.getEntity() != null && source.getEntity() != player) o.addProperty("by", source.getEntity().getName().getString());
        Mirror120.emit("playerChanged", new Object[] {player.getUUID().toString(), o.toString()});
        return true;
    }
}
