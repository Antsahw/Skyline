package dev.horizonlab.platform1710;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The client's screens, seen from outside: a screen is opened on the render thread, the frame it draws is read back
 * from the window (hidden or offscreen) as an image, and the mouse and keys come from the caller.
 */
final class Gui1710 {
    private Gui1710() {}

    private static final ConcurrentLinkedQueue<Runnable> TASKS = new ConcurrentLinkedQueue<>();
    private static final Object WAKE = new Object();
    private static boolean woken;

    private static void task(Runnable job) {
        TASKS.add(job);
        wake();
    }

    /** The client draws a frame now: something waits for one. */
    static void wake() {
        synchronized (WAKE) {
            woken = true;
            WAKE.notifyAll();
        }
    }

    /**
     * The client's wait between two frames, in place of its frame limiter (`Transformer1710.minecraft`): nobody sees its
     * window, so it draws when a frame is of use (work for its thread, the HUD or a screen just taken by Horizon, which
     * asks every tick), and else now and then for its own ticks. It drew a hundred a second and more, on the player's GPU.
     */
    static void awaitFrame() {
        boolean screen = false;
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            screen = Content1710.field(mc, "field_71462_r") != null && Content1710.field(mc, "field_71441_e") != null;
        } catch (Throwable t) {
            // as without one
        }
        long until = System.nanoTime() + (screen ? 25_000_000L : 100_000_000L);
        synchronized (WAKE) {
            while (!woken) {
                long left = (until - System.nanoTime()) / 1_000_000L;
                if (left <= 0) break;
                try {
                    WAKE.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
            woken = false;
        }
    }
    /** Work for after a frame (the world let go of: the frame that started with it still draws it). */
    private static final ConcurrentLinkedQueue<Runnable> AFTER = new ConcurrentLinkedQueue<>();
    private static volatile String frame = "";
    private static volatile boolean want;
    private static volatile int frames;
    /** A frame asked for without waiting (`latest`): made after the next frame drawn, kept until taken. */
    private static volatile boolean polled;
    private static volatile String ready = "";
    /** The last frame's pixels as sent (none sent again unchanged), whether sent small (while dragged), and when the
     *  mouse last dragged (frames go small then: a quarter of the bytes, kept up with). */
    private static int shownHash;
    private static boolean shownSmall;
    private static volatile long draggedAt;
    private static boolean registered;

    /**
     * The client reads what the server sends only through `Minecraft.myNetworkManager` (its tick processes that one's
     * packets): when it is gone (a world let go of) while the client's player is still connected, it is that player's
     * connection again, or no window the server opens (a chest's) would ever reach its screen.
     */
    private static void keepConnection() {
        try {
            Class<?> game = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(game, "func_71410_x").invoke(null);
            if (Content1710.field(mc, "field_71453_ak") != null) return;
            Object me = Content1710.field(mc, "field_71439_g");
            Object queue = me == null ? null : Content1710.field(me, "field_71174_a");
            Object nm = queue == null ? null : Content1710.field(queue, "field_147302_e");
            if (nm != null) Content1710.setField(mc, "field_71453_ak", nm);
        } catch (Throwable t) {
            // as it is
        }
    }

    /** The render thread's hook: queued work before a frame, the frame read after it. */
    public static final class Frames {
        // Last, after the mods' own end-of-frame drawing (their HUD, recorded between `HudFrames.open` and here).
        @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST)
        public void render(TickEvent.RenderTickEvent event) {
            if (event.phase == TickEvent.Phase.END) drawn++;
            if (event.phase == TickEvent.Phase.END && hudThisFrame) {
                hudThisFrame = false;
                finishHud();
            }
            if (event.phase == TickEvent.Phase.START) {
                keepConnection();
                // Drawn at the size asked for, whatever the hidden window's own (it may never be made that big).
                own();
                // Nothing behind the screen (the client draws no world): the frame starts see-through each time.
                clear(0f);
                // What the screen draws this frame, as operations (a new screen sends its textures again).
                try {
                    Object game = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
                    Object screen = Content1710.field(game, "field_71462_r");
                    // The viewer stands where Horizon's player stands each frame (between them its own tick would move it).
                    followBridgePlayer(game);
                    if (screen != recorded) Recorder1710.newScreen();
                    recorded = screen;
                    if (screen != null && System.getenv("HORIZON_1710_PIXELS") == null) Recorder1710.begin();
                } catch (Throwable t) {
                    // pixels
                }
                for (Runnable task; (task = TASKS.poll()) != null; ) {
                    try {
                        task.run();
                    } catch (Throwable t) {
                        System.err.println("[horizon] gui task failed: " + t);
                    }
                }
            } else {
                for (Runnable task; (task = AFTER.poll()) != null; ) {
                    try {
                        task.run();
                    } catch (Throwable t) {
                        System.err.println("[horizon] gui task failed: " + t);
                    }
                }
            }
            if (event.phase == TickEvent.Phase.END) opsDrawn = Recorder1710.end();
            if (event.phase == TickEvent.Phase.END && (want || polled)) {
                boolean asked = want;
                want = false;
                polled = false;
                try {
                    String f = read(!asked);
                    if (asked) frame = f;
                    else if (f != null) ready = f;
                } catch (Throwable t) {
                    if (asked) frame = "error:" + t;
                }
                if (asked) frames++;
            }
            if (event.phase == TickEvent.Phase.END && fbo != 0) {
                try {
                    org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);
                } catch (Throwable t) {
                    // as it is
                }
            }
        }
    }

    /** The vanilla parts of the HUD are Horizon's own (drawn there): of the events of the client's HUD only the mods' stay. */
    public static final class HudFilter {
        @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST, receiveCanceled = true)
        public void pre(net.minecraftforge.client.event.RenderGameOverlayEvent.Pre event) {
            if (Hooks1710.hudNow && event.type != net.minecraftforge.client.event.RenderGameOverlayEvent.ElementType.ALL) event.setCanceled(true);
        }
    }

    /** The mods' part of the HUD as operations (`@[...]`), made since the last asked for; "" for none or unchanged. */
    private static volatile String hudReady = "";
    private static volatile long hudPolled;
    private static int hudFrames, hudHash;
    private static volatile String hudLast = "@[]";

    static String hudLatest() throws Exception {
        register();
        hudPolled = System.currentTimeMillis();
        String f = hudReady;
        hudReady = "";
        String images = Recorder1710.takeHudImages();
        if (images.isEmpty()) return f;
        // New images go with the frame, or with the last frame again when none is new.
        String frame = f.isEmpty() ? hudLast : f;
        String inner = frame.length() > 3 ? frame.substring(2, frame.length() - 1) : "";
        return "@[" + images + (inner.isEmpty() ? "" : "," + inner) + "]";
    }

    /** Before the mods' end-of-frame drawing (their HUD: LOTR's alignment bar, its notices): what is drawn until `Frames` is the HUD's. */
    public static final class HudFrames {
        @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.HIGHEST)
        public void open(TickEvent.RenderTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            // Only while Horizon asks for it, and only once it took the last one (it asks every tick).
            if (System.currentTimeMillis() - hudPolled > 3000 || (!hudReady.isEmpty() && ++hudFrames % 4 != 0)) return;
            try {
                Recorder1710.hudOpen();
                hudThisFrame = true;
            } catch (Throwable t) {
                hudThisFrame = false;
            }
        }
    }

    private static boolean hudThisFrame;

    private static void followBridgePlayer(Object mc) {
        try {
            Object from = World1710.bridgePlayer();
            Object to = Content1710.field(mc, "field_71439_g");
            if (from == null || to == null) return;
            if (!java.util.Objects.equals(Content1710.field(from, "field_71093_bK"), Content1710.field(to, "field_71093_bK"))) return;
            double x = ((Number) Content1710.field(from, "field_70165_t")).doubleValue();
            double y = ((Number) Content1710.field(from, "field_70163_u")).doubleValue();
            double z = ((Number) Content1710.field(from, "field_70161_v")).doubleValue();
            float yaw = ((Number) Content1710.field(from, "field_70177_z")).floatValue();
            float pitch = ((Number) Content1710.field(from, "field_70125_A")).floatValue();
            // Horizon's look as told this tick (the bridge player is moved only every few ticks).
            double[] look = World1710.look;
            if (look != null) {
                x = look[0];
                y = look[1];
                z = look[2];
                yaw = (float) look[3];
                pitch = (float) look[4];
            }
            Class<?> entity = World1710.type("net.minecraft.entity.Entity");
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(to, x, y, z, yaw, pitch);
            for (String f : new String[] {"field_70169_q", "field_70142_S"}) Content1710.setField(to, f, x);
            for (String f : new String[] {"field_70167_r", "field_70137_T"}) Content1710.setField(to, f, y);
            for (String f : new String[] {"field_70166_s", "field_70136_U"}) Content1710.setField(to, f, z);
            Content1710.setField(to, "field_70126_B", yaw);
            Content1710.setField(to, "field_70127_C", pitch);
        } catch (Throwable t) {
            // where it was
        }
    }

    /** Its own "Press Shift to dismount" is Horizon's to say (it does, as its player mounts). */
    private static void quietMount(Object ingame) {
        try {
            Object said = Content1710.field(ingame, "field_73838_g");
            if (said == null || String.valueOf(said).isEmpty()) return;
            Object pattern = Content1710.named(World1710.type("net.minecraft.client.resources.I18n"), "func_135052_a", String.class, Object[].class)
                    .invoke(null, "mount.onboard", new Object[] {"\u0001"});
            String[] around = String.valueOf(pattern).split("\u0001", -1);
            String line = String.valueOf(said);
            if (around.length == 2 && line.startsWith(around[0]) && line.endsWith(around[1])) Content1710.setField(ingame, "field_73845_h", 0);
        } catch (Throwable t) {
            // shown, then
        }
    }

    /** The client's own HUD drawn too (its events are the mods' HUD's too), vanilla's parts cancelled; then what was drawn since `open`. */
    private static void finishHud() {
        String drawn = "@[]";
        try {
            Class<?> mcType = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(mcType, "func_71410_x").invoke(null);
            Object ingame = Content1710.field(mc, "field_71456_v");
            if (ingame != null && Content1710.field(mc, "field_71439_g") != null && Content1710.field(mc, "field_71441_e") != null) {
                java.lang.reflect.Method render = Content1710.named(ingame.getClass(), "func_73830_a", float.class, boolean.class, int.class, int.class);
                Object settings = Content1710.field(mc, "field_71474_y");
                Object fancy = Content1710.field(settings, "field_74347_j");
                Object timer = Content1710.field(mc, "field_71428_T");
                float partial = timer == null ? 0f : ((Number) Content1710.field(timer, "field_74281_c")).floatValue();
                // The viewer stands where Horizon's player stands, looking as it looks (the HUD's place, direction, biome).
                followBridgePlayer(mc);
                quietMount(ingame);
                try {
                    Class<?> resolution = World1710.type("net.minecraft.client.gui.ScaledResolution");
                    Object sr = resolution.getConstructor(mcType, int.class, int.class)
                            .newInstance(mc, Content1710.field(mc, "field_71443_c"), Content1710.field(mc, "field_71440_d"));
                    Recorder1710.hudGuiScale = ((Number) Content1710.named(resolution, "func_78325_e").invoke(sr)).intValue();
                } catch (Throwable t) {
                    // the projection's
                }
                Hooks1710.hudNow = true;
                try {
                    // No vignette (it is not one of the events, and would darken Horizon's own screen's edges).
                    if (fancy instanceof Boolean) Content1710.setField(settings, "field_74347_j", Boolean.FALSE);
                    Hooks1710.overlay();
                    if (render != null) render.invoke(ingame, partial, false, 0, 0);
                } finally {
                    Hooks1710.hudNow = false;
                    if (fancy instanceof Boolean) Content1710.setField(settings, "field_74347_j", fancy);
                }
            }
        } catch (Throwable t) {
            // what was drawn is what there is
        } finally {
            drawn = Recorder1710.hudClose();
        }
        int hash = drawn.hashCode();
        // An unchanged frame is not sent again (a texture's image rides the first frame that uses it).
        if (hash != hudHash) {
            hudHash = hash;
            hudReady = drawn;
            hudLast = drawn;
        }
    }

    /** Their world's players are Horizon's stand-ins: none picks up what lies there (Horizon's player takes it up in
     *  Horizon's world, from the drops it is told of), or it went into the inventory lent to a screen as items never had. */
    public static final class NoPickup {
        @SubscribeEvent
        public void pickup(net.minecraftforge.event.entity.player.EntityItemPickupEvent event) {
            event.setCanceled(true);
        }

        /** A ghost of Horizon's mobs (`World1710.ghosts`) attacked by one of theirs: Horizon's mob takes it. */
        @SubscribeEvent
        public void attacked(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
            // (Horizon tells of a hit it deals itself: the mods' to judge, not this one's.)
            if (Events1710.telling) return;
            try {
                Object source = event.source;
                Object attacker = Content1710.named(World1710.type("net.minecraft.util.DamageSource"), "func_76346_g").invoke(source);
                // Horizon's player there is hurt only by what attacks it (a mob, its arrow): their world's own ground,
                // water and fire are not Horizon's (it stands in Horizon's, where there may be none).
                if (event.entityLiving == World1710.bridgePlayer()) {
                    if (attacker == null) event.setCanceled(true);
                    else World1710.attackedBy(attacker);
                    return;
                }
                if (World1710.isPlayerGhost(event.entityLiving)) {
                    World1710.playerGhostAttacked(event.entityLiving, attacker, event.ammount);
                    event.setCanceled(true);
                    return;
                }
                if (World1710.ghostAttacked(event.entityLiving, attacker, event.ammount)) {
                    event.setCanceled(true);
                    // What hit it (an arrow, a bolt) hit: gone, as from a mob it hurt (refused, it would bounce back off).
                    Object by = Content1710.named(World1710.type("net.minecraft.util.DamageSource"), "func_76364_f").invoke(source);
                    if (by != null && by != attacker && !World1710.type("net.minecraft.entity.EntityLivingBase").isInstance(by)) {
                        Content1710.named(World1710.type("net.minecraft.entity.Entity"), "func_70106_y").invoke(by);
                    }
                }
                else if (World1710.GHOST_SET.contains(event.entityLiving)) event.setCanceled(true);
            } catch (Throwable t) {
                // as it was
            }
        }

        /** A dead mob's drops are Horizon's (`World1710.drops`). A player there is a stand-in (Horizon's, the screens'
         *  viewer, another player's ghost): what it carries is a copy of Horizon's, never dropped. */
        @SubscribeEvent
        public void died(net.minecraftforge.event.entity.living.LivingDropsEvent event) {
            // (Horizon's own mob's: they drop there.)
            if (Events1710.telling) return;
            try {
                if (World1710.type("net.minecraft.entity.player.EntityPlayer").isInstance(event.entityLiving)) {
                    event.setCanceled(true);
                    return;
                }
            } catch (Throwable t) {
                // as a mob's
            }
            if (event.drops != null) World1710.FELL.addAll(event.drops);
        }

        /** A stand-in player does not die there (LOTR's Gandalf smiting the one who hit him): Horizon's player takes the
         *  blow in Horizon (where creative mode or armour decides), and the stand-in stays, whole. */
        @SubscribeEvent
        public void dying(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
            try {
                if (!World1710.type("net.minecraft.entity.player.EntityPlayer").isInstance(event.entityLiving)) return;
                event.setCanceled(true);
                World1710.standInSurvived(event.entityLiving);
            } catch (Throwable t) {
                // as it was
            }
        }

        /** An item fallen just after the player did something (a block it broke, one thrown from a screen). */
        @SubscribeEvent
        public void fell(net.minecraftforge.event.entity.EntityJoinWorldEvent event) {
            if (System.currentTimeMillis() - World1710.actedAt >= 1500) return;
            try {
                Object e = event.entity;
                if (World1710.type("net.minecraft.entity.item.EntityItem").isInstance(e)) World1710.FELL.add(e);
            } catch (Throwable t) {
                // as it is
            }
        }
    }

    static synchronized void register() throws Exception {
        if (registered) return;
        try {
            Object forgeBus = World1710.type("net.minecraftforge.common.MinecraftForge").getField("EVENT_BUS").get(null);
            for (Method m : forgeBus.getClass().getMethods()) {
                if (m.getName().equals("register") && m.getParameterTypes().length == 1) {
                    m.invoke(forgeBus, new NoPickup());
                    m.invoke(forgeBus, new HudFilter());
                }
            }
        } catch (Throwable t) {
            System.err.println("[horizon] no pickup: " + t);
        }
        Class<?> common = World1710.type("cpw.mods.fml.common.FMLCommonHandler");
        Object handler = common.getMethod("instance").invoke(null);
        Object bus = handler.getClass().getMethod("bus").invoke(handler);
        for (Method m : bus.getClass().getMethods()) {
            if (m.getName().equals("register") && m.getParameterTypes().length == 1) {
                m.invoke(bus, new HudFrames());
                m.invoke(bus, new Frames());
            }
        }
        registered = true;
    }

    /** Runs `job` on the render thread before its next frame, not waited for (its failure is logged). */
    static void renderLater(java.util.concurrent.Callable<Object> job) {
        try {
            register();
        } catch (Exception e) {
            System.err.println("[horizon] render hooks: " + e);
            return;
        }
        task(() -> {
            try {
                job.call();
            } catch (Throwable t) {
                System.err.println("[horizon] on the render thread: " + t);
            }
        });
    }

    /** What this client's OpenGL draws on, empty when it cannot say yet. */
    static String gpu() {
        for (int i = 0; i < 5; i++) {
            try {
                return String.valueOf(onRender(() -> org.lwjgl.opengl.GL11.glGetString(0x1F01)));
            } catch (Exception e) {
                // still loading
            }
        }
        return "";
    }

    /** `job` by their render thread at its next frame, not waited for. */
    static void later(java.util.concurrent.Callable<Object> job) {
        try {
            register();
        } catch (Exception e) {
            System.err.println("[horizon] nothing is drawn: " + e);
            return;
        }
        task(new java.util.concurrent.FutureTask<>(job));
    }

    /** Runs `job` on the render thread (before its next frame) and waits for its answer. */
    static Object onRender(java.util.concurrent.Callable<Object> job) throws Exception {
        register();
        java.util.concurrent.FutureTask<Object> task = new java.util.concurrent.FutureTask<>(job);
        task(task);
        try {
            return task.get(3, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            sayStuck();
            throw e;
        }
    }

    private static volatile long saidStuck;

    /** What the render thread is at, in the log (at most twice a minute): it answers nothing. */
    private static void sayStuck() {
        long now = System.currentTimeMillis();
        if (now - saidStuck < 30_000) return;
        saidStuck = now;
        for (java.util.Map.Entry<Thread, StackTraceElement[]> one : Thread.getAllStackTraces().entrySet()) {
            if (!one.getKey().getName().equals("Client thread")) continue;
            StringBuilder at = new StringBuilder("[horizon] the client does not answer; it is at");
            for (StackTraceElement line : one.getValue()) at.append("\n[horizon]   ").append(line);
            System.err.println(at);
        }
    }

    /** The frame's own target: the client's size (`size`), drawn into each frame and read from. */
    private static int fbo, fboColour, fboDepth, fboW, fboH;

    private static void own() {
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            int w = ((Number) Content1710.field(mc, "field_71443_c")).intValue();
            int h = ((Number) Content1710.field(mc, "field_71440_d")).intValue();
            if (fbo == 0 || w != fboW || h != fboH) {
                if (fbo != 0) {
                    org.lwjgl.opengl.GL30.glDeleteFramebuffers(fbo);
                    org.lwjgl.opengl.GL11.glDeleteTextures(fboColour);
                    org.lwjgl.opengl.GL30.glDeleteRenderbuffers(fboDepth);
                }
                fbo = org.lwjgl.opengl.GL30.glGenFramebuffers();
                fboColour = org.lwjgl.opengl.GL11.glGenTextures();
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, fboColour);
                org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER, org.lwjgl.opengl.GL11.GL_NEAREST);
                org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER, org.lwjgl.opengl.GL11.GL_NEAREST);
                org.lwjgl.opengl.GL11.glTexImage2D(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_RGBA8, w, h, 0,
                        org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
                fboDepth = org.lwjgl.opengl.GL30.glGenRenderbuffers();
                org.lwjgl.opengl.GL30.glBindRenderbuffer(org.lwjgl.opengl.GL30.GL_RENDERBUFFER, fboDepth);
                org.lwjgl.opengl.GL30.glRenderbufferStorage(org.lwjgl.opengl.GL30.GL_RENDERBUFFER, org.lwjgl.opengl.GL30.GL_DEPTH24_STENCIL8, w, h);
                org.lwjgl.opengl.GL30.glBindRenderbuffer(org.lwjgl.opengl.GL30.GL_RENDERBUFFER, 0);
                org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, fbo);
                org.lwjgl.opengl.GL30.glFramebufferTexture2D(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0,
                        org.lwjgl.opengl.GL11.GL_TEXTURE_2D, fboColour, 0);
                org.lwjgl.opengl.GL30.glFramebufferRenderbuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_DEPTH_STENCIL_ATTACHMENT,
                        org.lwjgl.opengl.GL30.GL_RENDERBUFFER, fboDepth);
                fboW = w;
                fboH = h;
            }
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, fbo);
            org.lwjgl.opengl.GL11.glViewport(0, 0, w, h);
        } catch (Throwable t) {
            System.err.println("[horizon] gui target: " + t);
            fbo = 0;
        }
    }

    private static void clear(float white) {
        try {
            org.lwjgl.opengl.GL11.glClearColor(white, white, white, 0f);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
        } catch (Throwable t) {
            // as it is
        }
    }

    private static byte[] pixels(int w, int h) {
        ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, w, h, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
        byte[] rows = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            pixels.position((h - 1 - y) * w * 4);
            pixels.get(rows, y * w * 4, w * 4);
        }
        return rows;
    }

    private static final boolean FULL_GUI = "1".equals(System.getenv("HORIZON_1710_FULL_GUI"));

    /** Pixels as "z:" and base64 of their zlib (fastest level): a screen is mostly see-through or flat colours, a tenth
     *  of the size or less. */
    private static String packed(byte[] rgba) {
        java.util.zip.Deflater deflater = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
        deflater.setInput(rgba);
        deflater.finish();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(rgba.length / 8 + 64);
        byte[] buffer = new byte[65536];
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        deflater.end();
        return "z:" + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    /** `w,h,scale,base64(RGBA, top row first)` of the window's last frame. */
    /** The screen whose drawing was last recorded, and this frame's operations (null: pixels). */
    private static Object recorded;
    private static String opsDrawn;

    private static String read(boolean onlyChanged) throws Exception {
        // The screen as operations, when it could be written so: "@" and their JSON, sent when they changed.
        String drawn = opsDrawn;
        if (drawn != null) {
            String images = Recorder1710.takeImages();
            int hash = drawn.hashCode();
            if (onlyChanged && hash == shownHash && !shownSmall && images.isEmpty()) return null;
            shownHash = hash;
            shownSmall = false;
            return "@[" + images + (images.isEmpty() ? "" : ",") + drawn + "]";
        }
        Class<?> mcType = World1710.type("net.minecraft.client.Minecraft");
        Object game = Content1710.named(mcType, "func_71410_x").invoke(null);
        int w = ((Number) Content1710.field(game, "field_71443_c")).intValue();
        int h = ((Number) Content1710.field(game, "field_71440_d")).intValue();
        byte[] rows = pixels(w, h);
        // The same screen drawn again over white: how much of the background shows through a pixel is its alpha, and
        // its colour over black, made whole by that, its own colour (however the screen blended its layers).
        Object screen = Content1710.field(game, "field_71462_r");
        byte[] white = null;
        if (screen != null && System.getenv("HORIZON_1710_RAW_FRAME") == null) {
            try {
                Class<?> resolution = World1710.type("net.minecraft.client.gui.ScaledResolution");
                Object sr = resolution.getConstructor(mcType, int.class, int.class).newInstance(game, w, h);
                int sw = ((Number) Content1710.named(resolution, "func_78326_a").invoke(sr)).intValue();
                int sh = ((Number) Content1710.named(resolution, "func_78328_b").invoke(sr)).intValue();
                int mx = org.lwjgl.input.Mouse.getX() * sw / w, my = sh - org.lwjgl.input.Mouse.getY() * sh / h - 1;
                Object timer = Content1710.field(game, "field_71428_T");
                float partial = timer == null ? 0f : ((Number) Content1710.field(timer, "field_74281_c")).floatValue();
                clear(1f);
                Hooks1710.overlay();
                Content1710.named(World1710.type("net.minecraft.client.gui.GuiScreen"), "func_73863_a", int.class, int.class, float.class)
                        .invoke(screen, mx, my, partial);
                white = pixels(w, h);
            } catch (Throwable t) {
                white = null;
            }
        }
        for (int i = 0; white != null && i < rows.length; i += 4) {
            int through = 0;
            for (int c = 0; c < 3; c++) through += Math.max(0, (white[i + c] & 0xFF) - (rows[i + c] & 0xFF));
            int a = 255 - through / 3;
            if (a <= 0) {
                rows[i] = rows[i + 1] = rows[i + 2] = rows[i + 3] = 0;
                continue;
            }
            for (int c = 0; c < 3; c++) rows[i + c] = (byte) Math.min(255, (rows[i + c] & 0xFF) * 255 / a);
            rows[i + 3] = (byte) a;
        }
        // The window's gui scale (a click's place in the screen's own units), and the pixels as they are.
        Class<?> resolution = World1710.type("net.minecraft.client.gui.ScaledResolution");
        Object sr = resolution.getConstructor(mcType, int.class, int.class).newInstance(game, w, h);
        int scale = ((Number) Content1710.named(resolution, "func_78325_e").invoke(sr)).intValue();
        int hash = java.util.Arrays.hashCode(rows);
        // A pixel of each gui pixel by default (docs/bridge-performance.md G1): what screens draw is pixel art at the gui
        // scale, so nothing of it is lost, and the frame is a quarter or a ninth of the full window's (a 1080p frame was
        // 8 MB a change, base64 in JSON, through two pipes: every screen lagged). HORIZON_1710_FULL_GUI=1: full size,
        // but for while dragged.
        boolean small = scale > 1 && (!FULL_GUI || System.currentTimeMillis() - draggedAt < 400);
        if (onlyChanged && hash == shownHash && (small || !shownSmall)) return null;
        shownHash = hash;
        shownSmall = small;
        if (small) {
            // A pixel of each gui pixel (the screen's own unit): what it draws keeps its shape, at a quarter of the size.
            int sw = w / scale, sh = h / scale;
            byte[] less = new byte[sw * sh * 4];
            for (int y = 0; y < sh; y++) {
                for (int x = 0; x < sw; x++) System.arraycopy(rows, ((y * scale) * w + x * scale) * 4, less, (y * sw + x) * 4, 4);
            }
            return sw + "," + sh + ",1," + packed(less);
        }
        return w + "," + h + "," + scale + "," + packed(rows);
    }

    /** The player the screens belong to: the client's own, joined to the runtime's server like in a game of one. */
    static volatile Object viewer;

    /** The client leaves the runtime's server (before it stops): no world of it is drawn any more; `join` comes back. */
    static synchronized void leave() {
        if (viewer == null) return;
        viewer = null;
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        AFTER.add(() -> {
            try {
                Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
                Content1710.named(mcClass, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, (Object) null);
                Content1710.named(mcClass, "func_71403_a", World1710.type("net.minecraft.client.multiplayer.WorldClient")).invoke(mc, (Object) null);
                // Without a player no mouse turns it (the frame's look would), and a menu is up: the game's tick reads the
                // player's input only with no screen open.
                Content1710.setField(mc, "field_71415_G", false);
                Object menu = World1710.type("net.minecraft.client.gui.GuiMainMenu").getDeclaredConstructor().newInstance();
                Content1710.named(mcClass, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, menu);
            } catch (Throwable t) {
                System.err.println("[horizon] gui leave: " + t);
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Joins the client to the integrated server over its local endpoint; the server-side player is `viewer`. */
    /** Whether the screens' client is in their world (`join` done), asked without waiting for a join under way. */
    static String joined() {
        return viewer != null ? "joined" : "";
    }

    static synchronized String join() throws Exception {
        register();
        if (viewer != null) return "joined";
        Hooks1710.joining = true;
        try {
            return joinNow();
        } finally {
            Hooks1710.joining = false;
        }
    }

    private static String joinNow() throws Exception {
        Class<?> mcClass = World1710.type("net.minecraft.client.Minecraft");
        Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
        Object server = World1710.serverObject();
        Class<?> serverClass = World1710.type("net.minecraft.server.MinecraftServer");
        Object system = Content1710.named(serverClass, "func_147137_ag").invoke(server);
        java.net.SocketAddress address = (java.net.SocketAddress) Content1710.named(system.getClass(), "func_151270_a").invoke(system);
        // FML's client side waits at this latch for the client to have its play handler (`setPlayClient` lets it go), as in a
        // game the client connects itself: one let go before had the server's first packets meet the login's handler, and
        // the connection was dropped, one time in three.
        Object clientHandler = World1710.type("cpw.mods.fml.client.FMLClientHandler").getMethod("instance").invoke(null);
        java.lang.reflect.Field latch = clientHandler.getClass().getDeclaredField("playClientBlock");
        latch.setAccessible(true);
        latch.set(clientHandler, new java.util.concurrent.CountDownLatch(1));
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
        // Not the player's own name (the server refuses a second player of it: "That name is already taken").
        Object profile = World1710.type("com.mojang.authlib.GameProfile").getConstructor(java.util.UUID.class, String.class)
            .newInstance(java.util.UUID.nameUUIDFromBytes("horizon-viewer".getBytes()), "HorizonView");
        Class<?> start = World1710.type("net.minecraft.network.login.client.C00PacketLoginStart");
        send.invoke(manager, start.getDeclaredConstructor(profile.getClass().getSuperclass() == Object.class ? profile.getClass() : World1710.type("com.mojang.authlib.GameProfile")).newInstance(profile), java.lang.reflect.Array.newInstance(listener, 0));
        Content1710.field(mc, "field_71453_ak"); // the connection is the client's
        java.lang.reflect.Field mine = mcClass.getDeclaredField("field_71453_ak");
        mine.setAccessible(true);
        mine.set(mc, manager);
        long until = System.currentTimeMillis() + 10_000;
        java.lang.reflect.Field thePlayer = mcClass.getDeclaredField("field_71439_g");
        thePlayer.setAccessible(true);
        while (thePlayer.get(mc) == null && System.currentTimeMillis() < until) Thread.sleep(50);
        if (thePlayer.get(mc) == null) return "no player";
        // The server's player of this client is the one it logged in as (not the name its own entity shows).
        String name = "HorizonView";
        viewer = World1710.onServer(() -> {
            Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            return Content1710.named(list.getClass(), "func_152612_a", String.class).invoke(list, name);
        });
        if (viewer == null) return "no server player";
        // It only looks: nothing hurts it (it stands at the world's spawn, where a mob would kill it).
        World1710.onServer(() -> {
            Object caps = Content1710.field(viewer, "field_71075_bZ");
            if (caps != null) Content1710.setField(caps, "field_75102_a", true);
            return null;
        });
        // The menu the client was on gives way to the game.
        task(() -> {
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
        // A click that opens nothing is known by then: half a second, and the client drew on through it (it was not held up).
        long early = System.currentTimeMillis() + 500;
        int from = drawn;
        String name = screen();
        while (name.isEmpty() && System.currentTimeMillis() < until && (System.currentTimeMillis() < early || drawn - from < 12)) {
            wake();
            Thread.sleep(8);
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

    /** A block's screen is open on the client for Horizon's player (its inventory lent to the client's player). */
    private static volatile boolean blockScreen;

    /** The items of one player's inventory (its 36 slots) put into the other's, as copies. */
    private static void lendInventory(Object from, Object to) throws Exception {
        Object a = Content1710.field(Content1710.field(from, "field_71071_by"), "field_70462_a");
        Object b = Content1710.field(Content1710.field(to, "field_71071_by"), "field_70462_a");
        if (!(a instanceof Object[] src) || !(b instanceof Object[] dst)) return;
        Method copy = Content1710.named(World1710.type("net.minecraft.item.ItemStack"), "func_77946_l");
        for (int i = 0; i < Math.min(src.length, dst.length); i++) dst[i] = src[i] == null ? null : copy.invoke(src[i]);
        // And which of them is in the hand: a machine takes the item held as it is clicked (a lamp its bulb).
        Object held = Content1710.field(Content1710.field(from, "field_71071_by"), "field_70461_c");
        if (held != null) Content1710.setField(Content1710.field(to, "field_71071_by"), "field_70461_c", held);
    }

    /**
     * The block's own screen (LOTR's barrel, oven, crafting tables: the mod's GUI as it draws it), opened by the client's
     * player for Horizon's: it stands where Horizon's player is, in its world, with its inventory, and uses the block. The
     * first frame, or "" when no screen opened.
     */
    static String openBlock(int x, int y, int z, int side) throws Exception {
        // The worlds run while the screen opens (the client's player is let in, and told of the window, on their ticks).
        Hooks1710.joining = true;
        try {
            return openBlockNow(x, y, z, side);
        } finally {
            Hooks1710.joining = false;
        }
    }

    /** The player's right click on their mob `id` (a trader, a quest giver, a mount): the client's player, holding the
     *  player's items, clicks it, and the screen its code opens (LOTR's trades, quests, hiring) is streamed as a block's.
     *  "-" when the click did something but opened no screen (the items are the player's again, as the click left them),
     *  "" when it couldn't be clicked. */
    static String openEntity(int id) throws Exception {
        Hooks1710.joining = true;
        try {
            return openEntityNow(id);
        } finally {
            Hooks1710.joining = false;
        }
    }

    /**
     * An item used in the air that opens a screen of the client's only (LOTR's red book: `openGui` on the client's side):
     * the client's player right clicks it too, and the screen it opens is streamed. "" when none opened.
     */
    static String useItem(String name, int meta) throws Exception {
        Hooks1710.joining = true;
        try {
            join();
            if (viewer == null) return "";
            closeFirst();
            onRender(() -> {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                Object me = Content1710.field(mc, "field_71439_g");
                Object level = Content1710.field(mc, "field_71441_e");
                if (me == null || level == null) return null;
                Class<?> stack = World1710.type("net.minecraft.item.ItemStack");
                Class<?> itemType = World1710.type("net.minecraft.item.Item");
                Object registry = World1710.type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
                Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, name);
                if (it == null) return null;
                Object held = stack.getConstructor(itemType, int.class, int.class).newInstance(it, 1, meta);
                Content1710.named(itemType, "func_77659_a", stack, World1710.type("net.minecraft.world.World"), World1710.type("net.minecraft.entity.player.EntityPlayer"))
                        .invoke(it, held, level, me);
                return null;
            });
            String opened = awaitScreen(600);
            return opened.isEmpty() ? "" : first();
        } finally {
            Hooks1710.joining = false;
        }
    }

    private interface There {
        boolean is(Object client) throws Exception;
    }

    /** Waits until the client's player stands where Horizon's does and the client has what is to be clicked (`there`): as
     *  long as that takes, a moment when it was near already, 800 ms at most (what was always waited before). */
    private static void awaitThere(There there) throws Exception {
        Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        long until = System.currentTimeMillis() + 800;
        while (System.currentTimeMillis() < until) {
            try {
                Object me = Content1710.field(mc, "field_71439_g"), owner = World1710.playerObject();
                if (me != null && Content1710.field(mc, "field_71441_e") != null
                        && java.util.Objects.equals(Content1710.field(me, "field_71093_bK"), Content1710.field(owner, "field_71093_bK"))
                        && World1710.apart(me, owner) < 4 && World1710.apart(viewer, owner) < 4 && there.is(mc)) return;
            } catch (Throwable t) {
                // (its world changes hands while it is looked at)
            }
            wake();
            Thread.sleep(8);
        }
    }

    private static volatile int drawn;

    private static String openEntityNow(int id) throws Exception {
        join();
        if (viewer == null) return "";
        closeFirst();
        World1710.follow(viewer);
        awaitThere(mc -> Content1710.named(World1710.type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(Content1710.field(mc, "field_71441_e"), id) != null);
        Object owner = World1710.playerObject();
        Object clicked = World1710.onServer(() -> {
            Object level = Content1710.field(viewer, "field_70170_p");
            Object e = Content1710.named(World1710.type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(level, id);
            if (e == null) return null;
            lendInventory(owner, viewer);
            Object saved = World1710.takePlayer(viewer);
            try {
                return Content1710.named(World1710.type("net.minecraft.entity.player.EntityPlayer"), "func_70998_m", World1710.type("net.minecraft.entity.Entity"))
                        .invoke(viewer, e);
            } finally {
                World1710.takePlayer(saved);
            }
        });
        if (clicked == null) return "";
        // A mount it got onto (a horse): Horizon's player rides it, so their player does (the client's gets off).
        Object rode = World1710.onServer(() -> {
            Object mount = Content1710.field(viewer, "field_70154_o");
            if (mount == null) return null;
            Content1710.named(World1710.type("net.minecraft.entity.Entity"), "func_70078_a", World1710.type("net.minecraft.entity.Entity"))
                    .invoke(viewer, (Object) null);
            return Content1710.named(World1710.type("net.minecraft.entity.Entity"), "func_145782_y").invoke(mount);
        });
        if (rode != null) {
            World1710.onServer(() -> {
                lendInventory(viewer, owner);
                return null;
            });
            return "ride:" + World1710.ride(((Number) rode).intValue());
        }
        String opened = awaitScreen(Boolean.TRUE.equals(clicked) ? 2500 : 100);
        // The client clicks it too, as in the game: some screens are its own to open (LOTR's traders and captains ask there
        // whether they deal with the player; the server's half only says the click is done with).
        if (opened.isEmpty() && !Boolean.TRUE.equals(clicked)) {
            onRender(() -> {
                Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
                Object me = Content1710.field(mc, "field_71439_g"), there = Content1710.field(mc, "field_71441_e");
                Object e = there == null ? null
                        : Content1710.named(World1710.type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(there, id);
                if (me == null || e == null) return null;
                Content1710.named(World1710.type("net.minecraft.entity.player.EntityPlayer"), "func_70998_m", World1710.type("net.minecraft.entity.Entity"))
                        .invoke(me, e);
                return null;
            });
            opened = awaitScreen(500);
        }
        System.err.println("[horizon] gui entity " + id + ": clicked " + clicked + ", client screen '" + opened + "'");
        if (opened.isEmpty()) {
            World1710.onServer(() -> {
                lendInventory(viewer, owner);
                return null;
            });
            return Boolean.TRUE.equals(clicked) ? "-" : "";
        }
        blockScreen = true;
        return first();
    }

    /** The click is made a second time. */
    private static boolean again;

    private static String openBlockNow(int x, int y, int z, int side) throws Exception {
        join();
        if (viewer == null) return "";
        closeFirst();
        World1710.follow(viewer);
        // The client gets the chunk (and the block's tile entity) where its player now stands before the screen opens.
        boolean tiled = Boolean.TRUE.equals(World1710.onServer(() -> World1710.tileAt(World1710.here(), x, y, z) != null));
        awaitThere(mc -> {
            Object level = Content1710.field(mc, "field_71441_e");
            Object chunk = Content1710.named(World1710.type("net.minecraft.world.World"), "func_72938_d", int.class, int.class).invoke(level, x, z);
            if (chunk == null || chunk.getClass().getName().endsWith("EmptyChunk")) return false;
            return !tiled || World1710.tileAt(level, x, y, z) != null;
        });
        Object owner = World1710.playerObject();
        World1710.onServer(() -> {
            lendInventory(owner, viewer);
            Object level = Content1710.field(viewer, "field_70170_p");
            Class<?> w = World1710.type("net.minecraft.world.World");
            Object block = Content1710.named(w, "func_147439_a", int.class, int.class, int.class).invoke(level, x, y, z);
            Class<?> entityPlayer = World1710.type("net.minecraft.entity.player.EntityPlayer");
            Object saved = World1710.takePlayer(viewer);
            try {
                float[] on = World1710.aim(level, block, owner, x, y, z, side);
                Content1710.named(block.getClass(), "func_149727_a", w, int.class, int.class, int.class, entityPlayer, int.class, float.class, float.class, float.class)
                        .invoke(block, level, x, y, z, viewer, (int) on[0], on[1], on[2], on[3]);
            } finally {
                World1710.takePlayer(saved);
            }
            return null;
        });
        String opened = awaitScreen(5000);
        if (opened.isEmpty() && !again && Boolean.TRUE.equals(World1710.onServer(() -> Content1710.field(viewer, "field_71070_bA") != Content1710.field(viewer, "field_71069_bz")))) {
            // Their server opened a container their client shows nothing of (its packet came amid another screen's going): once more.
            close();
            again = true;
            try {
                return openBlockNow(x, y, z, side);
            } finally {
                again = false;
            }
        }
        System.err.println("[horizon] gui block " + x + "," + y + "," + z + ": client screen '" + opened + "', server " + World1710.onServer(() -> Content1710.field(viewer, "field_71070_bA")) + " at " + World1710.onServer(() -> Content1710.field(viewer, "field_70165_t") + "," + Content1710.field(viewer, "field_70163_u") + "," + Content1710.field(viewer, "field_70161_v") + " dim " + Content1710.field(viewer, "field_71093_bK")));
        if (opened.isEmpty()) return "";
        blockScreen = true;
        return first();
    }

    private static volatile String sized = "";

    /**
     * The client's window as big as Horizon's (pixels) and its gui scale Horizon's: a screen of the mods' is laid out and
     * drawn as it would be in that window, at its sharpness.
     */
    static String size(int w, int h, int scale) throws Exception {
        String want = w + "x" + h + "@" + scale;
        if (want.equals(sized) || w < 64 || h < 64) return sized;
        register();
        onRender(() -> {
            // lwjgl3ify's own (the game's `org.lwjgl.opengl.Display` calls are made to these).
            Class<?> display, mode;
            try {
                display = Class.forName("org.lwjglx.opengl.Display");
                mode = Class.forName("org.lwjglx.opengl.DisplayMode");
            } catch (ClassNotFoundException e) {
                display = Class.forName("org.lwjgl.opengl.Display");
                mode = Class.forName("org.lwjgl.opengl.DisplayMode");
            }
            display.getMethod("setDisplayMode", mode).invoke(null, mode.getConstructor(int.class, int.class).newInstance(w, h));
            Class<?> game = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(game, "func_71410_x").invoke(null);
            Object settings = Content1710.field(mc, "field_71474_y");
            Content1710.setField(settings, "field_74335_Z", Math.max(1, Math.min(scale, 4)));
            Content1710.named(game, "func_71370_a", int.class, int.class).invoke(mc, w, h);
            return null;
        });
        sized = want;
        return sized;
    }

    /** The client's player uses block (x, y, z); the screen that opens, or "". */
    static String useBlock(int x, int y, int z, int side) throws Exception {
        join();
        closeFirst();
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


    /** The screen is closed (the player's container with it). */
    static String close() throws Exception {
        register();
        if (blockScreen) {
            blockScreen = false;
            // Only the client's screen goes; the server's window stays until the next one opens over it (a close told
            // back and forth here lost the client every window after). The inventory goes back to Horizon's player.
            Object owner = World1710.playerObject();
            sayWindows("at close");
            String done = closeScreenOnly();
            // Not waited for: their server thread in a long tick (a row of chunks made) held the close for seconds, and
            // Horizon's turn with it. Queued, it is done before anything asked of the server after it.
            Object lent = viewer;
            World1710.later(() -> {
                lendInventory(lent, owner);
                return null;
            });
            return done;
        }
        return closeNow();
    }

    /** The first picture of a screen just opened: opened amid a frame, that one has it half drawn, or as pixels only. */
    private static String first() throws Exception {
        String shown = capture();
        return shown.startsWith("@") ? shown : capture();
    }

    /** Whatever screen is open closed, and seen gone: a close still to come would shut the one opened next. */
    private static void closeFirst() throws Exception {
        if (screen().isEmpty()) return;
        close();
        long until = System.currentTimeMillis() + 500;
        while (!screen().isEmpty() && System.currentTimeMillis() < until) {
            wake();
            Thread.sleep(5);
        }
    }

    private static String closeScreenOnly() throws Exception {
        // On the render thread before its next frame, not waited for (a slow frame of theirs timed the close out, and
        // the screen stayed open there to be shown again).
        renderLater(() -> {
            Class<?> game = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(game, "func_71410_x").invoke(null);
            Content1710.named(game, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, (Object) null);
            return null;
        });
        return "";
    }

    private static String closeNow() throws Exception {
        // Done before the next screen is opened (a close left queued would shut that one as the client got to it).
        // The client's player closes it as the Esc key does (`closeScreen`): the server hears it from the client, so no
        // close comes back from the server later to shut the next screen. Not waited for (see closeScreenOnly).
        renderLater(() -> {
            Class<?> game = World1710.type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(game, "func_71410_x").invoke(null);
            Object me = Content1710.field(mc, "field_71439_g");
            if (me != null) {
                Content1710.named(World1710.type("net.minecraft.entity.player.EntityPlayer"), "func_71053_j").invoke(me);
            } else {
                Content1710.named(game, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, (Object) null);
            }
            return null;
        });
        return "";
    }

    /** Opens the screen of class `name` (a no-argument one) on the client and returns its frame. */
    static String open(String name) throws Exception {
        register();
        try {
            World1710.follow(viewer);
        } catch (Throwable t) {
            System.err.println("[horizon] gui follow: " + t);
        }
        task(() -> {
            try {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                // No world on the client (it is making the next one): a screen drawing it (LOTR's map) would crash it.
                if (!name.isEmpty() && (Content1710.field(mc, "field_71441_e") == null || Content1710.field(mc, "field_71439_g") == null)) {
                    frame = "error:no world on the client";
                    return;
                }
                Object screen = name.isEmpty() ? null : World1710.type(name).getDeclaredConstructor().newInstance();
                Content1710.named(game, "func_147108_a", World1710.type("net.minecraft.client.gui.GuiScreen")).invoke(mc, screen);
            } catch (Throwable t) {
                frame = "error:" + t;
            }
        });
        return capture();
    }

    /** A mouse event on the open screen at (fx, fy) of its frame (0..1): `press`, `release`, `drag` or `move`; the frame after it. */
    /** What the server and the client each have open for the screen, and in the hand of whom (`HORIZON_1710_DEBUG_GUI`). */
    private static void sayWindows(String when) {
        if (System.getenv("HORIZON_1710_DEBUG_GUI") == null || viewer == null) return;
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object me = Content1710.field(mc, "field_71439_g");
            StringBuilder out = new StringBuilder("[horizon] windows " + when + ":");
            for (Object p : new Object[] {viewer, me, World1710.playerObject()}) {
                Object c = Content1710.field(p, "field_71070_bA");
                Object[] main = (Object[]) Content1710.field(Content1710.field(p, "field_71071_by"), "field_70462_a");
                out.append(" [").append(c.getClass().getSimpleName()).append(" #").append(Content1710.field(c, "field_75152_c"))
                        .append(" free ").append(Content1710.named(c.getClass(), "func_75129_b", World1710.type("net.minecraft.entity.player.EntityPlayer")).invoke(c, p))
                        .append(' ').append(main[0]).append(' ').append(main[1]).append(']');
            }
            System.err.println(out);
        } catch (Throwable t) {
            System.err.println("[horizon] windows: " + t);
        }
    }

    static String mouse(String kind, double fx, double fy, int buttonAndHeld) throws Exception {
        // The keys held with it (1 shift, 2 control, 4 alt) come above the button.
        int button = buttonAndHeld & 255, held = buttonAndHeld >> 8;
        register();
        if (!kind.equals("move") && !kind.equals("drag")) sayWindows("before " + kind);
        task(() -> {
            try {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                Object screen = Content1710.field(mc, "field_71462_r");
                if (screen == null) return;
                int w = ((Number) Content1710.field(mc, "field_71443_c")).intValue();
                int h = ((Number) Content1710.field(mc, "field_71440_d")).intValue();
                Class<?> resolution = World1710.type("net.minecraft.client.gui.ScaledResolution");
                Object sr = resolution.getConstructor(game, int.class, int.class).newInstance(mc, w, h);
                int scale = ((Number) Content1710.named(resolution, "func_78325_e").invoke(sr)).intValue();
                int gx = (int) (fx * w / scale), gy = (int) (fy * h / scale);
                // What the screen reads as the mouse (its hover): the window's cursor, from the bottom left.
                try {
                    // (The window here counts from the top: the held item and the hover follow the click's place.)
                    org.lwjgl.input.Mouse.setCursorPosition((int) (fx * w), (int) (fy * h));
                } catch (Throwable t) {
                    // the window keeps its own
                }
                // A hidden window's cursor moves only when the system says so (never): the place the screen reads
                // (`Mouse.getX/getY`, from the bottom: a screen dragged by it, LOTR's map) is set as well.
                try {
                    Class<?> mouse = Class.forName("org.lwjglx.input.Mouse");
                    for (String[] f : new String[][] {{"x", "latestX"}, {"y", "latestY"}}) {
                        int v = f[0].equals("x") ? (int) (fx * w) : h - 1 - (int) (fy * h);
                        for (String name : f) {
                            java.lang.reflect.Field field = mouse.getDeclaredField(name);
                            field.setAccessible(true);
                            field.setInt(null, v);
                        }
                    }
                } catch (Throwable t) {
                    // another window's kind
                }
                Class<?> gs = World1710.type("net.minecraft.client.gui.GuiScreen");
                Hooks1710.modifiers = held;
                if (kind.equals("press")) Hooks1710.buttons |= 1 << button;
                if (kind.equals("release")) Hooks1710.buttons &= ~(1 << button);
                switch (kind) {
                    case "press" -> Content1710.named(gs, "func_73864_a", int.class, int.class, int.class).invoke(screen, gx, gy, button);
                    case "release" -> Content1710.named(gs, "func_146286_b", int.class, int.class, int.class).invoke(screen, gx, gy, button);
                    case "drag" -> Content1710.named(gs, "func_146273_a", int.class, int.class, int.class, long.class).invoke(screen, gx, gy, button, 0L);
                    default -> { }
                }
            } catch (Throwable t) {
                System.err.println("[horizon] gui mouse: " + t);
            }
        });
        // Moving (dragging LOTR's map) is not waited for: its frames come as they are made (`latest`).
        if (kind.equals("move") || kind.equals("drag")) {
            if (kind.equals("drag")) draggedAt = System.currentTimeMillis();
            polled = true;
        wake();
            return "";
        }
        return capture();
    }

    /** The newest frame made since the last asked for ("" for none, or none changed); the next one is asked for. */
    static String latest() throws Exception {
        register();
        String f = ready;
        ready = "";
        polled = true;
        wake();
        return f;
    }

    /** The mods' key bindings (not in vanilla's categories) as JSON: `[{"desc","category","code","label"}]`, for Horizon's Controls. */
    static String keyList() throws Exception {
        Class<?> binding = World1710.type("net.minecraft.client.settings.KeyBinding");
        java.lang.reflect.Field all = binding.getDeclaredField("field_74516_a");
        all.setAccessible(true);
        Class<?> i18n = World1710.type("net.minecraft.client.resources.I18n");
        Method format = i18n.getMethod("func_135052_a", String.class, Object[].class);
        StringBuilder out = new StringBuilder("[");
        for (Object b : (java.util.List<?>) all.get(null)) {
            String category = String.valueOf(Content1710.named(binding, "func_151466_e").invoke(b));
            if (category.startsWith("key.categories.")) continue;
            String desc = String.valueOf(Content1710.named(binding, "func_151464_g").invoke(b));
            int code = ((Number) Content1710.named(binding, "func_151469_h").invoke(b)).intValue();
            String label = String.valueOf(format.invoke(null, desc, new Object[0]));
            String categoryLabel = String.valueOf(format.invoke(null, category, new Object[0]));
            if (out.length() > 1) out.append(',');
            out.append("{\"desc\":").append(Runtime1710.quote(desc)).append(",\"category\":").append(Runtime1710.quote(category))
                    .append(",\"code\":").append(code).append(",\"label\":").append(Runtime1710.quote(label))
                    .append(",\"categoryLabel\":").append(Runtime1710.quote(categoryLabel)).append('}');
        }
        return out.append(']').toString();
    }

    /**
     * The mods' key binding `desc` pressed, whatever key it is on (the player binds it in Horizon's Controls): it is
     * pressed and clicked, and the mods hear a key (FML's `KeyInputEvent`), as 1.7.10's keyboard loop does. The frame of a
     * screen it opened (a mod's menu), or "".
     */
    static String pressBinding(String desc) throws Exception {
        register();
        String before = screen();
        task(() -> {
            try {
                Class<?> binding = World1710.type("net.minecraft.client.settings.KeyBinding");
                java.lang.reflect.Field all = binding.getDeclaredField("field_74516_a");
                all.setAccessible(true);
                Object found = null;
                for (Object b : (java.util.List<?>) all.get(null)) {
                    if (desc.equals(String.valueOf(Content1710.named(binding, "func_151464_g").invoke(b)))) found = b;
                }
                if (found == null) return;
                Content1710.setField(found, "field_74513_e", Boolean.TRUE);
                Object times = Content1710.field(found, "field_151474_i");
                Content1710.setField(found, "field_151474_i", (times instanceof Number n ? n.intValue() : 0) + 1);
                Object handler = World1710.type("cpw.mods.fml.common.FMLCommonHandler").getMethod("instance").invoke(null);
                handler.getClass().getMethod("fireKeyInput").invoke(handler);
                // Held until `releaseBinding`: mods read a held key from it each tick.
            } catch (Throwable t) {
                System.err.println("[horizon] key binding " + desc + ": " + t);
            }
        });
        String frame = capture();
        String now = screen();
        return before.isEmpty() && !now.isEmpty() ? frame : "";
    }

    /** The key bound to `desc` was let go: the binding is up again, and the mods hear it. */
    static String releaseBinding(String desc) throws Exception {
        register();
        task(() -> {
            try {
                Class<?> binding = World1710.type("net.minecraft.client.settings.KeyBinding");
                java.lang.reflect.Field all = binding.getDeclaredField("field_74516_a");
                all.setAccessible(true);
                for (Object b : (java.util.List<?>) all.get(null)) {
                    if (!desc.equals(String.valueOf(Content1710.named(binding, "func_151464_g").invoke(b)))) continue;
                    Content1710.setField(b, "field_74513_e", Boolean.FALSE);
                }
                Object handler = World1710.type("cpw.mods.fml.common.FMLCommonHandler").getMethod("instance").invoke(null);
                handler.getClass().getMethod("fireKeyInput").invoke(handler);
            } catch (Throwable t) {
                System.err.println("[horizon] key binding " + desc + " released: " + t);
            }
        });
        return "";
    }

    /** A key typed on the open screen (`keyTyped(char, LWJGL key code)`); the frame after it. */
    /** The characters of LWJGL's key codes, each at its code (a US keyboard's), alone and with shift. */
    private static final String KEYS = "\0\0" + "1234567890-=" + "\0\0" + "qwertyuiop[]" + "\0\0" + "asdfghjkl;'`" + "\0" + "\\zxcvbnm,./" + "\0\0\0" + " ";
    private static final String SHIFTED = "\0\0" + "!@#$%^&*()_+" + "\0\0" + "QWERTYUIOP{}" + "\0\0" + "ASDFGHJKL:\"~" + "\0" + "|ZXCVBNM<>?";

    static String key(int typed, int pressed) throws Exception {
        register();
        // A character comes from some key: with none, a text field takes nothing.
        int at = pressed == 0 && typed > 0 ? KEYS.indexOf(Character.toLowerCase((char) typed)) : -1;
        int shifted = pressed == 0 && typed > 0 ? SHIFTED.indexOf((char) typed) : -1;
        int code = pressed != 0 ? pressed : at >= 0 ? at : shifted >= 0 ? shifted : typed > 0 ? 57 : 0;
        // Those keys that type a character of their own, as LWJGL gives it with them (a text field ends on Enter's).
        int ch = typed != 0 ? typed : code == 28 || code == 156 ? '\r' : code == 14 ? '\b' : code == 15 ? '\t' : 0;
        task(() -> {
            try {
                Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                Object screen = Content1710.field(mc, "field_71462_r");
                if (screen == null) return;
                StringBuilder text = typed >= 32 && typed != 127 ? textBuffer() : null;
                if (text != null) text.append((char) typed);
                try {
                    Content1710.named(World1710.type("net.minecraft.client.gui.GuiScreen"), "func_73869_a", char.class, int.class).invoke(screen, (char) ch, code);
                } finally {
                    if (text != null) text.setLength(0);
                }
            } catch (Throwable t) {
                System.err.println("[horizon] gui key: " + t);
            }
        });
        return capture();
    }

    /**
     * Where lwjgl3ify keeps what is typed until a text field asks for it, in place of the key's own character; null
     * without it. Emptied: only what is typed now goes in.
     */
    private static StringBuilder textBuffer() {
        try {
            StringBuilder buffer = (StringBuilder) World1710.type("me.eigenraven.lwjgl3ify.client.TextFieldHandler").getField("textBuffer").get(null);
            buffer.setLength(0);
            return buffer;
        } catch (Throwable t) {
            return null;
        }
    }

    /** The next frame the client draws. */
    static String capture() throws Exception {
        register();
        int before = frames;
        frame = "";
        want = true;
        wake();
        long until = System.currentTimeMillis() + 15_000;
        while (frames == before && System.currentTimeMillis() < until) Thread.sleep(2);
        return frame;
    }
}
