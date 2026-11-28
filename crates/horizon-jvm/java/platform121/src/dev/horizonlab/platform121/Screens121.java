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

    /** A GuiGraphics that records: allocated, its calls taken before they read its state. */
    static GuiGraphics recorder() {
        GuiGraphics graphics = Mirror121.make(GuiGraphics.class);
        var access = (dev.horizonlab.platform121.mixin.GuiGraphicsAccess) graphics;
        access.horizon$setPose(new com.mojang.blaze3d.vertex.PoseStack());
        access.horizon$setMinecraft(minecraft());
        return graphics;
    }

    private static net.minecraft.client.Minecraft minecraft;

    /** The client: allocated, never constructed. Its font measures and nothing else. */
    static synchronized net.minecraft.client.Minecraft minecraft() {
        if (minecraft != null) return minecraft;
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
        minecraft = client;
        return client;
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
        Object constructor = dev.horizonlab.platform121.mixin.MenuScreensAccess.horizon$screens().get(menu.getType());
        if (constructor == null) return false;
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

    /** The method that makes a screen from a menu: the one abstract method taking three arguments. */
    private static java.lang.reflect.Method constructorOf(Object constructor) {
        for (Class<?> type = constructor.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> each : type.getInterfaces()) {
                for (var method : each.getMethods()) {
                    if (java.lang.reflect.Modifier.isAbstract(method.getModifiers())
                            && method.getParameterCount() == 3) {
                        method.setAccessible(true);
                        return method;
                    }
                }
            }
        }
        throw new IllegalStateException("no screen constructor on " + constructor.getClass());
    }

    /** One frame of `player`'s open screen as Horizon's screen operations (JSON), or null. */
    public static String frame(ServerPlayer player, int width, int height, int mouseX, int mouseY) {
        var menu = player.containerMenu;
        if (menu != null && menu != player.inventoryMenu && !menu.stillValid(player)) {
            close(player);
            return null;
        }
        if (!open(player, width, height)) return null;
        var screen = SCREENS.get(player.getUUID());
        Graphics121 recording = Graphics121.begin();
        try {
            screen.render(recorder(), mouseX, mouseY, 0f);
            return recording.finish().toString();
        } finally {
            recording.finish();
        }
    }

    public static void close(ServerPlayer player) {
        SCREENS.remove(player.getUUID());
        MADE_FOR.remove(player.getUUID());
    }
}
