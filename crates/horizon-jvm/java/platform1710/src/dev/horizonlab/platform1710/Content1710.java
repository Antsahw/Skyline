package dev.horizonlab.platform1710;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What the mods' blocks and items look like, for the content carry-over: per block and metadata
 * value the icon of each face, the name, hardness, light and shape class; per item the icon, name
 * and sizes. 1.7.10's names are SRG, so a member is found by its signature where it is not
 * certain, and a member that is missing leaves its number out.
 */
final class Content1710 {
    private Content1710() {}

    /** Classes by name, each found once (asked for many times a tick: `type("...EntityLivingBase")` in each call). */
    private static final java.util.concurrent.ConcurrentHashMap<String, Class<?>> TYPES = new java.util.concurrent.ConcurrentHashMap<>();

    static Class<?> type(String name) throws ClassNotFoundException {
        Class<?> known = TYPES.get(name);
        if (known != null) return known;
        Class<?> found = Class.forName(name, false, Runtime1710.class.getClassLoader());
        TYPES.put(name, found);
        return found;
    }

    /**
     * The members found by name, by class: each looked for once. Looking walked up the classes with an exception for
     * each that has it not (an LOTR NPC's position: five), for every field of every entity every tick.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Object>>> MEMBERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static java.util.Optional<Object> member(Class<?> c, String key, java.util.function.Supplier<Object> find) {
        java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Object>> own = MEMBERS.computeIfAbsent(c, k -> new java.util.concurrent.ConcurrentHashMap<>());
        java.util.Optional<Object> known = own.get(key);
        if (known == null) {
            known = java.util.Optional.ofNullable(find.get());
            own.put(key, known);
        }
        return known;
    }

    /**
     * An item's name (getItemStackDisplayName) as a player would read it. One no language file has comes back as
     * its key: words of the mod's own in it are still better than a number ("Low_Voltage_Cable.name").
     */
    private static String shown(Object name) {
        if (!(name instanceof String said)) return null;
        String text = said.trim();
        if (!text.endsWith(".name")) return text;
        text = text.substring(0, text.length() - 5);
        return text.startsWith("item.") || text.startsWith("tile.") || text.indexOf('.') >= 0 ? null : text.replace('_', ' ');
    }

    static Method named(Class<?> c, String name, Class<?>... params) {
        if (c == null) return null;
        return (Method) member(c, "m:" + name + java.util.Arrays.toString(params), () -> namedNow(c, name, params)).orElse(null);
    }

    private static Method namedNow(Class<?> c, String name, Class<?>... params) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException e) {
                // the superclass
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** The field `name` of `c` or a class above it, found once. */
    static java.lang.reflect.Field fieldOf(Class<?> c, String name) {
        return (java.lang.reflect.Field) member(c, "f:" + name, () -> {
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = k.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException e) {
                    // the superclass
                } catch (Throwable t) {
                    return null;
                }
            }
            return null;
        }).orElse(null);
    }

    static Method bySignature(Class<?> c, Class<?> result, Class<?>... params) {
        if (c == null) return null;
        return (Method) member(c, "s:" + result + java.util.Arrays.toString(params), () -> bySignatureNow(c, result, params)).orElse(null);
    }

    private static Method bySignatureNow(Class<?> c, Class<?> result, Class<?>... params) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getReturnType() == result && java.util.Arrays.equals(m.getParameterTypes(), params)
                        && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    static Object call(Method m, Object on, Object... args) {
        if (m == null) return null;
        try {
            return m.invoke(on, args);
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean setField(Object on, String name, Object value) {
        if (on == null) return false;
        java.lang.reflect.Field f = fieldOf(on.getClass(), name);
        if (f == null) return false;
        try {
            f.set(on, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static Object field(Object on, String name) {
        if (on == null) return null;
        java.lang.reflect.Field f = fieldOf(on.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(on);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Weapons, tools and armour: `"gear":{"kind":"sword|pickaxe|axe|shovel|hoe|helmet|chestplate|leggings|boots",
     * "attack":n,"speed":n,"tier":n,"armor":n}` (attack from the item's attribute modifiers, speed and tier
     * from ItemTool, armour points and slot from ItemArmor).
     */
    private static void gear(StringBuilder out, Object it) {
        try {
            String kind = null;
            String[][] kinds = {{"ItemSword", "sword"}, {"ItemPickaxe", "pickaxe"}, {"ItemAxe", "axe"}, {"ItemSpade", "shovel"}, {"ItemHoe", "hoe"}};
            for (String[] k : kinds) {
                if (type("net.minecraft.item." + k[0]).isInstance(it)) {
                    kind = k[1];
                    break;
                }
            }
            Class<?> armor = type("net.minecraft.item.ItemArmor");
            StringBuilder g = new StringBuilder();
            if (armor.isInstance(it)) {
                Object slot = field(it, "field_77881_a");
                kind = new String[] {"helmet", "chestplate", "leggings", "boots"}[((Number) slot).intValue() & 3];
                g.append(",\"armor\":").append(field(it, "field_77879_b"));
            }
            // A bow (LOTR's mallorn bow): its draw time, arrow damage factor and the icons it is drawn with.
            Class<?> bowType = type("net.minecraft.item.ItemBow");
            // Ammunition of a mod's (LOTR's crossbow bolts, its poisoned arrows): what its bows or crossbows load.
            if (kind == null && !bowType.isInstance(it)) {
                String simple = it.getClass().getSimpleName();
                if (simple.contains("Bolt")) {
                    out.append(",\"ammo\":\"bolt\"");
                    return;
                }
                if (simple.contains("Arrow")) {
                    out.append(",\"ammo\":\"arrow\"");
                    return;
                }
            }
            if (kind == null && bowType.isInstance(it)) {
                kind = it.getClass().getSimpleName().contains("Crossbow") ? "crossbow" : "bow";
                int draw = 20;
                double damage = 1.0;
                List<String> pulls = new ArrayList<>();
                Method iconName = named(type("net.minecraft.util.IIcon"), "func_94215_i");
                for (Class<?> c = it.getClass(); c != null && c != bowType; c = c.getSuperclass()) {
                    for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        try {
                            f.setAccessible(true);
                            String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                            if (f.getType() == int.class && (n.contains("pull") || n.contains("draw"))) draw = f.getInt(it);
                            if ((f.getType() == double.class || f.getType() == float.class) && n.contains("damage")) damage = ((Number) f.get(it)).doubleValue();
                            if (f.getType().isArray() && f.getType().getComponentType().getName().equals("net.minecraft.util.IIcon")) {
                                Object[] icons = (Object[]) f.get(it);
                                if (icons != null) for (Object i : icons) if (i != null) pulls.add(String.valueOf(call(iconName, i)));
                            }
                        } catch (Throwable t) {
                            // left at the vanilla bow's
                        }
                    }
                }
                g.append(",\"draw\":").append(draw > 0 ? draw : 20).append(",\"damage\":").append(damage);
                if (!pulls.isEmpty()) {
                    g.append(",\"pulls\":[");
                    for (int i = 0; i < pulls.size(); i++) g.append(i > 0 ? "," : "").append(Runtime1710.quote(pulls.get(i)));
                    g.append(']');
                }
            }
            if (kind == null) return;
            Object mods = call(named(type("net.minecraft.item.Item"), "func_111205_h"), it);
            if (mods != null) {
                Object list = mods.getClass().getMethod("get", Object.class).invoke(mods, "generic.attackDamage");
                for (Object m : (Iterable<?>) list) {
                    Object amount = call(named(m.getClass(), "func_111164_d"), m);
                    if (amount instanceof Double d && Double.isFinite(d)) g.append(",\"attack\":").append(d);
                }
            }
            // A mod's own melee timing (LOTR's weapons: ticks between blows, and reach): the cooldown the item has here.
            if (!armor.isInstance(it)) {
                try {
                    Class<?> stats = type("lotr.common.item.LOTRWeaponStats");
                    Class<?> stackType = type("net.minecraft.item.ItemStack");
                    Object one = stackType.getConstructor(type("net.minecraft.item.Item"), int.class, int.class).newInstance(it, 1, 0);
                    if (Boolean.TRUE.equals(stats.getMethod("isMeleeWeapon", stackType).invoke(null, one))) {
                        Object ticks = stats.getMethod("getAttackTimePlayer", stackType).invoke(null, one);
                        if (ticks instanceof Integer t && t > 0) g.append(",\"cooldown\":").append(t);
                        Object reach = stats.getMethod("getMeleeReachFactor", stackType).invoke(null, one);
                        if (reach instanceof Float r && Float.isFinite(r)) g.append(",\"reach\":").append(r);
                    }
                } catch (ClassNotFoundException e) {
                    // no such mod
                } catch (Throwable t) {
                    // its timing unknown
                }
            }
            Class<?> tool = type("net.minecraft.item.ItemTool");
            if (tool.isInstance(it)) {
                Object speed = field(it, "field_77864_a");
                if (speed instanceof Float f && Float.isFinite(f)) g.append(",\"speed\":").append(f);
                Object material = call(named(tool, "func_150913_i"), it);
                Object tier = material == null ? null : call(named(material.getClass(), "func_77996_d"), material);
                if (tier instanceof Integer) g.append(",\"tier\":").append(tier);
            }
            if (armor.isInstance(it)) {
                // The worn model's texture (Forge's Item.getArmorTexture; its "_1"/"_2" says the layer).
                try {
                    Class<?> stack = type("net.minecraft.item.ItemStack");
                    Object one = stack.getConstructor(type("net.minecraft.item.Item"), int.class, int.class).newInstance(it, 1, 0);
                    Object slot = field(it, "field_77881_a");
                    Object texture = null;
                    for (java.lang.reflect.Method m : it.getClass().getMethods()) {
                        if (m.getName().equals("getArmorTexture") && m.getParameterCount() == 4) {
                            texture = m.invoke(it, one, null, slot, null);
                            break;
                        }
                    }
                    if (texture == null) {
                        Object material = field(it, "field_77878_bZ");
                        if (material != null) texture = "textures/models/armor/" + String.valueOf(material).toLowerCase(java.util.Locale.ROOT) + "_" + (((Number) slot).intValue() == 2 ? 2 : 1) + ".png";
                    }
                    if (texture != null) g.append(",\"worn\":").append(Runtime1710.quote(String.valueOf(texture)));
                } catch (Throwable t) {
                    // the template's armour is worn
                }
            }
            out.append(",\"gear\":{\"kind\":\"").append(kind).append('"').append(g).append('}');
        } catch (Throwable t) {
            // no gear data for this item
        }
    }

    /** The label of the item's creative tab (`CreativeTabs.getTabLabel`), or null. */
    private static String tabOf(Object it) {
        try {
            Object tab = call(named(type("net.minecraft.item.Item"), "func_77640_w"), it);
            if (tab == null) return null;
            Object label = call(named(tab.getClass(), "func_78013_b"), tab);
            return label == null ? null : String.valueOf(label);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * What each creative tab shows (`CreativeTabs.displayAllReleventItems`, what the game's own screen asks), by item: its
     * metadata values to the label of the tab they are on. A mod may put the variants of one item on several (Electrical
     * Age's cables, lamps and machines are two items on six tabs). The search and the inventory are no tabs of these.
     */
    private static java.util.Map<Object, java.util.Map<Integer, String>> shownOnTabs() {
        java.util.Map<Object, java.util.Map<Integer, String>> out = new java.util.IdentityHashMap<>();
        try {
            Class<?> tabs = type("net.minecraft.creativetab.CreativeTabs"), stack = type("net.minecraft.item.ItemStack");
            Object search = tabs.getField("field_78027_g").get(null), inventory = tabs.getField("field_78036_m").get(null);
            for (Object tab : (Object[]) tabs.getField("field_78032_a").get(null)) {
                if (tab == null || tab == search || tab == inventory) continue;
                try {
                    String label = String.valueOf(call(named(tabs, "func_78013_b"), tab));
                    List<Object> shown = new ArrayList<>();
                    named(tab.getClass(), "func_78018_a", List.class).invoke(tab, shown);
                    for (Object s : shown) {
                        if (s == null || !(call(named(stack, "func_77960_j"), s) instanceof Integer meta)) continue;
                        Object it = call(named(stack, "func_77973_b"), s);
                        if (it != null) out.computeIfAbsent(it, k -> new java.util.LinkedHashMap<>()).putIfAbsent(meta, label);
                    }
                } catch (Throwable t) {
                    System.err.println("[horizon] a creative tab was not read: " + t);
                }
            }
        } catch (Throwable t) {
            System.err.println("[horizon] the creative tabs were not read: " + t);
        }
        return out;
    }

    /** The tabs' own titles and icons, by label: `{"label":{"title":...,"icon":[id,meta]},...}`. */
    private static String tabsInfo() {
        StringBuilder out = new StringBuilder("{");
        try {
            Class<?> tabs = type("net.minecraft.creativetab.CreativeTabs"), stack = type("net.minecraft.item.ItemStack");
            for (Object tab : (Object[]) tabs.getField("field_78032_a").get(null)) {
                if (tab == null || tab.getClass().getName().startsWith("net.minecraft.")) continue;
                try {
                    String key = String.valueOf(call(named(tab.getClass(), "func_78024_c"), tab));
                    Object title = named(type("net.minecraft.util.StatCollector"), "func_74838_a", String.class).invoke(null, key);
                    StringBuilder one = new StringBuilder(Runtime1710.quote(String.valueOf(call(named(tabs, "func_78013_b"), tab)))).append(":{");
                    // (LOTR's tabs answer the title itself where the game asks for its key.)
                    if (title != null && !(title.equals(key) && key.startsWith("itemGroup."))) one.append("\"title\":").append(Runtime1710.quote(String.valueOf(title)));
                    Object icon = call(named(tab.getClass(), "func_151244_d"), tab);
                    Object name = icon == null ? null : nameOfItem(call(named(stack, "func_77973_b"), icon));
                    if (name != null) one.append(one.charAt(one.length() - 1) == '{' ? "" : ",").append("\"icon\":[").append(Runtime1710.quote(String.valueOf(name)))
                            .append(',').append(call(named(stack, "func_77960_j"), icon)).append(']');
                    out.append(out.length() > 1 ? "," : "").append(one).append('}');
                } catch (Throwable t) {
                    // named after its label
                }
            }
        } catch (Throwable t) {
            return "{}";
        }
        return out.append('}').toString();
    }

    /** The registry name of an item (`minecraft:stick`), or null. */
    static Object nameOfItem(Object it) throws Exception {
        Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        for (java.lang.reflect.Method m : registry.getClass().getMethods()) {
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) return m.invoke(registry, it);
        }
        return null;
    }

    private static String iconName(Method iconName, Object icon) {
        Object name = icon == null ? null : call(iconName, icon);
        String n = name == null ? null : String.valueOf(name);
        // Names this game has another for.
        if (n != null) for (String[] now : RENAMED) if (now[0].equals(n)) return now[1];
        return n;
    }

    /** 1.7.10's own textures under the names this game has them by (the rest: `modern_texture` of `content1710.rs`). */
    private static final String[][] RENAMED = {{"mob_spawner", "spawner"}, {"cobblestone_mossy", "mossy_cobblestone"},
            {"stonebrick_mossy", "mossy_stone_bricks"}, {"stonebrick_cracked", "cracked_stone_bricks"}, {"stonebrick_carved", "chiseled_stone_bricks"},
            {"portal", "nether_portal"}, {"ice_packed", "packed_ice"}, {"gold_horse_armor", "golden_horse_armor"}};

    /** The name of the creature a spawner or an egg of `meta` makes, in words ("Mordor Orc"), or null. */
    private static String creature(int meta) {
        Object entity;
        try {
            // LOTR numbers its own creatures (its spawn eggs' metadata is that number).
            entity = type("lotr.common.entity.LOTREntities").getMethod("getStringFromID", int.class).invoke(null, meta);
        } catch (Throwable t) {
            try {
                entity = call(named(type("net.minecraft.entity.EntityList"), "func_75617_a", int.class), null, meta);
            } catch (Throwable u) {
                return null;
            }
        }
        return entity == null ? null : String.valueOf(entity).replaceFirst("^[a-z]+\\.", "").replaceAll("(?<=[a-z])(?=[A-Z])", " ");
    }

    private static List<Object[]> registry(String getter) throws Exception {
        Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod(getter).invoke(null);
        Iterable<?> all = (Iterable<?>) registry.getClass().getMethod("typeSafeIterable").invoke(registry);
        Method nameOf = null;
        for (Method m : registry.getClass().getMethods()) {
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) nameOf = m;
        }
        List<Object[]> out = new ArrayList<>();
        for (Object entry : all) out.add(new Object[] {nameOf.invoke(registry, entry), entry});
        return out;
    }

    /**
     * Whether the game shows this block's item as a flat icon (a ladder, a pane, a vine, a rail), not as the block:
     * `RenderItem`'s own question (`RenderBlocks.renderItemIn3d`, which asks a mod's renderer for its render id). Not
     * for one with an item renderer of its own or a colour; plants and torches are made flat already.
     */
    private static boolean flatItem(Object asItem, int render, Object b, Constructor<?> newStack, java.util.Set<Integer> metas) {
        if (render == 0 || render == 1 || render == 2 || render == 6 || render == 61) return false;
        try {
            if (isPlant(b)) return false;
            Class<?> item = type("net.minecraft.item.Item"), stack = type("net.minecraft.item.ItemStack");
            Object s = newStack.newInstance(asItem, 1, 0);
            if (Boolean.TRUE.equals(named(type("net.minecraft.client.renderer.RenderBlocks"), "func_147739_a", int.class).invoke(null, render))) return false;
            for (int meta : metas) {
                Object colour = named(item, "func_82790_a", stack, int.class).invoke(asItem, newStack.newInstance(asItem, 1, meta), 0);
                if (colour instanceof Integer c && (c & 0xffffff) != 0xffffff) return false;
            }
            Class<?> kind = type("net.minecraftforge.client.IItemRenderer$ItemRenderType");
            Object inventory = kind.getField("INVENTORY").get(null);
            return type("net.minecraftforge.client.MinecraftForgeClient").getMethod("getItemRenderer", stack, kind).invoke(null, s, inventory) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The metadata values the item's own list (`Item.getSubItems`, the creative tab's) gives; empty when it gives none. */
    private static java.util.Set<Integer> listedMetas(Object it) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        try {
            List<Object> subs = new ArrayList<>();
            named(type("net.minecraft.item.Item"), "func_150895_a", type("net.minecraft.item.Item"), type("net.minecraft.creativetab.CreativeTabs"), List.class)
                    .invoke(it, it, null, subs);
            for (Object sub : subs) if (call(named(sub.getClass(), "func_77960_j"), sub) instanceof Integer m) out.add(m);
        } catch (Throwable t) {
            out.clear();
        }
        return out;
    }

    /** Every item: its registry name and itself. */
    static List<Object[]> items() throws Exception {
        return registry("getItemRegistry");
    }

    static String content() throws Exception {
        Class<?> block = type("net.minecraft.block.Block");
        Class<?> item = type("net.minecraft.item.Item");
        Class<?> icon = type("net.minecraft.util.IIcon");
        Class<?> stack = type("net.minecraft.item.ItemStack");
        Method iconName = named(icon, "func_94215_i");
        Method blockIcon = bySignature(block, icon, int.class, int.class);
        Method itemIcon = bySignature(item, icon, int.class);
        Method light = named(block, "func_149750_m");
        Method opaque = named(block, "func_149662_c");
        Method renderType = named(block, "func_149645_b");
        Method fullCube = named(block, "func_149686_d");
        Method displayName = named(item, "func_77653_i", stack);
        Constructor<?> newStack = stack.getConstructor(item, int.class, int.class);
        java.util.Set<String> blockMetas = new java.util.HashSet<>();
        Method itemOf = named(item, "func_150898_a", block);
        StringBuilder out = new StringBuilder("{\"blocks\":[");
        boolean firstBlock = true;
        for (Object[] entry : registry("getBlockRegistry")) {
            String id = String.valueOf(entry[0]);
            if (id.startsWith("minecraft:")) continue;
            Object b = entry[1];
            Object asItem = itemOf == null ? null : call(itemOf, null, b);
            if (!firstBlock) out.append(',');
            firstBlock = false;
            out.append("{\"id\":").append(Runtime1710.quote(id));
            Object hardness = field(b, "field_149782_v"), resistance = field(b, "field_149781_w");
            if (hardness instanceof Float h && Float.isFinite(h)) out.append(",\"hardness\":").append(hardness);
            if (resistance instanceof Float r2 && Float.isFinite(r2)) out.append(",\"resistance\":").append(resistance);
            // The step sound's name ("stone", "wood", "gravel"...): Block.field_149762_H, SoundType.field_150501_a.
            Object stepSound = field(b, "field_149762_H");
            Object soundName = stepSound == null ? null : field(stepSound, "field_150501_a");
            if (soundName != null) out.append(",\"sound\":").append(Runtime1710.quote(String.valueOf(soundName)));
            // Forge's harvest tool of the block ("pickaxe", "axe", "shovel").
            Object harvest = call(named(block, "getHarvestTool", int.class), b, 0);
            if (harvest != null) out.append(",\"tool\":").append(Runtime1710.quote(String.valueOf(harvest)));
            // Its material needs no tool (leaves, plants, litter, cloth): any hand or blade breaks it at its hardness.
            Object material = field(b, "field_149764_J");
            Object free = material == null ? null : call(named(material.getClass(), "func_76229_l"), material);
            if (Boolean.TRUE.equals(free)) out.append(",\"free\":true");
            Object level = call(named(block, "getHarvestLevel", int.class), b, 0);
            if (level instanceof Integer lv && lv >= 0 && lv <= 3) out.append(",\"level\":").append(lv);
            if (asItem != null) {
                String tab = tabOf(asItem);
                if (tab != null) out.append(",\"tab\":").append(Runtime1710.quote(tab));
                int burns = Machines1710.burns(newStack.newInstance(asItem, 1, 0));
                if (burns > 0) out.append(",\"fuel\":").append(burns);
            }
            Object l = call(light, b);
            if (l != null) out.append(",\"light\":").append(l);
            Object o = call(opaque, b);
            if (o != null) out.append(",\"opaque\":").append(o);
            Object f = call(fullCube, b);
            if (f != null) out.append(",\"full\":").append(f);
            Object r = call(renderType, b);
            if (r != null) out.append(",\"render\":").append(r);
            String tint = tintOf(b);
            if (tint != null) out.append(",\"tint\":").append(Runtime1710.quote(tint));
            if (isPlant(b)) out.append(",\"plant\":true");
            // The colour of its item (grass in the hand is green as it is on the ground): the block's, else its item's.
            Object itemColour = call(named(block, "func_149741_a", int.class), b, 0);
            if (!(itemColour instanceof Integer c0) || (c0 & 0xffffff) == 0xffffff) {
                itemColour = null;
                try {
                    if (asItem != null) itemColour = named(item, "func_82790_a", stack, int.class).invoke(asItem, newStack.newInstance(asItem, 1, 0), 0);
                } catch (Throwable t) {
                    // no colour of its own
                }
            }
            if (itemColour instanceof Integer c && (c & 0xffffff) != 0xffffff) out.append(",\"itemColor\":").append(c & 0xffffff);
            out.append(",\"class\":").append(Runtime1710.quote(b.getClass().getName()));
            out.append(",\"metas\":[");
            // The metadata values with the same six faces are one block here: the first is listed, with the others.
            java.util.LinkedHashMap<String, List<Integer>> looks = new java.util.LinkedHashMap<>();
            boolean needBounds = !Boolean.TRUE.equals(f) || !Integer.valueOf(0).equals(r);
            double[][][] boxes = needBounds ? World1710.bounds(id) : new double[16][][];
            // Drawn by its tile's renderer alone (`Tiles1710`): the block itself shows nothing, and hides nothing behind it.
            boolean byTile = Integer.valueOf(-1).equals(r) && Tiles1710.drawnByTile(b);
            if (byTile) for (double[][] of : boxes) if (of != null) for (double[] box : of)
                if (box[0] <= 0.001 && box[1] <= 0.001 && box[2] <= 0.001 && box[3] >= 0.999 && box[4] >= 0.999 && box[5] >= 0.999) box[4] = 0.99;
            for (int meta = 0; meta < 16; meta++) {
                StringBuilder faces = new StringBuilder("[");
                for (int side = 0; side < 6; side++) {
                    String n = byTile ? "redstone_dust_overlay" : iconName(iconName, call(blockIcon, b, side, meta));
                    faces.append(side > 0 ? "," : "").append(n == null ? "null" : Runtime1710.quote(n));
                }
                faces.append(']');
                double[][] box = boxes[meta];
                boolean[] pass = needBounds ? World1710.PASSABLE.get(id) : null;
                // A fence gate is drawn as a gate (its facing and whether it is open), and is open to walk through when open.
                boolean gate = b.getClass().getName().endsWith("FenceGate");
                String lookKey = faces + (box == null ? "" : "|" + java.util.Arrays.deepToString(box)) + (gate ? ((meta & 4) != 0 ? "~pass" : "") + "~g" + (meta & 7) : (pass != null && pass[meta] ? "~pass" : ""));
                looks.computeIfAbsent(lookKey, k -> new ArrayList<>()).add(meta);
            }
            for (List<Integer> metas : looks.values()) for (int mm : metas) blockMetas.add(id + "|" + mm);
            java.util.Set<Integer> listedMetas = asItem == null || tabOf(asItem) == null ? java.util.Set.of() : listedMetas(asItem);
            boolean flatItem = !listedMetas.isEmpty() && r instanceof Integer kind && flatItem(asItem, kind, b, newStack, listedMetas);
            boolean firstMeta = true;
            for (java.util.Map.Entry<String, List<Integer>> look : looks.entrySet()) {
                int meta = look.getValue().get(0);
                if (!firstMeta) out.append(',');
                firstMeta = false;
                String name = null;
                if (asItem != null) {
                    Object s = newStack.newInstance(asItem, 1, meta);
                    Object n = shown(call(displayName, asItem, s));
                    name = n == null ? null : String.valueOf(n);
                }
                String key = look.getKey();
                int gateAt = key.lastIndexOf("~g");
                String gateTag = "";
                if (gateAt >= 0 && gateAt >= key.length() - 4) {
                    gateTag = key.substring(gateAt + 2);
                    key = key.substring(0, gateAt);
                }
                boolean passable = key.endsWith("~pass");
                if (passable) key = key.substring(0, key.length() - 5);
                String[] parts = key.split("\\|", 2);
                out.append("{\"meta\":").append(meta).append(",\"faces\":").append(parts[0])
                        .append(",\"also\":").append(look.getValue());
                if (passable) out.append(",\"pass\":true");
                if (!gateTag.isEmpty()) out.append(",\"gate\":").append(gateTag);
                if (parts.length > 1) out.append(",\"boxes\":").append(parts[1]);
                if (name != null) out.append(",\"name\":").append(Runtime1710.quote(name));
                // Its item with an icon of its own (LOTR's reeds: a bundle, not the stalk the block draws).
                if (asItem != null) {
                    String own = iconName(iconName, call(itemIcon, asItem, meta));
                    if (own != null && (flatItem || !parts[0].contains(Runtime1710.quote(own)))) out.append(",\"itemIcon\":").append(Runtime1710.quote(own));
                    // A look its item's own list doesn't give (a ladder on each wall, a log lying): not one of the creative tab's.
                    if (!listedMetas.isEmpty() && look.getValue().stream().noneMatch(listedMetas::contains)) out.append(",\"listed\":false");
                }
                // A player's break of it is its own code's (Electrical Age takes one part off a cell, and drops it).
                if (World1710.breaksItself(b, meta)) out.append(",\"ownBreak\":true");
                // What breaking it drops: Block.func_149650_a (the item), func_149692_a (its damage), func_149745_a (the count).
                try {
                    Object dropped = named(block, "func_149650_a", int.class, java.util.Random.class, int.class).invoke(b, meta, new java.util.Random(1), 0);
                    if (dropped == null) {
                        out.append(",\"drop\":null");
                    } else {
                        Object dropName = nameOfItem(dropped);
                        Object damage = named(block, "func_149692_a", int.class).invoke(b, meta);
                        Object count = named(block, "func_149745_a", java.util.Random.class).invoke(b, new java.util.Random(1));
                        if (dropName != null) {
                            out.append(",\"drop\":[").append(Runtime1710.quote(String.valueOf(dropName))).append(',').append(damage).append(',').append(count).append(']');
                        }
                    }
                } catch (Throwable t) {
                    // drops itself
                }
                out.append('}');
            }
            out.append("]}");
        }
        out.append("],\"tabs\":").append(tabsInfo()).append(",\"items\":[");
        java.util.Map<Object, java.util.Map<Integer, String>> onTabs = shownOnTabs();
        boolean firstItem = true;
        Class<?> itemBlock = type("net.minecraft.item.ItemBlock");
        Class<?> tabs = type("net.minecraft.creativetab.CreativeTabs");
        for (Object[] entry : registry("getItemRegistry")) {
            String id = String.valueOf(entry[0]);
            Object it = entry[1];
            if (id.startsWith("minecraft:")) continue;
            if (itemBlock.isInstance(it)) {
                // A block item with variants no block metadata stands for (Electrical Age's cables, sockets...):
                // items of their own, placed by the runtime.
                // By the tab each is on ("" for none), an entry a tab: their names are their metadata's, whichever entry they are in.
                java.util.Map<String, List<String>> extra = new java.util.LinkedHashMap<>();
                java.util.Map<Integer, String> on = onTabs.get(it);
                int extras = 0;
                try {
                    List<Object> subs = new ArrayList<>();
                    named(item, "func_150895_a", item, tabs, List.class).invoke(it, it, null, subs);
                    for (Object sub : subs) {
                        int meta = (Integer) call(named(stack, "func_77960_j"), sub);
                        // A block's metadata stands for the item's, unless the item is the block whatever its own is (a spawner of
                        // each creature: `Item.getMetadata` answers 0).
                        boolean spawner = it.getClass().getSimpleName().contains("MobSpawner");
                        if (!spawner && blockMetas.contains(id + "|" + meta)) continue;
                        Object icon0 = call(itemIcon, it, meta);
                        Object name = shown(call(displayName, it, sub));
                        String tab = on == null ? tabOf(it) : on.get(meta);
                        if (spawner) {
                            // Drawn as the block ("block"); a content maker that does not know that shows bars.
                            String of = creature(meta);
                            if (of == null) continue;
                            extra.computeIfAbsent(tab == null ? "" : tab, k -> new ArrayList<>()).add("{\"meta\":" + meta + ",\"block\":true,\"icon\":\"lotr:gateIronBars\",\"name\":"
                                    + Runtime1710.quote(of + " Spawner") + "}");
                            if (++extras >= 3000) break;
                            continue;
                        }
                        extra.computeIfAbsent(tab == null ? "" : tab, k -> new ArrayList<>()).add("{\"meta\":" + meta + ",\"icon\":" + (iconName(iconName, icon0) == null ? "null" : Runtime1710.quote(iconName(iconName, icon0)))
                                + (name == null ? "" : ",\"name\":" + Runtime1710.quote(String.valueOf(name))) + "}");
                        if (++extras >= 3000) break;
                    }
                } catch (Throwable t) {
                    extra.clear();
                }
                for (java.util.Map.Entry<String, List<String>> e : extra.entrySet()) {
                    if (!firstItem) out.append(',');
                    firstItem = false;
                    out.append("{\"id\":").append(Runtime1710.quote(id)).append(e.getKey().isEmpty() ? "" : ",\"tab\":" + Runtime1710.quote(e.getKey())).append(",\"variant\":true,\"class\":")
                            .append(Runtime1710.quote(it.getClass().getName())).append(",\"metas\":[").append(String.join(",", e.getValue())).append("]}");
                }
                continue;
            }
            if (!firstItem) out.append(',');
            firstItem = false;
            java.util.Map<Integer, String> on = onTabs.get(it);
            int entryAt = out.length();
            out.append("{\"id\":").append(Runtime1710.quote(id));
            out.append(",\"class\":").append(Runtime1710.quote(it.getClass().getName()));
            String itemTab = tabOf(it);
            Object max = field(it, "field_77777_bU");
            if (max != null) out.append(",\"max\":").append(max);
            Object damage = call(named(item, "func_77612_l"), it);
            if (damage != null) out.append(",\"damage\":").append(damage);
            // Food: hunger and saturation (ItemFood.func_150905_g / func_150906_h).
            Class<?> food = type("net.minecraft.item.ItemFood");
            if (food.isInstance(it)) {
                Object heal = call(named(food, "func_150905_g", stack), it, newStack.newInstance(it, 1, 0));
                Object sat = call(named(food, "func_150906_h", stack), it, newStack.newInstance(it, 1, 0));
                if (heal instanceof Integer && sat instanceof Float f && Float.isFinite(f)) {
                    out.append(",\"food\":[").append(heal).append(',').append(sat).append(']');
                }
            }
            int burns = Machines1710.burns(newStack.newInstance(it, 1, 0));
            if (burns > 0) out.append(",\"fuel\":").append(burns);
            gear(out, it);
            // All its metadata by the tab they are on, an entry a tab. The first drawn keeps the item's plain name, as when all
            // were one entry; the others' are of their metadata ("variant").
            String entry0 = out.substring(entryAt);
            out.setLength(entryAt);
            java.util.Map<String, StringBuilder> byTab = new java.util.LinkedHashMap<>();
            String plain = null;
            List<String> seen = new ArrayList<>();
            // The metadata values to list: 0..15, and the ones the item's own sub-item list gives (Electrical
            // Age's components are one item with metadata in the thousands).
            java.util.TreeSet<Integer> wanted = new java.util.TreeSet<>();
            if (!(damage instanceof Integer d0 && d0 > 0)) for (int meta = 0; meta < 16; meta++) wanted.add(meta);
            else wanted.add(0);
            java.util.Set<Integer> listed = new java.util.HashSet<>();
            try {
                List<Object> subs = new ArrayList<>();
                named(item, "func_150895_a", item, tabs, List.class).invoke(it, it, null, subs);
                for (Object sub : subs) {
                    Object m = call(named(stack, "func_77960_j"), sub);
                    if (m instanceof Integer mi && mi >= 0 && wanted.size() < 3000) {
                        wanted.add(mi);
                        listed.add(mi);
                    }
                }
            } catch (Throwable t) {
                // the item lists none
            }
            for (int meta : wanted) {
                String n = iconName(iconName, call(itemIcon, it, meta));
                // Listed sub-items are all kept (the recipes name them); the others only when their icon is new.
                String key = listed.contains(meta) ? "#" + meta : String.valueOf(n);
                if (seen.contains(key)) continue;
                seen.add(key);
                String tab = on == null ? itemTab : on.get(meta);
                // One the mod does not list, of an item it lists: on none, as in its own game; with the tab when it lists none.
                StringBuilder one = byTab.computeIfAbsent(tab == null ? "" : tab, k -> new StringBuilder());
                int oneAt = one.length();
                if (oneAt > 0) one.append(',');
                Object s = newStack.newInstance(it, 1, meta);
                Object name = shown(call(displayName, it, s));
                // The creature a spawn egg makes: picking one of them gives this egg.
                String spawns = null;
                if (n == null && it.getClass().getSimpleName().contains("Spawn")) {
                    // A spawn egg or structure spawner: "Spawn " and the entity's name, as the game names its own.
                    Object entity = null;
                    try {
                        // LOTR numbers its own creatures (its spawn eggs' metadata is that number).
                        entity = type("lotr.common.entity.LOTREntities").getMethod("getStringFromID", int.class).invoke(null, meta);
                    } catch (Throwable t) {
                        entity = call(named(type("net.minecraft.entity.EntityList"), "func_75617_a", int.class), null, meta);
                    }
                    if (entity != null) name = "Spawn " + String.valueOf(entity).replaceFirst("^[a-z]+\\.", "");
                    if (entity != null && it.getClass().getSimpleName().contains("SpawnEgg")) spawns = String.valueOf(entity);
                }
                one.append("{\"meta\":").append(meta).append(",\"icon\":")
                        .append(n == null ? "null" : Runtime1710.quote(n));
                if (spawns != null) one.append(",\"spawns\":").append(Runtime1710.quote(spawns));
                boolean drawn = n != null;
                if (n == null) {
                    // No icon of its own (a spawn egg): its colours, as the game tints its two layers.
                    Object c0 = call(named(item, "func_82790_a", stack, int.class), it, s, 0);
                    Object c1 = call(named(item, "func_82790_a", stack, int.class), it, s, 1);
                    if (c0 instanceof Integer && c1 instanceof Integer && !(c0.equals(16777215) && c1.equals(16777215))) {
                        one.append(",\"tints\":[").append(c0).append(',').append(c1).append(']');
                        drawn = true;
                    }
                }
                if (name != null) one.append(",\"name\":").append(Runtime1710.quote(String.valueOf(name)));
                one.append('}');
                if (!drawn) one.setLength(oneAt);
                else if (plain == null) plain = tab == null ? "" : tab;
            }
            List<String> entries = new ArrayList<>();
            if (plain != null) entries.add(plain);
            for (String tab : byTab.keySet()) if (!tab.equals(plain) && byTab.get(tab).length() > 0) entries.add(tab);
            if (entries.isEmpty()) {
                entries.add("");
                byTab.put("", new StringBuilder());
            }
            for (String tab : entries) {
                if (out.charAt(out.length() - 1) == '}') out.append(',');
                out.append(entry0);
                if (!tab.isEmpty()) out.append(",\"tab\":").append(Runtime1710.quote(tab));
                if (!tab.equals(entries.get(0))) out.append(",\"variant\":true");
                out.append(",\"metas\":[").append(byTab.get(tab)).append("]}");
            }
        }
        out.append("],\"biomes\":");
        try {
            out.append(biomes());
        } catch (Throwable t) {
            out.append("[]");
        }
        out.append(",\"entities\":");
        try {
            out.append(entityNames());
        } catch (Throwable t) {
            out.append("[]");
        }
        out.append(",\"bodies\":");
        try {
            out.append(bodies());
        } catch (Throwable t) {
            out.append("{}");
        }
        out.append(",\"eggs\":");
        try {
            out.append(eggs());
        } catch (Throwable t) {
            out.append("{}");
        }
        out.append(",\"recipes\":");
        try {
            out.append(recipes(item, stack));
        } catch (Throwable t) {
            out.append("[]");
        }
        return out.append("}").toString();
    }


    /** Whether the block is a plant (a bush's class: grass, flowers, saplings; the mods' own draw them with a renderer of theirs). */
    private static boolean isPlant(Object b) {
        try {
            return type("net.minecraft.block.BlockBush").isInstance(b);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object[] tintProbes;

    /**
     * How the game colours a block by its biome, found as the game does: the block's `colorMultiplier` asked in two biomes
     * of different colours. `grass` or `foliage` when it follows that colour, `#rrggbb` when it is one colour, else `null`
     * (white: not tinted).
     */
    static String tintOf(Object b) {
        try {
            Class<?> access = type("net.minecraft.world.IBlockAccess");
            Class<?> base = type("net.minecraft.world.biome.BiomeGenBase");
            Method colour = named(type("net.minecraft.block.Block"), "func_149720_d", access, int.class, int.class, int.class);
            Method grass = named(base, "func_150558_b", int.class, int.class, int.class);
            Method foliage = named(base, "func_150571_c", int.class, int.class, int.class);
            if (colour == null || grass == null || foliage == null) return null;
            if (tintProbes == null) {
                java.util.List<Object> picked = new java.util.ArrayList<>();
                java.util.Set<Integer> colours = new java.util.HashSet<>();
                for (java.lang.reflect.Field f : base.getDeclaredFields()) {
                    if (f.getType() == base.arrayType() && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        for (Object biome : (Object[]) f.get(null)) {
                            if (biome == null || picked.size() >= 2) continue;
                            if (colours.add((Integer) grass.invoke(biome, 0, 64, 0))) picked.add(biome);
                        }
                        break;
                    }
                }
                tintProbes = picked.toArray();
            }
            int[] got = new int[tintProbes.length];
            boolean grassLike = true, foliageLike = true, white = true;
            for (int i = 0; i < tintProbes.length; i++) {
                Object biome = tintProbes[i];
                Object world = java.lang.reflect.Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access}, (proxy, method, args) -> {
                    if (method.getName().equals("func_72807_a")) return biome;
                    Class<?> back = method.getReturnType();
                    if (back == boolean.class) return false;
                    if (back == int.class) return 0;
                    if (back == float.class) return 0f;
                    if (back == double.class) return 0d;
                    if (back == long.class) return 0L;
                    return null;
                });
                got[i] = (Integer) colour.invoke(b, world, 0, 64, 0) & 0xffffff;
                int g = (Integer) grass.invoke(biome, 0, 64, 0) & 0xffffff;
                int f = (Integer) foliage.invoke(biome, 0, 64, 0) & 0xffffff;
                if (got[i] != 0xffffff) white = false;
                if (got[i] != g) grassLike = false;
                if (got[i] != f) foliageLike = false;
            }
            if (white || got.length == 0) return null;
            if (grassLike) return "grass";
            if (foliageLike) return "foliage";
            boolean constant = true;
            for (int c : got) if (c != got[0]) constant = false;
            if (constant) return String.format("#%06x", got[0]);
            // Follows the biome some other way (a mod's own averaging): the nearer of the two.
            long grassGap = 0, foliageGap = 0;
            for (int i = 0; i < got.length; i++) {
                int g = (Integer) grass.invoke(tintProbes[i], 0, 64, 0) & 0xffffff;
                int f = (Integer) foliage.invoke(tintProbes[i], 0, 64, 0) & 0xffffff;
                for (int sh = 0; sh < 24; sh += 8) {
                    long dg = ((got[i] >> sh) & 255) - ((g >> sh) & 255), df = ((got[i] >> sh) & 255) - ((f >> sh) & 255);
                    grassGap += dg * dg;
                    foliageGap += df * df;
                }
            }
            return grassGap <= foliageGap ? "grass" : "foliage";
        } catch (Throwable t) {
            return null;
        }
    }

    /** The mods' living entities by the name `EntityList` has them (`lotr.Hobbit`: a mod's has its prefix and a dot). */
    private static String entityNames() throws Exception {
        Class<?> list = type("net.minecraft.entity.EntityList");
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        java.lang.reflect.Field f = list.getDeclaredField("field_75625_b");
        f.setAccessible(true);
        java.util.Map<?, ?> map = (java.util.Map<?, ?>) f.get(null);
        StringBuilder out = new StringBuilder("[");
        for (java.util.Map.Entry<?, ?> e : map.entrySet()) {
            String name = String.valueOf(e.getKey());
            if (name.indexOf('.') < 0 || !(e.getValue() instanceof Class<?> c)) continue;
            if (!living.isAssignableFrom(c) || java.lang.reflect.Modifier.isAbstract(c.getModifiers())) continue;
            if (out.length() > 1) out.append(',');
            out.append(Runtime1710.quote(name));
        }
        return out.append(']').toString();
    }

    private static Object bodyWorld;

    /** A world to make one mob in to read its body: the game's loaded one, else a world of the game's own class
     *  made without its constructor, with the parts mobs' constructors read (random, profiler, a provider, world
     *  info, side). Nothing is spawned in it. */
    private static Object bodyWorld() {
        try {
            if (World1710.worldObject() != null) return World1710.worldObject();
            if (bodyWorld != null) return bodyWorld;
            Class<?> ws = type("net.minecraft.world.WorldServer");
            java.lang.reflect.Field theUnsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            Object w = unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, ws);
            Class<?> wc = type("net.minecraft.world.World");
            setField(w, wc, "field_73012_v", new java.util.Random(1)); // rand
            setField(w, wc, "field_72984_F", type("net.minecraft.profiler.Profiler").getConstructor().newInstance()); // theProfiler
            setField(w, wc, "field_72995_K", false); // isRemote
            setField(w, wc, "field_72996_f", new java.util.ArrayList<>()); // loadedEntityList
            setField(w, wc, "field_73010_i", new java.util.ArrayList<>()); // playerEntities
            Object provider = type("net.minecraft.world.WorldProviderSurface").getConstructor().newInstance();
            setField(w, wc, "field_73011_w", provider); // provider
            Class<?> settings = type("net.minecraft.world.WorldSettings");
            Class<?> gameType = type("net.minecraft.world.WorldSettings$GameType");
            Class<?> worldType = type("net.minecraft.world.WorldType");
            Object survival = gameType.getMethod("valueOf", String.class).invoke(null, "SURVIVAL");
            Object normal = worldType.getField("field_77137_b").get(null);
            Object s = settings.getConstructor(long.class, gameType, boolean.class, boolean.class, worldType).newInstance(1L, survival, false, false, normal);
            Object info = type("net.minecraft.world.storage.WorldInfo").getConstructor(settings, String.class).newInstance(s, "bodies");
            setField(w, wc, "field_72986_A", info); // worldInfo
            try {
                Content1710.named(provider.getClass(), "func_76558_a", wc).invoke(provider, w); // registerWorld
            } catch (Throwable t) {
                // a provider without its world
            }
            return bodyWorld = w;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void setField(Object on, Class<?> owner, String name, Object value) {
        try {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(on, value);
        } catch (Throwable t) {
            // left as it is
        }
    }

    /** Each mod mob's spawn egg as its game draws it: the egg and its spots (`spawn_egg`, `spawn_egg_overlay`, as the
     *  packs give them) tinted by the egg's two colours, as `{name: base64 RGBA, size}`. The colours are the game's
     *  egg list's (`EntityList.entityEggs`), or a mod's own egg list of the same kind (a static map in its
     *  `<mod>.common.entity.<MOD>Entities` of objects with `primaryColor`/`secondaryColor`, as LOTR keeps them). */
    private static String eggs() throws Exception {
        Class<?> list = type("net.minecraft.entity.EntityList");
        java.util.Map<?, ?> names = (java.util.Map<?, ?>) staticField(list, "field_75626_c");
        java.util.Map<?, ?> byId = (java.util.Map<?, ?>) staticField(list, "field_75623_d");
        java.util.Map<String, int[]> colours = new java.util.HashMap<>();
        // The game's own egg list: by global id.
        for (Object info : ((java.util.Map<?, ?>) staticField(list, "field_75627_a")).values()) {
            Object c = byId.get(field(info, "field_75613_a"));
            Object name = c == null ? null : names.get(c);
            if (name != null) colours.put(String.valueOf(name), new int[] {((Number) field(info, "field_75611_b")).intValue(), ((Number) field(info, "field_75612_c")).intValue()});
        }
        // Mods' own egg lists.
        java.util.Set<String> holders = new java.util.HashSet<>();
        for (Object c : names.keySet()) {
            String n = ((Class<?>) c).getName();
            int dot = n.indexOf('.');
            if (dot <= 0 || n.startsWith("net.minecraft.")) continue;
            String root = n.substring(0, dot);
            holders.add(root + ".common.entity." + root.toUpperCase(java.util.Locale.ROOT) + "Entities");
            holders.add(root + ".common.entity." + Character.toUpperCase(root.charAt(0)) + root.substring(1) + "Entities");
        }
        for (String holder : holders) {
            Class<?> h;
            try {
                h = Class.forName(holder, false, Content1710.class.getClassLoader());
            } catch (Throwable t) {
                continue;
            }
            java.util.Map<Object, Class<?>> classes = new java.util.HashMap<>();
            java.util.List<java.util.Map<?, ?>> eggLists = new java.util.ArrayList<>();
            for (java.lang.reflect.Field f : h.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) || !java.util.Map.class.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                java.util.Map<?, ?> m = (java.util.Map<?, ?>) f.get(null);
                if (m == null || m.isEmpty()) continue;
                Object v = m.values().iterator().next();
                Object k = m.keySet().iterator().next();
                if (v instanceof Class<?>) {
                    for (java.util.Map.Entry<?, ?> e : m.entrySet()) classes.put(e.getKey(), (Class<?>) e.getValue());
                } else if (k instanceof Class<?> && v instanceof Integer) {
                    // Class → id (LOTR's `classToIDMapping`): turned round.
                    for (java.util.Map.Entry<?, ?> e : m.entrySet()) classes.put(e.getValue(), (Class<?>) e.getKey());
                } else if (v != null && hasInt(v, "primaryColor") && hasInt(v, "secondaryColor")) {
                    eggLists.add(m);
                }
            }
            for (java.util.Map<?, ?> eggs : eggLists) {
                for (java.util.Map.Entry<?, ?> e : eggs.entrySet()) {
                    Class<?> c = classes.get(e.getKey());
                    Object name = c == null ? null : names.get(c);
                    if (name == null) continue;
                    colours.putIfAbsent(String.valueOf(name), new int[] {intOf(e.getValue(), "primaryColor"), intOf(e.getValue(), "secondaryColor")});
                }
            }
        }
        // The egg's two layers from the client's resources (with the packs over them).
        java.awt.image.BufferedImage base = image("minecraft", "textures/items/spawn_egg.png");
        java.awt.image.BufferedImage spots = image("minecraft", "textures/items/spawn_egg_overlay.png");
        StringBuilder out = new StringBuilder("{");
        if (base == null || spots == null) return "{}";
        int w = base.getWidth(), h = base.getHeight();
        for (java.util.Map.Entry<String, int[]> e : colours.entrySet()) {
            byte[] rgba = new byte[w * h * 4];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int px = tint(base.getRGB(x, y), e.getValue()[0]);
                    int over = x < spots.getWidth() && y < spots.getHeight() ? tint(spots.getRGB(x, y), e.getValue()[1]) : 0;
                    int oa = over >>> 24;
                    if (oa > 0) {
                        int ba = px >>> 24;
                        int a = oa + ba * (255 - oa) / 255;
                        int r = (((over >> 16) & 255) * oa + ((px >> 16) & 255) * ba * (255 - oa) / 255) / Math.max(1, a);
                        int g = (((over >> 8) & 255) * oa + ((px >> 8) & 255) * ba * (255 - oa) / 255) / Math.max(1, a);
                        int b = ((over & 255) * oa + (px & 255) * ba * (255 - oa) / 255) / Math.max(1, a);
                        px = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                    int i = (y * w + x) * 4;
                    rgba[i] = (byte) (px >> 16);
                    rgba[i + 1] = (byte) (px >> 8);
                    rgba[i + 2] = (byte) px;
                    rgba[i + 3] = (byte) (px >>> 24);
                }
            }
            if (out.length() > 1) out.append(',');
            out.append(Runtime1710.quote(e.getKey())).append(":[").append(w).append(',').append(h).append(",\"")
                    .append(java.util.Base64.getEncoder().encodeToString(rgba)).append("\"]");
        }
        return out.append('}').toString();
    }

    private static int tint(int argb, int rgb) {
        int r = ((argb >> 16) & 255) * ((rgb >> 16) & 255) / 255, g = ((argb >> 8) & 255) * ((rgb >> 8) & 255) / 255, b = (argb & 255) * (rgb & 255) / 255;
        return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    private static boolean hasInt(Object o, String name) {
        try {
            java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
            return f.getType() == int.class;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int intOf(Object o, String name) throws Exception {
        java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(o);
    }

    private static Object staticField(Class<?> c, String name) throws Exception {
        java.lang.reflect.Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    /** A texture of the client's resources (its packs over the mods' and the game's), or null. */
    private static java.awt.image.BufferedImage image(String domain, String path) {
        try {
            Object mc = named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object resources = named(mc.getClass(), "func_110442_L").invoke(mc);
            Object location = type("net.minecraft.util.ResourceLocation").getConstructor(String.class, String.class).newInstance(domain, path);
            Object resource = named(resources.getClass(), "func_110536_a", location.getClass()).invoke(resources, location);
            try (java.io.InputStream in = (java.io.InputStream) named(resource.getClass(), "func_110527_b").invoke(resource)) {
                return javax.imageio.ImageIO.read(in);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** Each of the mods' living entities' own body, as one made (without a world) has it: hitbox width and height,
     *  eye height, max health, armour, spawn category and fire immunity. One that can't be made without a world is
     *  left out (its type keeps its template's). */
    private static String bodies() throws Exception {
        Class<?> list = type("net.minecraft.entity.EntityList");
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        Class<?> world = type("net.minecraft.world.World");
        Class<?> entity = type("net.minecraft.entity.Entity");
        Class<?> mob = type("net.minecraft.entity.monster.IMob");
        Class<?> animal = type("net.minecraft.entity.passive.EntityAnimal");
        Class<?> water = type("net.minecraft.entity.passive.EntityWaterMob");
        Class<?> ambient = type("net.minecraft.entity.passive.EntityAmbientCreature");
        java.lang.reflect.Field f = list.getDeclaredField("field_75625_b");
        f.setAccessible(true);
        java.util.Map<?, ?> map = (java.util.Map<?, ?>) f.get(null);
        java.lang.reflect.Field width = entity.getDeclaredField("field_70130_N");
        java.lang.reflect.Field height = entity.getDeclaredField("field_70131_O");
        width.setAccessible(true);
        height.setAccessible(true);
        Method eyes = named(entity, "func_70047_e");
        Method fire = named(entity, "func_70045_F");
        Method health = named(living, "func_110138_aP");
        Method armour = named(living, "func_70658_aO");
        StringBuilder out = new StringBuilder("{");
        for (java.util.Map.Entry<?, ?> e : map.entrySet()) {
            String name = String.valueOf(e.getKey());
            if (name.indexOf('.') < 0 || !(e.getValue() instanceof Class<?> c)) continue;
            if (!living.isAssignableFrom(c) || java.lang.reflect.Modifier.isAbstract(c.getModifiers())) continue;
            try {
                // Made as the game makes it (its constructor sets its size), in a world: the game's own when one is
                // loaded, else a stand-in world (`bodyWorld`) with what constructors read of one.
                Object one;
                try {
                    one = c.getConstructor(world).newInstance((Object) null);
                } catch (Throwable noWorld) {
                    Object w = bodyWorld();
                    if (w == null) throw noWorld;
                    one = c.getConstructor(world).newInstance(w);
                }
                float w = width.getFloat(one), h = height.getFloat(one);
                float eye = ((Number) eyes.invoke(one)).floatValue();
                if (!(w > 0 && h > 0 && w <= 64 && h <= 64)) continue;
                eye = Math.max(0.05f, Math.min(eye, h));
                String category = mob.isAssignableFrom(c) ? "monster"
                        : water.isAssignableFrom(c) ? "water_creature"
                        : ambient.isAssignableFrom(c) ? "ambient"
                        : animal.isAssignableFrom(c) ? "creature" : "creature";
                if (out.length() > 1) out.append(',');
                out.append(Runtime1710.quote(name)).append(":[").append(w).append(',').append(h).append(',').append(eye).append(',')
                        .append(((Number) health.invoke(one)).floatValue()).append(',').append(((Number) armour.invoke(one)).intValue())
                        .append(',').append(Runtime1710.quote(category)).append(',').append(Boolean.TRUE.equals(fire.invoke(one)))
                        .append(',').append(((Number) named(entity, "func_70042_X").invoke(one)).doubleValue()).append(']');
            } catch (Throwable t) {
                // not without a world: its template's body
            }
        }
        return out.append('}').toString();
    }

    /** The biomes of the game: id, name, climate, the class, and the colours the game gives them. */
    private static String biomes() throws Exception {
        Class<?> base = type("net.minecraft.world.biome.BiomeGenBase");
        Object[] list = null;
        for (java.lang.reflect.Field f : base.getDeclaredFields()) {
            if (f.getType() == base.arrayType() && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                list = (Object[]) f.get(null);
                break;
            }
        }
        StringBuilder out = new StringBuilder("[");
        if (list == null) return "[]";
        Method grass = named(base, "func_150558_b", int.class, int.class, int.class);
        Method foliage = named(base, "func_150571_c", int.class, int.class, int.class);
        Method sky = named(base, "func_76731_a", float.class);
        java.util.List<Object> all = new java.util.ArrayList<>(java.util.Arrays.asList(list));
        // The biomes of the mods' own dimensions (Middle-earth keeps its biomes in the dimension's own list).
        try {
            Class<?> dim = type("lotr.common.LOTRDimension");
            for (Object d : dim.getEnumConstants()) {
                for (java.lang.reflect.Field f : dim.getDeclaredFields()) {
                    if (f.getType().isArray() && base.isAssignableFrom(f.getType().getComponentType()) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        Object[] own = (Object[]) f.get(d);
                        if (own != null) all.addAll(java.util.Arrays.asList(own));
                    }
                }
            }
        } catch (Throwable t) {
            // no such mod
        }
        java.util.Set<Object> seen = new java.util.HashSet<>();
        for (Object b : all) {
            if (b == null || !seen.add(b)) continue;
            try {
                Object temp = field(b, "field_76750_F");
                StringBuilder one = new StringBuilder();
                one.append("{\"id\":").append(field(b, "field_76756_M"))
                        .append(",\"name\":").append(Runtime1710.quote(String.valueOf(field(b, "field_76791_y"))))
                        .append(",\"temp\":").append(temp).append(",\"rain\":").append(field(b, "field_76751_G"))
                        .append(",\"class\":").append(Runtime1710.quote(b.getClass().getName()))
                        .append(",\"water\":").append(field(b, "field_76759_H"));
                Object g = null, fo = null, sk = null;
                try { if (grass != null) g = grass.invoke(b, 0, 64, 0); } catch (Throwable t) { }
                try { if (foliage != null) fo = foliage.invoke(b, 0, 64, 0); } catch (Throwable t) { }
                try { if (sky != null) sk = sky.invoke(b, temp); } catch (Throwable t) { }
                if (g instanceof Integer) one.append(",\"grass\":").append(g);
                if (fo instanceof Integer) one.append(",\"foliage\":").append(fo);
                if (sk instanceof Integer) one.append(",\"sky\":").append(sk);
                one.append('}');
                if (out.length() > 1) out.append(',');
                out.append(one);
            } catch (Throwable t) {
                // one that does not say: left out
            }
        }
        return out.append(']').toString();
    }

    /** `[id, meta]` of a stack, or `null`; an ore dictionary list is its first stack. */
    private static String stackOf(Object s, Class<?> item, Class<?> stack, Object names, Method nameOf) throws Exception {
        if (s instanceof List<?> list) s = list.isEmpty() ? null : list.get(0);
        if (s == null || !stack.isInstance(s)) return "null";
        Object it = call(bySignature(stack, item), s);
        Object meta = call(named(stack, "func_77960_j"), s);
        Object count = field(s, "field_77994_a");
        Object name = it == null ? null : nameOf.invoke(names, it);
        if (name == null) return "null";
        return "[" + Runtime1710.quote(String.valueOf(name)) + "," + meta + "," + count + "]";
    }

    /** Crafting and smelting recipes: {"kind", "w", "h", "in": [...], "out": [...]}. */
    private static String recipes(Class<?> item, Class<?> stack) throws Exception {
        Object names = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        Method nameOf = null;
        for (Method m : names.getClass().getMethods()) {
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) nameOf = m;
        }
        Class<?> manager = type("net.minecraft.item.crafting.CraftingManager");
        Object instance = manager.getMethod("func_77594_a").invoke(null);
        List<?> all = (List<?>) instance.getClass().getMethod("func_77592_b").invoke(instance);
        StringBuilder out = new StringBuilder("[");
        boolean first = true;
        for (Object r : all) {
            String kind = r.getClass().getName();
            Object output = call(named(r.getClass(), "func_77571_b"), r);
            String o = output == null ? "null" : stackOf(output, item, stack, names, nameOf);
            StringBuilder in = new StringBuilder("[");
            int w = 0, h = 0;
            String shape;
            Object[] items;
            if (kind.endsWith("ShapedRecipes")) {
                shape = "shaped";
                w = (Integer) field(r, "field_77576_b");
                h = (Integer) field(r, "field_77577_c");
                items = (Object[]) field(r, "field_77574_d");
            } else if (kind.endsWith("ShapelessRecipes")) {
                shape = "shapeless";
                items = ((List<?>) field(r, "field_77579_b")).toArray();
            } else if (kind.endsWith("ShapedOreRecipe")) {
                shape = "shaped";
                w = (Integer) field(r, "width");
                h = (Integer) field(r, "height");
                items = (Object[]) field(r, "input");
            } else if (kind.endsWith("ShapelessOreRecipe")) {
                shape = "shapeless";
                items = ((List<?>) field(r, "input")).toArray();
            } else {
                continue;
            }
            for (int i = 0; i < items.length; i++) {
                in.append(i > 0 ? "," : "").append(stackOf(items[i], item, stack, names, nameOf));
            }
            in.append(']');
            if (o.equals("null")) continue;
            if (!first) out.append(',');
            first = false;
            out.append("{\"kind\":\"").append(shape).append("\",\"w\":").append(w).append(",\"h\":").append(h)
                    .append(",\"in\":").append(in).append(",\"out\":").append(o).append('}');
        }
        Object smelting = type("net.minecraft.item.crafting.FurnaceRecipes").getMethod("func_77602_a").invoke(null);
        Map<?, ?> list = (Map<?, ?>) smelting.getClass().getMethod("func_77599_b").invoke(smelting);
        for (Map.Entry<?, ?> e : list.entrySet()) {
            String in = stackOf(e.getKey(), item, stack, names, nameOf);
            String o = stackOf(e.getValue(), item, stack, names, nameOf);
            if (in.equals("null") || o.equals("null")) continue;
            if (!first) out.append(',');
            first = false;
            out.append("{\"kind\":\"smelting\",\"in\":[").append(in).append("],\"out\":").append(o).append('}');
        }
        return out.append(']').toString();
    }
}
