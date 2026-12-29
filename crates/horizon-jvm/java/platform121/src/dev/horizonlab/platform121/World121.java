package dev.horizonlab.platform121;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.world.phys.Vec3;

/**
 * What the mods draw in the world itself, on no block or entity (placement outlines, selections,
 * previews): their level render events run, and every buffer drawn meanwhile is read back
 * (BufferUploaderMixin) with the texture its render type set, whatever buffers a mod draws through.
 */
public final class World121 {
    private World121() {}

    private static final String WHITE = "minecraft:textures/misc/white.png";

    /** Where quads of a texture go (null: plain colour), their places relative to the camera. */
    interface Sink {
        com.mojang.blaze3d.vertex.VertexConsumer quads(String texture);
    }

    private record Quads(Render121.Mesh mesh) implements com.mojang.blaze3d.vertex.VertexConsumer {
        @Override public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) {
            mesh.addVertex(x + dx, y + dy, z + dz);
            mesh.setNormal(0f, 1f, 0f);
            vertices++;
            return this;
        }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r, int g, int b, int a) { mesh.setColor(r, g, b, a); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) { mesh.setUv(u, v); return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { return this; }
    }

    private static Render121.Capture into;
    /** Added to a vertex (which is relative to the camera) for its place relative to the origin sent. */
    private static float dx, dy, dz;
    private static int vertices;
    /** Past this a frame's drawing is cut: it goes to the player's game each time it changes. */
    private static final int MOST = 60_000;

    public static boolean capturing() {
        return into != null;
    }

    /** What the mods draw in the world now, as a frame's operation (JSON): `{op, at, m}`; null for nothing. */
    static String frame() {
        var client = Screens121.minecraft();
        var camera = client.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();
        var at = net.minecraft.core.BlockPos.containing(eye);
        dx = (float) (eye.x - at.getX());
        dy = (float) (eye.y - at.getY());
        dz = (float) (eye.z - at.getZ());
        vertices = 0;
        var capture = new Render121.Capture();
        into = capture;
        Graphics121.shaderTexture = null;
        try {
            Loader121.get().renderLevel(client, camera);
            var level = Client121.serverFor(client.level);
            if (level != null) Particles121.draw(level, camera, texture -> new Quads(capture.mesh(texture == null ? WHITE : texture)));
        } finally {
            into = null;
        }
        if (vertices == 0) return null;
        return "{\"op\":\"world\",\"at\":[" + at.getX() + "," + at.getY() + "," + at.getZ() + "],\"m\":" + capture.text() + "}";
    }

    /** The shader's texture as a render type would set it. */
    public static void shaderTexture(net.minecraft.client.renderer.RenderType type) {
        String texture = Render121.texture(type);
        Graphics121.shaderTexture = texture == null ? null : net.minecraft.resources.ResourceLocation.tryParse(texture);
    }

    /** A buffer drawn with a render type while the mods' level drawing runs. */
    public static void drawn(MeshData buffer, net.minecraft.client.renderer.RenderType type) {
        drawn(buffer, Render121.texture(type));
    }

    /** A buffer drawn straight through the shader's texture, as RenderSystem was last told it. */
    public static void drawn(MeshData buffer) {
        var texture = Graphics121.shaderTexture;
        drawn(buffer, texture == null ? null : texture.toString());
    }

    private static void drawn(MeshData buffer, String texture) {
        var state = buffer.drawState();
        var format = state.format();
        int position = -1, colour = -1, uv = -1, normal = -1, offset = 0;
        for (var element : format.getElements()) {
            if (element == VertexFormatElement.POSITION) position = offset;
            else if (element == VertexFormatElement.COLOR) colour = offset;
            else if (element == VertexFormatElement.UV0) uv = offset;
            else if (element == VertexFormatElement.NORMAL) normal = offset;
            offset += element.byteSize();
        }
        int count = state.vertexCount();
        if (position < 0 || count == 0 || vertices + count > MOST) return;
        var mesh = into.mesh(texture == null || uv < 0 ? "minecraft:textures/misc/white.png" : texture);
        var read = new Reader(buffer.vertexBuffer(), format.getVertexSize(), position, colour, uv, normal);
        VertexFormat.Mode mode = state.mode();
        if (mode == VertexFormat.Mode.QUADS) {
            for (int i = 0; i + 3 < count; i += 4) quad(mesh, read, i, i + 1, i + 2, i + 3);
        } else if (mode == VertexFormat.Mode.TRIANGLES) {
            for (int i = 0; i + 2 < count; i += 3) quad(mesh, read, i, i + 1, i + 2, i + 2);
        } else if (mode == VertexFormat.Mode.TRIANGLE_STRIP) {
            for (int i = 0; i + 2 < count; i++) {
                if (i % 2 == 0) quad(mesh, read, i, i + 1, i + 2, i + 2);
                else quad(mesh, read, i + 1, i, i + 2, i + 2);
            }
        } else if (mode == VertexFormat.Mode.TRIANGLE_FAN) {
            for (int i = 1; i + 1 < count; i++) quad(mesh, read, 0, i, i + 1, i + 1);
        } else if (mode == VertexFormat.Mode.LINES) {
            // Each end is written twice (BufferBuilder), for the shader to widen.
            for (int i = 0; i + 3 < count; i += 4) line(mesh, read, i, i + 2);
        } else if (mode == VertexFormat.Mode.LINE_STRIP) {
            for (int i = 0; i + 3 < count; i += 2) line(mesh, read, i, i + 2);
        } else if (mode == VertexFormat.Mode.DEBUG_LINES) {
            for (int i = 0; i + 1 < count; i += 2) line(mesh, read, i, i + 1);
        } else if (mode == VertexFormat.Mode.DEBUG_LINE_STRIP) {
            for (int i = 0; i + 1 < count; i++) line(mesh, read, i, i + 1);
        }
    }

    private record Reader(java.nio.ByteBuffer bytes, int stride, int position, int colour, int uv, int normal) {
        float x(int v) { return bytes.getFloat(bytes.position() + v * stride + position); }
        float y(int v) { return bytes.getFloat(bytes.position() + v * stride + position + 4); }
        float z(int v) { return bytes.getFloat(bytes.position() + v * stride + position + 8); }

        void rest(com.mojang.blaze3d.vertex.VertexConsumer to, int v) {
            int at = bytes.position() + v * stride;
            if (colour >= 0) {
                to.setColor(bytes.get(at + colour) & 0xFF, bytes.get(at + colour + 1) & 0xFF,
                        bytes.get(at + colour + 2) & 0xFF, bytes.get(at + colour + 3) & 0xFF);
            }
            if (uv >= 0) to.setUv(bytes.getFloat(at + uv), bytes.getFloat(at + uv + 4));
            else to.setUv(0.5f, 0.5f);
            if (normal >= 0) {
                to.setNormal(bytes.get(at + normal) / 127f, bytes.get(at + normal + 1) / 127f, bytes.get(at + normal + 2) / 127f);
            } else {
                to.setNormal(0f, 1f, 0f);
            }
        }
    }

    private static void quad(Render121.Mesh mesh, Reader read, int... corners) {
        for (int v : corners) {
            read.rest(mesh.addVertex(read.x(v) + dx, read.y(v) + dy, read.z(v) + dz), v);
            vertices++;
        }
    }

    /** A line as a thin quad facing the camera, as wide on the screen whatever its distance. */
    private static void line(Render121.Mesh mesh, Reader read, int a, int b) {
        var from = new org.joml.Vector3f(read.x(a), read.y(a), read.z(a));
        var to = new org.joml.Vector3f(read.x(b), read.y(b), read.z(b));
        var side = new org.joml.Vector3f(to).sub(from).cross(new org.joml.Vector3f(from).add(to).mul(0.5f));
        if (side.lengthSquared() < 1e-12f) return;
        side.normalize();
        float wideA = Math.max(0.002f, from.length() * 0.0015f), wideB = Math.max(0.002f, to.length() * 0.0015f);
        float[][] corners = {
            {from.x - side.x * wideA, from.y - side.y * wideA, from.z - side.z * wideA},
            {from.x + side.x * wideA, from.y + side.y * wideA, from.z + side.z * wideA},
            {to.x + side.x * wideB, to.y + side.y * wideB, to.z + side.z * wideB},
            {to.x - side.x * wideB, to.y - side.y * wideB, to.z - side.z * wideB},
        };
        for (int i = 0; i < 4; i++) {
            read.rest(mesh.addVertex(corners[i][0] + dx, corners[i][1] + dy, corners[i][2] + dz), i < 2 ? a : b);
            mesh.setNormal(0f, 1f, 0f);
            vertices++;
        }
    }
}
