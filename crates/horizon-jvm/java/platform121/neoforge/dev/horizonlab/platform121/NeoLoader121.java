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
    static void post(net.neoforged.bus.api.Event event) {
        try {
            NeoForge.EVENT_BUS.post(event);
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: a listener of " + event.getClass().getSimpleName() + " failed: " + e);
        }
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

    private static void serverConfigs() {
        if (configs) return;
        configs = true;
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
        post(new net.neoforged.neoforge.event.server.ServerAboutToStartEvent(server));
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

    private static final Set<String> VANILLA_CATEGORIES = Set.of(KeyMapping.CATEGORY_MOVEMENT,
            KeyMapping.CATEGORY_MISC, KeyMapping.CATEGORY_MULTIPLAYER, KeyMapping.CATEGORY_GAMEPLAY,
            KeyMapping.CATEGORY_INVENTORY, KeyMapping.CATEGORY_INTERFACE, KeyMapping.CATEGORY_CREATIVE);

    /** The mods' keys NeoForge added to the client's options (RegisterKeyMappingsEvent): not vanilla's categories. */
    @Override
    public List<KeyMapping> modKeyMappings() {
        List<KeyMapping> out = new ArrayList<>();
        var client = real;
        if (client == null || client.options == null) return out;
        for (KeyMapping mapping : client.options.keyMappings) {
            if (!VANILLA_CATEGORIES.contains(mapping.getCategory())) out.add(mapping);
        }
        return out;
    }

    @Override
    public void clientTick(Minecraft minecraft) {
        post(new net.neoforged.neoforge.client.event.ClientTickEvent.Pre());
        post(new net.neoforged.neoforge.client.event.ClientTickEvent.Post());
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
            draw(manager, graphics);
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
            if ("minecraft".equals(name.getNamespace()) || "neoforge".equals(name.getNamespace())) continue;
            layer.render(graphics, net.minecraft.client.DeltaTracker.ONE);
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
     * one whose class answers {@code getModelData} itself, not the interface's default.
     */
    @Override
    public boolean drawnByCode(BakedModel model) {
        try {
            var method = model.getClass().getMethod("getModelData", BlockAndTintGetter.class, BlockPos.class,
                    BlockState.class, net.neoforged.neoforge.client.model.data.ModelData.class);
            return method.getDeclaringClass() != BakedModel.class;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /** The quads the model gives at this position with its ModelData, for every render type and side. */
    @Override
    public void renderModel(BlockAndTintGetter view, BakedModel model, BlockState state, BlockPos pos, VertexConsumer out, long seed) {
        var random = net.minecraft.util.RandomSource.create(seed);
        var data = model.getModelData(view, pos, state, view.getModelData(pos));
        var pose = new com.mojang.blaze3d.vertex.PoseStack().last();
        var types = model.getRenderTypes(state, random, data);
        var sides = new net.minecraft.core.Direction[] {null, net.minecraft.core.Direction.DOWN, net.minecraft.core.Direction.UP,
                net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.WEST,
                net.minecraft.core.Direction.EAST};
        for (var type : types) {
            for (var side : sides) {
                random.setSeed(seed);
                for (var quad : model.getQuads(state, side, random, data, type)) {
                    out.putBulkData(pose, quad, 1f, 1f, 1f, 1f, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
                }
            }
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
        if (!(packet instanceof ClientboundCustomPayloadPacket custom)) return;
        var id = custom.payload().type().id();
        var registration = registration(id);
        if (registration == null) return;
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Server121.registries());
        ((net.minecraft.network.codec.StreamCodec) registration.codec()).encode(buf, custom.payload());
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        Mirror121.emit("packet", new Object[] {player.getUUID().toString(), id.toString(), body});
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
                    case "listener" -> player != null ? player.connection : null;
                    case "connection" -> null;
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
}
