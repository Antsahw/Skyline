package dev.horizonlab.platform1710;

import java.nio.FloatBuffer;

/** What the changed game classes ask ({@link Transformer1710}). */
public final class Hooks1710 {
    private Hooks1710() {}

    /** Set while the bridge moves its player between dimensions: no portal is looked for or built. */
    static volatile boolean quietTeleport;
    /** Set on the render thread while a model is read: its parts are recorded into `captured`, not drawn. */
    static boolean capturing;
    static StringBuilder captured;
    private static final FloatBuffer MATRIX = org.lwjgl.BufferUtils.createFloatBuffer(16);

    private static java.lang.reflect.Method get;

    /** GL11.glGetFloat(int, FloatBuffer): LWJGL 2's name, which lwjgl3ify keeps (or LWJGL 3's glGetFloatv). */
    private static java.lang.reflect.Method getMatrix() throws Exception {
        if (get != null) return get;
        Class<?> gl = Class.forName("org.lwjgl.opengl.GL11", true, Hooks1710.class.getClassLoader());
        for (String name : new String[] {"glGetFloat", "glGetFloatv"}) {
            try {
                return get = gl.getMethod(name, int.class, FloatBuffer.class);
            } catch (NoSuchMethodException e) {
                // the other name
            }
        }
        throw new NoSuchMethodException("GL11.glGetFloat");
    }

    public static boolean quiet() {
        return quietTeleport;
    }

    /** `ModelRenderer.render(scale)`: while a model is read, the part (and its children) under the current matrix. */
    public static boolean part(Object part, float scale) {
        if (!capturing || captured == null) return false;
        try {
            MATRIX.clear();
            getMatrix().invoke(null, 0x0BA6, MATRIX);
            double[] m = new double[16];
            // GL's column-major to row-major.
            for (int c = 0; c < 4; c++)
                for (int r = 0; r < 4; r++) m[r * 4 + c] = MATRIX.get(c * 4 + r);
            World1710.modelPart(part, m, captured, scale, true);
        } catch (Throwable t) {
            System.err.println("[horizon] model part: " + t);
        }
        return true;
    }
}
