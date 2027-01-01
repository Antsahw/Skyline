package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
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
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;

/** Loader121 under Fabric Loader and Fabric API: the mods' events, packs, models and payloads. */
final class FabricLoader121 implements Loader121 {
    @Override
    public void serverStarting(MinecraftServer server) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTING.invoker().onServerStarting(server);
    }

    @Override
    public void levelLoaded(MinecraftServer server, ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.LOAD.invoker().onWorldLoad(server, level);
    }

    @Override
    public void serverStarted(MinecraftServer server) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.invoker().onServerStarted(server);
    }

    /**
     * A mod registers a data-driven registry through Fabric API's DynamicRegistries after the
     * game's list is made (found by reflection: Fabric's implementation class).
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<RegistryDataLoader.RegistryData<?>> modWorldgenRegistries() {
        try {
            return (List<RegistryDataLoader.RegistryData<?>>) Class
                    .forName("net.fabricmc.fabric.impl.registry.sync.DynamicRegistriesImpl")
                    .getMethod("getDynamicRegistries").invoke(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("[horizon-platform121] the mods' data registries can't be listed: " + e);
            return List.of();
        }
    }

    /** Fabric API's source of the mods' own packs (its resource loader adds it to the game's). */
    @Override
    public RepositorySource modPacks(PackType type) {
        try {
            Class<?> creator = Class.forName("net.fabricmc.fabric.impl.resource.loader.ModResourcePackCreator");
            return (RepositorySource) creator.getConstructor(PackType.class).newInstance(type);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("[horizon-platform121] the mods' " + type + " packs can't be listed: " + e);
            return null;
        }
    }

    @Override
    public void finalizeBiomes(RegistryAccess registries) {
        try {
            Class<?> impl = Class.forName("net.fabricmc.fabric.impl.biome.modification.BiomeModificationImpl");
            Object instance = impl.getField("INSTANCE").get(null);
            impl.getMethod("finalizeWorldGen", RegistryAccess.class).invoke(instance, registries);
        } catch (ClassNotFoundException e) {
            // no Fabric API biome module: nothing to apply
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: " + "the mods' biome modifications failed: " + e);
        }
    }

    /**
     * Balm's own word to a block entity that its chunk took it in (`OnLoadHandler`: a waystone finds which it is), which
     * it hangs on LevelChunk's methods that a mirror level never runs.
     */
    private static final ClassValue<java.util.Optional<java.lang.reflect.Method>> BALM_LOADED = new ClassValue<>() {
        @Override
        protected java.util.Optional<java.lang.reflect.Method> computeValue(Class<?> type) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Class<?> i : c.getInterfaces()) {
                    if (!i.getName().equals("net.blay09.mods.balm.api.block.entity.OnLoadHandler")) continue;
                    try {
                        return java.util.Optional.of(i.getMethod("onLoad"));
                    } catch (NoSuchMethodException e) {
                        return java.util.Optional.empty();
                    }
                }
            }
            return java.util.Optional.empty();
        }
    };

    private static void balmLoaded(net.minecraft.world.level.block.entity.BlockEntity entity) {
        var loaded = BALM_LOADED.get(entity.getClass());
        if (loaded.isEmpty()) return;
        try {
            loaded.get().invoke(entity);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
        }
    }

    @Override
    public void blockEntityLoaded(BlockEntity entity, ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.invoker().onLoad(entity, level);
    }

    @Override
    public void blockEntityUnloads(BlockEntity entity) {
        if (entity.getLevel() instanceof ServerLevel level) {
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.invoker().onUnload(entity, level);
        }
    }

    @Override
    public void blockEntityReady(BlockEntity entity) {
        balmLoaded(entity);
    }

    @Override
    public void playerJoined(MinecraftServer server, ServerPlayer player) {
        FabricEvents121.each(net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.INIT,
                l -> l.onPlayInit(player.connection, server));
        FabricEvents121.each(net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN,
                l -> l.onPlayReady(player.connection, FabricPackets121.sender(player), server));
    }

    @Override
    public void playerLeft(MinecraftServer server, ServerPlayer player) {
        FabricEvents121.each(net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT,
                l -> l.onPlayDisconnect(player.connection, server));
        FabricPackets121.forget(player);
    }

    @Override
    public void clientJoined(Minecraft client) {
        var connection = client.player.connection;
        FabricEvents121.each(net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.INIT, l -> l.onPlayInit(connection, client));
        FabricEvents121.each(net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN,
                l -> l.onPlayReady(connection, FabricPackets121.toServer(), client));
        // The server's tags are the client's from here on, as its packet of them says.
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents.TAGS_LOADED,
                l -> l.onTagsLoaded(client.level.registryAccess(), true));
    }

    @Override
    public void clientLeft(Minecraft client) {
        var connection = client.player.connection;
        FabricEvents121.each(net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT, l -> l.onPlayDisconnect(connection, client));
    }

    @Override
    public void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state) {
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.invoker()
                .afterBlockBreak(level, player, pos, state, null);
    }

    @Override
    public void serverTickStart(MinecraftServer server) {
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_SERVER_TICK, l -> l.onStartTick(server));
    }

    @Override
    public void levelTickStart(ServerLevel level) {
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_WORLD_TICK, l -> l.onStartTick(level));
    }

    @Override
    public void levelTickEnd(ServerLevel level) {
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_WORLD_TICK, l -> l.onEndTick(level));
    }

    @Override
    public void clientEntityJoined(net.minecraft.world.entity.Entity copy, net.minecraft.client.multiplayer.ClientLevel level) {
        FabricEvents121.each(net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents.ENTITY_LOAD, l -> l.onLoad(copy, level));
    }

    @Override
    public void clientEntityLeft(net.minecraft.world.entity.Entity copy) {
        if (!(copy.level() instanceof net.minecraft.client.multiplayer.ClientLevel level)) return;
        FabricEvents121.each(net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents.ENTITY_UNLOAD, l -> l.onUnload(copy, level));
    }

    @Override
    public void serverTickEnd(MinecraftServer server) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.invoker().onEndTick(server);
    }

    /** Fabric's registry of the mods' key bindings. */
    @Override
    @SuppressWarnings("unchecked")
    public List<KeyMapping> modKeyMappings() {
        try {
            var registry = Class.forName("net.fabricmc.fabric.impl.client.keybinding.KeyBindingRegistryImpl");
            var field = registry.getDeclaredField("MODDED_KEY_BINDINGS");
            field.setAccessible(true);
            return (List<KeyMapping>) field.get(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            System.out.println("Keys121: the mods' key bindings can't be listed: " + e);
            return List.of();
        }
    }

    @Override
    public void tooltip(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.player.Player player,
            List<net.minecraft.network.chat.Component> lines, net.minecraft.world.item.TooltipFlag flag,
            net.minecraft.world.item.Item.TooltipContext context) {
        try {
            // By name: a mod may come without this part of Fabric API.
            Class<?> callback = Class.forName("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback");
            Object invoker = ((net.fabricmc.fabric.api.event.Event<?>) callback.getField("EVENT").get(null)).invoker();
            for (var method : callback.getMethods()) {
                if (method.getName().equals("getTooltip")) method.invoke(invoker, stack, context, flag, lines);
            }
        } catch (ClassNotFoundException e) {
            // Not installed.
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
        }
    }

    @Override
    public void clientTick(Minecraft minecraft) {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK.invoker().onStartTick(minecraft);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.invoker().onEndTick(minecraft);
    }

    /** Fabric's world drawing events in the renderer's order; what goes through their shared buffers is drawn after. */
    /** Whether a mod listens to the client's own clicks: Fabric's events, which its game tells both halves. */
    @Override
    public boolean hearsClicks() {
        return FabricEvents121.handlers(net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT) > 0
                || FabricEvents121.handlers(net.fabricmc.fabric.api.event.player.AttackBlockCallback.EVENT) > 0
                || FabricEvents121.handlers(net.fabricmc.fabric.api.event.client.player.ClientPreAttackCallback.EVENT) > 0;
    }

    /** MultiPlayerGameMode.useItemOn as Fabric has it: a success still goes to the server, another answer ends the click. */
    @Override
    public Input121.Said clientUse(Minecraft minecraft, net.minecraft.world.InteractionHand hand) {
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            var said = net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.invoker()
                    .interact(minecraft.player, minecraft.level, hand, hit);
            if (said == net.minecraft.world.InteractionResult.SUCCESS) return Input121.Said.ENDED;
            if (said != net.minecraft.world.InteractionResult.PASS) return new Input121.Said(true, false);
        }
        return Input121.Said.NOTHING;
    }

    /** Minecraft.startAttack and MultiPlayerGameMode.startDestroyBlock, the same. */
    @Override
    public Input121.Said clientAttack(Minecraft minecraft) {
        if (net.fabricmc.fabric.api.event.client.player.ClientPreAttackCallback.EVENT.invoker()
                .onClientPlayerPreAttack(minecraft, minecraft.player, 1)) {
            return new Input121.Said(true, false);
        }
        if (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            var said = net.fabricmc.fabric.api.event.player.AttackBlockCallback.EVENT.invoker().interact(minecraft.player,
                    minecraft.level, net.minecraft.world.InteractionHand.MAIN_HAND, hit.getBlockPos(), hit.getDirection());
            if (said != net.minecraft.world.InteractionResult.PASS && said != net.minecraft.world.InteractionResult.SUCCESS) {
                return new Input121.Said(true, true);
            }
        }
        return Input121.Said.NOTHING;
    }

    @Override
    public void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) {
        var turn = new org.joml.Matrix4f().rotation(camera.rotation().conjugate(new org.joml.Quaternionf()));
        var projection = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f);
        var frustum = new net.minecraft.client.renderer.culling.Frustum(turn, projection);
        var eye = camera.getPosition();
        frustum.prepare(eye.x, eye.y, eye.z);
        var buffers = net.minecraft.client.renderer.MultiBufferSource.immediate(new com.mojang.blaze3d.vertex.ByteBufferBuilder(1536));
        var context = new WorldContext(minecraft, camera, turn, projection, frustum, buffers, new PoseStack());
        Hud121.part("Fabric's world drawing: start", () -> WorldRenderEvents.START.invoker().onStart(context));
        Hud121.part("Fabric's world drawing: after setup", () -> WorldRenderEvents.AFTER_SETUP.invoker().afterSetup(context));
        Hud121.part("Fabric's world drawing: before entities", () -> WorldRenderEvents.BEFORE_ENTITIES.invoker().beforeEntities(context));
        Hud121.part("Fabric's world drawing: after entities", () -> WorldRenderEvents.AFTER_ENTITIES.invoker().afterEntities(context));
        Hud121.part("Fabric's world drawing: block outline",
                () -> WorldRenderEvents.BEFORE_BLOCK_OUTLINE.invoker().beforeBlockOutline(context, minecraft.hitResult));
        Hud121.part("Fabric's world drawing: before debug", () -> WorldRenderEvents.BEFORE_DEBUG_RENDER.invoker().beforeDebugRender(context));
        Hud121.part("Fabric's world drawing: after translucent", () -> WorldRenderEvents.AFTER_TRANSLUCENT.invoker().afterTranslucent(context));
        Hud121.part("Fabric's world drawing: last", () -> WorldRenderEvents.LAST.invoker().onLast(context));
        buffers.endBatch();
        Hud121.part("Fabric's world drawing: end", () -> WorldRenderEvents.END.invoker().onEnd(context));
    }

    /** The frame a world event is told of. */
    private record WorldContext(Minecraft minecraft, net.minecraft.client.Camera camera, org.joml.Matrix4f positionMatrix,
            org.joml.Matrix4f projectionMatrix, net.minecraft.client.renderer.culling.Frustum frustum,
            net.minecraft.client.renderer.MultiBufferSource consumers, PoseStack matrixStack)
            implements net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext {
        @Override public net.minecraft.client.renderer.LevelRenderer worldRenderer() { return minecraft.levelRenderer; }
        @Override public net.minecraft.client.DeltaTracker tickCounter() { return net.minecraft.client.DeltaTracker.ONE; }
        @Override public boolean blockOutlines() { return true; }
        @Override public net.minecraft.client.renderer.GameRenderer gameRenderer() { return minecraft.gameRenderer; }
        @Override public net.minecraft.client.renderer.LightTexture lightmapTextureManager() { return minecraft.gameRenderer.lightTexture(); }
        @Override public net.minecraft.client.multiplayer.ClientLevel world() { return minecraft.level; }
        @Override public net.minecraft.util.profiling.ProfilerFiller profiler() { return net.minecraft.util.profiling.InactiveProfiler.INSTANCE; }
        @Override public boolean advancedTranslucency() { return false; }
    }

    @Override
    public void hud(GuiGraphics graphics) {
        // The hotbar, the hearts, the food, the levels: Horizon draws them, and they run here for what
        // mods draw injected into them (AppleSkin's, Farmer's Delight's hunger). NeoForge has layers for that.
        var recording = Graphics121.current();
        var client = Screens121.minecraft();
        if (recording != null && client.player != null && net.minecraft.client.Minecraft.getInstance().gui != null) {
            recording.modsOnly = true;
            try {
                Hud121.part("the bars", () -> {
                    var gui = (dev.horizonlab.platform121.mixin.GuiAccess) net.minecraft.client.Minecraft.getInstance().gui;
                    gui.horizon$setTickCount(client.player.tickCount);
                    gui.horizon$renderHotbarAndDecorations(graphics, net.minecraft.client.DeltaTracker.ONE);
                });
            } finally {
                recording.modsOnly = false;
            }
        }
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.invoker()
                .onHudRender(graphics, net.minecraft.client.DeltaTracker.ONE);
    }

    /** Fabric's runtime has no client of its own loaded: the platform makes the resources. */
    @Override
    public ReloadableResourceManager clientResources() {
        return null;
    }

    /** What the mods registered with Fabric API for client reloads, in the order it sorts them. */
    @Override
    @SuppressWarnings("unchecked")
    public List<PreparableReloadListener> clientReloadListeners() {
        List<PreparableReloadListener> out = new ArrayList<>();
        try {
            Class<?> helper = Class.forName("net.fabricmc.fabric.impl.resource.loader.ResourceManagerHelperImpl");
            Object instance = helper.getMethod("get", PackType.class).invoke(null, PackType.CLIENT_RESOURCES);
            Field added = helper.getDeclaredField("addedListeners");
            added.setAccessible(true);
            for (Object l : (Set<Object>) added.get(instance)) out.add((PreparableReloadListener) l);
            Field factories = helper.getDeclaredField("listenerFactories");
            factories.setAccessible(true);
            Class<?> factoryType = Class.forName("net.fabricmc.fabric.impl.resource.loader.ResourceManagerHelperImpl$ListenerFactory");
            var get = factoryType.getMethod("get", net.minecraft.core.HolderLookup.Provider.class);
            get.setAccessible(true);
            for (Object factory : (Set<Object>) factories.get(instance)) {
                try {
                    out.add((PreparableReloadListener) get.invoke(factory, Server121.registries()));
                } catch (ReflectiveOperationException e) {
                    System.out.println("Resources121: a mod's reload listener didn't build: " + e);
                }
            }
            return (List<PreparableReloadListener>) helper.getMethod("sort", PackType.class, List.class)
                    .invoke(null, PackType.CLIENT_RESOURCES, new ArrayList<>(out));
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("Resources121: the mods' reload listeners can't be listed: " + e);
            return out;
        }
    }

    @Override
    public Map<ModelResourceLocation, BakedModel> bakedModels() {
        return null;
    }

    /** Fabric's model loading: its plugins prepared as a real reload prepares them. */
    @Override
    public AutoCloseable beginBaking(net.minecraft.server.packs.resources.ResourceManager resources, java.util.concurrent.Executor executor) {
        var plugins = net.fabricmc.fabric.impl.client.model.loading.ModelLoadingPluginManager.CURRENT_PLUGINS;
        plugins.set(net.fabricmc.fabric.impl.client.model.loading.ModelLoadingPluginManager.preparePlugins(resources, executor).join());
        return plugins::remove;
    }

    @Override
    public boolean drawnByCode(BakedModel model, net.minecraft.world.level.block.state.BlockState state) {
        return model instanceof net.fabricmc.fabric.api.renderer.v1.model.FabricBakedModel fabric && !fabric.isVanillaAdapter();
    }

    @Override
    public BlockAndTintGetter drawsIn(net.minecraft.world.level.Level level) {
        return new AttachedView121(level);
    }

    @Override
    public void renderModel(BlockAndTintGetter view, BakedModel model, BlockState state, BlockPos pos, VertexConsumer out, long seed) {
        var context = new net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderContext();
        context.render(view, model, state, pos, new PoseStack(), out, false,
                RandomSource.create(), seed, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
    }

    /** Fabric's fluid render handlers: the handler's own fields (its textures, its tint). */
    @Override
    public String[] fluidLook(Fluid fluid) {
        try {
            Class<?> r = Class.forName("net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandlerRegistry");
            Object handler = r.getMethod("get", Fluid.class).invoke(r.getField("INSTANCE").get(null), fluid);
            if (System.getenv("HORIZON_FLUID_DEBUG") != null) System.err.println("Mirror121: fluid " + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid) + " handler " + (handler == null ? null : handler.getClass()));
            if (handler == null) return null;
            return new String[] {Mirror121.fieldId(handler, "stillTexture"), Mirror121.fieldId(handler, "flowingTexture"),
                    Mirror121.fieldId(handler, "tint")};
        } catch (Throwable t) {
            System.err.println("Mirror121: the look of fluid " + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid) + ": " + t);
            return null;
        }
    }

    @Override
    public void sent(ServerPlayer player, Packet<?> packet) {
        FabricPackets121.sent(player, packet);
    }

    @Override
    public boolean receive(ServerPlayer player, String channel, byte[] body) {
        return FabricPackets121.receive(player, channel, body);
    }

    @Override
    public void clientSend(CustomPacketPayload payload) {
        FabricPackets121.clientSend(payload);
    }

    @Override
    public boolean clientReceive(String channel, byte[] body) {
        return FabricPackets121.clientReceive(channel, body);
    }

    /** Fabric Transfer API's {@code ItemStorage.SIDED}, as its patch of vanilla's hopper asks (it wraps a plain Container too). */
    @Override
    public int hopperInsert(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos, int face,
            List<net.minecraft.world.item.ItemStack> stacks) {
        var target = net.fabricmc.fabric.api.transfer.v1.item.ItemStorage.SIDED.find(level, pos,
                net.minecraft.core.Direction.from3DDataValue(face));
        if (target == null || !target.supportsInsertion()) return Hoppers121.NO_STORAGE;
        for (int i = 0; i < stacks.size(); i++) {
            var stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            try (var tx = net.fabricmc.fabric.api.transfer.v1.transaction.Transaction.openOuter()) {
                if (target.insert(net.fabricmc.fabric.api.transfer.v1.item.ItemVariant.of(stack), 1, tx) == 1) {
                    tx.commit();
                    return i;
                }
            }
        }
        return Hoppers121.NOTHING;
    }

    @Override
    public net.minecraft.world.item.ItemStack hopperExtract(net.minecraft.server.level.ServerLevel level,
            net.minecraft.core.BlockPos pos, int face, boolean anyRoom, List<net.minecraft.world.item.ItemStack> partial) {
        var source = net.fabricmc.fabric.api.transfer.v1.item.ItemStorage.SIDED.find(level, pos,
                net.minecraft.core.Direction.from3DDataValue(face));
        if (source == null || !source.supportsExtraction()) return null;
        // What it holds first: a storage isn't changed while it is iterated.
        var offered = new ArrayList<net.fabricmc.fabric.api.transfer.v1.item.ItemVariant>();
        for (var view : source.nonEmptyViews()) {
            var resource = view.getResource();
            if (!resource.isBlank() && !offered.contains(resource)) offered.add(resource);
        }
        for (var resource : offered) {
            var one = resource.toStack(1);
            if (!anyRoom && partial.stream().noneMatch(r -> net.minecraft.world.item.ItemStack.isSameItemSameComponents(r, one))) continue;
            try (var tx = net.fabricmc.fabric.api.transfer.v1.transaction.Transaction.openOuter()) {
                if (source.extract(resource, 1, tx) == 1) {
                    tx.commit();
                    return one;
                }
            }
        }
        return net.minecraft.world.item.ItemStack.EMPTY;
    }

    /** Fabric's ServerLivingEntityEvents: ALLOW_DEATH (false cancels), then AFTER_DEATH. */
    @Override
    public boolean livingDeath(net.minecraft.world.entity.LivingEntity entity, net.minecraft.world.damagesource.DamageSource source) {
        if (!net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.ALLOW_DEATH.invoker()
                .allowDeath(entity, source, entity.getMaxHealth())) {
            return true;
        }
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AFTER_DEATH.invoker().afterDeath(entity, source);
        return false;
    }

    @Override
    public String[] listened(String[] names) {
        return FabricEvents121.listened(names);
    }

    @Override
    public void event(String name, Event121 event) {
        FabricEvents121.event(name, event);
    }

    /** Fabric keeps on the pack itself whether it starts on (ResourcePackActivationType). */
    @Override
    public boolean startsOn(net.minecraft.server.packs.repository.Pack pack) {
        try (var made = pack.open()) {
            if (made instanceof net.fabricmc.fabric.impl.resource.loader.ModNioResourcePack mod) return mod.getActivationType().isEnabledByDefault();
        } catch (RuntimeException | LinkageError e) {
            // as any other pack
        }
        return Loader121.super.startsOn(pack);
    }

    /**
     * The client is up (Fabric's CLIENT_STARTED): where mods do what waits for all of them, Balm the receivers of every
     * payload of its mods'. Each is called by itself, as one that wants a window must not keep the others from theirs.
     */
    @Override
    public void clientStarted(Minecraft minecraft) {
        Object[] listeners;
        try {
            var field = Class.forName("net.fabricmc.fabric.impl.base.event.ArrayBackedEvent").getDeclaredField("handlers");
            field.setAccessible(true);
            listeners = (Object[]) field.get(net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED);
        } catch (ReflectiveOperationException e) {
            System.out.println("FabricLoader121: the listeners of the client's start can't be read: " + e);
            return;
        }
        for (Object listener : listeners) {
            try {
                ((net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.ClientStarted) listener).onClientStarted(minecraft);
            } catch (RuntimeException | LinkageError | AssertionError e) {
                System.out.println("FabricLoader121: " + listener.getClass().getName() + " failed at the client's start: " + e);
            }
        }
    }

    @Override
    public List<net.minecraft.gametest.framework.TestFunction> gameTests() {
        List<net.minecraft.gametest.framework.TestFunction> all = new ArrayList<>();
        try {
            var loader = Class.forName("net.fabricmc.loader.api.FabricLoader");
            var entries = (List<?>) loader.getMethod("getEntrypointContainers", String.class, Class.class)
                    .invoke(loader.getMethod("getInstance").invoke(null), "fabric-gametest", Object.class);
            var container = Class.forName("net.fabricmc.loader.api.entrypoint.EntrypointContainer");
            var suites = Class.forName("net.fabricmc.fabric.api.gametest.v1.FabricGameTest");
            // A suite may put something of its own around each test.
            var around = suites.getMethod("invokeTestMethod", net.minecraft.gametest.framework.GameTestHelper.class, java.lang.reflect.Method.class);
            for (var entry : entries) {
                all.addAll(GameTests121.of(container.getMethod("getEntrypoint").invoke(entry), "", (suite, method, helper) -> {
                    if (suites.isInstance(suite)) around.invoke(suite, helper, method);
                    else method.invoke(suite, helper);
                }));
            }
        } catch (ReflectiveOperationException e) {
            System.out.println("FabricLoader121: the mods' game tests can't be listed: " + e);
        }
        return all;
    }

    /** Fabric's data attachments (its own methods on every chunk, there when that module is). */
    @Override
    public void saveChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        attachments(chunk, "fabric_writeAttachmentsToNbt", tag, Server121.registries());
    }

    @Override
    public void loadChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        if (!tag.isEmpty()) attachments(chunk, "fabric_readAttachmentsFromNbt", tag, Server121.registries());
    }

    private static void attachments(Object on, String method, Object... with) {
        for (var m : on.getClass().getMethods()) {
            if (!m.getName().equals(method) || m.getParameterCount() != with.length) continue;
            try {
                m.invoke(on, with);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(method, e.getCause() == null ? e : e.getCause());
            }
            return;
        }
    }

    @Override
    public void serverStop(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING, l -> l.onServerStopping(server));
        for (var level : levels) FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.UNLOAD, l -> l.onWorldUnload(server, level));
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED, l -> l.onServerStopped(server));
    }

    @Override
    public void serverStartAgain(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) {
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTING, l -> l.onServerStarting(server));
        for (var level : levels) FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.LOAD, l -> l.onWorldLoad(server, level));
        FabricEvents121.each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED, l -> l.onServerStarted(server));
    }

    /** Fabric's data attachments of a level: what its mixin adds to the constructor, over what the last world left. */
    @Override
    public void levelData(net.minecraft.server.level.ServerLevel level) throws ReflectiveOperationException {
        for (Class<?> type = level.getClass(); type != null; type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (!field.getName().contains("fabric_dataAttachments")) continue;
                field.setAccessible(true);
                field.set(level, null);
            }
        }
        for (var method : net.minecraft.server.level.ServerLevel.class.getDeclaredMethods()) {
            if (!method.getName().endsWith("createAttachmentsPersistentState")) continue;
            method.setAccessible(true);
            method.invoke(level, new Object[method.getParameterCount()]);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public net.minecraft.world.inventory.AbstractContainerMenu clientMenu(net.minecraft.world.inventory.MenuType<?> type, int id,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.MenuProvider provider,
            java.util.function.Consumer<?> data) throws Exception {
        if (!type.getClass().getName().startsWith("net.fabricmc.fabric.api.screenhandler.")) return type.create(id, player.getInventory());
        // Fabric's extended menus: their data written and read as the network would (reached by name: the API may be absent).
        var codec = (net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, Object>)
                named(type, "getPacketCodec", 0).invoke(type);
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), player.registryAccess());
        codec.encode(buf, named(provider, "getScreenOpeningData", 1).invoke(provider, player));
        Object read = codec.decode(buf);
        return (net.minecraft.world.inventory.AbstractContainerMenu) type.getClass()
                .getMethod("create", int.class, net.minecraft.world.entity.player.Inventory.class, Object.class)
                .invoke(type, id, player.getInventory(), read);
    }

    private static java.lang.reflect.Method named(Object of, String name, int takes) throws NoSuchMethodException {
        for (var method : of.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == takes) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(of.getClass().getName() + "." + name);
    }

    @Override
    public void screenClosing(net.minecraft.client.gui.screens.Screen screen) {
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.remove(screen).invoker().onRemove(screen);
    }

    /** Screen.renderWithTooltip, by what it is: the one that takes a frame and is final. */
    private static final java.lang.reflect.Method SCREEN_DRAWN = java.util.Arrays.stream(net.minecraft.client.gui.screens.Screen.class.getDeclaredMethods())
            .filter(m -> java.lang.reflect.Modifier.isFinal(m.getModifiers()) && java.util.Arrays.equals(m.getParameterTypes(),
                    new Class<?>[] {net.minecraft.client.gui.GuiGraphics.class, int.class, int.class, float.class}))
            .findFirst().orElse(null);

    @Override
    public void drawScreen(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.GuiGraphics graphics, int x, int y, float partial) {
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.beforeRender(screen).invoker().beforeRender(screen, graphics, x, y, partial);
        // Where the game renderer draws it, mods have their own say too (Architectury: REI).
        var client = Minecraft.getInstance();
        Object[] locals = {net.minecraft.client.DeltaTracker.ONE, true, x, y, client.getWindow(), new org.joml.Matrix4f(),
                com.mojang.blaze3d.systems.RenderSystem.getModelViewStack(), graphics};
        if (client.gameRenderer == null) Render121.setUp();
        if (client.gameRenderer == null || SCREEN_DRAWN == null) {
            screen.renderWithTooltip(graphics, x, y, partial);
        } else if (!Constructed121.around(client.gameRenderer, SCREEN_DRAWN, false, locals)) {
            screen.renderWithTooltip(graphics, x, y, partial);
            Constructed121.around(client.gameRenderer, SCREEN_DRAWN, true, locals);
        }
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.afterRender(screen).invoker().afterRender(screen, graphics, x, y, partial);
    }

    @Override
    public void screenTick(net.minecraft.client.gui.screens.Screen screen, Runnable its) {
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.beforeTick(screen).invoker().beforeTick(screen);
        its.run();
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.afterTick(screen).invoker().afterTick(screen);
    }

    @Override
    public void screenInput(net.minecraft.client.gui.screens.Screen screen, ScreenInput in, java.util.function.BooleanSupplier its) {
        switch (in.kind()) {
            case "press" -> {
                if (!net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.allowMouseClick(screen).invoker().allowMouseClick(screen, in.x(), in.y(), in.button())) return;
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.beforeMouseClick(screen).invoker().beforeMouseClick(screen, in.x(), in.y(), in.button());
                its.getAsBoolean();
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.afterMouseClick(screen).invoker().afterMouseClick(screen, in.x(), in.y(), in.button());
            }
            case "release" -> {
                if (!net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.allowMouseRelease(screen).invoker().allowMouseRelease(screen, in.x(), in.y(), in.button())) return;
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.beforeMouseRelease(screen).invoker().beforeMouseRelease(screen, in.x(), in.y(), in.button());
                its.getAsBoolean();
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.afterMouseRelease(screen).invoker().afterMouseRelease(screen, in.x(), in.y(), in.button());
            }
            case "scroll" -> {
                if (!net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.allowMouseScroll(screen).invoker().allowMouseScroll(screen, in.x(), in.y(), 0, in.scroll())) return;
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.beforeMouseScroll(screen).invoker().beforeMouseScroll(screen, in.x(), in.y(), 0, in.scroll());
                its.getAsBoolean();
                net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents.afterMouseScroll(screen).invoker().afterMouseScroll(screen, in.x(), in.y(), 0, in.scroll());
            }
            case "key" -> {
                if (!net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents.allowKeyPress(screen).invoker().allowKeyPress(screen, in.key(), in.scancode(), in.mods())) return;
                net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents.beforeKeyPress(screen).invoker().beforeKeyPress(screen, in.key(), in.scancode(), in.mods());
                its.getAsBoolean();
                net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents.afterKeyPress(screen).invoker().afterKeyPress(screen, in.key(), in.scancode(), in.mods());
            }
            default -> its.getAsBoolean();
        }
    }
}
