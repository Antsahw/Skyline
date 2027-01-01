package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Loader121 under NeoForge 1.21.1 (docs/java-bridge-121.md, M7): its events posted on its bus as
 * its own server and client post them, its mod packs, the models and resources its client loaded
 * before it went headless, its fluid types' looks and its payload registrations.
 */
final class NeoLoader121 implements Loader121 {
    /** NeoForge's own client, as it was when it finished loading (NeoMod121): its resources and models. */
    static volatile Minecraft real;

    /** An event on NeoForge's bus: a listener that throws is said and left, as Server121.fire does. */
    private static final Map<String, Integer> SAID = new java.util.concurrent.ConcurrentHashMap<>();

    static void post(net.neoforged.bus.api.Event event) {
        var listeners = listeners(event);
        if (listeners == null) {
            try {
                NeoForge.EVENT_BUS.post(event);
            } catch (RuntimeException | LinkageError e) {
                failed(event, e);
            }
            return;
        }
        // The bus ends an event at the first listener that throws: every mod after it would miss it (a server that
        // started, unheard by ComputerCraft for a fault of another's).
        for (var listener : listeners) {
            try {
                listener.invoke(event);
            } catch (RuntimeException | LinkageError e) {
                failed(event, e);
            }
        }
    }

    private static java.lang.invoke.MethodHandle listOf, listenersOf;
    private static boolean closed;

    /** Those listening to `event`, in their order, as the bus itself goes through them; null when it can't be asked. */
    private static net.neoforged.bus.api.EventListener[] listeners(net.neoforged.bus.api.Event event) {
        if (closed) return null;
        try {
            if (listOf == null) {
                // (Its module opens nothing.)
                var all = java.lang.invoke.MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                var unsafe = Mirror121.unsafe();
                var lookup = (java.lang.invoke.MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(all), unsafe.staticFieldOffset(all));
                var get = NeoForge.EVENT_BUS.getClass().getDeclaredMethod("getListenerList", Class.class);
                listenersOf = lookup.unreflect(get.getReturnType().getDeclaredMethod("getListeners"));
                listOf = lookup.unreflect(get);
            }
            return (net.neoforged.bus.api.EventListener[]) listenersOf.invoke(listOf.invoke(NeoForge.EVENT_BUS, event.getClass()));
        } catch (Throwable e) {
            closed = true;
            System.err.println("Mirror121: NeoForge's bus doesn't tell its listeners: " + e);
            return null;
        }
    }

    private static void failed(net.neoforged.bus.api.Event event, Throwable e) {
        // Three times each: some of these are posted every tick.
        var at = e.getStackTrace();
        String what = event.getClass().getName() + e.getClass() + (at.length > 0 ? at[0] : "");
        if (SAID.merge(what, 1, Integer::sum) > 3) return;
        System.err.println("Mirror121: a listener of " + event.getClass().getSimpleName() + " failed: " + e);
        for (int i = 0; i < Math.min(at.length, 8); i++) System.err.println("    at " + at[i]);
    }

    private static boolean configs;

    /**
     * The mods' server configs, loaded as NeoForge loads them for a world it opens
     * (ServerLifecycleHooks.handleServerAboutToStart): from the game folder's
     * horizon/serverconfig, made with their defaults the first time.
     */
    /** NeoForge lets a model transform itself (`applyTransform`), as code-drawn models do. */
    @Override
    public void applyTransform(net.minecraft.client.resources.model.BakedModel model,
            net.minecraft.world.item.ItemDisplayContext context, com.mojang.blaze3d.vertex.PoseStack pose, boolean left) {
        model.applyTransform(context, pose, left);
    }

    @Override
    public String name() {
        return "neoforge";
    }

    /** NeoForge's data attachments on the player (Traveler's Backpack's worn backpack). */
    @Override
    public net.minecraft.nbt.CompoundTag savePlayerData(ServerPlayer player) {
        return player.serializeAttachments(Server121.registries());
    }

    @Override
    public void loadPlayerData(ServerPlayer player, net.minecraft.nbt.CompoundTag tag) {
        try {
            var load = net.neoforged.neoforge.attachment.AttachmentHolder.class.getDeclaredMethod(
                    "deserializeAttachments", net.minecraft.core.HolderLookup.Provider.class, net.minecraft.nbt.CompoundTag.class);
            load.setAccessible(true);
            load.invoke(player, Server121.registries(), tag);
        } catch (ReflectiveOperationException e) {
            System.err.println("NeoLoader121: a player's attachments didn't load: " + e);
        }
    }

    @Override
    public void contentConfigs() {
        serverConfigs();
    }

    /**
     * The mods' own settings that say how they draw, as this bridge needs them: {their class, its field, the value}. Those
     * that draw from buffers of their own in the graphics card, after the block entities, draw nothing here, where what
     * is drawn is written down; each of these has a switch for writing it out instead.
     */
    private static final Object[][] DRAWN_SO = {
            {"blusunrize.immersiveengineering.common.config.IEClientConfig", "enableVBOs", Boolean.FALSE},
    };

    @SuppressWarnings("unchecked")
    private static void drawnSo() {
        for (Object[] setting : DRAWN_SO) {
            try {
                var field = Class.forName((String) setting[0]).getField((String) setting[1]);
                ((net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<Object>) field.get(null)).set(setting[2]);
            } catch (ClassNotFoundException e) {
                // Not among the mods.
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                System.out.println("NeoLoader121: the setting " + setting[1] + " of " + setting[0] + " stays as it is: " + e);
            }
        }
    }

    private static void serverConfigs() {
        if (configs) return;
        configs = true;
        drawnSo();
        try {
            var dir = net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve("horizon/serverconfig");
            java.nio.file.Files.createDirectories(dir);
            net.neoforged.fml.config.ConfigTracker.INSTANCE.loadConfigs(net.neoforged.fml.config.ModConfig.Type.SERVER, dir);
        } catch (java.io.IOException | RuntimeException e) {
            System.out.println("[horizon-platform121] the mods' server configs didn't load: " + e);
        }
    }

    /** NeoForge's handle on the running server (ServerLifecycleHooks.getCurrentServer): mods read it. */
    private static void current(MinecraftServer server) {
        try {
            Field field = net.neoforged.neoforge.server.ServerLifecycleHooks.class.getDeclaredField("currentServer");
            field.setAccessible(true);
            field.set(null, server);
        } catch (ReflectiveOperationException e) {
            System.out.println("[horizon-platform121] NeoForge's current server can't be set: " + e);
        }
    }

    @Override
    public void serverStarting(MinecraftServer server) {
        current(server);
        serverConfigs();
        // Whom mods hand work to for the next tick (LogicalSidedProvider.WORKQUEUE: Immersive Engineering's wires).
        net.neoforged.neoforge.common.util.LogicalSidedProvider.setServer(() -> server);
        net.neoforged.neoforge.common.util.LogicalSidedProvider.setClient(Screens121::minecraft);
        post(new net.neoforged.neoforge.event.server.ServerAboutToStartEvent(server));
        // As ServerLifecycleHooks.handleServerStarting: who may do what, which mods ask through it.
        net.neoforged.neoforge.server.permission.PermissionAPI.initializePermissionAPI();
        post(new net.neoforged.neoforge.event.server.ServerStartingEvent(server));
    }

    @Override
    public void levelLoaded(MinecraftServer server, ServerLevel level) {
        post(new net.neoforged.neoforge.event.level.LevelEvent.Load(level));
    }

    @Override
    public void serverStarted(MinecraftServer server) {
        post(new net.neoforged.neoforge.event.server.ServerStartedEvent(server));
    }

    /** NeoForge's list of data pack registries: vanilla's worldgen ones and those its mods add. */
    @Override
    public List<RegistryDataLoader.RegistryData<?>> modWorldgenRegistries() {
        return net.neoforged.neoforge.registries.DataPackRegistriesHooks.getDataPackRegistries();
    }

    /**
     * The mods' packs as NeoForge adds them to a pack repository (ResourcePackLoader): added to
     * an empty one, and its sources read back.
     */
    @Override
    @SuppressWarnings("unchecked")
    public RepositorySource modPacks(PackType type) {
        try {
            var repository = new PackRepository();
            net.neoforged.neoforge.resource.ResourcePackLoader.populatePackRepository(repository, type, true);
            List<RepositorySource> sources = new ArrayList<>();
            for (Field field : PackRepository.class.getDeclaredFields()) {
                if (Collection.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    for (Object o : (Collection<Object>) field.get(repository)) {
                        if (o instanceof RepositorySource source) sources.add(source);
                    }
                }
            }
            return consumer -> {
                for (var source : sources) source.loadPacks(consumer);
            };
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("[horizon-platform121] the mods' " + type + " packs can't be listed: " + e);
            return null;
        }
    }

    /** NeoForge's biome modifiers, run as its server start runs them. */
    @Override
    public void finalizeBiomes(RegistryAccess registries) {
        try {
            var run = net.neoforged.neoforge.server.ServerLifecycleHooks.class.getDeclaredMethod("runModifiers", MinecraftServer.class);
            run.setAccessible(true);
            run.invoke(null, Server121.server());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: the mods' biome modifiers failed: " + e);
        }
    }

    @Override
    public void blockEntityLoaded(BlockEntity entity, ServerLevel level) {
        // As BlockEntity.clearRemoved: what stands beside it asks again what it gives and takes. Without it a pipe that
        // looked once and found nothing never looks again.
        entity.invalidateCapabilities();
    }

    @Override
    public void blockEntityUnloads(BlockEntity entity) {
        entity.onChunkUnloaded();
    }

    @Override
    public void blockEntityReady(BlockEntity entity) {
        entity.onLoad();
    }

    @Override
    public void playerJoined(MinecraftServer server, ServerPlayer player) {
        post(new net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent(player));
    }

    /** NeoForge has no event after a break (its BreakEvent comes before): nothing to tell. */
    @Override
    public void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state) {
        // NeoForge's break event comes before the break; Horizon broke it already, so its
        // listeners (a vein miner, a tree feller) hear it now, and cancelling changes nothing.
        post(new net.neoforged.neoforge.event.level.BlockEvent.BreakEvent(level, pos, state, player));
    }

    @Override
    public void serverTickStart(MinecraftServer server) {
        post(new net.neoforged.neoforge.event.tick.ServerTickEvent.Pre(() -> true, server));
    }

    @Override
    public void levelTickStart(ServerLevel level) {
        post(new net.neoforged.neoforge.event.tick.LevelTickEvent.Pre(() -> true, level));
    }

    @Override
    public void levelTickEnd(ServerLevel level) {
        post(new net.neoforged.neoforge.event.tick.LevelTickEvent.Post(() -> true, level));
    }

    @Override
    public void serverTickEnd(MinecraftServer server) {
        post(new net.neoforged.neoforge.event.tick.ServerTickEvent.Post(() -> true, server));
    }

    /** Minecraft's own key bindings: those its options have a field for (`keyMappings` itself has the mods' too). */
    private static Set<KeyMapping> vanillaKeys(net.minecraft.client.Options options) {
        Set<KeyMapping> own = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Field field : net.minecraft.client.Options.class.getDeclaredFields()) {
            boolean one = field.getType() == KeyMapping.class;
            if (!one && (field.getType() != KeyMapping[].class || field.getName().equals("keyMappings"))) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(options);
                if (one) own.add((KeyMapping) value);
                else if (value != null) own.addAll(List.of((KeyMapping[]) value));
            } catch (ReflectiveOperationException | RuntimeException e) {
                System.out.println("Keys121: " + field.getName() + " can't be read: " + e);
            }
        }
        return own;
    }

    /** The mods' keys NeoForge added to the client's options (RegisterKeyMappingsEvent), whatever category they are in. */
    @Override
    public List<KeyMapping> modKeyMappings() {
        List<KeyMapping> out = new ArrayList<>();
        var client = real;
        if (client == null || client.options == null) return out;
        var own = vanillaKeys(client.options);
        for (KeyMapping mapping : client.options.keyMappings) {
            if (!own.contains(mapping)) out.add(mapping);
        }
        return out;
    }

    @Override
    public void clientTick(Minecraft minecraft) {
        post(new net.neoforged.neoforge.client.event.ClientTickEvent.Pre());
        post(new net.neoforged.neoforge.client.event.ClientTickEvent.Post());
    }

    @Override
    public boolean sendsSpawnData(net.minecraft.world.entity.Entity entity) {
        return entity instanceof net.neoforged.neoforge.entity.IEntityWithComplexSpawn;
    }

    @Override
    public void spawnData(net.minecraft.world.entity.Entity server, net.minecraft.world.entity.Entity copy) {
        if (!(server instanceof net.neoforged.neoforge.entity.IEntityWithComplexSpawn from)
                || !(copy instanceof net.neoforged.neoforge.entity.IEntityWithComplexSpawn to)) return;
        var data = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), server.registryAccess(),
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        try {
            from.writeSpawnData(data);
            to.readSpawnData(data);
        } finally {
            data.release();
        }
    }

    @Override
    public void clientEntityJoined(net.minecraft.world.entity.Entity copy, net.minecraft.client.multiplayer.ClientLevel level) {
        post(new net.neoforged.neoforge.event.entity.EntityJoinLevelEvent(copy, level));
    }

    @Override
    public void clientEntityLeft(net.minecraft.world.entity.Entity copy) {
        post(new net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent(copy, copy.level()));
    }

    @Override
    public Minecraft loadedClient() {
        return real;
    }

    @Override
    public int[] clientInputs() {
        var out = new java.util.ArrayList<Integer>();
        // The use button always: a mod asks `keyUse.isDown()` in its client tick.
        out.add(Keys121.MOUSE - 1);
        out.add(Keys121.MOUSE);
        if (NeoEvents121.listeners(net.neoforged.neoforge.client.event.InputEvent.MouseButton.Pre.class) != 0
                || NeoEvents121.listeners(net.neoforged.neoforge.client.event.InputEvent.MouseButton.Post.class) != 0) {
            for (int button = 2; button < 5; button++) out.add(Keys121.MOUSE - button);
        }
        if (NeoEvents121.listeners(net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent.class) != 0) {
            out.add(Keys121.WHEEL);
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    public boolean hearsClicks() {
        return true;
    }

    /** Minecraft.startUseItem's event, then the client's own RightClickBlock (MultiPlayerGameMode.useItemOn). */
    @Override
    public Input121.Said clientUse(Minecraft minecraft, net.minecraft.world.InteractionHand hand) {
        var event = new net.neoforged.neoforge.client.event.InputEvent.InteractionKeyMappingTriggered(
                1, minecraft.options.keyUse, hand);
        post(event);
        if (event.isCanceled()) return new Input121.Said(true, event.shouldSwingHand());
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            // Its answer is the client's alone: the click goes to the server either way.
            var click = new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock(
                    minecraft.player, hand, hit.getBlockPos(), hit);
            post(click);
            if (click.isCanceled()) return Input121.Said.ENDED;
        }
        return Input121.Said.NOTHING;
    }

    /** Minecraft.startAttack's event, then the client's own LeftClickBlock. */
    @Override
    public Input121.Said clientAttack(Minecraft minecraft) {
        var event = new net.neoforged.neoforge.client.event.InputEvent.InteractionKeyMappingTriggered(
                0, minecraft.options.keyAttack, net.minecraft.world.InteractionHand.MAIN_HAND);
        post(event);
        if (event.isCanceled()) return new Input121.Said(true, event.shouldSwingHand());
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            var left = new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock(
                    minecraft.player, hit.getBlockPos(), hit.getDirection(),
                    net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock.Action.START);
            // Its answer is the client's alone: the server hears the hit either way, and what its own
            // event says goes for the digging (Create's clipboard pastes there).
            post(left);
        }
        return Input121.Said.NOTHING;
    }

    @Override
    public boolean clientButton(Minecraft minecraft, int button, boolean down) {
        var pre = new net.neoforged.neoforge.client.event.InputEvent.MouseButton.Pre(button, down ? 1 : 0, 0);
        post(pre);
        if (pre.isCanceled()) return true;
        post(new net.neoforged.neoforge.client.event.InputEvent.MouseButton.Post(button, down ? 1 : 0, 0));
        return false;
    }

    @Override
    public boolean clientScroll(Minecraft minecraft, double x, double y) {
        var event = new net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent(x, y, false, false, false, 0, 0);
        post(event);
        return event.isCanceled();
    }

    @Override
    public void clientKey(Minecraft minecraft, int key, boolean down) {
        post(new net.neoforged.neoforge.client.event.InputEvent.Key(key, 0, down ? 1 : 0, 0));
    }

    @Override
    public void tooltip(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.player.Player player,
            List<net.minecraft.network.chat.Component> lines, net.minecraft.world.item.TooltipFlag flag,
            net.minecraft.world.item.Item.TooltipContext context) {
        post(new net.neoforged.neoforge.event.entity.player.ItemTooltipEvent(stack, player, lines, flag, context));
    }

    @Override
    public void clientLevelMade(net.minecraft.client.multiplayer.ClientLevel level) {
        Client121.put(level, net.minecraft.client.multiplayer.ClientLevel.class,
                net.neoforged.neoforge.client.model.data.ModelDataManager.class,
                new net.neoforged.neoforge.client.model.data.ModelDataManager(level));
    }

    /** Each stage of a level's drawing, in the renderer's order (RenderLevelStageEvent). */
    @Override
    public void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) {
        var turn = new org.joml.Matrix4f().rotation(camera.rotation().conjugate(new org.joml.Quaternionf()));
        var projection = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f);
        var frustum = new net.minecraft.client.renderer.culling.Frustum(turn, projection);
        var eye = camera.getPosition();
        frustum.prepare(eye.x, eye.y, eye.z);
        int tick = (int) minecraft.level.getGameTime();
        for (var stage : new net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage[] {
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_ENTITIES,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_PARTICLES,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_WEATHER,
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_LEVEL}) {
            post(new net.neoforged.neoforge.client.event.RenderLevelStageEvent(stage, minecraft.levelRenderer,
                    new com.mojang.blaze3d.vertex.PoseStack(), turn, projection, tick,
                    net.minecraft.client.DeltaTracker.ONE, camera, frustum));
        }
        hands(minecraft, camera);
    }

    /**
     * What the mods draw in the player's hands (RenderHandEvent: Carry On's chest): before the eye, so in the world where the
     * camera looks. The hands themselves are Horizon's.
     */
    private static void hands(Minecraft minecraft, net.minecraft.client.Camera camera) {
        if (minecraft.player == null || !minecraft.options.getCameraType().isFirstPerson()) return;
        var buffers = minecraft.renderBuffers().bufferSource();
        for (var hand : net.minecraft.world.InteractionHand.values()) {
            var pose = new com.mojang.blaze3d.vertex.PoseStack();
            pose.mulPose(camera.rotation());
            post(new net.neoforged.neoforge.client.event.RenderHandEvent(hand, pose, buffers, 0xF000F0, 1f, minecraft.player.getXRot(), 0f, 0f,
                    minecraft.player.getItemInHand(hand)));
        }
        buffers.endBatch();
    }

    /** The mods' GUI layers (RegisterGuiLayersEvent) in NeoForge's order; vanilla's are Horizon's. */
    @Override
    @SuppressWarnings("unchecked")
    public void hud(GuiGraphics graphics) {
        var client = real;
        if (client == null) return;
        try {
            Object manager = null;
            for (Field field : net.minecraft.client.gui.Gui.class.getDeclaredFields()) {
                if (field.getType() == net.neoforged.neoforge.client.gui.GuiLayerManager.class) {
                    field.setAccessible(true);
                    manager = field.get(client.gui);
                }
            }
            if (manager == null) return;
            // As GuiLayerManager.render tells of the whole of it: many draw theirs after (Jade's box).
            var delta = net.minecraft.client.DeltaTracker.ONE;
            var before = new net.neoforged.neoforge.client.event.RenderGuiEvent.Pre(graphics, delta);
            post(before);
            if (before.isCanceled()) return;
            draw(manager, graphics);
            post(new net.neoforged.neoforge.client.event.RenderGuiEvent.Post(graphics, delta));
        } catch (ReflectiveOperationException e) {
            System.out.println("Hud121: NeoForge's layers can't be read: " + e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void draw(Object manager, GuiGraphics graphics) throws ReflectiveOperationException {
        Field layers = manager.getClass().getDeclaredField("layers");
        layers.setAccessible(true);
        for (Object named : (List<Object>) layers.get(manager)) {
            var components = named.getClass().getRecordComponents();
            var name = (ResourceLocation) components[0].getAccessor().invoke(named);
            var layer = (net.minecraft.client.gui.LayeredDraw.Layer) components[1].getAccessor().invoke(named);
            var delta = net.minecraft.client.DeltaTracker.ONE;
            boolean game = "minecraft".equals(name.getNamespace()) || "neoforge".equals(name.getNamespace());
            // What mods draw before and after each of the game's own layers, whose drawing is Horizon's.
            post(new net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Pre(graphics, delta, name, layer));
            if (!game) Hud121.part(name.toString(), () -> layer.render(graphics, delta));
            post(new net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Post(graphics, delta, name, layer));
        }
    }

    /** NeoForge's client loaded its resources, its mods' listeners run over them. */
    @Override
    public ReloadableResourceManager clientResources() {
        var client = real;
        return client != null && client.getResourceManager() instanceof ReloadableResourceManager r ? r : null;
    }

    @Override
    public List<PreparableReloadListener> clientReloadListeners() {
        return List.of();
    }

    /** The models NeoForge's client baked (with its mods' model loaders and baking events). */
    @Override
    @SuppressWarnings("unchecked")
    public Map<ModelResourceLocation, BakedModel> bakedModels() {
        var client = real;
        if (client == null) return null;
        try {
            Field field = ModelManager.class.getDeclaredField("bakedRegistry");
            field.setAccessible(true);
            return (Map<ModelResourceLocation, BakedModel>) field.get(client.getModelManager());
        } catch (ReflectiveOperationException e) {
            System.out.println("Models121: NeoForge's baked models can't be read: " + e);
            return null;
        }
    }

    @Override
    public AutoCloseable beginBaking(net.minecraft.server.packs.resources.ResourceManager resources, java.util.concurrent.Executor executor) {
        return () -> {};
    }

    /**
     * A model whose look depends on the position (a connected texture, a block entity's ModelData):
     * one whose class answers {@code getModelData} itself, not the interface's default, or a mod's own whose block
     * entity gives it its data (AE2's cables).
     */
    @Override
    public boolean drawnByCode(BakedModel model, BlockState state) {
        // (NeoForge's multipart and weighted models answer getModelData for their parts' sake.)
        if (model instanceof net.minecraft.client.resources.model.MultiPartBakedModel
                || model instanceof net.minecraft.client.resources.model.WeightedBakedModel) {
            for (var part : Models121.parts(model, state)) if (drawnByCode(part, state)) return true;
            return false;
        }
        try {
            var method = model.getClass().getMethod("getModelData", BlockAndTintGetter.class, BlockPos.class,
                    BlockState.class, net.neoforged.neoforge.client.model.data.ModelData.class);
            // (The default is in NeoForge's extension of the interface.)
            if (method.getDeclaringClass() != BakedModel.class && !method.getDeclaringClass().getName().startsWith("net.neoforged.")) return true;
            String own = model.getClass().getName();
            if (own.startsWith("net.minecraft.") || own.startsWith("net.neoforged.")) return false;
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) return false;
            var entity = block.newBlockEntity(BlockPos.ZERO, state);
            return entity != null && !entity.getClass().getMethod("getModelData").getDeclaringClass().getName().startsWith("net.neoforged.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** The quads the model gives at this position with its ModelData, for every render type and side. */
    @Override
    public void renderModel(BlockAndTintGetter view, BakedModel model, BlockState state, BlockPos pos, VertexConsumer out, long seed) {
        var random = net.minecraft.util.RandomSource.create(seed);
        var given = view.getModelData(pos);
        // Not asked for yet (a client's level gathers them as block entities say theirs changed).
        if (given == net.neoforged.neoforge.client.model.data.ModelData.EMPTY && view.getBlockEntity(pos) instanceof BlockEntity entity) {
            given = entity.getModelData();
        }
        var data = model.getModelData(view, pos, state, given);
        var pose = new com.mojang.blaze3d.vertex.PoseStack().last();
        var types = model.getRenderTypes(state, random, data);
        var sides = new net.minecraft.core.Direction[] {null, net.minecraft.core.Direction.DOWN, net.minecraft.core.Direction.UP,
                net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.WEST,
                net.minecraft.core.Direction.EAST};
        for (var type : types) {
            for (var side : sides) {
                random.setSeed(seed);
                for (var quad : model.getQuads(state, side, random, data, type)) {
                    float r = 1, g = 1, b = 1;
                    if (quad.isTinted()) {
                        int tint = Minecraft.getInstance().getBlockColors().getColor(state, view, pos, quad.getTintIndex());
                        r = (tint >> 16 & 0xFF) / 255f;
                        g = (tint >> 8 & 0xFF) / 255f;
                        b = (tint & 0xFF) / 255f;
                    }
                    out.putBulkData(pose, quad, r, g, b, 1f, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
                }
            }
        }
    }

    /** NeoForge's own loads: a mod may read a chunk's tag and an update's its own way. */
    @Override
    public void clientLoad(BlockEntity copy, BlockEntity server, boolean first) {
        var registries = server.getLevel().registryAccess();
        if (!first && server.getUpdatePacket() instanceof net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket packet) {
            copy.onDataPacket(null, packet, registries);
        } else {
            copy.handleUpdateTag(server.getUpdateTag(registries), registries);
        }
    }

    @Override
    public java.util.Collection<net.minecraft.client.renderer.texture.TextureAtlasSprite> blockSprites() {
        var client = real;
        if (client == null) return List.of();
        try {
            // Not ModelManager.getAtlas: that is answered with a stand-in (ModelManagerAtlasMixin).
            Field field = ModelManager.class.getDeclaredField("atlases");
            field.setAccessible(true);
            var atlas = ((net.minecraft.client.resources.model.AtlasSet) field.get(client.getModelManager()))
                    .getAtlas(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
            var sprites = ((dev.horizonlab.platform121.mixin.TextureAtlasAccess) atlas).horizon$sprites();
            return sprites == null ? List.of() : sprites.values();
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("Models121: NeoForge's block atlas can't be read: " + e);
            return List.of();
        }
    }

    /** NeoForge's fluid types say how they are drawn (IClientFluidTypeExtensions). */
    @Override
    public String[] fluidLook(Fluid fluid) {
        try {
            var look = net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid);
            if (look == null || look == net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.DEFAULT) return null;
            ResourceLocation still = look.getStillTexture();
            ResourceLocation flow = look.getFlowingTexture();
            if (still == null || flow == null) return null;
            return new String[] {still.toString(), flow.toString(), String.valueOf(look.getTintColor())};
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    // Payloads: encoded and decoded with the game's own custom payload codecs, which NeoForge
    // extends with its mods' registered types; handed to the handlers they registered.

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void sent(ServerPlayer player, Packet<?> packet) {
        if (!(packet instanceof ClientboundCustomPayloadPacket custom)) {
            Dropped121.note(Dropped121.Kind.EXPECTED, "packet to the client " + packet.type().id(), "vanilla's own");
            return;
        }
        var id = custom.payload().type().id();
        var registration = registration(id);
        if (registration == null) {
            Dropped121.note(Dropped121.Kind.LOST, "packet to the client " + id, "no type of it is registered");
            return;
        }
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Server121.registries());
        ((net.minecraft.network.codec.StreamCodec) registration.codec()).encode(buf, custom.payload());
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        Mirror121.emit("packet", new Object[] {player.getUUID().toString(), id.toString(), body});
    }

    /** Every payload its mods registered goes over it, as between a client and a server with the same mods. */
    @Override
    @SuppressWarnings("unchecked")
    public void connected(net.minecraft.network.Connection line) {
        try {
            Field field = net.neoforged.neoforge.network.registration.NetworkRegistry.class.getDeclaredField("PAYLOAD_REGISTRATIONS");
            field.setAccessible(true);
            var all = (Map<ConnectionProtocol, Map<ResourceLocation, net.neoforged.neoforge.network.registration.PayloadRegistration<?>>>) field.get(null);
            var channels = new java.util.HashMap<ConnectionProtocol, Map<ResourceLocation, net.neoforged.neoforge.network.registration.NetworkChannel>>();
            all.forEach((protocol, registered) -> {
                var its = new java.util.HashMap<ResourceLocation, net.neoforged.neoforge.network.registration.NetworkChannel>();
                registered.forEach((id, r) -> its.put(id, new net.neoforged.neoforge.network.registration.NetworkChannel(id, r.version())));
                channels.put(protocol, its);
            });
            net.neoforged.neoforge.network.registration.ChannelAttributes.setPayloadSetup(line,
                    new net.neoforged.neoforge.network.registration.NetworkPayloadSetup(channels));
            net.neoforged.neoforge.network.registration.ChannelAttributes.setConnectionType(line,
                    net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.err.println("Mirror121: a player's connection has no channels: " + e);
        }
    }

    @Override
    public boolean receive(ServerPlayer player, String channel, byte[] body) {
        return handle(channel, body, player, PacketFlow.SERVERBOUND);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void clientSend(CustomPacketPayload payload) {
        var id = payload.type().id();
        var registration = registration(id);
        if (registration == null) return;
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Server121.registries());
        ((net.minecraft.network.codec.StreamCodec) registration.codec()).encode(buf, payload);
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        Mirror121.emit("serverPacket", new Object[] {"", id.toString(), body});
    }

    @Override
    public boolean clientReceive(String channel, byte[] body) {
        // NeoForge's own "open this menu's screen": Screens121 already shows it from the server's menu.
        if (channel.equals("neoforge:advanced_open_screen")) return true;
        return handle(channel, body, null, PacketFlow.CLIENTBOUND);
    }

    /** A mod's play payload registration (RegisterPayloadHandlersEvent), or null. */
    @SuppressWarnings("unchecked")
    private static net.neoforged.neoforge.network.registration.PayloadRegistration<?> registration(ResourceLocation id) {
        try {
            Field field = net.neoforged.neoforge.network.registration.NetworkRegistry.class.getDeclaredField("PAYLOAD_REGISTRATIONS");
            field.setAccessible(true);
            var all = (Map<ConnectionProtocol, Map<ResourceLocation, net.neoforged.neoforge.network.registration.PayloadRegistration<?>>>) field.get(null);
            var play = all.get(ConnectionProtocol.PLAY);
            return play == null ? null : play.get(id);
        } catch (ReflectiveOperationException e) {
            System.out.println("[horizon-platform121] NeoForge's payloads can't be read: " + e);
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean handle(String channel, byte[] body, ServerPlayer player, PacketFlow flow) {
        var registration = registration(ResourceLocation.parse(channel));
        if (registration == null || !registration.matchesFlow(flow)) return false;
        var buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), Server121.registries());
        var payload = (CustomPacketPayload) ((net.minecraft.network.codec.StreamCodec) registration.codec()).decode(buf);
        var context = (net.neoforged.neoforge.network.handling.IPayloadContext) java.lang.reflect.Proxy.newProxyInstance(
                NeoLoader121.class.getClassLoader(),
                new Class<?>[] {net.neoforged.neoforge.network.handling.IPayloadContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "player" -> player != null ? player : Screens121.minecraft().player;
                    case "listener" -> player != null ? player.connection : Client121.connection();
                    case "connection" -> player != null ? player.connection.getConnection()
                            : Client121.connection() == null ? null : Client121.connection().getConnection();
                    case "flow" -> flow;
                    case "protocol" -> ConnectionProtocol.PLAY;
                    case "enqueueWork" -> {
                        if (args[0] instanceof Runnable r) {
                            r.run();
                            yield CompletableFuture.completedFuture(null);
                        }
                        yield CompletableFuture.completedFuture(((java.util.function.Supplier<?>) args[0]).get());
                    }
                    case "reply" -> {
                        if (player != null) player.connection.send(new ClientboundCustomPayloadPacket((CustomPacketPayload) args[0]));
                        else Loader121.get().clientSend((CustomPacketPayload) args[0]);
                        yield null;
                    }
                    case "handle", "disconnect", "finishCurrentTask" -> null;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Horizon's payload context";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        ((net.neoforged.neoforge.network.handling.IPayloadHandler) registration.handler()).handle(payload, context);
        return true;
    }

    /** NeoForge's item handler capability on that face, as its patch of vanilla's hopper asks; a plain Container else. */
    private static net.neoforged.neoforge.items.IItemHandler itemHandler(net.minecraft.server.level.ServerLevel level,
            net.minecraft.core.BlockPos pos, int face) {
        return level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK, pos,
                net.minecraft.core.Direction.from3DDataValue(face));
    }

    @Override
    public int hopperInsert(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos, int face,
            java.util.List<net.minecraft.world.item.ItemStack> stacks) {
        var target = itemHandler(level, pos, face);
        if (target == null) return Loader121.super.hopperInsert(level, pos, face, stacks);
        for (int i = 0; i < stacks.size(); i++) {
            var stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            var one = stack.copyWithCount(1);
            for (int slot = 0; slot < target.getSlots(); slot++) {
                if (target.insertItem(slot, one, true).isEmpty()) {
                    target.insertItem(slot, one, false);
                    return i;
                }
            }
        }
        return Hoppers121.NOTHING;
    }

    @Override
    public net.minecraft.world.item.ItemStack hopperExtract(net.minecraft.server.level.ServerLevel level,
            net.minecraft.core.BlockPos pos, int face, boolean anyRoom, java.util.List<net.minecraft.world.item.ItemStack> partial) {
        var source = itemHandler(level, pos, face);
        if (source == null) return Loader121.super.hopperExtract(level, pos, face, anyRoom, partial);
        for (int slot = 0; slot < source.getSlots(); slot++) {
            var offered = source.extractItem(slot, 1, true);
            if (offered.isEmpty()) continue;
            if (!anyRoom && partial.stream().noneMatch(r -> net.minecraft.world.item.ItemStack.isSameItemSameComponents(r, offered))) continue;
            var taken = source.extractItem(slot, 1, false);
            if (!taken.isEmpty()) return taken;
        }
        return net.minecraft.world.item.ItemStack.EMPTY;
    }

    /** NeoForge's: the item's own burn time (its furnace_fuels data map entry, or its code's). */
    @Override
    public int burnTime(net.minecraft.world.item.Item item) {
        int time = new net.minecraft.world.item.ItemStack(item).getBurnTime(null);
        return time > 0 ? time : Loader121.super.burnTime(item);
    }

    /** NeoForge's compostables data map, then vanilla's map. */
    @Override
    public java.util.Map<String, java.util.function.UnaryOperator<net.minecraft.client.gui.screens.Screen>> configScreens() {
        var out = new java.util.TreeMap<String, java.util.function.UnaryOperator<net.minecraft.client.gui.screens.Screen>>();
        for (var info : net.neoforged.fml.ModList.get().getMods()) {
            var container = net.neoforged.fml.ModList.get().getModContainerById(info.getModId()).orElse(null);
            if (container == null) continue;
            net.neoforged.neoforge.client.gui.IConfigScreenFactory.getForMod(info)
                    .ifPresent(made -> out.put(info.getModId(), parent -> made.createScreen(container, parent)));
        }
        return out;
    }

    @Override
    public String modName(String id) {
        return net.neoforged.fml.ModList.get().getModContainerById(id).map(c -> c.getModInfo().getDisplayName()).orElse(id);
    }

    @Override
    public boolean everyMapping() {
        return true;
    }

    /** NeoForge's items may say it themselves (`IItemExtension`). */
    @Override
    public net.minecraft.world.entity.EquipmentSlot wornOn(net.minecraft.world.item.ItemStack stack) {
        var own = stack.getItem().getEquipmentSlot(stack);
        return own != null ? own : Loader121.super.wornOn(stack);
    }

    @Override
    public float compostChance(net.minecraft.world.item.Item item) {
        var data = item.builtInRegistryHolder().getData(net.neoforged.neoforge.registries.datamaps.builtin.NeoForgeDataMaps.COMPOSTABLES);
        return data != null ? data.chance() : Loader121.super.compostChance(item);
    }

    /** NeoForge's loot modifier manager (loaded with the server's data), when there is one. */
    private static net.neoforged.neoforge.common.loot.LootModifierManager lootModifierManager() {
        try {
            var get = net.neoforged.neoforge.common.NeoForgeEventHandler.class.getDeclaredMethod("getLootModifierManager");
            get.setAccessible(true);
            return (net.neoforged.neoforge.common.loot.LootModifierManager) get.invoke(null);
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
        return net.neoforged.neoforge.common.CommonHooks.modifyLoot(table, items, context);
    }

    @Override
    public boolean livingDeath(net.minecraft.world.entity.LivingEntity entity, net.minecraft.world.damagesource.DamageSource source) {
        var event = new net.neoforged.neoforge.event.entity.living.LivingDeathEvent(entity, source);
        post(event);
        return event.isCanceled();
    }

    @Override
    public java.util.Collection<net.minecraft.world.entity.item.ItemEntity> livingDrops(net.minecraft.world.entity.LivingEntity entity,
            net.minecraft.world.damagesource.DamageSource source, java.util.Collection<net.minecraft.world.entity.item.ItemEntity> drops,
            boolean recentlyHit) {
        var event = new net.neoforged.neoforge.event.entity.living.LivingDropsEvent(entity, source, drops, recentlyHit);
        post(event);
        return event.isCanceled() ? null : event.getDrops();
    }

    @Override
    public void itemCrafted(ServerPlayer player, net.minecraft.world.item.ItemStack stack, net.minecraft.world.Container grid) {
        post(new net.neoforged.neoforge.event.entity.player.PlayerEvent.ItemCraftedEvent(player, stack, grid));
    }

    @Override
    public void itemSmelted(ServerPlayer player, net.minecraft.world.item.ItemStack stack) {
        post(new net.neoforged.neoforge.event.entity.player.PlayerEvent.ItemSmeltedEvent(player, stack));
    }

    @Override
    public void itemPickedUp(ServerPlayer player, net.minecraft.world.entity.item.ItemEntity item, net.minecraft.world.item.ItemStack original) {
        post(new net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Post(player, item, original));
    }

    @Override
    public boolean animalTame(net.minecraft.world.entity.animal.Animal animal, ServerPlayer player) {
        var event = new net.neoforged.neoforge.event.entity.living.AnimalTameEvent(animal, player);
        post(event);
        return event.isCanceled();
    }

    @Override
    public String[] listened(String[] names) {
        return NeoEvents121.listened(names);
    }

    @Override
    public void event(String name, Event121 event) {
        NeoEvents121.event(name, event);
    }

    /**
     * The loader tells the sides apart by the thread's group (EffectiveSide), and one thread is both here: put in the
     * group of the half it runs. Taken for the client's, a mod's networks on the server were its client's copies
     * (Mekanism's cables filled and gave nothing).
     */
    @Override
    public void side(boolean client) {
        if (GROUP < 0) return;
        var group = client ? net.neoforged.fml.util.thread.SidedThreadGroups.CLIENT : net.neoforged.fml.util.thread.SidedThreadGroups.SERVER;
        var thread = Thread.currentThread();
        if (thread.getThreadGroup() == group) return;
        var unsafe = Mirror121.unsafe();
        unsafe.putObject(unsafe.getObject(thread, HOLDER), GROUP, group);
    }

    private static final long HOLDER, GROUP;

    static {
        long holder = -1, group = -1;
        try {
            var unsafe = Mirror121.unsafe();
            var field = Thread.class.getDeclaredField("holder");
            holder = unsafe.objectFieldOffset(field);
            group = unsafe.objectFieldOffset(field.getType().getDeclaredField("group"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("NeoLoader121: the thread's side can't be set: " + e);
        }
        HOLDER = holder;
        GROUP = group;
    }

    @Override
    public void keepNotes(net.minecraft.world.entity.Entity from, net.minecraft.world.entity.Entity to) {
        to.getPersistentData().merge(from.getPersistentData());
    }

    @Override
    public void cartPassed(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at,
            net.minecraft.world.entity.vehicle.AbstractMinecart cart) {
        var state = level.getBlockState(at);
        if (state.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock rail) rail.onMinecartPass(state, level, at, cart);
    }

    @Override
    public net.minecraft.world.InteractionResult useFirst(net.minecraft.world.item.ItemStack stack,
            net.minecraft.world.item.context.UseOnContext context) {
        return stack.onItemUseFirst(context);
    }

    @Override
    public void playerLeft(MinecraftServer server, ServerPlayer player) {
        post(new net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent(player));
    }

    @Override
    public void clientJoined(Minecraft client) {
        post(new net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn(client.gameMode, client.player, client.player.connection.getConnection()));
        // What the server's packets bring next: its recipes, its tags.
        post(new net.neoforged.neoforge.client.event.RecipesUpdatedEvent(client.level.getRecipeManager()));
        post(new net.neoforged.neoforge.event.TagsUpdatedEvent(client.level.registryAccess(), true, true));
    }

    @Override
    public void clientLeft(Minecraft client) {
        post(new net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut(client.gameMode, client.player, client.player.connection.getConnection()));
    }

    /** As NeoForge's GameTestHooks registers them, which it does only in a development environment. */
    @Override
    public java.util.List<net.minecraft.gametest.framework.TestFunction> gameTests() {
        var methods = new java.util.LinkedHashSet<java.lang.reflect.Method>();
        net.neoforged.fml.ModLoader.postEvent(new net.neoforged.neoforge.event.RegisterGameTestsEvent(methods));
        // Whoever's: it is asked only whether a mod's name is in it.
        var everyone = new java.util.AbstractSet<String>() {
            @Override public boolean contains(Object name) { return true; }
            @Override public java.util.Iterator<String> iterator() { return java.util.Collections.emptyIterator(); }
            @Override public int size() { return 0; }
        };
        for (var method : methods) {
            net.minecraft.gametest.framework.GameTestRegistry.register(method, everyone);
        }
        return java.util.List.copyOf(net.minecraft.gametest.framework.GameTestRegistry.getAllTestFunctions());
    }

    @Override
    public void blockChanged(ServerLevel level, BlockPos pos) {
        level.invalidateCapabilities(pos);
    }

    @Override
    public boolean capturing(net.minecraft.world.level.Level level, BlockPos pos, int flags) {
        if (!level.captureBlockSnapshots || level.capturedBlockSnapshots == null) return false;
        level.capturedBlockSnapshots.add(net.neoforged.neoforge.common.util.BlockSnapshot.create(level.dimension(), level, pos.immutable(), flags));
        return true;
    }

    @Override
    public boolean fake(ServerPlayer player) {
        return player instanceof net.neoforged.neoforge.common.util.FakePlayer;
    }

    @Override
    public void gameEvent(ServerLevel level, net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
            net.minecraft.world.phys.Vec3 at, net.minecraft.world.level.gameevent.GameEvent.Context context) {
        net.neoforged.neoforge.common.CommonHooks.onVanillaGameEvent(level, event, at, context);
    }

    /** NeoForge's data attachments, and what mods write as a chunk is saved. */
    @Override
    public void saveChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        var attached = chunk.writeAttachmentsToNBT(Server121.registries());
        if (attached != null && !attached.isEmpty()) tag.put("neoforge:attachments", attached);
        post(new net.neoforged.neoforge.event.level.ChunkDataEvent.Save(chunk, level, tag));
    }

    @Override
    public void loadChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        if (tag.contains("neoforge:attachments")) chunk.readAttachmentsFromNBT(Server121.registries(), tag.getCompound("neoforge:attachments"));
        post(new net.neoforged.neoforge.event.level.ChunkDataEvent.Load(chunk, tag, net.minecraft.world.level.chunk.status.ChunkType.LEVELCHUNK));
    }

    @Override
    public void serverStop(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        tell(new net.neoforged.neoforge.event.server.ServerStoppingEvent(server));
        for (var level : levels) tell(new net.neoforged.neoforge.event.level.LevelEvent.Unload(level));
        tell(new net.neoforged.neoforge.event.server.ServerStoppedEvent(server));
    }

    @Override
    public void serverStartAgain(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        tell(new net.neoforged.neoforge.event.server.ServerAboutToStartEvent(server));
        tell(new net.neoforged.neoforge.event.server.ServerStartingEvent(server));
        for (var level : levels) tell(new net.neoforged.neoforge.event.level.LevelEvent.Load(level));
        tell(new net.neoforged.neoforge.event.server.ServerStartedEvent(server));
    }

    /** One event, a listener's failure its own. */
    private static void tell(net.neoforged.bus.api.Event event) {
        Server121.fire(event.getClass().getSimpleName(), () -> post(event));
    }

    @Override
    public void levelData(net.minecraft.server.level.ServerLevel level) throws ReflectiveOperationException {
        var held = net.neoforged.neoforge.attachment.AttachmentHolder.class.getDeclaredField("attachments");
        held.setAccessible(true);
        held.set(level, null);
        net.neoforged.neoforge.attachment.LevelAttachmentsSavedData.init(level);
    }

    @Override
    @SuppressWarnings("unchecked")
    public net.minecraft.world.inventory.AbstractContainerMenu clientMenu(net.minecraft.world.inventory.MenuType<?> type, int id,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.MenuProvider provider,
            java.util.function.Consumer<?> data) {
        if (data == null) return type.create(id, player.getInventory());
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), player.registryAccess(),
                net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        ((java.util.function.Consumer<net.minecraft.network.RegistryFriendlyByteBuf>) data).accept(buf);
        return type.create(id, player.getInventory(), buf);
    }

    @Override
    public net.minecraft.client.gui.screens.Screen screenOpening(net.minecraft.client.gui.screens.Screen before, net.minecraft.client.gui.screens.Screen next) {
        var event = new net.neoforged.neoforge.client.event.ScreenEvent.Opening(before, next);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(event);
        return event.getNewScreen() == null ? next : event.getNewScreen();
    }

    @Override
    public void screenClosing(net.minecraft.client.gui.screens.Screen screen) {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.client.event.ScreenEvent.Closing(screen));
    }

    @Override
    public void drawScreen(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics, int x, int y, float partial) {
        net.neoforged.neoforge.client.ClientHooks.drawScreen(screen, graphics, x, y, partial);
    }

    @Override
    public void screenInput(net.minecraft.client.gui.screens.Screen screen, ScreenInput in, java.util.function.BooleanSupplier its) {
        switch (in.kind()) {
            case "press" -> {
                if (net.neoforged.neoforge.client.ClientHooks.onScreenMouseClickedPre(screen, in.x(), in.y(), in.button())) return;
                net.neoforged.neoforge.client.ClientHooks.onScreenMouseClickedPost(screen, in.x(), in.y(), in.button(), its.getAsBoolean());
            }
            case "release" -> {
                if (net.neoforged.neoforge.client.ClientHooks.onScreenMouseReleasedPre(screen, in.x(), in.y(), in.button())) return;
                net.neoforged.neoforge.client.ClientHooks.onScreenMouseReleasedPost(screen, in.x(), in.y(), in.button(), its.getAsBoolean());
            }
            case "drag" -> {
                if (net.neoforged.neoforge.client.ClientHooks.onScreenMouseDragPre(screen, in.x(), in.y(), in.button(), in.dx(), in.dy()) || its.getAsBoolean()) return;
                net.neoforged.neoforge.client.ClientHooks.onScreenMouseDragPost(screen, in.x(), in.y(), in.button(), in.dx(), in.dy());
            }
            case "scroll" -> {
                if (scrolled(screen, in, true) || its.getAsBoolean()) return;
                scrolled(screen, in, false);
            }
            case "key" -> {
                if (net.neoforged.neoforge.client.ClientHooks.onScreenKeyPressedPre(screen, in.key(), in.scancode(), in.mods()) || its.getAsBoolean()) return;
                net.neoforged.neoforge.client.ClientHooks.onScreenKeyPressedPost(screen, in.key(), in.scancode(), in.mods());
            }
            case "char" -> {
                if (net.neoforged.neoforge.client.ClientHooks.onScreenCharTypedPre(screen, in.typed(), in.mods()) || its.getAsBoolean()) return;
                net.neoforged.neoforge.client.ClientHooks.onScreenCharTypedPost(screen, in.typed(), in.mods());
            }
            default -> its.getAsBoolean();
        }
    }

    /** The wheel's two events, whose hooks read where the mouse is from the client's own handler. */
    private static boolean scrolled(net.minecraft.client.gui.screens.Screen screen, ScreenInput in, boolean before) {
        if (!before) {
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.client.event.ScreenEvent.MouseScrolled.Post(screen, in.x(), in.y(), 0, in.scroll()));
            return false;
        }
        return net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.client.event.ScreenEvent.MouseScrolled.Pre(screen, in.x(), in.y(), 0, in.scroll())).isCanceled();
    }

    @Override
    public net.minecraft.client.resources.model.BakedModel inSlot(net.minecraft.client.resources.model.BakedModel model) {
        return model.applyTransform(net.minecraft.world.item.ItemDisplayContext.GUI, new com.mojang.blaze3d.vertex.PoseStack(), false);
    }

    /** NeoForge asks for them as the tags load (VillagerTradingManager.loadTrades), each time from vanilla's own tables on. */
    @Override public void collectTrades() {
        for (String post : new String[] {"postWandererEvent", "postVillagerEvents"}) {
            try {
                var method = net.neoforged.neoforge.common.VillagerTradingManager.class.getDeclaredMethod(post, net.minecraft.core.RegistryAccess.class);
                method.setAccessible(true);
                method.invoke(null, Server121.registries());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                System.out.println("[horizon-platform121] the mods' villager trades (" + post + "): " + (e.getCause() == null ? e : e.getCause()));
            }
        }
    }
}
