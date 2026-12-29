package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;

/**
 * The 1.20.1 mods' entities as their own renderers draw them (phase 6d.2). Each mod's renderer
 * is made as the client makes it (its provider, with the client's baked model layers: Fabric's
 * registry put the mod's own layers among vanilla's), and each tick draws its entity, at the
 * origin, into a capture: what it wrote, quad by quad, with the texture of the render type it
 * wrote into. Horizon draws those quads where the entity is.
 */
final class Render120 {
    private Render120() {}

    private static Map<EntityType<?>, EntityRenderer<?>> renderers;
    /** The mods' block entity renderers, by their type. */
    private static Map<net.minecraft.world.level.block.entity.BlockEntityType<?>,
            net.minecraft.client.renderer.blockentity.BlockEntityRenderer<?>> blockRenderers;
    private static net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher blockDispatcher;
    private static net.minecraft.client.Camera camera;
    /** The client's item renderer, over its baked item models (made in setUp). */
    private static net.minecraft.client.renderer.entity.ItemRenderer items;
    private static final Set<String> FAILED = new HashSet<>();
    /** A texture's name in a render type's description: `ns:textures/....png`. */
    private static final Pattern TEXTURE = Pattern.compile("([a-z0-9_.-]+:[a-z0-9_./-]+\\.png)");

    /** A failure and what is under it (a cache's or a crash report's wrapping says nothing). */
    static String cause(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        if (root == e) return e.toString();
        var trace = root.getStackTrace();
        var at = new StringBuilder(e.getClass().getSimpleName() + ": " + root);
        for (int i = 0; i < Math.min(5, trace.length); i++) at.append(" at ").append(trace[i]);
        return at.toString();
    }

    /** The client's renderers for mods' code that asks the client for them, where it has none. */
    static void client() {
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client != null && client.getItemRenderer() == null) setUp();
    }

    /** The mods' renderers, made once (vanilla's types are Horizon's to draw). */
    static synchronized void setUp() {
        if (renderers != null) return;
        renderers = new HashMap<>();
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.getTextureManager() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setTextureManager(
                    Allocate.make(net.minecraft.client.renderer.texture.TextureManager.class));
        }
        // The renderers' font (a sign's text measured): the screens' measuring one.
        Screens120.font();
        var resources = Loader120.get().clientResources();
        var models = new net.minecraft.client.model.geom.EntityModelSet();
        models.onResourceManagerReload(resources);
        // Some renderers ask the client for them as they're made (Deeper and Darker's skull).
        if (client.getEntityModels() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setEntityModels(models);
        }
        var dispatcher = new EntityRenderDispatcher(client, null, null, null, null, client.options, models);
        dispatcher.camera = new net.minecraft.client.Camera();
        dispatcher.overrideCameraOrientation(new org.joml.Quaternionf());
        if (client.getEntityRenderDispatcher() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setEntityRenderDispatcher(dispatcher);
        }
        // The lights a level sets up before it draws: renderers that shade by themselves read them.
        com.mojang.blaze3d.systems.RenderSystem.setShaderLights(
                new org.joml.Vector3f(0.2f, 1f, -0.7f).normalize(), new org.joml.Vector3f(-0.2f, 1f, 0.7f).normalize());
        // Blocks a renderer draws (a moobloom's flowers on its back) through the client's baked
        // block models (Models120), on the stand-in sprites: split into sprites below.
        // The client's model manager, before all that ask it or the block models for it: a mod draws a model of its files
        // by asking there (AE2's crank, Moonlight for Supplementaries), and keeps the one it found as its renderer was made.
        var modelManager = client.getModelManager();
        if (modelManager == null) {
            modelManager = Allocate.make(net.minecraft.client.resources.model.ModelManager.class);
            var topLevel = Loader120.get().topLevel();
            ((dev.horizonlab.platform120.mixin.ModelManagerAccess) modelManager).horizon$setBakedRegistry(topLevel);
            ((dev.horizonlab.platform120.mixin.ModelManagerAccess) modelManager).horizon$setMissingModel(
                    topLevel.get(net.minecraft.client.resources.model.ModelBakery.MISSING_MODEL_LOCATION));
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setModelManager(modelManager);
        }
        var shaper = new net.minecraft.client.renderer.block.BlockModelShaper(modelManager);
        shaper.replaceCache(Loader120.get().baked());
        var blocks = new net.minecraft.client.renderer.block.BlockRenderDispatcher(shaper, null, client.getBlockColors());
        // Some renderers ask the client for it (Friends & Foes' flower layer), as they're made.
        if (client.getBlockRenderer() == null || client.getBlockRenderer() == Models120.early) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setBlockRenderer(blocks);
            // The fluids' sprites, water's and lava's too, are looked up as the client reloads
            // (a tank's fluid drew nothing): Fabric's handlers hang on the fluid renderer's.
            try {
                if (client.getModelManager() != null && client.getModelManager().getBlockModelShaper() == null) {
                    ((dev.horizonlab.platform120.mixin.ModelManagerAccess) client.getModelManager()).horizon$setBlockModelShaper(shaper);
                }
                blocks.onResourceManagerReload(resources);
                shaper.replaceCache(Loader120.get().baked());
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("the fluids' sprites weren't looked up: " + cause(e));
            }
        }
        var context = new EntityRendererProvider.Context(dispatcher, null, blocks,
                dispatcher.getItemInHandRenderer(), resources, models, null);
        for (var entry : dev.horizonlab.platform120.mixin.EntityRenderersAccess.horizon$providers().entrySet()) {
            var id = BuiltInRegistries.ENTITY_TYPE.getKey(entry.getKey());
            if ("minecraft".equals(id.getNamespace())) continue;
            try {
                renderers.put(entry.getKey(), entry.getValue().create(context));
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("the renderer of " + id + " can't be made: " + e);
            }
        }
        Mirror120.log(renderers.size() + " mod entity renderer(s) made");
        Loader120.get().featureRenderers(context);

        // Block entity renderers (phase 7b): a cutting board's item, a skillet's food. They draw
        // items through an ItemRenderer over the client's baked item models (Models120).
        var itemColors = net.minecraft.client.color.item.ItemColors.createDefault(client.getBlockColors());
        var holder = new net.minecraft.client.renderer.entity.ItemRenderer[1];
        blockDispatcher = new net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher(
                client.font, models, () -> blocks, () -> holder[0], () -> dispatcher);
        // What a mod's own drawing asks the client for: its block entity renderers and its buffers.
        if (client.getBlockEntityRenderDispatcher() == null) {
            Allocate.put(client, net.minecraft.client.Minecraft.class,
                    net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.class, blockDispatcher);
        }
        if (client.renderBuffers() == null) {
            var buffers = Allocate.make(net.minecraft.client.renderer.RenderBuffers.class);
            Allocate.put(buffers, net.minecraft.client.renderer.RenderBuffers.class,
                    net.minecraft.client.renderer.MultiBufferSource.BufferSource.class, Screens120.buffers());
            Allocate.put(client, net.minecraft.client.Minecraft.class, net.minecraft.client.renderer.RenderBuffers.class, buffers);
        }
        var withoutLevel = new net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer(blockDispatcher, models);
        try {
            // Fills its skull models (the reload listener it is, run once): Botania's gaia head.
            withoutLevel.onResourceManagerReload(client.getResourceManager());
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("the item renderer's own models didn't load: " + e);
        }
        holder[0] = new net.minecraft.client.renderer.entity.ItemRenderer(client, client.getTextureManager(), modelManager, itemColors, withoutLevel);
        holder[0].getItemModelShaper().rebuildCache();
        // Renderers ask the client for it as they draw (Farmer's Delight's cutting board).
        if (client.getItemRenderer() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setItemRenderer(holder[0]);
        }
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
        // Models that look at the player ask the client's game renderer for its camera as they
        // pose (Naturalist's crab): a renderer made without its constructor, with this camera.
        Hud120.renderer(client);
        var blockContext = new net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context(
                blockDispatcher, blocks, holder[0], dispatcher, models, client.font);
        blockRenderers = new HashMap<>();
        for (var entry : dev.horizonlab.platform120.mixin.BlockEntityRenderersAccess.horizon$providers().entrySet()) {
            var id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entry.getKey());
            // (Vanilla's heads and banners too: a mod's block may have one of theirs.)
            if (id == null || "minecraft".equals(id.getNamespace())
                    && entry.getKey() != net.minecraft.world.level.block.entity.BlockEntityType.SKULL
                    && entry.getKey() != net.minecraft.world.level.block.entity.BlockEntityType.BANNER) continue;
            try {
                blockRenderers.put(entry.getKey(), entry.getValue().create(blockContext));
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("the renderer of " + id + " can't be made: " + e);
            }
        }
        // In the dispatchers too: a mod drawing a machine as an item asks it there (Modern Industrialization's tanks).
        for (var known : new net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher[] {
                blockDispatcher, client.getBlockEntityRenderDispatcher()}) {
            if (known == null) continue;
            for (var field : net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.class.getDeclaredFields()) {
                if (field.getType() != Map.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    var all = new HashMap<Object, Object>();
                    if (field.get(known) instanceof Map<?, ?> had) all.putAll(had);
                    all.putAll(blockRenderers);
                    Allocate.put(known, field, all);
                } catch (ReflectiveOperationException e) {
                    Mirror120.log("the mods' block entity renderers aren't the client's: " + e);
                }
            }
        }
        seesAll(client);
        Mirror120.log(blockRenderers.size() + " mod block entity renderer(s) made");
    }

    /**
     * Create's animation clock (catnip's, which its kinetic renderers turn by) counts client
     * ticks, and the parked client has none: it is set from the level's time before drawing.
     */
    private static java.lang.reflect.Field createTicks;
    private static boolean createLooked;

    private static void createClock(Level level) {
        try {
            if (!createLooked) {
                createLooked = true;
                createTicks = Class.forName("net.createmod.catnip.animation.AnimationTickHolder", true,
                        Render120.class.getClassLoader()).getDeclaredField("ticks");
                createTicks.setAccessible(true);
            }
            if (createTicks != null) createTicks.setInt(null, (int) Math.floorMod(level.getGameTime(), 1_728_000L));
        } catch (ReflectiveOperationException e) {
            createTicks = null; // Not installed.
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
        /** Until then it is drawn every time: something about it just changed, so it may be moving. */
        long hotUntil;
    }

    private static final Map<String, Drawn> DRAWN = new HashMap<>();
    /** How many times each dimension was asked for. */
    private static final Map<String, Long> CALLS = new HashMap<>();
    /** How long one call draws before the rest wait for the next. */
    private static final long DRAW_NANOS = 25_000_000L;
    /**
     * What didn't change is drawn again this often anyway (in ticks): much of what a renderer
     * draws isn't in the saved data (a door's slide, a press's stroke).
     */
    private static final long REDRAW_EVERY = 10;
    /** What didn't change is told in full again this often (in ticks). */
    private static final long TELL_EVERY = 100;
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
        createClock(level);
        if (blockRenderers.isEmpty()) return "";
        blockDispatcher.prepare(level, camera, null);
        String dimension = level.dimension().location().toString();
        long now = level.getGameTime();
        record Due(Drawn drawn, net.minecraft.world.level.block.entity.BlockEntity entity, int data) {}
        java.util.List<Due> due = new java.util.ArrayList<>();
        java.util.List<String> keys = new java.util.ArrayList<>();
        java.util.List<Drawn> all = new java.util.ArrayList<>();
        ClientBlockEntities120.begin(level);
        for (int i = 0; i + 2 < positions.length; i += 3) {
            var pos = new net.minecraft.core.BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            var entity = level.getBlockEntity(pos);
            if (entity == null || !blockRenderers.containsKey(entity.getType())) continue;
            String key = pos.getX() + "," + pos.getY() + "," + pos.getZ();
            Drawn drawn = DRAWN.computeIfAbsent(dimension + " " + key, k -> new Drawn());
            int data;
            try {
                data = ClientBlockEntities120.data(level, entity);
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
            // The client's copy, as a client draws it; what it asks the level for are copies too.
            var shown = ClientBlockEntities120.of(d.entity, d.data);
            Mirror120.half(true);
            String json;
            try {
                json = blockMeshes(level, renderer, shown);
            } finally {
                Mirror120.half(false);
            }
            String before = d.drawn.json;
            d.drawn.json = json == null || json.equals("[]") ? "" : json;
            if (!before.isEmpty() && !before.equals(d.drawn.json)) d.drawn.hotUntil = Math.max(d.drawn.hotUntil, now + 10);
            d.drawn.live = drewLive;
            d.drawn.state = d.entity.getBlockState();
            d.drawn.data = d.data;
            d.drawn.at = now;
        }
        long call = CALLS.merge(dimension, 1L, Long::sum);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            Drawn drawn = all.get(i);
            // Out of sight since: the game forgot it.
            if (drawn.json.isEmpty() || drawn.call != call - 1) drawn.told = null;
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
            net.minecraft.world.level.block.entity.BlockEntity entity) {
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
            float partial = net.minecraft.client.Minecraft.getInstance().getFrameTime();
            Map<String, Mesh> still = new LinkedHashMap<>();
            Map<String, Mesh> turning = new LinkedHashMap<>();
            Map<String, double[]> spins = new HashMap<>();
            Map<String, Mesh> live = null;
            // Something in it moves in another way (a head that turns and bobs): what turns by its
            // own angle is part of that and shown as it is now with the rest, or it came apart.
            boolean mixed = false;
            for (var e : first.entrySet()) {
                Mesh a = e.getValue(), b = second.get(e.getKey());
                // A part shown or hidden between the two: all of it as it is now.
                if (b == null || b.size != a.size || a.size % 36 != 0) return now(renderer, entity);
                for (int q = 0; q < a.size && !mixed; q += 36) mixed = spin(a.v, b.v, q) == null;
            }
            for (var e : first.entrySet()) {
                Mesh a = e.getValue(), b = second.get(e.getKey());
                for (int q = 0; q < a.size; q += 36) {
                    double[] spin = spin(a.v, b.v, q);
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
        Capture capture = new Capture();
        try {
            renderer.render(entity, partialTick, new PoseStack(), capture, 0xF000F0,
                    net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
            return capture;
        } catch (RuntimeException | LinkageError e) {
            String type = String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()));
            if (FAILED.add(type)) {
                Mirror120.log("a " + type + " didn't draw: " + cause(e));
                for (StackTraceElement at : e.getStackTrace()) {
                    Mirror120.log("    at " + at);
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
        if (spin != null) out.append(",\"r\":[").append((int) spin[0]).append(',').append(spin[1])
                .append(spin.length > 2 ? ",1]" : "]");
        out.append(",\"v\":[");
        for (int i = 0; i < mesh.size; i++) {
            if (i > 0) out.append(',');
            if (i % 9 == 8) out.append((long) mesh.v[i]);
            else number(out, mesh.v[i]);
        }
        out.append("]}");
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
                model.getTransforms().getTransform(context).apply(left, pose);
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
        var file = Loader120.get().clientResources().getResource(id.withPath(p -> "models/item/" + p + ".json"));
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
     * The mods' items whose model is their code (a model with parent `builtin/entity`: Epic
     * Knights' shields, a mod's chest as an item), each drawn once by its own renderer (the
     * item's `BlockEntityWithoutLevelRenderer`, or what it registered with Fabric's
     * `BuiltinItemRendererRegistry`), as the item renderer draws it with no display transform:
     * JSON {item: [{"tex", "o", "v"}...]}, positions in the model's block units (0 to 1 across
     * the item's cube). The textures drawn with are written into `dir` (`ns/path.png`, their
     * resource path), from the client's resources, for Horizon to draw them as an item model.
     */
    static String drawItems(java.nio.file.Path dir) {
        Gl120.here();
        setUp();
        // An item drawn by code may look at the client's player (Create's linked controller and
        // worldshaper, by the hand that holds them): one with empty hands.
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.player == null) {
            try {
                Screens120.clientPlayer(Mirror120.nobody(Mirror120.level("minecraft:overworld")));
            } catch (RuntimeException | LinkageError e) {
                // drawn without one
            }
        }
        // And at its world: the items a crystal chest shows are some of the client's level (Iron Chests).
        var hadLevel = client.level;
        if (client.level == null) {
            try {
                client.level = Hud120.clientLevel(Mirror120.level("minecraft:overworld"));
            } catch (RuntimeException | LinkageError e) {
                // drawn without one
            }
        }
        try {
            return drawItemsThere(dir);
        } finally {
            client.level = hadLevel;
        }
    }

    private static String drawItemsThere(java.nio.file.Path dir) {
        JsonObject out = new JsonObject();
        Set<String> textures = new HashSet<>();
        JsonObject displays = new JsonObject();
        int custom = 0;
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
                        model = Loader120.get().inSlot(model);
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
                    Mirror120.log("the item " + id + " didn't draw: " + e + (e.getCause() == null ? "" : ": " + e.getCause()));
                    if (e.getCause() != null && e.getCause().getStackTrace().length > 0) Mirror120.log("    by " + e.getCause().getStackTrace()[0]);
                    for (StackTraceElement at : e.getStackTrace()) Mirror120.log("    at " + at);
                }
                continue;
            }
            JsonArray meshes = capture.meshes();
            if (meshes.isEmpty()) {
                if (FAILED.add(id.toString())) Mirror120.log("the item " + id + " drew nothing");
                continue;
            }
            for (var mesh : meshes) textures.add(mesh.getAsJsonObject().get("tex").getAsString());
            out.add(id.toString(), meshes);
            var display = display(model);
            // (How it is lit in a slot, along with it: a flat item from the front.)
            if (display.size() > 0 && !model.usesBlockLight()) display.addProperty("gui_light", "front");
            if (display.size() > 0) displays.add(id.toString(), display);
        }
        Mirror120.log(custom + " mod item(s) drawn by their code, " + out.size() + " drew something");
        if (displays.size() > 0) out.add("__display__", displays);
        if (textures.isEmpty()) return out.toString();
        {
            var resources = Loader120.get().clientResources();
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
                    Mirror120.log("the texture " + texture + " can't be written: " + e);
                }
            }
        }
        return out.toString();
    }

    /**
     * What a level's mod entities look like this tick, as JSON: {id: [{"tex", "o", "v"}...]},
     * each mesh's vertices nine numbers each (x y z relative to the entity, u v in the texture,
     * the normal, ARGB), "o" its packed overlay (the hurt flash).
     */
    static String render(Level level) {
        StringBuilder out = new StringBuilder(4096).append('{');
        boolean[] first = {true};
        draw(level, (capture, id) -> {
            if (!first[0]) out.append(',');
            first[0] = false;
            out.append('"').append(id).append("\":");
            capture.meshes(out);
        });
        return out.append('}').toString();
    }

    /**
     * What a level's mod entities look like this tick, as {@link #render} but binary (little
     * endian, read by Horizon's mobs.rs): per entity its id (i32) and its meshes' length in
     * bytes (i32), then the meshes: their count (u16), and each its texture (u16 length, UTF-8),
     * its overlay (i32), its vertex count (i32), a place's and a UV's step (f32), and per vertex
     * x y z u v (i16 steps), nx ny nz (i8), a pad byte and ARGB (u32). Nothing to format or parse.
     */
    static byte[] renderBinary(Level level) {
        Bin out = new Bin();
        draw(level, (capture, id) -> {
            out.i32(id);
            int at = out.reserve();
            capture.bin(out);
            out.patch(at);
        });
        return out.bytes();
    }

    /** Each mod entity of a level a player could see, drawn into a Capture, with its id. */
    private static void draw(Level level, java.util.function.ObjIntConsumer<Capture> sink) {
        setUp();
        // Only those a player could see: vanilla's Entity.shouldRenderAtSqrDistance (64 times
        // the box's mean edge), from the mirror's players here. Horizon draws no farther, and
        // every mob of a level, drawn each tick, was most of the game's time.
        var players = level.players();
        frame++;
        for (Entity entity : Entities120.of(level).getAll()) {
            if (entity.isRemoved()) continue;
            if (!players.isEmpty() && !seen(entity, players)) continue;
            // One far from every player is drawn every FAR_EVERY ticks, in turn by its id:
            // Horizon keeps its last look between (Mobs' "m" left out).
            if (!players.isEmpty() && (entity.getId() + frame) % FAR_EVERY != 0 && !near(entity, players)) continue;
            // A type whose renderer threw once draws nothing: it's not asked again each tick.
            if (BROKEN.contains(entity.getType())) continue;
            @SuppressWarnings("unchecked")
            EntityRenderer<Entity> renderer = (EntityRenderer<Entity>) renderers.get(entity.getType());
            if (renderer == null) continue;
            String type = null;
            if (!FAILED.isEmpty()) {
                type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
            }
            Capture capture = new Capture();
            var shown = ClientEntities120.drawn(entity);
            try {
                var pose = new PoseStack();
                // Told relative to where the server's stands.
                if (shown != entity) pose.translate(shown.getX() - entity.getX(), shown.getY() - entity.getY(), shown.getZ() - entity.getZ());
                renderer.render(shown, shown.getYRot(), 1.0f, pose, capture, 0xF000F0);
            } catch (RuntimeException | LinkageError e) {
                if (type == null) type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                if (capture.meshes.isEmpty()) BROKEN.add(entity.getType());
                if (FAILED.add(type)) {
                    Mirror120.log("a " + type + " didn't draw: " + cause(e));
                    for (StackTraceElement at : e.getStackTrace()) Mirror120.log("    at " + at);
                }
            }
            boolean something = false;
            for (Mesh mesh : capture.meshes.values()) something |= mesh.size > 0;
            ClientEntities120.drew(entity, something);
            sink.accept(capture, entity.getId());
        }
    }

    /** Draws counted (render), for the far entities' turns. */
    private static long frame;

    /** How often (in ticks) an entity far from every player is drawn. */
    private static final int FAR_EVERY = 4;

    /** Types whose renderer threw before drawing anything (not asked again). */
    private static final Set<net.minecraft.world.entity.EntityType<?>> BROKEN = new HashSet<>();

    /** Whether a player here is within 24 blocks of `entity` (drawn each tick). */
    private static boolean near(Entity entity, List<? extends net.minecraft.world.entity.player.Player> players) {
        for (var player : players) {
            if (entity.distanceToSqr(player) < 24.0 * 24.0) return true;
        }
        return false;
    }

    /** Whether a player here is near enough to see `entity` (vanilla's render distance). */
    private static boolean seen(Entity entity, List<? extends net.minecraft.world.entity.player.Player> players) {
        double range = entity.getBoundingBox().getSize() * 64.0;
        if (Double.isNaN(range)) range = 64.0;
        double range2 = range * range;
        for (var player : players) {
            if (entity.distanceToSqr(player) < range2) return true;
        }
        return false;
    }

    /** A number as JSON, to four decimals (a vertex's place, UV and normal need no more). */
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

    /** The buffers a renderer writes into: one mesh a texture. */
    /** The texture a render type draws with, by its name; null: none. */
    static String texture(RenderType type) {
        String known = TEXTURES.get(type);
        if (known == null) {
            Matcher m = TEXTURE.matcher(type.toString());
            known = m.find() ? m.group(1) : "";
            TEXTURES.put(type, known);
        }
        return known.isEmpty() ? null : known;
    }

    /** By render type, "" for none: asked at every buffer a renderer takes. */
    private static final Map<RenderType, String> TEXTURES = new java.util.WeakHashMap<>();

    static final class Capture implements MultiBufferSource {
        final Map<String, Mesh> meshes = new LinkedHashMap<>();

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            String texture = texture(type);
            if (texture == null) texture = "minecraft:textures/misc/white.png";
            return meshes.computeIfAbsent(texture, t -> new Mesh());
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

        /** Its meshes, binary ({@link Render120#renderBinary}). */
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
            Map<String, Mesh> split = split();
            meshes(out, split);
        }

        Map<String, Mesh> split() {
            // Quads written on an atlas (a block drawn on a mob) go each to its own sprite's
            // mesh: the stand-in sprites are slots of U (Sprites120), so a quad's U says which.
            Map<String, Mesh> split = new LinkedHashMap<>();
            for (var e : meshes.entrySet()) {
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
                    // On the runtime's real atlas (Forge's client bakes its own): the sprite it
                    // lies in, and the UVs made the sprite's own.
                    var on = Sprites120.realOf(from.sprites.get(q / 36), us / 4, vs / 4);
                    if (on != null) {
                        var name = on.contents().name();
                        Mesh mesh = split.computeIfAbsent(name.getNamespace() + ":textures/" + name.getPath() + ".png", t -> new Mesh());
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
                    var sprite = Sprites120.slot(slot);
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

    /** A growing little-endian byte buffer ({@link #renderBinary}). */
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

        /** Room for a length, filled by {@link #patch}. */
        int reserve() { i32(0); return buf.position(); }

        /** The bytes written since {@link #reserve}, into its room. */
        void patch(int at) { buf.putInt(at - 4, buf.position() - at); }

        byte[] bytes() { return java.util.Arrays.copyOf(buf.array(), buf.position()); }
    }

    /** One texture's vertices, as written. */
    static final class Mesh implements VertexConsumer {
        double[] v = new double[9 * 64];
        int size;

        void add(double value) {
            if (size == v.length) v = java.util.Arrays.copyOf(v, size * 2);
            v[size++] = value;
        }

        double x, y, z;
        float u, vv, nx, ny, nz;
        int color = -1;
        /** None until written: a block's or a fluid's vertices carry no overlay, and 0 is the hurt flash's red. */
        int overlay = net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY;
        boolean fixed;
        int fixedColor = -1;

        /** The sprites of the quads written whole (putBulkData), by quad. */
        final Map<Integer, net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites = new HashMap<>();

        @Override
        public void putBulkData(PoseStack.Pose pose, net.minecraft.client.renderer.block.model.BakedQuad quad,
                float[] brightness, float red, float green, float blue, int[] lightmap, int overlay, boolean readColour) {
            int at = size;
            VertexConsumer.super.putBulkData(pose, quad, brightness, red, green, blue, lightmap, overlay, readColour);
            if (size - at == 36 && at % 36 == 0) sprites.put(at / 36, quad.getSprite());
        }

        @Override public VertexConsumer vertex(double x, double y, double z) { this.x = x; this.y = y; this.z = z; return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { color = a << 24 | r << 16 | g << 8 | b; return this; }
        @Override public VertexConsumer uv(float u, float v) { this.u = u; this.vv = v; return this; }
        /** The overlay texture is 16 by 16: past it (a light given in its place) is no overlay. */
        @Override public VertexConsumer overlayCoords(int u, int v) {
            overlay = u < 0 || u > 15 || v < 0 || v > 15 ? net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY : v << 16 | u;
            return this;
        }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { nx = x; ny = y; nz = z; return this; }
        @Override public void defaultColor(int r, int g, int b, int a) { fixed = true; fixedColor = a << 24 | r << 16 | g << 8 | b; }
        @Override public void unsetDefaultColor() { fixed = false; }

        @Override public void endVertex() {
            add(x); add(y); add(z); add(u); add(vv);
            add(nx); add(ny); add(nz);
            add(Integer.toUnsignedLong(fixed ? fixedColor : color));
            color = -1;
        }
    }

    /**
     * The game's level renderer has a view that holds everything: a renderer asks it what is worth
     * drawing (Create, each item on a belt), and Horizon decides that itself.
     */
    private static void seesAll(net.minecraft.client.Minecraft client) {
        var type = net.minecraft.client.renderer.LevelRenderer.class;
        if (client.levelRenderer == null) {
            Allocate.put(client, net.minecraft.client.Minecraft.class, type, Allocate.make(type));
        }
        for (var field : type.getDeclaredFields()) {
            if (field.getType() != net.minecraft.client.renderer.culling.Frustum.class) continue;
            var all = new net.minecraft.client.renderer.culling.Frustum(new org.joml.Matrix4f(),
                    new org.joml.Matrix4f().ortho(-6e7f, 6e7f, -6e7f, 6e7f, -6e7f, 6e7f));
            all.prepare(0, 0, 0);
            Allocate.put(client.levelRenderer, field, all);
        }
    }
}
