package dev.horizonlab.platform1710;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The particles a mod's client makes with classes of its own (LOTR's elven glow, leaves, river water, morgul portal):
 * vanilla's come by name ({@code World1710.particle}), these have none. Each is noted as it is made ({@link #made}),
 * whichever renderer the mod keeps it in, and once a tick those alive are drawn by their own code into one model about the
 * player, which Horizon shows as one more thing of the mods' world. The render thread's, but for {@link #list} and
 * {@link #model}.
 */
public final class Particles1710 {
    private Particles1710() {}

    static final int ID = -2_000_000;
    /** Past this the oldest go: the model is sent again each tick. */
    private static final int MOST = 300;
    private static final double FAR = 32;

    private static final class Alive {
        final Object fx;
        int age = -1, still;

        Alive(Object fx) {
            this.fx = fx;
        }
    }

    private record Drawn(double x, double y, double z, String model) {}

    private static final List<Alive> ALIVE = new ArrayList<>();
    private static volatile Drawn drawn;
    private static volatile boolean waiting;
    private static final java.util.Set<String> FAILED = new java.util.HashSet<>();
    private static Method render, start, finish;

    /** `new EntityFX(world, ...)`, of any class. */
    public static void made(Object fx) {
        if (fx == null || fx.getClass().getName().startsWith("net.minecraft")) return;
        synchronized (ALIVE) {
            if (ALIVE.size() >= MOST) ALIVE.remove(0);
            ALIVE.add(new Alive(fx));
        }
    }

    /** At a tick's end: drawn anew by their render thread, unless it has not come to the last time yet. */
    static void tick() {
        if (waiting) return;
        synchronized (ALIVE) {
            if (ALIVE.isEmpty()) {
                drawn = null;
                return;
            }
        }
        waiting = true;
        Gui1710.renderLater(() -> {
            try {
                drawn = draw();
            } finally {
                waiting = false;
            }
            return null;
        });
    }

    private static double at(Object fx, String field) {
        return ((Number) Content1710.field(fx, field)).doubleValue();
    }

    private static Drawn draw() throws Exception {
        double[] look = World1710.look;
        if (look == null) return null;
        List<Object> shown = new ArrayList<>();
        synchronized (ALIVE) {
            for (java.util.Iterator<Alive> i = ALIVE.iterator(); i.hasNext(); ) {
                Alive a = i.next();
                // `particleAge` stands still for one its mod made and never showed, or let go of.
                int age = ((Number) Content1710.field(a.fx, "field_70546_d")).intValue();
                a.still = age == a.age ? a.still + 1 : 0;
                a.age = age;
                if (Boolean.TRUE.equals(Content1710.field(a.fx, "field_70128_L")) || a.still > 40) {
                    i.remove();
                    continue;
                }
                // (Its first tick may be its last look at where it is made: nothing until it lives.)
                if (age > 0 && Math.abs(at(a.fx, "field_70165_t") - look[0]) < FAR && Math.abs(at(a.fx, "field_70163_u") - look[1]) < FAR
                        && Math.abs(at(a.fx, "field_70161_v") - look[2]) < FAR) shown.add(a.fx);
            }
        }
        if (shown.isEmpty()) return null;
        Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        Class<?> fxType = World1710.type("net.minecraft.client.particle.EntityFX");
        Class<?> tessType = World1710.type("net.minecraft.client.renderer.Tessellator");
        Class<?> location = World1710.type("net.minecraft.util.ResourceLocation");
        java.lang.reflect.Field instance = tessType.getDeclaredField("field_78398_a");
        instance.setAccessible(true);
        Object tess = instance.get(null);
        if (render == null) {
            start = Content1710.named(tessType, "func_78382_b");
            finish = Content1710.named(tessType, "func_78381_a");
            render = Content1710.named(fxType, "func_70539_a", tessType, float.class, float.class, float.class, float.class, float.class, float.class);
        }
        Object textures = Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc);
        Method bind = Content1710.named(textures.getClass(), "func_110577_a", location);
        Object[] sheets = new Object[3];
        String[] names = {"textures/particle/particles.png", "textures/atlas/blocks.png", "textures/atlas/items.png"};
        for (int i = 0; i < 3; i++) sheets[i] = location.getConstructor(String.class).newInstance(names[i]);
        // Everything is about this place, in the middle of a block's upper half (its light is the model's).
        double x = Math.floor(look[0]) + 0.5, y = Math.floor(look[1]) + 1.5, z = Math.floor(look[2]) + 0.5;
        String[] eye = {"field_70556_an", "field_70554_ao", "field_70555_ap"};
        double[] origin = {x, y, z}, was = new double[3];
        java.lang.reflect.Field[] eyes = new java.lang.reflect.Field[3];
        for (int i = 0; i < 3; i++) {
            eyes[i] = fxType.getDeclaredField(eye[i]);
            eyes[i].setAccessible(true);
            was[i] = eyes[i].getDouble(null);
            eyes[i].setDouble(null, origin[i]);
        }
        // `ActiveRenderInfo.updateRenderInfo`: the way a particle turns to face the player.
        double yaw = Math.toRadians(look[3]), pitch = Math.toRadians(look[4]);
        float rx = (float) Math.cos(yaw), rz = (float) Math.sin(yaw), ryz = (float) (-rz * Math.sin(pitch)), rxy = (float) (rx * Math.sin(pitch)),
                rxz = (float) Math.cos(pitch);
        LinkedHashMap<String, StringBuilder> layers = new LinkedHashMap<>();
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        org.lwjgl.opengl.GL11.glPushMatrix();
        org.lwjgl.opengl.GL11.glLoadIdentity();
        Hooks1710.layers = layers;
        Hooks1710.capturing = true;
        try {
            for (Object fx : shown) {
                try {
                    int layer = ((Number) Content1710.named(fx.getClass(), "func_70537_b").invoke(fx)).intValue();
                    // Of the sheet of its layer; one of layer 3 binds and draws its own.
                    boolean own = layer < 0 || layer > 2;
                    if (!own) {
                        bind.invoke(textures, sheets[layer]);
                        start.invoke(tess);
                    }
                    render.invoke(fx, tess, 1f, rx, rxz, rz, ryz, rxy);
                    if (!own) finish.invoke(tess);
                } catch (Throwable t) {
                    abandon(tess);
                    if (FAILED.add(fx.getClass().getName())) System.err.println("[horizon] a particle not drawn, " + fx.getClass().getName() + ": " + World1710.causeOf(t));
                }
            }
        } finally {
            Hooks1710.capturing = false;
            Hooks1710.layers = null;
            for (int i = 0; i < 3; i++) eyes[i].setDouble(null, was[i]);
            org.lwjgl.opengl.GL11.glPopMatrix();
        }
        StringBuilder all = new StringBuilder();
        for (Map.Entry<String, StringBuilder> e : layers.entrySet()) {
            if (e.getValue().length() == 0) continue;
            if (all.length() > 0) all.append('\u001e');
            all.append(e.getKey()).append('|').append(e.getValue());
        }
        return all.length() == 0 ? null : new Drawn(x, y, z, all.toString());
    }

    /** One that failed halfway leaves the tessellator drawing: every draw after it would fail too. */
    private static void abandon(Object tess) {
        try {
            if (Boolean.TRUE.equals(Content1710.field(tess, "field_78415_z"))) finish.invoke(tess);
        } catch (Throwable t) {
            // as it was
        }
    }

    static void list(StringBuilder out) {
        Drawn d = drawn;
        if (d == null) return;
        out.append(ID).append(",horizon.particles");
        // Facing so that the model is drawn as it is (Horizon turns a mob's by 180 - yaw).
        for (double v : new double[] {d.x, d.y, d.z, 180, 0}) {
            out.append(',');
            World1710.fixed(out, v, 1000);
        }
        out.append(",0.0,0.06,0.06,0;");
    }

    static String model() {
        Drawn d = drawn;
        return d == null ? "" : d.model;
    }
}
