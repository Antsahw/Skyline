package dev.horizonlab.platform121;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.RetryOptions;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;

/**
 * The game tests mods bring (Fabric API's own `-testmod`, NeoForge's), run in the standalone mirror:
 * what a mod may expect of the game's code, asked of the world the bridge gives it. One line each,
 * `PASS name` or `FAIL name: why`.
 */
final class GameTests121 {
    private GameTests121() {}

    /** Each test's own place, this far from the last one's. */
    private static final int APART = 64, HEIGHT = 80;

    static String[] run(String only) {
        ServerLevel level = Mirror121.level("minecraft:overworld");
        List<String> out = new ArrayList<>();
        int at = 0;
        for (TestFunction test : Loader121.get().gameTests()) {
            if (!only.isEmpty() && !test.testName().contains(only)) continue;
            String said;
            try {
                said = one(level, test, new BlockPos(at++ * APART, HEIGHT, 0));
            } catch (Throwable e) {
                if (e instanceof OutOfMemoryError fatal) throw fatal;
                said = why(e);
            }
            out.add(said == null ? "PASS " + test.testName() : "FAIL " + test.testName() + ": " + said);
        }
        return out.toArray(new String[0]);
    }

    /** Null when it passes, else why not. */
    private static String one(ServerLevel level, TestFunction test, BlockPos pos) throws ReflectiveOperationException {
        var info = new GameTestInfo(test, Rotation.NONE, level, RetryOptions.noRetries());
        for (var method : GameTestInfo.class.getDeclaredMethods()) {
            // setStructureBlockPos: the one that takes a position.
            if (method.getParameterCount() == 1 && method.getParameterTypes()[0] == BlockPos.class && method.getReturnType() == void.class) {
                method.setAccessible(true);
                method.invoke(info, pos);
            }
        }
        info.prepareTestStructure();
        info.placeStructure();
        info.startExecution(1);
        for (int tick = 0; tick < info.getTimeoutTicks() + 20 && !info.isDone(); tick++) {
            Mirror121.standaloneTick(level);
            info.tick(null);
        }
        if (info.hasSucceeded()) return null;
        return info.getError() == null ? "never ended" : why(info.getError());
    }

    private static String why(Throwable e) {
        while (e instanceof InvocationTargetException || e.getClass() == RuntimeException.class && e.getCause() != null) {
            if (e.getCause() == null) break;
            e = e.getCause();
        }
        var said = new StringBuilder(String.valueOf(e).replace('\n', ' '));
        int shown = 0;
        for (var frame : e.getStackTrace()) {
            String name = frame.getClassName();
            if (name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("net.minecraft.gametest.")) continue;
            said.append(" < ").append(name.substring(name.lastIndexOf('.') + 1)).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            if (++shown == 6) break;
        }
        return said.toString();
    }

    /** The tests a class has: its annotated methods, and those its generators make. */
    @SuppressWarnings("unchecked")
    static List<TestFunction> of(Object suite, String prefix, How how) {
        List<TestFunction> all = new ArrayList<>();
        for (var method : suite.getClass().getMethods()) {
            var test = method.getAnnotation(GameTest.class);
            String name = prefix + suite.getClass().getSimpleName() + "." + method.getName();
            if (test != null) {
                // Unnamed, its structure is called as the test is (GameTestRegistry).
                String place = !test.template().isEmpty() ? test.template()
                        : (suite.getClass().getSimpleName() + "." + method.getName()).toLowerCase(java.util.Locale.ROOT);
                all.add(new TestFunction(test.batch(), name, place, Rotation.NONE, test.timeoutTicks(), test.setupTicks(),
                        test.required(), helper -> {
                            try {
                                how.invoke(suite, method, helper);
                            } catch (InvocationTargetException e) {
                                if (e.getCause() instanceof RuntimeException own) throw own;
                                if (e.getCause() instanceof Error own) throw own;
                                throw new RuntimeException(e.getCause());
                            } catch (ReflectiveOperationException e) {
                                throw new RuntimeException(e);
                            }
                        }));
            } else if (method.isAnnotationPresent(GameTestGenerator.class)) {
                try {
                    all.addAll((java.util.Collection<TestFunction>) method.invoke(suite));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    all.add(new TestFunction("", name, "", 1, 0, true, helper -> {
                        throw new RuntimeException(e);
                    }));
                }
            }
        }
        return all;
    }

    /** How a loader calls a test's method. */
    interface How {
        void invoke(Object suite, java.lang.reflect.Method method, GameTestHelper helper) throws ReflectiveOperationException;
    }
}
