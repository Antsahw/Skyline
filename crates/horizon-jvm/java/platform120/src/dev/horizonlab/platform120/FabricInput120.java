package dev.horizonlab.platform120;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * The client events of Fabric mods that aren't in the game's own calls here: Porting Lib's (clicks,
 * buttons, the wheel, keys: how Forge's mods are carried to Fabric) and Fabric API's drawing in the
 * world. Fired by name, for either may be missing.
 */
final class FabricInput120 {
    private FabricInput120() {}

    private static final String PORTING = "io.github.fabricators_of_create.porting_lib.event.client.";
    private static final String DRAWING = "net.fabricmc.fabric.api.client.rendering.v1.";
    private static final Map<String, Event<?>> EVENTS = new HashMap<>();
    private static final java.util.Set<String> FAILED = new java.util.HashSet<>();

    private static Class<?> type(String name) {
        try {
            return Class.forName(name, true, FabricInput120.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Event<?> event(String in, String field) {
        return EVENTS.computeIfAbsent(in + "." + field, key -> {
            var holder = type(in);
            try {
                return holder == null ? null : (Event<?>) holder.getField(field).get(null);
            } catch (ReflectiveOperationException e) {
                return null;
            }
        });
    }

    /** The event's listeners told, through its invoker's one method; what they answered, or null. */
    private static Object fire(String in, String field, Object... args) {
        var event = event(in, field);
        if (event == null) return null;
        Object invoker = event.invoker();
        for (Class<?> callback : invoker.getClass().getInterfaces()) {
            for (Method m : callback.getMethods()) {
                if (!Modifier.isAbstract(m.getModifiers()) || m.getParameterCount() != args.length) continue;
                try {
                    return m.invoke(invoker, args);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    Throwable cause = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
                    if (FAILED.add(in + field + cause.getClass())) {
                        System.out.println("FabricInput120: a listener of " + field + " failed: " + cause);
                        var at = cause.getStackTrace();
                        for (int i = 0; i < Math.min(at.length, 8); i++) System.out.println("    at " + at[i]);
                    }
                    return null;
                }
            }
        }
        return null;
    }

    /** Whether mods here hear clicks, buttons and the wheel (Porting Lib is there). */
    static boolean hears() {
        return event(PORTING + "InteractEvents", "USE") != null;
    }

    static Input120.Said use(Minecraft client, InteractionHand hand) {
        if (fire(PORTING + "InteractEvents", "USE", client, client.hitResult, hand) instanceof InteractionResult said
                && said != InteractionResult.PASS) {
            return new Input120.Said(true, said.shouldSwing());
        }
        if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            var said = net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.invoker().interact(client.player, client.level, hand, hit);
            // A success still goes to the server, whose half has its own part; another answer ends the click.
            if (said == InteractionResult.SUCCESS) return Input120.Said.ENDED;
            if (said != InteractionResult.PASS) return new Input120.Said(true, false);
        }
        return Input120.Said.NOTHING;
    }

    static Input120.Said attack(Minecraft client) {
        if (fire(PORTING + "InteractEvents", "ATTACK", client, client.hitResult) instanceof InteractionResult said
                && said != InteractionResult.PASS) {
            return new Input120.Said(true, said.shouldSwing());
        }
        if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            var said = net.fabricmc.fabric.api.event.player.AttackBlockCallback.EVENT.invoker().interact(client.player, client.level,
                    InteractionHand.MAIN_HAND, hit.getBlockPos(), hit.getDirection());
            // MultiPlayerGameModeMixin: only a success tells the server of the hit; another answer ends it.
            if (said != InteractionResult.PASS && said != InteractionResult.SUCCESS) return new Input120.Said(true, true);
        }
        return Input120.Said.NOTHING;
    }

    static boolean button(int button, boolean down) {
        var actions = type(PORTING + "MouseInputEvents$Action");
        if (actions == null) return false;
        try {
            Object action = actions.getMethod("get", int.class).invoke(null, down ? 1 : 0);
            if (Boolean.TRUE.equals(fire(PORTING + "MouseInputEvents", "BEFORE_BUTTON", button, 0, action))) return true;
            fire(PORTING + "MouseInputEvents", "AFTER_BUTTON", button, 0, action);
        } catch (ReflectiveOperationException e) {
            // another version of it, with no such action
        }
        return false;
    }

    static boolean scroll(double by) {
        return Boolean.TRUE.equals(fire(PORTING + "MouseInputEvents", "BEFORE_SCROLL", 0.0, by));
    }

    static void key(int key, boolean down) {
        fire(PORTING + "KeyInputCallback", "EVENT", key, 0, down ? 1 : 0, 0);
    }

    static void world(Minecraft client, net.minecraft.client.multiplayer.ClientLevel level) {
        fire(PORTING + "ClientWorldEvents", "LOAD", client, level);
    }

    /** Fabric API's WorldRenderEvents, in the renderer's order, with what there is of a frame. */
    static void draw(Minecraft client, Camera camera) {
        var context = type(DRAWING + "WorldRenderContext");
        if (context == null) return;
        var pose = new com.mojang.blaze3d.vertex.PoseStack();
        var projection = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 512f);
        var frustum = new net.minecraft.client.renderer.culling.Frustum(
                new org.joml.Matrix4f().rotation(camera.rotation().conjugate(new org.joml.Quaternionf())), projection);
        var eye = camera.getPosition();
        frustum.prepare(eye.x, eye.y, eye.z);
        var buffers = Screens120.buffers();
        Object frame = java.lang.reflect.Proxy.newProxyInstance(context.getClassLoader(), new Class<?>[] {context}, (self, m, args) ->
                switch (m.getName()) {
                    case "matrixStack" -> pose;
                    case "tickDelta" -> 1f;
                    case "limitTime" -> 0L;
                    case "blockOutlines", "advancedTranslucency" -> false;
                    case "camera" -> camera;
                    case "frustum" -> frustum;
                    case "projectionMatrix" -> projection;
                    case "consumers" -> buffers;
                    case "world" -> client.level;
                    case "worldRenderer" -> client.levelRenderer;
                    case "gameRenderer" -> client.gameRenderer;
                    case "profiler" -> client.getProfiler();
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    case "toString" -> "a frame of the stand-in client's";
                    default -> null;
                });
        for (String stage : new String[] {"START", "AFTER_SETUP", "BEFORE_ENTITIES", "AFTER_ENTITIES", "AFTER_TRANSLUCENT", "LAST", "END"}) {
            fire(DRAWING + "WorldRenderEvents", stage, frame);
            buffers.endBatch();
        }
    }
}
