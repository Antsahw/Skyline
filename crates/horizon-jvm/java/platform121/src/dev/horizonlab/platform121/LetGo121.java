package dev.horizonlab.platform121;

import net.minecraft.client.KeyMapping;

/** The keys the mods let go of while their client tick runs, pressed or not: so the first press doesn't walk either. */
public final class LetGo121 {
    private LetGo121() {}

    private static final java.util.Set<KeyMapping> GONE = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static boolean watching;

    static void watch() {
        GONE.clear();
        watching = true;
    }

    static void done() {
        watching = false;
    }

    static boolean gone(KeyMapping mapping) {
        return GONE.contains(mapping);
    }

    public static void set(KeyMapping mapping, boolean down) {
        if (!watching) return;
        if (down) GONE.remove(mapping);
        else GONE.add(mapping);
    }
}
