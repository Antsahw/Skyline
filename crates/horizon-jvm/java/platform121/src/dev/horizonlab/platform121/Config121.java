package dev.horizonlab.platform121;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import net.minecraft.client.gui.screens.Screen;

/**
 * The mods' settings screens, for the Mods page: NeoForge's mods register a factory with their loader
 * ({@link Loader121#configScreens}), Fabric's give one to Mod Menu ({@code ModMenuApi}), called by reflection as the
 * platform is built without it.
 */
public final class Config121 {
    private Config121() {}

    private static Map<String, UnaryOperator<Screen>> screens;

    private static synchronized Map<String, UnaryOperator<Screen>> screens() {
        if (screens == null) screens = Loader121.get().configScreens();
        return screens;
    }

    /** {id: name} of the mods with a settings screen, as JSON. */
    static String mods() {
        var out = new com.google.gson.JsonObject();
        // (Vanilla's options, listed by some: Horizon has its own.)
        for (String id : screens().keySet()) if (!"minecraft".equals(id)) out.addProperty(id, Loader121.get().modName(id));
        return out.toString();
    }

    /**
     * What lies behind a mod's settings, for its Done to go back to: Horizon's Mods page. (With nothing there, many make
     * their loader's own list of mods.)
     */
    static final class Back extends Screen {
        Back() {
            super(net.minecraft.network.chat.Component.empty());
        }
    }

    /** Whether going to `next` leaves the settings for Horizon's Mods page: to what lay behind them, or to the loader's own list. */
    static boolean leaves(Screen next) {
        return next instanceof Back || next != null && next.getClass().getName().equals("net.neoforged.neoforge.client.gui.ModListScreen");
    }

    /** `mod`'s settings screen, opened on the client half; whether there is one. */
    static boolean open(String mod) {
        var made = screens().get(mod);
        if (made == null) return false;
        Screen screen;
        try {
            screen = made.apply(new Back());
        } catch (RuntimeException | LinkageError e) {
            Server121.failed("the settings screen of " + mod, e);
            return false;
        }
        if (screen == null) return false;
        Screens121.minecraft().setScreen(screen);
        return true;
    }

    /** Mod Menu's factories, by mod id. */
    static Map<String, UnaryOperator<Screen>> modMenu() {
        var out = new TreeMap<String, UnaryOperator<Screen>>();
        List<?> containers;
        try {
            Object loader = Class.forName("net.fabricmc.loader.api.FabricLoader").getMethod("getInstance").invoke(null);
            containers = (List<?>) loader.getClass().getMethod("getEntrypointContainers", String.class, Class.class)
                    .invoke(loader, "modmenu", Object.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            return out;
        }
        for (Object container : containers) {
            try {
                String id = (String) call(call(call(container, "getProvider"), "getMetadata"), "getId");
                Object api = call(container, "getEntrypoint");
                add(out, id, call(api, "getModConfigScreenFactory"));
                if (call(api, "getProvidedConfigScreenFactories") instanceof Map<?, ?> more) {
                    for (var e : more.entrySet()) add(out, String.valueOf(e.getKey()), e.getValue());
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                System.out.println("Config121: a mod's settings screen can't be found: " + e);
            }
        }
        return out;
    }

    private static void add(Map<String, UnaryOperator<Screen>> out, String id, Object factory) {
        if (factory == null) return;
        out.putIfAbsent(id, parent -> {
            try {
                for (Method m : factory.getClass().getMethods()) {
                    if (!m.getName().equals("create") || m.getParameterCount() != 1) continue;
                    m.setAccessible(true);
                    return m.invoke(factory, new Object[] {parent}) instanceof Screen screen ? screen : null;
                }
                return null;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
            }
        });
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        if (target == null) return null;
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == 0) {
                m.setAccessible(true);
                return m.invoke(target);
            }
        }
        return null;
    }
}
