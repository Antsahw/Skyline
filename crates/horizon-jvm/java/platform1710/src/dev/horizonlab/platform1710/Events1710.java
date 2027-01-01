package dev.horizonlab.platform1710;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import cpw.mods.fml.common.eventhandler.Event;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What Horizon runs itself, told to the mods as Forge 1.7.10's events ({@code ForgeEvents120} is the same for 1.20.1): a
 * vanilla block broken or used, a hit on a vanilla mob, something crafted. What their own world does (their mobs, their
 * blocks) posts its own. Horizon asks which have listeners ({@link #listened}) and tells only those.
 */
final class Events1710 {
    private Events1710() {}

    /** An event of Horizon's is being told (server thread). */
    static boolean telling;

    private static final String LIVING = "net.minecraftforge.event.entity.living.", PLAYER = "net.minecraftforge.event.entity.player.",
            FML = "cpw.mods.fml.common.gameevent.PlayerEvent$";

    /** Horizon's names and the event classes behind them. */
    private static final Map<String, String[]> CLASSES = Map.ofEntries(
            Map.entry("incomingDamage", new String[] {LIVING + "LivingAttackEvent", LIVING + "LivingHurtEvent"}),
            Map.entry("attackEntity", new String[] {PLAYER + "AttackEntityEvent"}),
            Map.entry("rightClickBlock", new String[] {PLAYER + "PlayerInteractEvent"}),
            Map.entry("rightClickItem", new String[] {PLAYER + "PlayerInteractEvent"}),
            Map.entry("blockPlaced", new String[] {"net.minecraftforge.event.world.BlockEvent$PlaceEvent"}),
            Map.entry("blockBroken", new String[] {"net.minecraftforge.event.world.BlockEvent$BreakEvent"}),
            Map.entry("anvilUpdate", new String[] {"net.minecraftforge.event.AnvilUpdateEvent"}),
            Map.entry("bonemeal", new String[] {PLAYER + "BonemealEvent"}),
            Map.entry("explosionDetonate", new String[] {"net.minecraftforge.event.world.ExplosionEvent$Detonate"}),
            Map.entry("chat", new String[] {"net.minecraftforge.event.ServerChatEvent"}),
            Map.entry("respawn", new String[] {FML + "PlayerRespawnEvent"}),
            Map.entry("breakSpeed", new String[] {PLAYER + "PlayerEvent$BreakSpeed"}),
            Map.entry("harvestCheck", new String[] {PLAYER + "PlayerEvent$HarvestCheck"}),
            Map.entry("itemToss", new String[] {"net.minecraftforge.event.entity.item.ItemTossEvent"}),
            Map.entry("heal", new String[] {LIVING + "LivingHealEvent"}),
            Map.entry("fall", new String[] {LIVING + "LivingFallEvent"}),
            Map.entry("jump", new String[] {LIVING + "LivingEvent$LivingJumpEvent"}),
            Map.entry("livingDrops", new String[] {LIVING + "LivingDropsEvent", LIVING + "LivingDeathEvent"}),
            Map.entry("crafted", new String[] {FML + "ItemCraftedEvent"}),
            Map.entry("smelted", new String[] {FML + "ItemSmeltedEvent"}),
            Map.entry("picked", new String[] {FML + "ItemPickupEvent"}));

    /** Those of `names` (`,`-joined) some mod listens to. */
    static String listened(String names) {
        Dropped1710.listenToEvents();
        List<String> out = new ArrayList<>();
        for (String name : names.split(",")) {
            for (String type : CLASSES.getOrDefault(name, new String[0])) {
                if (Dropped1710.listens(type) && !out.contains(name)) out.add(name);
            }
        }
        return String.join(",", out);
    }

    /** An event of Forge's made from what its constructor of that many takes. */
    private static Event make(String type, Object... args) throws Exception {
        next:
        for (Constructor<?> c : World1710.type(type).getDeclaredConstructors()) {
            Class<?>[] takes = c.getParameterTypes();
            if (takes.length != args.length) continue;
            for (int i = 0; i < takes.length; i++) {
                if (args[i] != null && !takes[i].isPrimitive() && !takes[i].isInstance(args[i])) continue next;
            }
            c.setAccessible(true);
            return (Event) c.newInstance(args);
        }
        throw new NoSuchMethodException(type);
    }

    private static Object forge, fml;

    private static <T extends Event> T post(T event) throws Exception {
        if (forge == null) {
            forge = World1710.type("net.minecraftforge.common.MinecraftForge").getField("EVENT_BUS").get(null);
            Object common = World1710.type("cpw.mods.fml.common.FMLCommonHandler").getMethod("instance").invoke(null);
            fml = common.getClass().getMethod("bus").invoke(common);
        }
        ((cpw.mods.fml.common.eventhandler.EventBus) (event.getClass().getName().startsWith("cpw.") ? fml : forge)).post(event);
        return event;
    }

    private static boolean has(JsonObject in, String key) {
        return in.has(key) && !in.get(key).isJsonNull();
    }

    private static String str(JsonObject in, String key) {
        return has(in, key) ? in.get(key).getAsString() : "";
    }

    private static float num(JsonObject in, String key) {
        return has(in, key) ? in.get(key).getAsFloat() : 0;
    }

    /** A stack as Horizon writes one for these: `name,meta,count,data`. */
    private static Object stack(String text) throws Exception {
        String[] p = text.split(",", 4);
        return p.length < 4 ? null : Machines1710.stack(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), p[3]);
    }

    private static int[] pos(JsonObject in) {
        if (!has(in, "pos")) return new int[3];
        JsonArray a = in.getAsJsonArray("pos");
        return new int[] {a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()};
    }

    private static Object block(String text) throws Exception {
        Class<?> block = World1710.type("net.minecraft.block.Block");
        Object found = Content1710.named(block, "func_149684_b", String.class).invoke(null, text.split("\\|")[0]);
        return found != null ? found : Content1710.named(block, "func_149684_b", String.class).invoke(null, "minecraft:stone");
    }

    private static int meta(String text) {
        int at = text.indexOf('|');
        return at < 0 ? 0 : Integer.parseInt(text.substring(at + 1));
    }

    /** The mob or player an event is about: Horizon's player's stand-in, a ghost of Horizon's mob, or one made for it. */
    private static Object entity(JsonObject in, String kind, String id, String at, Object level) throws Exception {
        if (str(in, kind).equals("minecraft:player")) return World1710.playerObject();
        Object found = has(in, id) ? World1710.GHOSTS.get(in.get(id).getAsInt()) : null;
        if (found == null && has(in, kind + "1710")) {
            found = Content1710.named(World1710.type("net.minecraft.entity.EntityList"), "func_75620_a", String.class, World1710.type("net.minecraft.world.World"))
                    .invoke(null, str(in, kind + "1710"), level);
        }
        if (found != null && has(in, at)) {
            JsonArray a = in.getAsJsonArray(at);
            Content1710.named(World1710.type("net.minecraft.entity.Entity"), "func_70107_b", double.class, double.class, double.class)
                    .invoke(found, a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
        }
        return found;
    }

    private static Object source(JsonObject in) throws Exception {
        if (has(in, "attacker")) {
            return Content1710.named(World1710.type("net.minecraft.util.DamageSource"), "func_76365_a", World1710.type("net.minecraft.entity.player.EntityPlayer"))
                    .invoke(null, World1710.playerObject());
        }
        return World1710.damageSource(str(in, "damage").replace("minecraft:", ""));
    }

    private static Object item(Object level, Object near, Object stack) throws Exception {
        return World1710.type("net.minecraft.entity.item.EntityItem").getConstructor(World1710.type("net.minecraft.world.World"), double.class, double.class,
                double.class, World1710.type("net.minecraft.item.ItemStack")).newInstance(level, Content1710.field(near, "field_70165_t"),
                Content1710.field(near, "field_70163_u"), Content1710.field(near, "field_70161_v"), stack);
    }

    private static String result(Object result) {
        return String.valueOf(result).toLowerCase(java.util.Locale.ROOT);
    }

    /** Event `name`, of which Horizon says `json`; what the mods changed of it, and whether one cancelled it. */
    static String event(String name, String json) throws Exception {
        World1710.init();
        return (String) World1710.onServer(() -> {
            JsonObject in = new JsonParser().parse(json).getAsJsonObject(), out = new JsonObject();
            Object player = World1710.playerObject();
            // Their player holds what Horizon's does, while it is asked.
            Object inventory = Content1710.field(player, "field_71071_by");
            Object[] slots = (Object[]) Content1710.field(inventory, "field_70462_a");
            int held = ((Number) Content1710.field(inventory, "field_70461_c")).intValue();
            Object before = slots[held];
            boolean holds = has(in, "player") && has(in, "stack") && !List.of("crafted", "smelted", "picked", "itemToss").contains(name);
            if (holds) slots[held] = stack(str(in, "stack"));
            telling = true;
            try {
                tell(name, in, out, World1710.here(), player);
            } finally {
                telling = false;
                if (holds) slots[held] = before;
            }
            return out.toString();
        });
    }

    private static void cancel(JsonObject out, Event event) {
        if (event.isCancelable() && event.isCanceled()) out.add("cancel", new JsonPrimitive(true));
    }

    private static void set(JsonObject out, String key, Object value) {
        out.add(key, value instanceof Number n ? new JsonPrimitive(n) : value instanceof Boolean b ? new JsonPrimitive(b) : new JsonPrimitive(String.valueOf(value)));
    }

    private static void tell(String name, JsonObject in, JsonObject out, Object level, Object player) throws Exception {
        int[] p = pos(in);
        switch (name) {
            case "incomingDamage" -> {
                Object living = entity(in, "entity", "id", "at", level);
                if (living == null) return;
                float amount = num(in, "amount");
                Object by = source(in);
                if (post(make(LIVING + "LivingAttackEvent", living, by, amount)).isCanceled()) {
                    set(out, "cancel", true);
                    return;
                }
                Event event = post(make(LIVING + "LivingHurtEvent", living, by, amount));
                float now = ((Number) Content1710.field(event, "ammount")).floatValue();
                if (event.isCanceled() || now <= 0 && amount > 0) set(out, "cancel", true);
                set(out, "amount", now);
            }
            case "attackEntity" -> {
                Object target = entity(in, "target", "targetId", "targetAt", level);
                if (target != null) cancel(out, post(make(PLAYER + "AttackEntityEvent", player, target)));
            }
            case "rightClickBlock", "rightClickItem" -> {
                boolean block = name.equals("rightClickBlock");
                Object action = null;
                for (Object a : World1710.type(PLAYER + "PlayerInteractEvent$Action").getEnumConstants()) {
                    if (a.toString().equals(block ? "RIGHT_CLICK_BLOCK" : "RIGHT_CLICK_AIR")) action = a;
                }
                Event event = post(make(PLAYER + "PlayerInteractEvent", player, action, p[0], p[1], p[2], block ? (int) num(in, "face") : -1, level));
                cancel(out, event);
                if (event.isCanceled()) set(out, "result", "FAIL");
                else if (block) {
                    set(out, "useBlock", result(Content1710.field(event, "useBlock")));
                    set(out, "useItem", result(Content1710.field(event, "useItem")));
                }
            }
            case "blockPlaced" -> {
                String was = str(in, "replaced1710"), now = str(in, "state1710");
                Object snapshot = World1710.type("net.minecraftforge.common.util.BlockSnapshot").getConstructor(World1710.type("net.minecraft.world.World"), int.class,
                        int.class, int.class, World1710.type("net.minecraft.block.Block"), int.class).newInstance(level, p[0], p[1], p[2], block(was), meta(was));
                Event event = make("net.minecraftforge.event.world.BlockEvent$PlaceEvent", snapshot, block(str(in, "against1710")), player);
                // (Read from the world, where it is not yet.)
                Content1710.setField(event, "placedBlock", block(now));
                Content1710.setField(event, "block", block(now));
                Content1710.setField(event, "blockMetadata", meta(now));
                cancel(out, post(event));
            }
            case "blockBroken" -> {
                String was = str(in, "state1710");
                cancel(out, post(make("net.minecraftforge.event.world.BlockEvent$BreakEvent", p[0], p[1], p[2], level, block(was), meta(was), player)));
            }
            case "bonemeal" -> {
                Event event = post(make(PLAYER + "BonemealEvent", player, level, block(str(in, "state1710")), p[0], p[1], p[2]));
                cancel(out, event);
                if (event.getResult() == Event.Result.ALLOW) set(out, "cancel", true);
                set(out, "successful", event.getResult() == Event.Result.ALLOW);
                Machines1710.debugColumn("bone meal event " + event.getResult(), p[0], p[1], p[2]);
            }
            case "anvilUpdate" -> {
                Object left = stack(str(in, "left")), right = stack(str(in, "right"));
                if (left == null) return;
                int worked = 0;
                for (Object one : new Object[] {left, right}) {
                    if (one != null) worked += ((Number) Content1710.named(one.getClass(), "func_82838_A").invoke(one)).intValue();
                }
                Event event = post(make("net.minecraftforge.event.AnvilUpdateEvent", left, right, str(in, "rename"), worked));
                cancel(out, event);
                Object output = Content1710.field(event, "output");
                if (event.isCanceled() || output == null) return;
                set(out, "output", Machines1710.written(output));
                set(out, "cost", Content1710.field(event, "cost"));
                set(out, "materialCost", Content1710.field(event, "materialCost"));
            }
            case "explosionDetonate" -> {
                if (!has(in, "blocks")) return;
                Class<?> place = World1710.type("net.minecraft.world.ChunkPosition");
                Object explosion = World1710.type("net.minecraft.world.Explosion").getConstructor(World1710.type("net.minecraft.world.World"),
                        World1710.type("net.minecraft.entity.Entity"), double.class, double.class, double.class, float.class)
                        .newInstance(level, null, (double) p[0], (double) p[1], (double) p[2], 4f);
                @SuppressWarnings("unchecked")
                List<Object> blocks = (List<Object>) Content1710.field(explosion, "field_77281_g");
                for (JsonElement b : in.getAsJsonArray("blocks")) {
                    JsonArray a = b.getAsJsonArray();
                    blocks.add(place.getConstructor(int.class, int.class, int.class).newInstance(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()));
                }
                post(make("net.minecraftforge.event.world.ExplosionEvent$Detonate", level, explosion, new ArrayList<>()));
                JsonArray left = new JsonArray();
                for (Object b : blocks) {
                    JsonArray a = new JsonArray();
                    for (String f : new String[] {"field_151329_a", "field_151327_b", "field_151328_c"}) a.add(new JsonPrimitive((Number) Content1710.field(b, f)));
                    left.add(a);
                }
                out.add("blocks", left);
            }
            case "chat" -> {
                Object said = World1710.type("net.minecraft.util.ChatComponentTranslation").getConstructor(String.class, Object[].class)
                        .newInstance("chat.type.text", new Object[] {Content1710.named(player.getClass(), "func_70005_c_").invoke(player), str(in, "text")});
                cancel(out, post(make("net.minecraftforge.event.ServerChatEvent", player, str(in, "text"), said)));
            }
            case "respawn" -> post(make(FML + "PlayerRespawnEvent", player));
            case "breakSpeed" -> {
                String of = str(in, "state1710");
                Event event = post(make(PLAYER + "PlayerEvent$BreakSpeed", player, block(of), meta(of), num(in, "amount"), p[0], p[1], p[2]));
                cancel(out, event);
                set(out, "amount", Content1710.field(event, "newSpeed"));
            }
            case "harvestCheck" -> {
                Event event = post(make(PLAYER + "PlayerEvent$HarvestCheck", player, block(str(in, "state1710")), has(in, "success") && in.get("success").getAsBoolean()));
                set(out, "success", Content1710.field(event, "success"));
            }
            case "itemToss" -> {
                Object stack = stack(str(in, "stack"));
                if (stack != null) cancel(out, post(make("net.minecraftforge.event.entity.item.ItemTossEvent", item(level, player, stack), player)));
            }
            case "heal", "fall" -> {
                Object living = entity(in, "entity", "id", "at", level);
                if (living == null) return;
                boolean heal = name.equals("heal");
                String key = heal ? "amount" : "distance";
                Event event = post(make(LIVING + (heal ? "LivingHealEvent" : "LivingFallEvent"), living, num(in, key)));
                cancel(out, event);
                set(out, key, Content1710.field(event, key));
            }
            case "jump" -> {
                Object living = entity(in, "entity", "id", "at", level);
                if (living != null) post(make(LIVING + "LivingEvent$LivingJumpEvent", living));
            }
            case "livingDrops" -> {
                Object living = entity(in, "entity", "id", "at", level);
                if (living == null) return;
                Object by = source(in);
                post(make(LIVING + "LivingDeathEvent", living, by));
                ArrayList<Object> drops = new ArrayList<>();
                for (JsonElement one : in.getAsJsonArray("items")) {
                    Object stack = stack(one.getAsString());
                    if (stack != null) drops.add(item(level, living, stack));
                }
                int had = drops.size();
                Event event = post(make(LIVING + "LivingDropsEvent", living, by, drops, 0, has(in, "attacker"), 0));
                // Only what was added or cleared: what Horizon drops stays its own.
                if (event.isCanceled() || drops.size() < had) set(out, "cancel", true);
                JsonArray more = new JsonArray();
                for (int i = had; i < drops.size(); i++) {
                    Object stack = Content1710.named(drops.get(i).getClass(), "func_92059_d").invoke(drops.get(i));
                    if (stack != null) more.add(new JsonPrimitive(Machines1710.written(stack)));
                }
                out.add("more", more);
            }
            case "crafted", "smelted" -> {
                Object stack = stack(str(in, "stack"));
                if (stack == null) return;
                if (name.equals("smelted")) {
                    post(make(FML + "ItemSmeltedEvent", player, stack));
                    return;
                }
                Object[] cells = new Object[9];
                int i = 0;
                if (has(in, "grid")) for (JsonElement one : in.getAsJsonArray("grid")) if (i < 9) cells[i++] = stack(one.getAsString());
                Object grid = World1710.type("net.minecraft.inventory.InventoryBasic").getConstructor(String.class, boolean.class, int.class).newInstance("grid", false, 9);
                for (i = 0; i < 9; i++) {
                    Content1710.named(grid.getClass(), "func_70299_a", int.class, World1710.type("net.minecraft.item.ItemStack")).invoke(grid, i, cells[i]);
                }
                post(make(FML + "ItemCraftedEvent", player, stack, grid));
            }
            case "picked" -> {
                Object stack = stack(str(in, "stack"));
                if (stack != null) post(make(FML + "ItemPickupEvent", player, item(level, player, stack)));
            }
            default -> { }
        }
    }
}
