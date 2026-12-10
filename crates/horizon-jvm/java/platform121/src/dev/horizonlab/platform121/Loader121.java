package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;

/**
 * The mod loader under the 1.21.1 platform (docs/java-bridge-121.md, M7): what the mirror asks of
 * the loader's own API, so the same sources build the platform for the Fabric JVM and for the
 * NeoForge JVM, as Loader120 does for 1.20.1. Each JVM runs one loader; {@link #get} is that one.
 * Everything not here is Minecraft 1.21.1's and the same under both.
 */
public interface Loader121 {
    // The server's life.

    void serverStarting(MinecraftServer server);

    /** What a model does to the pose where it is shown (vanilla: its file's display transform). */
    default void applyTransform(net.minecraft.client.resources.model.BakedModel model,
            net.minecraft.world.item.ItemDisplayContext context, com.mojang.blaze3d.vertex.PoseStack pose, boolean left) {
        model.getTransforms().getTransform(context).apply(left, pose);
    }

    /** This loader's name, which keys what it saves. */
    /**
     * One item of the first of {@code stacks} (a Horizon hopper's slots, in order) that the
     * block at {@code pos} takes through {@code face}, as the loader's own hopper asks (Fabric's
     * Transfer API, NeoForge's item handler capability): its index; -1 when none fits, -2 when
     * the block holds no items there.
     */
    default int hopperInsert(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos, int face,
            java.util.List<net.minecraft.world.item.ItemStack> stacks) {
        return Hoppers121.insert(Hoppers121.container(level, pos, face), face, stacks);
    }

    /**
     * One item out of the block at {@code pos} through {@code face}: the first it offers that
     * the hopper has room for ({@code anyRoom}: an empty slot; else one of {@code partial}). The
     * item; empty when none moved; null when the block holds no items there.
     */
    default net.minecraft.world.item.ItemStack hopperExtract(net.minecraft.server.level.ServerLevel level,
            net.minecraft.core.BlockPos pos, int face, boolean anyRoom, java.util.List<net.minecraft.world.item.ItemStack> partial) {
        return Hoppers121.extract(Hoppers121.container(level, pos, face), face, anyRoom, partial);
    }

    /** An item's burn time in a furnace (vanilla's fuel map, which Fabric's FuelRegistry fills). */
    default int burnTime(net.minecraft.world.item.Item item) {
        return net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.getFuel().getOrDefault(item, 0);
    }

    /** An item's chance to add a composter layer (vanilla's map, which Fabric's registry fills). */
    default float compostChance(net.minecraft.world.item.Item item) {
        return net.minecraft.world.level.block.ComposterBlock.COMPOSTABLES.getFloat(item.asItem());
    }

    /** How many global loot modifiers the loader has (NeoForge's); none, Horizon asks no more. */
    default int lootModifiers() {
        return 0;
    }

    /** What a loot table's roll becomes after the loader's global loot modifiers (NeoForge's). */
    default java.util.List<net.minecraft.world.item.ItemStack> modifyLoot(net.minecraft.resources.ResourceLocation table,
            it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack> items,
            net.minecraft.world.level.storage.loot.LootContext context) {
        return items;
    }

    /** A mob Horizon runs died (NeoForge's LivingDeathEvent, Fabric's AFTER_DEATH): true when a mod canceled it. */
    default boolean livingDeath(net.minecraft.world.entity.LivingEntity entity, net.minecraft.world.damagesource.DamageSource source) {
        return false;
    }

    /** Its drops, as the mods leave them (NeoForge's LivingDropsEvent): null when they took them all. */
    default java.util.Collection<net.minecraft.world.entity.item.ItemEntity> livingDrops(net.minecraft.world.entity.LivingEntity entity,
            net.minecraft.world.damagesource.DamageSource source, java.util.Collection<net.minecraft.world.entity.item.ItemEntity> drops,
            boolean recentlyHit) {
        return drops;
    }

    /** A player took a crafting grid's result (NeoForge's ItemCraftedEvent). */
    default void itemCrafted(ServerPlayer player, net.minecraft.world.item.ItemStack stack, net.minecraft.world.Container grid) {}

    /** A player took a furnace's result (NeoForge's ItemSmeltedEvent). */
    default void itemSmelted(ServerPlayer player, net.minecraft.world.item.ItemStack stack) {}

    /** A player picked up a ground item (NeoForge's ItemEntityPickupEvent.Post). */
    default void itemPickedUp(ServerPlayer player, net.minecraft.world.entity.item.ItemEntity item, net.minecraft.world.item.ItemStack original) {}

    /** A player tamed an animal Horizon runs (NeoForge's AnimalTameEvent): true when a mod canceled it. */
    default boolean animalTame(net.minecraft.world.entity.animal.Animal animal, ServerPlayer player) {
        return false;
    }

    /**
     * Which of the events Horizon can tell ({@code names}, Horizon's names: "incomingDamage",
     * "rightClickBlock"...) some mod listens to; Horizon tells only those.
     */
    default String[] listened(String[] names) {
        return new String[0];
    }

    /** One of Horizon's events ({@link Event121}), told as the loader's: what the mods changed goes in its {@code out}. */
    default void event(String name, Event121 event) {}

    default String name() { return "fabric"; }

    /** What the mods keep on a player (data attachments), or null for nothing. */
    default net.minecraft.nbt.CompoundTag savePlayerData(ServerPlayer player) { return null; }

    /** Takes back what {@link #savePlayerData} gave. */
    default void loadPlayerData(ServerPlayer player, net.minecraft.nbt.CompoundTag tag) {}

    /** The mods' configs their content reads before any world opens (a creative tab's items). */
    default void contentConfigs() {}

    void levelLoaded(MinecraftServer server, ServerLevel level);

    void serverStarted(MinecraftServer server);

    /** The data-driven registries the loader's mods add (beside vanilla's worldgen ones). */
    List<RegistryDataLoader.RegistryData<?>> modWorldgenRegistries();

    /** The source of the mods' own resource or data packs; null when it can't be had. */
    RepositorySource modPacks(PackType type);

    /** The mods' biome modifications applied to `registries`. */
    void finalizeBiomes(RegistryAccess registries);

    /** A block entity came into a level (a chunk loading it, or placed). */
    void blockEntityLoaded(BlockEntity entity, ServerLevel level);

    void playerJoined(MinecraftServer server, ServerPlayer player);

    /** A block Horizon broke (`state` is what it was). */
    void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state);

    void serverTickStart(MinecraftServer server);

    void levelTickStart(ServerLevel level);

    void levelTickEnd(ServerLevel level);

    void serverTickEnd(MinecraftServer server);

    // The client: keys, ticks, HUD, resources, models, fluids.

    /** The mods' key mappings. */
    List<KeyMapping> modKeyMappings();

    /** A client tick's start and end listeners. */
    void clientTick(Minecraft minecraft);

    /** The mods' HUD layers, drawn into `graphics`. */
    void hud(GuiGraphics graphics);

    /** The client's resources when the loader's client has them loaded; null: the platform makes them. */
    ReloadableResourceManager clientResources();

    /** What the mods registered for client reloads, in the order the loader runs them. */
    List<PreparableReloadListener> clientReloadListeners();

    /** Every model the loader's client baked; null: the platform bakes them. */
    Map<ModelResourceLocation, BakedModel> bakedModels();

    /** Around the platform's own baking: the loader's model hooks ready (closed after). */
    AutoCloseable beginBaking(net.minecraft.server.packs.resources.ResourceManager resources, java.util.concurrent.Executor executor);

    /** Whether a mod's model is drawn by its code (per position), not from its quads alone. */
    boolean drawnByCode(BakedModel model);

    /** The block at `pos` drawn by its model's code into `out`. */
    void renderModel(BlockAndTintGetter view, BakedModel model, BlockState state, BlockPos pos, VertexConsumer out, long seed);

    /** How a mod's fluid is drawn: {still, flowing, tint or null}, or null to look elsewhere. */
    String[] fluidLook(Fluid fluid);

    // Payloads between the mods' halves.

    /** A packet the server sends `player` (custom payloads go to Horizon). */
    void sent(ServerPlayer player, Packet<?> packet);

    /** A payload the real player's client half sent: given to the mod's server receiver. */
    boolean receive(ServerPlayer player, String channel, byte[] body);

    /** A payload a mod's client half sends. */
    void clientSend(CustomPacketPayload payload);

    /** A payload for the mods' client half in this JVM. */
    boolean clientReceive(String channel, byte[] body);

    /** The loader this JVM runs, found once. */
    static Loader121 get() {
        return Holder.LOADER;
    }

    /**
     * Whether the client is headless now: no GL, no window, no frames of its own; the platform's
     * mixins for that (GL calls stopped, atlases by name, keys from Horizon) are on. Always under
     * Fabric, whose runtime makes a client with none. NeoForge's client is a real one until it
     * has loaded; then {@link #goHeadless} parks it.
     */
    static boolean headless() {
        return Holder.headless;
    }

    /** From now on the client is headless: its render thread parks (MinecraftParkMixin). */
    static void goHeadless() {
        Holder.headless = true;
    }

    /** `then` on the render thread once the client has loaded (no overlay), before it parks. */
    static void whenLoaded(Runnable then) {
        Holder.whenLoaded = then;
    }

    /** MinecraftParkMixin, each frame until it has run: the {@link #whenLoaded} waiting, if due. */
    static void runWhenLoaded(boolean loaded) {
        Runnable then = Holder.whenLoaded;
        if (then != null && loaded) {
            Holder.whenLoaded = null;
            then.run();
        }
    }

    final class Holder {
        private Holder() {}

        /** Read by the GL mixins from the first GL call: not through LOADER, which is made later. */
        static volatile boolean headless = exists("net.fabricmc.loader.api.FabricLoader");

        static volatile Runnable whenLoaded;

        static final Loader121 LOADER = find();

        private static Loader121 find() {
            String name = exists("net.fabricmc.loader.api.FabricLoader")
                    ? "dev.horizonlab.platform121.FabricLoader121"
                    : "dev.horizonlab.platform121.NeoLoader121";
            try {
                return (Loader121) Class.forName(name).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("no 1.21.1 loader side: " + name, e);
            }
        }

        private static boolean exists(String name) {
            try {
                Class.forName(name, false, Loader121.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException e) {
                return false;
            }
        }
    }
}
