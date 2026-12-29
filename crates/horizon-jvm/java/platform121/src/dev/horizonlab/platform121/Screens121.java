package dev.horizonlab.platform121;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.server.level.ServerPlayer;

/**
 * A mod's menu screens, drawn into {@link Graphics121} rather than onto a GPU, as 1.20.1's
 * Screens120 does: the client is an allocated {@code Minecraft} with a measuring font, the
 * screen is made from the server's own menu, and a frame is the operations it drew.
 */
public final class Screens121 {
    private Screens121() {}

    private static final java.util.Map<java.util.UUID, net.minecraft.client.gui.screens.Screen> SCREENS =
            new java.util.HashMap<>();
    private static final java.util.Map<java.util.UUID, net.minecraft.world.inventory.AbstractContainerMenu> MADE_FOR =
            new java.util.HashMap<>();

    /** Menus a held item opened: the mod's check that the item is still held reads state the stand-in player lacks. */
    private static final java.util.Set<net.minecraft.world.inventory.AbstractContainerMenu> BY_ITEM =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void openedByItem(net.minecraft.world.inventory.AbstractContainerMenu menu) {
        BY_ITEM.add(menu);
    }

    /** The screens mods open on their own (no menu behind them), by player. */
    private static final java.util.Map<java.util.UUID, net.minecraft.client.gui.screens.Screen> FREE =
            new java.util.HashMap<>();
    /** Players whose game should now be shown a free screen. */
    private static final java.util.List<String> OPENED = new java.util.ArrayList<>();
    /** The player the client half is running for now (a payload's, a key's, an input's). */
    private static ServerPlayer clientFor;

    /** Players whose screen opened under a button still held, which they haven't pressed or let go of since. */
    private static final java.util.Set<java.util.UUID> HELD_OPEN = new java.util.HashSet<>();

    /**
     * Screens that stayed open after the click that opened them, which such a screen doesn't in Java: it takes the end of that
     * button (the right one, Create's values) as the choice made, and here a click of the left one is as good.
     */
    private static final java.util.Map<net.minecraft.client.gui.screens.Screen, Boolean> STAYED = new java.util.WeakHashMap<>();

    /** The screen just opened for `player` came of a click whose button is still down. */
    static void openedHeld(ServerPlayer player) {
        HELD_OPEN.add(player.getUUID());
    }

    /**
     * Whether this is only that click's end: the button let go with the mouse where the screen
     * put it, its middle. Java moves the mouse onto the value set now, so there it changes
     * nothing; here it would pick whatever is in the middle.
     */
    private static boolean endsOpeningClick(ServerPlayer player, net.minecraft.client.gui.screens.Screen screen,
            String kind, double x, double y) {
        if (!kind.equals("press") && !kind.equals("release")) return false;
        boolean ends = HELD_OPEN.remove(player.getUUID()) && kind.equals("release")
                && Math.abs(x - screen.width / 2.0) <= 2 && Math.abs(y - screen.height / 2.0) <= 2;
        if (ends) STAYED.put(screen, true);
        return ends;
    }

    static void clientFor(ServerPlayer player) {
        clientFor = player;
    }

    /** {@code Minecraft.setScreen}: a mod opened (or, with null, closed) a screen for the player it runs for. */
    public static void setFree(net.minecraft.client.gui.screens.Screen screen) {
        ServerPlayer player = clientFor != null ? clientFor : acting;
        if (player == null) return;
        // The screen of the menu the server half just opened, as a packet has the client make it (Fabric's
        // open_screen): on a menu of its own, over the client's copy of the block. The one shown is
        // {@link #open}'s, on the server's own menu; what was put into this one would be lost.
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> container
                && player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            back(player, container);
            return;
        }
        if (Config121.leaves(screen)) screen = null;
        var id = player.getUUID();
        gone(FREE.get(id), screen);
        // (Back to what lies beside Horizon's inventory: the inventory comes back, and it with that.)
        if (screen == null || screen instanceof Overlay121) {
            FREE.remove(id);
            SCREENS.remove(id);
            if (acting != null) closeAsked = true;
            return;
        }
        try {
            laid(screen, minecraft(), 427, 240, true);
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Screens121: " + screen.getClass().getName() + " couldn't be laid out: " + e);
            e.printStackTrace(System.out);
            return;
        }
        if (Keys121.using(id)) openedHeld(player);
        FREE.put(id, screen);
        SCREENS.put(id, screen);
        MADE_FOR.put(id, player.containerMenu);
        OPENED.add(id.toString());
    }

    /** The open menu's screen comes back from under a mod's own (JEI's recipes, closed): shown again, laid out as a client lays one out. */
    private static void back(ServerPlayer player, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen) {
        var id = player.getUUID();
        var over = FREE.remove(id);
        if (over == null) return;
        gone(over, screen);
        if (ClientMenus121.shown(player.containerMenu) != screen.getMenu()) {
            // Another menu's: the one that is open has its screen made.
            SCREENS.remove(id);
            MADE_FOR.remove(id);
            return;
        }
        SCREENS.put(id, screen);
        MADE_FOR.put(id, player.containerMenu);
        if (screen.width > 0 && screen.height > 0) laid(screen, net.minecraft.client.Minecraft.getInstance(), screen.width, screen.height, true);
    }

    /**
     * A mod's own screen goes, closed or for `next`: told so as Minecraft.setScreen tells one, which
     * is where many save what was set in them (a station's name, a schedule). Not a menu's screen,
     * whose menu the server half closes.
     */
    private static void gone(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.gui.screens.Screen next) {
        if (screen == null || screen == next || screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) return;
        try {
            Loader121.get().screenClosing(screen);
            screen.removed();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Screens121: " + screen.getClass().getName() + " failed as it closed: " + e);
        }
    }

    private static boolean making;

    /**
     * The screen `player`'s client shows now, which is `Minecraft.screen` to a packet's receiver (a
     * menu's numbers a mod sends itself are for the screen that is open): the menu's, made if no
     * frame of it was drawn yet, or one the client half opened. Null while playing.
     */
    static net.minecraft.client.gui.screens.Screen shown(net.minecraft.server.level.ServerPlayer player) {
        if (player == null) return null;
        var id = player.getUUID();
        var free = FREE.get(id);
        if (free != null) return free;
        var menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) return null;
        if (MADE_FOR.get(id) != menu) {
            if (making) return null;
            making = true;
            try {
                if (!open(player, 427, 240)) return null;
            } catch (RuntimeException | LinkageError e) {
                return null;
            } finally {
                making = false;
            }
        }
        return SCREENS.get(id);
    }

    /** The players a screen was opened for since the last call (their games are shown it). */
    static String[] takeOpened() {
        var out = OPENED.toArray(new String[0]);
        OPENED.clear();
        return out;
    }

    /** A GuiGraphics that records: allocated, its calls taken before they read its state. */
    static GuiGraphics recorder() {
        GuiGraphics graphics = Mirror121.make(GuiGraphics.class);
        var access = (dev.horizonlab.platform121.mixin.GuiGraphicsAccess) graphics;
        access.horizon$setPose(new com.mojang.blaze3d.vertex.PoseStack());
        access.horizon$setMinecraft(minecraft());
        // For what draws through it rather than the graphics (a tooltip's panel): RenderTypeMixin records it.
        access.horizon$setBufferSource(buffers());
        // The client's own are the same ones, as in the game (REI draws its items into those).
        var client = minecraft();
        if (client.renderBuffers() == null) {
            var all = Mirror121.make(net.minecraft.client.renderer.RenderBuffers.class);
            Client121.put(all, net.minecraft.client.renderer.RenderBuffers.class,
                    net.minecraft.client.renderer.MultiBufferSource.BufferSource.class, buffers());
            Client121.put(client, net.minecraft.client.Minecraft.class, net.minecraft.client.renderer.RenderBuffers.class, all);
        }
        return graphics;
    }

    private static net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers() {
        if (buffers == null) {
            buffers = net.minecraft.client.renderer.MultiBufferSource.immediate(new com.mojang.blaze3d.vertex.ByteBufferBuilder(1536));
            Graphics121.batched = buffers;
        }
        return buffers;
    }

    /** One for all recorders: its memory isn't the garbage collector's. */
    private static net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers;

    private static final java.util.Set<String> NO_SCREEN = new java.util.HashSet<>();

    private static net.minecraft.client.Minecraft minecraft;

    /** The client: allocated, never constructed. Its font measures and nothing else. */
    static synchronized net.minecraft.client.Minecraft minecraft() {
        if (minecraft != null) return minecraft;
        try {
            com.mojang.blaze3d.vertex.Tesselator.init();
        } catch (IllegalStateException e) {
            // Already made.
        }
        // The one the mods' entrypoints knew: they added packs of theirs to its repository.
        var known = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.Minecraft client = Mirror121.make(net.minecraft.client.Minecraft.class);
        if (known != null && known.getResourcePackRepository() != null) {
            Client121.put(client, net.minecraft.client.Minecraft.class, net.minecraft.server.packs.repository.PackRepository.class,
                    known.getResourcePackRepository());
        }
        // Its look-ups of the player's account, answered with nothing: it goes by the user's name then (skin mods ask).
        for (var field : net.minecraft.client.Minecraft.class.getDeclaredFields()) {
            if (field.getType() == java.util.concurrent.CompletableFuture.class && !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                Mirror121.unsafe().putObject(client, Mirror121.unsafe().objectFieldOffset(field), java.util.concurrent.CompletableFuture.completedFuture(null));
            }
        }
        // The colours the mods registered with it as they started, before it is no more the client.
        Tints121.keep(known);
        dev.horizonlab.platform121.mixin.MinecraftAccess.horizon$setInstance(client);
        net.minecraft.client.gui.Font font = Mirror121.make(net.minecraft.client.gui.Font.class);
        var access = (dev.horizonlab.platform121.mixin.FontAccess) font;
        access.horizon$setLineHeight(9);
        access.horizon$setSplitter(new net.minecraft.client.StringSplitter(
                (codePoint, style) -> advance(codePoint) + (style.isBold() ? 1 : 0)));
        var glyphs = MeasureFontSet121.make();
        access.horizon$setFonts(id -> glyphs);
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setFont(font);
        // A pointer: Horizon's screens are clicked, so nothing is focused by keyboard.
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client)
                .horizon$setLastInputType(net.minecraft.client.InputType.MOUSE);
        // The frame timer a mod reads partial ticks from (Minecraft.getTimer): one tick of 50 ms, paused.
        var timer = new net.minecraft.client.DeltaTracker.Timer(20.0f, 0L, f -> f);
        timer.advanceTime(net.minecraft.Util.getMillis(), false);
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setTimer(timer);
        options(client);
        // Asked for in the loaded client's last frames too, before it parks (Sodium's hook there).
        Client121.put(client, net.minecraft.client.Minecraft.class, net.minecraft.util.profiling.ProfilerFiller.class,
                net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
        // Somebody, until a player comes (Client121.user): mods ask who it is as they start.
        Client121.put(client, net.minecraft.client.Minecraft.class, net.minecraft.client.User.class,
                new net.minecraft.client.User("Player", net.minecraft.core.UUIDUtil.createOfflinePlayerUUID("Player"), "",
                        java.util.Optional.empty(), java.util.Optional.empty(), net.minecraft.client.User.Type.LEGACY));
        // What a mod asks which language its texts are in (they are translated by Horizon).
        Client121.put(client, net.minecraft.client.Minecraft.class, net.minecraft.client.resources.language.LanguageManager.class,
                new net.minecraft.client.resources.language.LanguageManager("en_us", language -> {}));
        minecraft = client;
        return client;
    }

    /** The window as big as the screen Horizon shows: a GUI scale of 1, so its scaled size is the size. */
    static void size(int width, int height) {
        var window = minecraft().getWindow();
        if (window == null || width <= 0 || height <= 0) return;
        if (window.getGuiScaledWidth() == width && window.getGuiScaledHeight() == height) return;
        var access = (dev.horizonlab.platform121.mixin.WindowAccess) (Object) window;
        access.horizon$setWidth(width);
        access.horizon$setHeight(height);
        access.horizon$setFramebufferWidth(width);
        access.horizon$setFramebufferHeight(height);
        access.horizon$setGuiScale(1.0);
        access.horizon$setGuiScaledWidth(width);
        access.horizon$setGuiScaledHeight(height);
    }

    /**
     * The client's options: a container screen reads its key bindings from them (the pick-item
     * button, the hotbar keys) and whether touchscreen mode is on. Real ones, built as the
     * client builds them from a folder with nothing in it: every option at vanilla's default.
     */
    private static void options(net.minecraft.client.Minecraft client) {
        var access = (dev.horizonlab.platform121.mixin.MinecraftAccess) client;
        var window = Mirror121.make(com.mojang.blaze3d.platform.Window.class);
        Glfw121.answer(window);
        access.horizon$setWindow(window);
        access.horizon$setSoundManager(Mirror121.make(net.minecraft.client.sounds.SoundManager.class));
        // The loaded client's own where there is one: the key mappings in them are those the mods
        // kept, and a second set would take their places in the lookup keys are pressed through.
        var loaded = Loader121.get().loadedClient();
        if (loaded != null && loaded.options != null) {
            access.horizon$setOptions(loaded.options);
            return;
        }
        try {
            java.io.File none = java.nio.file.Files.createTempDirectory("horizon-options121").toFile();
            none.deleteOnExit();
            access.horizon$setOptions(new net.minecraft.client.Options(client, none));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("no folder for the client's options: " + e, e);
        }
    }

    /** The player whose input a screen is taking now: a slot click lands on their menu. */
    private static ServerPlayer acting;
    /** The players whose menu laid its slots out anew: their screen is made for it again, as on a new size. */
    private static final java.util.Set<java.util.UUID> RELAID = new java.util.HashSet<>();

    /** Where a menu's slots are, as one number. */
    public static long layout(net.minecraft.world.inventory.AbstractContainerMenu menu) {
        long at = menu.slots.size();
        for (var slot : menu.slots) at = at * 31 + slot.x * 4099L + slot.y;
        return at;
    }

    /**
     * The server half's work for `player`. A menu that moves its slots there (a backpack's tab opened) tells its client,
     * which lays the screen out by its own copy; one menu serves both halves here, so the screen is told of it instead.
     */
    static <T> T laidOut(ServerPlayer player, java.util.function.Supplier<T> work) {
        var menu = player.containerMenu;
        long before = layout(menu);
        T did = work.get();
        if (player.containerMenu == menu && layout(menu) != before) RELAID.add(player.getUUID());
        return did;
    }

    /** The modifier keys held with that input, as GLFW's bits: 1 shift, 2 control, 4 alt. */
    private static int heldMods;
    private static boolean closeAsked;
    private static final java.util.Set<String> INPUT_FAILED = new java.util.HashSet<>();

    /** The modifiers held while the client half runs outside a screen's input (GLFW's bits). */
    static void held(int mods) {
        heldMods = mods;
    }

    public static ServerPlayer acting() {
        return acting;
    }

    /** Whether a key is held (InputConstants.isKeyDown): only the modifiers the input came with. */
    public static boolean keyDown(int key) {
        return switch (key) {
            case 340, 344 -> (heldMods & 1) != 0;
            case 341, 345 -> (heldMods & 2) != 0;
            case 342, 346 -> (heldMods & 4) != 0;
            default -> Keys121.held(key);
        };
    }

    /** The screen closes itself (Escape, the inventory key). */
    public static void closeAsked() {
        closeAsked = true;
    }

    private static double num(com.google.gson.JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0;
    }

    /** Every input a mod's screen is given, in the log (HORIZON_SCREEN_DUMP). */
    private static final boolean TRACE_INPUT = System.getenv("HORIZON_SCREEN_DUMP") != null;

    /** An input given to the screen itself: whether it did something with it. */
    private static boolean taken(net.minecraft.client.gui.screens.Screen screen, Loader121.ScreenInput in) {
        return switch (in.kind()) {
            case "press" -> screen.mouseClicked(in.x(), in.y(), in.button());
            case "release" -> screen.mouseReleased(in.x(), in.y(), in.button());
            case "drag" -> screen.mouseDragged(in.x(), in.y(), in.button(), in.dx(), in.dy());
            case "move" -> {
                screen.mouseMoved(in.x(), in.y());
                yield false;
            }
            case "scroll" -> screen.mouseScrolled(in.x(), in.y(), 0, in.scroll());
            case "key" -> screen.keyPressed(in.key(), in.scancode(), in.mods());
            case "char" -> screen.charTyped(in.typed(), in.mods());
            default -> false;
        };
    }

    /** One frame of what the mods draw beside Horizon's inventory; "" while a screen of theirs is open instead. */
    private static String overlay(ServerPlayer player, int width, int height, int mouseX, int mouseY) {
        if (player.containerMenu != player.inventoryMenu || SCREENS.containsKey(player.getUUID())) return "";
        var screen = Overlay121.of(player);
        
        var client = net.minecraft.client.Minecraft.getInstance();
        if (Overlay121.moved() | (screen.width != width || screen.height != height)) {
            over(screen, () -> {
                if (screen.width == 0) {
                    Loader121.get().screenOpening(null, screen);
                    screen.init(client, width, height);
                } else {
                    screen.resize(client, width, height);
                }
            });
        }
        screen.over(-1);
        Inputs121.pointer(mouseX, mouseY);
        Graphics121 recording = Graphics121.begin();
        try {
            tickScreen(screen);
            drawing = recorder();
            over(screen, () -> Loader121.get().drawScreen(screen, drawing, mouseX, mouseY, 0f));
            if (Overlay121.typing()) recording.typing();
            return recording.finish().toString();
        } finally {
            if (Graphics121.current() == recording) recording.finish();
            drawing = null;
        }
    }

    /** One input for them: `horizon` says Horizon's own inventory took it, and they only hear of it. */
    private static boolean overlayInput(ServerPlayer player, com.google.gson.JsonObject o) {
        String kind = o.has("kind") ? o.get("kind").getAsString() : "";
        if (kind.equals("close")) {
            var gone = Overlay121.close(player);
            if (gone != null) over(gone, () -> Loader121.get().screenClosing(gone));
            return false;
        }
        var screen = Overlay121.of(player);
        if (screen.width == 0) return true;
        int button = (int) num(o, "button");
        if (button >= 0 && button < 31) {
            if (kind.equals("press")) Glfw121.buttons |= 1 << button;
            else if (kind.equals("release")) Glfw121.buttons &= ~(1 << button);
        }
        clientFor = player;
        heldMods = (int) num(o, "mods");
        closeAsked = false;
        screen.over(o.has("slot") ? (int) num(o, "slot") : -1);
        if (kind.equals("press")) Overlay121.typed = false;
        boolean only = o.has("horizon") && o.get("horizon").getAsBoolean();
        var in = new Loader121.ScreenInput(kind, num(o, "x"), num(o, "y"), button, num(o, "dx"), num(o, "dy"), num(o, "v"), (int) num(o, "key"),
                (int) num(o, "scancode"), heldMods, (char) num(o, "char"));
        if (TRACE_INPUT) System.out.println("Screens121: input " + in + " beside the inventory");
        Overlay121.only = only;
        Overlay121.reached = false;
        try {
            over(screen, () -> Inputs121.give(screen, in, () -> taken(screen, in)));
            if (kind.equals("char")) Overlay121.typed = !Overlay121.reached;
        } catch (RuntimeException | LinkageError e) {
            if (INPUT_FAILED.add("beside " + kind)) {
                System.out.println("Screens121: a mod beside the inventory couldn't take a " + kind + ":");
                e.printStackTrace(System.out);
            }
        } finally {
            Overlay121.only = false;
            clientFor = null;
            heldMods = 0;
            closeAsked = false;
        }
        return true;
    }

    /** Laid out, for the first time or for another size, as the client's open screen, which is what mods ask for meanwhile. */
    private static void laid(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.Minecraft client, int width, int height, boolean first) {
        over(screen, () -> {
            if (first) screen.init(client, width, height);
            else screen.resize(client, width, height);
        });
    }

    /** `code` with `screen` the one the client has open (Minecraft.screen), as mods ask in its events. */
    private static void over(net.minecraft.client.gui.screens.Screen screen, Runnable code) {
        var client = net.minecraft.client.Minecraft.getInstance();
        var before = client.screen;
        client.screen = screen;
        try {
            code.run();
        } finally {
            if (client.screen == screen) client.screen = before;
        }
    }

    /**
     * One input of `player`'s on their open screen, as the screen's own handlers take it: a
     * click, a release, a drag, a move, a scroll, a key, a typed character, or a close. A slot
     * click goes to the server's menu itself (AbstractContainerScreenMixin). True when the
     * screen is still open after.
     */
    public static boolean input(ServerPlayer player, String json) {
        var o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        if (Overlay121.asked) return overlayInput(player, o);
        String kind = o.has("kind") ? o.get("kind").getAsString() : "";
        if (kind.equals("close")) {
            close(player);
            return false;
        }
        var screen = SCREENS.get(player.getUUID());
        boolean free = FREE.containsKey(player.getUUID());
        if (screen == null || (!free && MADE_FOR.get(player.getUUID()) != player.containerMenu)) {
            return player.containerMenu != null && player.containerMenu != player.inventoryMenu;
        }
        int button = (int) num(o, "button");
        if (button >= 0 && button < 31) {
            if (kind.equals("press")) Glfw121.buttons |= 1 << button;
            else if (kind.equals("release")) Glfw121.buttons &= ~(1 << button);
        }
        double x = num(o, "x"), y = num(o, "y");
        if (endsOpeningClick(player, screen, kind, x, y)) return true;
        if (button == 0 && (kind.equals("press") || kind.equals("release")) && STAYED.containsKey(screen)) button = 1;
        acting = player;
        clientFor = player;
        heldMods = (int) num(o, "mods");
        closeAsked = false;
        try {
            var in = new Loader121.ScreenInput(kind, x, y, button, num(o, "dx"), num(o, "dy"), num(o, "v"), (int) num(o, "key"),
                    (int) num(o, "scancode"), heldMods, (char) num(o, "char"));
            if (TRACE_INPUT) System.out.println("Screens121: input " + in + " on " + screen.getClass().getSimpleName());
            over(screen, () -> Inputs121.give(screen, in, () -> taken(screen, in)));
        } catch (RuntimeException | LinkageError e) {
            if (INPUT_FAILED.add(screen.getClass().getName() + " " + kind)) {
                System.out.println("Screens121: " + screen.getClass().getName() + " couldn't take a " + kind + ":");
                e.printStackTrace(System.out);
            }
        } finally {
            acting = null;
            clientFor = null;
            heldMods = 0;
        }
        boolean stillFree = FREE.containsKey(player.getUUID());
        // It opened another (AE2 asks how many to craft): that one's screen is made for the next frame (`open`).
        if (!free && !stillFree && player.containerMenu != null && player.containerMenu != player.inventoryMenu
                && MADE_FOR.get(player.getUUID()) != player.containerMenu) return true;
        if (closeAsked || (!stillFree && MADE_FOR.get(player.getUUID()) != player.containerMenu)) {
            close(player);
            return false;
        }
        return true;
    }

    /** How far the default font moves on after a character. */
    static float advance(int codePoint) {
        switch (codePoint) {
            case '!': case ',': case '.': case ':': case ';': case 'i': case '|':
                return 2;
            case '\'': case 'l': case '`':
                return codePoint == '\'' ? 3 : 3;
            case ' ': case 'I': case '[': case ']': case 't':
                return 4;
            case '"': case '(': case ')': case '*': case '<': case '>': case 'f': case 'k':
            case '{': case '}':
                return 5;
            case '@': case '~':
                return 7;
            default:
                return 6;
        }
    }

    private static net.minecraft.client.gui.screens.Screen made(Object constructor, net.minecraft.world.inventory.AbstractContainerMenu menu,
            ServerPlayer player, net.minecraft.network.chat.Component title) throws ReflectiveOperationException {
        var made = (net.minecraft.client.gui.screens.Screen) constructorOf(constructor).invoke(constructor, menu, player.getInventory(), title);
        return Loader121.get().screenOpening(SCREENS.get(player.getUUID()), made);
    }

    /**
     * Makes the screen of the menu `player` has open and lays it out at `width` by `height`.
     * False when they have no menu open or its mod registered no screen for it.
     */
    public static boolean open(ServerPlayer player, int width, int height) {
        size(width, height);
        var free = FREE.get(player.getUUID());
        if (free != null) {
            if (free.width != width || free.height != height) laid(free, minecraft(), width, height, false);
            return true;
        }
        var menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) {
            MADE_FOR.remove(player.getUUID());
            SCREENS.remove(player.getUUID());
            return false;
        }
        if (MADE_FOR.get(player.getUUID()) == menu) {
            var screen = SCREENS.get(player.getUUID());
            boolean anew = RELAID.remove(player.getUUID());
            if (screen != null && (anew || screen.width != width || screen.height != height)) {
                laid(screen, minecraft(), width, height, false);
            }
            return screen != null;
        }
        // The mods' client data (reload listeners) is read before their first screen is made.
        try {
            Resources121.manager();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Screens121: the client resources didn't load: " + e);
        }
        Object constructor = dev.horizonlab.platform121.mixin.MenuScreensAccess.horizon$screens().get(menu.getType());
        if (constructor == null) {
            if (NO_SCREEN.add(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType())))) {
                System.out.println("Screens121: no screen registered for "
                        + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType()) + " ("
                        + dev.horizonlab.platform121.mixin.MenuScreensAccess.horizon$screens().size() + " screens are)");
            }
            return false;
        }
        var title = java.util.Objects.requireNonNullElse(Mirror121.titleOf(player), net.minecraft.network.chat.Component.empty());
        try {
            net.minecraft.client.gui.screens.Screen screen;
            try {
                screen = made(constructor, menu, player, title);
                laid(screen, minecraft(), width, height, true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Its code won't have the server's menu: the client's own, then.
                var mine = ClientMenus121.make(player, menu);
                if (mine == null) throw e;
                if (minecraft().player != null) minecraft().player.containerMenu = mine;
                screen = made(constructor, mine, player, title);
                laid(screen, minecraft(), width, height, true);
            }
            SCREENS.put(player.getUUID(), screen);
            MADE_FOR.put(player.getUUID(), menu);
            return true;
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("the screen of "
                    + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType())
                    + " could not be made: " + cause, cause);
        }
    }

    /** The method that makes a screen from a menu: the method taking any menu, the inventory and the title. */
    private static java.lang.reflect.Method constructorOf(Object constructor) {
        for (Class<?> type = constructor.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> each : type.getInterfaces()) {
                for (var method : each.getMethods()) {
                    var types = method.getParameterTypes();
                    // The one taking any menu: abstract on vanilla's interface, a default bridge
                    // on a mod's own that narrows the menu's type (Tech Reborn's GuiFactory).
                    if (types.length == 3 && types[0] == net.minecraft.world.inventory.AbstractContainerMenu.class
                            && types[1] == net.minecraft.world.entity.player.Inventory.class
                            && types[2] == net.minecraft.network.chat.Component.class) {
                        method.setAccessible(true);
                        return method;
                    }
                }
            }
        }
        StringBuilder shapes = new StringBuilder();
        for (Class<?> type = constructor.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> each : type.getInterfaces()) {
                for (var method : each.getMethods()) {
                    shapes.append(' ').append(each.getName()).append('.').append(method.getName())
                            .append(java.util.Arrays.toString(method.getParameterTypes()));
                }
            }
        }
        throw new IllegalStateException("no screen constructor on " + constructor.getClass() + ":" + shapes);
    }

    /** One frame of `player`'s open screen as Horizon's screen operations (JSON), or null. */
    public static String frame(ServerPlayer player, int width, int height, int mouseX, int mouseY) {
        return Client121.inLevel(player, () -> Overlay121.asked ? overlay(player, width, height, mouseX, mouseY)
                : drawn(player, width, height, mouseX, mouseY));
    }

    private static String drawn(ServerPlayer player, int width, int height, int mouseX, int mouseY) {
        var menu = player.containerMenu;
        if (!FREE.containsKey(player.getUUID()) && menu != null && menu != player.inventoryMenu
                && !BY_ITEM.contains(menu) && !menu.stillValid(player)) {
            System.out.println("Screens121: " + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType())
                    + " is no longer valid for " + player.getName().getString() + " at " + player.position());
            close(player);
            return null;
        }
        if (!open(player, width, height)) return null;
        if (menu != null) ClientMenus121.sync(menu);
        var screen = SCREENS.get(player.getUUID());
        Inputs121.pointer(mouseX, mouseY);
        Graphics121 recording = Graphics121.begin();
        try {
            tickScreen(screen);
            drawing = recorder();
            over(screen, () -> Loader121.get().drawScreen(screen, drawing, mouseX, mouseY, 0f));
            if (screen.isPauseScreen()) recording.pausing();
            return recording.finish().toString();
        } finally {
            recording.finish();
            drawing = null;
        }
    }

    /** When each open screen last ticked (a time of System.nanoTime's), and those whose tick failed. */
    private static final java.util.Map<net.minecraft.client.gui.screens.Screen, Long> SCREEN_TICKS = new java.util.WeakHashMap<>();

    /**
     * An open screen's own ticks since its last frame, as the client ticks it 20 times a second (a
     * panel that opens, a cursor that blinks, a list that fills). Not counted by frames: more are
     * drawn than ticks pass while the mouse moves.
     */
    private static void tickScreen(net.minecraft.client.gui.screens.Screen screen) {
        long now = System.nanoTime(), tick = 50_000_000L;
        Long last = SCREEN_TICKS.putIfAbsent(screen, now);
        if (last == null || last == Long.MAX_VALUE) return;
        long due = (now - last) / tick;
        if (due <= 0) return;
        SCREEN_TICKS.put(screen, due > 10 ? now : last + due * tick);
        try {
            for (long i = 0; i < Math.min(due, 10); i++) {
                Loader121.get().screenTick(screen, () -> {
                    if (screen instanceof dev.horizonlab.platform121.mixin.ContainerScreenAccess container) container.horizon$containerTick();
                    else screen.tick();
                });
            }
        } catch (RuntimeException | LinkageError e) {
            SCREEN_TICKS.put(screen, Long.MAX_VALUE);
            System.out.println("Screens121: " + screen.getClass().getName() + " failed in its tick, and ticks no more: " + e);
        }
    }

    /** The graphics a frame is being recorded from, for drawing that reaches past it (CatnipItemMixin). */
    private static GuiGraphics drawing;

    static void drawing(GuiGraphics graphics) {
        drawing = graphics;
    }

    public static GuiGraphics drawing() {
        return drawing;
    }

    /**
     * `player` closes their screen: the menu closes as the server closes one, so what was
     * carried on the cursor goes back into the inventory.
     */
    public static void close(ServerPlayer player) {
        Mirror121.release(player.getUUID());
        HELD_OPEN.remove(player.getUUID());
        gone(FREE.remove(player.getUUID()), null);
        var open = SCREENS.remove(player.getUUID());
        if (open instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) {
            try {
                Loader121.get().screenClosing(open);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Screens121: a mod failed as " + open.getClass().getName() + " closed: " + e);
            }
        }
        MADE_FOR.remove(player.getUUID());
        if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            player.doCloseContainer();
        }
    }

    /** A frame of the HUD begins: Minecraft.getTimer's real time goes on (the game's own, partial ticks, stays where it is). */
    static void frameTime() {
        if (minecraft() != null && minecraft().getTimer() instanceof net.minecraft.client.DeltaTracker.Timer timer) {
            timer.advanceTime(net.minecraft.Util.getMillis(), false);
        }
    }
}
