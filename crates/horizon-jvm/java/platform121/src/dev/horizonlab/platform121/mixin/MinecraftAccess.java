package dev.horizonlab.platform121.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The headless client: an allocated Minecraft with the few members a screen reads. */
@Mixin(Minecraft.class)
public interface MinecraftAccess {
    @Accessor("instance")
    static void horizon$setInstance(Minecraft minecraft) {
        throw new AssertionError();
    }

    @Accessor("lastInputType")
    void horizon$setLastInputType(net.minecraft.client.InputType type);

    @Mutable
    @Accessor("options")
    void horizon$setOptions(net.minecraft.client.Options options);

    @Mutable
    @Accessor("window")
    void horizon$setWindow(com.mojang.blaze3d.platform.Window window);

    @Mutable
    @Accessor("soundManager")
    void horizon$setSoundManager(net.minecraft.client.sounds.SoundManager sounds);

    @Mutable
    @Accessor("font")
    void horizon$setFont(Font font);

    @Mutable
    @Accessor("resourceManager")
    void horizon$setResourceManager(net.minecraft.server.packs.resources.ReloadableResourceManager manager);

    @Mutable
    @Accessor("blockColors")
    void horizon$setBlockColors(net.minecraft.client.color.block.BlockColors colors);

    @Mutable
    @Accessor("timer")
    void horizon$setTimer(net.minecraft.client.DeltaTracker.Timer timer);

    @Mutable
    @Accessor("modelManager")
    void horizon$setModelManager(net.minecraft.client.resources.model.ModelManager manager);

    @Mutable
    @Accessor("textureManager")
    void horizon$setTextureManager(net.minecraft.client.renderer.texture.TextureManager manager);

    @Mutable
    @Accessor("blockRenderer")
    void horizon$setBlockRenderer(net.minecraft.client.renderer.block.BlockRenderDispatcher renderer);

    @Mutable
    @Accessor("itemRenderer")
    void horizon$setItemRenderer(net.minecraft.client.renderer.entity.ItemRenderer renderer);

    @Mutable
    @Accessor("entityModels")
    void horizon$setEntityModels(net.minecraft.client.model.geom.EntityModelSet models);

    @Mutable
    @Accessor("gameRenderer")
    void horizon$setGameRenderer(net.minecraft.client.renderer.GameRenderer renderer);

    @Mutable
    @Accessor("blockEntityRenderDispatcher")
    void horizon$setBlockEntityRenderDispatcher(net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher dispatcher);

    @Mutable
    @Accessor("entityRenderDispatcher")
    void horizon$setEntityRenderDispatcher(net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher);

    @Mutable
    @Accessor("player")
    void horizon$setPlayer(net.minecraft.client.player.LocalPlayer player);
}
