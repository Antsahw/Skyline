package dev.horizonlab.platform121;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.LibFFI;

/**
 * GLFW for mods that ask it themselves rather than the game (a button that looks pressed while the
 * mouse is held on it). The headless client has no window: LWJGL refused its null handle, which took
 * the mod's screen with it. Its functions about a window answer here instead: whether a key or a
 * button is down as the player's game says, and nothing for all others.
 */
final class Glfw121 {
    private Glfw121() {}

    /** Never dereferenced: every function given it is one of ours. */
    static final long WINDOW = 1;

    /** The mouse buttons held on the player's screen now, a bit each. */
    static int buttons;

    private interface Asked extends CallbackI {
        FFICIF CIF = APIUtil.apiCreateCIF(LibFFI.FFI_DEFAULT_ABI, LibFFI.ffi_type_sint32,
                LibFFI.ffi_type_pointer, LibFFI.ffi_type_sint32);

        @Override default FFICIF getCallInterface() { return CIF; }

        @Override default void callback(long ret, long args) {
            int what = MemoryUtil.memGetInt(MemoryUtil.memGetAddress(args + org.lwjgl.system.Pointer.POINTER_SIZE));
            boolean down;
            try {
                down = down(what);
            } catch (Throwable e) {
                down = false;
            }
            APIUtil.apiClosureRet(ret, down ? 1 : 0);
        }

        boolean down(int what);
    }

    private static long nothing;

    /** A native function that does nothing and gives 0, whatever it is given. */
    static synchronized long nothing() {
        if (nothing == 0) nothing = ((Asked) b -> false).address();
        return nothing;
    }

    private static boolean done;

    /** Gives `window` its handle, and GLFW its answers, before any mod has asked. */
    static synchronized void answer(com.mojang.blaze3d.platform.Window window) {
        try {
            if (!done) {
                done = true;
                long key = ((Asked) Screens121::keyDown).address();
                long button = ((Asked) b -> b >= 0 && b < 31 && (buttons & 1 << b) != 0).address();
                long nothing = nothing();
                var ofWindow = new java.util.HashSet<String>();
                for (var method : GLFW.class.getDeclaredMethods()) {
                    var takes = method.getParameterTypes();
                    if (takes.length == 0 || takes[0] != long.class) continue;
                    String name = method.getName();
                    ofWindow.add(name.substring(name.startsWith("nglfw") ? 5 : name.startsWith("glfw") ? 4 : 0));
                }
                for (Field f : GLFW.Functions.class.getDeclaredFields()) {
                    if (f.getType() != long.class || !Modifier.isStatic(f.getModifiers()) || !ofWindow.contains(f.getName())) continue;
                    long to = switch (f.getName()) {
                        case "GetKey" -> key;
                        case "GetMouseButton" -> button;
                        default -> nothing;
                    };
                    Mirror121.unsafe().putLong(Mirror121.unsafe().staticFieldBase(f), Mirror121.unsafe().staticFieldOffset(f), to);
                }
            }
            for (Field f : com.mojang.blaze3d.platform.Window.class.getDeclaredFields()) {
                if (f.getType() != long.class || Modifier.isStatic(f.getModifiers())) continue;
                Mirror121.unsafe().putLong(window, Mirror121.unsafe().objectFieldOffset(f), WINDOW);
                break;
            }
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Glfw121: GLFW has no answers for the mods: " + e);
        }
    }
}
