package dev.horizonlab.platform121;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

/**
 * Stacks of items this game doesn't have (another runtime's mod's, a 26.3 mod's): a 1.21.1 codec
 * refuses a whole stack, and a whole container of stacks, for one unknown item. Coming in, each is
 * carried as paper holding the original in its custom data ({@link #in}); going out to Horizon,
 * the original comes back with the count it has now ({@link #out}).
 */
final class Foreign121 {
    private static final String KEY = "horizon_foreign";

    private Foreign121() {}

    /** {@code tag} with every stack of an unknown item wrapped (in place). */
    static CompoundTag in(CompoundTag tag) {
        Tag root = swap(tag, true);
        if (root instanceof CompoundTag c) return c;
        walk(tag, true);
        return tag;
    }

    /** SNBT Horizon gave, with every stack of an unknown item wrapped. */
    static String in(String snbt) {
        if (snbt == null || !snbt.startsWith("{")) return snbt;
        try {
            return in(net.minecraft.nbt.TagParser.parseTag(snbt)).toString();
        } catch (Exception e) {
            return snbt;
        }
    }

    /** {@code tag} as SNBT for Horizon, every wrapped stack its original again. */
    static String out(CompoundTag tag) {
        if (!tag.toString().contains(KEY)) return tag.toString();
        CompoundTag copy = tag.copy();
        // The stack itself may be one carried (a planks stack taken out of a backpack).
        Tag root = swap(copy, false);
        if (root instanceof CompoundTag c) copy = c;
        walk(copy, false);
        return copy.toString();
    }

    /**
     * The stack {@code c} carried whole as paper: for a stack whose item this game names but whose
     * components it can't read (another runtime's item a stand-in stands for).
     */
    static net.minecraft.world.item.ItemStack carried(CompoundTag c) {
        Tag wrapped = wrap(c);
        return net.minecraft.world.item.ItemStack.parse(Registries121.provider(), wrapped)
                .orElse(net.minecraft.world.item.ItemStack.EMPTY);
    }

    private static void walk(Tag tag, boolean in) {
        if (tag instanceof CompoundTag c) {
            for (String key : c.getAllKeys().toArray(new String[0])) {
                Tag child = c.get(key);
                Tag swapped = child instanceof CompoundTag cc ? swap(cc, in) : null;
                if (swapped != null) c.put(key, swapped);
                else walk(child, in);
            }
        } else if (tag instanceof ListTag l) {
            for (int i = 0; i < l.size(); i++) {
                Tag child = l.get(i);
                Tag swapped = child instanceof CompoundTag cc ? swap(cc, in) : null;
                if (swapped != null) l.set(i, swapped);
                else walk(child, in);
            }
        }
    }

    /** The stack `c` wrapped (in) or unwrapped (out), or null when it is none to change. */
    private static Tag swap(CompoundTag c, boolean in) {
        if (in) {
            if (!c.contains("id", Tag.TAG_STRING) || !(c.contains("count") || c.contains("Count"))) return null;
            ResourceLocation id = ResourceLocation.tryParse(c.getString("id"));
            if (id == null || BuiltInRegistries.ITEM.containsKey(id) || ours(id.getNamespace())) return null;
            if (!Mirror121.old(c.getString("id")).equals(c.getString("id"))) {
                // The same item under the name it had here.
                CompoundTag named = c.copy();
                named.putString("id", Mirror121.old(c.getString("id")));
                return named;
            }
            return wrap(c);
        }
        CompoundTag components = c.getCompound("components");
        CompoundTag data = components.getCompound("minecraft:custom_data");
        if (!data.contains(KEY, Tag.TAG_COMPOUND)) return null;
        CompoundTag original = data.getCompound(KEY).copy();
        int count = c.getInt("count");
        if (original.contains("Count")) original.putByte("Count", (byte) count);
        else original.putInt("count", count);
        return original;
    }

    private static java.util.Set<String> namespaces;

    /**
     * Whether a mod here has things of this namespace: what it writes with a count and an id that is no item is
     * something else of its own (Moonlight's soft fluids, in a jar), not another runtime's stack.
     */
    private static synchronized boolean ours(String namespace) {
        if (namespace.equals("minecraft")) return false;
        if (namespaces == null) {
            var all = new java.util.HashSet<String>();
            for (var registry : BuiltInRegistries.REGISTRY) {
                for (var key : registry.keySet()) all.add(key.getNamespace());
            }
            namespaces = all;
        }
        return namespaces.contains(namespace);
    }

    private static CompoundTag wrap(CompoundTag c) {
        {
            String id = c.getString("id");
            int count = Math.max(1, Math.min(99, c.contains("count") ? c.getInt("count") : c.getByte("Count")));
            CompoundTag data = new CompoundTag();
            data.put(KEY, c.copy());
            CompoundTag components = new CompoundTag();
            components.put("minecraft:custom_data", data);
            components.putInt("minecraft:max_stack_size", count);
            components.put("minecraft:item_name", StringTag.valueOf(
                    "{\"text\":\"" + id.replace("\"", "") + "\"}"));
            CompoundTag wrapped = new CompoundTag();
            wrapped.putString("id", "minecraft:paper");
            wrapped.putInt("count", count);
            wrapped.put("components", components);
            return wrapped;
        }
    }
}
