package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Explosion;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.damagesource.DamageContainer;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingEvent;
import net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.LivingHealEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.BonemealEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.entity.player.PlayerXpEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.block.CropGrowEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Horizon's events as NeoForge's (docs/java-bridge-121.md, M7): each name Horizon sends, the
 * event class its mods listen to, and how it is made from the {@link Event121} and read back.
 * Horizon asks which of them have listeners ({@link #listened}) and tells only those.
 */
final class NeoEvents121 {
    private NeoEvents121() {}

    /** Horizon's names and the event classes behind them. */
    private static final Map<String, Class<?>[]> CLASSES = Map.ofEntries(
            Map.entry("incomingDamage", new Class<?>[] {LivingIncomingDamageEvent.class}),
            Map.entry("damagePre", new Class<?>[] {LivingDamageEvent.Pre.class}),
            Map.entry("damagePost", new Class<?>[] {LivingDamageEvent.Post.class}),
            Map.entry("attackEntity", new Class<?>[] {AttackEntityEvent.class}),
            Map.entry("entityInteract", new Class<?>[] {PlayerInteractEvent.EntityInteract.class}),
            Map.entry("rightClickBlock", new Class<?>[] {PlayerInteractEvent.RightClickBlock.class}),
            Map.entry("leftClickBlock", new Class<?>[] {PlayerInteractEvent.LeftClickBlock.class}),
            Map.entry("rightClickItem", new Class<?>[] {PlayerInteractEvent.RightClickItem.class}),
            Map.entry("clientClick", new Class<?>[] {
                    net.neoforged.neoforge.client.event.InputEvent.InteractionKeyMappingTriggered.class,
                    PlayerInteractEvent.RightClickBlock.class, PlayerInteractEvent.LeftClickBlock.class}),
            Map.entry("clientButton", new Class<?>[] {
                    net.neoforged.neoforge.client.event.InputEvent.MouseButton.Pre.class,
                    net.neoforged.neoforge.client.event.InputEvent.MouseButton.Post.class}),
            Map.entry("clientScroll", new Class<?>[] {net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent.class}),
            Map.entry("clientKey", new Class<?>[] {net.neoforged.neoforge.client.event.InputEvent.Key.class}),
            Map.entry("blockPlaced", new Class<?>[] {BlockEvent.EntityPlaceEvent.class}),
            Map.entry("cropGrowPre", new Class<?>[] {CropGrowEvent.Pre.class}),
            Map.entry("cropGrowPost", new Class<?>[] {CropGrowEvent.Post.class}),
            Map.entry("anvilUpdate", new Class<?>[] {net.neoforged.neoforge.event.AnvilUpdateEvent.class}),
            Map.entry("bonemeal", new Class<?>[] {BonemealEvent.class}),
            Map.entry("explosionStart", new Class<?>[] {ExplosionEvent.Start.class}),
            Map.entry("explosionDetonate", new Class<?>[] {ExplosionEvent.Detonate.class}),
            Map.entry("xpChange", new Class<?>[] {PlayerXpEvent.XpChange.class}),
            Map.entry("xpDrop", new Class<?>[] {LivingExperienceDropEvent.class}),
            Map.entry("chat", new Class<?>[] {ServerChatEvent.class}),
            Map.entry("loggedOut", new Class<?>[] {PlayerEvent.PlayerLoggedOutEvent.class}),
            Map.entry("wakeUp", new Class<?>[] {net.neoforged.neoforge.event.entity.player.PlayerWakeUpEvent.class}),
            Map.entry("respawn", new Class<?>[] {PlayerEvent.PlayerRespawnEvent.class}),
            Map.entry("changedDimension", new Class<?>[] {PlayerEvent.PlayerChangedDimensionEvent.class}),
            Map.entry("travel", new Class<?>[] {net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent.class}),
            Map.entry("playerTick", new Class<?>[] {PlayerTickEvent.Pre.class, PlayerTickEvent.Post.class}),
            Map.entry("entityJoin", new Class<?>[] {EntityJoinLevelEvent.class}),
            Map.entry("finalizeSpawn", new Class<?>[] {FinalizeSpawnEvent.class}),
            Map.entry("breakSpeed", new Class<?>[] {PlayerEvent.BreakSpeed.class}),
            Map.entry("harvestCheck", new Class<?>[] {PlayerEvent.HarvestCheck.class}),
            Map.entry("itemToss", new Class<?>[] {ItemTossEvent.class}),
            Map.entry("heal", new Class<?>[] {LivingHealEvent.class}),
            Map.entry("fall", new Class<?>[] {LivingFallEvent.class}),
            Map.entry("jump", new Class<?>[] {LivingEvent.LivingJumpEvent.class}),
            Map.entry("trample", new Class<?>[] {BlockEvent.FarmlandTrampleEvent.class}),
            Map.entry("entityTicks", new Class<?>[] {net.neoforged.neoforge.event.tick.EntityTickEvent.Pre.class,
                    net.neoforged.neoforge.event.tick.EntityTickEvent.Post.class}),
            Map.entry("chunks", new Class<?>[] {net.neoforged.neoforge.event.level.ChunkEvent.Load.class,
                    net.neoforged.neoforge.event.level.ChunkEvent.Unload.class}));

    private static java.lang.reflect.Method listenerList;

    /** How many listeners NeoForge's bus has for {@code type} (its own, a parent's): -1 when it can't say. */
    static int listeners(Class<?> type) {
        try {
            if (listenerList == null) {
                listenerList = NeoForge.EVENT_BUS.getClass().getDeclaredMethod("getListenerList", Class.class);
                listenerList.setAccessible(true);
            }
            var list = (net.neoforged.bus.ListenerList) listenerList.invoke(NeoForge.EVENT_BUS, type);
            return list.getListeners().length;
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
        NeoLoader121.post(event);
        return event;
    }

    private static void cancel(Event121 e, Event event) {
        if (event instanceof ICancellableEvent c) e.cancel(c.isCanceled());
    }

    private static String tri(TriState state) {
        return state == TriState.TRUE ? "allow" : state == TriState.FALSE ? "deny" : "default";
    }

    static void event(String name, Event121 e) {
        switch (name) {
            case "incomingDamage" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var container = new DamageContainer(e.source(), e.f("amount"));
                var event = post(new LivingIncomingDamageEvent(living, container));
                cancel(e, event);
                e.set("amount", container.getNewDamage());
                e.set("invulnerability", container.getPostAttackInvulnerabilityTicks());
            }
            case "damagePre" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var container = new DamageContainer(e.source(), e.f("original"));
                container.setNewDamage(e.f("amount"));
                var event = post(new LivingDamageEvent.Pre(living, container));
                e.set("amount", event.getNewDamage());
            }
            case "damagePost" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                var container = new DamageContainer(e.source(), e.f("original"));
                container.setNewDamage(e.f("amount"));
                post(new LivingDamageEvent.Post(living, container));
            }
            case "attackEntity" -> {
                var target = e.target();
                if (target == null) return;
                cancel(e, post(new AttackEntityEvent(e.playerOrThrow(), target)));
            }
            case "entityInteract" -> {
                var target = e.target();
                if (target == null) return;
                var event = post(new PlayerInteractEvent.EntityInteract(e.playerOrThrow(), e.hand(), target));
                cancel(e, event);
                if (event.isCanceled()) e.set("result", event.getCancellationResult().name());
            }
            case "rightClickBlock" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, e.hand(), e.stack());
                var pos = e.pos();
                var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos), e.face(), pos, false);
                var event = post(new PlayerInteractEvent.RightClickBlock(player, e.hand(), pos, hit));
                cancel(e, event);
                if (event.isCanceled()) e.set("result", event.getCancellationResult().name());
                e.set("useBlock", tri(event.getUseBlock()));
                e.set("useItem", tri(event.getUseItem()));
            }
            case "leftClickBlock" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                var event = post(new PlayerInteractEvent.LeftClickBlock(player, e.pos(), e.face(),
                        PlayerInteractEvent.LeftClickBlock.Action.START));
                cancel(e, event);
            }
            case "rightClickItem" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, e.hand(), e.stack());
                var event = post(new PlayerInteractEvent.RightClickItem(player, e.hand()));
                cancel(e, event);
                if (event.isCanceled()) e.set("result", event.getCancellationResult().name());
            }
            case "blockPlaced" -> {
                var pos = e.pos();
                // The snapshot is what was there; the level reads what is placed (NeoForge posts
                // it once the block is set; Horizon asks before).
                if (e.has("replaced")) Mirror121.seen(e.level, pos, Mirror121.state(e.str("replaced")));
                var snapshot = BlockSnapshot.create(e.level.dimension(), e.level, pos);
                if (e.has("state")) Mirror121.seen(e.level, pos, e.state());
                var against = e.has("against") ? Mirror121.state(e.str("against")) : e.level.getBlockState(pos.below());
                var placer = e.has("player") ? e.player() : e.entity();
                cancel(e, post(new BlockEvent.EntityPlaceEvent(snapshot, against, placer)));
            }
            case "cropGrowPre" -> {
                var event = post(new CropGrowEvent.Pre(e.level, e.pos(), e.state()));
                e.set("result", event.getResult().name());
            }
            case "cropGrowPost" -> post(new CropGrowEvent.Post(e.level, e.pos(), e.has("fromState") ? Mirror121.state(e.str("fromState")) : e.state(), e.state()));
            case "bonemeal" -> {
                var player = e.player();
                var event = post(new BonemealEvent(player, e.level, e.pos(), e.state(), e.stack()));
                cancel(e, event);
                e.set("successful", event.isSuccessful());
            }
            case "anvilUpdate" -> {
                var left = e.stack("left");
                var right = e.stack("right");
                if (left.isEmpty()) return;
                var worked = net.minecraft.core.component.DataComponents.REPAIR_COST;
                var event = post(new net.neoforged.neoforge.event.AnvilUpdateEvent(left, right, e.str("rename"),
                        (long) left.getOrDefault(worked, 0) + right.getOrDefault(worked, 0), e.playerOrThrow()));
                e.cancel(event.isCanceled());
                if (event.isCanceled() || event.getOutput().isEmpty()) return;
                e.set("output", Mirror121.written(event.getOutput()));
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
                for (var pos : event.getAffectedBlocks()) left.add(Event121.posArray(pos));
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
            case "loggedOut" -> post(new PlayerEvent.PlayerLoggedOutEvent(e.playerOrThrow()));
            case "wakeUp" -> post(new net.neoforged.neoforge.event.entity.player.PlayerWakeUpEvent(e.playerOrThrow(), false, true));
            case "respawn" -> post(new PlayerEvent.PlayerRespawnEvent(e.playerOrThrow(), e.flag("conquered")));
            case "travel" -> cancel(e, post(new net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent(e.playerOrThrow(), e.dimension("to"))));
            case "changedDimension" -> post(new PlayerEvent.PlayerChangedDimensionEvent(e.playerOrThrow(), e.dimension("from"), e.dimension("to")));
            case "playerTick" -> {
                var player = e.playerOrThrow();
                post(new PlayerTickEvent.Pre(player));
                post(new PlayerTickEvent.Post(player));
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
                var event = post(new FinalizeSpawnEvent(mob, e.level, at.x, at.y, at.z,
                        new net.minecraft.world.DifficultyInstance(e.level.getDifficulty(), e.level.getDayTime(), 0, e.level.getMoonBrightness()), spawn, null, null));
                if (event.isSpawnCancelled() || event.isCanceled()) e.set("cancel", true);
            }
            case "breakSpeed" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                var event = post(new PlayerEvent.BreakSpeed(player, e.state(), e.f("amount"), e.pos()));
                cancel(e, event);
                e.set("amount", event.getNewSpeed());
            }
            case "harvestCheck" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                var event = post(new PlayerEvent.HarvestCheck(player, e.state(), e.level, e.pos(), e.flag("success")));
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
                    var entity = Event121.standIn(e.level, mob.get("id").getAsInt(), mob.get("entity").getAsString());
                    if (entity == null) continue;
                    var at = mob.getAsJsonArray("at");
                    entity.setPos(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble());
                    if (mob.has("health") && entity instanceof LivingEntity living) living.setHealth(mob.get("health").getAsFloat());
                    var pre = post(new net.neoforged.neoforge.event.tick.EntityTickEvent.Pre(entity));
                    if (pre.isCanceled()) {
                        canceled.add(mob.get("id").getAsInt());
                        continue;
                    }
                    post(new net.neoforged.neoforge.event.tick.EntityTickEvent.Post(entity));
                }
                if (!canceled.isEmpty()) e.set("canceled", canceled);
            }
            case "chunks" -> {
                // Chunks Horizon loaded and unloaded since the last tick: empty stand-ins at their place.
                for (var c : e.in.getAsJsonArray("chunks")) {
                    var chunk = c.getAsJsonArray();
                    var level = new net.minecraft.world.level.chunk.LevelChunk(e.level,
                            new net.minecraft.world.level.ChunkPos(chunk.get(0).getAsInt(), chunk.get(1).getAsInt()));
                    switch (chunk.get(2).getAsString()) {
                        case "new" -> post(new net.neoforged.neoforge.event.level.ChunkEvent.Load(level, true));
                        case "load" -> post(new net.neoforged.neoforge.event.level.ChunkEvent.Load(level, false));
                        default -> post(new net.neoforged.neoforge.event.level.ChunkEvent.Unload(level));
                    }
                }
            }
            default -> {}
        }
    }

    private static Explosion explosion(Event121 e) {
        var at = e.has("at") ? e.in.getAsJsonArray("at") : null;
        double x = at == null ? 0 : at.get(0).getAsDouble(), y = at == null ? 0 : at.get(1).getAsDouble(), z = at == null ? 0 : at.get(2).getAsDouble();
        var source = e.has("entity") ? e.entity() : null;
        return new Explosion(e.level, source, x, y, z, e.has("radius") ? e.f("radius") : 4f, e.flag("fire"),
                e.flag("keep") ? Explosion.BlockInteraction.KEEP : Explosion.BlockInteraction.DESTROY);
    }
}
