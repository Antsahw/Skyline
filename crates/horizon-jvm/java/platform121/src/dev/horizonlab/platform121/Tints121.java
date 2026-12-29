package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/**
 * The mods' block and item tints (the colours they register with Fabric's ColorProviderRegistry,
 * which puts them into the client's BlockColors and ItemColors as those are made), for Horizon's
 * mesher, which knows vanilla's. Each block's colour for tint indices 0 and 1 is asked in a world
 * whose every biome colour is a marker, so what it reads (grass, foliage, water) is known; one
 * that reads none is a constant.
 */
final class Tints121 {
    private Tints121() {}

    private static final int GRASS = 0x010203, FOLIAGE = 0x040506, WATER = 0x0A0B0C;

    private static net.minecraft.client.color.block.BlockColors blockColors;

    /** The client's block colours, made once: Fabric fills them with the mods' providers as they are made. */
    private static net.minecraft.client.color.item.ItemColors itemColors;

    /** One ItemColors for the whole JVM: Fabric's registry refuses a second one ("Cannot set colorMap twice"). */
    static synchronized net.minecraft.client.color.item.ItemColors itemColors() {
        if (itemColors == null) itemColors = clients(net.minecraft.client.color.item.ItemColors.class);
        if (itemColors == null) itemColors = net.minecraft.client.color.item.ItemColors.createDefault(blockColors());
        return itemColors;
    }

    static synchronized net.minecraft.client.color.block.BlockColors blockColors() {
        if (blockColors == null) blockColors = clients(net.minecraft.client.color.block.BlockColors.class);
        if (blockColors == null) blockColors = net.minecraft.client.color.block.BlockColors.createDefault();
        return blockColors;
    }

    /**
     * The running client's own colours, where there is one: mods that register theirs as it starts put them into these
     * (Architectury's ColorHandlerRegistry), and one made anew has none of them.
     */
    private static <T> T clients(Class<T> kind) {
        return of(net.minecraft.client.Minecraft.getInstance(), kind);
    }

    /** The loaded client's colours, kept as the one of the bridge's own takes its place (Screens121.minecraft). */
    static synchronized void keep(net.minecraft.client.Minecraft client) {
        if (blockColors == null) blockColors = of(client, net.minecraft.client.color.block.BlockColors.class);
        if (itemColors == null) itemColors = of(client, net.minecraft.client.color.item.ItemColors.class);
    }

    private static <T> T of(net.minecraft.client.Minecraft client, Class<T> kind) {
        if (client == null) return null;
        for (var field : net.minecraft.client.Minecraft.class.getDeclaredFields()) {
            if (field.getType() != kind) continue;
            try {
                field.setAccessible(true);
                return kind.cast(field.get(client));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    /** {block id: [a tint index's "grass", "foliage", "water", "none" or "#rrggbb"]}. */
    static synchronized String blocks() {
        var colors = blockColors();
        JsonObject out = new JsonObject();
        for (var block : BuiltInRegistries.BLOCK) {
            var id = BuiltInRegistries.BLOCK.getKey(block);
            if ("minecraft".equals(id.getNamespace())) continue;
            BlockState state = block.defaultBlockState();
            String[] kinds = new String[2];
            int last = -1;
            for (int index = 0; index < kinds.length; index++) {
                kinds[index] = kind(colors, state, index);
                if (!kinds[index].equals("none")) last = index;
            }
            if (last < 0) continue;
            JsonArray layers = new JsonArray();
            for (int index = 0; index <= last; index++) layers.add(kinds[index]);
            out.add(id.toString(), layers);
        }
        return out.toString();
    }

    /** The mods' item tints: {item id: [a tint index's ARGB, -1 for none]}, those with any. */
    static String items() {
        var colors = itemColors();
        JsonObject out = new JsonObject();
        for (var item : BuiltInRegistries.ITEM) {
            var id = BuiltInRegistries.ITEM.getKey(item);
            if ("minecraft".equals(id.getNamespace()) || item instanceof net.minecraft.world.item.SpawnEggItem) continue;
            var stack = new net.minecraft.world.item.ItemStack(item);
            int[] tints = new int[2];
            int last = -1;
            for (int index = 0; index < tints.length; index++) {
                try {
                    tints[index] = colors.getColor(stack, index);
                } catch (RuntimeException | LinkageError e) {
                    tints[index] = -1;
                }
                if (tints[index] != -1) last = index;
            }
            if (last < 0) continue;
            JsonArray layers = new JsonArray();
            for (int index = 0; index <= last; index++) layers.add(tints[index]);
            out.add(id.toString(), layers);
        }
        return out.toString();
    }

    private static String kind(net.minecraft.client.color.block.BlockColors colors, BlockState state, int index) {
        int color;
        try {
            color = colors.getColor(state, new Markers(state), BlockPos.ZERO, index);
        } catch (RuntimeException | LinkageError e) {
            return "none";
        }
        if (color == -1) return "none";
        return switch (color & 0xFFFFFF) {
            case GRASS -> "grass";
            case FOLIAGE -> "foliage";
            case WATER -> "water";
            default -> String.format("#%06x", color & 0xFFFFFF);
        };
    }

    /** A world of `state` everywhere whose biome colours are the markers. */
    private record Markers(BlockState state) implements BlockAndTintGetter {
        @Override public float getShade(Direction side, boolean shade) { return 1.0f; }
        @Override public LevelLightEngine getLightEngine() { return null; }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (resolver == BiomeColors.GRASS_COLOR_RESOLVER) return GRASS;
            if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) return FOLIAGE;
            if (resolver == BiomeColors.WATER_COLOR_RESOLVER) return WATER;
            return 0xFFFFFF;
        }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return state; }
        @Override public FluidState getFluidState(BlockPos pos) { return state.getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }
}
