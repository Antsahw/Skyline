package dev.horizonlab.platform121;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * What the mods keep on a chunk (a loader's attachments or capabilities, what they write as a chunk is saved): the
 * chunks themselves are Horizon's, so it is kept in the world as mods' other data is, and given back to a chunk's
 * stand-in ({@link StandInChunk121}) when one is made again.
 */
final class ChunkNotes121 extends SavedData {
    private static final String NAME = "skyline_chunks";
    private final Map<Long, CompoundTag> kept = new HashMap<>();

    private static ChunkNotes121 of(ServerLevel level) {
        return level.getChunkSource().getDataStorage().computeIfAbsent(new SavedData.Factory<>(ChunkNotes121::new, (tag, registries) -> read(tag), net.minecraft.util.datafix.DataFixTypes.SAVED_DATA_COMMAND_STORAGE), NAME);
    }

    private static ChunkNotes121 read(CompoundTag tag) {
        var notes = new ChunkNotes121();
        for (String at : tag.getAllKeys()) {
            try {
                notes.kept.put(Long.parseLong(at), tag.getCompound(at));
            } catch (NumberFormatException e) {
                // Not one of ours.
            }
        }
        return notes;
    }

    @Override
    public CompoundTag save(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        kept.forEach((at, notes) -> tag.put(Long.toString(at), notes));
        return tag;
    }

    /** A chunk's stand-in was made: what was kept on it is there again. */
    static void give(LevelChunk chunk) {
        if (!(chunk.getLevel() instanceof ServerLevel level)) return;
        try {
            CompoundTag notes = of(level).kept.get(chunk.getPos().toLong());
            Loader121.get().loadChunkData(level, chunk, notes == null ? new CompoundTag() : notes.copy());
        } catch (RuntimeException | LinkageError e) {
            System.err.println("ChunkNotes121: what the mods keep on chunk " + chunk.getPos() + " didn't load: " + e);
        }
    }

    /** What the mods have on it now is kept: before its stand-in is let go, and as the world is saved. */
    static void take(LevelChunk chunk) {
        if (!(chunk.getLevel() instanceof ServerLevel level)) return;
        try {
            var now = new CompoundTag();
            Loader121.get().saveChunkData(level, chunk, now);
            var notes = of(level);
            long at = chunk.getPos().toLong();
            var before = now.isEmpty() ? notes.kept.remove(at) : notes.kept.put(at, now);
            if (now.isEmpty() ? before != null : !now.equals(before)) notes.setDirty();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("ChunkNotes121: what the mods keep on chunk " + chunk.getPos() + " wasn't kept: " + e);
        }
    }
}
