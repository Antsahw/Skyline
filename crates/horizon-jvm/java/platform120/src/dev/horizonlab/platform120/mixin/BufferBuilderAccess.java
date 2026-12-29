package dev.horizonlab.platform120.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Whole vertices into a builder at once (VertexBuffers120). */
@Mixin(BufferBuilder.class)
public interface BufferBuilderAccess {
    @Accessor("buffer")
    java.nio.ByteBuffer horizon$buffer();

    @Accessor("nextElementByte")
    int horizon$at();

    @Accessor("nextElementByte")
    void horizon$setAt(int at);

    @Accessor("vertices")
    void horizon$setVertices(int vertices);

    @Invoker("ensureCapacity")
    void horizon$ensure(int more);
}
