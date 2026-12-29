package dev.horizonlab.platform120;

import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;

/** The registries a server sends its client: the ones both halves share here, without those every game has (its own layer). */
record Remote120(RegistryAccess all) implements RegistryAccess.Frozen {
    private static boolean sent(ResourceKey<?> key) {
        return !net.minecraft.core.registries.BuiltInRegistries.REGISTRY.containsKey(key.location());
    }

    @Override
    public <E> Optional<Registry<E>> registry(ResourceKey<? extends Registry<? extends E>> key) {
        return sent(key) ? all.registry(key) : Optional.empty();
    }

    @Override
    public Stream<RegistryEntry<?>> registries() {
        return all.registries().filter(e -> sent(e.key()));
    }
}
