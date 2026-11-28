package dev.horizonlab.hello121;

import net.fabricmc.api.ModInitializer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.Tiers;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;

/** Registers a glowing block, a food that heals, and an iron-tier pickaxe, in 1.21.1's own APIs. */
public final class Hello121 implements ModInitializer {
    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("hello121", path);
    }

    @Override
    public void onInitialize() {
        Block glow = Registry.register(BuiltInRegistries.BLOCK, id("glow_block"),
                new Block(BlockBehaviour.Properties.of().strength(2.0f).lightLevel(state -> 12).sound(SoundType.AMETHYST)));
        Registry.register(BuiltInRegistries.ITEM, id("glow_block"), new BlockItem(glow, new Item.Properties()));
        FoodProperties bun = new FoodProperties.Builder().nutrition(5).saturationModifier(0.6f).alwaysEdible()
                .effect(new MobEffectInstance(MobEffects.REGENERATION, 100), 0.5f).build();
        Registry.register(BuiltInRegistries.ITEM, id("honey_bun"), new Item(new Item.Properties().food(bun).rarity(Rarity.UNCOMMON)));
        Registry.register(BuiltInRegistries.ITEM, id("hello_pickaxe"), new PickaxeItem(Tiers.IRON,
                new Item.Properties().attributes(PickaxeItem.createAttributes(Tiers.IRON, 1.0f, -2.8f))));
        Echo121.register();
        System.out.println("[hello121] registered glow_block, honey_bun, hello_pickaxe");
    }
}
