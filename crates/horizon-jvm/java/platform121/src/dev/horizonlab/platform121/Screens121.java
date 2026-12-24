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

    static void clientFor(ServerPlayer player) {
        clientFor = player;
    }

    /** {@code Minecraft.setScreen}: a mod opened (or, with null, closed) a screen for the player it runs for. */
    public static void setFree(net.minecraft.client.gui.screens.Screen screen) {
        ServerPlayer player = clientFor != null ? clientFor : acting;
        if (player == null) return;
        var id = player.getUUID();
        if (screen == null) {
            FREE.remove(id);
            SCREENS.remove(id);
            if (acting != null) closeAsked = true;
            return;
        }
        try {
            screen.init(minecraft(), 427, 240);
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Screens121: " + screen.getClass().getName() + " couldn't be laid out: " + e);
            e.printStackTrace(System.out);
            return;
        }
        FREE.put(id, screen);
        SCREENS.put(id, screen);
        MADE_FOR.put(id, player.containerMenu);
        OPENED.add(id.toString());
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
        return graphics;
    }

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
        net.minecraft.client.Minecraft client = Mirror121.make(net.minecraft.client.Minecraft.class);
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
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setTimer(timer);
        options(client);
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
        access.horizon$setWindow(Mirror121.make(com.mojang.blaze3d.platform.Window.class));
        access.horizon$setSoundManager(Mirror121.make(net.minecraft.client.sounds.SoundManager.class));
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
    /** The modifier keys held with that input, as GLFW's bits: 1 shift, 2 control, 4 alt. */
    private static int heldMods;
    private static boolean closeAsked;
    private static final java.util.Set<String> INPUT_FAILED = new java.util.HashSet<>();

    public static ServerPlayer acting() {
        return acting;
    }

    /** Whether a key is held (InputConstants.isKeyDown): only the modifiers the input came with. */
    public static boolean keyDown(int key) {
        return switch (key) {
            case 340, 344 -> (heldMods & 1) != 0;
            case 341, 345 -> (heldMods & 2) != 0;
            case 342, 346 -> (heldMods & 4) != 0;
            default -> false;
        };
    }

    /** The screen closes itself (Escape, the inventory key). */
    public static void closeAsked() {
        closeAsked = true;
    }

    private static double num(com.google.gson.JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0;
    }

    /**
     * One input of `player`'s on their open screen, as the screen's own handlers take it: a
     * click, a release, a drag, a move, a scroll, a key, a typed character, or a close. A slot
     * click goes to the server's menu itself (AbstractContainerScreenMixin). True when the
     * screen is still open after.
     */
    public static boolean input(ServerPlayer player, String json) {
        var o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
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
        double x = num(o, "x"), y = num(o, "y");
        int button = (int) num(o, "button");
        acting = player;
        clientFor = player;
        heldMods = (int) num(o, "mods");
        closeAsked = false;
        try {
            switch (kind) {
                case "press" -> screen.mouseClicked(x, y, button);
                case "release" -> screen.mouseReleased(x, y, button);
                case "drag" -> screen.mouseDragged(x, y, button, num(o, "dx"), num(o, "dy"));
                case "move" -> screen.mouseMoved(x, y);
                case "scroll" -> screen.mouseScrolled(x, y, 0, num(o, "v"));
                case "key" -> screen.keyPressed((int) num(o, "key"), (int) num(o, "scancode"), heldMods);
                case "char" -> screen.charTyped((char) num(o, "char"), heldMods);
                default -> { }
            }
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

    /**
     * Makes the screen of the menu `player` has open and lays it out at `width` by `height`.
     * False when they have no menu open or its mod registered no screen for it.
     */
    public static boolean open(ServerPlayer player, int width, int height) {
        size(width, height);
        var free = FREE.get(player.getUUID());
        if (free != null) {
            if (free.width != width || free.height != height) free.resize(minecraft(), width, height);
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
            if (screen != null && (screen.width != width || screen.height != height)) {
                screen.resize(minecraft(), width, height);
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
            var screen = (net.minecraft.client.gui.screens.Screen) constructorOf(constructor)
                    .invoke(constructor, menu, player.getInventory(), title);
            screen.init(minecraft(), width, height);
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
        var menu = player.containerMenu;
        if (!FREE.containsKey(player.getUUID()) && menu != null && menu != player.inventoryMenu
                && !BY_ITEM.contains(menu) && !menu.stillValid(player)) {
            System.out.println("Screens121: " + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType())
                    + " is no longer valid for " + player.getName().getString() + " at " + player.position());
            close(player);
            return null;
        }
        if (!open(player, width, height)) return null;
        var screen = SCREENS.get(player.getUUID());
        Graphics121 recording = Graphics121.begin();
        try {
            drawing = recorder();
            screen.render(drawing, mouseX, mouseY, 0f);
            if (screen.isPauseScreen()) recording.pausing();
            return recording.finish().toString();
        } finally {
            recording.finish();
            drawing = null;
        }
    }

    /** The graphics a frame is being recorded from, for drawing that reaches past it (CatnipItemMixin). */
    private static GuiGraphics drawing;

    public static GuiGraphics drawing() {
        return drawing;
    }

    /**
     * `player` closes their screen: the menu closes as the server closes one, so what was
     * carried on the cursor goes back into the inventory.
     */
    public static void close(ServerPlayer player) {
        Mirror121.release(player.getUUID());
        FREE.remove(player.getUUID());
        SCREENS.remove(player.getUUID());
        MADE_FOR.remove(player.getUUID());
        if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            player.doCloseContainer();
        }
    }
}
