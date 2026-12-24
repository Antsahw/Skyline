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
    private static net.minecraft.client.renderer.entity.ItemRenderer items;
    private static Map<net.minecraft.world.entity.EntityType<?>,
            net.minecraft.client.renderer.entity.EntityRenderer<?>> entityRenderers;
    private static final Set<net.minecraft.world.entity.EntityType<?>> BROKEN = new HashSet<>();
    private static final Set<String> FAILED = new HashSet<>();
    /** A texture's name in a render type's description: `ns:textures/....png`. */
    private static final Pattern TEXTURE = Pattern.compile("([a-z0-9_.-]+:[a-z0-9_./-]+\\.png)");

    private static synchronized void setUp() {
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
        items = holder[0];
        var context = new net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context(
                blockDispatcher, blocks, holder[0], dispatcher, models, client.font);
        var entityContext = new net.minecraft.client.renderer.entity.EntityRendererProvider.Context(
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
        System.out.println("Render121: " + entityRenderers.size() + " mod entity renderer(s) made");
        blockRenderers = new HashMap<>();
        for (var entry : dev.horizonlab.platform121.mixin.BlockEntityRenderersAccess.horizon$providers().entrySet()) {
            var id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entry.getKey());
            if (id == null || "minecraft".equals(id.getNamespace())) continue;
            try {
                blockRenderers.put(entry.getKey(), entry.getValue().create(context));
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Render121: the renderer of " + id + " can't be made: " + e);
            }
        }
        System.out.println("Render121: " + blockRenderers.size() + " mod block entity renderer(s) made");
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
     * The mods' items whose model is their code (a model with parent `builtin/entity`), each drawn
     * once by its own renderer with no display transform: JSON {item: [{"tex", "o", "v"}...]},
     * positions in the model's block units. The textures drawn with are written into `dir`
     * (`ns/path.png`) from the client's resources.
     */
    static String drawItems(java.nio.file.Path dir) {
        setUp();
        // An item drawn by code may look at the client's player (Create's linked controller and
        // worldshaper, by the hand that holds them): a stand-in with a player's empty hands.
        var mc = net.minecraft.client.Minecraft.getInstance();
        var hadPlayer = mc.player;
        if (mc.player == null) {
            try {
                var level = Mirror121.level("minecraft:overworld");
                mc.player = Mirror121.clientPlayerLike(
                        Mirror121.player("00000000-0000-0000-0000-000000000000", "Horizon", level), null);
            } catch (RuntimeException | LinkageError e) {
                // drawn without one
            }
        }
        try {
            return drawItemsWithPlayer(dir);
        } finally {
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
            try {
                model = items.getItemModelShaper().getItemModel(stack);
            } catch (RuntimeException | LinkageError e) {
                continue;
            }
            if (model == null || !model.isCustomRenderer()) continue;
            custom++;
            Capture capture = new Capture();
            try {
                items.render(stack, net.minecraft.world.item.ItemDisplayContext.NONE, false, new PoseStack(), capture,
                        0xF000F0, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, model);
            } catch (RuntimeException | LinkageError e) {
                if (FAILED.add(id.toString())) {
                    System.out.println("Render121: the item " + id + " didn't draw: " + e);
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
    private static void hollowGui() {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft == null || minecraft.gui != null) return;
        var gui = Mirror121.make(net.minecraft.client.gui.Gui.class);
        var overlay = Mirror121.make(net.minecraft.client.gui.components.DebugScreenOverlay.class);
        var unsafe = Mirror121.unsafe();
        for (var field : net.minecraft.client.gui.Gui.class.getDeclaredFields()) {
            if (field.getType() == overlay.getClass()) unsafe.putObject(gui, unsafe.objectFieldOffset(field), overlay);
        }
        for (var field : net.minecraft.client.Minecraft.class.getDeclaredFields()) {
            if (field.getType() == net.minecraft.client.gui.Gui.class) {
                unsafe.putObject(minecraft, unsafe.objectFieldOffset(field), gui);
            }
        }
    }

    /** A block entity as last drawn. */
    private static final class Drawn {
        net.minecraft.world.level.block.state.BlockState state;
        int data;
        String json = "";
        /** Some of it changes by itself (a belt's scrolling): drawn again when there is time. */
        boolean live;
        long at;
        /** Until then it is drawn every time: something about it just changed, so it may be moving. */
        long hotUntil;
    }

    private static final Map<String, Drawn> DRAWN = new HashMap<>();
    /** How long one call draws before the rest wait for the next. */
    private static final long DRAW_NANOS = 25_000_000L;
    /**
     * What didn't change is drawn again this often anyway (in ticks): much of what a renderer
     * draws isn't in the saved data (a door's slide, a press's stroke).
     */
    private static final long REDRAW_EVERY = 10;
    /** Set by a draw: some quads were neither still nor turning. */
    private static boolean drewLive;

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
        for (int i = 0; i + 2 < positions.length; i += 3) {
            var pos = new net.minecraft.core.BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            var entity = level.getBlockEntity(pos);
            if (entity == null || !blockRenderers.containsKey(entity.getType())) continue;
            String key = pos.getX() + "," + pos.getY() + "," + pos.getZ();
            Drawn drawn = DRAWN.computeIfAbsent(dimension + " " + key, k -> new Drawn());
            int data;
            try {
                data = entity.saveWithoutMetadata(level.registryAccess()).hashCode();
            } catch (RuntimeException | LinkageError e) {
                data = (int) now;
            }
            keys.add(key);
            all.add(drawn);
            if (drawn.state != entity.getBlockState() || drawn.data != data) drawn.hotUntil = now + 40;
            if (drawn.live || now < drawn.hotUntil || now - drawn.at >= REDRAW_EVERY || now < drawn.at) {
                due.add(new Due(drawn, entity, data));
            }
        }
        // Never drawn and changed ones before those only due again.
        due.sort(java.util.Comparator.comparingLong(d -> d.drawn.data != d.data ? -2L : now < d.drawn.hotUntil ? -1L : d.drawn.at));
        long start = System.nanoTime();
        for (Due d : due) {
            if (System.nanoTime() - start > DRAW_NANOS) break;
            @SuppressWarnings("unchecked")
            var renderer = (net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity>)
                    blockRenderers.get(d.entity.getType());
            drewLive = false;
            String json = blockMeshes(level, renderer, d.entity);
            String before = d.drawn.json;
            d.drawn.json = json == null || json.equals("[]") ? "" : json;
            if (!before.isEmpty() && !before.equals(d.drawn.json)) d.drawn.hotUntil = Math.max(d.drawn.hotUntil, now + 10);
            d.drawn.live = drewLive;
            d.drawn.state = d.entity.getBlockState();
            d.drawn.data = d.data;
            d.drawn.at = now;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (!all.get(i).json.isEmpty()) out.append(keys.get(i)).append('\t').append(all.get(i).json).append('\n');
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
            net.minecraft.world.level.block.entity.BlockEntity entity) {
        if (createTicks == null) {
            Capture now = draw(renderer, entity);
            return now == null ? null : now.meshes().toString();
        }
        try {
            createTicks.setInt(null, 0);
            Capture at0 = draw(renderer, entity);
            createTicks.setInt(null, 1);
            Capture at1 = draw(renderer, entity);
            createClock(level);
            if (at0 == null || at1 == null) return null;
            var first = at0.split();
            var second = at1.split();
            float partial = Screens121.minecraft().getTimer().getGameTimeDeltaPartialTick(false);
            Map<String, Mesh> still = new LinkedHashMap<>();
            Map<String, Mesh> turning = new LinkedHashMap<>();
            Map<String, double[]> spins = new HashMap<>();
            Map<String, Mesh> live = null;
            for (var e : first.entrySet()) {
                Mesh a = e.getValue(), b = second.get(e.getKey());
                // A part shown or hidden between the two: all of it as it is now.
                if (b == null || b.size != a.size || a.size % 36 != 0) return now(renderer, entity);
                for (int q = 0; q < a.size; q += 36) {
                    double[] spin = spin(a.v, b.v, q);
                    if (spin == null) {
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
                        append(still, e.getKey(), a, q);
                    } else {
                        String key = e.getKey() + "\n" + (int) spin[0] + "\n" + spin[1];
                        spins.put(key, spin);
                        Mesh to = append(turning, key, a, q);
                        // As at time 0, not at this partial tick.
                        turn(to.v, to.size - 36, (int) spin[0], -spin[1] * partial);
                    }
                }
            }
            StringBuilder json = new StringBuilder("[");
            for (var e : still.entrySet()) entry(json, e.getKey(), e.getValue(), null);
            for (var e : turning.entrySet()) {
                entry(json, e.getKey().substring(0, e.getKey().indexOf('\n')), e.getValue(), spins.get(e.getKey()));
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
        return now == null ? null : now.meshes().toString();
    }

    private static Capture draw(
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<net.minecraft.world.level.block.entity.BlockEntity> renderer,
            net.minecraft.world.level.block.entity.BlockEntity entity) {
        Capture capture = new Capture();
        try {
            renderer.render(entity, 1.0f, new PoseStack(), capture, 0xF000F0,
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

    private static void entry(StringBuilder out, String texture, Mesh mesh, double[] spin) {
        if (out.length() > 1) out.append(',');
        out.append("{\"tex\":\"").append(texture).append("\",\"o\":").append(mesh.overlay);
        if (spin != null) out.append(",\"r\":[").append((int) spin[0]).append(',').append(spin[1]).append(']');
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
        drawEntities(level, (capture, id) -> {
            out.i32(id);
            int at = out.reserve();
            capture.bin(out);
            out.patch(at);
        });
        return out.bytes();
    }

    /** Each mod entity of a level drawn into a Capture, with its id. */
    private static void drawEntities(Level level, java.util.function.ObjIntConsumer<Capture> sink) {
        setUp();
        hollowGui();
        createClock(level);
        for (var entity : Entities121.of(level).getAll()) {
            if (entity.isRemoved() || BROKEN.contains(entity.getType())) continue;
            @SuppressWarnings("unchecked")
            var renderer = (net.minecraft.client.renderer.entity.EntityRenderer<net.minecraft.world.entity.Entity>)
                    entityRenderers.get(entity.getType());
            if (renderer == null) continue;
            Capture capture = new Capture();
            try {
                renderer.render(entity, entity.getYRot(), 1.0f, new PoseStack(), capture, 0xF000F0);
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
        int digits = 4;
        while (frac % 10 == 0) {
            frac /= 10;
            digits--;
        }
        String f = Long.toString(frac);
        for (int i = f.length(); i < digits; i++) out.append('0');
        out.append(f);
    }

    /** The buffers a renderer writes into: one mesh a texture. */
    private static final class Capture implements MultiBufferSource {
        final Map<String, Mesh> meshes = new LinkedHashMap<>();

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            Matcher m = TEXTURE.matcher(type.toString());
            String texture = m.find() ? m.group(1) : "minecraft:textures/misc/white.png";
            return meshes.computeIfAbsent(texture, t -> new Mesh());
        }

        JsonArray meshes() {
            StringBuilder out = new StringBuilder();
            meshes(out);
            return com.google.gson.JsonParser.parseString(out.toString()).getAsJsonArray();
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
                out.str(e.getKey());
                out.i32(mesh.overlay);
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

        private Map<String, Mesh> split() {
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
                for (int q = 0; q + 36 <= from.size; q += 36) {
                    double us = 0, vs = 0;
                    for (int c = 0; c < 4; c++) {
                        us += from.v[q + c * 9 + 3];
                        vs += from.v[q + c * 9 + 4];
                    }
                    // A quad of a model baked on the runtime's real atlas (NeoForge's client bakes
                    // its own): its sprite, and the UVs made the sprite's own.
                    var on = from.sprites.get(q / 36);
                    if (on != null && Sprites121.isSlot(on)) on = null;
                    // Vertices written one by one on the real atlas (Create's buffered parts): the
                    // sprite they lie in.
                    if (on == null) on = Models121.spriteAt(us / 4, vs / 4);
                    if (on != null) {
                        var name = on.contents().name();
                        String texture = name.getNamespace() + ":textures/" + name.getPath() + ".png";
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
                    String texture = sprite.getNamespace() + ":textures/" + sprite.getPath() + ".png";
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
                out.append("{\"tex\":\"").append(e.getKey()).append("\",\"o\":").append(mesh.overlay).append(",\"v\":[");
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
    private static final class Mesh implements VertexConsumer {
        double[] v = new double[9 * 64];
        int size;
        boolean open;

        void add(double value) {
            if (size == v.length) v = java.util.Arrays.copyOf(v, size * 2);
            v[size++] = value;
        }

        float x, y, z, u, vv, nx, ny, nz;
        int color = -1;
        int overlay;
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
        @Override public VertexConsumer setUv1(int u, int v) { overlay = v << 16 | u; return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { nx = x; ny = y; nz = z; return this; }
    }
}
