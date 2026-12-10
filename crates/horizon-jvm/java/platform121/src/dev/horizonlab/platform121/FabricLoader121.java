package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    @Override
    public void blockEntityLoaded(BlockEntity entity, ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.invoker().onLoad(entity, level);
    }

    @Override
    public void playerJoined(MinecraftServer server, ServerPlayer player) {
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.invoker()
                .onPlayReady(player.connection, FabricPackets121.sender(player), server);
    }

    @Override
    public void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state) {
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.invoker()
                .afterBlockBreak(level, player, pos, state, null);
    }

    @Override
    public void serverTickStart(MinecraftServer server) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_SERVER_TICK.invoker().onStartTick(server);
    }

    @Override
    public void levelTickStart(ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_WORLD_TICK.invoker().onStartTick(level);
    }

    @Override
    public void levelTickEnd(ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_WORLD_TICK.invoker().onEndTick(level);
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
    public void clientTick(Minecraft minecraft) {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK.invoker().onStartTick(minecraft);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.invoker().onEndTick(minecraft);
    }

    @Override
    public void hud(GuiGraphics graphics) {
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
    public boolean drawnByCode(BakedModel model) {
        return model instanceof net.fabricmc.fabric.api.renderer.v1.model.FabricBakedModel fabric && !fabric.isVanillaAdapter();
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
}
