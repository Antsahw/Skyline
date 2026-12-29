package dev.horizonlab.platform121.mixin;

import java.util.Set;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Where a pack repository finds its packs: mods add sources of theirs to the game's (AddedPacks121). */
@Mixin(PackRepository.class)
public interface PackRepositoryAccess {
    @Accessor("sources")
    Set<RepositorySource> horizon$sources();
}
