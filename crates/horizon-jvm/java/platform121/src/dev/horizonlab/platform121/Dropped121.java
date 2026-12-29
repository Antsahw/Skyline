package dev.horizonlab.platform121;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the mods' code sent or did that went nowhere: a packet nobody takes, a change of the world the
 * client half has no say in, a thing that threw. Counted by what it was and why, and written to
 * `logs/skyline-dropped-*.txt` in the game's folder, so what is missing can be read rather than
 * guessed (tools/java_bridge/dropped.py). A kind that is as it should be is noted too, as EXPECTED.
 */
public final class Dropped121 {
    private Dropped121() {}

    /** LOST: a mod meant it to arrive. FAILED: it threw. EXPECTED: Horizon does it itself. */
    public enum Kind { LOST, FAILED, EXPECTED }

    private static final class Seen {
        final java.util.concurrent.atomic.AtomicLong times = new java.util.concurrent.atomic.AtomicLong();
        final String by;

        Seen(String by) {
            this.by = by;
        }
    }

    private static final Map<String, Seen> ALL = new ConcurrentHashMap<>();
    /** More kinds than anyone reads: a mod that makes up names must not fill the memory. */
    private static final int MOST = 2000;
    private static volatile boolean news;
    private static boolean listening;
    private static long written = System.nanoTime();

    /** `what` went nowhere, as `why` says. Cheap after the first time: name kinds, not single things. */
    public static void note(Kind kind, String what, String why) {
        String key = kind + "\t" + what + "\t" + why;
        Seen seen = ALL.get(key);
        if (seen == null) {
            if (ALL.size() >= MOST) return;
            seen = ALL.computeIfAbsent(key, k -> new Seen(caller()));
            if (kind == Kind.LOST) System.out.println("Skyline dropped: " + what + ": " + why + " (by " + seen.by + ")");
        }
        seen.times.incrementAndGet();
        news = true;
    }

    /** The first code of a mod on the way here: whose it was. */
    private static String caller() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> {
                    String name = f.getClassName();
                    return !(name.startsWith("dev.horizonlab.") || name.startsWith("net.minecraft.") || name.startsWith("com.mojang.")
                            || name.startsWith("net.fabricmc.") || name.startsWith("net.minecraftforge.") || name.startsWith("net.neoforged.")
                            || name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.") || name.startsWith("cpw.")
                            || name.startsWith("org.lwjgl."));
                })
                .findFirst().map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber()).orElse("no mod's code"));
    }

    /** Written now and then, when there is something new. */
    static void tick() {
        if (!listening) {
            listening = true;
            listen();
        }
        if (!news || System.nanoTime() - written < 5_000_000_000L) return;
        write();
    }

    static synchronized void write() {
        written = System.nanoTime();
        news = false;
        var out = new StringBuilder("# kind\ttimes\twhat\twhy\tby\n");
        ALL.entrySet().stream()
                .sorted(java.util.Comparator.comparing((Map.Entry<String, Seen> e) -> Kind.valueOf(e.getKey().substring(0, e.getKey().indexOf('\t'))))
                        .thenComparing(e -> -e.getValue().times.get()))
                .forEach(e -> {
                    String key = e.getKey().replace('\n', ' ');
                    int at = key.indexOf('\t');
                    out.append(key, 0, at).append('\t').append(e.getValue().times.get()).append(key, at, key.length())
                            .append('\t').append(e.getValue().by).append('\n');
                });
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            Files.writeString(file, out);
        } catch (IOException | RuntimeException e) {
            // A report that can't be written stops nothing.
        }
    }

    /** The game's own logs folder: the runtime runs in `<game>/.horizon-cache/java-.../game`. */
    private static Path file() {
        Path here = Path.of("").toAbsolutePath(), game = here;
        for (Path p = here; p != null; p = p.getParent()) {
            if (p.getFileName() != null && p.getFileName().toString().equals(".horizon-cache") && p.getParent() != null) game = p.getParent();
        }
        String loader = Loader121.get().getClass().getSimpleName().startsWith("Fabric") ? "fabric" : "neoforge";
        return game.resolve("logs").resolve("skyline-dropped-121-" + loader + ".txt");
    }

    /** The bridge's own words of something that failed, wherever they are printed: counted with the rest. */
    static void listen() {
        System.setOut(heard(System.out));
        System.setErr(heard(System.err));
        Runtime.getRuntime().addShutdownHook(new Thread(Dropped121::write, "Skyline's report"));
    }

    private static final java.util.regex.Pattern OURS = java.util.regex.Pattern.compile(
            "^(?:\\[[^\\]]*\\]:? ?)*([A-Z][A-Za-z]*121): (.*(?:failed|couldn't|didn't|can't|left out|not shown|refused|no receiver|wasn't).*)$");

    private static java.io.PrintStream heard(java.io.PrintStream to) {
        return new java.io.PrintStream(to, true) {
            @Override public void println(String line) {
                super.println(line);
                hear(line);
            }

            @Override public void println(Object line) {
                super.println(line);
                hear(String.valueOf(line));
            }
        };
    }

    /** Said to have failed, with what it threw on the next line. */
    private static final ThreadLocal<String> UNFINISHED = new ThreadLocal<>();

    private static void hear(String line) {
        if (line == null || line.length() > 2000) return;
        String before = UNFINISHED.get();
        if (before != null) {
            UNFINISHED.remove();
            int at = before.indexOf('\t');
            note(Kind.FAILED, before.substring(0, at), kind(before.substring(at + 1) + " " + line));
            return;
        }
        var ours = OURS.matcher(line);
        if (!ours.matches()) return;
        if (line.endsWith(":")) UNFINISHED.set(ours.group(1) + '\t' + ours.group(2));
        else note(Kind.FAILED, ours.group(1), kind(ours.group(2)));
    }

    /** Without its numbers: one kind for every place it happens at. */
    private static String kind(String said) {
        return said.replaceAll("-?\\d+(?:\\.\\d+)?", "#");
    }
}
