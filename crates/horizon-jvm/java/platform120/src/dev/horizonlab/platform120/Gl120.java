package dev.horizonlab.platform120;

import java.lang.reflect.Modifier;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.Set;
import java.util.function.IntFunction;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.FunctionProvider;

/**
 * OpenGL for mods that call it themselves as they draw (AppleSkin turns blending on): there is no
 * context here, and LWJGL ends the whole JVM at such a call. Every function of it does nothing
 * instead and gives 0, on the threads the mods' code runs on; no version or extension is said to be
 * there, so a mod that asks first keeps to what it does without.
 */
public final class Gl120 {
    private Gl120() {}

    private static final ThreadLocal<Boolean> HERE = new ThreadLocal<>();
    private static GLCapabilities nothing;
    private static boolean failed;

    /** Whether this thread may draw: the one the game's own drawing runs on here. */
    public static boolean drawsHere() {
        return HERE.get() != null && !failed;
    }

    /** This thread may call OpenGL from here on. */
    static void here() {
        if (HERE.get() != null || failed) return;
        HERE.set(true);
        try {
            try {
                // A real context (the loader's own window's): its own.
                if (GL.getCapabilities() != null) return;
            } catch (IllegalStateException none) {
                // As expected.
            }
            GL.setCapabilities(nothing());
            whole();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            failed = true;
            System.out.println("Gl120: a mod that calls OpenGL itself can't be answered: " + e);
        }
    }

    /** Of a JNI function table: the reserved entries before the functions, and more than any Java so far has. */
    private static final int RESERVED = 4, FUNCTIONS = 240;

    /**
     * LWJGL gives a thread with capabilities a copy of Java's own table of JNI functions, as long as the
     * newest Java it knew had: on a later one the last functions were missing, and native code that
     * called one ended the JVM (a debugger's did). The whole table, with what LWJGL put in its own.
     */
    private static void whole() throws ReflectiveOperationException {
        var util = org.lwjgl.system.ThreadLocalUtil.class;
        var own = util.getDeclaredField("JNI_NATIVE_INTERFACE");
        own.setAccessible(true);
        long java = own.getLong(null);
        var find = util.getDeclaredMethod("getThreadJNIEnv");
        find.setAccessible(true);
        long env = (long) find.invoke(null), copy = org.lwjgl.system.MemoryUtil.memGetAddress(env);
        if (copy == java) return;
        int size = org.lwjgl.system.Pointer.POINTER_SIZE;
        // Kept as long as the thread: never freed.
        long table = org.lwjgl.system.MemoryUtil.nmemAllocChecked((long) (RESERVED + FUNCTIONS) * size);
        for (int i = 0; i < RESERVED + FUNCTIONS; i++) {
            org.lwjgl.system.MemoryUtil.memPutAddress(table + (long) i * size,
                    org.lwjgl.system.MemoryUtil.memGetAddress((i < RESERVED ? copy : java) + (long) i * size));
        }
        org.lwjgl.system.MemoryUtil.memPutAddress(env, table);
    }

    private static synchronized GLCapabilities nothing() throws ReflectiveOperationException {
        if (nothing != null) return nothing;
        long stub = Glfw120.nothing();
        FunctionProvider all = name -> stub;
        Set<String> every = new AbstractSet<>() {
            @Override public boolean contains(Object o) { return true; }
            @Override public Iterator<String> iterator() { return Collections.emptyIterator(); }
            @Override public int size() { return 0; }
        };
        var how = GLCapabilities.class.getDeclaredConstructor(FunctionProvider.class, Set.class, boolean.class, IntFunction.class);
        how.setAccessible(true);
        IntFunction<PointerBuffer> buffer = org.lwjgl.BufferUtils::createPointerBuffer;
        var made = how.newInstance(all, every, false, buffer);
        for (var f : GLCapabilities.class.getDeclaredFields()) {
            if (f.getType() != boolean.class || Modifier.isStatic(f.getModifiers())) continue;
            Allocate.unsafe().putBoolean(made, Allocate.unsafe().objectFieldOffset(f), false);
        }
        return nothing = made;
    }
}
