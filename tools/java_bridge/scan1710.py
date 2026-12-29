#!/usr/bin/env python3
"""What a folder of Forge 1.7.10 mod jars needs from the bridge (docs/java-bridge-1710.md).

scan_forge.py's reader with 1.7.10's names: FML lives in `cpw/mods/fml`, there are no capabilities,
blockstates or baked models; blocks draw through ISimpleBlockRenderingHandler and IItemRenderer,
biomes are BiomeGenBase, energy is RF (cofh) or IC2's. Reads class files only, never runs them.

    python3 -I tools/java_bridge/scan1710.py <mods-folder> [--tsv out.tsv] [--events N]
"""
import argparse
import collections
import importlib.util
import os
import sys

_spec = importlib.util.spec_from_file_location(
    "scan_forge", os.path.join(os.path.dirname(os.path.abspath(__file__)), "scan_forge.py")
)
scan_forge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(scan_forge)

BASES = {
    "net/minecraft/block/Block": "block",
    "net/minecraft/block/BlockContainer": "block",
    "net/minecraft/item/Item": "item",
    "net/minecraft/item/ItemBlock": "item_block",
    "net/minecraft/tileentity/TileEntity": "tile",
    "net/minecraft/entity/Entity": "entity",
    "net/minecraft/entity/EntityLiving": "mob",
    "net/minecraft/entity/EntityCreature": "mob",
    "net/minecraft/entity/EntityAgeable": "mob",
    "net/minecraft/entity/EntityFlying": "mob",
    "net/minecraft/inventory/Container": "container",
    "net/minecraft/client/gui/GuiScreen": "gui",
    "net/minecraft/client/gui/inventory/GuiContainer": "gui_container",
    "net/minecraft/client/renderer/tileentity/TileEntitySpecialRenderer": "tesr",
    "net/minecraft/client/renderer/entity/Render": "entity_render",
    "net/minecraft/client/model/ModelBase": "entity_model",
    "net/minecraft/world/WorldProvider": "dimension",
    "net/minecraft/world/WorldType": "world_type",
    "net/minecraft/world/biome/BiomeGenBase": "biome",
    "net/minecraft/world/biome/WorldChunkManager": "biome_source",
    "net/minecraft/world/gen/feature/WorldGenerator": "feature",
    "net/minecraft/world/gen/structure/MapGenStructure": "structure",
    "net/minecraft/world/gen/MapGenBase": "carver",
    "net/minecraft/item/crafting/IRecipe": "recipe",
    "net/minecraft/command/CommandBase": "command",
    "net/minecraft/potion/Potion": "potion",
    "net/minecraft/enchantment/Enchantment": "enchantment",
    "net/minecraft/village/MerchantRecipeList": None,
}
for _base, _subs in {
    "block": "BlockBush BlockCrops BlockSapling BlockLeaves BlockLog BlockRotatedPillar"
    " BlockDirectional BlockSlab BlockStairs BlockFence BlockFenceGate BlockDoor BlockTrapDoor"
    " BlockPane BlockFalling BlockBreakable BlockOre BlockTorch BlockButton BlockBasePressurePlate"
    " BlockChest BlockFurnace BlockLiquid BlockStaticLiquid BlockDynamicLiquid BlockFlower"
    " BlockGrass BlockWall BlockLadder BlockCompressed BlockStoneSlab BlockWoodSlab",
    "mob": "EntityMob EntityAnimal EntityTameable EntityGolem EntityWaterMob EntityAmbientCreature"
    " EntityZombie EntitySkeleton EntitySpider EntityHorse EntityVillager EntityDragon EntityWither"
    " EntityBat EntityWolf",
    "entity": "EntityLivingBase EntityThrowable EntityArrow EntityFireball EntityHanging"
    " EntityMinecart EntityBoat EntityItem",
}.items():
    for _s in _subs.split():
        for _pkg in ("block", "entity", "entity/monster", "entity/passive", "entity/projectile",
                     "entity/item", "entity/boss", "entity/effect"):
            BASES.setdefault(f"net/minecraft/{_pkg}/{_s}", _base)

INTERFACES = {
    "net/minecraft/world/chunk/IChunkProvider": "chunk_generator",
    "cpw/mods/fml/common/IWorldGenerator": "world_generator",
    "cpw/mods/fml/client/registry/ISimpleBlockRenderingHandler": "block_render_handler",
    "net/minecraftforge/client/IItemRenderer": "item_renderer",
    "cpw/mods/fml/common/network/simpleimpl/IMessage": "message",
    "cpw/mods/fml/relauncher/IFMLLoadingPlugin": "coremod",
    "net/minecraft/launchwrapper/IClassTransformer": "transformer",
    "net/minecraft/item/crafting/IRecipe": "recipe",
    "net/minecraft/inventory/IInventory": "inventory",
    "net/minecraft/inventory/ISidedInventory": "sided_inventory",
    "net/minecraftforge/fluids/IFluidHandler": "fluid_handler",
    "net/minecraftforge/fluids/IFluidContainerItem": "fluid_item",
    "cofh/api/energy/IEnergyHandler": "rf_energy",
    "cofh/api/energy/IEnergyReceiver": "rf_energy",
    "cofh/api/energy/IEnergyProvider": "rf_energy",
    "ic2/api/energy/tile/IEnergySink": "eu_energy",
    "ic2/api/energy/tile/IEnergySource": "eu_energy",
    "net/minecraftforge/common/IExtendedEntityProperties": "entity_properties",
    "cpw/mods/fml/common/registry/IEntityAdditionalSpawnData": "entity_spawn_data",
    "net/minecraftforge/common/IPlantable": "plantable",
}

REFS = {
    "org/lwjgl/opengl/GL11": "gl11",
    "org/lwjgl/opengl/GL12": "gl12",
    "org/lwjgl/opengl/GL20": "gl_shaders",
    "org/lwjgl/opengl/GL30": "gl30",
    "org/lwjgl/opengl/ARBShaderObjects": "gl_shaders",
    "net/minecraft/client/renderer/OpenGlHelper": "gl_helper",
    "net/minecraft/client/renderer/Tessellator": "tessellator",
    "net/minecraft/client/renderer/RenderBlocks": "render_blocks",
    "net/minecraftforge/client/model/AdvancedModelLoader": "obj_techne_models",
    "net/minecraftforge/client/model/obj/WavefrontObject": "obj_models",
    "net/minecraftforge/client/model/techne/TechneModel": "techne_models",
    "net/minecraftforge/client/MinecraftForgeClient": "item_render_registry",
    "cpw/mods/fml/client/registry/RenderingRegistry": "rendering_registry",
    "cpw/mods/fml/client/registry/ClientRegistry": "tesr_registry",
    "cpw/mods/fml/common/network/simpleimpl/SimpleNetworkWrapper": "simple_net",
    "cpw/mods/fml/common/network/FMLEventChannel": "raw_net",
    "cpw/mods/fml/common/network/NetworkRegistry": "network_registry",
    "cpw/mods/fml/common/network/IGuiHandler": "gui_handler",
    "net/minecraftforge/oredict/OreDictionary": "oredict",
    "net/minecraftforge/common/DimensionManager": "dimensions",
    "net/minecraftforge/common/BiomeDictionary": "biome_dictionary",
    "net/minecraftforge/common/BiomeManager": "biome_manager",
    "cpw/mods/fml/common/registry/GameRegistry": "game_registry",
    "cpw/mods/fml/common/registry/EntityRegistry": "entity_registry",
    "cpw/mods/fml/common/registry/VillagerRegistry": "villager_registry",
    "net/minecraftforge/common/ForgeChunkManager": "chunk_loading",
    "net/minecraftforge/common/util/FakePlayerFactory": "fake_players",
    "net/minecraft/world/storage/WorldSavedData": "saved_data",
    "net/minecraftforge/fluids/FluidRegistry": "fluid_registry",
    "net/minecraft/client/audio/ISound": "custom_sounds",
    "java/lang/Thread": "threads",
    "sun/misc/Unsafe": "unsafe",
    "org/spongepowered/asm/mixin/Mixin": "mixins",
}

# 1.7.10's FML is cpw.mods.fml; its event bus too. Forge's own events are in net.minecraftforge.
SUBSCRIBE = "Lcpw/mods/fml/common/eventhandler/SubscribeEvent;"
# 1.7.10 has no capabilities; nothing to inject.
CAP_INJECT = "L__none__;"

scan_forge.BASES = BASES
scan_forge.INTERFACES = INTERFACES
scan_forge.REFS = REFS
scan_forge.SUBSCRIBE = SUBSCRIBE
scan_forge.CAP_INJECT = CAP_INJECT

TOP_KINDS = (
    "k_block", "k_item", "k_tile", "k_gui_container", "k_tesr", "k_block_render_handler",
    "k_item_renderer", "k_mob", "k_entity_render", "k_dimension", "k_biome", "k_chunk_generator",
    "k_world_generator", "k_structure", "k_message", "coremod_manifest", "mixins_or_tweaker",
    "gl11", "tessellator", "render_blocks", "obj_techne_models", "threads", "k_rf_energy",
    "k_eu_energy", "k_entity_properties",
)


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("folder")
    ap.add_argument("--tsv")
    ap.add_argument("--events", type=int, default=40)
    a = ap.parse_args()
    per_mod, events, event_mods = scan_forge.scan(a.folder)
    total = collections.Counter()
    for c in per_mod.values():
        total.update(c)
    print(f"{len(per_mod)} mods, {total['jars']} jars, {total['classes']} classes")
    print("\n## Totals (classes of each kind; k_ = through the hierarchy)")
    for k, v in sorted(total.items(), key=lambda kv: -kv[1]):
        if k not in ("jars", "classes"):
            mods = sum(1 for c in per_mod.values() if c[k])
            print(f"{k:24} {v:7}  in {mods} mods")
    print(f"\n## Forge/FML events: {len(events)} types, {sum(events.values())} handlers; top {a.events}")
    for ev, n in events.most_common(a.events):
        print(f"{n:5} {len(event_mods[ev]):4} mods  {ev.split('/')[-1].replace('$', '.')}")
    print("\n## Mods with the most of each kind")
    for k in TOP_KINDS:
        top = sorted(((c[k], m) for m, c in per_mod.items() if c[k]), reverse=True)[:8]
        if top:
            print(f"{k:24} " + ", ".join(f"{m} {n}" for n, m in top))
    if a.tsv:
        keys = sorted(total)
        with open(a.tsv, "w") as f:
            f.write("mod\t" + "\t".join(keys) + "\n")
            for m in sorted(per_mod):
                f.write(m + "\t" + "\t".join(str(per_mod[m][k]) for k in keys) + "\n")


if __name__ == "__main__":
    sys.exit(main())
