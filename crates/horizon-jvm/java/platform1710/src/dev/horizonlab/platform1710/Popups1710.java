package dev.horizonlab.platform1710;

import java.awt.image.BufferedImage;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a mod's client alone shows floating in the world after its server told it to (LOTR's alignment gained or lost over
 * a kill): the bridge's player has no client, so the message is handed to the hidden one's handler, the entity it makes is
 * drawn once by its own renderer into quads (its text too, as glyphs of a font sheet), and Horizon is told of it as one
 * more thing of the mods' world, turned to face the player.
 */
public final class Popups1710 {
    private Popups1710() {}

    /** The messages whose client handler only makes such an entity (safe to run for a player that is not the client's). */
    private static final Set<String> SHOWN = Set.of("lotr.common.network.LOTRPacketAlignmentBonus");
    /** Those whose handler only says something in the client's chat, for the player alone. */
    private static final Set<String> SPOKEN = Set.of("lotr.common.network.LOTRPacketNPCSpeech");
    /** A message for the bridge's player is being handled by the client (render thread). */
    static volatile boolean handling;

    static final String FONT_PATH = "textures/horizon/popup_font.png";
    private static final String FONT = "minecraft:" + FONT_PATH;
    /** The font sheet's tints (4 x 4 cells of 128 px; a text's colour takes the nearest). */
    private static final int[] TINTS = {0x000000, 0xFFFFFF, 0xFFEE2C, 0xFFF396, 0xE2578D, 0xFF5555, 0x55FF55, 0xAAAAAA,
            0xFFAA00, 0x5555FF, 0x55FFFF, 0xFF55FF, 0xAA0000, 0x00AA00, 0x555555, 0xFFFF55};

    /** Their ids (no entity's of the game's): `FIRST - n`, taken again in turn, so that Horizon keeps few models. */
    private static final int FIRST = -1_000_000, MOST = 32;
    private static final Map<Integer, Popup> LIVE = new java.util.concurrent.ConcurrentHashMap<>();
    private static int next;

    private record Quad(String texture, double[][] p, double[][] uv) {}

    private static final class Popup {
        double x, y, z;
        /** Ticks left. */
        int left;
        List<Quad> quads;
    }

    /** The quads being read (render thread), null when none are. */
    private static List<Quad> reading;
    /** What was drawn last (texture and tint) and how many came before it: each is a little nearer than the one under it. */
    private static String over = "";
    private static int depth;

    static boolean reading() {
        return reading != null && Hooks1710.capturing;
    }

    /** `SimpleNetworkWrapper.sendTo`: a mod's message to a player (server thread). */
    public static void sent(Object wrapper, Object message, Object to) {
        if (message == null || to == null) return;
        if (to == World1710.player) told(wrapper, message);
        else if (to == Gui1710.viewer) VIEWED.add(message.getClass());
        boolean spoken = SPOKEN.contains(message.getClass().getName());
        if (!spoken && !SHOWN.contains(message.getClass().getName())) return;
        // (The hidden client has its own, by its connection.)
        if (spoken && to != World1710.player) return;
        // The bridge's player, or the hidden client's (they share a mod's player data, which may name either).
        if (to != World1710.player && !"HorizonView".equals(String.valueOf(nameOf(to)))) return;
        Gui1710.renderLater(() -> {
            show(message);
            return null;
        });
    }

    /** What mods sent the bridge's own player, whose client is the hidden one (its screens show what such messages
     *  say: LOTR's fast-travel clock, its alignments); and the kinds that one was sent by itself. Server thread. */
    private static final List<Object[]> OWN = new ArrayList<>();
    private static final Set<Class<?>> VIEWED = new java.util.HashSet<>();

    private static void told(Object wrapper, Object message) {
        String name = message.getClass().getName();
        // (Those have a way of their own, below.)
        // (Nor one that opens a screen there, which nobody asked for.)
        boolean opens = name.contains("GUI") || name.contains("Gui") || name.contains("Screen") || name.contains("Login");
        if (opens) Dropped1710.note(Dropped1710.Kind.LOST, "message to the player " + message.getClass().getSimpleName(), "opens a screen in a client nobody sees");
        else if (!SHOWN.contains(name) && !SPOKEN.contains(name)) {
            // (Those sent at the login wait for that client, which comes later. Too many: the newest say how things are now.)
            if (OWN.size() >= 256) {
                Object[] oldest = OWN.remove(0);
                Dropped1710.note(Dropped1710.Kind.LOST, "message to the player " + oldest[1].getClass().getSimpleName(), "too many at once for the screens' client");
            }
            OWN.add(new Object[] {wrapper, message});
        }
    }

    /** After each tick: to the hidden client, unless it got its own. */
    static void handOn() {
        Object viewer = Gui1710.viewer;
        if (viewer == null || OWN.isEmpty()) {
            VIEWED.clear();
            return;
        }
        List<Object[]> all = new ArrayList<>(OWN);
        OWN.clear();
        Set<Class<?>> had = new java.util.HashSet<>(VIEWED);
        for (Object[] one : all) {
            String kind = "message to the player " + one[1].getClass().getSimpleName();
            if (had.contains(one[1].getClass())) {
                Dropped1710.note(Dropped1710.Kind.EXPECTED, kind, "the screens' client got its own");
            } else {
                try {
                    for (Method m : one[0].getClass().getMethods()) {
                        if (!m.getName().equals("sendTo") || m.getParameterCount() != 2 || !m.getParameterTypes()[1].isInstance(viewer)) continue;
                        m.invoke(one[0], one[1], viewer);
                        break;
                    }
                    Dropped1710.note(Dropped1710.Kind.EXPECTED, kind, "handed on to the screens' client");
                } catch (Throwable t) {
                    Dropped1710.note(Dropped1710.Kind.FAILED, kind, World1710.causeOf(t));
                }
            }
        }
        VIEWED.clear();
    }

    private static Object nameOf(Object player) {
        try {
            return Content1710.named(player.getClass(), "func_70005_c_").invoke(player);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The message handled as the client would, and what that put in its world taken out and drawn (render thread). */
    private static void show(Object message) throws Exception {
        Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        Object world = Content1710.field(mc, "field_71441_e");
        if (world == null || Content1710.field(mc, "field_71439_g") == null) return;
        Set<?> all = (Set<?>) Content1710.field(world, "field_73032_d");
        Set<Object> before = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        before.addAll(all);
        Object handler = Class.forName(message.getClass().getName() + "$Handler", true, message.getClass().getClassLoader()).getConstructor().newInstance();
        speechInChat(message.getClass().getClassLoader());
        handling = true;
        try {
            for (Method m : handler.getClass().getMethods()) {
                if (m.getName().equals("onMessage") && m.getParameterCount() == 2 && m.getParameterTypes()[0].isInstance(message) && !m.isBridge()) {
                    m.invoke(handler, message, null);
                    break;
                }
            }
        } finally {
            handling = false;
        }
        Class<?> entity = World1710.type("net.minecraft.entity.Entity");
        for (Object made : new ArrayList<Object>(all)) {
            if (before.contains(made)) continue;
            Content1710.named(world.getClass(), "func_72900_e", entity).invoke(world, made);
            all.remove(made);
            List<Quad> quads = draw(made);
            if (quads.isEmpty()) continue;
            Popup p = new Popup();
            p.x = ((Number) Content1710.field(made, "field_70165_t")).doubleValue();
            p.y = ((Number) Content1710.field(made, "field_70163_u")).doubleValue();
            p.z = ((Number) Content1710.field(made, "field_70161_v")).doubleValue();
            Object age = Content1710.field(made, "particleMaxAge");
            // Gone when it would be mostly faded (its last quarter fades; a model here does not).
            p.left = age instanceof Number n ? Math.max(20, n.intValue() * 9 / 10) : 80;
            p.quads = quads;
            LIVE.put(FIRST - (next++ % MOST), p);
            // One a message (the client's own copy of it may have come meanwhile).
            break;
        }
    }

    /** LOTR's speech goes in the chat too (its own option): the bubble it has by default is drawn over the world of a
     *  window nobody sees. */
    static void speechInChat(ClassLoader loader) {
        try {
            Class.forName("lotr.common.LOTRConfig", true, loader).getField("immersiveSpeechChatLog").setBoolean(null, true);
        } catch (Throwable t) {
            // a LOTR without it, or none
        }
    }

    /** The entity drawn by its renderer at the origin, seen by someone looking south and level. */
    private static List<Quad> draw(Object target) throws Exception {
        Class<?> entity = World1710.type("net.minecraft.entity.Entity");
        Class<?> managerType = World1710.type("net.minecraft.client.renderer.entity.RenderManager");
        java.lang.reflect.Field instance = managerType.getDeclaredField("field_78727_a");
        instance.setAccessible(true);
        Object manager = instance.get(null);
        World1710.renderInfo();
        Object renderer = Content1710.bySignature(managerType, World1710.type("net.minecraft.client.renderer.entity.Render"), entity).invoke(manager, target);
        List<Quad> quads = new ArrayList<>();
        if (renderer == null) return quads;
        Object yaw = Content1710.field(manager, "field_78735_i"), pitch = Content1710.field(manager, "field_78732_j");
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        org.lwjgl.opengl.GL11.glPushMatrix();
        org.lwjgl.opengl.GL11.glLoadIdentity();
        Content1710.setField(manager, "field_78735_i", 0f);
        Content1710.setField(manager, "field_78732_j", 0f);
        Hooks1710.layers = new java.util.LinkedHashMap<>();
        Hooks1710.capturing = true;
        reading = quads;
        over = "";
        depth = 0;
        try {
            Content1710.named(renderer.getClass(), "func_76986_a", entity, double.class, double.class, double.class, float.class, float.class)
                    .invoke(renderer, target, 0.0, 0.0, 0.0, 0f, 0f);
        } finally {
            reading = null;
            Hooks1710.capturing = false;
            Hooks1710.layers = null;
            Content1710.setField(manager, "field_78735_i", yaw);
            Content1710.setField(manager, "field_78732_j", pitch);
            org.lwjgl.opengl.GL11.glPopMatrix();
        }
        return quads;
    }

    /** A quad drawn while one is read, in its own space. */
    static void quad(String texture, double[][] p, double[][] uv) {
        add(texture, texture, p, uv);
    }

    private static void add(String texture, String what, double[][] p, double[][] uv) {
        if (!what.equals(over)) {
            over = what;
            depth++;
        }
        // Drawn without a depth test there, one over the other; here each stands a little before the last (towards the viewer).
        for (double[] v : p) v[2] -= 0.004 * depth;
        reading.add(new Quad(texture, p, uv));
    }

    /** Text drawn while one is read: its glyphs, from the sheet's cell of the nearest colour. */
    static void text(Object text, int x, int y, int colour) {
        if (text == null) return;
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object font = Content1710.field(mc, "field_71466_p");
            Method width = Content1710.named(font.getClass(), "func_78263_a", char.class);
            double[] m = Hooks1710.matrix();
            int tint = 0, best = Integer.MAX_VALUE;
            for (int i = 0; i < TINTS.length; i++) {
                int far = 0;
                for (int s = 0; s < 24; s += 8) {
                    int d = (TINTS[i] >> s & 255) - (colour >> s & 255);
                    far += d * d;
                }
                if (far < best) {
                    best = far;
                    tint = i;
                }
            }
            String plain = java.text.Normalizer.normalize(String.valueOf(text).replaceAll("\u00a7.", ""), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "");
            double at = x;
            for (char c : plain.toCharArray()) {
                if (c < 32 || c > 126) c = '?';
                int wide = ((Number) width.invoke(font, c)).intValue();
                if (c != ' ' && wide > 1) {
                    double w = wide - 1, h = 8;
                    double[][] corners = {{at, y + h}, {at + w, y + h}, {at + w, y}, {at, y}};
                    double u = (tint % 4) * 128 + (c % 16) * 8, v = (tint / 4) * 128 + (c / 16) * 8;
                    // A hair inside the glyph's cell: no line of its neighbour's.
                    double e = 0.02;
                    double[][] uv = {{u + e, v + h - e}, {u + w - e, v + h - e}, {u + w - e, v + e}, {u + e, v + e}};
                    double[][] p = new double[4][];
                    for (int k = 0; k < 4; k++) {
                        double px = corners[k][0], py = corners[k][1];
                        p[k] = new double[] {m[0] * px + m[1] * py + m[3], m[4] * px + m[5] * py + m[7], m[8] * px + m[9] * py + m[11]};
                        uv[k][0] /= 512;
                        uv[k][1] /= 512;
                    }
                    add(FONT, FONT + tint, p, uv);
                }
                at += wide;
            }
        } catch (Throwable t) {
            System.err.println("[horizon] a popup's text: " + t);
        }
    }

    /** The font in each tint, as `World1710.texture` answers a texture. */
    static String font() throws Exception {
        BufferedImage image;
        try (java.io.InputStream in = Popups1710.class.getClassLoader().getResourceAsStream("assets/minecraft/textures/font/ascii.png")) {
            if (in == null) return "";
            image = javax.imageio.ImageIO.read(in);
        }
        byte[] rgba = new byte[512 * 512 * 4];
        for (int y = 0; y < 512; y++)
            for (int x = 0; x < 512; x++) {
                int argb = image.getRGB((x % 128) * image.getWidth() / 128, (y % 128) * image.getHeight() / 128);
                int tint = TINTS[y / 128 * 4 + x / 128], o = (y * 512 + x) * 4;
                rgba[o] = (byte) (tint >> 16);
                rgba[o + 1] = (byte) (tint >> 8);
                rgba[o + 2] = (byte) tint;
                rgba[o + 3] = (byte) (argb >>> 24);
            }
        return "512,512," + java.util.Base64.getEncoder().encodeToString(rgba);
    }

    static boolean is(int id) {
        return id <= FIRST && id > FIRST - MOST;
    }

    /** Those shown now, as `World1710.entities` lists the world's (server thread, each tick), a tick older. */
    static void list(StringBuilder out) {
        if (LIVE.isEmpty()) return;
        double[] look = World1710.look;
        for (Map.Entry<Integer, Popup> e : LIVE.entrySet()) {
            Popup p = e.getValue();
            if (--p.left <= 0) {
                LIVE.remove(e.getKey(), p);
                continue;
            }
            out.append(e.getKey()).append(",horizon.popup").append(FIRST - e.getKey());
            for (double v : new double[] {p.x, stands(p), p.z, look == null ? 180 : ((look[3] + 180) % 360 + 360) % 360, look == null ? 0 : look[4]}) {
                out.append(',');
                World1710.fixed(out, v, 1000);
            }
            // Its health, a size too small to be in the way of a hit, and not a living thing.
            out.append(",0.0,0.06,0.06,0;");
        }
    }

    /** The height its stand-in keeps to in its cell (`Tiles1710.OVER`); its model is that much lower or higher. */
    private static double stands(Popup p) {
        return Math.floor(p.y) + Tiles1710.OVER;
    }

    /** Its model, tilted to face the player as they look up or down now. */
    static String model(int id) {
        Popup popup = LIVE.get(id);
        if (popup == null) return "";
        double[] look = World1710.look;
        double tilt = Math.toRadians(look == null ? 0 : look[4]), c = Math.cos(tilt), s = Math.sin(tilt);
        Map<String, StringBuilder> layers = new java.util.LinkedHashMap<>();
        for (Quad q : popup.quads) {
            StringBuilder out = layers.computeIfAbsent(q.texture, k -> new StringBuilder());
            // Both faces, lit from above alike (it has no shade of its own).
            for (int side = 0; side < 2; side++) {
                for (int k = 0; k < 4; k++) {
                    int i = side == 0 ? k : 3 - k;
                    double[] p = q.p[i];
                    for (double v : new double[] {p[0], p[1] * c - p[2] * s + popup.y - stands(popup), p[1] * s + p[2] * c, q.uv[i][0], q.uv[i][1]}) {
                        World1710.fixed(out, v, 100000);
                        out.append(',');
                    }
                    out.append("0,1,0;");
                }
            }
        }
        StringBuilder all = new StringBuilder();
        for (Map.Entry<String, StringBuilder> e : layers.entrySet()) {
            if (all.length() > 0) all.append('\u001e');
            all.append(e.getKey()).append('|').append(e.getValue());
        }
        return all.toString();
    }
}
