package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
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
 * The 1.21.1 mods' blocks whose look is their code: a model a mod makes per position (a
 * Fabric {@code BakedModel} that isn't a plain vanilla one), which Horizon can't draw from data.
 *
 * <p>The client's block models are baked as the client bakes them (ModelManager's loaders over
 * Resources121's packs, Fabric's model loading plugins hooked into ModelBakery), with stand-in
 * sprites (Sprites121.bakeSprite: each its own slot of UVs). A mod's state whose model is not a
 * vanilla adapter is drawn by code: rendered at its position with Indigo's own block renderer, its
 * world the mirror level, into a consumer that keeps the quads.
 */
final class Models121 {
    private Models121() {}

    private static Map<BlockState, BakedModel> models;
    private static List<BlockState> drawnByCode;
    private static Map<ModelResourceLocation, BakedModel> topLevel;

    static synchronized Map<ModelResourceLocation, BakedModel> topLevel() {
        bake();
        return topLevel;
    }

    static synchronized Map<BlockState, BakedModel> baked() {
        bake();
        return models;
    }

    /** The mods' states drawn by code, as Horizon names states. */
    static synchronized String[] drawnByCode() {
        bake();
        String[] out = new String[drawnByCode.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(drawnByCode.get(i));
        }
        return out;
    }

    /** The real block atlas's sprites, by the 1/64 cells they cover. */
    private static Map<Integer, java.util.List<net.minecraft.client.renderer.texture.TextureAtlasSprite>> realSprites;

    /**
     * The sprite of the client's own atlas at (u, v), where the loader's client baked the models
     * (NeoForge's): null otherwise, or for a stand-in's slot coordinates.
     */
    static synchronized net.minecraft.client.renderer.texture.TextureAtlasSprite spriteAt(double u, double v) {
        if (u <= 0 || u >= 1 || v <= 0 || v >= 1 || topLevel == null || Loader121.get().bakedModels() == null) return null;
        if (realSprites == null) {
            realSprites = new java.util.HashMap<>();
            var seen = new java.util.HashSet<net.minecraft.client.renderer.texture.TextureAtlasSprite>();
            var random = net.minecraft.util.RandomSource.create(0L);
            // All of the atlas: a renderer or a connected texture draws from sprites no model names.
            for (var sprite : Loader121.get().blockSprites()) if (seen.add(sprite)) cells(sprite);
            System.out.println("Models121: " + seen.size() + " sprites in the client's block atlas");
            for (BakedModel model : topLevel.values()) {
                try {
                    for (int d = -1; d < 6; d++) {
                        var side = d < 0 ? null : net.minecraft.core.Direction.from3DDataValue(d);
                        for (var quad : model.getQuads(null, side, random)) {
                            var sprite = quad.getSprite();
                            if (Sprites121.isSlot(sprite) || !seen.add(sprite)) continue;
                            cells(sprite);
                        }
                    }
                } catch (RuntimeException | LinkageError e) {
                    // A model that needs a level to give its quads: its sprites come from others.
                }
            }
        }
        for (var sprite : realSprites.getOrDefault((int) (u * 64) * 65 + (int) (v * 64), java.util.List.of())) {
            if (u >= sprite.getU0() && u <= sprite.getU1() && v >= sprite.getV0() && v <= sprite.getV1()) return sprite;
        }
        return null;
    }

    private static void cells(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {
        for (int x = (int) (sprite.getU0() * 64); x <= (int) (sprite.getU1() * 64); x++) {
            for (int y = (int) (sprite.getV0() * 64); y <= (int) (sprite.getV1() * 64); y++) {
                realSprites.computeIfAbsent(x * 65 + y, k -> new java.util.ArrayList<>()).add(sprite);
            }
        }
    }

    /**
     * The real atlas's sprite a quad centred at (u, v) is drawn from: the one it was baked with,
     * unless its UVs were moved onto another (a connected texture keeps the plain sprite on its
     * quads); null for a stand-in slot's.
     */
    static net.minecraft.client.renderer.texture.TextureAtlasSprite spriteOf(
            net.minecraft.client.renderer.texture.TextureAtlasSprite baked, double u, double v) {
        if (baked != null && Sprites121.isSlot(baked)) return null;
        if (baked != null && u >= baked.getU0() && u <= baked.getU1() && v >= baked.getV0() && v <= baked.getV1()) return baked;
        var at = spriteAt(u, v);
        return at != null ? at : baked;
    }

    private static void bake() {
        if (models != null) return;
        var started = System.nanoTime();
        var client = Screens121.minecraft();
        var access = (dev.horizonlab.platform121.mixin.MinecraftAccess) client;
        if (client.getBlockColors() == null) access.horizon$setBlockColors(Tints121.blockColors());
        // A model asks the client's block renderer for its shaper as it bakes (Supplementaries'
        // rope knot): one over a model cache that is filled when the baking is done.
        var shaper = new BlockModelShaper(null);
        if (client.getBlockRenderer() == null) {
            access.horizon$setBlockRenderer(new net.minecraft.client.renderer.block.BlockRenderDispatcher(
                    shaper, null, client.getBlockColors()));
        }
        var resources = Resources121.manager();
        var executor = net.minecraft.Util.backgroundExecutor();
        // The loader's model hooks (Fabric's plugins, prepared as a real reload prepares them),
        // read by its ModelBakery hooks here; a loader whose client baked them already gives them.
        Map<ModelResourceLocation, BakedModel> baked = Loader121.get().bakedModels();
        if (baked == null) {
            var blockModels = dev.horizonlab.platform121.mixin.ModelManagerAccess.horizon$loadBlockModels(resources, executor).join();
            var blockStates = dev.horizonlab.platform121.mixin.ModelManagerAccess.horizon$loadBlockStates(resources, executor).join();
            ModelBakery bakery;
            try (var hooks = Loader121.get().beginBaking(resources, executor)) {
                bakery = new ModelBakery(client.getBlockColors(), net.minecraft.util.profiling.InactiveProfiler.INSTANCE,
                        blockModels, blockStates);
                bakery.bakeModels((location, material) -> Sprites121.bakeSprite(material));
            } catch (Exception e) {
                throw e instanceof RuntimeException r ? r : new IllegalStateException(e);
            }
            baked = bakery.getBakedTopLevelModels();
        }
        topLevel = baked;
        if (client.getModelManager() == null) {
            var manager = Mirror121.make(net.minecraft.client.resources.model.ModelManager.class);
            var manager2 = (dev.horizonlab.platform121.mixin.ModelManagerAccess) manager;
            manager2.horizon$setBakedRegistry(baked);
            manager2.horizon$setMissingModel(baked.get(ModelBakery.MISSING_MODEL_VARIANT));
            access.horizon$setModelManager(manager);
            // Moonlight keeps its own handle on the client's model manager (ClientHelper.getModel).
            try {
                var helper = Class.forName("net.mehvahdjukaar.moonlight.api.platform.platform.ClientHelperImpl");
                for (var field : helper.getDeclaredFields()) {
                    if (field.getType() == net.minecraft.client.resources.model.ModelManager.class
                            && java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        field.setAccessible(true);
                        field.set(null, manager);
                    }
                }
            } catch (ReflectiveOperationException | LinkageError e) {
                // Moonlight isn't among the mods.
            }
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
                if (mod && state.hasBlockEntity() && state.getRenderShape() == net.minecraft.world.level.block.RenderShape.MODEL
                        && Loader121.get().drawnByCode(model, state) && makesEntity(state)) {
                    drawnByCode.add(state);
                }
            }
        }
        if (System.getenv("HORIZON_SCREEN_DUMP") != null) {
            var why = new java.util.TreeMap<String, String>();
            for (var state : drawnByCode) why.putIfAbsent(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), models.get(state).getClass().getName());
            System.out.println("Models121: drawn by code: " + why);
        }
        shaper.replaceCache(models);
        System.out.println("Models121: " + baked.size() + " models baked, " + drawnByCode.size()
                + " state(s) drawn by code, in " + (System.nanoTime() - started) / 1_000_000 + " ms");
    }

    /** What a state is drawn with, null when nothing was baked for it. */
    static BakedModel model(BlockState state) {
        bake();
        return models.get(state);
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
                    } else if (part instanceof net.minecraft.util.random.WeightedEntry.Wrapper<?> w && w.data() instanceof BakedModel m) {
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
     * so a state without (a sliding door's upper half) keeps its files' model.
     */
    private static boolean makesEntity(BlockState state) {
        try {
            return state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block
                    && block.newBlockEntity(BlockPos.ZERO, state) != null;
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    /**
     * The quads of the block at `pos` of a mirror level, as its model draws it there: sprites (one a
     * quad), corners (x y z u v, four a quad) and colours (one a corner). Empty when its model
     * isn't one drawn by code.
     */
    static Object[] render(Level level, BlockPos pos) {
        bake();
        BlockState state = level.getBlockState(pos);
        BakedModel model = models.get(state);
        Capture capture = new Capture();
        if (model != null) {
            // A model may ask the client for its item renderer (Sophisticated Storage's barrels show what is in them).
            Client121.filled();
            var options = Screens121.minecraft().options;
            // Horizon lights and shades the quads itself: they come without ambient occlusion.
            Boolean ao = options == null ? null : options.ambientOcclusion().get();
            if (options != null) options.ambientOcclusion().set(false);
            try {
                Loader121.get().renderModel(Loader121.get().drawsIn(level), model, state, pos, capture, state.getSeed(pos));
            } catch (RuntimeException | LinkageError e) {
                Throwable cause = e;
                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                var at = cause.getStackTrace().length > 0 ? " at " + cause.getStackTrace()[0] : "";
                System.out.println("Models121: the block at " + pos.toShortString() + " (" + state + ") didn't draw: " + cause + at);
            } finally {
                if (options != null && ao != null) options.ambientOcclusion().set(ao);
            }
        }
        return capture.answer();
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
        boolean open;
        float x, y, z, u, v;
        int color = -1;

        private void close() {
            if (!open) return;
            corners.add((double) x);
            corners.add((double) y);
            corners.add((double) z);
            corners.add((double) u);
            corners.add((double) v);
            colors.add(color);
            open = false;
            color = -1;
        }

        /** The sprites of the quads written whole (putBulkData), by quad. */
        final java.util.Map<Integer, net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites = new java.util.HashMap<>();

        @Override
        public void putBulkData(com.mojang.blaze3d.vertex.PoseStack.Pose pose, net.minecraft.client.renderer.block.model.BakedQuad quad,
                float[] brightness, float red, float green, float blue, float alpha, int[] lightmap, int overlay, boolean readAlpha) {
            close();
            int at = colors.size();
            VertexConsumer.super.putBulkData(pose, quad, brightness, red, green, blue, alpha, lightmap, overlay, readAlpha);
            close();
            if (colors.size() - at == 4 && at % 4 == 0) sprites.put(at / 4, quad.getSprite());
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            close();
            this.x = x; this.y = y; this.z = z;
            open = true;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { color = a << 24 | r << 16 | g << 8 | b; return this; }
        @Override public VertexConsumer setUv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }

        /** {sprites (one a quad), corners (x y z u v, four a quad), colours (one a corner)}. */
        Object[] answer() {
            close();
            int quads = colors.size() / 4;
            String[] sprites = new String[quads];
            double[] flat = new double[quads * 20];
            int[] argb = new int[quads * 4];
            for (int q = 0; q < quads; q++) {
                double us = 0, vs = 0;
                for (int c = 0; c < 4; c++) {
                    us += corners.get((q * 4 + c) * 5 + 3);
                    vs += corners.get((q * 4 + c) * 5 + 4);
                }
                int slot = (int) Math.floor(us / 4);
                // A quad baked on the runtime's real atlas (NeoForge's client bakes its own):
                // its sprite, the UVs made the sprite's own.
                var real = spriteOf(this.sprites.get(q), us / 4, vs / 4);
                double u0 = slot, du = 1, v0 = 0, dv = 1;
                if (real != null) {
                    sprites[q] = real.contents().name().toString();
                    u0 = real.getU0(); du = real.getU1() - real.getU0();
                    v0 = real.getV0(); dv = real.getV1() - real.getV0();
                } else {
                    var sprite = Sprites121.slot(slot);
                    sprites[q] = sprite == null ? "minecraft:missingno" : sprite.toString();
                    if (sprite == null) Dropped121.note(Dropped121.Kind.LOST, "a block's picture drawn by code", "in no atlas the bridge knows");
                }
                for (int c = 0; c < 4; c++) {
                    int at = (q * 4 + c) * 5;
                    flat[q * 20 + c * 5] = corners.get(at);
                    flat[q * 20 + c * 5 + 1] = corners.get(at + 1);
                    flat[q * 20 + c * 5 + 2] = corners.get(at + 2);
                    flat[q * 20 + c * 5 + 3] = (corners.get(at + 3) - u0) / du;
                    flat[q * 20 + c * 5 + 4] = (corners.get(at + 4) - v0) / dv;
                    argb[q * 4 + c] = colors.get(q * 4 + c);
                }
            }
            return new Object[] {sprites, flat, argb};
        }
    }
}
