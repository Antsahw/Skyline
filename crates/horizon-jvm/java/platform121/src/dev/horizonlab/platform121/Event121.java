package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One thing Horizon did, told to the mods as their loader's event ({@link Loader121#event}):
 * what Horizon says of it ({@code in}, JSON) as the mirror's objects, and what the mods changed
 * ({@code out}, JSON: {@code cancel} and the event's own fields). The keys Horizon sends:
 * {@code player}/{@code name} (the acting player's UUID and name), {@code entity} and
 * {@code at} (the entity's type and position: the player for {@code minecraft:player}),
 * {@code target}/{@code targetAt} (a second entity), {@code pos} (a block, [x, y, z]),
 * {@code state} (its block state), {@code face}, {@code hand} ("off" for the off hand),
 * {@code stack} (SNBT or id), {@code damage} (a damage type), {@code attacker} (an attacking
 * player's UUID), {@code amount}, {@code text}, {@code from}/{@code to} (dimensions).
 */
public final class Event121 {
    public final ServerLevel level;
    public final JsonObject in;
    public final JsonObject out = new JsonObject();
    private ServerPlayer player;
    private Entity entity;
    private Entity target;

    Event121(ServerLevel level, JsonObject in) {
        this.level = level;
        this.in = in;
    }

    public boolean has(String key) {
        return in.has(key) && !in.get(key).isJsonNull() && !(in.get(key).isJsonPrimitive() && in.get(key).getAsString().isEmpty());
    }

    public String str(String key) {
        return has(key) ? in.get(key).getAsString() : "";
    }

    public double num(String key) {
        return has(key) ? in.get(key).getAsDouble() : 0;
    }

    public float f(String key) {
        return (float) num(key);
    }

    public int i(String key) {
        return (int) num(key);
    }

    public boolean flag(String key) {
        return has(key) && in.get(key).getAsBoolean();
    }

    /** The acting player (a stand-in the mirror keeps per UUID), or null. */
    public ServerPlayer player() {
        if (player == null && has("player")) player = Mirror121.player(str("player"), has("name") ? str("name") : "Player", level);
        return player;
    }

    public ServerPlayer playerOrThrow() {
        var p = player();
        if (p == null) throw new IllegalStateException("no player");
        return p;
    }

    /** The entity the event is about: the player for {@code minecraft:player}, else a fresh one of its type at {@code at}. */
    public Entity entity() {
        if (entity == null) entity = entity("entity", "at");
        return entity;
    }

    public LivingEntity living() {
        return entity() instanceof LivingEntity l ? l : null;
    }

    public Entity target() {
        if (target == null) target = entity("target", "targetAt");
        return target;
    }

    private Entity entity(String typeKey, String atKey) {
        String type = str(typeKey);
        if (type.isEmpty()) return null;
        Entity made;
        if (type.equals("minecraft:player")) {
            made = player();
        } else {
            var kind = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.parse(type)).orElse(null);
            made = kind == null ? null : kind.create(level);
        }
        if (made != null && has(atKey)) {
            var at = in.getAsJsonArray(atKey);
            made.setPos(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble());
        }
        return made;
    }

    public BlockPos pos() {
        return pos("pos");
    }

    public BlockPos pos(String key) {
        if (!has(key)) return BlockPos.ZERO;
        var a = in.getAsJsonArray(key);
        return new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
    }

    public BlockState state() {
        return has("state") ? Mirror121.state(str("state")) : level.getBlockState(pos());
    }

    public ItemStack stack() {
        return stack("stack");
    }

    public ItemStack stack(String key) {
        if (!has(key)) return ItemStack.EMPTY;
        String s = str(key);
        var stack = Mirror121.stackOf(s, 1);
        if (s.startsWith("{")) {
            try {
                stack.setCount(net.minecraft.nbt.TagParser.parseTag(s).getInt("count"));
            } catch (Exception e) {
                // keeps 1
            }
        }
        return stack;
    }

    public net.minecraft.world.InteractionHand hand() {
        return str("hand").equals("off") ? net.minecraft.world.InteractionHand.OFF_HAND : net.minecraft.world.InteractionHand.MAIN_HAND;
    }

    public net.minecraft.core.Direction face() {
        return net.minecraft.core.Direction.from3DDataValue(i("face"));
    }

    /** The hit's source: an attacking player's, else its damage type's. */
    public net.minecraft.world.damagesource.DamageSource source() {
        if (has("attacker")) {
            var by = Mirror121.player(str("attacker"), has("attackerName") ? str("attackerName") : "Player", level);
            return level.damageSources().playerAttack(by);
        }
        return Mirror121.damageSource(level, has("damage") ? str("damage") : "minecraft:generic");
    }

    public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension(String key) {
        return net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                ResourceLocation.parse(has(key) ? str(key) : "minecraft:overworld"));
    }

    public void cancel(boolean canceled) {
        if (canceled) out.addProperty("cancel", true);
    }

    public void set(String key, Number value) {
        out.addProperty(key, value);
    }

    public void set(String key, boolean value) {
        out.addProperty(key, value);
    }

    public void set(String key, String value) {
        out.addProperty(key, value);
    }

    public void set(String key, JsonElement value) {
        out.add(key, value);
    }

    public static JsonArray posArray(BlockPos pos) {
        var a = new JsonArray();
        a.add(pos.getX());
        a.add(pos.getY());
        a.add(pos.getZ());
        return a;
    }
}
