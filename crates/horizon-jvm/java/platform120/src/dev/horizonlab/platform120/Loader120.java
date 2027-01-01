package dev.horizonlab.platform120;

import java.util.List;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.EntityHitResult;

/**
 * The mod loader under the 1.20.1 platform (docs/java-bridge-120-forge.md): what the mirror asks
 * of the loader's own API, so the same sources build the platform for the Fabric JVM and for the
 * Forge JVM. Each JVM runs one loader; {@link #get} is that one. Everything not here is
 * Minecraft 1.20.1's and the same under both.
 */
public interface Loader120 {
    /** How long a stack burns in a furnace, in ticks: vanilla's table, which Fabric's registry of fuels is in. */
    default int burnTime(net.minecraft.world.item.ItemStack stack) {
        return net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.getFuel().getOrDefault(stack.getItem(), 0);
    }

    // Server events: the server starting, levels loading, players coming and going, ticks.

    /** The server starting and started, and the levels made so far loading: once. */
    void serverStart(MinecraftServer server, Iterable<ServerLevel> levels);

    /** Whether {@link #serverStart} ran. */
    boolean serverStarted();

    /** A level made after the start loading. */
    void levelLoaded(MinecraftServer server, ServerLevel level);

    void playerJoined(MinecraftServer server, ServerPlayer player);

    void playerLeft(MinecraftServer server, ServerPlayer player);

    /** The chunks around `pos` loading for the listeners that hear of chunks, once each. */
    void around(ServerLevel level, BlockPos pos);

    /** Whether any mod listens to server or level ticks. */
    boolean anyTickListeners();

    /** The start and end of a server tick and of `level`'s tick. */
    void serverTick(MinecraftServer server, ServerLevel level, long tick);

    /**
     * The client's `copy` of the block entity `server` takes what the server sends of it: with its
     * chunk (`first`), or as an update since. Fabric's mods that read it their own way do so in
     * Forge's method, which their porting library gives every block entity.
     */
    default void clientLoad(BlockEntity copy, BlockEntity server, boolean first) {
        var tag = server.getUpdateTag();
        try {
            copy.getClass().getMethod("handleUpdateTag", net.minecraft.nbt.CompoundTag.class).invoke(copy, tag);
        } catch (NoSuchMethodException | IllegalAccessException e) {
            copy.load(tag);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause() instanceof RuntimeException r ? r : new RuntimeException(e.getCause());
        }
    }

    /** The sprites of the client's own block atlas, where the loader's client made one (Forge's). */
    default java.util.Collection<net.minecraft.client.renderer.texture.TextureAtlasSprite> blockSprites() {
        return List.of();
    }

    // Client ticks: the headless client standing in for a player.

    /** Whether any mod listens to client ticks. */
    boolean clientTickListeners();

    /** A client tick's start and end listeners. */
    void clientTick(Minecraft minecraft);

    /** The mods' key mappings. */
    List<KeyMapping> modKeyMappings();

    // Players acting.

    /** A player uses an entity: the loader's listeners first; PASS lets vanilla's code run. */
    InteractionResult useEntity(ServerPlayer player, ServerLevel level, InteractionHand hand, Entity target, EntityHitResult hit);

    /** A player is about to break a block Horizon breaks: false when a listener stops it. */
    boolean beforeBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity);

    /** A break {@link #beforeBreak} stopped. */
    void canceledBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity);

    /** A block Horizon broke (`state` is what it was). */
    void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity);

    // Items moving: Horizon's hoppers on the mods' storages.

    /** Hoppers120.insert: the index of the stack one item of went in, or NOTHING / NO_STORAGE. */
    int hopperInsert(ServerLevel level, BlockPos pos, int face, List<ItemStack> stacks);

    /** Hoppers120.extract: one item taken, empty for none, null without storage. */
    ItemStack hopperExtract(ServerLevel level, BlockPos pos, int face, boolean anyRoom, List<ItemStack> partial);

    // Packets between the headless client and the server half.

    /** A packet the server sends `player`. */
    void toClient(ServerPlayer player, Packet<?> packet);

    /** A packet the client half sends the server. */
    void fromClient(Packet<?> packet);

    // Client resources and models: the loader's own model loading and rendering.

    /** Vanilla's and the mods' client resource packs. */
    MultiPackResourceManager clientResources();

    /** Every model baked, by location. */
    Map<ResourceLocation, BakedModel> topLevel();

    /** Every state's baked model. */
    Map<BlockState, BakedModel> baked();

    /** The blocks whose models are drawn by code. */
    String[] drawnByCode();

    /** The quads of the block at `pos`, as its model draws it there. */
    Object[] render(Level level, BlockPos pos);

    // Data: the mods' own packs and their changes to the world's registries.

    /** The source of the mods' own resource or data packs; null when it can't be had. */
    net.minecraft.server.packs.repository.RepositorySource modPacks(net.minecraft.server.packs.PackType type);

    /** The mods' biome modifications applied to `registries` (features, spawns, effects). */
    void finalizeBiomes(net.minecraft.core.RegistryAccess registries);

    /** Where this runtime's mods' entities' ids start (Entities120's FIRST_ID, FORGE_FIRST_ID). */
    int firstEntityId();

    /** The mods' lines added to an item's tooltip (`all`: its name and hover text so far). */
    void tooltip(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.TooltipFlag flag,
            List<net.minecraft.network.chat.Component> all);

    /** A mob of Horizon's died: the mods' death listeners hear it. How many ran. */
    int afterDeath(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source);

    /** Whether any mod listens to mobs being hurt (Horizon stops asking when none does). */
    boolean listensToDamage();

    /** See {@link #listensToDamage}: false when a mod cancels it. */
    boolean allowDamage(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source, float amount);

    /** Mod id to its settings screen's maker (the parent screen given, null here). */
    Map<String, java.util.function.Function<net.minecraft.client.gui.screens.Screen, net.minecraft.client.gui.screens.Screen>> settingsScreens();

    /** A mod's name, its id when unknown. */
    String modName(String id);

    /** A mod's mixin configs (their paths in its jar), and how to read a file of its jar. */
    record ModMixins(List<String> configs, java.util.function.Function<String, java.util.Optional<byte[]>> read) {}

    /** Every mod's mixin configs (Mixins120's index). */
    List<ModMixins> modMixins();

    /**
     * How a mod's fluid is drawn by the loader's own fluid API: {still texture, flowing
     * texture, tint (ARGB, as a number)}, or null to look elsewhere.
     */
    String[] fluidLook(net.minecraft.world.level.material.Fluid fluid);

    /**
     * The hook mods register their layers on living entities' renderers with, fired once as the
     * client fires it while it makes its renderers (mods load their item models there).
     */
    void featureRenderers(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context);

    /** The data packs' registries a world loads: vanilla's and those the loader's mods add. */
    java.util.List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>> worldgenRegistries();

    // The bridge's own checks of the loader.

    /** A payload down to the client half and one back up: what each side got, and canSend. */
    Object[] packetProbe(ServerPlayer player);

    /** A key mapping of the bridge's own, and how often a client tick saw it clicked. */
    Object[] keyProbe();

    /** The loader this JVM runs, found once. */
    static Loader120 get() {
        return Holder.LOADER;
    }

    /**
     * Whether the client is headless now: no GL, no window, no ticks of its own; the platform's
     * mixins for that (GL calls stopped, the window stood in for, keys from Horizon) are on.
     * Always under Fabric, whose runtime starts a client with none. Forge's client is a real
     * one until every mod has loaded; then {@link #goHeadless} parks it.
     */
    static boolean headless() {
        return Holder.headless;
    }

    /** From now on the client is headless ({@link #headless}): its render thread parks. */
    static void goHeadless() {
        Holder.headless = true;
    }

    /**
     * `then` on the render thread once the client has finished loading (its first resource
     * reload done: the models baked, the loading overlay gone), before it goes headless: Forge's
     * mods have loaded well before that (FMLLoadCompleteEvent), its models not.
     */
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

        /** What waits for the client to finish loading ({@link #whenLoaded}). */
        static volatile Runnable whenLoaded;

        static final Loader120 LOADER = find();

        /** Fabric's loader, and not its likeness a Forge mod brings (Forgified Fabric API). */
        private static boolean fabric() {
            return !exists("net.minecraftforge.fml.loading.FMLLoader") && exists("net.fabricmc.loader.api.FabricLoader");
        }

        private static Loader120 find() {
            String name = fabric()
                    ? "dev.horizonlab.platform120.FabricLoader120"
                    : "dev.horizonlab.platform120.ForgeLoader120";
            try {
                return (Loader120) Class.forName(name).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("no 1.20.1 loader side: " + name, e);
            }
        }

        private static boolean exists(String name) {
            try {
                Class.forName(name, false, Loader120.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException e) {
                return false;
            }
        }
    }

    /**
     * Which of the events Horizon can tell ({@code names}: "incomingDamage", "breakSpeed"...) some mod listens to; Horizon
     * tells only those.
     */
    default String[] listened(String[] names) {
        return new String[0];
    }

    /** One of Horizon's events ({@link Event120}), told as the loader's: what the mods changed goes in its {@code out}. */
    default void event(String name, Event120 event) {}

    /** How many global loot modifiers the mods have (Forge's); none, and Horizon asks no more. */
    default int lootModifiers() {
        return 0;
    }

    /** What a loot table's roll becomes after them. */
    default List<ItemStack> modifyLoot(ResourceLocation table, it.unimi.dsi.fastutil.objects.ObjectArrayList<ItemStack> items,
            net.minecraft.world.level.storage.loot.LootContext context) {
        return items;
    }

    /** The thread this is called on now runs the client's half of the game, or the server's: for a loader that tells them apart. */
    default void side(boolean client) {}

    /** The mouse buttons and the wheel (as Keys120 has them among the keys) the mods hear themselves. */
    default int[] clientInputs() {
        return new int[] {Keys120.MOUSE - 1};
    }

    /** The player uses what they hold, or what they look at: the client's own events for it. */
    default Input120.Said clientUse(Minecraft minecraft, InteractionHand hand) {
        return Input120.Said.NOTHING;
    }

    /** The player hits what they look at. */
    default Input120.Said clientAttack(Minecraft minecraft) {
        return Input120.Said.NOTHING;
    }

    /** The server's half of a hit on a block, before any digging; true when a mod took it. */
    default boolean serverAttack(ServerPlayer player, net.minecraft.world.phys.BlockHitResult hit) {
        return false;
    }

    /** A block entity is in the level now, as its chunk would tell it and the mods. */
    default void blockEntityLoaded(net.minecraft.world.level.block.entity.BlockEntity entity, net.minecraft.server.level.ServerLevel level) {}

    /** It is in the level with all it is given: at once for one loaded, after the call that placed it for a new one. */
    default void blockEntityReady(net.minecraft.world.level.block.entity.BlockEntity entity) {}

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
    default boolean clientScroll(Minecraft minecraft, double by) {
        return false;
    }

    default void clientKey(Minecraft minecraft, int key, boolean down) {}

    /** Whether the client half hears clicks ({@link #clientUse}), so nothing has to stand in for what it does with them. */
    default boolean hearsClicks() {
        return false;
    }

    /** A menu as the client makes it, from what the server's sending of it says (ClientMenus120): `data` writes it, or null. */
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

    /** The dark behind a screen was drawn (which Horizon draws itself): the mods hear of it. */
    default void screenBackground(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics) {}

    /** A tick of an open screen: `its` own, and the mods' around it. */
    default void screenTick(net.minecraft.client.gui.screens.Screen screen, Runnable its) {
        its.run();
    }

    /** An input on an open screen: the mods', then `its` own unless one of them took it, then theirs again. */
    default void screenInput(net.minecraft.client.gui.screens.Screen screen, ScreenInput input, java.util.function.BooleanSupplier its) {
        its.getAsBoolean();
    }

    /** A stand-in client level was made: the mods' client half hears of the world it is in. */
    default void clientLevelMade(net.minecraft.client.multiplayer.ClientLevel level) {}

    /** The mods' overlays the loader keeps beside the game's own, drawn into `graphics`. */
    default void hud(net.minecraft.client.gui.Gui gui, net.minecraft.client.gui.GuiGraphics graphics, int width, int height) {}

    /** What the mods draw in the world itself (World120 reads what they draw), from `camera`. */
    default void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) {}

    /** What a mod noted on `from` (the loader's persistent data), noted on `to`. */
    default void keepNotes(net.minecraft.world.entity.Entity from, net.minecraft.world.entity.Entity to) {}

    /** Whether the entity sends its client more than vanilla's packet when it appears ({@link ClientEntities120}). */
    default boolean sendsSpawnData(net.minecraft.world.entity.Entity entity) {
        return false;
    }

    /** What `server` sends its client as it appears, read by `copy`. */
    default void spawnData(net.minecraft.world.entity.Entity server, net.minecraft.world.entity.Entity copy) {}

    /** A client's copy of a mod's entity is in the client's level now, and gone from it. */
    default void clientEntityJoined(net.minecraft.world.entity.Entity copy, net.minecraft.client.multiplayer.ClientLevel level) {}

    default void clientEntityLeft(net.minecraft.world.entity.Entity copy) {}

    /** The game tests the mods bring ({@link GameTests120}). */
    default java.util.List<net.minecraft.gametest.framework.TestFunction> gameTests() {
        return java.util.List.of();
    }

    /** Something a block or an entity did that others may notice (sculk, a mod's listener): the loader's event of it. */
    default void gameEvent(ServerLevel level, net.minecraft.world.level.gameevent.GameEvent event,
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
            System.err.println("Loader120: what the mods keep on " + level.dimension().location() + " wasn't read: " + e
                    + (e.getCause() == null ? "" : " (" + e.getCause() + ")"));
        }
    }

    /** A cart of Horizon's is on a mod's rail (Forge's `onMinecartPass`). */
    default void cartPassed(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at,
            net.minecraft.world.entity.vehicle.AbstractMinecart cart) {}

    /** `player` is about to go from one level to another (`before`), or arrived there. True: they may not. */
    default boolean travels(MinecraftServer server, ServerPlayer player, ServerLevel from, ServerLevel to, boolean before) { return false; }

    /** The model an item shows in a slot, when the loader's models say another for each place (separate_transforms). */
    default net.minecraft.client.resources.model.BakedModel inSlot(net.minecraft.client.resources.model.BakedModel model) {
        return model;
    }

    /** The loader's event for the mods' villager trades is told, where it has one: they are in VillagerTrades' tables then. */
    default void collectTrades() {}
}
