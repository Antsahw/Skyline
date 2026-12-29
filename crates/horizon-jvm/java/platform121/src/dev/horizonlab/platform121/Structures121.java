package dev.horizonlab.platform121;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

/**
 * A mirror level's structures, as mods ask for them (does this mob spawn in a village, is the player in a fortress):
 * Horizon says which have a piece at a place. The start handed out is that answer, not the structure's own pieces: its
 * one piece is the place asked about.
 */
final class Structures121 extends StructureManager {
    private final ServerLevel level;

    Structures121(ServerLevel level) {
        super(level, new WorldOptions(0L, true, false), null);
        this.level = level;
    }

    private static final class Asked extends StructurePiece {
        Asked(BlockPos pos) {
            super(StructurePieceType.JIGSAW, 0, new BoundingBox(pos));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random,
                BoundingBox box, ChunkPos chunk, BlockPos pivot) {}
    }

    private List<Holder.Reference<Structure>> at(BlockPos pos) {
        var call = Mirror121.call;
        if (call == null) return List.of();
        Object[] answer;
        try {
            answer = call.apply("structuresAt", new Object[] {Mirror121.dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        } catch (RuntimeException e) {
            return List.of();
        }
        if (answer == null || answer.length == 0 || !(answer[0] instanceof String[] names)) return List.of();
        var registry = registryAccess().registryOrThrow(Registries.STRUCTURE);
        var out = new ArrayList<Holder.Reference<Structure>>();
        for (String name : names) {
            var id = ResourceLocation.tryParse(name);
            if (id != null) registry.getHolder(ResourceKey.create(Registries.STRUCTURE, id)).ifPresent(out::add);
        }
        return out;
    }

    private static StructureStart start(Holder<Structure> structure, BlockPos pos) {
        return new StructureStart(structure.value(), new ChunkPos(pos), 0, new PiecesContainer(List.of(new Asked(pos))));
    }

    private StructureStart first(BlockPos pos, Predicate<Holder<Structure>> wanted) {
        for (var structure : at(pos)) if (wanted.test(structure)) return start(structure, pos);
        return StructureStart.INVALID_START;
    }

    @Override
    public StructureStart getStructureWithPieceAt(BlockPos pos, TagKey<Structure> tag) {
        return first(pos, holder -> holder.is(tag));
    }

    @Override
    public StructureStart getStructureWithPieceAt(BlockPos pos, net.minecraft.core.HolderSet<Structure> any) {
        return first(pos, any::contains);
    }

    @Override
    public StructureStart getStructureWithPieceAt(BlockPos pos, Predicate<Holder<Structure>> wanted) {
        return first(pos, wanted);
    }

    @Override
    public StructureStart getStructureWithPieceAt(BlockPos pos, Structure structure) {
        return first(pos, holder -> holder.value() == structure);
    }

    @Override
    public StructureStart getStructureAt(BlockPos pos, Structure structure) {
        return first(pos, holder -> holder.value() == structure);
    }

    @Override
    public boolean hasAnyStructureAt(BlockPos pos) {
        return !at(pos).isEmpty();
    }

    @Override
    public Map<Structure, LongSet> getAllStructuresAt(BlockPos pos) {
        var out = new HashMap<Structure, LongSet>();
        for (var structure : at(pos)) out.put(structure.value(), LongOpenHashSet.of(ChunkPos.asLong(pos)));
        return out;
    }

    @Override
    public List<StructureStart> startsForStructure(ChunkPos chunk, Predicate<Structure> wanted) {
        return List.of();
    }

    @Override
    public List<StructureStart> startsForStructure(SectionPos section, Structure structure) {
        return List.of();
    }

    @Override
    public boolean shouldGenerateStructures() {
        return true;
    }

    @Override
    public StructureManager forWorldGenRegion(WorldGenRegion region) {
        return this;
    }
}
