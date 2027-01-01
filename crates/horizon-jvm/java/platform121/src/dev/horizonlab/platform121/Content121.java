package dev.horizonlab.platform121;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The 1.21.1 mods' blocks and items, for Horizon's content (docs/java-bridge-121.md, M2): the
 * oracle facts horizon-port-pack's carry-over reads (oracle.rs), the schema
 * {@code Content120} writes, from 1.21.1's registries in the bridge's 1.21.1 runtime.
 *
 * <p>Blocks are read as 1.20.1's are. Items are where 1.21.1 helps: an item's numbers are its
 * default data components ({@code Item.components()}), which is the form the schema already
 * has, so they are encoded with the components' own codecs instead of being rebuilt from
 * getters. A component whose codec needs what is not there yet (a registry bound later) is left
 * out and counted in {@code skipped_components}.
 *
 * <p>Not yet: tags (they need the data packs loaded: {@code Tags120}'s counterpart), creative
 * tabs, villager trades, mob effects, tool and armour facts beyond what the components say.
 */
public final class Content121 {
    private Content121() {}

    /** Namespaces that are no mod's content: vanilla, the loaders', conventions, Horizon's. */
    private static final Set<String> NOT_CONTENT = Set.of("minecraft", "c", "horizon", "fabric", "neoforge", "forge");

    private static final boolean VANILLA_ITEMS = Boolean.getBoolean("horizon.facts.vanilla_items");

    /** Writes the facts to {@code out}; the mods' namespaces it found, comma separated. */
    public static String exportFacts(String out) throws IOException {
        Set<String> namespaces = new TreeSet<>();
        for (ResourceLocation id : BuiltInRegistries.BLOCK.keySet()) namespaces.add(id.getNamespace());
        for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) namespaces.add(id.getNamespace());
        namespaces.removeAll(NOT_CONTENT);
        Path path = Path.of(out);
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        try (Writer w = Files.newBufferedWriter(path, StandardCharsets.UTF_8); JsonWriter json = new JsonWriter(w)) {
            new Export(namespaces, json).run();
        }
        return String.join(",", namespaces);
    }

    private static final class Export {
        final Set<String> namespaces;
        final JsonWriter json;
        final Gson gson = new Gson();
        /** Components whose codec could not encode a default value, by type id. */
        final java.util.Map<String, Integer> skipped = new java.util.TreeMap<>();

        Export(Set<String> namespaces, JsonWriter json) {
            this.namespaces = namespaces;
            this.json = json;
        }

        boolean ours(ResourceLocation id) {
            return namespaces.contains(id.getNamespace());
        }

        void run() throws IOException {
            json.beginObject();
            json.name("schema").value(1);
            json.name("minecraft").value("1.21.1");
            json.name("namespaces");
            json.beginArray();
            for (String n : namespaces) json.value(n);
            json.endArray();
            json.name("tools");
            json.beginArray();
            json.endArray();
            blocks();
            json.name("vanilla_items");
            json.beginArray();
            for (Item item : BuiltInRegistries.ITEM) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                if (id.getNamespace().equals("minecraft")) json.value(id.toString());
            }
            json.endArray();
            items();
            creativeTabs();
            mobEffects();
            trades();
            json.name("tags");
            json.beginObject();
            Tags121.Loaded tags = Tags121.load();
            tags(json, "block", tags.blocks());
            tags(json, "item", tags.items());
            json.endObject();
            json.name("skipped_components");
            json.beginObject();
            for (var e : skipped.entrySet()) json.name(e.getKey()).value(e.getValue());
            json.endObject();
            json.endObject();
        }

        /**
         * The trades the mods add to villagers and the wandering trader (Fabric's
         * TradeOfferHelper puts their listings into VillagerTrades' tables, beside vanilla's):
         * {@code [{"set": "farmer/level_1" | "wandering_trader/common", "offer": {...}}]}, each
         * listing asked for its offer once, as 26.3's villager_trade has it (`wants`,
         * `additional_wants`, `gives`, `max_uses`, `xp`, `reputation_discount`). A listing whose
         * offer is random (a random item, a random price) keeps the one it gave; one that needs
         * a villager or a level to answer, or gives an item with data, is left out.
         */
        void trades() throws IOException {
            json.name("trades");
            json.beginArray();
            Loader121.get().collectTrades();
            var random = net.minecraft.util.RandomSource.create(1211L);
            for (var entry : net.minecraft.world.entity.npc.VillagerTrades.TRADES.entrySet()) {
                ResourceLocation profession = BuiltInRegistries.VILLAGER_PROFESSION.getKey(entry.getKey());
                if (profession == null) continue;
                // (A mod's own profession: its whole list, by its full name.)
                boolean own = !profession.getNamespace().equals("minecraft");
                for (var level : entry.getValue().int2ObjectEntrySet()) {
                    String set = (own ? profession.toString() : profession.getPath()) + "/level_" + level.getIntKey();
                    for (var listing : level.getValue()) offer(set, listing, random, own);
                }
            }
            for (var level : net.minecraft.world.entity.npc.VillagerTrades.WANDERING_TRADER_TRADES.int2ObjectEntrySet()) {
                String set = "wandering_trader/" + (level.getIntKey() == 1 ? "common" : "uncommon");
                for (var listing : level.getValue()) offer(set, listing, random, false);
            }
            json.endArray();
            professions();
        }

        /**
         * The mods' own professions (Immersive Engineering's engineer): `{"id", "sound", "secondary": [block], "work": [{"poi",
         * "block", "properties"}]}`, the blocks at which a villager takes it up. One that works at vanilla's job sites is left out:
         * those have their profession.
         */
        private void professions() throws IOException {
            json.name("professions");
            json.beginArray();
            for (var profession : BuiltInRegistries.VILLAGER_PROFESSION) {
                ResourceLocation id = BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession);
                if (id == null || id.getNamespace().equals("minecraft")) continue;
                json.beginObject();
                json.name("id").value(id.toString());
                if (profession.workSound() != null) json.name("sound").value(profession.workSound().getLocation().toString());
                json.name("secondary").beginArray();
                for (var block : profession.secondaryPoi()) json.value(BuiltInRegistries.BLOCK.getKey(block).toString());
                json.endArray();
                json.name("work").beginArray();
                for (var poi : BuiltInRegistries.POINT_OF_INTEREST_TYPE.holders().toList()) {
                    ResourceLocation at = poi.key().location();
                    boolean takes;
                    try {
                        takes = !at.getNamespace().equals("minecraft") && profession.acquirableJobSite().test(poi);
                    } catch (RuntimeException | LinkageError e) {
                        continue;
                    }
                    if (!takes) continue;
                    var byBlock = new java.util.LinkedHashMap<net.minecraft.world.level.block.Block, java.util.List<net.minecraft.world.level.block.state.BlockState>>();
                    for (var state : poi.value().matchingStates()) byBlock.computeIfAbsent(state.getBlock(), b -> new java.util.ArrayList<>()).add(state);
                    for (var of : byBlock.entrySet()) {
                        json.beginObject();
                        json.name("poi").value(at.toString());
                        json.name("block").value(BuiltInRegistries.BLOCK.getKey(of.getKey()).toString());
                        json.name("properties").beginObject();
                        // What all of them have in common, where only some of the block's states count.
                        if (of.getValue().size() < of.getKey().getStateDefinition().getPossibleStates().size()) {
                            for (var property : of.getKey().getStateDefinition().getProperties()) common(property, of.getValue());
                        }
                        json.endObject();
                        json.endObject();
                    }
                }
                json.endArray();
                json.endObject();
            }
            json.endArray();
        }

        private <T extends Comparable<T>> void common(net.minecraft.world.level.block.state.properties.Property<T> property,
                java.util.List<net.minecraft.world.level.block.state.BlockState> states) throws IOException {
            T value = states.get(0).getValue(property);
            for (var state : states) if (!state.getValue(property).equals(value)) return;
            json.name(property.getName()).value(property.getName(value));
        }

        private void offer(String set, net.minecraft.world.entity.npc.VillagerTrades.ItemListing listing,
                net.minecraft.util.RandomSource random, boolean any) throws IOException {
            net.minecraft.world.item.trading.MerchantOffer offer;
            try {
                offer = listing.getOffer(null, random);
            } catch (Throwable t) {
                return;
            }
            // Vanilla's own are 26.3's data already. (By what is traded: mods use vanilla's classes of listing for their items.)
            if (offer == null || !any && !theirs(offer.getResult()) && !theirs(offer.getBaseCostA()) && !theirs(offer.getCostB())) return;
            if (offer == null || offer.getResult().isEmpty() || !offer.getResult().getComponentsPatch().isEmpty()
                    || !offer.getItemCostA().components().equals(net.minecraft.core.component.DataComponentPredicate.EMPTY)
                    || offer.getItemCostB().stream().anyMatch(c -> !c.components().equals(net.minecraft.core.component.DataComponentPredicate.EMPTY))) {
                return;
            }
            json.beginObject();
            json.name("set").value(set);
            json.name("offer");
            json.beginObject();
            json.name("wants");
            stack(offer.getBaseCostA());
            if (!offer.getCostB().isEmpty()) {
                json.name("additional_wants");
                stack(offer.getCostB());
            }
            json.name("gives");
            stack(offer.getResult());
            json.name("max_uses").value(offer.getMaxUses());
            json.name("xp").value(offer.getXp());
            json.name("reputation_discount").value(offer.getPriceMultiplier());
            json.endObject();
            json.endObject();
        }

        private boolean theirs(net.minecraft.world.item.ItemStack stack) {
            return !stack.isEmpty() && ours(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        }

        private void stack(net.minecraft.world.item.ItemStack stack) throws IOException {
            json.beginObject();
            json.name("id").value(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            if (stack.getCount() != 1) json.name("count").value(stack.getCount());
            json.endObject();
        }

        /**
         * The mods' own effects (Farmer's Delight's Comfort and Nourishment): as Horizon's content
         * declares one, `{"id", "category", "color"}`.
         */
        void mobEffects() throws IOException {
            json.name("mob_effects");
            json.beginArray();
            for (net.minecraft.world.effect.MobEffect effect : BuiltInRegistries.MOB_EFFECT) {
                ResourceLocation id = BuiltInRegistries.MOB_EFFECT.getKey(effect);
                if (id == null || !ours(id)) continue;
                json.beginObject();
                json.name("id").value(id.toString());
                json.name("category").value(effect.getCategory().name().toLowerCase(java.util.Locale.ROOT));
                json.name("color").value(effect.getColor() & 0xFFFFFF);
                json.endObject();
            }
            json.endArray();
        }

        void creativeTabs() throws IOException {
            json.name("creative_tabs");
            json.beginArray();
            // Mods read the registries off the client's level for their tabs' icons and items.
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            var before = minecraft.level;
            try {
                if (before == null) minecraft.level = registryLevel();
                creativeTabs0();
            } finally {
                minecraft.level = before;
            }
            json.endArray();
        }

        /** A client level that has the registries and nothing else. */
        private static net.minecraft.client.multiplayer.ClientLevel registryLevel() {
            try {
                var level = Mirror121.make(net.minecraft.client.multiplayer.ClientLevel.class);
                // By its type: Fabric runs under intermediary names, NeoForge under Mojang's.
                java.lang.reflect.Field field = null;
                for (var f : net.minecraft.world.level.Level.class.getDeclaredFields()) {
                    if (f.getType() == net.minecraft.core.RegistryAccess.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) field = f;
                }
                if (field == null) throw new NoSuchFieldException("Level's RegistryAccess");
                long offset = Mirror121.unsafe().objectFieldOffset(field);
                Mirror121.unsafe().putObject(level, offset, Server121.registries());
                return level;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                System.out.println("[horizon-platform121] a registry level can't be made: " + e);
                return null;
            }
        }

        /** A tab's icon; one its mod can't give stands behind its first item, rather than for a missing tab. */
        private static net.minecraft.world.item.ItemStack icon(net.minecraft.world.item.CreativeModeTab tab,
                java.util.Collection<net.minecraft.world.item.ItemStack> items) {
            try {
                return tab.getIconItem();
            } catch (RuntimeException | LinkageError e) {
                return items.stream().findFirst().orElse(net.minecraft.world.item.ItemStack.EMPTY);
            }
        }

        void creativeTabs0() throws IOException {
            Server121.fire("the client's renderers", Render121::setUp);
            try {
                Loader121.get().contentConfigs();
                net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                        net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS, false, Registries121.provider());
            } catch (RuntimeException | LinkageError e) {
                System.out.println("[horizon-platform121] the creative tabs' contents weren't made: " + e);
            }
            for (var tab : BuiltInRegistries.CREATIVE_MODE_TAB) {
                ResourceLocation id = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
                if (id == null || !ours(id) || tab.getType() != net.minecraft.world.item.CreativeModeTab.Type.CATEGORY) continue;
                java.util.Collection<net.minecraft.world.item.ItemStack> items;
                String icon;
                try {
                    items = tab.getDisplayItems();
                    icon = BuiltInRegistries.ITEM.getKey(icon(tab, items).getItem()).toString();
                } catch (RuntimeException | LinkageError e) {
                    System.out.println("[horizon-platform121] the creative tab " + id + " couldn't be read: " + e);
                    continue;
                }
                json.beginObject();
                json.name("id").value(id.toString());
                var title = tab.getDisplayName();
                if (title.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t) {
                    json.name("title_key").value(t.getKey());
                }
                json.name("title").value(title.getString());
                json.name("icon").value(icon);
                json.name("items");
                json.beginArray();
                java.util.Set<String> seen = new java.util.LinkedHashSet<>();
                for (var stack : items) seen.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                for (String item : seen) json.value(item);
                json.endArray();
                json.endObject();
            }
        }

        void blocks() throws IOException {
            json.name("blocks");
            json.beginObject();
            for (Block block : BuiltInRegistries.BLOCK) {
                ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
                if (!ours(id) && !id.getNamespace().equals("minecraft")) continue;
                json.name(id.toString());
                json.beginObject();
                json.name("class");
                json.beginArray();
                for (Class<?> c = block.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    json.value(Names.mojang(c));
                }
                json.endArray();
                json.name("properties");
                json.beginObject();
                for (Property<?> p : block.getStateDefinition().getProperties()) {
                    json.name(p.getName());
                    json.beginArray();
                    for (Object v : p.getPossibleValues()) json.value(name(p, v));
                    json.endArray();
                }
                json.endObject();
                json.name("default").value(stateKey(block.defaultBlockState()));
                json.name("item").value(BuiltInRegistries.ITEM.getKey(block.asItem()).toString());
                json.name("explosion_resistance").value(block.getExplosionResistance());
                json.name("friction").value(block.getFriction());
                json.name("speed_factor").value(block.getSpeedFactor());
                json.name("jump_factor").value(block.getJumpFactor());
                blockSetType(block);
                json.name("states");
                json.beginObject();
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    json.name(stateKey(state));
                    json.beginObject();
                    json.name("hardness").value(state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
                    json.name("emission").value(state.getLightEmission());
                    json.name("requires_tool").value(state.requiresCorrectToolForDrops());
                    json.name("random_ticks").value(state.isRandomlyTicking());
                    json.name("can_occlude").value(state.canOcclude());
                    // Only MODEL states show their model: the others are their renderer's to draw (Create's
                    // wheels and gearboxes, its doors while they move), or nobody's.
                    if (state.getRenderShape() != RenderShape.MODEL) json.name("invisible").value(true);
                    json.name("replaceable").value(state.canBeReplaced());
                    var color = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    json.name("map_color").value(color.col);
                    json.name("map_color_id").value(color.id);
                    sound(state.getSoundType());
                    json.name("outline");
                    // (One that says it is air gets no outline and isn't broken: Create's between two crushing wheels.)
                    boxes(state.isAir() ? net.minecraft.world.phys.shapes.Shapes.empty() : state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
                    json.name("collision");
                    boxes(state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
                    // The faces it hides beside it (Block.shouldRenderFace): none when it can't occlude.
                    json.name("occlusion");
                    boxes(state.canOcclude() ? state.getOcclusionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) : Shapes.empty());
                    json.endObject();
                }
                json.endObject();
                json.endObject();
            }
            json.endObject();
        }

        /** The BlockSetType (doors, trapdoors, buttons, plates) and WoodType (fence gates) a block keeps. */
        void blockSetType(Block block) throws IOException {
            String setType = null, woodType = null;
            Boolean byHand = null;
            for (Class<?> c = block.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (var f : c.getDeclaredFields()) {
                    try {
                        if (f.getType() == BlockSetType.class && setType == null) {
                            f.setAccessible(true);
                            var t = (BlockSetType) f.get(block);
                            if (t != null) {
                                setType = t.name();
                                byHand = t.canOpenByHand();
                            }
                        } else if (f.getType() == WoodType.class && woodType == null) {
                            f.setAccessible(true);
                            var t = (WoodType) f.get(block);
                            if (t != null) woodType = t.name();
                        }
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        // Not readable: left out.
                    }
                }
            }
            if (setType != null) {
                json.name("block_set_type");
                json.beginObject();
                json.name("name").value(setType);
                json.name("can_open_by_hand").value(byHand);
                json.endObject();
            }
            if (woodType != null) json.name("wood_type").value(woodType);
        }

        void sound(SoundType s) throws IOException {
            json.name("sound");
            json.beginObject();
            json.name("volume").value(s.getVolume());
            json.name("pitch").value(s.getPitch());
            event("break", s.getBreakSound());
            event("step", s.getStepSound());
            event("place", s.getPlaceSound());
            event("hit", s.getHitSound());
            event("fall", s.getFallSound());
            json.endObject();
        }

        void event(String name, SoundEvent e) throws IOException {
            json.name(name).value(e.getLocation().toString());
        }

        void boxes(VoxelShape shape) throws IOException {
            json.beginArray();
            for (AABB b : shape.toAabbs()) {
                json.beginArray();
                json.value(b.minX).value(b.minY).value(b.minZ).value(b.maxX).value(b.maxY).value(b.maxZ);
                json.endArray();
            }
            json.endArray();
        }

        void items() throws IOException {
            json.name("items");
            json.beginObject();
            // The codecs of some components name dynamic registries (enchantments, damage types):
            // vanilla's, from the code that makes them.
            var lookup = Registries121.vanilla();
            RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, lookup);
            // The built-in registries themselves: the holder sets of a tool's blocks belong to
            // them, and are "not valid" in another registry set.
            RegistryOps<JsonElement> builtIn = RegistryOps.create(JsonOps.INSTANCE,
                    net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
            for (Item item : BuiltInRegistries.ITEM) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                // -Dhorizon.facts.vanilla_items=true: vanilla's items too (the tests check the
                // component encoding against vanilla's known values, with no mod loaded).
                if (!ours(id) && !(VANILLA_ITEMS && id.getNamespace().equals("minecraft"))) continue;
                json.name(id.toString());
                json.beginObject();
                json.name("class").value(Names.mojang(item.getClass()));
                // The vanilla class it is one of: what it is played as when its own class isn't vanilla's.
                Class<?> vanilla = item.getClass();
                while (vanilla != null && !vanilla.getName().startsWith("net.minecraft.")) vanilla = vanilla.getSuperclass();
                if (vanilla != null && vanilla != item.getClass()) json.name("vanilla_class").value(Names.mojang(vanilla));
                json.name("max_stack_size").value(item.getDefaultMaxStackSize());
                var rarity = item.components().get(DataComponents.RARITY);
                json.name("rarity").value(rarity == null ? "common" : rarity.name().toLowerCase(java.util.Locale.ROOT));
                // Held for a while (a slingshot, a charge): how it is held up, and for how long at most.
                try {
                    var one = item.getDefaultInstance();
                    int ticks = one.getUseDuration(null);
                    String shown = one.getUseAnimation().name().toLowerCase(java.util.Locale.ROOT);
                    if (ticks > 0) {
                        json.name("use");
                        json.beginObject();
                        json.name("animation").value(shown);
                        json.name("ticks").value(ticks);
                        json.endObject();
                    }
                } catch (RuntimeException | LinkageError e) {
                    // One that asks who holds it: as an item used at once.
                }
                if (item instanceof BlockItem bi) {
                    json.name("block").value(BuiltInRegistries.BLOCK.getKey(bi.getBlock()).toString());
                }
                json.name("enchantment_value").value(item.getEnchantmentValue());
                // 1.21.1 keeps an armour piece's slot, material and modifiers in ArmorItem, not in
                // its components (equippable is 1.21.2's): written as the 1.20.1 exporter writes
                // them, or the carry-over makes it a stick that can't be worn.
                if (item instanceof net.minecraft.world.item.ArmorItem armor) {
                    try {
                        armor(armor);
                    } catch (RuntimeException | LinkageError e) {
                        skipped.merge("armor", 1, Integer::sum);
                    }
                }
                try {
                    @SuppressWarnings("deprecation")
                    var modifiers = item.getDefaultAttributeModifiers();
                    if (modifiers != null && !modifiers.modifiers().isEmpty()) {
                        var encoded = net.minecraft.world.item.component.ItemAttributeModifiers.CODEC
                                .encodeStart(builtIn, modifiers).result();
                        if (encoded.isPresent()) {
                            json.name("attribute_modifiers");
                            gson.toJson(encoded.get(), json);
                        }
                    }
                } catch (RuntimeException | LinkageError e) {
                    skipped.merge("attribute_modifiers", 1, Integer::sum);
                }
                consume(json, item);
                // The item's own numbers as its default components, in the components' own JSON.
                json.name("components");
                json.beginObject();
                for (TypedDataComponent<?> typed : item.components()) {
                    ResourceLocation type = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(typed.type());
                    if (type == null) continue;
                    try {
                        var result = typed.encodeValue(builtIn);
                        if (result.result().isEmpty()) result = typed.encodeValue(ops);
                        var encoded = result.result();
                        if (encoded.isEmpty()) {
                            skipped.merge(type.toString(), 1, Integer::sum);
                            if (System.getProperty("horizon.facts.debug") != null) {
                                System.out.println("[horizon-platform121] " + id + " " + type + ": "
                                        + result.error().map(e -> e.message()).orElse("?"));
                            }
                            continue;
                        }
                        json.name(type.toString());
                        gson.toJson(encoded.get(), json);
                    } catch (RuntimeException | LinkageError e) {
                        skipped.merge(type.toString(), 1, Integer::sum);
                    }
                }
                // What 26.3 keeps as components and 1.21.1 kept beside the item: a mod's fuel
                // (Fabric's FuelRegistry, NeoForge's furnace_fuels data map) and its compost chance.
                if (!"minecraft".equals(id.getNamespace())) {
                    int burn = 0;
                    float compost = 0;
                    try {
                        burn = Loader121.get().burnTime(item);
                        compost = Loader121.get().compostChance(item);
                    } catch (RuntimeException | LinkageError e) {
                        skipped.merge("fuel", 1, Integer::sum);
                    }
                    if (burn > 0) {
                        json.name("minecraft:cooking_fuel");
                        json.beginObject();
                        json.name("burn_time").value(burn);
                        json.name("speed_multiplier").value(1.0);
                        json.endObject();
                    }
                    // Worn, and no armour piece (written above): goggles, a hat, a mask. What goes in a hand is used, not worn.
                    net.minecraft.world.entity.EquipmentSlot worn = null;
                    try {
                        worn = item instanceof net.minecraft.world.item.ArmorItem ? null : Loader121.get().wornOn(item.getDefaultInstance());
                    } catch (RuntimeException | LinkageError e) {
                        skipped.merge("worn", 1, Integer::sum);
                    }
                    if (worn != null && worn.getType() != net.minecraft.world.entity.EquipmentSlot.Type.HAND) {
                        json.name("minecraft:equippable");
                        json.beginObject();
                        json.name("slot").value(worn.getName());
                        json.endObject();
                    }
                    if (compost > 0) {
                        json.name("minecraft:compostable");
                        json.beginObject();
                        json.name("layers").value(compost);
                        json.endObject();
                    }
                }
                json.endObject();
                json.endObject();
            }
            json.endObject();
        }

        /** An armour piece as 1.21.1 describes it: slot, material, equip sound, its layer textures. */
        void armor(net.minecraft.world.item.ArmorItem armor) throws IOException {
            var material = armor.getMaterial();
            String id = material.unwrapKey().map(k -> k.location().toString()).orElse("");
            json.name("armor");
            json.beginObject();
            json.name("slot").value(armor.getEquipmentSlot().getName());
            json.name("material").value(id);
            json.name("defense").value(armor.getDefense());
            json.name("toughness").value(armor.getToughness());
            var sound = material.value().equipSound();
            json.name("equip_sound").value(sound.unwrapKey().map(k -> k.location().toString())
                    .orElseGet(() -> sound.value().getLocation().toString()));
            json.name("layers");
            json.beginArray();
            for (var layer : material.value().layers()) {
                json.beginObject();
                json.name("texture").value(layer.texture(false).toString());
                json.name("texture_legs").value(layer.texture(true).toString());
                json.name("dyeable").value(layer.dyeable());
                json.endObject();
            }
            json.endArray();
            json.endObject();
        }

        static void tags(JsonWriter json, String kind, java.util.Map<ResourceLocation, java.util.Collection<ResourceLocation>> tags)
                throws IOException {
            json.name(kind);
            json.beginObject();
            for (var e : new java.util.TreeMap<>(tags).entrySet()) {
                json.name(e.getKey().toString());
                json.beginArray();
                for (ResourceLocation m : new TreeSet<>(e.getValue())) json.value(m.toString());
                json.endArray();
            }
            json.endObject();
        }

        static String stateKey(BlockState state) {
            StringBuilder b = new StringBuilder();
            for (Property<?> p : state.getProperties()) {
                if (b.length() > 0) b.append(',');
                b.append(p.getName()).append('=').append(name(p, state.getValue(p)));
            }
            return b.toString();
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        static String name(Property p, Object v) {
            return p.getName((Comparable) v);
        }
    }

    /** A food as 26.3 eats it: how long, eaten or drunk, the effects it gives with their chances, and what it leaves. */
    private static void consume(JsonWriter json, Item item) throws java.io.IOException {
        var stack = new net.minecraft.world.item.ItemStack(item);
        var food = stack.get(DataComponents.FOOD);
        if (food == null) return;
        int ticks;
        String animation;
        try {
            ticks = item.getUseDuration(stack, null);
            animation = item.getUseAnimation(stack).name().toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException | LinkageError e) {
            ticks = food.eatDurationTicks();
            animation = "eat";
        }
        json.name("consume");
        json.beginObject();
        json.name("seconds").value(ticks / 20.0f);
        json.name("animation").value(animation);
        var left = food.usingConvertsTo().filter(s -> !s.isEmpty()).map(net.minecraft.world.item.ItemStack::getItem).orElse(item.getCraftingRemainingItem());
        if (left != null) json.name("remainder").value(BuiltInRegistries.ITEM.getKey(left).toString());
        json.name("effects");
        json.beginArray();
        for (var possible : food.effects()) {
            var instance = possible.effect();
            var effect = instance.getEffect().unwrapKey();
            if (effect.isEmpty()) continue;
            json.beginObject();
            json.name("id").value(effect.get().location().toString());
            json.name("duration").value(instance.getDuration());
            json.name("amplifier").value(instance.getAmplifier());
            json.name("probability").value(possible.probability());
            json.endObject();
        }
        json.endArray();
        json.endObject();
    }
}
