package dev.horizonlab.platform121;

import org.lwjgl.glfw.GLFW;

/** Whether the machine has no display to make a (hidden) window on: Linux with neither X nor Wayland, as a server's. */
public final class NoDisplay121 {
    private NoDisplay121() {}

    public static final boolean NO_DISPLAY = System.getenv("HORIZON_REMOTE_CONNECT") != null
            && System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("linux")
            && empty("DISPLAY") && empty("WAYLAND_DISPLAY");

    private static boolean empty(String name) {
        String value = System.getenv(name);
        return value == null || value.isEmpty();
    }

    /** The hints of a window nobody sees, before it is made. */
    public static void hints() {
        if (System.getenv("HORIZON_REMOTE_CONNECT") == null) return;
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        if (NO_DISPLAY) GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_EGL_CONTEXT_API);
    }
}
