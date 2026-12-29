package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;

/** The sources of packs the mods add to the game's own repositories in code (Moonlight's, for what it generates). */
final class AddedPacks121 {
    private AddedPacks121() {}

    /** Those added to the client's repository. */
    static List<RepositorySource> client() {
        return added(net.minecraft.client.Minecraft.getInstance() == null ? null
                : net.minecraft.client.Minecraft.getInstance().getResourcePackRepository());
    }

    /** Those added to a world's repository as the game makes one. */
    static List<RepositorySource> server() {
        try {
            return added(net.minecraft.server.packs.repository.ServerPacksSource.createPackRepository(
                    java.nio.file.Files.createTempDirectory("horizon-packs"), new net.minecraft.world.level.validation.DirectoryValidator(path -> false)));
        } catch (java.io.IOException | RuntimeException | LinkageError e) {
            System.out.println("AddedPacks121: " + "the mods' own data packs can't be asked for: " + e);
            return List.of();
        }
    }

    private static boolean filled;

    /**
     * What the mods generate for a world's data, made: they do it as the game begins to load a world (Moonlight, in
     * WorldLoader.load), which is begun here with the packs of `repository` and stopped where the world itself would come.
     */
    static synchronized void fill(PackRepository repository) {
        if (filled) return;
        filled = true;
        repository.reload();
        boolean theirs = repository.getAvailablePacks().stream().anyMatch(pack -> {
            try (var opened = pack.open()) {
                String kind = opened.getClass().getName();
                return !kind.startsWith("net.minecraft.") && !kind.startsWith("net.fabricmc.") && !kind.startsWith("net.neoforged.")
                        && !kind.startsWith("net.minecraftforge.");
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        });
        if (!theirs) return;
        final class Enough extends RuntimeException {}
        try {
            var packs = new net.minecraft.server.WorldLoader.PackConfig(repository, net.minecraft.world.level.WorldDataConfiguration.DEFAULT, false, true);
            net.minecraft.server.WorldLoader.load(
                    new net.minecraft.server.WorldLoader.InitConfig(packs, net.minecraft.commands.Commands.CommandSelection.DEDICATED, 2),
                    context -> {
                        throw new Enough();
                    },
                    (resources, data, registries, nothing) -> null, Runnable::run, Runnable::run).join();
        } catch (RuntimeException | LinkageError e) {
            Throwable why = e;
            while (why.getCause() != null) why = why.getCause();
            if (!(why instanceof Enough)) System.out.println("AddedPacks121: " + "what the mods generate for a world isn't all made: " + why);
        }
    }

    private static List<RepositorySource> added(PackRepository repository) {
        var out = new ArrayList<RepositorySource>();
        if (repository == null) return out;
        for (var source : ((dev.horizonlab.platform121.mixin.PackRepositoryAccess) repository).horizon$sources()) {
            String kind = source.getClass().getName();
            if (!kind.startsWith("net.minecraft.") && !kind.startsWith("net.fabricmc.") && !kind.startsWith("net.neoforged.")
                    && !kind.startsWith("net.minecraftforge.")) out.add(source);
        }
        return out;
    }
}
