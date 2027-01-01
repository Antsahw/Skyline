package dev.horizonlab.platform120;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Explosion;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.BonemealEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.TickEvent;

/**
 * Horizon's events as Forge's (docs/java-bridge-120.md): each name Horizon sends, the
 * event class its mods listen to, and how it is made from the {@link Event120} and read back.
 * Horizon asks which of them have listeners ({@link #listened}) and tells only those.
 */
final class ForgeEvents120 {
    private ForgeEvents120() {}

    /** Horizon's names and the event classes behind them. */
    private static final Map<String, Class<?>[]> CLASSES = Map.ofEntries(
            Map.entry("incomingDamage", new Class<?>[] {LivingAttackEvent.class, LivingHurtEvent.class}),
            Map.entry("damagePre", new Class<?>[] {LivingDamageEvent.class}),
            Map.entry("attackEntity", new Class<?>[] {AttackEntityEvent.class}),
            Map.entry("rightClickBlock", new Class<?>[] {PlayerInteractEvent.RightClickBlock.class}),
            Map.entry("rightClickItem", new Class<?>[] {PlayerInteractEvent.RightClickItem.class}),
            Map.entry("blockPlaced", new Class<?>[] {BlockEvent.EntityPlaceEvent.class}),
            Map.entry("cropGrowPre", new Class<?>[] {BlockEvent.CropGrowEvent.Pre.class}),
            Map.entry("cropGrowPost", new Class<?>[] {BlockEvent.CropGrowEvent.Post.class}),
            Map.entry("anvilUpdate", new Class<?>[] {net.minecraftforge.event.AnvilUpdateEvent.class}),
            Map.entry("bonemeal", new Class<?>[] {BonemealEvent.class}),
            Map.entry("explosionStart", new Class<?>[] {ExplosionEvent.Start.class}),
            Map.entry("explosionDetonate", new Class<?>[] {ExplosionEvent.Detonate.class}),
            Map.entry("xpChange", new Class<?>[] {PlayerXpEvent.XpChange.class}),
            Map.entry("xpDrop", new Class<?>[] {LivingExperienceDropEvent.class}),
            Map.entry("chat", new Class<?>[] {ServerChatEvent.class}),
            Map.entry("wakeUp", new Class<?>[] {net.minecraftforge.event.entity.player.PlayerWakeUpEvent.class}),
            Map.entry("respawn", new Class<?>[] {PlayerEvent.PlayerRespawnEvent.class}),
            Map.entry("playerTick", new Class<?>[] {TickEvent.PlayerTickEvent.class}),
            Map.entry("entityJoin", new Class<?>[] {EntityJoinLevelEvent.class}),
            Map.entry("finalizeSpawn", new Class<?>[] {MobSpawnEvent.FinalizeSpawn.class}),
            Map.entry("breakSpeed", new Class<?>[] {PlayerEvent.BreakSpeed.class}),
            Map.entry("harvestCheck", new Class<?>[] {PlayerEvent.HarvestCheck.class}),
            Map.entry("itemToss", new Class<?>[] {ItemTossEvent.class}),
            Map.entry("heal", new Class<?>[] {LivingHealEvent.class}),
            Map.entry("fall", new Class<?>[] {LivingFallEvent.class}),
            Map.entry("jump", new Class<?>[] {LivingEvent.LivingJumpEvent.class}),
            Map.entry("trample", new Class<?>[] {BlockEvent.FarmlandTrampleEvent.class}),
            Map.entry("entityTicks", new Class<?>[] {LivingEvent.LivingTickEvent.class}),
            Map.entry("livingDrops", new Class<?>[] {net.minecraftforge.event.entity.living.LivingDropsEvent.class}),
            Map.entry("crafted", new Class<?>[] {PlayerEvent.ItemCraftedEvent.class}),
            Map.entry("smelted", new Class<?>[] {PlayerEvent.ItemSmeltedEvent.class}),
            Map.entry("picked", new Class<?>[] {PlayerEvent.ItemPickupEvent.class}),
            Map.entry("animalTame", new Class<?>[] {net.minecraftforge.event.entity.living.AnimalTameEvent.class}));

    private static java.lang.reflect.Field bus;

    /** How many of the mods listen to {@code type} (Forge's own handler left out): -1 when it can't be told. */
    static int listeners(Class<?> type) {
        try {
            if (bus == null) {
                bus = MinecraftForge.EVENT_BUS.getClass().getDeclaredField("busID");
                bus.setAccessible(true);
            }
            int n = 0;
            for (var one : net.minecraftforge.eventbus.api.EventListenerHelper.getListenerList(type).getListeners(bus.getInt(MinecraftForge.EVENT_BUS))) {
                if (!(one instanceof net.minecraftforge.eventbus.api.EventPriority) && !String.valueOf(one).contains("ForgeInternalHandler")) n++;
            }
            return n;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return -1;
        }
    }

    static String[] listened(String[] names) {
        var out = new ArrayList<String>();
        for (String name : names) {
            var classes = CLASSES.get(name);
            if (classes == null) continue;
            for (var type : classes) {
                if (listeners(type) != 0) {
                    out.add(name);
                    break;
                }
            }
        }
        return out.toArray(new String[0]);
    }

    private static <T extends Event> T post(T event) {
        ForgeLoader120.post(event, event.getClass().getSimpleName());
        return event;
    }

    private static void cancel(Event120 e, Event event) {
        if (event.isCancelable()) e.cancel(event.isCanceled());
    }

    private static String result(Event.Result result) {
        return result == Event.Result.ALLOW ? "allow" : result == Event.Result.DENY ? "deny" : "default";
    }

    static void event(String name, Event120 e) {
        switch (name) {
            case "incomingDamage" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                // A mob's LivingAttackEvent is posted where its hit begins (ForgeLoader120.allowDamage).
                if (living instanceof net.minecraft.world.entity.player.Player
                        && post(new LivingAttackEvent(living, e.source(), e.f("amount"))).isCanceled()) {
                    e.cancel(true);
                    return;
                }
                var event = post(new LivingHurtEvent(living, e.source(), e.f("amount")));
                e.cancel(event.isCanceled() || event.getAmount() <= 0 && e.f("amount") > 0);
                e.set("amount", event.getAmount());
            }
            case "damagePre" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var event = post(new LivingDamageEvent(living, e.source(), e.f("amount")));
                e.set("amount", event.isCanceled() ? 0 : event.getAmount());
            }
            case "attackEntity" -> {
                var target = e.target();
                if (target == null) return;
                cancel(e, post(new AttackEntityEvent(e.playerOrThrow(), target)));
            }
            case "rightClickBlock" -> {
                var player = e.playerOrThrow();
                PlayerWatch120.holds(player, e.hand(), e.stack());
                var pos = e.pos();
                var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos), e.face(), pos, false);
                var event = post(new PlayerInteractEvent.RightClickBlock(player, e.hand(), pos, hit));
                cancel(e, event);
                if (event.isCanceled()) e.set("result", event.getCancellationResult().name());
                e.set("useBlock", result(event.getUseBlock()));
                e.set("useItem", result(event.getUseItem()));
            }
            case "rightClickItem" -> {
                var player = e.playerOrThrow();
                PlayerWatch120.holds(player, e.hand(), e.stack());
                var event = post(new PlayerInteractEvent.RightClickItem(player, e.hand()));
                cancel(e, event);
                if (event.isCanceled()) e.set("result", event.getCancellationResult().name());
            }
            case "blockPlaced" -> {
                var pos = e.pos();
                // The snapshot is what was there; the level reads what is placed (Forge posts
                // it once the block is set; Horizon asks before).
                if (e.has("replaced")) Mirror120.seen(e.level, pos, Mirror120.state(e.str("replaced")));
                var snapshot = BlockSnapshot.create(e.level.dimension(), e.level, pos);
                if (e.has("state")) Mirror120.seen(e.level, pos, e.state());
                var against = e.has("against") ? Mirror120.state(e.str("against")) : e.level.getBlockState(pos.below());
                var placer = e.has("player") ? e.player() : e.entity();
                cancel(e, post(new BlockEvent.EntityPlaceEvent(snapshot, against, placer)));
            }
            case "cropGrowPre" -> {
                var event = post(new BlockEvent.CropGrowEvent.Pre(e.level, e.pos(), e.state()));
                e.set("result", event.getResult() == Event.Result.ALLOW ? "GROW" : event.getResult() == Event.Result.DENY ? "DO_NOT_GROW" : "DEFAULT");
            }
            case "cropGrowPost" -> post(new BlockEvent.CropGrowEvent.Post(e.level, e.pos(), e.has("fromState") ? Mirror120.state(e.str("fromState")) : e.state(), e.state()));
            case "bonemeal" -> {
                var player = e.player();
                var event = post(new BonemealEvent(player, e.level, e.pos(), e.state(), e.stack()));
                cancel(e, event);
                if (event.getResult() == Event.Result.ALLOW) e.cancel(true);
                e.set("successful", event.getResult() == Event.Result.ALLOW);
            }
            case "anvilUpdate" -> {
                var left = e.stack("left");
                var right = e.stack("right");
                if (left.isEmpty()) return;
                var event = post(new net.minecraftforge.event.AnvilUpdateEvent(left, right, e.str("rename"),
                        left.getBaseRepairCost() + (right.isEmpty() ? 0 : right.getBaseRepairCost()), e.playerOrThrow()));
                cancel(e, event);
                if (event.isCanceled() || event.getOutput().isEmpty()) return;
                e.set("output", Event120.written(event.getOutput()));
                e.set("cost", event.getCost());
                e.set("materialCost", event.getMaterialCost());
            }
            case "explosionStart" -> {
                var explosion = explosion(e);
                cancel(e, post(new ExplosionEvent.Start(e.level, explosion)));
            }
            case "explosionDetonate" -> {
                var explosion = explosion(e);
                var blocks = explosion.getToBlow();
                if (e.has("blocks")) {
                    for (var b : e.in.getAsJsonArray("blocks")) {
                        var a = b.getAsJsonArray();
                        blocks.add(new net.minecraft.core.BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()));
                    }
                }
                var event = post(new ExplosionEvent.Detonate(e.level, explosion, new ArrayList<>()));
                var left = new com.google.gson.JsonArray();
                for (var pos : event.getAffectedBlocks()) left.add(Event120.posArray(pos));
                e.set("blocks", left);
            }
            case "xpChange" -> {
                var event = post(new PlayerXpEvent.XpChange(e.playerOrThrow(), e.i("amount")));
                cancel(e, event);
                e.set("amount", event.getAmount());
            }
            case "xpDrop" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var event = post(new LivingExperienceDropEvent(living, e.player(), e.i("amount")));
                cancel(e, event);
                e.set("amount", event.getDroppedExperience());
            }
            case "chat" -> {
                String text = e.str("text");
                var event = post(new ServerChatEvent(e.playerOrThrow(), text, Component.literal(text)));
                cancel(e, event);
                String now = event.getMessage().getString();
                if (!now.equals(text)) e.set("text", now);
            }
            case "wakeUp" -> post(new net.minecraftforge.event.entity.player.PlayerWakeUpEvent(e.playerOrThrow(), false, true));
            case "respawn" -> post(new PlayerEvent.PlayerRespawnEvent(e.playerOrThrow(), e.flag("conquered")));
            case "playerTick" -> {
                var player = e.playerOrThrow();
                post(new TickEvent.PlayerTickEvent(TickEvent.Phase.START, player));
                post(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
            }
            case "entityJoin" -> {
                var entity = e.entity();
                if (entity == null) return;
                cancel(e, post(new EntityJoinLevelEvent(entity, e.level, e.flag("loaded"))));
            }
            case "finalizeSpawn" -> {
                if (!(e.entity() instanceof Mob mob)) return;
                var at = mob.position();
                var spawn = net.minecraft.world.entity.MobSpawnType.NATURAL;
                try {
                    if (e.has("reason")) spawn = net.minecraft.world.entity.MobSpawnType.valueOf(e.str("reason"));
                } catch (IllegalArgumentException unknown) {
                    // NATURAL
                }
                var event = post(new MobSpawnEvent.FinalizeSpawn(mob, e.level, at.x, at.y, at.z,
                        new net.minecraft.world.DifficultyInstance(e.level.getDifficulty(), e.level.getDayTime(), 0, e.level.getMoonBrightness()), spawn, null, null, null));
                if (event.isSpawnCancelled() || event.isCanceled()) e.set("cancel", true);
            }
            case "breakSpeed" -> {
                var player = e.playerOrThrow();
                PlayerWatch120.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                var event = post(new PlayerEvent.BreakSpeed(player, e.state(), e.f("amount"), e.pos()));
                cancel(e, event);
                e.set("amount", event.getNewSpeed());
            }
            case "harvestCheck" -> {
                var player = e.playerOrThrow();
                PlayerWatch120.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                var event = post(new PlayerEvent.HarvestCheck(player, e.state(), e.flag("success")));
                e.set("success", event.canHarvest());
            }
            case "itemToss" -> {
                var player = e.playerOrThrow();
                var item = new net.minecraft.world.entity.item.ItemEntity(e.level, player.getX(), player.getEyeY(), player.getZ(), e.stack());
                cancel(e, post(new ItemTossEvent(item, player)));
            }
            case "heal" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var event = post(new LivingHealEvent(living, e.f("amount")));
                cancel(e, event);
                e.set("amount", event.getAmount());
            }
            case "fall" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var event = post(new LivingFallEvent(living, e.f("distance"), e.has("multiplier") ? e.f("multiplier") : 1f));
                cancel(e, event);
                e.set("distance", event.getDistance());
                e.set("multiplier", event.getDamageMultiplier());
            }
            case "jump" -> {
                LivingEntity living = e.living();
                if (living != null) post(new LivingEvent.LivingJumpEvent(living));
            }
            case "trample" -> {
                var entity = e.entity();
                if (entity == null) return;
                cancel(e, post(new BlockEvent.FarmlandTrampleEvent(e.level, e.pos(), e.state(), e.f("distance"), entity)));
            }
            case "entityTicks" -> {
                // Horizon's mobs this tick (one call for all): each stand-in at the mob's place.
                var canceled = new com.google.gson.JsonArray();
                for (var m : e.in.getAsJsonArray("mobs")) {
                    var mob = m.getAsJsonObject();
                    var entity = HorizonEntities120.standIn(e.level, mob.get("id").getAsInt(), mob.get("entity").getAsString());
                    if (entity == null) continue;
                    var at = mob.getAsJsonArray("at");
                    entity.setPos(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble());
                    if (mob.has("health") && entity instanceof LivingEntity living) living.setHealth(mob.get("health").getAsFloat());
                    if (entity instanceof LivingEntity one && post(new LivingEvent.LivingTickEvent(one)).isCanceled()) canceled.add(mob.get("id").getAsInt());
                }
                if (!canceled.isEmpty()) e.set("canceled", canceled);
            }
            case "livingDrops" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var drops = new ArrayList<net.minecraft.world.entity.item.ItemEntity>();
                for (var stack : e.stacks("items")) drops.add(new net.minecraft.world.entity.item.ItemEntity(e.level, living.getX(), living.getY(), living.getZ(), stack));
                var event = post(new net.minecraftforge.event.entity.living.LivingDropsEvent(living, e.source(), drops, 0, e.has("attacker")));
                var left = new com.google.gson.JsonArray();
                if (!event.isCanceled()) for (var item : event.getDrops()) left.add(Event120.written(item.getItem()));
                e.set("items", left);
            }
            case "crafted" -> {
                var cells = e.stacks("grid");
                var grid = new net.minecraft.world.SimpleContainer(Math.max(cells.size(), 1));
                for (int i = 0; i < cells.size(); i++) grid.setItem(i, cells.get(i));
                post(new PlayerEvent.ItemCraftedEvent(e.playerOrThrow(), e.stack(), grid));
            }
            case "smelted" -> post(new PlayerEvent.ItemSmeltedEvent(e.playerOrThrow(), e.stack()));
            case "picked" -> {
                var player = e.playerOrThrow();
                var item = new net.minecraft.world.entity.item.ItemEntity(e.level, player.getX(), player.getY(), player.getZ(), e.stack());
                post(new PlayerEvent.ItemPickupEvent(player, item, e.stack()));
            }
            case "animalTame" -> {
                if (e.entity() instanceof net.minecraft.world.entity.animal.Animal animal)
                    cancel(e, post(new net.minecraftforge.event.entity.living.AnimalTameEvent(animal, e.playerOrThrow())));
            }
            default -> {}
        }
    }

    private static Explosion explosion(Event120 e) {
        var at = e.has("at") ? e.in.getAsJsonArray("at") : null;
        double x = at == null ? 0 : at.get(0).getAsDouble(), y = at == null ? 0 : at.get(1).getAsDouble(), z = at == null ? 0 : at.get(2).getAsDouble();
        var source = e.has("entity") ? e.entity() : null;
        return new Explosion(e.level, source, x, y, z, e.has("radius") ? e.f("radius") : 4f, e.flag("fire"),
                e.flag("keep") ? Explosion.BlockInteraction.KEEP : Explosion.BlockInteraction.DESTROY);
    }
}
