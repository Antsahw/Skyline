package dev.horizonlab.platform120;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.items.IItemHandler;

/**
 * {@link Loader120} under Forge 1.20.1 (docs/java-bridge-120-forge.md, phase 3): Forge's events
 * posted on its bus as Forge's documentation describes them
 * (https://docs.minecraftforge.net/en/1.20.x/), its item handler capability for hoppers. Built
 * only into the Forge platform jar. Written from Forge's public API (its documentation and the
 * signatures of its public classes), never from its sources, which are LGPL.
 */
public final class ForgeLoader120 implements Loader120 {
    /** The item's own say first ({@code getBurnTime}), and the mods' (FurnaceFuelBurnTimeEvent). */
    @Override
    public int burnTime(net.minecraft.world.item.ItemStack stack) {
        return Math.max(0, net.minecraftforge.common.ForgeHooks.getBurnTime(stack, null));
    }

    private static final Set<String> FAILED = new HashSet<>();
    private boolean started;
    /** Forge's start of the mirror server has run (it can run once: it modifies the biomes). */
    private boolean aboutToStart;
    private final Set<Long> chunksLoaded = new HashSet<>();

    /** Posts `event` on Forge's bus; a listener that throws is said once and the call goes on. */
    static <T extends Event> T post(T event, String what) {
        // Each on its own: the bus ends an event at the first listener that throws, and every mod after it would miss it.
        MinecraftForge.EVENT_BUS.post(event, (listener, one) -> {
            try {
                listener.invoke(one);
            } catch (RuntimeException | LinkageError e) {
                var at = e.getStackTrace();
                if (FAILED.add(what + (at.length > 0 ? at[0] : ""))) Mirror120.log(what + ": a mod's listener failed: " + e + root(e));
            }
        });
        return event;
    }

    @Override
    public void serverStart(MinecraftServer server, Iterable<ServerLevel> levels) {
        if (started) return;
        started = true;
        // Through Forge's lifecycle hooks, as a server's start goes: they make the mirror the
        // current server (PacketDistributor's, ServerLifecycleHooks.getCurrentServer) and load
        // the mods' server configs, posting the events. Each falls back to its event alone.
        if (!aboutToStart) {
            aboutToStart = true;
            hook("server about to start", () -> net.minecraftforge.server.ServerLifecycleHooks.handleServerAboutToStart(server),
                    () -> post(new ServerAboutToStartEvent(server), "server about to start"));
        }
        hook("server starting", () -> net.minecraftforge.server.ServerLifecycleHooks.handleServerStarting(server),
                () -> post(new ServerStartingEvent(server), "server starting"));
        for (ServerLevel level : levels) post(new LevelEvent.Load(level), "level load");
        hook("server started", () -> net.minecraftforge.server.ServerLifecycleHooks.handleServerStarted(server),
                () -> post(new ServerStartedEvent(server), "server started"));
        if (net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer() != server) {
            Mirror120.log("Forge's current server isn't the mirror's: the mods' packets to all players fail");
        }
    }

    private static void hook(String what, Runnable hook, Runnable fallback) {
        try {
            hook.run();
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log(what + " through Forge's hooks failed (" + e + "): its event alone");
            for (StackTraceElement at : e.getStackTrace()) {
                if (at.getClassName().startsWith("net.minecraftforge")) Mirror120.log("    at " + at);
            }
            fallback.run();
        }
    }

    @Override public boolean serverStarted() { return started; }

    @Override
    public void levelLoaded(MinecraftServer server, ServerLevel level) {
        post(new LevelEvent.Load(level), "level load");
    }

    @Override
    public void playerJoined(MinecraftServer server, ServerPlayer player) {
        post(new PlayerEvent.PlayerLoggedInEvent(player), "player join");
        Screens120.clientPlayer(player);
        var client = Minecraft.getInstance();
        Mirror120.in(true, player.level(), () -> {
            post(new net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn(client.gameMode, client.player, Screens120.clientConnection()), "client join");
            // What the server's packets bring next: its recipes, its tags.
            post(new net.minecraftforge.client.event.RecipesUpdatedEvent(server.getRecipeManager()), "client recipes");
            post(new net.minecraftforge.event.TagsUpdatedEvent(client.level.registryAccess(), true, true), "client tags");
        });
    }

    @Override
    public void playerLeft(MinecraftServer server, ServerPlayer player) {
        Screens120.clientPlayer(player);
        var client = Minecraft.getInstance();
        Mirror120.in(true, player.level(), () -> post(new net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut(client.gameMode, client.player, Screens120.clientConnection()), "client leave"));
        post(new PlayerEvent.PlayerLoggedOutEvent(player), "player leave");
    }

    @Override
    public void around(ServerLevel level, BlockPos pos) {
        // The chunk at `pos` loading, once: Forge's ChunkEvent.Load, as a level's chunk source
        // fires it when a chunk is loaded.
        long key = (long) (pos.getX() >> 4) << 32 ^ (pos.getZ() >> 4) & 0xffffffffL ^ (long) level.dimension().location().hashCode() << 48;
        if (!chunksLoaded.add(key)) return;
        try {
            post(new ChunkEvent.Load(level.getChunk(pos), false), "a chunk loading");
        } catch (RuntimeException e) {
            if (FAILED.add("chunk")) Mirror120.log("a chunk's load event could not be made: " + e);
        }
    }

    /** Forge's bus can't say who listens without posting: ticks are always posted. */
    @Override public boolean anyTickListeners() { return true; }

    @Override
    public void serverTick(MinecraftServer server, ServerLevel level, long tick) {
        post(new TickEvent.ServerTickEvent(TickEvent.Phase.START, () -> true, server), "server tick start");
        post(new TickEvent.LevelTickEvent(LogicalSide.SERVER, TickEvent.Phase.START, level, () -> true), "level tick start");
        post(new TickEvent.LevelTickEvent(LogicalSide.SERVER, TickEvent.Phase.END, level, () -> true), "level tick end");
        post(new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, server), "server tick end");
    }

    @Override public boolean clientTickListeners() { return true; }

    @Override
    public void clientTick(Minecraft minecraft) {
        post(new TickEvent.ClientTickEvent(TickEvent.Phase.START), "client tick start");
        post(new TickEvent.ClientTickEvent(TickEvent.Phase.END), "client tick end");
    }

    /**
     * The mods' key mappings: the game's (Forge adds those registered with RegisterKeyMappingsEvent
     * to them) but vanilla's own, which are the options' fields (keyUp..., the hotbar's slots).
     */
    @Override
    public List<KeyMapping> modKeyMappings() {
        List<KeyMapping> mods = new ArrayList<>();
        var options = Minecraft.getInstance().options;
        if (options == null) return mods;
        Set<KeyMapping> vanilla = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (var field : net.minecraft.client.Options.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            try {
                if (field.getType() == KeyMapping.class) {
                    vanilla.add((KeyMapping) field.get(options));
                } else if (field.getType() == KeyMapping[].class && field.get(options) != options.keyMappings) {
                    vanilla.addAll(List.of((KeyMapping[]) field.get(options)));
                }
            } catch (IllegalAccessException e) {
                Mirror120.log("vanilla's key mappings could not be read: " + e);
            }
        }
        for (KeyMapping mapping : options.keyMappings) {
            if (!vanilla.contains(mapping)) mods.add(mapping);
        }
        return mods;
    }

    @Override
    public InteractionResult useEntity(ServerPlayer player, ServerLevel level, InteractionHand hand, Entity target, EntityHitResult hit) {
        var specific = post(new PlayerInteractEvent.EntityInteractSpecific(player, hand, target,
                hit.getLocation().subtract(target.position())), "entity use (at)");
        if (specific.isCanceled()) return specific.getCancellationResult();
        var plain = post(new PlayerInteractEvent.EntityInteract(player, hand, target), "entity use");
        if (plain.isCanceled()) return plain.getCancellationResult();
        return InteractionResult.PASS;
    }

    @Override
    public boolean beforeBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {
        return !post(new BlockEvent.BreakEvent(level, pos, state, player), "block break").isCanceled();
    }

    /** Forge has no event for a stopped break: its BreakEvent, cancelled, was it. */
    @Override public void canceledBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {}

    /** Forge has no event after a break: BreakEvent before it is the one mods hear. */
    @Override public void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {}

    private static IItemHandler handler(ServerLevel level, BlockPos pos, int face) {
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity == null) return null;
        return entity.getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.from3DDataValue(face)).orElse(null);
    }

    @Override
    public int hopperInsert(ServerLevel level, BlockPos pos, int face, List<ItemStack> stacks) {
        IItemHandler target = handler(level, pos, face);
        if (target == null) return Hoppers120.NO_STORAGE;
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            ItemStack one = stack.copyWithCount(1);
            for (int slot = 0; slot < target.getSlots(); slot++) {
                if (target.insertItem(slot, one, true).isEmpty()) {
                    target.insertItem(slot, one, false);
                    return i;
                }
            }
        }
        return Hoppers120.NOTHING;
    }

    @Override
    public ItemStack hopperExtract(ServerLevel level, BlockPos pos, int face, boolean anyRoom, List<ItemStack> partial) {
        IItemHandler source = handler(level, pos, face);
        if (source == null) return null;
        for (int slot = 0; slot < source.getSlots(); slot++) {
            ItemStack offered = source.extractItem(slot, 1, true);
            if (offered.isEmpty()) continue;
            if (!anyRoom && partial.stream().noneMatch(r -> ItemStack.isSameItemSameTags(r, offered))) continue;
            ItemStack taken = source.extractItem(slot, 1, false);
            if (!taken.isEmpty()) return taken;
        }
        return ItemStack.EMPTY;
    }

    /**
     * Forge's networking rides vanilla's custom payloads: a payload the server sends a mirror
     * player goes straight to Forge's client half (NetworkHooks.onCustomPayload, as the client's
     * packet listener hands it on), and one the client sends to the server half.
     */
    @Override
    public void toClient(ServerPlayer player, Packet<?> packet) {
        if (!(packet instanceof net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket payload)
                || player == null) {
            Dropped120.note(Dropped120.Kind.EXPECTED, "packet to the client " + packet.getClass().getSimpleName(), "vanilla's own");
            return;
        }
        Screens120.clientPlayer(player);
        // In the client's half: Forge refuses a client's packet on the server's side (EffectiveSide), and says nothing.
        Mirror120.in(true, player.level(), () -> Screens120.receiving(() -> deliver("to the client on " + payload.getIdentifier(), payload, Screens120.clientConnection())));
    }

    @Override
    public void fromClient(Packet<?> packet) {
        if (!(packet instanceof net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket payload)) return;
        ServerPlayer player = Screens120.standingIn();
        if (player == null) return;
        // Forge takes a thread for the server's by its thread group (EffectiveSide), and hands a
        // payload to the server's handlers only there: delivered from a thread of the server's
        // group, which is the conversation's meanwhile.
        dev.horizonlab.bridge.remote.Host.lend(net.minecraftforge.fml.util.thread.SidedThreadGroups.SERVER,
                "Horizon server work",
                // In the server's half: sent while a client's code runs, it found the client's copies of block entities.
                () -> Mirror120.in(false, player.level(),
                        () -> deliver("to the server on " + payload.getIdentifier(), payload, player.connection.connection)));
    }

    private static final java.util.Set<String> PACKETS_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void deliver(String what, net.minecraftforge.network.ICustomPacket<?> payload,
            net.minecraft.network.Connection connection) {
        boolean trace = System.getenv("HORIZON_120_PACKETS") != null;
        try {
            boolean taken = net.minecraftforge.network.NetworkHooks.onCustomPayload(payload, connection);
            if (!taken) Dropped120.note(Dropped120.Kind.LOST, "packet " + what, "Forge gave it to nobody");
            if (trace) System.out.println("ForgeLoader120: " + what + (taken ? "" : " (nobody took it)"));
        } catch (RuntimeException | LinkageError e) {
            if (PACKETS_FAILED.add(what + " " + e.getClass().getName())) {
                Throwable cause = e;
                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                Mirror120.log("a mod's packet " + what + " failed: " + cause);
                var frames = cause.getStackTrace();
                for (int i = 0; i < Math.min(frames.length, 8); i++) Mirror120.log("    at " + frames[i]);
            }
        }
    }

    /** The client's own packs, as Forge's client loaded them: vanilla's and every mod's. */
    @Override
    public synchronized MultiPackResourceManager clientResources() {
        if (resources == null) {
            var repository = Minecraft.getInstance().getResourcePackRepository();
            resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, repository.openAllSelected());
        }
        return resources;
    }

    /** Opened once: it is asked for each picture. Nobody closes it. */
    private MultiPackResourceManager resources;

    @Override
    public Map<ResourceLocation, BakedModel> topLevel() {
        return Minecraft.getInstance().getModelManager().getModelBakery().getBakedTopLevelModels();
    }

    @Override
    public java.util.Collection<net.minecraft.client.renderer.texture.TextureAtlasSprite> blockSprites() {
        try {
            var atlas = Minecraft.getInstance().getModelManager().getAtlas(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
            var sprites = ((dev.horizonlab.platform120.mixin.TextureAtlasAccess) atlas).horizon$sprites();
            return sprites == null ? List.of() : sprites.values();
        } catch (RuntimeException e) {
            Mirror120.log("Forge's block atlas can't be read: " + e);
            return List.of();
        }
    }

    @Override
    public Map<BlockState, BakedModel> baked() {
        Map<BlockState, BakedModel> out = new java.util.HashMap<>();
        var shaper = Minecraft.getInstance().getModelManager().getBlockModelShaper();
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) out.put(state, shaper.getBlockModel(state));
        }
        return out;
    }

    /**
     * The mods' states whose model is a mod's own code (a baked model class of its own, as
     * Forge's geometry loaders make them: connected textures, models of a block entity's data):
     * what they draw is asked for where they stand. Vanilla's and Forge's own model classes
     * (simple, multipart, weighted, composite, OBJ) draw the same everywhere, from their files.
     */
    @Override
    public String[] drawnByCode() {
        List<String> out = new ArrayList<>();
        for (var entry : baked().entrySet()) {
            BlockState state = entry.getKey();
            if ("minecraft".equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) continue;
            // Only a block with a block entity is asked for where it stands (Horizon draws by
            // code per block entity); any other keeps its files' model (Create's casings).
            if (!state.hasBlockEntity() || !Models120.makesEntity(state)) continue;
            if (!byCode(entry.getValue(), state)) continue;
            out.add(net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(state));
        }
        return out.toArray(new String[0]);
    }

    /** Whether `model`, or one a multipart or weighted one is made of, is a mod's own code. */
    private static boolean byCode(net.minecraft.client.resources.model.BakedModel model, BlockState state) {
        for (var part : Models120.parts(model, state)) if (byCode(part, state)) return true;
        String name = model.getClass().getName();
        return !name.startsWith("net.minecraft.") && !name.startsWith("net.minecraftforge.");
    }

    /**
     * The quads of the block at `pos`, as its model gives them there (Forge's model data, every
     * render type, every side): {sprites, corners (x y z u v, u v in the sprite), colours}, as
     * Models120.render answers.
     */
    @Override
    public Object[] render(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        var model = Minecraft.getInstance().getModelManager().getBlockModelShaper().getBlockModel(state);
        var view = new Models120.View(level);
        List<String> sprites = new ArrayList<>();
        List<Double> corners = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        try {
            var entity = level.getBlockEntity(pos);
            var data = model.getModelData(view, pos, state,
                    entity == null ? net.minecraftforge.client.model.data.ModelData.EMPTY : entity.getModelData());
            var random = net.minecraft.util.RandomSource.create();
            long seed = state.getSeed(pos);
            for (var type : model.getRenderTypes(state, net.minecraft.util.RandomSource.create(seed), data)) {
                for (int side = -1; side < 6; side++) {
                    random.setSeed(seed);
                    var direction = side < 0 ? null : net.minecraft.core.Direction.from3DDataValue(side);
                    for (var quad : model.getQuads(state, direction, random, data, type)) {
                        quad(quad, state, view, pos, sprites, corners, colors);
                    }
                }
            }
        } catch (RuntimeException | LinkageError e) {
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            var at = cause.getStackTrace().length > 0 ? " at " + cause.getStackTrace()[0] : "";
            Mirror120.log("the block at " + pos.toShortString() + " (" + state + ") didn't draw: " + cause + at);
        }
        double[] flat = new double[corners.size()];
        for (int i = 0; i < flat.length; i++) flat[i] = corners.get(i);
        int[] argb = new int[colors.size()];
        for (int i = 0; i < argb.length; i++) argb[i] = colors.get(i);
        return new Object[] {sprites.toArray(new String[0]), flat, argb};
    }

    /** One baked quad: vanilla's block vertex format, eight ints a corner. */
    private static void quad(net.minecraft.client.renderer.block.model.BakedQuad quad, BlockState state,
            Models120.View view, BlockPos pos, List<String> sprites, List<Double> corners, List<Integer> colors) {
        int[] vertices = quad.getVertices();
        if (vertices.length < 32) return;
        // Where its UVs lie: a connected texture moves them and keeps the plain sprite.
        double us = 0, vs = 0;
        for (int c = 0; c < 4; c++) {
            us += Float.intBitsToFloat(vertices[c * (vertices.length / 4) + 4]);
            vs += Float.intBitsToFloat(vertices[c * (vertices.length / 4) + 5]);
        }
        var real = Sprites120.realOf(quad.getSprite(), us / 4, vs / 4);
        var sprite = real != null ? real : quad.getSprite();
        float u0 = sprite.getU0(), du = sprite.getU1() - u0, v0 = sprite.getV0(), dv = sprite.getV1() - v0;
        int tint = -1;
        if (quad.isTinted()) {
            tint = 0xFF000000 | Minecraft.getInstance().getBlockColors().getColor(state, view, pos, quad.getTintIndex());
        }
        sprites.add(sprite.contents().name().toString());
        int stride = vertices.length / 4;
        for (int c = 0; c < 4; c++) {
            int at = c * stride;
            corners.add((double) Float.intBitsToFloat(vertices[at]));
            corners.add((double) Float.intBitsToFloat(vertices[at + 1]));
            corners.add((double) Float.intBitsToFloat(vertices[at + 2]));
            corners.add(du == 0 ? 0 : (double) ((Float.intBitsToFloat(vertices[at + 4]) - u0) / du));
            corners.add(dv == 0 ? 0 : (double) ((Float.intBitsToFloat(vertices[at + 5]) - v0) / dv));
            int abgr = vertices[at + 3];
            int argb = abgr & 0xFF00FF00 | (abgr & 0xFF) << 16 | abgr >> 16 & 0xFF;
            colors.add(tint == -1 ? argb : multiply(argb, tint));
        }
    }

    private static int multiply(int a, int b) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            out |= ((a >>> shift & 0xFF) * (b >>> shift & 0xFF) / 255) << shift;
        }
        return out;
    }

    /** Each mod's own pack, as Forge makes one per mod file. */
    @Override
    public RepositorySource modPacks(PackType type) {
        return add -> {
            for (String name : net.minecraftforge.resource.ResourcePackLoader.getPackNames()) {
                if (!name.startsWith("mod:")) continue;
                String id = name.substring("mod:".length());
                net.minecraftforge.resource.ResourcePackLoader.getPackFor(id).ifPresent(resources -> {
                    var pack = net.minecraft.server.packs.repository.Pack.readMetaAndCreate(name,
                            net.minecraft.network.chat.Component.literal(id), true, n -> resources, type,
                            net.minecraft.server.packs.repository.Pack.Position.BOTTOM,
                            net.minecraft.server.packs.repository.PackSource.DEFAULT);
                    if (pack != null) add.accept(pack);
                });
            }
        };
    }

    /**
     * The mods' biome modifiers (data, `forge:biome_modifier`), applied to the mirror's biomes as
     * Forge applies them to a server's as it starts: each biome's modifiable info, with every
     * modifier the registries hold. A biome's features and spawns read the modified info after.
     */
    @Override
    public void finalizeBiomes(net.minecraft.core.RegistryAccess registries) {
        // Through Forge's own start of a server first (ServerLifecycleHooks.handleServerAboutToStart):
        // it makes the mirror the current server, which modifiers read (Farmer's Delight's
        // filters ask the server's registries), loads the mods' server configs and applies the
        // modifiers itself. The biomes it left unmodified are done below.
        if (!aboutToStart) {
            aboutToStart = true;
            hook("server about to start", () -> net.minecraftforge.server.ServerLifecycleHooks.handleServerAboutToStart(Mirror120.server()),
                    () -> post(new ServerAboutToStartEvent(Mirror120.server()), "server about to start"));
        }
        var found = registries.registry(net.minecraftforge.registries.ForgeRegistries.Keys.BIOME_MODIFIERS);
        if (found.isEmpty()) {
            Mirror120.log("the mirror's registries have no biome modifiers");
            return;
        }
        List<net.minecraftforge.common.world.BiomeModifier> modifiers = found.get().stream().toList();
        var biomes = registries.registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        int done = 0;
        for (var holder : biomes.holders().toList()) {
            var info = holder.value().modifiableBiomeInfo();
            if (info.getModifiedBiomeInfo() != null) continue;
            try {
                info.applyBiomeModifiers(holder, modifiers);
                done++;
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("biome " + holder.key().location() + " can't be modified: " + e);
            }
        }
        Mirror120.log(modifiers.size() + " biome modifier(s): " + (done == 0 ? "Forge's server start applied them"
                : "applied to " + done + " biome(s) Forge's server start left"));
    }

    @Override public int firstEntityId() { return Entities120.FORGE_FIRST_ID; }

    /** Vanilla's and Forge's data pack registries (biome modifiers, the mods' own). */
    @Override
    public List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>> worldgenRegistries() {
        return net.minecraftforge.registries.DataPackRegistriesHooks.getDataPackRegistries();
    }

    @Override public Object[] packetProbe(ServerPlayer player) { return new Object[] {-1, -1, false, false}; }

    @Override public Object[] keyProbe() { return new Object[] {0}; }

    /** Forge's ItemTooltipEvent, with the client's player (none before one stands in the world). */
    @Override
    public void tooltip(ItemStack stack, net.minecraft.world.item.TooltipFlag flag, List<net.minecraft.network.chat.Component> all) {
        post(new net.minecraftforge.event.entity.player.ItemTooltipEvent(stack, Minecraft.getInstance().player, all, flag),
                "item tooltip");
    }

    /** Forge's LivingDeathEvent (its listeners can't be counted: one, when posted). */
    @Override
    public int afterDeath(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source) {
        post(new net.minecraftforge.event.entity.living.LivingDeathEvent(mob, source), "mob death");
        return 1;
    }

    /** Forge's bus doesn't say who listens: asked always. */
    @Override
    public boolean listensToDamage() {
        return true;
    }

    /** Forge's LivingAttackEvent, as a mob's hurt posts it first: cancelled, not hurt. (LivingHurtEvent: ForgeEvents120.) */
    @Override
    public boolean allowDamage(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source, float amount) {
        return !post(new net.minecraftforge.event.entity.living.LivingAttackEvent(mob, source, amount), "mob attacked").isCanceled();
    }

    /** Each mod's config screen factory (its ConfigScreenFactory extension point). */
    @Override
    public Map<String, java.util.function.Function<net.minecraft.client.gui.screens.Screen, net.minecraft.client.gui.screens.Screen>> settingsScreens() {
        Map<String, java.util.function.Function<net.minecraft.client.gui.screens.Screen, net.minecraft.client.gui.screens.Screen>> out = new java.util.TreeMap<>();
        for (var info : net.minecraftforge.fml.ModList.get().getMods()) {
            try {
                net.minecraftforge.client.ConfigScreenHandler.getScreenFactoryFor(info).ifPresent(factory ->
                        out.put(info.getModId(), parent -> factory.apply(Minecraft.getInstance(), parent)));
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("the settings screen of " + info.getModId() + " can't be found: " + e);
            }
        }
        return out;
    }

    @Override
    public String modName(String id) {
        return net.minecraftforge.fml.ModList.get().getModContainerById(id)
                .map(c -> c.getModInfo().getDisplayName()).orElse(id);
    }

    /**
     * Each mod file's mixin configs, as its manifest names them for Mixin (`MixinConfigs`), its
     * files read from the mod file.
     */
    @Override
    public List<ModMixins> modMixins() {
        List<ModMixins> out = new ArrayList<>();
        for (var info : net.minecraftforge.fml.ModList.get().getModFiles()) {
            var file = info.getFile();
            java.util.function.Function<String, java.util.Optional<byte[]>> read = path -> {
                try {
                    var found = file.findResource(path.split("/"));
                    if (!java.nio.file.Files.isRegularFile(found)) return java.util.Optional.empty();
                    return java.util.Optional.of(java.nio.file.Files.readAllBytes(found));
                } catch (java.io.IOException | RuntimeException e) {
                    return java.util.Optional.empty();
                }
            };
            var manifest = read.apply("META-INF/MANIFEST.MF");
            if (manifest.isEmpty()) continue;
            List<String> configs = new ArrayList<>();
            try {
                var parsed = new java.util.jar.Manifest(new java.io.ByteArrayInputStream(manifest.get()));
                String names = parsed.getMainAttributes().getValue("MixinConfigs");
                if (names == null) continue;
                for (String name : names.split(",")) {
                    if (!name.isBlank()) configs.add(name.trim());
                }
            } catch (java.io.IOException e) {
                continue;
            }
            out.add(new ModMixins(configs, read));
        }
        return out;
    }

    /** Forge's client fluid type extensions: the textures and tint a mod's fluid type gives. */
    @Override
    public String[] fluidLook(net.minecraft.world.level.material.Fluid fluid) {
        try {
            var look = net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid);
            var still = look.getStillTexture();
            var flow = look.getFlowingTexture();
            if (still == null || flow == null) return null;
            return new String[] {still.toString(), flow.toString(), Integer.toString(look.getTintColor())};
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * Forge's client made its renderers itself as it loaded, posting EntityRenderersEvent.AddLayers
     * then: what mods do there is done.
     */
    @Override
    public void featureRenderers(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) {}

    /**
     * The loader tells the sides apart by the thread's group (EffectiveSide), and one thread is both here: put in the
     * group of the half it runs. Taken for the client's, a mod's networks on the server were its client's copies
     * (Mekanism's cables filled and gave nothing).
     */
    @Override
    public void side(boolean client) {
        if (GROUP < 0) return;
        var group = client ? net.minecraftforge.fml.util.thread.SidedThreadGroups.CLIENT : net.minecraftforge.fml.util.thread.SidedThreadGroups.SERVER;
        var thread = Thread.currentThread();
        if (thread.getThreadGroup() == group) return;
        var unsafe = unsafe();
        unsafe.putObject(unsafe.getObject(thread, HOLDER), GROUP, group);
    }

    private static final long HOLDER, GROUP;

    static {
        long holder = -1, group = -1;
        try {
            var unsafe = unsafe();
            var field = Thread.class.getDeclaredField("holder");
            holder = unsafe.objectFieldOffset(field);
            group = unsafe.objectFieldOffset(field.getType().getDeclaredField("group"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("ForgeLoader120: the thread's side can't be set: " + e);
        }
        HOLDER = holder;
        GROUP = group;
    }

    private static sun.misc.Unsafe unsafe() {
        try {
            var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void keepNotes(net.minecraft.world.entity.Entity from, net.minecraft.world.entity.Entity to) {
        to.getPersistentData().merge(from.getPersistentData());
    }

    @Override
    public int[] clientInputs() {
        return new int[] {Keys120.MOUSE - 1, Keys120.MOUSE, Keys120.MOUSE - 2, Keys120.MOUSE - 3, Keys120.MOUSE - 4, Keys120.WHEEL};
    }

    @Override
    public boolean hearsClicks() {
        return true;
    }

    @Override
    public Input120.Said clientUse(Minecraft minecraft, InteractionHand hand) {
        var event = post(new net.minecraftforge.client.event.InputEvent.InteractionKeyMappingTriggered(
                1, minecraft.options.keyUse, hand), "a click");
        if (event.isCanceled()) return new Input120.Said(true, event.shouldSwingHand());
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            // Its answer is the client's alone: the click goes to the server either way.
            var click = post(new PlayerInteractEvent.RightClickBlock(minecraft.player, hand, hit.getBlockPos(), hit), "a client's click");
            if (click.isCanceled()) return Input120.Said.ENDED;
        }
        return Input120.Said.NOTHING;
    }

    @Override
    public Input120.Said clientAttack(Minecraft minecraft) {
        var event = post(new net.minecraftforge.client.event.InputEvent.InteractionKeyMappingTriggered(
                0, minecraft.options.keyAttack, InteractionHand.MAIN_HAND), "a hit");
        if (event.isCanceled()) return new Input120.Said(true, event.shouldSwingHand());
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            // Its answer is the client's alone: the server hears the hit either way (serverAttack).
            post(new PlayerInteractEvent.LeftClickBlock(minecraft.player, hit.getBlockPos(), hit.getDirection(),
                    PlayerInteractEvent.LeftClickBlock.Action.START), "a client's hit");
        }
        return Input120.Said.NOTHING;
    }

    @Override
    public boolean serverAttack(net.minecraft.server.level.ServerPlayer player, net.minecraft.world.phys.BlockHitResult hit) {
        return post(new PlayerInteractEvent.LeftClickBlock(player, hit.getBlockPos(), hit.getDirection(),
                PlayerInteractEvent.LeftClickBlock.Action.START), "a hit").isCanceled();
    }

    @Override
    public boolean clientButton(Minecraft minecraft, int button, boolean down) {
        if (post(new net.minecraftforge.client.event.InputEvent.MouseButton.Pre(button, down ? 1 : 0, 0), "a button").isCanceled()) return true;
        post(new net.minecraftforge.client.event.InputEvent.MouseButton.Post(button, down ? 1 : 0, 0), "a button");
        return false;
    }

    @Override
    public boolean clientScroll(Minecraft minecraft, double by) {
        return post(new net.minecraftforge.client.event.InputEvent.MouseScrollingEvent(by, false, false, false, 0, 0), "the wheel").isCanceled();
    }

    @Override
    public void clientKey(Minecraft minecraft, int key, boolean down) {
        post(new net.minecraftforge.client.event.InputEvent.Key(key, 0, down ? 1 : 0, 0), "a key");
    }

    @Override
    public void clientLevelMade(net.minecraft.client.multiplayer.ClientLevel level) {
        try {
            provides(level);
            var gather = net.minecraftforge.common.capabilities.CapabilityProvider.class.getDeclaredMethod("gatherCapabilities");
            gather.setAccessible(true);
            gather.invoke(level);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Mirror120.log("the client's world has no capabilities: " + (e.getCause() == null ? e : e.getCause()));
        }
        post(new LevelEvent.Load(level), "the client's world");
    }

    private static net.minecraftforge.client.gui.overlay.ForgeGui overlaid;
    private static final java.util.Set<ResourceLocation> OVERLAYS_FAILED = new java.util.HashSet<>();

    /** The overlays registered for ForgeGui to draw (RegisterGuiOverlaysEvent), the mods' own. */
    @Override
    public void hud(net.minecraft.client.gui.Gui gui, net.minecraft.client.gui.GuiGraphics graphics, int width, int height) {
        if (overlaid == null) {
            // Made without its constructor, with what the stand-in Gui has.
            overlaid = Allocate.make(net.minecraftforge.client.gui.overlay.ForgeGui.class);
            for (var field : net.minecraft.client.gui.Gui.class.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                Allocate.copy(field, gui, overlaid);
            }
        }
        overlaid.leftHeight = 39;
        overlaid.rightHeight = 39;
        for (var named : net.minecraftforge.client.gui.overlay.GuiOverlayManager.getOverlays()) {
            if ("minecraft".equals(named.id().getNamespace())) continue;
            try {
                named.overlay().render(overlaid, graphics, 1f, width, height);
            } catch (RuntimeException | LinkageError e) {
                if (OVERLAYS_FAILED.add(named.id())) {
                    System.out.println("ForgeLoader120: the overlay " + named.id() + " failed: " + e);
                    var at = e.getStackTrace();
                    for (int i = 0; i < Math.min(at.length, 6); i++) System.out.println("    at " + at[i]);
                }
            }
        }
    }

    /** Each stage of a level's drawing, in the renderer's order (RenderLevelStageEvent). */
    @Override
    public void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) {
        var projection = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f);
        var turn = new org.joml.Matrix4f().rotation(camera.rotation().conjugate(new org.joml.Quaternionf()));
        var frustum = new net.minecraft.client.renderer.culling.Frustum(turn, projection);
        var eye = camera.getPosition();
        frustum.prepare(eye.x, eye.y, eye.z);
        int tick = (int) minecraft.level.getGameTime();
        for (var stage : new net.minecraftforge.client.event.RenderLevelStageEvent.Stage[] {
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_ENTITIES,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_PARTICLES,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_WEATHER,
                net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_LEVEL}) {
            post(new net.minecraftforge.client.event.RenderLevelStageEvent(stage, minecraft.levelRenderer,
                    new com.mojang.blaze3d.vertex.PoseStack(), projection, tick, 1f, camera, frustum), "the level's drawing");
        }
    }

    @Override
    public net.minecraft.world.InteractionResult useFirst(net.minecraft.world.item.ItemStack stack,
            net.minecraft.world.item.context.UseOnContext context) {
        return stack.onItemUseFirst(context);
    }

    @Override
    public void blockEntityReady(net.minecraft.world.level.block.entity.BlockEntity entity) {
        entity.onLoad();
    }

    @Override
    public boolean sendsSpawnData(net.minecraft.world.entity.Entity entity) {
        return entity instanceof net.minecraftforge.entity.IEntityAdditionalSpawnData;
    }

    @Override
    public void spawnData(net.minecraft.world.entity.Entity server, net.minecraft.world.entity.Entity copy) {
        if (!(server instanceof net.minecraftforge.entity.IEntityAdditionalSpawnData from)
                || !(copy instanceof net.minecraftforge.entity.IEntityAdditionalSpawnData to)) return;
        var data = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            from.writeSpawnData(data);
            to.readSpawnData(data);
        } finally {
            data.release();
        }
    }

    @Override
    public void clientEntityJoined(net.minecraft.world.entity.Entity copy, net.minecraft.client.multiplayer.ClientLevel level) {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.entity.EntityJoinLevelEvent(copy, level));
    }

    @Override
    public void clientEntityLeft(net.minecraft.world.entity.Entity copy) {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.entity.EntityLeaveLevelEvent(copy, copy.level()));
    }

    @Override
    public void gameEvent(ServerLevel level, net.minecraft.world.level.gameevent.GameEvent event,
            net.minecraft.world.phys.Vec3 at, net.minecraft.world.level.gameevent.GameEvent.Context context) {
        net.minecraftforge.common.ForgeHooks.onVanillaGameEvent(level, event, at, context);
    }

    /** Forge's capabilities, and what mods write as a chunk is saved. */
    @Override
    public void saveChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        var caps = chunk.writeCapsToNBT();
        if (caps != null && !caps.isEmpty()) tag.put("ForgeCaps", caps);
        post(new net.minecraftforge.event.level.ChunkDataEvent.Save(chunk, level, tag), "chunk data");
    }

    @Override
    public void loadChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        if (tag.contains("ForgeCaps")) chunk.readCapsFromNBT(tag.getCompound("ForgeCaps"));
        post(new net.minecraftforge.event.level.ChunkDataEvent.Load(chunk, tag, net.minecraft.world.level.chunk.ChunkStatus.ChunkType.LEVELCHUNK), "chunk data");
    }

    @Override
    public void serverStop(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        post(new net.minecraftforge.event.server.ServerStoppingEvent(server), "server stopping");
        for (ServerLevel level : levels) post(new LevelEvent.Unload(level), "level unload");
        post(new net.minecraftforge.event.server.ServerStoppedEvent(server), "server stopped");
    }

    /** By their events alone: the configs are loaded, and this is the current server already. */
    @Override
    public void serverStartAgain(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        post(new ServerAboutToStartEvent(server), "server about to start");
        post(new ServerStartingEvent(server), "server starting");
        for (ServerLevel level : levels) post(new LevelEvent.Load(level), "level load");
        post(new ServerStartedEvent(server), "server started");
    }

    /** The first cause of a failure that others wrap, and where it was: a crash report's own words say neither. */
    private static String root(Throwable e) {
        Throwable first = e;
        while (first.getCause() != null && first.getCause() != first) first = first.getCause();
        if (first == e) return "";
        return ": " + first + (first.getStackTrace().length > 0 ? " at " + first.getStackTrace()[0] : "");
    }

    private static net.minecraftforge.network.ConnectionData connectionData;

    /** Every mod and channel here, as a client or a server with the same ones says at login. */
    public static synchronized net.minecraftforge.network.ConnectionData ownConnectionData() {
        if (connectionData == null) {
            try {
                var versions = net.minecraftforge.network.NetworkRegistry.class.getDeclaredMethod("buildChannelVersions");
                versions.setAccessible(true);
                var mods = new java.util.HashMap<String, org.apache.commons.lang3.tuple.Pair<String, String>>();
                for (var mod : net.minecraftforge.fml.ModList.get().getMods()) {
                    mods.put(mod.getModId(), org.apache.commons.lang3.tuple.Pair.of(mod.getDisplayName(), mod.getVersion().toString()));
                }
                var made = net.minecraftforge.network.ConnectionData.class.getDeclaredConstructor(java.util.Map.class, java.util.Map.class);
                made.setAccessible(true);
                connectionData = made.newInstance(mods, versions.invoke(null));
            } catch (ReflectiveOperationException | RuntimeException e) {
                Mirror120.log("what the other side of a connection has can't be told: " + e);
            }
        }
        return connectionData;
    }

    /** What a level's constructor sets before mods attach their capabilities to it (Immersive Engineering's wires). */
    private static void provides(net.minecraft.world.level.Level level) throws ReflectiveOperationException {
        // What its constructor sets first: of what the capabilities are, and that they are there.
        var type = net.minecraftforge.common.capabilities.CapabilityProvider.class;
        var of = type.getDeclaredField("baseClass");
        of.setAccessible(true);
        if (of.get(level) == null) of.set(level, net.minecraft.world.level.Level.class);
        var valid = type.getDeclaredField("valid");
        valid.setAccessible(true);
        valid.set(level, true);
    }

    @Override
    public void levelData(net.minecraft.server.level.ServerLevel level) throws ReflectiveOperationException {
        provides(level);
        var init = net.minecraft.server.level.ServerLevel.class.getDeclaredMethod("initCapabilities");
        init.setAccessible(true);
        init.invoke(level);
    }

    @Override
    public void cartPassed(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at,
            net.minecraft.world.entity.vehicle.AbstractMinecart cart) {
        var state = level.getBlockState(at);
        if (state.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock rail) rail.onMinecartPass(state, level, at, cart);
    }

    @Override
    public boolean travels(MinecraftServer server, ServerPlayer player, ServerLevel from, ServerLevel to, boolean before) {
        if (before) return MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.entity.EntityTravelToDimensionEvent(player, to.dimension()));
        post(new net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent(player, from.dimension(), to.dimension()), "changed dimension");
        return false;
    }

    @Override
    @SuppressWarnings("unchecked")
    public net.minecraft.world.inventory.AbstractContainerMenu clientMenu(net.minecraft.world.inventory.MenuType<?> type, int id,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.MenuProvider provider,
            java.util.function.Consumer<?> data) {
        if (data == null) return type.create(id, player.getInventory());
        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        ((java.util.function.Consumer<net.minecraft.network.FriendlyByteBuf>) data).accept(buf);
        return type.create(id, player.getInventory(), buf);
    }

    @Override
    public net.minecraft.client.gui.screens.Screen screenOpening(net.minecraft.client.gui.screens.Screen before, net.minecraft.client.gui.screens.Screen next) {
        var event = new net.minecraftforge.client.event.ScreenEvent.Opening(before, next);
        MinecraftForge.EVENT_BUS.post(event);
        return event.getNewScreen() == null ? next : event.getNewScreen();
    }

    @Override
    public void screenClosing(net.minecraft.client.gui.screens.Screen screen) {
        MinecraftForge.EVENT_BUS.post(new net.minecraftforge.client.event.ScreenEvent.Closing(screen));
    }

    @Override
    public void drawScreen(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics, int x, int y, float partial) {
        net.minecraftforge.client.ForgeHooksClient.drawScreen(screen, graphics, x, y, partial);
    }

    @Override
    public void screenInput(net.minecraft.client.gui.screens.Screen screen, ScreenInput in, java.util.function.BooleanSupplier its) {
        switch (in.kind()) {
            case "press" -> {
                if (net.minecraftforge.client.ForgeHooksClient.onScreenMouseClickedPre(screen, in.x(), in.y(), in.button())) return;
                net.minecraftforge.client.ForgeHooksClient.onScreenMouseClickedPost(screen, in.x(), in.y(), in.button(), its.getAsBoolean());
            }
            case "release" -> {
                if (net.minecraftforge.client.ForgeHooksClient.onScreenMouseReleasedPre(screen, in.x(), in.y(), in.button())) return;
                net.minecraftforge.client.ForgeHooksClient.onScreenMouseReleasedPost(screen, in.x(), in.y(), in.button(), its.getAsBoolean());
            }
            case "drag" -> {
                if (net.minecraftforge.client.ForgeHooksClient.onScreenMouseDragPre(screen, in.x(), in.y(), in.button(), in.dx(), in.dy()) || its.getAsBoolean()) return;
                net.minecraftforge.client.ForgeHooksClient.onScreenMouseDragPost(screen, in.x(), in.y(), in.button(), in.dx(), in.dy());
            }
            case "scroll" -> {
                if (scrolled(screen, in, true) || its.getAsBoolean()) return;
                scrolled(screen, in, false);
            }
            case "key" -> {
                if (net.minecraftforge.client.ForgeHooksClient.onScreenKeyPressedPre(screen, in.key(), in.scancode(), in.mods()) || its.getAsBoolean()) return;
                net.minecraftforge.client.ForgeHooksClient.onScreenKeyPressedPost(screen, in.key(), in.scancode(), in.mods());
            }
            case "char" -> {
                if (net.minecraftforge.client.ForgeHooksClient.onScreenCharTypedPre(screen, in.typed(), in.mods()) || its.getAsBoolean()) return;
                net.minecraftforge.client.ForgeHooksClient.onScreenCharTypedPost(screen, in.typed(), in.mods());
            }
            default -> its.getAsBoolean();
        }
    }

    /** The wheel's two events, whose hooks read where the mouse is from the client's own handler. */
    private static boolean scrolled(net.minecraft.client.gui.screens.Screen screen, ScreenInput in, boolean before) {
        if (!before) {
            MinecraftForge.EVENT_BUS.post(new net.minecraftforge.client.event.ScreenEvent.MouseScrolled.Post(screen, in.x(), in.y(), in.scroll()));
            return false;
        }
        return MinecraftForge.EVENT_BUS.post(new net.minecraftforge.client.event.ScreenEvent.MouseScrolled.Pre(screen, in.x(), in.y(), in.scroll()));
    }

    @Override
    public void screenBackground(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics) {
        MinecraftForge.EVENT_BUS.post(new net.minecraftforge.client.event.ScreenEvent.BackgroundRendered(screen, graphics));
    }

    @Override
    public net.minecraft.client.resources.model.BakedModel inSlot(net.minecraft.client.resources.model.BakedModel model) {
        return model.applyTransform(net.minecraft.world.item.ItemDisplayContext.GUI, new com.mojang.blaze3d.vertex.PoseStack(), false);
    }

    @Override
    public String[] listened(String[] names) {
        return ForgeEvents120.listened(names);
    }

    @Override
    public void event(String name, Event120 event) {
        ForgeEvents120.event(name, event);
    }

    /** Forge's loot modifier manager (loaded with the server's data), when there is one. */
    private static net.minecraftforge.common.loot.LootModifierManager lootModifierManager() {
        try {
            var get = Class.forName("net.minecraftforge.common.ForgeInternalHandler").getDeclaredMethod("getLootModifierManager");
            get.setAccessible(true);
            return (net.minecraftforge.common.loot.LootModifierManager) get.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public int lootModifiers() {
        var manager = lootModifierManager();
        return manager == null ? 0 : manager.getAllLootMods().size();
    }

    @Override
    public java.util.List<net.minecraft.world.item.ItemStack> modifyLoot(net.minecraft.resources.ResourceLocation table,
            it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack> items,
            net.minecraft.world.level.storage.loot.LootContext context) {
        return net.minecraftforge.common.ForgeHooks.modifyLoot(table, items, context);
    }

    /** Forge asks for them as a server starts (VillagerTradingManager.loadTrades), each time from vanilla's own tables on. */
    @Override public void collectTrades() {
        for (String post : new String[] {"postWandererEvent", "postVillagerEvents"}) {
            try {
                var method = net.minecraftforge.common.VillagerTradingManager.class.getDeclaredMethod(post);
                method.setAccessible(true);
                method.invoke(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Mirror120.log("the mods' villager trades (" + post + "): " + (e.getCause() == null ? e : e.getCause()));
            }
        }
    }
}
