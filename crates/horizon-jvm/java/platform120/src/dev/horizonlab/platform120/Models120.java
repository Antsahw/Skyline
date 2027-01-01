package dev.horizonlab.platform120;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/**
 * The 1.20.1 mods' blocks whose look is their code (phase 7): a model a mod makes per position
 * (LibMultipart's container, whose parts are in its block entity: Wired Redstone's cables), which
 * Horizon can't draw from data.
 *
 * <p>The client's block models are baked as the client bakes them (ModelManager's loaders over
 * vanilla's and the mods' resource packs, Fabric's model loading hooked into ModelBakery as in a
 * real client), with stand-in sprites (Sprites120: each its own slot of UVs). A mod's state whose
 * model is a Fabric model that isn't a plain vanilla one is drawn by code. Such a block is
 * rendered at its position with Indigo's own block renderer, its world the mirror level
 * (Horizon's blocks and block entities), into a consumer that keeps the quads: positions in the
 * block, the sprite and the UVs in it (from the slot), the colour (the mod's tint included).
 */
final class Models120 {
    private Models120() {}

    private static Map<BlockState, BakedModel> models;
    private static List<BlockState> drawnByCode;

    /** Every state's baked client model (vanilla's and the mods'), baking them first. */
    private static Map<ResourceLocation, BakedModel> topLevel;

    /** Every model baked, by location: the items' too (`ns:item#inventory`). */
    static synchronized Map<ResourceLocation, BakedModel> topLevel() {
        bake();
        return topLevel;
    }

    static synchronized Map<BlockState, BakedModel> baked() {
        bake();
        return models;
    }

    /** The models a multipart or weighted one of the game is made of, for `state`; none for any other. */
    static java.util.List<BakedModel> parts(BakedModel model, BlockState state) {
        if (!(model instanceof net.minecraft.client.resources.model.MultiPartBakedModel)
                && !(model instanceof net.minecraft.client.resources.model.WeightedBakedModel)) return java.util.List.of();
        var out = new java.util.ArrayList<BakedModel>();
        try {
            for (var field : model.getClass().getDeclaredFields()) {
                if (field.getType() != java.util.List.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                for (Object part : (java.util.List<?>) field.get(model)) {
                    if (part instanceof org.apache.commons.lang3.tuple.Pair<?, ?> pair && pair.getRight() instanceof BakedModel m) {
                        @SuppressWarnings("unchecked")
                        var when = (java.util.function.Predicate<BlockState>) pair.getLeft();
                        if (when.test(state)) out.add(m);
                    } else if (part instanceof net.minecraft.util.random.WeightedEntry.Wrapper<?> w && w.getData() instanceof BakedModel m) {
                        out.add(m);
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            return java.util.List.of();
        }
        return out;
    }

    /**
     * Whether a block in `state` gets a block entity: what code draws is drawn where one stands,
     * so a state without (a straight track, a sliding door's upper half) keeps its files' model.
     */
    static boolean makesEntity(BlockState state) {
        try {
            return state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block
                    && block.newBlockEntity(BlockPos.ZERO, state) != null;
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    /** The mods' states drawn by code, as Horizon names states. Bakes the models first. */
    static synchronized String[] drawnByCode() {
        bake();
        String[] out = new String[drawnByCode.size()];
        for (int i = 0; i < out.length; i++) out[i] = net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(drawnByCode.get(i));
        return out;
    }

    /** The client's block renderer while the models are baked, before Render120 makes the one that stays. */
    static net.minecraft.client.renderer.block.BlockRenderDispatcher early;

    private static void bake() {
        if (models != null) return;
        var started = System.nanoTime();
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.getBlockColors() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setBlockColors(
                    net.minecraft.client.color.block.BlockColors.createDefault());
        }
        // What a mod's listener makes as it loads asks OpenGL its limits (Moonlight's atlas of map markers): the whole
        // runtime ended there.
        Gl120.here();
        // A model asks the client's block renderer for its shaper as it bakes (Supplementaries' rope knot): one over a
        // model cache that is filled when the baking is done.
        var shaper = new BlockModelShaper(null);
        if (client.getBlockRenderer() == null) {
            early = new net.minecraft.client.renderer.block.BlockRenderDispatcher(shaper, null, client.getBlockColors());
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setBlockRenderer(early);
        }
        // What mods register their own textures with as the client begins (Reborn Core's atlas for its screens).
        if (client.getTextureManager() == null) {
            Allocate.put(client, net.minecraft.client.Minecraft.class, net.minecraft.client.renderer.texture.TextureManager.class,
                    Allocate.make(net.minecraft.client.renderer.texture.TextureManager.class));
        }
        Constructed120.clientBegins(client);
        MultiPackResourceManager resources = clientResources();
        // The client's own manager reads them too: a model loader opens its files through it
        // (Porting Lib's .obj models).
        if ((Object) client.getResourceManager() instanceof dev.horizonlab.platform120.mixin.ReloadableResourceManagerAccess own) {
            own.horizon$setResources(resources);
        }
        ParticleEngine120.make(client, resources);
        var executor = net.minecraft.Util.backgroundExecutor();
        Map<ResourceLocation, BlockModel> blockModels =
                dev.horizonlab.platform120.mixin.ModelManagerAccess.horizon$loadBlockModels(resources, executor).join();
        Map<ResourceLocation, List<ModelBakery.LoadedJson>> blockStates =
                dev.horizonlab.platform120.mixin.ModelManagerAccess.horizon$loadBlockStates(resources, executor).join();
        // Fabric's model loading: its plugins (LibMultipart's container model among them) are
        // prepared as a real reload prepares them, and its ModelBakery hooks read them here.
        var plugins = net.fabricmc.fabric.impl.client.model.loading.ModelLoadingPluginManager.CURRENT_PLUGINS;
        plugins.set(net.fabricmc.fabric.impl.client.model.loading.ModelLoadingPluginManager.preparePlugins(resources, executor).join());
        ModelBakery bakery;
        try {
            bakery = new ModelBakery(client.getBlockColors(), NoProfiler.INSTANCE, blockModels, blockStates);
            bakery.bakeModels((location, material) -> Sprites120.sprite(material));
        } finally {
            plugins.remove();
        }
        Map<ResourceLocation, BakedModel> baked = bakery.getBakedTopLevelModels();
        topLevel = baked;
        // The client's model manager over them: a mod's model fetches its extra parts from it
        // as it draws (Wired Redstone's gates, through Fabric's BakedModelManagerHelper).
        if (client.getModelManager() == null) {
            var manager = Allocate.make(net.minecraft.client.resources.model.ModelManager.class);
            var access = (dev.horizonlab.platform120.mixin.ModelManagerAccess) manager;
            access.horizon$setBakedRegistry(baked);
            access.horizon$setMissingModel(baked.get(ModelBakery.MISSING_MODEL_LOCATION));
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setModelManager(manager);
        }
        models = new IdentityHashMap<>();
        drawnByCode = new ArrayList<>();
        for (var block : BuiltInRegistries.BLOCK) {
            boolean mod = !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace());
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                BakedModel model = baked.get(BlockModelShaper.stateToModelLocation(state));
                if (model == null) continue;
                models.put(state, model);
                // Only a block with a block entity is asked for where it stands (Horizon draws
                // by code per block entity); any other keeps its files' model (casings).
                if (mod && state.hasBlockEntity() && model instanceof net.fabricmc.fabric.api.renderer.v1.model.FabricBakedModel fabric
                        && !fabric.isVanillaAdapter() && makesEntity(state)) {
                    drawnByCode.add(state);
                }
            }
        }
        shaper.replaceCache(models);
        Mirror120.log("the client's block models baked in " + (System.nanoTime() - started) / 1_000_000 + " ms: "
                + models.size() + " states, " + drawnByCode.size() + " of the mods' drawn by code");
        reloaded(resources);
    }

    /**
     * The mods' client reload listeners (Fabric's `ResourceManagerHelper.registerReloadListener`),
     * run once over the client's resources with the models baked, as a client's first reload ends:
     * a library that hands out extra models fills them here (Flywheel's partial models). Each by
     * itself, so one that needs a real client stops no other.
     */
    @SuppressWarnings("unchecked")
    private static void reloaded(MultiPackResourceManager resources) {
        List<net.minecraft.server.packs.resources.PreparableReloadListener> listeners;
        try {
            Class<?> helper = Class.forName("net.fabricmc.fabric.impl.resource.loader.ResourceManagerHelperImpl");
            Object instance = helper.getMethod("get", PackType.class).invoke(null, PackType.CLIENT_RESOURCES);
            var added = helper.getDeclaredField("addedListeners");
            added.setAccessible(true);
            listeners = new ArrayList<>((java.util.Set<net.minecraft.server.packs.resources.PreparableReloadListener>) added.get(instance));
        } catch (ReflectiveOperationException | RuntimeException e) {
            Mirror120.log("the mods' client reload listeners can't be listed: " + e);
            return;
        }
        var barrier = new net.minecraft.server.packs.resources.PreparableReloadListener.PreparationBarrier() {
            @Override
            public <T> java.util.concurrent.CompletableFuture<T> wait(T prepared) {
                return java.util.concurrent.CompletableFuture.completedFuture(prepared);
            }
        };
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.getLanguageManager() == null) {
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) client).horizon$setLanguageManager(
                    new net.minecraft.client.resources.language.LanguageManager("en_us"));
        }
        int ran = 0;
        for (var listener : listeners) {
            try {
                listener.reload(barrier, resources, NoProfiler.INSTANCE, NoProfiler.INSTANCE, Runnable::run, Runnable::run)
                        .get(20, java.util.concurrent.TimeUnit.SECONDS);
                ran++;
            } catch (Exception | LinkageError e) {
                Mirror120.log("the client reload listener " + listener.getName() + " failed: " + Render120.cause(e));
            }
        }
        Mirror120.log(ran + " of " + listeners.size() + " mod client reload listener(s) ran");
    }

    private static MultiPackResourceManager opened;

    /**
     * Vanilla's and the mods' client resource packs, as a client loads them: opened once (nobody closes them), through the
     * client's own resource manager, as whose loading begins mods make packs of their own (Moonlight's, for Every Compat).
     */
    static synchronized MultiPackResourceManager clientResources() {
        if (opened != null) return opened;
        List<RepositorySource> sources = new ArrayList<>();
        sources.add(new net.minecraft.client.resources.ClientPackSource(java.nio.file.Path.of("assets-index-unused")));
        RepositorySource mods = Loader120.get().modPacks(PackType.CLIENT_RESOURCES);
        if (mods != null) sources.add(mods);
        sources.addAll(AddedPacks120.client());
        PackRepository repository = new PackRepository(sources.toArray(new RepositorySource[0]));
        repository.reload();
        List<String> selected = new ArrayList<>();
        for (var pack : repository.getAvailablePacks()) {
            if (pack.isRequired() || pack.getId().equals("vanilla") || pack.getId().startsWith("fabric")
                    || pack.getDefaultPosition() == net.minecraft.server.packs.repository.Pack.Position.TOP) {
                selected.add(pack.getId());
            }
        }
        // Every mod's own pack (Fabric names them by mod id), beside vanilla's.
        for (var pack : repository.getAvailablePacks()) {
            if (!selected.contains(pack.getId()) && !pack.getId().equals("programmer_art") && !pack.getId().equals("high_contrast")) {
                selected.add(pack.getId());
            }
        }
        repository.setSelected(selected);
        var packs = repository.openAllSelected();
        opened = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs);
        try {
            // All of it here: a mod's listener on another thread may ask for a sprite, whose maker may be what waits here.
            Gl120.here();
            java.util.concurrent.Executor executor = Runnable::run;
            new net.minecraft.server.packs.resources.ReloadableResourceManager(PackType.CLIENT_RESOURCES).createReload(executor, executor,
                    java.util.concurrent.CompletableFuture.completedFuture(net.minecraft.util.Unit.INSTANCE), packs).done().join();
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("a mod's listener failed as the client's resources were first loaded (each runs again by itself): " + e);
        }
        return opened;
    }

    /**
     * The quads of the block at `pos` of a mirror level, as its model draws it there: for each
     * quad its sprite, and per corner x, y, z (in the block), u, v (in the sprite, 0..1) and the
     * colour (ARGB). Empty when its model isn't one drawn by code.
     */
    static Object[] render(Level level, BlockPos pos) {
        bake();
        BlockState state = level.getBlockState(pos);
        BakedModel model = models.get(state);
        Capture capture = new Capture();
        if (model != null) {
            freshModelKeys(level.getBlockEntity(pos));
            var context = new net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderContext();
            var options = net.minecraft.client.Minecraft.getInstance().options;
            // Horizon lights and shades the quads itself: they come without ambient occlusion.
            Boolean ao = options == null ? null : options.ambientOcclusion().get();
            if (options != null) options.ambientOcclusion().set(false);
            try {
                context.render(new AttachedView120(level), model, state, pos, new PoseStack(), capture, false,
                        RandomSource.create(), state.getSeed(pos), net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
            } catch (RuntimeException | LinkageError e) {
                // A crash report wraps the mod's own failure: say that, and where it was.
                Throwable cause = e;
                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                var at = cause.getStackTrace().length > 0 ? " at " + cause.getStackTrace()[0] : "";
                Mirror120.log("the block at " + pos.toShortString() + " (" + state + ") didn't draw: " + cause + at);
            } finally {
                if (options != null && ao != null) options.ambientOcclusion().set(ao);
            }
        }
        return capture.answer();
    }

    /**
     * LibMultipart's container keeps its parts' model keys (what its model draws) and makes them
     * again only in a client world, when the server tells it to redraw. The mirror is the server
     * side, so the keys stayed what they were when the block loaded: a Wired Redstone cable drew
     * no arm after it linked to its neighbour. They are made again from the parts, as the client's
     * redraw makes them, before the block is drawn. (LibMultipart's own names, not Minecraft's.)
     */
    private static void freshModelKeys(BlockEntity entity) {
        if (entity == null || !"alexiil.mc.lib.multipart.impl.MultipartBlockEntity".equals(entity.getClass().getName())) return;
        try {
            var containerField = entity.getClass().getDeclaredField("container");
            containerField.setAccessible(true);
            Object container = containerField.get(entity);
            var parts = (List<?>) container.getClass().getField("parts").get(container);
            var keys = com.google.common.collect.ImmutableList.builder();
            for (Object holder : parts) {
                Object part = holder.getClass().getField("part").get(holder);
                Object key = part.getClass().getMethod("getModelKey").invoke(part);
                if (key != null) keys.add(key);
            }
            var keysField = container.getClass().getDeclaredField("partModelKeys");
            keysField.setAccessible(true);
            keysField.set(container, keys.build());
        } catch (ReflectiveOperationException | RuntimeException e) {
            Mirror120.log("LibMultipart's model keys can't be made again: " + e);
        }
    }

    /** The world a block draws in: the mirror level's blocks, full light, no shading of its own. */
    static class View implements BlockAndTintGetter {
        private final Level level;

        View(Level level) {
            this.level = level;
        }

        @Override public float getShade(Direction side, boolean shade) { return 1.0f; }
        @Override public LevelLightEngine getLightEngine() { return null; }
        @Override public int getBrightness(LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int dark) { return 15; }
        @Override public boolean canSeeSky(BlockPos pos) { return true; }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            return resolver.getColor(level.getBiome(pos).value(), pos.getX(), pos.getZ());
        }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return level.getBlockEntity(pos); }
        @Override public BlockState getBlockState(BlockPos pos) { return level.getBlockState(pos); }
        @Override public FluidState getFluidState(BlockPos pos) { return level.getFluidState(pos); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
    }

    /** Keeps what is drawn: four corners a quad. */
    private static final class Capture implements VertexConsumer {
        final List<Double> corners = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
        double x, y, z;
        float u, v;
        int color = -1;
        boolean fixed;
        int fixedColor = -1;

        @Override public VertexConsumer vertex(double x, double y, double z) { this.x = x; this.y = y; this.z = z; return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { color = a << 24 | r << 16 | g << 8 | b; return this; }
        @Override public VertexConsumer uv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public void defaultColor(int r, int g, int b, int a) { fixed = true; fixedColor = a << 24 | r << 16 | g << 8 | b; }
        @Override public void unsetDefaultColor() { fixed = false; }

        @Override public void endVertex() {
            corners.add(x);
            corners.add(y);
            corners.add(z);
            corners.add((double) u);
            corners.add((double) v);
            colors.add(fixed ? fixedColor : color);
            color = -1;
        }

        /** {sprites (one a quad), corners (x y z u v, four a quad), colours (one a corner)}. */
        Object[] answer() {
            int quads = colors.size() / 4;
            String[] sprites = new String[quads];
            double[] flat = new double[quads * 20];
            int[] argb = new int[quads * 4];
            for (int q = 0; q < quads; q++) {
                double us = 0;
                for (int c = 0; c < 4; c++) us += corners.get((q * 4 + c) * 5 + 3);
                int slot = (int) Math.floor(us / 4);
                ResourceLocation sprite = Sprites120.slot(slot);
                sprites[q] = sprite == null ? "minecraft:missingno" : sprite.toString();
                for (int c = 0; c < 4; c++) {
                    int at = (q * 4 + c) * 5;
                    flat[q * 20 + c * 5] = corners.get(at);
                    flat[q * 20 + c * 5 + 1] = corners.get(at + 1);
                    flat[q * 20 + c * 5 + 2] = corners.get(at + 2);
                    flat[q * 20 + c * 5 + 3] = corners.get(at + 3) - slot;
                    flat[q * 20 + c * 5 + 4] = corners.get(at + 4);
                    argb[q * 4 + c] = colors.get(q * 4 + c);
                }
            }
            return new Object[] {sprites, flat, argb};
        }
    }
}
