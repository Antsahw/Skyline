package dev.horizonlab.platform121;

import java.io.File;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.DimensionDataStorage;

/**
 * What the mods keep with a level (their SavedData), written each by itself: vanilla's {@code save()} stops at the first
 * that throws, and what every mod after it kept was lost with it.
 */
final class SavedData121 {
    private SavedData121() {}

    /** Said once each: a world is saved every few seconds. */
    private static final Set<String> FAILED = new HashSet<>();

    static void save(DimensionDataStorage storage, String where) {
        Map<?, ?> kept = null;
        File folder = null;
        try {
            for (var field : DimensionDataStorage.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.getType() == Map.class) kept = (Map<?, ?>) field.get(storage);
                if (field.getType() == File.class) folder = (File) field.get(storage);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            kept = null;
        }
        if (kept == null || folder == null) {
            storage.save();
            return;
        }
        for (var entry : new ArrayList<>(kept.entrySet())) {
            Object held = entry.getValue() instanceof java.util.Optional<?> some ? some.orElse(null) : entry.getValue();
            if (!(held instanceof SavedData data)) continue;
            String name = String.valueOf(entry.getKey());
            try {
                data.save(new File(folder, name + ".dat"), Registries121.provider());
            } catch (RuntimeException | LinkageError e) {
                if (!FAILED.add(name)) continue;
                var at = e.getStackTrace();
                System.err.println("Mirror121: " + "what " + name + " keeps in " + where + " wasn't saved: " + e + (at.length > 0 ? " at " + at[0] : ""));
            }
        }
    }
}
