package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

/**
 * What a mod draws in a screen that is no rectangle (a scene of blocks, a turning model, an arrow):
 * its quads as they lie on the screen, with how near each is, for the window to draw the far ones
 * first. In the operation `{op: "mesh", m: [{tex, q: [z, argb, x, y, u, v, x, y, u, v, ...]}]}`,
 * eighteen numbers a quad.
 */
public final class ScreenMesh120 {
    private ScreenMesh120() {}

    /** Past this many quads in one operation the rest is left out: a frame is sent whole. */
    private static final int MOST = 8000;

    /** Records `buffer` when it isn't all upright rectangles, which are fills and blits; false: it is. */
    public static boolean drawn(Graphics120 to, BufferBuilder.RenderedBuffer buffer) {
        var state = buffer.drawState();
        var format = state.format();
        int position = -1, colour = -1, uv = -1, normal = -1, offset = 0;
        for (var element : format.getElements()) {
            if (element == DefaultVertexFormat.ELEMENT_POSITION) position = offset;
            else if (element == DefaultVertexFormat.ELEMENT_COLOR) colour = offset;
            else if (element == DefaultVertexFormat.ELEMENT_UV0) uv = offset;
            else if (element == DefaultVertexFormat.ELEMENT_NORMAL) normal = offset;
            offset += element.getByteSize();
        }
        var bytes = buffer.vertexBuffer();
        int base = bytes.position(), stride = format.getVertexSize(), count = state.vertexCount();
        if (position < 0 || count == 0 || state.indexOnly()) return false;
        boolean quads = state.mode() == VertexFormat.Mode.QUADS;
        int pieces = pieces(state.mode(), count);
        if (pieces < 0) return false;
        if (quads && normal < 0) {
            boolean upright = true;
            for (int q = 0; upright && q + 3 < count; q += 4) upright = upright(bytes, base + position, stride, q);
            if (upright) return false;
        }
        String texture = uv < 0 || Graphics120.shaderTexture == null ? "minecraft:textures/misc/white.png"
                : Graphics120.shaderTexture.toString();
        // Through a renderer's mesh, which puts each quad of an atlas on its own sprite.
        var capture = new Render120.Capture();
        var mesh = capture.mesh(texture);
        for (int piece = 0; piece < pieces; piece++) {
            for (int c = 0; c < 4; c++) {
                int at = base + corner(state.mode(), count, piece, c) * stride;
                mesh.vertex(bytes.getFloat(at + position), bytes.getFloat(at + position + 4), bytes.getFloat(at + position + 8));
                if (colour >= 0) {
                    mesh.color(bytes.get(at + colour) & 0xFF, bytes.get(at + colour + 1) & 0xFF,
                            bytes.get(at + colour + 2) & 0xFF, bytes.get(at + colour + 3) & 0xFF);
                }
                mesh.uv(uv < 0 ? 0.5f : bytes.getFloat(at + uv), uv < 0 ? 0.5f : bytes.getFloat(at + uv + 4));
                mesh.endVertex();
            }
        }
        to.mesh(capture);
        return true;
    }

    /** How many quads or triangles `count` vertices are; -1 for lines. */
    private static int pieces(VertexFormat.Mode mode, int count) {
        return switch (mode) {
            case QUADS -> count / 4;
            case TRIANGLES -> count / 3;
            // Two triangles of a strip side by side are one quad (a ring's segment).
            case TRIANGLE_STRIP -> Math.max(0, (count - 1) / 2);
            case TRIANGLE_FAN -> Math.max(0, count - 2);
            default -> -1;
        };
    }

    /** The vertex, of `count`, at corner `c` of four of a piece: a triangle has its last twice. */
    private static int corner(VertexFormat.Mode mode, int count, int piece, int c) {
        int third = Math.min(c, 2);
        return switch (mode) {
            case QUADS -> piece * 4 + c;
            case TRIANGLES -> piece * 3 + third;
            case TRIANGLE_FAN -> third == 0 ? 0 : piece + third;
            // Around the four of a strip's pair; an odd one out ends in a triangle.
            default -> Math.min(count - 1, piece * 2 + (c < 2 ? c : 5 - c));
        };
    }

    /** The colour a quad has in the operation, which gives it one: its corners' together. */
    private static long colour(double[] v, int q) {
        long out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            long sum = 0;
            for (int c = 0; c < 4; c++) sum += ((long) v[q + c * 9 + 8] >> shift) & 0xFF;
            out |= (sum + 2) / 4 << shift;
        }
        return out;
    }

    private static boolean upright(java.nio.ByteBuffer bytes, int position, int stride, int q) {
        for (int c = 0; c < 4; c++) {
            int a = position + (q + c) * stride, b = position + (q + (c + 1) % 4) * stride;
            boolean sameX = Math.abs(bytes.getFloat(a) - bytes.getFloat(b)) < 0.01f;
            boolean sameY = Math.abs(bytes.getFloat(a + 4) - bytes.getFloat(b + 4)) < 0.01f;
            if (!sameX && !sameY) return false;
        }
        return true;
    }

    /** `capture`'s quads into the operation `into`, beside those it has. */
    static void add(JsonObject into, Render120.Capture capture) {
        JsonArray all = into.getAsJsonArray("m");
        int had = into.has("n") ? into.get("n").getAsInt() : 0;
        for (var entry : capture.split().entrySet()) {
            double[] v = entry.getValue().v;
            int size = entry.getValue().size;
            if (size < 36) continue;
            var quads = new JsonArray();
            for (int q = 0; q + 36 <= size && had < MOST; q += 36, had++) {
                quads.add(round((v[q + 2] + v[q + 11] + v[q + 20] + v[q + 29]) / 4));
                quads.add(colour(v, q));
                for (int c = 0; c < 4; c++) {
                    quads.add(round(v[q + c * 9]));
                    quads.add(round(v[q + c * 9 + 1]));
                    quads.add(round(v[q + c * 9 + 3]));
                    quads.add(round(v[q + c * 9 + 4]));
                }
            }
            var one = new JsonObject();
            one.addProperty("tex", entry.getKey());
            one.add("q", quads);
            all.add(one);
        }
        into.addProperty("n", had);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
