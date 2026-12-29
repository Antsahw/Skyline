package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexBuffer;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Buffers a mod keeps on the graphics card and draws from again and again (EMI's list of items): there is no card here, so
 * what was put in one is kept, and drawing it records its vertices as drawing them at once would.
 */
public final class VertexBuffers121 {
    private VertexBuffers121() {}

    private record Kept(byte[] bytes, com.mojang.blaze3d.vertex.MeshData.DrawState state) {}

    private static final Map<VertexBuffer, Kept> KEPT = Collections.synchronizedMap(new WeakHashMap<>());

    public static void upload(VertexBuffer to, com.mojang.blaze3d.vertex.MeshData mesh) {
        try {
            var from = mesh.vertexBuffer().duplicate();
            var bytes = new byte[from.remaining()];
            from.get(bytes);
            KEPT.put(to, new Kept(bytes, mesh.drawState()));
        } finally {
            mesh.close();
        }
    }

    public static void closed(VertexBuffer buffer) {
        KEPT.remove(buffer);
    }

    /** Drawn under `view`, where a buffer drawn at once goes under the game's own model view. */
    public static void draw(VertexBuffer buffer, Matrix4f view) {
        var kept = KEPT.get(buffer);
        if (kept == null || kept.bytes.length == 0 || Graphics121.current() == null && !World121.capturing()) return;
        long at;
        var builder = new com.mojang.blaze3d.vertex.ByteBufferBuilder(Math.max(64, kept.bytes.length));
        try {
            at = builder.reserve(kept.bytes.length);
            put(org.lwjgl.system.MemoryUtil.memByteBuffer(at, kept.bytes.length), kept, view);
            var result = builder.build();
            if (result != null) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(new MeshData(result, kept.state));
        } finally {
            builder.close();
        }
    }

    /** The vertices into `to`, each placed as `view` has it, seen from the game's own model view. */
    private static void put(ByteBuffer to, Kept kept, Matrix4f view) {
        to.put(0, kept.bytes);
        var move = new Matrix4f(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrix()).invert().mul(view);
        if (!move.isFinite() || move.equals(new Matrix4f(), 1e-6f)) return;
        int position = 0;
        for (var element : kept.state.format().getElements()) {
            if (element == VertexFormatElement.POSITION) break;
            position += element.byteSize();
        }
        int stride = kept.state.format().getVertexSize();
        var at = new Vector3f();
        for (int i = position; i + 12 <= kept.bytes.length; i += stride) {
            move.transformPosition(to.getFloat(i), to.getFloat(i + 4), to.getFloat(i + 8), at);
            to.putFloat(i, at.x).putFloat(i + 4, at.y).putFloat(i + 8, at.z);
        }
    }
}
