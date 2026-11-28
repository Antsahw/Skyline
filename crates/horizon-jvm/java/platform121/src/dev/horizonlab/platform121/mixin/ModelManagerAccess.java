package dev.horizonlab.platform121.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.resources.model.BlockStateModelLoader;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** ModelManager's own loaders of the block models and blockstates (Models121). */
@Mixin(ModelManager.class)
public interface ModelManagerAccess {
    @Invoker("loadBlockModels")
    static CompletableFuture<Map<ResourceLocation, BlockModel>> horizon$loadBlockModels(ResourceManager resources,
            Executor executor) {
        throw new AssertionError();
    }

    @Invoker("loadBlockStates")
    static CompletableFuture<Map<ResourceLocation, List<BlockStateModelLoader.LoadedJson>>> horizon$loadBlockStates(
            ResourceManager resources, Executor executor) {
        throw new AssertionError();
    }

    @Accessor("bakedRegistry")
    void horizon$setBakedRegistry(Map<net.minecraft.client.resources.model.ModelResourceLocation,
            net.minecraft.client.resources.model.BakedModel> models);

    @Accessor("missingModel")
    void horizon$setMissingModel(net.minecraft.client.resources.model.BakedModel model);
}
