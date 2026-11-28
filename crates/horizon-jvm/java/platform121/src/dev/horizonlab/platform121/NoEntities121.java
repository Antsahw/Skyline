package dev.horizonlab.platform121;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;

/**
 * The entities of a mirror level: none yet. Horizon owns the world's entities; a mod asking a
 * level who is in a box (a chest looking for a cat on its lid) gets an empty answer rather than
 * the entity manager a mirror level doesn't have.
 */
final class NoEntities121 implements LevelEntityGetter<Entity> {
    static final NoEntities121 INSTANCE = new NoEntities121();

    @Override
    public Entity get(int id) {
        return null;
    }

    @Override
    public Entity get(UUID id) {
        return null;
    }

    @Override
    public Iterable<Entity> getAll() {
        return List.of();
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> consumer) {}

    @Override
    public void get(AABB box, Consumer<Entity> consumer) {}

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> consumer) {}
}
