package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;

/**
 * What the 1.21.1 mods draw in code, as their own renderers draw it: a block entity (a sign's
 * text, a cutting board's item) and an item whose model is a renderer (a shield, a chest as an
 * item). Each is drawn once into a capture, quad by quad, with the texture of the render type it
 * wrote into; Horizon draws those quads where the block or item is.
 */
final class Render121 {
    private Render121() {}

    private static Map<net.minecraft.world.level.block.entity.BlockEntityType<?>,
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<?>> blockRenderers;
    private static net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher blockDispatcher;
    private static net.minecraft.client.Camera camera;

    /** The dispatcher's camera is at the player nearest to `entity`, or at itself with nobody there: some renderers ask whose it is. */
    private static void looksAt(net.minecraft.world.entity.Entity entity) {
        var dispatcher = net.minecraft.client.Minecraft.getInstance().getEntityRenderDispatcher();
        if (dispatcher == null || dispatcher.camera == null) return;
        var near = entity.level().getNearestPlayer(entity, -1);
        ((dev.horizonlab.platform121.mixin.CameraAccess) dispatcher.camera).horizon$setEntity(near == null ? entity : near);
    }
    private static net.minecraft.client.renderer.entity.ItemRenderer items;
    private static Map<net.minecraft.world.entity.EntityType<?>,
            net.minecraft.client.renderer.entity.EntityRenderer<?>> entityRenderers;
    private static final Set<net.minecraft.world.entity.EntityType<?>> BROKEN = new HashSet<>();
    private static final Set<String> FAILED = new HashSet<>();
    /** A texture's name in a render type's description: `ns:textures/....png`. */
    private static final Pattern TEXTURE = Pattern.compile("([a-z0-9_.-]+:[a-z0-9_./-]+\\.png)");

    /** The client's renderers and camera, which the mods' client half asks for. */
    static void client() {
        setUp();
        hollowGui();
    }

    /** The client's renderers, if they aren't made: {@code Minecraft.getItemRenderer} and its like. */
    static synchronized void setUp() {
        if (blockRenderers != null) return;
        var client = Screens121.minecraft();
        var access = (dev.horizonlab.platform121.mixin.MinecraftAccess) client;
        var resources = Resources121.manager();
        Models121.baked();
        if (client.getTextureManager() == null) {
            access.horizon$setTextureManager(Mirror121.make(net.minecraft.client.renderer.texture.TextureManager.class));
        }
        if (client.gameRenderer == null) {
            access.horizon$setGameRenderer(Mirror121.make(net.minecraft.client.renderer.GameRenderer.class));
        }
        // What a render type sets up from it as it draws.
        if (client.gameRenderer.overlayTexture() == null) {
            Client121.put(client.gameRenderer, net.minecraft.client.renderer.GameRenderer.class, net.minecraft.client.renderer.texture.OverlayTexture.class,
                    Mirror121.make(net.minecraft.client.renderer.texture.OverlayTexture.class));
        }
        var models = new net.minecraft.client.model.geom.EntityModelSet();
        models.onResourceManagerReload(resources);
        if (client.getEntityModels() == null) access.horizon$setEntityModels(models);
        var dispatcher = new net.minecraft.client.renderer.entity.EntityRenderDispatcher(
                client, null, null, null, client.font, client.options, models);
        dispatcher.camera = new net.minecraft.client.Camera();
        dispatcher.overrideCameraOrientation(new org.joml.Quaternionf());
        if (client.getEntityRenderDispatcher() == null) access.horizon$setEntityRenderDispatcher(dispatcher);
        var shaper = new net.minecraft.client.renderer.block.BlockModelShaper(client.getModelManager());
        shaper.replaceCache(Models121.baked());
        var blocks = new net.minecraft.client.renderer.block.BlockRenderDispatcher(shaper, null, client.getBlockColors());
        access.horizon$setBlockRenderer(blocks);
        var itemColors = Tints121.itemColors();
        var holder = new net.minecraft.client.renderer.entity.ItemRenderer[1];
        blockDispatcher = new net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher(
                client.font, models, () -> blocks, () -> holder[0], () -> dispatcher);
        if (client.getBlockEntityRenderDispatcher() == null) access.horizon$setBlockEntityRenderDispatcher(blockDispatcher);
        var withoutLevel = new net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer(blockDispatcher, models);
        try {
            // Fills its skull models (the reload listener it is, run once).
            withoutLevel.onResourceManagerReload(Resources121.manager());
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Render121: the item renderer's own models didn't load: " + e);
        }
        holder[0] = new net.minecraft.client.renderer.entity.ItemRenderer(client, null, client.getModelManager(), itemColors, withoutLevel);
        holder[0].getItemModelShaper().rebuildCache();
        if (client.getItemRenderer() == null) access.horizon$setItemRenderer(holder[0]);
        camera = dispatcher.camera;
        // (A chest that shows items turns them to it, also where it is one's picture that is made.)
        blockDispatcher.camera = camera;
        // A loader's own client's have none until it draws a level, which it never does.
        var entities = client.getEntityRenderDispatcher();
        if (entities != null && entities.camera == null) {
            entities.camera = camera;
            if (entities.cameraOrientation() == null) entities.overrideCameraOrientation(new org.joml.Quaternionf());
        }
        var blockEntities = client.getBlockEntityRenderDispatcher();
        if (blockEntities != null && blockEntities.camera == null) blockEntities.camera = camera;
        items = holder[0];
        var context = new net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context(
                blockDispatcher, blocks, holder[0], dispatcher, models, client.font);
        entityContext = new net.minecraft.client.renderer.entity.EntityRendererProvider.Context(
                dispatcher, holder[0], blocks, new net.minecraft.client.renderer.ItemInHandRenderer(client, dispatcher, holder[0]),
                resources, models, client.font);
        entityRenderers = new HashMap<>();
        for (var entry : dev.horizonlab.platform121.mixin.EntityRenderersAccess.horizon$providers().entrySet()) {
            var id = BuiltInRegistries.ENTITY_TYPE.getKey(entry.getKey());
            if (id == null || "minecraft".equals(id.getNamespace())) continue;
            try {
                entityRenderers.put(entry.getKey(), entry.getValue().create(entityContext));
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Render121: the renderer of " + id + " can't be made: " + e);
            }
        }
        Client121.filled();
        seesAll(client);
        System.out.println("Render121: " + entityRenderers.size() + " mod entity renderer(s) made");
        blockRenderers = new HashMap<>();
        for (var entry : dev.horizonlab.platform121.mixin.BlockEntityRenderersAccess.horizon$providers().entrySet()) {
            var id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entry.getKey());
            // (Vanilla's heads and banners too: a mod's block may have one of theirs.)
            if (id == null || "minecraft".equals(id.getNamespace())
                    && entry.getKey() != net.minecraft.world.level.block.entity.BlockEntityType.SKULL
                    && entry.getKey() != net.minecraft.world.level.block.entity.BlockEntityType.BANNER) continue;
            try {
                blockRenderers.put(entry.getKey(), entry.getValue().create(context));
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Render121: the renderer of " + id + " can't be made: " + e);
            }
        }
        System.out.println("Render121: " + blockRenderers.size() + " mod block entity renderer(s) made");
        Client121.filled();
        // In the dispatcher too, beside the loaded client's (vanilla's): a mod drawing a machine in a
        // screen (Ponder's scenes) asks it there.
        var known = new java.util.HashMap<Object, Object>();
        var loaded = Loader121.get().loadedClient();
        if (loaded != null && loaded.getBlockEntityRenderDispatcher() != null) {
            for (var field : net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.class.getDeclaredFields()) {
                if (field.getType() == Map.class
                        && Mirror121.unsafe().getObject(loaded.getBlockEntityRenderDispatcher(), Mirror121.unsafe().objectFieldOffset(field)) instanceof Map<?, ?> theirs) {
                    known.putAll(theirs);
                }
            }
        }
        known.putAll(blockRenderers);
        Client121.put(blockDispatcher, net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.class, Map.class, known);
    }

    private static final net.minecraft.world.item.ItemDisplayContext[] CONTEXTS = {
            net.minecraft.world.item.ItemDisplayContext.GUI, net.minecraft.world.item.ItemDisplayContext.GROUND,
            net.minecraft.world.item.ItemDisplayContext.FIXED, net.minecraft.world.item.ItemDisplayContext.HEAD,
            net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
            net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_LEFT_HAND,
            net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_RIGHT_HAND,
            net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_LEFT_HAND};

    /**
     * A model's display transforms as a model file writes them (`display`: rotation in degrees,
     * translation in sixteenths, scale), from what its code does to the pose for each place it is
     * shown (a model that transforms itself, as Traveler's Backpack's does, has no file saying).
     * Places it leaves as they are are left out.
     */
    private static JsonObject display(net.minecraft.client.resources.model.BakedModel model) {
        JsonObject out = new JsonObject();
        for (var context : CONTEXTS) {
            try {
                var pose = new PoseStack();
                boolean left = context == net.minecraft.world.item.ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                        || context == net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
                Loader121.get().applyTransform(model, context, pose, left);
                var m = pose.last().pose();
                var t = m.getTranslation(new org.joml.Vector3f());
                var sc = m.getScale(new org.joml.Vector3f());
                var q = m.getUnnormalizedRotation(new org.joml.Quaternionf()).normalize();
                var r = q.getEulerAnglesXYZ(new org.joml.Vector3f());
                boolean identity = t.lengthSquared() < 1e-8 && Math.abs(sc.x - 1) < 1e-4 && Math.abs(sc.y - 1) < 1e-4
                        && Math.abs(sc.z - 1) < 1e-4 && Math.abs(q.w) > 1 - 1e-6;
                if (identity) continue;
                JsonObject one = new JsonObject();
                one.add("rotation", vec((float) Math.toDegrees(r.x), (float) Math.toDegrees(r.y), (float) Math.toDegrees(r.z)));
                one.add("translation", vec(t.x * 16, t.y * 16, t.z * 16));
                one.add("scale", vec(sc.x, sc.y, sc.z));
                out.add(context.getSerializedName(), one);
            } catch (RuntimeException | LinkageError e) {
                // its transform can't be read: the place keeps none
            }
        }
        return out;
    }

    private static JsonArray vec(float x, float y, float z) {
        JsonArray a = new JsonArray();
        a.add(Math.round(x * 1000) / 1000f);
        a.add(Math.round(y * 1000) / 1000f);
        a.add(Math.round(z * 1000) / 1000f);
        return a;
    }

    /**
     * Whether what an item's model draws is all there is of it: a mod's own model with no file (Tech Reborn's cell), or one
     * whose file only names the code that makes it (`loader`: ComputerCraft's turtles). An OBJ file is read elsewhere.
     */
    private static boolean onlyInCode(net.minecraft.resources.ResourceLocation id, net.minecraft.client.resources.model.BakedModel model) {
        var file = Resources121.manager().getResource(id.withPath(p -> "models/item/" + p + ".json"));
        if (file.isEmpty()) {
            String kind = model.getClass().getName();
            return !kind.startsWith("net.minecraft.") && !kind.startsWith("net.neoforged.") && !kind.startsWith("net.minecraftforge.");
        }
        try (var in = file.get().openAsReader()) {
            var json = net.minecraft.util.GsonHelper.parse(in);
            return json.has("loader") && !json.has("elements") && !json.has("parent")
                    && !json.get("loader").getAsString().endsWith("obj");
        } catch (java.io.IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * The mods' items whose model is their code (a model with parent `builtin/entity`), each drawn
     * once by its own renderer with no display transform: JSON {item: [{"tex", "o", "v"}...]},
     * positions in the model's block units. The textures drawn with are written into `dir`
     * (`ns/path.png`) from the client's resources.
     */
    static String drawItems(java.nio.file.Path dir) {
        Gl121.here();
        setUp();
        // An item drawn by code may look at the client's player (Create's linked controller and
        // worldshaper, by the hand that holds them): a stand-in with a player's empty hands.
        var mc = net.minecraft.client.Minecraft.getInstance();
        var hadPlayer = mc.player;
        net.minecraft.server.level.ServerPlayer stand = null;
        if (mc.player == null) {
            try {
                var level = Mirror121.level("minecraft:overworld");
                stand = Mirror121.nobody(level);
                mc.player = Mirror121.clientPlayerLike(stand, null);
            } catch (RuntimeException | LinkageError e) {
                // drawn without one
            }
        }
        try {
            // And at its world: a villager in a block's item is one of the client's level (Easy Villagers).
            return stand == null || mc.level != null || mc.player == null ? drawItemsWithPlayer(dir)
                    : Client121.inLevel(stand, () -> drawItemsWithPlayer(dir));
        } finally {
            if (stand != null) Client121.outOfLevel();
            mc.player = hadPlayer;
        }
    }

    private static String drawItemsWithPlayer(java.nio.file.Path dir) {
        JsonObject out = new JsonObject();
        Set<String> textures = new HashSet<>();
        int custom = 0;
        JsonObject displays = new JsonObject();
        for (var item : BuiltInRegistries.ITEM) {
            var id = BuiltInRegistries.ITEM.getKey(item);
            if ("minecraft".equals(id.getNamespace())) continue;
            var stack = new net.minecraft.world.item.ItemStack(item);
            net.minecraft.client.resources.model.BakedModel model;
            boolean code = false;
            try {
                model = items.getItemModelShaper().getItemModel(stack);
                // As ItemRenderer.getModel goes on: the model says which it is for this very stack.
                // (Immersive Engineering's tools: the item's is drawn by code, the stack's own is what the code draws.)
                if (model != null) {
                    var own = model.getOverrides().resolve(model, stack, null, null, 0);
                    code = model.isCustomRenderer() || own != null && own.isCustomRenderer();
                    if (own != null && code) model = own;
                    if (!code && onlyInCode(id, model)) {
                        code = true;
                        model = Loader121.get().inSlot(model);
                    }
                }
            } catch (RuntimeException | LinkageError e) {
                continue;
            }
            if (model == null || !code) continue;
            custom++;
            Capture capture = new Capture();
            try {
                items.render(stack, net.minecraft.world.item.ItemDisplayContext.NONE, false, new PoseStack(), capture,
                        0xF000F0, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, model);
            } catch (RuntimeException | LinkageError e) {
                if (FAILED.add(id.toString())) {
                    System.out.println("Render121: the item " + id + " didn't draw: " + e + (e.getCause() == null ? "" : ": " + e.getCause()));
                    int shown = 0;
                    for (StackTraceElement at : e.getStackTrace()) {
                        System.out.println("    at " + at);
                        if (++shown >= 6) break;
                    }
                }
                continue;
            }
            JsonArray meshes = capture.meshes();
            if (meshes.isEmpty()) {
                if (FAILED.add(id.toString())) System.out.println("Render121: the item " + id + " drew nothing");
                continue;
            }
            for (var mesh : meshes) textures.add(mesh.getAsJsonObject().get("tex").getAsString());
            out.add(id.toString(), meshes);
            var display = display(model);
            // (How it is lit in a slot, along with it: a flat item from the front.)
            if (display.size() > 0 && !model.usesBlockLight()) display.addProperty("gui_light", "front");
            if (display.size() > 0) displays.add(id.toString(), display);
        }
        System.out.println("Render121: " + custom + " mod item(s) drawn by their code, " + out.size() + " drew something");
        if (displays.size() > 0) out.add("__display__", displays);
        if (textures.isEmpty()) return out.toString();
        var resources = Resources121.manager();
        for (String texture : textures) {
            var location = net.minecraft.resources.ResourceLocation.tryParse(texture);
            if (location == null) continue;
            var resource = resources.getResource(location);
            if (resource.isEmpty()) continue;
            var to = dir.resolve(location.getNamespace()).resolve(location.getPath());
            try (var in = resource.get().open()) {
                java.nio.file.Files.createDirectories(to.getParent());
                java.nio.file.Files.write(to, in.readAllBytes());
            } catch (java.io.IOException e) {
                System.out.println("Render121: the texture " + texture + " can't be written: " + e);
            }
        }
        return out.toString();
    }

    /**
     * Create's animation clock (catnip's, which its kinetic renderers turn by) counts client
     * ticks, and the parked client has none: it is set from the level's time before drawing.
     */
    /**
     * Create's buffers bake a shade into their colours, by lights the parked client leaves as
     * they were, and Horizon then shades those quads itself: twice over, unlike its blocks. They
     * skip it when a shader pack is in use (Flywheel's answer), so that is what they are told.
     */
    private static void noBakedShade() {
        try {
            Class<?> link = Class.forName("dev.engine_room.flywheel.lib.internal.FlwLibLink", true,
                    Render121.class.getClassLoader());
            var field = link.getField("INSTANCE");
            Object real = field.get(null);
            Object told = java.lang.reflect.Proxy.newProxyInstance(link.getClassLoader(), new Class<?>[] {link},
                    (proxy, method, args) -> method.getName().equals("isShaderPackInUse")
                            ? Boolean.TRUE : method.invoke(real, args));
            // A constant of an interface: reflection alone won't set it.
            var theUnsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            var unsafe = (sun.misc.Unsafe) theUnsafe.get(null);
            unsafe.putObjectVolatile(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), told);
        } catch (ClassNotFoundException e) {
            // Not installed.
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("Render121: Create's baked shade stays: " + e);
        }
    }

    private static java.lang.reflect.Field createTicks;
    private static boolean createLooked;

    private static void createClock(Level level) {
        try {
            if (!createLooked) {
                noBakedShade();
                createLooked = true;
                createTicks = Class.forName("net.createmod.catnip.animation.AnimationTickHolder", true,
                        Render121.class.getClassLoader()).getDeclaredField("ticks");
                createTicks.setAccessible(true);
            }
            if (createTicks != null) createTicks.setInt(null, (int) Math.floorMod(level.getGameTime(), 1_728_000L));
        } catch (ReflectiveOperationException e) {
            createTicks = null; // Not installed.
        }
    }

    /**
     * The hidden client has no `Gui`, and renderers ask its debug overlay whether F3 is up
     * (Create's kinetic ones, which drew nothing): a hollow one says no.
     */
    static void hollowGui() {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft == null || minecraft.gui != null) return;
        var gui = Mirror121.make(net.minecraft.client.gui.Gui.class);
        var overlay = Mirror121.make(net.minecraft.client.gui.components.DebugScreenOverlay.class);
        var unsafe = Mirror121.unsafe();
        for (var field : net.minecraft.client.gui.Gui.class.getDeclaredFields()) {
            if (field.getType() == overlay.getClass()) unsafe.putObject(gui, unsafe.objectFieldOffset(field), overlay);
            // What its bars are drawn with.
            if (field.getType() == net.minecraft.client.Minecraft.class) unsafe.putObject(gui, unsafe.objectFieldOffset(field), minecraft);
            if (field.getType() == net.minecraft.util.RandomSource.class) {
                unsafe.putObject(gui, unsafe.objectFieldOffset(field), net.minecraft.util.RandomSource.create());
            }
        }
        for (var field : net.minecraft.client.Minecraft.class.getDeclaredFields()) {
            if (field.getType() == net.minecraft.client.gui.Gui.class) {
                unsafe.putObject(minecraft, unsafe.objectFieldOffset(field), gui);
            }
        }
    }

    /** A block entity as last drawn. */
    private static final class Drawn {
        /** What the game was last told it looks like, and when. */
        String told;
        long toldAt;
        /** The dimension's call it was last part of. */
        long call;
        net.minecraft.world.level.block.state.BlockState state;
        int data;
        String json = "";
        /** Some of it changes by itself (a belt's scrolling): drawn again when there is time. */
        boolean live;
        long at;
        /** How long drawing it took. */
        long took;
        /** The block entity it was drawn of. */
        java.lang.ref.WeakReference<net.minecraft.world.level.block.entity.BlockEntity> of;
        /** Nothing in it turns with the clock: drawn once a time, as it is. */
        boolean plain;
        /** How many ticks it stays as it is when nothing says it changed: longer, the longer it takes (a large wheel, 4 ms). */
        long every(boolean near) {
            return (near ? REDRAW_EVERY : 10 * REDRAW_EVERY) * Math.clamp(took / 200_000, 1, near ? 30 : 6);
        }

        /** Until then it is drawn every time: something about it just changed, so it may be moving. */
        long hotUntil;
        /** How many draws in a row looked the same. */
        int same;
    }

    private static final Map<String, Drawn> DRAWN = new HashMap<>();
    /** Block entities that said they changed since they were last looked at here. */
    private static final java.util.Set<net.minecraft.world.level.block.entity.BlockEntity> TOUCHED =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static synchronized void touched(net.minecraft.world.level.block.entity.BlockEntity entity) {
        if (TOUCHED.size() < 1 << 16) TOUCHED.add(entity);
    }

    /** Whether some player looks toward `pos`, or is right by it. */
    private static boolean watched(Level level, net.minecraft.core.BlockPos pos) {
        for (var player : Mirror121.present(level)) {
            var to = net.minecraft.world.phys.Vec3.atCenterOf(pos).subtract(player.getEyePosition());
            double far = to.length();
            if (far < 5 || to.dot(player.getLookAngle()) > 0.3 * far) return true;
        }
        return false;
    }
    /** How many times each dimension was asked for. */
    private static final Map<String, Long> CALLS = new HashMap<>();
    /** How long one call draws before the rest wait for the next. */
    private static final long DRAW_NANOS = 12_000_000L;
    /** The same for those that changed and are looked at: a whole line of belts stops or starts at once. */
    private static final long CHANGED_NANOS = 40_000_000L;
    /** One that changed and then looks the same this often in a row isn't about to move: the others get its time. */
    private static final int SETTLED = 4;
    /**
     * What didn't change is drawn again this often anyway (in ticks): much of what a renderer
     * draws isn't in the saved data (a door's slide, a press's stroke).
     */
    private static final long REDRAW_EVERY = 40;
    /** How many are asked for each time; more than these now and then (block_renders.rs: MOST, MOST_FAR). */
    private static final int NEAR = 1024;
    /** What didn't change is told in full again this often (in ticks). */
    private static final long TELL_EVERY = 100;
    /** Set by a draw: some quads were neither still nor turning. */
    private static boolean drewLive;

    private static final boolean DUMP = System.getenv("HORIZON_SCREEN_DUMP") != null;
    /** The blocks nothing here draws, said once each. */
    private static final java.util.Set<net.minecraft.world.level.block.Block> UNDRAWN = new java.util.HashSet<>();

    /**
     * What the mods' block entities at `positions` (x, y, z each) look like, as their own
     * renderers draw them: a line each, "x,y,z", a tab and [{"tex", "o", "v"}...], positions
     * relative to the block's corner; those with no renderer (or nothing drawn) left out.
     * One whose state and data are as last time is not drawn again, and drawing stops after
     * {@link #DRAW_NANOS}: the longest waiting first, the others as they were.
     */
    static String renderBlockEntities(Level level, int[] positions) {
        setUp();
        hollowGui();
        createClock(level);
        if (blockRenderers.isEmpty()) return "";
        blockDispatcher.prepare(level, camera, null);
        String dimension = level.dimension().location().toString();
        long now = level.getGameTime();
        record Due(Drawn drawn, net.minecraft.world.level.block.entity.BlockEntity entity, int data) {}
        java.util.List<Due> due = new java.util.ArrayList<>();
        java.util.List<String> keys = new java.util.ArrayList<>();
        java.util.List<Drawn> all = new java.util.ArrayList<>();
        ClientBlockEntities121.begin(level);
        for (int i = 0; i + 2 < positions.length; i += 3) {
            var pos = new net.minecraft.core.BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            var entity = level.getBlockEntity(pos);
            if (entity == null || !blockRenderers.containsKey(entity.getType())) {
                if (DUMP && UNDRAWN.add(level.getBlockState(pos).getBlock())) {
                    System.out.println("Render121: nothing draws " + level.getBlockState(pos) + ": " + (entity == null ? "no block entity"
                            : BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()) + " has no renderer"));
                }
                continue;
            }
            String key = pos.getX() + "," + pos.getY() + "," + pos.getZ();
            Drawn drawn = DRAWN.computeIfAbsent(dimension + " " + key, k -> new Drawn());
            // (Its data is written out to tell whether it changed: only of one that said so, that moves, or by turns.)
            int data = drawn.data;
            boolean touched = TOUCHED.remove(entity);
            if (touched || drawn.live || drawn.of == null || drawn.of.get() != entity || (i / 3 + now) % 32 == 0) {
                try {
                    data = ClientBlockEntities121.data(level, entity);
                } catch (RuntimeException | LinkageError e) {
                    data = (int) now;
                }
                if (drawn.of == null || drawn.of.get() != entity) drawn.of = new java.lang.ref.WeakReference<>(entity);
            }
            keys.add(key);
            all.add(drawn);
            if (drawn.state != entity.getBlockState() || drawn.data != data) drawn.hotUntil = now + 40;
            // (The nearest come first. One far off is drawn again when it changed.)
            boolean waits = (drawn.live || now < drawn.hotUntil) && now - drawn.at < 20 && !drawn.json.isEmpty() && !watched(level, pos);
            if (!waits && (drawn.live || now < drawn.hotUntil) || now - drawn.at >= drawn.every(i < 3 * NEAR) || now < drawn.at) {
                due.add(new Due(drawn, entity, data));
            }
        }
        // Never drawn and changed ones before those only due again.
        due.sort(java.util.Comparator.comparingLong(d -> d.drawn.data != d.data ? -2L : now < d.drawn.hotUntil ? -1L : d.drawn.at));
        long start = System.nanoTime();
        boolean more = false;
        for (Due d : due) {
            // One never seen yet gets more time than one that moves on: it isn't there at all.
            boolean first = d.drawn.at == 0 && d.drawn.told == null;
            long since = System.nanoTime();
            boolean seenChange = d.drawn.data != d.data && watched(level, d.entity.getBlockPos());
            if (System.nanoTime() - start > (seenChange ? CHANGED_NANOS : first ? 2 * DRAW_NANOS : DRAW_NANOS)) {
                more |= first;
                continue;
            }
            @SuppressWarnings("unchecked")
            var renderer = (net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity>)
                    blockRenderers.get(d.entity.getType());
            drewLive = false;
            // The client's copy, as a client draws it; what it asks the level for are copies too.
            var shown = ClientBlockEntities121.of(d.entity, d.data);
            Mirror121.half(true);
            long began = Lag121.on ? System.nanoTime() : 0;
            String json;
            try {
                json = blockMeshes(level, renderer, shown, d.drawn);
            } finally {
                Mirror121.half(false);
                if (began != 0) Lag121.spent("draw", String.valueOf(BuiltInRegistries.BLOCK.getKey(d.entity.getBlockState().getBlock())), began);
            }
            String before = d.drawn.json;
            d.drawn.json = json == null || json.equals("[]") ? "" : json;
            boolean changed = d.drawn.data != d.data || !before.equals(d.drawn.json);
            d.drawn.same = changed ? 0 : d.drawn.same + 1;
            if (!before.isEmpty() && !before.equals(d.drawn.json)) d.drawn.hotUntil = Math.max(d.drawn.hotUntil, now + 10);
            else if (d.drawn.same >= SETTLED) d.drawn.hotUntil = now;
            d.drawn.live = drewLive;
            d.drawn.state = d.entity.getBlockState();
            d.drawn.data = d.data;
            d.drawn.at = Math.max(now, 1);
            d.drawn.took = System.nanoTime() - since;
        }
        long call = CALLS.merge(dimension, 1L, Long::sum);
        StringBuilder out = new StringBuilder();
        if (more) out.append("!more\n");
        for (int i = 0; i < keys.size(); i++) {
            Drawn drawn = all.get(i);
            // Out of sight since: the game forgot it.
            if (drawn.json.isEmpty() || drawn.call < call - 12) drawn.told = null;
            drawn.call = call;
            if (drawn.json.isEmpty()) continue;
            out.append(keys.get(i)).append('\t');
            // "=": as last told. In full now and then all the same, should the game not have it.
            if (drawn.json.equals(drawn.told) && now >= drawn.toldAt && now - drawn.toldAt < TELL_EVERY) {
                out.append('=');
            } else {
                out.append(drawn.json);
                drawn.told = drawn.json;
                drawn.toldAt = now;
            }
            out.append('\n');
        }
        return out.toString();
    }

    /**
     * A block entity's meshes. What turns with Create's clock is told apart from the rest, so the
     * window turns it every frame instead of being sent it again: drawn with the clock at 0 and at
     * 1, a quad that only turned about an axis through the block's middle is written once, as at
     * time 0, with "r": [axis, degrees a tick]. Quads that change otherwise (a belt's scrolling)
     * are written as they are now.
     */
    private static String blockMeshes(Level level,
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, Drawn drawn) {
        // As the last times: all of it moves by itself, a press or a mixer at work.
        if (drawn.plain && drawn.live && Math.floorMod(level.getGameTime() + entity.getBlockPos().hashCode(), 40) > 1) return now(renderer, entity);
        drawn.plain = false;
        if (createTicks == null) {
            Capture now = draw(renderer, entity);
            return now == null ? null : now.text();
        }
        try {
            createTicks.setInt(null, 0);
            Capture at0 = draw(renderer, entity);
            createTicks.setInt(null, 1);
            Capture at1 = draw(renderer, entity);
            // And at the tick's start: a renderer that turns a part by its own angle (a hand
            // crank) shows it only between the two ends of a tick.
            createTicks.setInt(null, 0);
            Capture early = draw(renderer, entity, 0.0f);
            createClock(level);
            if (at0 == null || at1 == null) return null;
            var start = early == null ? Map.<String, Mesh>of() : early.split();
            var first = at0.split();
            var second = at1.split();
            float partial = Screens121.minecraft().getTimer().getGameTimeDeltaPartialTick(false);
            Map<String, Mesh> still = new LinkedHashMap<>();
            Map<String, Mesh> turning = new LinkedHashMap<>();
            Map<String, double[]> spins = new HashMap<>();
            Map<String, double[]> scrolls = new HashMap<>();
            Map<String, Mesh> live = null;
            // Something in it moves in another way (a head that turns and bobs): what turns by its
            // own angle is part of that and shown as it is now with the rest, or it came apart.
            boolean mixed = false;
            for (var e : first.entrySet()) {
                Mesh a = e.getValue(), b = second.get(e.getKey());
                // A part shown or hidden between the two: all of it as it is now.
                if (b == null || b.size != a.size || a.size % 36 != 0) return now(renderer, entity);
                for (int q = 0; q < a.size && !mixed; q += 36) mixed = spin(a.v, b.v, q) == null && scroll(a.v, b.v, q) == null;
            }
            for (var e : first.entrySet()) {
                Mesh a = e.getValue(), b = second.get(e.getKey());
                for (int q = 0; q < a.size; q += 36) {
                    double[] spin = spin(a.v, b.v, q);
                    double[] scroll = spin == null && !mixed ? scrolling(renderer, entity, first, e.getKey(), q, second) : null;
                    if (scroll != null) {
                        String key = e.getKey() + "\n" + java.util.Arrays.toString(scroll);
                        scrolls.put(key, scroll);
                        append(turning, key, a, q);
                        continue;
                    }
                    if (spin == null || mixed && spin[1] == 0) {
                        if (live == null) {
                            Capture now = draw(renderer, entity);
                            if (now == null) return null;
                            live = now.split();
                        }
                        Mesh c = live.get(e.getKey());
                        if (c == null || c.size != a.size) return now(renderer, entity);
                        drewLive = true;
                        append(still, e.getKey(), c, q);
                    } else if (spin[1] == 0) {
                        Mesh s = start.get(e.getKey());
                        double[] own = s != null && s.size == a.size ? spin(s.v, a.v, q) : null;
                        if (own == null || own[1] == 0) {
                            append(still, e.getKey(), a, q);
                        } else {
                            // Turns from how it is now: "r" says so with a third number.
                            String key = e.getKey() + "\n" + (int) own[0] + "\n" + own[1] + "\nnow";
                            spins.put(key, new double[] {own[0], own[1], 1});
                            append(turning, key, s, q);
                        }
                    } else {
                        String key = e.getKey() + "\n" + (int) spin[0] + "\n" + spin[1];
                        spins.put(key, spin);
                        Mesh to = append(turning, key, a, q);
                        // As at time 0, not at this partial tick.
                        turn(to.v, to.size - 36, (int) spin[0], -spin[1] * partial);
                    }
                }
            }
            drawn.plain = live != null && turning.isEmpty();
            StringBuilder json = new StringBuilder("[");
            for (var e : still.entrySet()) entry(json, e.getKey(), e.getValue(), null, null);
            for (var e : turning.entrySet()) {
                entry(json, e.getKey().substring(0, e.getKey().indexOf('\n')), e.getValue(), spins.get(e.getKey()), scrolls.get(e.getKey()));
            }
            return json.append(']').toString();
        } catch (IllegalAccessException e) {
            createTicks = null;
            return null;
        }
    }

    private static String now(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity) {
        Capture now = draw(renderer, entity);
        drewLive = true;
        return now == null ? null : now.text();
    }

    private static Capture draw(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity) {
        return draw(renderer, entity, 1.0f);
    }

    private static Capture draw(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, float partialTick) {
        Capture capture = new Capture(true);
        // Some ask the client for its level, and not the block entity for the one it is in (RFTools' screens).
        var client = Screens121.minecraft();
        var levelBefore = client.level;
        if (entity.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel its) client.level = its;
        else if (entity.getLevel() instanceof net.minecraft.server.level.ServerLevel server) client.level = Client121.level(server);
        try {
            renderer.render(entity, partialTick, new PoseStack(), capture, 0xF000F0,
                    net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
            return capture;
        } catch (RuntimeException | LinkageError e) {
            String type = String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()));
            if (FAILED.add(type)) {
                System.out.println("Render121: a " + type + " didn't draw: " + e);
                for (StackTraceElement at : e.getStackTrace()) {
                    System.out.println("    at " + at);
                    if (at.getClassName().startsWith("dev.horizonlab")) break;
                }
            }
            return null;
        } finally {
            client.level = levelBefore;
        }
    }

    /**
     * How the quad at `q` went from `a` to `b`: {axis, degrees}, degrees 0 when it didn't move,
     * or null when it is not a turn about the block's middle (or its texture moved).
     */
    private static double[] spin(double[] a, double[] b, int q) {
        boolean same = true, shaded = false;
        for (int i = q; i < q + 36; i++) {
            if (Math.abs(a[i] - b[i]) > 1e-4) {
                if (i % 9 == 3 || i % 9 == 4) return null;
                // (The mods bake a face's shade into its colour: a turning face's changes, and
                // the turned copy keeps the one it had at time 0.)
                if (i % 9 == 8) shaded = true;
                else same = false;
            }
        }
        // Only the colour changes: something lighting up, not turning.
        if (same) return shaded ? null : new double[] {0, 0};
        for (int axis = 0; axis < 3; axis++) {
            int u = (axis + 1) % 3, v = (axis + 2) % 3, far = q;
            double most = -1;
            for (int i = q; i < q + 36; i += 9) {
                double r = Math.hypot(a[i + u] - 0.5, a[i + v] - 0.5);
                if (r > most) {
                    most = r;
                    far = i;
                }
            }
            if (most < 1e-3) continue;
            double angle = Math.atan2(b[far + v] - 0.5, b[far + u] - 0.5)
                    - Math.atan2(a[far + v] - 0.5, a[far + u] - 0.5);
            double cos = Math.cos(angle), sin = Math.sin(angle);
            boolean fits = true;
            for (int i = q; i < q + 36 && fits; i += 9) {
                double x = a[i + u] - 0.5, y = a[i + v] - 0.5;
                fits = Math.abs(a[i + axis] - b[i + axis]) < 2e-3
                        && Math.abs(x * cos - y * sin - (b[i + u] - 0.5)) < 2e-3
                        && Math.abs(x * sin + y * cos - (b[i + v] - 0.5)) < 2e-3;
            }
            if (fits) {
                double degrees = Math.IEEEremainder(Math.toDegrees(angle), 360);
                return new double[] {axis, Math.round(degrees * 100) / 100.0};
            }
        }
        return null;
    }

    /** How far the texture of the quad at `q` slid from `a` to `b`, the quad staying: {0 for u or 1 for v, how far}; null otherwise. */
    private static double[] scroll(double[] a, double[] b, int q) {
        double[] by = {b[q + 3] - a[q + 3], b[q + 4] - a[q + 4]};
        for (int i = q; i < q + 36; i++) {
            int of = i % 9;
            double moved = of == 3 || of == 4 ? by[of - 3] : 0;
            if (Math.abs(b[i] - a[i] - moved) > 1e-4) return null;
        }
        int axis = Math.abs(by[0]) > Math.abs(by[1]) ? 0 : 1;
        return Math.abs(by[1 - axis]) > 1e-4 || Math.abs(by[axis]) < 1e-5 ? null : new double[] {axis, by[axis]};
    }

    /** By texture, speed and the quad's place in it: {axis, how far a tick, how far until it starts over, how far on it is at time 0}. */
    private static final Map<String, double[]> SCROLLS = new HashMap<>();
    /** One that slides in no such way: drawn again whenever there is time. */
    private static final double[] NO_SCROLL = {};

    /**
     * How the texture of a quad slides with Create's clock (a belt's), so the window slides it every frame: found by drawing
     * the block at later and later times until it started over, and then at some times between for where it starts from. Null
     * when it doesn't go steadily around.
     */
    private static double[] scrolling(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, Map<String, Mesh> first, String texture, int q, Map<String, Mesh> second)
            throws IllegalAccessException {
        double[] at0 = first.get(texture).v, step = scroll(at0, second.get(texture).v, q);
        if (step == null) return null;
        int axis = (int) step[0];
        double low = 1e9, high = -1e9;
        for (int i = q; i < q + 36; i += 9) {
            low = Math.min(low, at0[i + 3 + axis]);
            high = Math.max(high, at0[i + 3 + axis]);
        }
        String key = texture + "|" + axis + "|" + Math.round(step[1] * 1e5) + "|" + Math.round(low * 1e3) + "|" + Math.round(high * 1e3);
        double[] known = SCROLLS.get(key);
        if (known == null) {
            if (SCROLLS.size() > 4096) SCROLLS.clear();
            SCROLLS.put(key, known = around(renderer, entity, at0, texture, q, axis, step[1]));
        }
        return known == NO_SCROLL ? null : known;
    }

    private static double[] around(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, double[] at0, String texture, int q, int axis, double speed)
            throws IllegalAccessException {
        try {
            // The first time it is not where that speed takes it, it started over once: by how much is how long it goes.
            int fits = 1, gone = 0;
            for (int t = 2; t <= 8192 && gone == 0; t *= 2) {
                Double over = over(renderer, entity, at0, texture, q, axis, speed, t);
                if (over == null) return NO_SCROLL;
                if (over != 0) gone = t;
                else fits = t;
            }
            if (gone == 0) return NO_SCROLL;
            while (gone - fits > 1) {
                int t = (gone + fits) / 2;
                Double over = over(renderer, entity, at0, texture, q, axis, speed, t);
                if (over == null) return NO_SCROLL;
                if (over != 0) gone = t;
                else fits = t;
            }
            double length = Math.abs(over(renderer, entity, at0, texture, q, axis, speed, gone));
            if (length == 0 || length > 1) return NO_SCROLL;
            // The tick between 0 and 1 may have been one it started over in, which looks like sliding back: the shorter way
            // round is the way it goes.
            speed -= length * Math.rint(speed / length);
            if (Math.abs(speed) < 1e-5) return NO_SCROLL;
            // Where it starts from: as far back as it is ever seen, over one time around.
            double back = 0;
            for (int i = 1; i <= 16; i++) {
                int t = (int) Math.max(i, Math.round(i * length / Math.abs(speed) / 16));
                Double is = slid(renderer, entity, at0, texture, q, axis, t);
                if (is == null) return NO_SCROLL;
                double off = (speed * t - is) / length;
                if (Math.abs(off - Math.rint(off)) > 0.05) return NO_SCROLL;
                back = Math.min(back, is);
            }
            return new double[] {axis, Math.round(speed * 1e6) / 1e6, Math.round(length * 1e5) / 1e5, Math.round(-back * 1e5) / 1e5};
        } finally {
            createClock(entity.getLevel());
        }
    }

    /** How far off the quad's texture is at time `t` from where `speed` takes it: 0 when it is there. */
    private static Double over(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, double[] at0, String texture, int q, int axis, double speed, int t)
            throws IllegalAccessException {
        Double is = slid(renderer, entity, at0, texture, q, axis, t);
        if (is == null) return null;
        double over = speed * t - is;
        return Math.abs(over) > 1e-3 + 1e-5 * t ? over : 0.0;
    }

    /** How far the quad's texture is from where it is at time 0, at time `t`; null when more than that changed. */
    private static Double slid(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity, double[] at0, String texture, int q, int axis, int t)
            throws IllegalAccessException {
        createTicks.setInt(null, t);
        Capture then = draw(renderer, entity);
        Mesh mesh = then == null ? null : then.split().get(texture);
        if (mesh == null || mesh.size < q + 36) return null;
        double[] by = scroll(at0, mesh.v, q);
        if (by != null) return by[0] == axis ? (Double) by[1] : null;
        for (int i = q; i < q + 36; i++) if (Math.abs(at0[i] - mesh.v[i]) > 1e-4) return null;
        return 0.0;
    }

    /** Turns the quad at `q` about `axis` through the block's middle, its normals with it. */
    private static void turn(double[] m, int q, int axis, double degrees) {
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        for (int i = q; i < q + 36; i += 9) {
            double x = m[i + u] - 0.5, y = m[i + v] - 0.5;
            m[i + u] = 0.5 + x * cos - y * sin;
            m[i + v] = 0.5 + x * sin + y * cos;
            double nx = m[i + 5 + u], ny = m[i + 5 + v];
            m[i + 5 + u] = nx * cos - ny * sin;
            m[i + 5 + v] = nx * sin + ny * cos;
        }
    }

    private static Mesh append(Map<String, Mesh> into, String key, Mesh from, int q) {
        Mesh mesh = into.computeIfAbsent(key, k -> new Mesh());
        mesh.overlay = from.overlay;
        for (int i = q; i < q + 36; i++) mesh.add(from.v[i]);
        return mesh;
    }

    private static void entry(StringBuilder out, String texture, Mesh mesh, double[] spin, double[] scroll) {
        if (out.length() > 1) out.append(',');
        out.append("{\"tex\":\"").append(plain(texture)).append("\",\"o\":").append(told(texture, mesh));
        if (spin != null) out.append(",\"r\":[").append((int) spin[0]).append(',').append(spin[1])
                .append(spin.length > 2 ? ",1]" : "]");
        if (scroll != null) out.append(",\"s\":").append(java.util.Arrays.toString(scroll));
        out.append(",\"v\":[");
        for (int i = 0; i < mesh.size; i++) {
            if (i > 0) out.append(',');
            if (i % 9 == 8) out.append((long) mesh.v[i]);
            else number(out, mesh.v[i]);
        }
        out.append("]}");
    }

    /**
     * What a level's mod entities look like this tick, as JSON: {id: [{"tex", "o", "v"}...]},
     * each mesh's vertices nine numbers each (x y z relative to the entity, u v in the texture,
     * the normal, ARGB), "o" its packed overlay.
     */
    static String renderEntities(Level level) {
        StringBuilder out = new StringBuilder(4096).append('{');
        boolean[] first = {true};
        drawEntities(level, (capture, id) -> {
            if (!first[0]) out.append(',');
            first[0] = false;
            out.append('"').append(id).append("\":");
            capture.meshes(out);
        });
        return out.append('}').toString();
    }

    /** As {@link #renderEntities}, binary: the format of Render120.renderBinary. */
    static byte[] renderEntitiesBinary(Level level) {
        Bin out = new Bin();
        long now = level.getGameTime();
        var due = new net.minecraft.world.entity.Entity[1];
        drawEntities(level, entity -> {
            due[0] = entity;
            var last = LOOKED.get(entity);
            if (last == null) return false;
            long since = now - last.at();
            if (since < 0 || since >= stands(level, entity)) return false;
            // As it was told last: Horizon has that (`split_looks`).
            out.i32(entity.getId());
            out.i32(-1);
            return true;
        }, (capture, id) -> {
            LOOKED.put(due[0], new Looked(now));
            out.i32(id);
            int at = out.reserve();
            capture.bin(out);
            out.patch(at);
        });
        return out.bytes();
    }

    private static net.minecraft.client.renderer.entity.EntityRendererProvider.Context entityContext;

    /** Vanilla's own renderer of `type`, for one living on this side (the cart under Create's blocks); null without one. */
    private static net.minecraft.client.renderer.entity.EntityRenderer<?> vanilla(net.minecraft.world.entity.EntityType<?> type) {
        if (!"minecraft".equals(BuiltInRegistries.ENTITY_TYPE.getKey(type).getNamespace())) return null;
        var made = dev.horizonlab.platform121.mixin.EntityRenderersAccess.horizon$providers().get(type);
        try {
            return made == null ? null : made.create(entityContext);
        } catch (RuntimeException | LinkageError e) {
            BROKEN.add(type);
            System.out.println("Render121: vanilla's renderer of " + type + " can't be made: " + e);
            return null;
        }
    }

    /** Each mod entity of a level drawn into a Capture, with its id. */
    private static void drawEntities(Level level, java.util.function.ObjIntConsumer<Capture> sink) {
        drawEntities(level, e -> false, sink);
    }

    /** How a creature was last told, and when it was drawn. */
    private record Looked(long at) {}

    private static final Map<net.minecraft.world.entity.Entity, Looked> LOOKED = new java.util.WeakHashMap<>();

    /**
     * How many ticks a creature's look stands: one that is near and looked at moves every tick; farther off, or behind
     * everyone, it is drawn now and then. (Where it stands is told each tick either way.)
     */
    private static int stands(Level level, net.minecraft.world.entity.Entity entity) {
        var box = entity.getBoundingBox();
        // A contraption turns as one, and is seen where its middle isn't.
        if (Math.max(box.getXsize(), box.getZsize()) > 3) return 1;
        double far = Double.MAX_VALUE;
        boolean seen = false;
        for (var player : Mirror121.present(level)) {
            var to = entity.position().subtract(player.getEyePosition());
            double away = to.length();
            far = Math.min(far, away);
            seen |= away < 6 || to.dot(player.getLookAngle()) > 0.3 * away;
        }
        return !seen ? 20 : far < 24 ? 1 : far < 64 ? 2 : 5;
    }

    /** As the one above, those `skip` says yes to left out. */
    private static void drawEntities(Level level, java.util.function.Predicate<net.minecraft.world.entity.Entity> skip,
            java.util.function.ObjIntConsumer<Capture> sink) {
        setUp();
        hollowGui();
        createClock(level);
        for (var entity : Entities121.of(level).getAll()) {
            if (entity.isRemoved() || BROKEN.contains(entity.getType()) || skip.test(entity)) continue;
            @SuppressWarnings("unchecked")
            var renderer = (net.minecraft.client.renderer.entity.EntityRenderer<net.minecraft.world.entity.Entity>)
                    entityRenderers.computeIfAbsent(entity.getType(), Render121::vanilla);
            if (renderer == null) continue;
            Capture capture = new Capture(true);
            var shown = ClientEntities121.drawn(entity);
            try {
                looksAt(shown);
                var pose = new PoseStack();
                // Told relative to where the server's stands.
                if (shown != entity) pose.translate(shown.getX() - entity.getX(), shown.getY() - entity.getY(), shown.getZ() - entity.getZ());
                renderer.render(shown, shown.getYRot(), 1.0f, pose, capture, 0xF000F0);
            } catch (RuntimeException | LinkageError e) {
                String type = String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
                if (capture.meshes.isEmpty()) BROKEN.add(entity.getType());
                if (FAILED.add(type)) {
                    System.out.println("Render121: a " + type + " didn't draw: " + e);
                    for (StackTraceElement at : e.getStackTrace()) {
                        System.out.println("    at " + at);
                        if (at.getClassName().startsWith("dev.horizonlab")) break;
                    }
                }
            }
            boolean something = false;
            for (Mesh mesh : capture.meshes.values()) something |= mesh.size > 0 || mesh.open;
            ClientEntities121.drew(entity, something);
            if (DUMP && level.getGameTime() % 100 == 0) {
                int corners = 0;
                for (Mesh mesh : capture.meshes.values()) corners += mesh.size / 9;
                System.out.println("Render121: drew " + BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()) + " " + entity.getId() + " at "
                        + entity.blockPosition().toShortString() + (shown == entity ? "" : " (its copy)") + ": " + corners + " corners in " + capture.meshes.keySet());
            }
            sink.accept(capture, entity.getId());
        }
    }

    /** A number as JSON, to four decimals. */
    static void number(StringBuilder out, double value) {
        long r = Math.round(value * 10000.0);
        if (r < 0) {
            out.append('-');
            r = -r;
        }
        out.append(r / 10000);
        long frac = r % 10000;
        if (frac == 0) return;
        out.append('.');
        int left = (int) frac;
        for (int unit = 1000; left != 0; unit /= 10) {
            out.append((char) ('0' + left / unit));
            left %= unit;
        }
    }

    /** The texture a render type draws with, by its name; null for none. */
    static String texture(RenderType type) {
        String known = TEXTURES.get(type);
        if (known == null) {
            Matcher m = TEXTURE.matcher(type.toString());
            known = m.find() ? m.group(1) : "";
            TEXTURES.put(type, known);
        }
        return known.isEmpty() ? null : known;
    }

    /**
     * After a mesh's texture: its quads are seen from the front alone, as the game's face culling has them. Models lay the
     * inside of a thin wall in the very place of its outside (the flames in Create's blaze burner), and both drawn fight.
     */
    private static final String FRONT = "#";
    /** The same, told to Horizon: a bit of the mesh's overlay that no overlay has (`mobs.rs`, `FRONT_ONLY`). */
    private static final int FRONT_ONLY = 1 << 30;
    private static final Map<RenderType, Boolean> CULLS = new java.util.WeakHashMap<>();

    /** Whether a render type draws only the quads turned to the eye. */
    private static boolean culls(RenderType type) {
        return CULLS.computeIfAbsent(type, t -> t.toString().contains("cull[true]"));
    }

    private static String plain(String key) {
        return key.endsWith(FRONT) ? key.substring(0, key.length() - FRONT.length()) : key;
    }

    private static int told(String key, Mesh mesh) {
        return key.endsWith(FRONT) ? mesh.overlay | FRONT_ONLY : mesh.overlay;
    }

    /** By render type, "" for none: asked at every buffer a renderer takes. */
    private static final Map<RenderType, String> TEXTURES = new java.util.WeakHashMap<>();

    /** The buffers a renderer writes into: one mesh a texture. */
    static final class Capture implements MultiBufferSource {
        final Map<String, Mesh> meshes = new LinkedHashMap<>();
        /** Whether what a render type draws from the front alone is kept apart ({@link #FRONT}): for what stands in the world. */
        private final boolean sides;

        Capture() {
            this(false);
        }

        Capture(boolean sides) {
            this.sides = sides;
        }

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            String texture = texture(type);
            if (texture == null) texture = "minecraft:textures/misc/white.png";
            return meshes.computeIfAbsent(sides && culls(type) ? texture + FRONT : texture, t -> new Mesh());
        }

        /** The mesh of a texture, by its name. */
        Mesh mesh(String texture) {
            return meshes.computeIfAbsent(texture, t -> new Mesh());
        }

        JsonArray meshes() {
            return com.google.gson.JsonParser.parseString(text()).getAsJsonArray();
        }

        /** The same as text. */
        String text() {
            StringBuilder out = new StringBuilder();
            meshes(out);
            return out.toString();
        }

        /** Its meshes, binary (Render120.renderBinary's format). */
        void bin(Bin out) {
            Map<String, Mesh> split = split();
            int count = 0;
            for (Mesh mesh : split.values()) if (mesh.size != 0) count++;
            out.u16(count);
            for (var e : split.entrySet()) {
                Mesh mesh = e.getValue();
                if (mesh.size == 0) continue;
                out.str(plain(e.getKey()));
                out.i32(told(e.getKey(), mesh));
                out.i32(mesh.size / 9);
                // Quantized (docs/bridge-performance.md S4): places and UVs as 16-bit steps of the mesh's own largest
                // (a 2-block mob: steps of 1/16000 block), normals as bytes. 18 bytes a vertex, not 36.
                double place = 0, uv = 0;
                for (int i = 0; i < mesh.size; i += 9) {
                    place = Math.max(place, Math.max(Math.abs(mesh.v[i]), Math.max(Math.abs(mesh.v[i + 1]), Math.abs(mesh.v[i + 2]))));
                    uv = Math.max(uv, Math.max(Math.abs(mesh.v[i + 3]), Math.abs(mesh.v[i + 4])));
                }
                float placeStep = place > 0 ? (float) (place / 32767.0) : 1f;
                float uvStep = uv > 0 ? (float) (uv / 32767.0) : 1f;
                out.f32(placeStep);
                out.f32(uvStep);
                for (int i = 0; i < mesh.size; i += 9) {
                    for (int k = 0; k < 3; k++) out.i16((int) Math.round(mesh.v[i + k] / placeStep));
                    for (int k = 3; k < 5; k++) out.i16((int) Math.round(mesh.v[i + k] / uvStep));
                    for (int k = 5; k < 8; k++) out.i8((int) Math.round(Math.max(-1.0, Math.min(1.0, mesh.v[i + k])) * 127.0));
                    out.i8(0);
                    out.i32((int) (long) mesh.v[i + 8]);
                }
            }
        }

        void meshes(StringBuilder out) {
            meshes(out, split());
        }

        Map<String, Mesh> split() {
            // Quads written on an atlas (a block drawn in a renderer) go each to its own sprite's
            // mesh: the stand-in sprites are slots of U (Sprites121), so a quad's U says which.
            Map<String, Mesh> split = new LinkedHashMap<>();
            for (var e : meshes.entrySet()) {
                e.getValue().close();
                if (!e.getKey().contains(":textures/atlas/")) {
                    split.merge(e.getKey(), e.getValue(), (a, b) -> a);
                    continue;
                }
                Mesh from = e.getValue();
                String front = e.getKey().endsWith(FRONT) ? FRONT : "";
                for (int q = 0; q + 36 <= from.size; q += 36) {
                    double us = 0, vs = 0;
                    for (int c = 0; c < 4; c++) {
                        us += from.v[q + c * 9 + 3];
                        vs += from.v[q + c * 9 + 4];
                    }
                    // A quad of a model baked on the runtime's real atlas (NeoForge's client bakes
                    // its own): its sprite, and the UVs made the sprite's own.
                    // Vertices written one by one on the real atlas (Create's buffered parts), or
                    // moved to another sprite (a scrolling flame): the sprite they lie in.
                    var on = Models121.spriteOf(from.sprites.get(q / 36), us / 4, vs / 4);
                    if (on != null) {
                        var name = on.contents().name();
                        String texture = name.getNamespace() + ":textures/" + name.getPath() + ".png" + front;
                        Mesh mesh = split.computeIfAbsent(texture, t -> new Mesh());
                        mesh.overlay = from.overlay;
                        float du = on.getU1() - on.getU0(), dv = on.getV1() - on.getV0();
                        for (int i = 0; i < 36; i++) {
                            double x = from.v[q + i];
                            if (i % 9 == 3) x = (x - on.getU0()) / du;
                            else if (i % 9 == 4) x = (x - on.getV0()) / dv;
                            mesh.add(x);
                        }
                        continue;
                    }
                    int slot = (int) Math.floor(us / 4);
                    var sprite = Sprites121.slot(slot);
                    if (sprite == null) continue;
                    String texture = sprite.getNamespace() + ":textures/" + sprite.getPath() + ".png" + front;
                    Mesh mesh = split.computeIfAbsent(texture, t -> new Mesh());
                    mesh.overlay = from.overlay;
                    for (int i = 0; i < 36; i++) mesh.add(i % 9 == 3 ? from.v[q + i] - slot : from.v[q + i]);
                }
            }
            return split;
        }

        private static void meshes(StringBuilder out, Map<String, Mesh> split) {
            out.append('[');
            boolean first = true;
            for (var e : split.entrySet()) {
                Mesh mesh = e.getValue();
                if (mesh.size == 0) continue;
                if (!first) out.append(',');
                first = false;
                out.append("{\"tex\":\"").append(plain(e.getKey())).append("\",\"o\":").append(told(e.getKey(), mesh)).append(",\"v\":[");
                for (int i = 0; i < mesh.size; i++) {
                    if (i > 0) out.append(',');
                    // The ninth of each vertex is its colour, a whole number.
                    if (i % 9 == 8) out.append((long) mesh.v[i]);
                    else number(out, mesh.v[i]);
                }
                out.append("]}");
            }
            out.append(']');
        }
    }

    /** A growing little-endian byte buffer ({@link #renderEntitiesBinary}). */
    static final class Bin {
        private java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(1 << 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);

        private void room(int n) {
            if (buf.remaining() >= n) return;
            var bigger = java.nio.ByteBuffer.allocate(Math.max(buf.capacity() * 2, buf.position() + n))
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.flip();
            bigger.put(buf);
            buf = bigger;
        }

        void i32(int v) { room(4); buf.putInt(v); }
        void f32(float v) { room(4); buf.putFloat(v); }
        void u16(int v) { room(2); buf.putShort((short) v); }
        void i16(int v) { room(2); buf.putShort((short) Math.max(-32767, Math.min(32767, v))); }
        void i8(int v) { room(1); buf.put((byte) v); }

        void str(String s) {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            u16(b.length);
            room(b.length);
            buf.put(b);
        }

        int reserve() { i32(0); return buf.position(); }

        void patch(int at) { buf.putInt(at - 4, buf.position() - at); }

        byte[] bytes() { return java.util.Arrays.copyOf(buf.array(), buf.position()); }
    }

    /** One texture's vertices, as written: a vertex ends when the next begins. */
    static final class Mesh implements VertexConsumer {
        double[] v = new double[9 * 64];
        int size;
        boolean open;

        void add(double value) {
            if (size == v.length) v = java.util.Arrays.copyOf(v, size * 2);
            v[size++] = value;
        }

        float x, y, z, u, vv, nx, ny, nz;
        int color = -1;
        /** None until written: a block's or a fluid's vertices carry no overlay, and 0 is the hurt flash's red. */
        int overlay = net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY;
        /** The sprites of the quads written whole (putBulkData), by quad. */
        final Map<Integer, net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites = new java.util.HashMap<>();

        @Override
        public void putBulkData(com.mojang.blaze3d.vertex.PoseStack.Pose pose, net.minecraft.client.renderer.block.model.BakedQuad quad,
                float[] brightness, float red, float green, float blue, float alpha, int[] lightmap, int overlay, boolean readAlpha) {
            close();
            int at = size;
            VertexConsumer.super.putBulkData(pose, quad, brightness, red, green, blue, alpha, lightmap, overlay, readAlpha);
            close();
            if (size - at == 36 && at % 36 == 0) sprites.put(at / 36, quad.getSprite());
        }

        void close() {
            if (!open) return;
            add(x); add(y); add(z); add(u); add(vv);
            add(nx); add(ny); add(nz);
            add(Integer.toUnsignedLong(color));
            color = -1;
            open = false;
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            close();
            this.x = x; this.y = y; this.z = z;
            open = true;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { color = a << 24 | r << 16 | g << 8 | b; return this; }
        @Override public VertexConsumer setUv(float u, float v) { this.u = u; this.vv = v; return this; }
        /** The overlay texture is 16 by 16: past it (a light given in its place) is no overlay. */
        @Override public VertexConsumer setUv1(int u, int v) {
            overlay = u < 0 || u > 15 || v < 0 || v > 15 ? net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY : v << 16 | u;
            return this;
        }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { nx = x; ny = y; nz = z; return this; }
    }

    /**
     * The game's level renderer has a view that holds everything: a renderer asks it what is worth
     * drawing (Create, each item on a belt), and Horizon decides that itself.
     */
    private static void seesAll(net.minecraft.client.Minecraft client) {
        var type = net.minecraft.client.renderer.LevelRenderer.class;
        if (client.levelRenderer == null) {
            Client121.put(client, net.minecraft.client.Minecraft.class, type, Mirror121.make(type));
        }
        for (var field : type.getDeclaredFields()) {
            if (field.getType() != net.minecraft.client.renderer.culling.Frustum.class) continue;
            var all = new net.minecraft.client.renderer.culling.Frustum(new org.joml.Matrix4f(),
                    new org.joml.Matrix4f().ortho(-6e7f, 6e7f, -6e7f, 6e7f, -6e7f, 6e7f));
            all.prepare(0, 0, 0);
            Mirror121.unsafe().putObject(client.levelRenderer, Mirror121.unsafe().objectFieldOffset(field), all);
        }
    }
}
