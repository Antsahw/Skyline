package dev.horizonlab.platform1710;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Deflater;

/**
 * The client's screens, seen from outside: a screen is opened on the render thread, the frame it draws is read back
 * from the window (hidden or offscreen) as an image, and the mouse and keys come from the caller.
 */
final class Gui1710 {
    private Gui1710() {}

    private static final ConcurrentLinkedQueue<Runnable> TASKS = new ConcurrentLinkedQueue<>();
    private static volatile String frame = "";
    private static volatile boolean want;
    private static volatile int frames;
    private static boolean registered;

    /** The render thread's hook: queued work before a frame, the frame read after it. */
    public static final class Frames {
        @SubscribeEvent
        public void render(TickEvent.RenderTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                for (Runnable task; (task = TASKS.poll()) != null; ) {
                    try {
                        task.run();
                    } catch (Throwable t) {
                        System.err.println("[horizon] gui task failed: " + t);
                    }
                }
            } else if (want) {
                want = false;
                try {
                    frame = read();
                } catch (Throwable t) {
                    frame = "error:" + t;
                }
                frames++;
            }
        }
    }

    static synchronized void register() throws Exception {
        if (registered) return;
        Class<?> common = World1710.type("cpw.mods.fml.common.FMLCommonHandler");
        Object handler = common.getMethod("instance").invoke(null);
        Object bus = handler.getClass().getMethod("bus").invoke(handler);
        for (Method m : bus.getClass().getMethods()) {
            if (m.getName().equals("register") && m.getParameterTypes().length == 1) m.invoke(bus, new Frames());
        }
        registered = true;
    }

    /** Runs `job` on the render thread (before its next frame) and waits for its answer. */
    static Object onRender(java.util.concurrent.Callable<Object> job) throws Exception {
        register();
        java.util.concurrent.FutureTask<Object> task = new java.util.concurrent.FutureTask<>(job);
        TASKS.add(task);
        return task.get(3, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** `w,h,base64(zlib(RGBA, top row first))` of the window's last frame. */
    private static String read() throws Exception {
        Object game = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        int w = ((Number) Content1710.field(game, "field_71443_c")).intValue();
        int h = ((Number) Content1710.field(game, "field_71440_d")).intValue();
        ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
        org.lwjgl.opengl.GL11.glReadBuffer(org.lwjgl.opengl.GL11.GL_BACK);
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, w, h, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
        byte[] rows = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            pixels.position((h - 1 - y) * w * 4);
            pixels.get(rows, y * w * 4, w * 4);
        }
        Deflater z = new Deflater(1);
        z.setInput(rows);
        z.finish();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[65536];
        while (!z.finished()) out.write(chunk, 0, z.deflate(chunk));
        return w + "," + h + "," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    /** The player the screens belong to: the client's own, joined to the runtime's server like in a game of one. */
    static volatile Object viewer;

    /** Joins the client to the integrated server over its local endpoint; the server-side player is `viewer`. */
    static synchronized String join() throws Exception {
        register();
        if (viewer != null) return "joined";
        Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
        Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
        Object server = World1710.serverObject();
        Class<?> serverClass = World1710.type("net.minecraft.server.MinecraftServer");
        Object system = Content1710.named(serverClass, "func_147137_ag").invoke(server);
        java.net.SocketAddress address = (java.net.SocketAddress) Content1710.named(system.getClass(), "func_151270_a").invoke(system);
        // FML's client side waits for its handshake latch, which a game it started itself has made.
        Object clientHandler = World1710.type("cpw.mods.fml.client.FMLClientHandler").getMethod("instance").invoke(null);
        java.lang.reflect.Field latch = clientHandler.getClass().getDeclaredField("playClientBlock");
        latch.setAccessible(true);
        if (latch.get(clientHandler) == null) latch.set(clientHandler, new java.util.concurrent.CountDownLatch(0));
        Class<?> network = World1710.type("net.minecraft.network.NetworkManager");
        Object manager = Content1710.named(network, "func_150722_a", java.net.SocketAddress.class).invoke(null, address);
        Class<?> loginClient = World1710.type("net.minecraft.client.network.NetHandlerLoginClient");
        Object login = loginClient.getDeclaredConstructor(network, mcClass, World1710.type("net.minecraft.client.gui.GuiScreen")).newInstance(manager, mc, null);
        Content1710.named(network, "func_150719_a", World1710.type("net.minecraft.network.INetHandler")).invoke(manager, login);
        Class<?> state = World1710.type("net.minecraft.network.EnumConnectionState");
        Object loginState = null;
        for (Object c : state.getEnumConstants()) if (String.valueOf(c).equals("LOGIN")) loginState = c;
        Class<?> hello = World1710.type("net.minecraft.network.handshake.client.C00Handshake");
        Object handshake = hello.getDeclaredConstructor(int.class, String.class, int.class, state).newInstance(5, address.toString(), 0, loginState);
        Class<?> packet = World1710.type("net.minecraft.network.Packet");
        Class<?> listener = World1710.type("io.netty.util.concurrent.GenericFutureListener");
        Method send = Content1710.named(network, "func_150725_a", packet, listener.arrayType());
        send.invoke(manager, handshake, java.lang.reflect.Array.newInstance(listener, 0));
        Object session = Content1710.named(mcClass, "func_110432_I").invoke(mc);
        Object profile = Content1710.named(session.getClass(), "func_148256_e").invoke(session);
        Class<?> start = World1710.type("net.minecraft.network.login.client.C00PacketLoginStart");
        send.invoke(manager, start.getDeclaredConstructor(profile.getClass().getSuperclass() == Object.class ? profile.getClass() : World1710.type("com.mojang.authlib.GameProfile")).newInstance(profile), java.lang.reflect.Array.newInstance(listener, 0));
        Content1710.field(mc, "field_71453_ak"); // the connection is the client's
        java.lang.reflect.Field mine = mcClass.getDeclaredField("field_71453_ak");
        mine.setAccessible(true);
        mine.set(mc, manager);
        long until = System.currentTimeMillis() + 30_000;
        java.lang.reflect.Field thePlayer = mcClass.getDeclaredField("field_71439_g");
        thePlayer.setAccessible(true);
        while (thePlayer.get(mc) == null && System.currentTimeMillis() < until) Thread.sleep(50);
        if (thePlayer.get(mc) == null) return "no player";
        String name = String.valueOf(Content1710.call(Content1710.named(World1710.type("net.minecraft.entity.player.EntityPlayer"), "func_70005_c_"), thePlayer.get(mc)));
        viewer = World1710.onServer(() -> {
            Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            return Content1710.named(list.getClass(), "func_152612_a", String.class).invoke(list, name);
        });
        if (viewer == null) return "no server player";
        // The menu the client was on gives way to the game.
        TASKS.add(() -> {
            try {
                Content1710.named(mcClass, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, (Object) null);
            } catch (Throwable t) {
                System.err.println("[horizon] gui leave menu: " + t);
            }
        });
        Thread.sleep(1500);
        return "joined " + name + ", screen " + screen();
    }

    /** The screen the client shows now ("" for none). */
    static String screen() throws Exception {
        Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
        Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
        Object screen = Content1710.field(mc, "field_71462_r");
        return screen == null ? "" : screen.getClass().getName();
    }

    /** Waits for a screen to open (the server's packet to arrive); its class, or "". */
    private static String awaitScreen(long ms) throws Exception {
        long until = System.currentTimeMillis() + ms;
        String name = screen();
        while (name.isEmpty() && System.currentTimeMillis() < until) {
            Thread.sleep(50);
            name = screen();
        }
        return name;
    }

    /** The server-side action `act` made by the client's own player, standing at (x, y, z). */
    private static void asViewer(double x, double y, double z, java.util.concurrent.Callable<Object> act) throws Exception {
        World1710.init();
        // First there: the client gets the chunk (and the tile entities in it) before it is asked to open a screen of them.
        World1710.onServer(() -> {
            Content1710.named(World1710.type("net.minecraft.entity.Entity"), "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(viewer, x, y, z, 0f, 0f);
            Object abilities = Content1710.field(viewer, "field_71075_bZ");
            java.lang.reflect.Field harmless = abilities.getClass().getDeclaredField("field_75102_a");
            harmless.setAccessible(true);
            harmless.setBoolean(abilities, true);
            return null;
        });
        Thread.sleep(1500);
        World1710.onServer(() -> {
            Object saved = World1710.takePlayer(viewer);
            try {
                return act.call();
            } finally {
                World1710.takePlayer(saved);
            }
        });
    }

    /** The client's player uses block (x, y, z); the screen that opens, or "". */
    static String useBlock(int x, int y, int z, int side) throws Exception {
        join();
        if (!screen().isEmpty()) close();
        asViewer(x + 0.5, y + 1.0, z + 0.5, () -> {
            Object block = World1710.blockAt(x, y, z);
            Class<?> w = World1710.type("net.minecraft.world.World");
            Class<?> entityPlayer = World1710.type("net.minecraft.entity.player.EntityPlayer");
            Content1710.named(block.getClass(), "func_149727_a", w, int.class, int.class, int.class, entityPlayer, int.class, float.class, float.class, float.class)
                    .invoke(block, World1710.worldObject(), x, y, z, viewer, side, 0.5f, 0.5f, 0.5f);
            return null;
        });
        String screen = awaitScreen(3000);
        Object open = World1710.onServer(() -> Content1710.field(viewer, "field_71070_bA"));
        return screen + " | server container " + open.getClass().getName() + " window " + Content1710.field(open, "field_75152_c");
    }

    /** The client's player uses entity `id`; the screen that opens, or "". */
    static String useEntity(int id, double x, double y, double z) throws Exception {
        join();
        if (!screen().isEmpty()) close();
        asViewer(x, y, z + 1.5, () -> {
            Object e = Content1710.named(World1710.type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(World1710.worldObject(), id);
            if (e != null) {
                Content1710.named(World1710.type("net.minecraft.entity.player.EntityPlayer"), "func_70998_m", World1710.type("net.minecraft.entity.Entity")).invoke(viewer, e);
            }
            return null;
        });
        return awaitScreen(3000);
    }

    /** The screen is closed (the player's container with it). */
    static String close() throws Exception {
        register();
        TASKS.add(() -> {
            try {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                Content1710.named(game, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, (Object) null);
            } catch (Throwable t) {
                System.err.println("[horizon] gui close: " + t);
            }
        });
        return "";
    }

    /** Opens the screen of class `name` (a no-argument one) on the client and returns its frame. */
    static String open(String name) throws Exception {
        register();
        TASKS.add(() -> {
            try {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                Object screen = name.isEmpty() ? null : World1710.type(name).getDeclaredConstructor().newInstance();
                Content1710.named(game, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, screen);
            } catch (Throwable t) {
                frame = "error:" + t;
            }
        });
        return capture();
    }

    /** The next frame the client draws (zlib-compressed). */
    static String capture() throws Exception {
        register();
        int before = frames;
        frame = "";
        want = true;
        long until = System.currentTimeMillis() + 15_000;
        while (frames == before && System.currentTimeMillis() < until) Thread.sleep(20);
        return frame;
    }

    /** Whether `cls` is an active in-game screen opened by a mod (as opposed to the hidden client's idle main menu). */
    static boolean isModScreen(String cls) {
        if (cls == null || cls.isEmpty()) return false;
        return !(cls.equals("net.minecraft.client.gui.GuiMainMenu")
                || cls.equals("net.minecraft.client.gui.GuiScreen")
                || cls.equals("net.minecraft.client.gui.GuiIngameMenu")
                || cls.equals("net.minecraft.client.gui.GuiDownloadTerrain")
                || cls.equals("net.minecraft.client.gui.GuiGameOver"));
    }

    /** Raw RGBA capture (`class|w,h,base64(RGBA)`) when a mod client `GuiScreen` is currently open, else `""`. */
    static String modFrame() throws Exception {
        String cls = screen();
        if (!isModScreen(cls)) return "";
        return (String) onRender(() -> {
            String now = screen();
            if (!isModScreen(now)) return "";
            Object game = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            int w = ((Number) Content1710.field(game, "field_71443_c")).intValue();
            int h = ((Number) Content1710.field(game, "field_71440_d")).intValue();
            if (w <= 0 || h <= 0) return "";
            ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glReadBuffer(org.lwjgl.opengl.GL11.GL_BACK);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, w, h, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
            int step = (w > 960 || h > 540) ? 2 : 1;
            int ow = w / step, oh = h / step;
            byte[] rgba = new byte[ow * oh * 4];
            for (int y = 0; y < oh; y++) {
                int sy = h - 1 - (y * step);
                for (int x = 0; x < ow; x++) {
                    int si = (sy * w + x * step) * 4;
                    int di = (y * ow + x) * 4;
                    rgba[di] = pixels.get(si);
                    rgba[di + 1] = pixels.get(si + 1);
                    rgba[di + 2] = pixels.get(si + 2);
                    rgba[di + 3] = (byte) 255;
                }
            }
            return now + "|" + ow + "," + oh + "," + Base64.getEncoder().encodeToString(rgba);
        });
    }

    /** Forwards a mouse press or release to the open client `GuiScreen` (coordinates in Horizon's `guiW x guiH`). */
    static String mouse(int x, int y, int button, boolean release, int guiW, int guiH) throws Exception {
        if (!isModScreen(screen())) return "";
        onRender(() -> {
            Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
            Object scr = Content1710.field(mc, "field_71462_r");
            if (scr == null || !isModScreen(scr.getClass().getName())) return null;
            int sw = ((Number) Content1710.field(scr, "field_146294_l")).intValue();
            int sh = ((Number) Content1710.field(scr, "field_146295_m")).intValue();
            int sx = guiW > 0 && sw > 0 ? x * sw / guiW : x;
            int sy = guiH > 0 && sh > 0 ? y * sh / guiH : y;
            String mName = release ? "func_146286_b" : "func_73864_a";
            Method m = Content1710.named(scr.getClass(), mName, int.class, int.class, int.class);
            if (m != null) m.invoke(scr, sx, sy, button);
            return null;
        });
        return modFrame();
    }

    /** Forwards a key press `(ch, lwjgl2Key)` to the open client `GuiScreen` (`keyTyped`). */
    static String key(int ch, int lwjglKey) throws Exception {
        if (!isModScreen(screen())) return "";
        onRender(() -> {
            Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
            Object scr = Content1710.field(mc, "field_71462_r");
            if (scr == null || !isModScreen(scr.getClass().getName())) return null;
            Method m = Content1710.named(scr.getClass(), "func_73869_a", char.class, int.class);
            if (m != null) m.invoke(scr, (char) ch, lwjglKey);
            return null;
        });
        return modFrame();
    }
}
