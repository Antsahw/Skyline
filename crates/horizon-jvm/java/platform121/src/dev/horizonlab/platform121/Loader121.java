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

    /** The mods' settings screens by mod id, each made over the screen it goes back to (Mod Menu's, for Fabric). */
    default java.util.Map<String, java.util.function.UnaryOperator<net.minecraft.client.gui.screens.Screen>> configScreens() {
        return Config121.modMenu();
    }

    /** A mod's name as people read it; its id when it has none. */
    default String modName(String id) {
        return id;
    }

    /** Where a stack is worn, by its item or its block (`Equipable`); null for one that isn't. */
    default net.minecraft.world.entity.EquipmentSlot wornOn(net.minecraft.world.item.ItemStack stack) {
        var worn = net.minecraft.world.item.Equipable.get(stack);
        return worn == null ? null : worn.getEquipmentSlot();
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

    /** It is in the level with all it is given: at once for one loaded, after the call that placed it for a new one. */
    default void blockEntityReady(BlockEntity entity) {}

    /** A block entity goes as with its chunk, its block still there: before its setRemoved. */
    default void blockEntityUnloads(BlockEntity entity) {}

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

    /**
     * The client the loader itself loaded, when the platform's stand-in is another: a mod that kept
     * `Minecraft.getInstance()` from then asks that one (Client121 keeps it as the stand-in is).
     */
    default Minecraft loadedClient() {
        return null;
    }

    /** Whether a mod's entity sends its own data with vanilla's spawn packet ({@link #spawnData}). */
    default boolean sendsSpawnData(net.minecraft.world.entity.Entity entity) {
        return false;
    }

    /** What `server` sends with its spawn packet, read by the client's `copy` of it. */
    default void spawnData(net.minecraft.world.entity.Entity server, net.minecraft.world.entity.Entity copy) {}

    /** A client's copy of a mod's entity came into its level, or left it. */
    default void clientEntityJoined(net.minecraft.world.entity.Entity copy, net.minecraft.client.multiplayer.ClientLevel level) {}

    default void clientEntityLeft(net.minecraft.world.entity.Entity copy) {}

    /** The inputs mods listen to beside their key mappings (Keys121.MOUSE and WHEEL codes). */
    default int[] clientInputs() {
        // The use button: what is held in use is let go with it.
        return new int[] {Keys121.MOUSE - 1};
    }

    /** Whether the game gives a key to every mapping that is on it (NeoForge's), not to one alone. */
    default boolean everyMapping() {
        return false;
    }

    /** Whether the client half hears clicks ({@link #clientUse}), so nothing has to stand in for what it does with them. */
    default boolean hearsClicks() {
        return false;
    }

    /** The player uses what they hold, or what they look at: the client's own events for it. */
    default Input121.Said clientUse(Minecraft minecraft, net.minecraft.world.InteractionHand hand) {
        return Input121.Said.NOTHING;
    }

    /** The player hits what they look at. */
    default Input121.Said clientAttack(Minecraft minecraft) {
        return Input121.Said.NOTHING;
    }

    /** The client is up, once: before a mod's client half first hears or draws anything. */
    default void clientStarted(Minecraft minecraft) {}

    /** An item's say on a click before the block's own (Forge's `onItemUseFirst`: a wrench, a controller on its link). */
    default net.minecraft.world.InteractionResult useFirst(net.minecraft.world.item.ItemStack stack,
            net.minecraft.world.item.context.UseOnContext context) {
        return net.minecraft.world.InteractionResult.PASS;
    }

    /** A mouse button (GLFW's number) down or up; true when a mod took it. */
    default boolean clientButton(Minecraft minecraft, int button, boolean down) {
        return false;
    }

    /** The wheel turned; true when a mod took it. */
    default boolean clientScroll(Minecraft minecraft, double x, double y) {
        return false;
    }

    default void clientKey(Minecraft minecraft, int key, boolean down) {}

    /** What the mods draw in the world itself (World121 reads what they draw), from `camera`. */
    default void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) {}

    /** A menu as the client makes it, from what the server's sending of it says (ClientMenus121): `data` writes it, or null. */
    default net.minecraft.world.inventory.AbstractContainerMenu clientMenu(net.minecraft.world.inventory.MenuType<?> type, int id,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.MenuProvider provider,
            java.util.function.Consumer<?> data) throws Exception {
        return type.create(id, player.getInventory());
    }

    /** One input on an open screen, as Horizon sends it: `kind` is press, release, drag, move, scroll, key or char. */
    record ScreenInput(String kind, double x, double y, int button, double dx, double dy, double scroll, int key, int scancode, int mods,
            char typed) {}

    /** `next` opens over `before` (null: over none): what opens instead, where a mod says so. */
    default net.minecraft.client.gui.screens.Screen screenOpening(net.minecraft.client.gui.screens.Screen before, net.minecraft.client.gui.screens.Screen next) {
        return next;
    }

    /** An open screen goes. */
    default void screenClosing(net.minecraft.client.gui.screens.Screen screen) {}

    /** A screen's frame, with what the mods draw around it (JEI's list, a sorter's buttons). */
    default void drawScreen(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics, int x, int y, float partial) {
        screen.renderWithTooltip(graphics, x, y, partial);
    }

    /** A tick of an open screen: `its` own, and the mods' around it. */
    default void screenTick(net.minecraft.client.gui.screens.Screen screen, Runnable its) {
        its.run();
    }

    /** An input on an open screen: the mods', then `its` own unless one of them took it, then theirs again. */
    default void screenInput(net.minecraft.client.gui.screens.Screen screen, ScreenInput input, java.util.function.BooleanSupplier its) {
        its.getAsBoolean();
    }

    /** A stand-in client level was made: what the loader patched into it. */
    default void clientLevelMade(net.minecraft.client.multiplayer.ClientLevel level) {}

    /** The tooltip mods' say on a stack's lines (NeoForge's ItemTooltipEvent, Fabric's callback). */
    default void tooltip(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.player.Player player,
            List<net.minecraft.network.chat.Component> lines, net.minecraft.world.item.TooltipFlag flag,
            net.minecraft.world.item.Item.TooltipContext context) {}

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
    boolean drawnByCode(BakedModel model, net.minecraft.world.level.block.state.BlockState state);

    /** The block at `pos` drawn by its model's code into `out`. */
    void renderModel(BlockAndTintGetter view, BakedModel model, BlockState state, BlockPos pos, VertexConsumer out, long seed);

    /** The world a block's model draws in. */
    default BlockAndTintGetter drawsIn(net.minecraft.world.level.Level level) {
        return new Models121.View(level);
    }

    /**
     * The client's `copy` of the block entity `server` takes what the server sends of it: with its
     * chunk (`first`; already loaded as vanilla loads it), or as an update since.
     */
    default void clientLoad(BlockEntity copy, BlockEntity server, boolean first) {
        if (!first) copy.loadWithComponents(server.getUpdateTag(server.getLevel().registryAccess()), server.getLevel().registryAccess());
    }

    /** The sprites of the block atlas the loader's client stitched; none where it has no atlas. */
    default java.util.Collection<net.minecraft.client.renderer.texture.TextureAtlasSprite> blockSprites() {
        return List.of();
    }

    /** How a mod's fluid is drawn: {still, flowing, tint or null}, or null to look elsewhere. */
    String[] fluidLook(Fluid fluid);

    // Payloads between the mods' halves.

    /** A packet the server sends `player` (custom payloads go to Horizon). */
    void sent(ServerPlayer player, Packet<?> packet);

    /** A payload the real player's client half sent: given to the mod's server receiver. */
    boolean receive(ServerPlayer player, String channel, byte[] body);

    /** A connection between the two halves is there: what the loader would have agreed on over it. */
    default void connected(net.minecraft.network.Connection line) {}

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
        static volatile boolean headless = fabric();

        static volatile Runnable whenLoaded;

        static final Loader121 LOADER = find();

        /** Fabric's loader, and not its likeness a NeoForge mod brings (Forgified Fabric API). */
        private static boolean fabric() {
            return !exists("net.neoforged.fml.loading.FMLLoader") && exists("net.fabricmc.loader.api.FabricLoader");
        }

        private static Loader121 find() {
            String name = fabric()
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

    /** The thread this is called on now runs the client's half of the game, or the server's: for a loader that tells them apart. */
    default void side(boolean client) {}

    /** What a mod noted on `from` (the loader's persistent data), noted on `to`. */
    default void keepNotes(net.minecraft.world.entity.Entity from, net.minecraft.world.entity.Entity to) {}

    /** A cart is on a mod's rail: what the loader lets the rail's block do about it. */
    default void cartPassed(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at,
            net.minecraft.world.entity.vehicle.AbstractMinecart cart) {}

    /** Whether a client that was never told otherwise has this resource pack on. */
    default boolean startsOn(net.minecraft.server.packs.repository.Pack pack) {
        return pack.isRequired() || pack.getPackSource().shouldAddAutomatically();
    }

    /** The client half's connection: `player` is in the world, and leaves it. */
    default void clientJoined(net.minecraft.client.Minecraft client) {}

    default void clientLeft(net.minecraft.client.Minecraft client) {}

    /** A player leaves the game. */
    default void playerLeft(MinecraftServer server, ServerPlayer player) {}

    /** The game tests the mods bring ({@link GameTests121}). */
    default java.util.List<net.minecraft.gametest.framework.TestFunction> gameTests() {
        return java.util.List.of();
    }

    /** Another block is at `pos` now: what was remembered of it is asked again (NeoForge's capabilities). */
    default void blockChanged(ServerLevel level, net.minecraft.core.BlockPos pos) {}

    /**
     * A block is about to be set. True: the loader keeps what was there, asks the mods whether the new one may
     * stay and tells it that it is placed itself (NeoForge, while an item is used on a block).
     */
    default boolean capturing(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, int flags) {
        return false;
    }

    /** A player no person plays (NeoForge's FakePlayer), whom the loader gives what they need itself. */
    default boolean fake(ServerPlayer player) {
        return false;
    }

    /** Something a block or an entity did that others may notice (sculk, a mod's listener): the loader's event of it. */
    default void gameEvent(ServerLevel level, net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
            net.minecraft.world.phys.Vec3 at, net.minecraft.world.level.gameevent.GameEvent.Context context) {}

    /** What the mods keep on a chunk (attachments, capabilities), into `tag`; `loadChunkData` gives it back. */
    default void saveChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {}

    default void loadChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {}

    /** The world is about to close: the server stops, its levels unload. */
    default void serverStop(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {}

    /** The server, stopped, starts again for the world opened now (after {@link #serverStop}). */
    default void serverStartAgain(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {}

    /**
     * What the mods attach to a level is read from its storage, and kept with it: as a level's constructor does in
     * the game (a mirror's never ran), and again as another world's storage is put in it.
     */
    default void levelData(net.minecraft.server.level.ServerLevel level) throws ReflectiveOperationException {}

    /** {@link #levelData}, a failure said and no more. */
    default void readLevelData(net.minecraft.server.level.ServerLevel level) {
        try {
            levelData(level);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.err.println("Loader121: what the mods keep on " + level.dimension().location() + " wasn't read: " + e
                    + (e.getCause() == null ? "" : " (" + e.getCause() + ")"));
        }
    }

    /** The model an item shows in a slot, when the loader's models say another for each place (separate_transforms). */
    default net.minecraft.client.resources.model.BakedModel inSlot(net.minecraft.client.resources.model.BakedModel model) {
        return model;
    }

    /** The loader's event for the mods' villager trades is told, where it has one: they are in VillagerTrades' tables then. */
    default void collectTrades() {}
}
