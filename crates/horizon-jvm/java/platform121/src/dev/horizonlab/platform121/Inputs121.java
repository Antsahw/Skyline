package dev.horizonlab.platform121;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;

/**
 * A screen's input given through the game's own mouse and keyboard handlers, as the window gives it to a client: mods hook
 * in there (EMI, REI and all of Architectury's), and the loaders' own screen events are fired from there. The screen is the
 * client's open one while this runs (Screens121.over). What the handlers don't give a screen one by one (a drag, a move)
 * goes through the loader's hooks for it.
 */
final class Inputs121 {
    private Inputs121() {}

    private static boolean failed;

    static void give(Screen screen, Loader121.ScreenInput in, java.util.function.BooleanSupplier its) {
        var client = Minecraft.getInstance();
        var window = client.getWindow();
        boolean through = switch (in.kind()) {
            case "press", "release", "scroll", "char" -> true;
            // (Full screen and screenshots are Horizon's own keys: the handler would try them itself.)
            case "key" -> in.key() != 300 && in.key() != 291;
            default -> false;
        };
        if (!through || failed || window == null || client.getOverlay() != null || window.getGuiScaledWidth() <= 0) {
            Loader121.get().screenInput(screen, in, its);
            return;
        }
        try {
            long handle = window.getWindow();
            var mouse = (dev.horizonlab.platform121.mixin.MouseHandlerAccess) mouse(client);
            switch (in.kind()) {
                case "press", "release" -> {
                    at(mouse, window, in);
                    mouse.horizon$press(handle, in.button(), in.kind().equals("press") ? 1 : 0, in.mods());
                }
                case "scroll" -> {
                    at(mouse, window, in);
                    mouse.horizon$scroll(handle, 0, in.scroll());
                }
                case "key" -> keyboard(client).keyPress(handle, in.key(), in.scancode(), 1, in.mods());
                default -> ((dev.horizonlab.platform121.mixin.KeyboardHandlerAccess) keyboard(client)).horizon$char(handle, in.typed(), in.mods());
            }
        } catch (net.minecraft.ReportedException e) {
            // The screen's own failure, or a mod's in it: the handlers wrap those.
            if (e.getCause() instanceof RuntimeException its2) throw its2;
            if (e.getCause() instanceof Error its2) throw its2;
            throw e;
        } catch (RuntimeException | LinkageError e) {
            failed = true;
            System.out.println("Inputs121: the game's own handlers can't take a " + in.kind() + " here; mods that listen there won't hear of any:");
            e.printStackTrace(System.out);
            Loader121.get().screenInput(screen, in, its);
        }
    }

    private static void at(dev.horizonlab.platform121.mixin.MouseHandlerAccess mouse, com.mojang.blaze3d.platform.Window window,
            Loader121.ScreenInput in) {
        mouse.horizon$setX(in.x() * window.getScreenWidth() / window.getGuiScaledWidth());
        mouse.horizon$setY(in.y() * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    /** The client's mouse where the frame's is, for mods that ask the client for it (REI). */
    static void pointer(double x, double y) {
        var client = Minecraft.getInstance();
        var window = client.getWindow();
        if (window == null || window.getGuiScaledWidth() <= 0) return;
        var mouse = (dev.horizonlab.platform121.mixin.MouseHandlerAccess) mouse(client);
        keyboard(client);
        mouse.horizon$setX(x * window.getScreenWidth() / window.getGuiScaledWidth());
        mouse.horizon$setY(y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    private static MouseHandler mouse(Minecraft client) {
        if (client.mouseHandler == null) Client121.put(client, Minecraft.class, MouseHandler.class, new MouseHandler(client));
        // (One made without its constructor, for where the mouse is, has no client of its own.)
        Client121.put(client.mouseHandler, MouseHandler.class, Minecraft.class, client);
        return client.mouseHandler;
    }

    private static KeyboardHandler keyboard(Minecraft client) {
        // It asks the narrator whether it is on: one that says nothing.
        if (client.getNarrator() == null) {
            var narrator = Mirror121.make(net.minecraft.client.GameNarrator.class);
            Client121.put(narrator, net.minecraft.client.GameNarrator.class, Minecraft.class, client);
            Client121.put(narrator, net.minecraft.client.GameNarrator.class, com.mojang.text2speech.Narrator.class, com.mojang.text2speech.Narrator.EMPTY);
            Client121.put(client, Minecraft.class, net.minecraft.client.GameNarrator.class, narrator);
        }
        if (client.keyboardHandler == null) Client121.put(client, Minecraft.class, KeyboardHandler.class, new KeyboardHandler(client));
        Client121.put(client.keyboardHandler, KeyboardHandler.class, Minecraft.class, client);
        return client.keyboardHandler;
    }
}
