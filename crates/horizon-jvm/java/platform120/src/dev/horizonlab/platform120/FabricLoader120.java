package dev.horizonlab.platform120;

import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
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
 * {@link Loader120} under Fabric: Fabric API's events and registries, through the platform's
 * Fabric modules (Events120, Keys120's registry, Hoppers120, Packets120, Models120).
 */
final class FabricLoader120 implements Loader120 {
    @Override public void serverStart(MinecraftServer server, Iterable<ServerLevel> levels) { Events120.start(server, levels); }
    @Override public boolean serverStarted() { return Events120.started(); }
    @Override public void levelLoaded(MinecraftServer server, ServerLevel level) { Events120.loaded(server, level); }
    @Override public void playerJoined(MinecraftServer server, ServerPlayer player) { Events120.joined(server, player); }
    @Override public void playerLeft(MinecraftServer server, ServerPlayer player) { Events120.left(server, player); }
    @Override public void around(ServerLevel level, BlockPos pos) { Events120.around(level, pos); }
    @Override public boolean anyTickListeners() { return Events120.anyTickListeners(); }
    @Override public void serverTick(MinecraftServer server, ServerLevel level, long tick) { Events120.tick(server, level, tick); }

    @Override
    public boolean clientTickListeners() {
        return Events120.listeners(ClientTickEvents.START_CLIENT_TICK) != 0
                || Events120.listeners(ClientTickEvents.END_CLIENT_TICK) != 0;
    }

    @Override
    public void clientTick(Minecraft minecraft) {
        Events120.fire(ClientTickEvents.START_CLIENT_TICK, "client tick start", l -> l.onStartTick(minecraft));
        Events120.fire(ClientTickEvents.END_CLIENT_TICK, "client tick end", l -> l.onEndTick(minecraft));
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<KeyMapping> modKeyMappings() {
        try {
            var field = net.fabricmc.fabric.impl.client.keybinding.KeyBindingRegistryImpl.class
                    .getDeclaredField("MODDED_KEY_BINDINGS");
            field.setAccessible(true);
            return (List<KeyMapping>) field.get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Mirror120.log("the mods' key bindings could not be read: " + e);
            return List.of();
        }
    }

    @Override
    public InteractionResult useEntity(ServerPlayer player, ServerLevel level, InteractionHand hand, Entity target, EntityHitResult hit) {
        return UseEntityCallback.EVENT.invoker().interact(player, level, hand, target, hit);
    }

    @Override
    public boolean beforeBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {
        return PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, pos, state, entity);
    }

    @Override
    public void canceledBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {
        PlayerBlockBreakEvents.CANCELED.invoker().onBlockBreakCanceled(level, player, pos, state, entity);
    }

    @Override
    public void afterBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state, BlockEntity entity) {
        PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, player, pos, state, entity);
    }

    @Override public int hopperInsert(ServerLevel level, BlockPos pos, int face, List<ItemStack> stacks) { return Hoppers120.insert(level, pos, face, stacks); }
    @Override public ItemStack hopperExtract(ServerLevel level, BlockPos pos, int face, boolean anyRoom, List<ItemStack> partial) { return Hoppers120.extract(level, pos, face, anyRoom, partial); }

    @Override public void toClient(ServerPlayer player, Packet<?> packet) { Packets120.toClient(player, packet); }
    @Override public void fromClient(Packet<?> packet) { Packets120.fromClient(packet); }

    @Override public MultiPackResourceManager clientResources() { return Models120.clientResources(); }
    @Override public Map<ResourceLocation, BakedModel> topLevel() { return Models120.topLevel(); }
    @Override public Map<BlockState, BakedModel> baked() { return Models120.baked(); }
    @Override public String[] drawnByCode() { return Models120.drawnByCode(); }
    @Override public Object[] render(Level level, BlockPos pos) { return Models120.render(level, pos); }

    @Override
    public net.minecraft.server.packs.repository.RepositorySource modPacks(net.minecraft.server.packs.PackType type) {
        try {
            Class<?> creator = Class.forName("net.fabricmc.fabric.impl.resource.loader.ModResourcePackCreator");
            return (net.minecraft.server.packs.repository.RepositorySource) creator.getConstructor(
                    net.minecraft.server.packs.PackType.class).newInstance(type);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Mirror120.log("the mods' " + type + " packs can't be listed: " + e);
            return null;
        }
    }

    @Override
    public void finalizeBiomes(net.minecraft.core.RegistryAccess registries) {
        net.fabricmc.fabric.impl.biome.modification.BiomeModificationImpl.INSTANCE.finalizeWorldGen(registries);
    }

    @Override public int firstEntityId() { return Entities120.FIRST_ID; }

    /**
     * Vanilla's, and those mods add through Fabric API's DynamicRegistries (which keeps its own
     * list; its mixins hand it to a real server).
     */
    @Override
    @SuppressWarnings("unchecked")
    public java.util.List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>> worldgenRegistries() {
        try {
            Class<?> fabric = Class.forName("net.fabricmc.fabric.impl.registry.sync.DynamicRegistriesImpl");
            return (java.util.List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>>) fabric.getMethod("getDynamicRegistries").invoke(null);
        } catch (ReflectiveOperationException e) {
            return net.minecraft.resources.RegistryDataLoader.WORLDGEN_REGISTRIES;
        }
    }

    // Probes of the loader's networking and key bindings (the bridge's own checks).

    private static volatile int probeClientGot = -1;
    private static volatile int probeServerGot = -1;
    private static boolean probeRegistered;
    private static boolean keyProbeRegistered;
    private static volatile int keyProbeClicks;

    @Override
    public Object[] packetProbe(ServerPlayer player) {
            ResourceLocation down = new ResourceLocation("horizon", "probe_down");
            ResourceLocation up = new ResourceLocation("horizon", "probe_up");
            if (!probeRegistered) {
                probeRegistered = true;
                net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.registerGlobalReceiver(down,
                        (client, handler, buf, sender) -> {
                            int got = buf.readVarInt();
                            client.execute(() -> {
                                probeClientGot = got;
                                var reply = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
                                reply.writeVarInt(got + 1);
                                net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(up, reply);
                            });
                        });
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(up,
                        (server, from, handler, buf, sender) -> {
                            int got = buf.readVarInt();
                            server.execute(() -> probeServerGot = got);
                        });
            }
            probeClientGot = -1;
            probeServerGot = -1;
            boolean canDown = net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(player, down);
            var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            buf.writeVarInt(41);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, down, buf);
            boolean canUp = net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(up);
        return new Object[] {probeClientGot, probeServerGot, canDown, canUp};
    }

    @Override
    public Object[] keyProbe() {
        if (!keyProbeRegistered) {
            keyProbeRegistered = true;
            // Mods register their keys while they load, before the options exist; Fabric refuses
            // one after. The probe comes later, so it registers with the options set aside.
            var client = net.minecraft.client.Minecraft.getInstance();
            var options = client.options;
            var access = (dev.horizonlab.platform120.mixin.MinecraftAccess) client;
            access.horizon$setOptions(null);
            net.minecraft.client.KeyMapping mapping;
            try {
                mapping = net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(
                        new net.minecraft.client.KeyMapping("key.horizon.probe", 75, "key.categories.misc"));
            } finally {
                access.horizon$setOptions(options);
            }
            var probe = mapping;
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(ticking -> {
                while (probe.consumeClick()) keyProbeClicks++;
            });
        }
        return new Object[] {keyProbeClicks};
    }

    /** Fabric's client item API's ItemTooltipCallback, by reflection: the platform jar is built without it. */
    @Override
    public void tooltip(ItemStack stack, net.minecraft.world.item.TooltipFlag flag, List<net.minecraft.network.chat.Component> all) {
        try {
            Class<?> callback = Class.forName("net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback");
            Object eventObject = callback.getField("EVENT").get(null);
            Object invoker = eventObject.getClass().getMethod("invoker").invoke(eventObject);
            var getTooltip = callback.getMethod("getTooltip", ItemStack.class,
                    net.minecraft.world.item.TooltipFlag.class, java.util.List.class);
            getTooltip.invoke(invoker, stack, flag, all);
        } catch (ClassNotFoundException e) {
            // No Fabric client item API: no tooltip mods.
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
        }
    }

    /** Fabric API's ServerLivingEntityEvents.AFTER_DEATH, by reflection. */
    @Override
    public int afterDeath(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source) {
        try {
            Object event = Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents")
                    .getField("AFTER_DEATH").get(null);
            Object invoker = event.getClass().getMethod("invoker").invoke(event);
            for (var m : invoker.getClass().getMethods()) {
                if (m.getName().equals("afterDeath") && m.getParameterCount() == 2) {
                    m.setAccessible(true);
                    m.invoke(invoker, mob, source);
                    return 1;
                }
            }
            return 0;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
        }
    }

    @Override
    public boolean listensToDamage() {
        return allowDamageInvoker() != null;
    }

    /** Fabric API's ServerLivingEntityEvents.ALLOW_DAMAGE. */
    @Override
    public boolean allowDamage(net.minecraft.world.entity.LivingEntity mob, net.minecraft.world.damagesource.DamageSource source, float amount) {
        Object allow = allowDamageInvoker();
        if (allow == null) return true;
        try {
            for (var m : allow.getClass().getMethods()) {
                if (m.getName().equals("allowDamage") && m.getParameterCount() == 3) {
                    m.setAccessible(true);
                    return !Boolean.FALSE.equals(m.invoke(allow, mob, source, amount));
                }
            }
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
        }
    }

    /**
     * Fabric's ALLOW_DAMAGE invoker, or null without Fabric's entity events or a mod listening
     * (its ArrayBackedEvent's `handlers` empty).
     */
    private static Object allowDamageInvoker() {
        try {
            Object event = Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents")
                    .getField("ALLOW_DAMAGE").get(null);
            for (Class<?> c = event.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    var field = c.getDeclaredField("handlers");
                    field.setAccessible(true);
                    if (field.get(event) instanceof Object[] handlers && handlers.length == 0) return null;
                    break;
                } catch (NoSuchFieldException e) {
                    // Up the classes.
                }
            }
            return event.getClass().getMethod("invoker").invoke(event);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    @Override
    public Map<String, java.util.function.Function<net.minecraft.client.gui.screens.Screen, net.minecraft.client.gui.screens.Screen>> settingsScreens() {
        return Config120.modMenuFactories();
    }

    @Override
    public String modName(String id) {
        return Config120.modMenuName(id);
    }

    /** Each mod's mixin configs, as its fabric.mod.json lists them, read through Fabric Loader. */
    @Override
    public List<ModMixins> modMixins() {
        List<ModMixins> out = new java.util.ArrayList<>();
        try {
            Object loader = Class.forName("net.fabricmc.loader.api.FabricLoader").getMethod("getInstance").invoke(null);
            for (Object mod : (Iterable<?>) loader.getClass().getMethod("getAllMods").invoke(loader)) {
                var find = mod.getClass().getMethod("findPath", String.class);
                java.util.function.Function<String, java.util.Optional<byte[]>> read = path -> {
                    try {
                        var found = (java.util.Optional<?>) find.invoke(mod, path);
                        if (found.isEmpty()) return java.util.Optional.empty();
                        return java.util.Optional.of(java.nio.file.Files.readAllBytes((java.nio.file.Path) found.get()));
                    } catch (ReflectiveOperationException | java.io.IOException e) {
                        return java.util.Optional.empty();
                    }
                };
                var meta = read.apply("fabric.mod.json");
                if (meta.isEmpty()) continue;
                List<String> configs = new java.util.ArrayList<>();
                try {
                    var json = com.google.gson.JsonParser.parseString(new String(meta.get(), java.nio.charset.StandardCharsets.UTF_8));
                    if (!json.isJsonObject() || !json.getAsJsonObject().has("mixins")) continue;
                    for (var entry : json.getAsJsonObject().getAsJsonArray("mixins")) {
                        if (entry.isJsonPrimitive()) configs.add(entry.getAsString());
                        else if (entry.isJsonObject() && entry.getAsJsonObject().has("config")) {
                            configs.add(entry.getAsJsonObject().get("config").getAsString());
                        }
                    }
                } catch (RuntimeException e) {
                    continue;
                }
                out.add(new ModMixins(configs, read));
            }
        } catch (ReflectiveOperationException e) {
            Mirror120.log("the mods' mixins can't be listed: " + e);
        }
        return out;
    }

    /** Fabric's own fluid API is read where Mirror120.fluidLooks reads it. */
    @Override
    public String[] fluidLook(net.minecraft.world.level.material.Fluid fluid) {
        return null;
    }

    /**
     * Fabric's `LivingEntityFeatureRendererRegistrationCallback`, as the client fires it while it
     * makes its entity renderers: mods load their item models there (Epic Knights' shields, whose
     * item renderer draws nothing until then). Fired once, for a pig's renderer, with a helper
     * that keeps the layers nowhere (the mods' layers on vanilla's mobs are Horizon's to draw).
     */
    @Override
    public void featureRenderers(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) {
        try {
            // By reflection: Fabric's rendering API is the mods', not on the bridge's classpath.
            var pig = new net.minecraft.client.renderer.entity.PigRenderer(context);
            Class<?> callback = Class.forName(
                    "net.fabricmc.fabric.api.client.rendering.v1.LivingEntityFeatureRendererRegistrationCallback");
            Class<?> helperType = Class.forName(callback.getName() + "$RegistrationHelper");
            Object helper = java.lang.reflect.Proxy.newProxyInstance(helperType.getClassLoader(),
                    new Class<?>[] {helperType}, (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "equals" -> proxy == args[0];
                                default -> "RegistrationHelper";
                            };
                        }
                        return null;
                    });
            Object event = callback.getField("EVENT").get(null);
            Object invoker = event.getClass().getMethod("invoker").invoke(event);
            for (var method : callback.getMethods()) {
                if (method.getName().equals("registerRenderers") && method.getParameterCount() == 4) {
                    method.invoke(invoker, net.minecraft.world.entity.EntityType.PIG, pig, helper, context);
                }
            }
        } catch (ReflectiveOperationException e) {
            Mirror120.log("the mods' feature renderer hooks failed: " + (e.getCause() != null ? e.getCause() : e));
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("the mods' feature renderer hooks failed: " + e);
            for (StackTraceElement at : e.getStackTrace()) Mirror120.log("    at " + at);
        }
    }

    @Override
    public int[] clientInputs() {
        return FabricInput120.hears()
                ? new int[] {Keys120.MOUSE - 1, Keys120.MOUSE, Keys120.MOUSE - 2, Keys120.MOUSE - 3, Keys120.MOUSE - 4, Keys120.WHEEL}
                : new int[] {Keys120.MOUSE - 1};
    }

    @Override public boolean hearsClicks() { return FabricInput120.hears(); }
    @Override public Input120.Said clientUse(Minecraft minecraft, InteractionHand hand) { return FabricInput120.use(minecraft, hand); }
    @Override public Input120.Said clientAttack(Minecraft minecraft) { return FabricInput120.attack(minecraft); }
    @Override
    public boolean serverAttack(net.minecraft.server.level.ServerPlayer player, net.minecraft.world.phys.BlockHitResult hit) {
        return net.fabricmc.fabric.api.event.player.AttackBlockCallback.EVENT.invoker().interact(player, player.level(),
                net.minecraft.world.InteractionHand.MAIN_HAND, hit.getBlockPos(), hit.getDirection()) != net.minecraft.world.InteractionResult.PASS;
    }
    @Override public boolean clientButton(Minecraft minecraft, int button, boolean down) { return FabricInput120.button(button, down); }
    @Override public boolean clientScroll(Minecraft minecraft, double by) { return FabricInput120.scroll(by); }
    @Override public void clientKey(Minecraft minecraft, int key, boolean down) { FabricInput120.key(key, down); }
    @Override public void renderLevel(Minecraft minecraft, net.minecraft.client.Camera camera) { FabricInput120.draw(minecraft, camera); }

    @Override
    public void clientLevelMade(net.minecraft.client.multiplayer.ClientLevel level) {
        FabricInput120.world(Minecraft.getInstance(), level);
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
    public void blockEntityLoaded(net.minecraft.world.level.block.entity.BlockEntity entity, ServerLevel level) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.invoker().onLoad(entity, level);
    }

    @Override
    public void blockEntityReady(net.minecraft.world.level.block.entity.BlockEntity entity) {
        balmLoaded(entity);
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
            System.out.println("FabricLoader120: the listeners of the client's start can't be read: " + e);
            return;
        }
        for (Object listener : listeners) {
            try {
                ((net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.ClientStarted) listener).onClientStarted(minecraft);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("FabricLoader120: " + listener.getClass().getName() + " failed at the client's start: " + e);
            }
        }
    }

    /**
     * Fabric has no such interface of its own; the libraries mods ship for it (Porting Lib's) keep
     * Forge's two methods, known here by their shape.
     */
    private static java.lang.reflect.Method spawnMethod(net.minecraft.world.entity.Entity entity, String name) {
        try {
            return entity.getClass().getMethod(name, net.minecraft.network.FriendlyByteBuf.class);
        } catch (NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private static final ClassValue<Boolean> SENDS = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try {
                type.getMethod("writeSpawnData", net.minecraft.network.FriendlyByteBuf.class);
                type.getMethod("readSpawnData", net.minecraft.network.FriendlyByteBuf.class);
                return true;
            } catch (NoSuchMethodException | LinkageError e) {
                return false;
            }
        }
    };

    @Override public boolean sendsSpawnData(net.minecraft.world.entity.Entity entity) { return SENDS.get(entity.getClass()); }

    @Override public void spawnData(net.minecraft.world.entity.Entity server, net.minecraft.world.entity.Entity copy) {
        if (!sendsSpawnData(server) || !sendsSpawnData(copy)) return;
        var data = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            spawnMethod(server, "writeSpawnData").invoke(server, data);
            spawnMethod(copy, "readSpawnData").invoke(copy, data);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
        } finally {
            data.release();
        }
    }

    @Override
    public java.util.List<net.minecraft.gametest.framework.TestFunction> gameTests() {
        java.util.List<net.minecraft.gametest.framework.TestFunction> all = new java.util.ArrayList<>();
        try {
            var loader = Class.forName("net.fabricmc.loader.api.FabricLoader");
            var entries = (java.util.List<?>) loader.getMethod("getEntrypointContainers", String.class, Class.class)
                    .invoke(loader.getMethod("getInstance").invoke(null), "fabric-gametest", Object.class);
            var container = Class.forName("net.fabricmc.loader.api.entrypoint.EntrypointContainer");
            var suites = Class.forName("net.fabricmc.fabric.api.gametest.v1.FabricGameTest");
            // A suite may put something of its own around each test.
            var around = suites.getMethod("invokeTestMethod", net.minecraft.gametest.framework.GameTestHelper.class, java.lang.reflect.Method.class);
            for (var entry : entries) {
                all.addAll(GameTests120.of(container.getMethod("getEntrypoint").invoke(entry), "", (suite, method, helper) -> {
                    if (suites.isInstance(suite)) around.invoke(suite, helper, method);
                    else method.invoke(suite, helper);
                }));
            }
        } catch (ReflectiveOperationException e) {
            System.out.println("FabricLoader120: the mods' game tests can't be listed: " + e);
        }
        return all;
    }

    /** Fabric's data attachments (its own methods on every chunk, there when that module is). */
    @Override
    public void saveChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        attachments(chunk, "fabric_writeAttachmentsToNbt", tag);
    }

    @Override
    public void loadChunkData(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.nbt.CompoundTag tag) {
        if (!tag.isEmpty()) attachments(chunk, "fabric_readAttachmentsFromNbt", tag);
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

    @Override public void serverStop(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) { Events120.stop(server, levels); }

    @Override public void serverStartAgain(net.minecraft.server.MinecraftServer server, Iterable<net.minecraft.server.level.ServerLevel> levels) { Events120.startAgain(server, levels); }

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
    public boolean travels(net.minecraft.server.MinecraftServer server, net.minecraft.server.level.ServerPlayer player,
            net.minecraft.server.level.ServerLevel from, net.minecraft.server.level.ServerLevel to, boolean before) {
        if (before) return false;
        try {
            // Fabric's entity events, a module this isn't built against and a pack may lack.
            var event = (net.fabricmc.fabric.api.event.Event<?>) Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents")
                    .getField("AFTER_PLAYER_CHANGE_WORLD").get(null);
            var listener = Class.forName("net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents$AfterPlayerChange");
            for (var method : listener.getMethods()) if (method.getName().equals("afterChangeWorld")) method.invoke(event.invoker(), player, from, to);
        } catch (ClassNotFoundException e) {
            // Nobody listens.
        } catch (ReflectiveOperationException e) {
            Mirror120.log("a listener of a player changing world failed: " + (e.getCause() == null ? e : e.getCause()));
        }
        return false;
    }

    @Override
    public net.minecraft.world.inventory.AbstractContainerMenu clientMenu(net.minecraft.world.inventory.MenuType<?> type, int id,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.world.MenuProvider provider,
            java.util.function.Consumer<?> data) throws Exception {
        if (!type.getClass().getName().startsWith("net.fabricmc.fabric.api.screenhandler.")) return type.create(id, player.getInventory());
        // Fabric's extended menus: their data as the network has it (reached by name: the API may be absent).
        var read = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        named(provider, "writeScreenOpeningData", 2).invoke(provider, player, read);
        return (net.minecraft.world.inventory.AbstractContainerMenu) type.getClass()
                .getMethod("create", int.class, net.minecraft.world.entity.player.Inventory.class, net.minecraft.network.FriendlyByteBuf.class)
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
        Object[] locals = {partial, System.nanoTime(), true, x, y, client.getWindow(), new org.joml.Matrix4f(),
                com.mojang.blaze3d.systems.RenderSystem.getModelViewStack(), graphics};
        Hud120.renderer(client);
        if (client.gameRenderer == null || SCREEN_DRAWN == null) {
            screen.renderWithTooltip(graphics, x, y, partial);
        } else if (!Constructed120.around(client.gameRenderer, SCREEN_DRAWN, false, locals)) {
            screen.renderWithTooltip(graphics, x, y, partial);
            Constructed120.around(client.gameRenderer, SCREEN_DRAWN, true, locals);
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

    @Override
    public String[] listened(String[] names) {
        return FabricEvents120.listened(names);
    }

    @Override
    public void event(String name, Event120 event) {
        FabricEvents120.event(name, event);
    }
}
