package dev.horizonlab.platform120;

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
 * One thing Horizon did, told to the mods as their loader's event ({@link Loader120#event}):
 * what Horizon says of it ({@code in}, JSON) as the mirror's objects, and what the mods changed
 * ({@code out}, JSON: {@code cancel} and the event's own fields). The keys Horizon sends:
 * {@code player}/{@code name} (the acting player's UUID and name), {@code entity} and
 * {@code at} (the entity's type and position: the player for {@code minecraft:player}),
 * {@code target}/{@code targetAt} (a second entity), {@code pos} (a block, [x, y, z]),
 * {@code state} (its block state), {@code face}, {@code hand} ("off" for the off hand),
 * {@code stack} (SNBT or id), {@code damage} (a damage type), {@code attacker} (an attacking
 * player's UUID), {@code amount}, {@code text}, {@code from}/{@code to} (dimensions).
 */
public final class Event120 {
    public final ServerLevel level;
    public final JsonObject in;
    public final JsonObject out = new JsonObject();
    private ServerPlayer player;
    private Entity entity;
    private Entity target;

    Event120(ServerLevel level, JsonObject in) {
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
        if (player == null && has("player")) player = Mirror120.player(str("player"), has("name") ? str("name") : "Player", level);
        return player;
    }

    public ServerPlayer playerOrThrow() {
        var p = player();
        if (p == null) throw new IllegalStateException("no player");
        return p;
    }

    /** The entity the event is about: the player for {@code minecraft:player}, else a fresh one of its type at {@code at}. */
    public Entity entity() {
        if (entity == null) entity = entity("entity", "at", "health", "customName", "id");
        return entity;
    }

    public LivingEntity living() {
        return entity() instanceof LivingEntity l ? l : null;
    }

    public Entity target() {
        if (target == null) target = entity("target", "targetAt", "targetHealth", "targetCustomName", "targetId");
        return target;
    }

    private Entity entity(String typeKey, String atKey, String healthKey, String nameKey, String idKey) {
        String type = str(typeKey);
        if (type.isEmpty()) return null;
        Entity made;
        if (type.equals("minecraft:player")) {
            made = player();
        } else if (has(idKey)) {
            made = HorizonEntities120.standIn(level, i(idKey), type);
        } else {
            var kind = BuiltInRegistries.ENTITY_TYPE.getOptional(new ResourceLocation(type)).orElse(null);
            made = kind == null ? null : kind.create(level);
        }
        if (made != null && has(atKey)) {
            var at = in.getAsJsonArray(atKey);
            made.setPos(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble());
        }
        // Horizon's mob as it stands, as far as the stand-in can be it.
        if (made != null && !(made instanceof ServerPlayer)) {
            if (has(healthKey) && made instanceof LivingEntity living) living.setHealth(f(healthKey));
            if (has(nameKey)) made.setCustomName(net.minecraft.network.chat.Component.literal(str(nameKey)));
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
        return has("state") ? Mirror120.state(str("state")) : level.getBlockState(pos());
    }

    public ItemStack stack() {
        return stack("stack");
    }

    public ItemStack stack(String key) {
        if (!has(key)) return ItemStack.EMPTY;
        String s = str(key);
        if (!s.startsWith("{")) return Mirror120.stack(s, 1, 0);
        try {
            return ItemStack.of(net.minecraft.nbt.TagParser.parseTag(s));
        } catch (Exception unread) {
            return ItemStack.EMPTY;
        }
    }

    /** A stack as 1.20.1 writes it, for Horizon. */
    public static String written(ItemStack stack) {
        return stack.isEmpty() ? "" : stack.save(new net.minecraft.nbt.CompoundTag()).toString();
    }

    /** The stacks under `key`, in order. */
    public java.util.List<ItemStack> stacks(String key) {
        var out = new java.util.ArrayList<ItemStack>();
        if (has(key)) {
            for (var one : in.getAsJsonArray(key)) {
                in.addProperty("one", one.getAsString());
                out.add(stack("one"));
            }
        }
        return out;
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
            var by = Mirror120.player(str("attacker"), has("attackerName") ? str("attackerName") : "Player", level);
            return level.damageSources().playerAttack(by);
        }
        return Mirror120.damageSource(level, has("damage") ? str("damage") : "minecraft:generic");
    }

    public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension(String key) {
        return net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                new ResourceLocation(has(key) ? str(key) : "minecraft:overworld"));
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
