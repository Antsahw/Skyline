package dev.horizonlab.platform121;

import dev.horizonlab.bridge.remote.Peer;
import dev.horizonlab.bridge.remote.RemoteRuntime;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;

/**
 * Horizon's calls in the NeoForge 1.21.1 JVM (docs/java-bridge-121.md, M7): what Boot121
 * answers in the Fabric JVM, from inside the game NeoForge started. `start` and `report` give
 * the mods NeoForge loaded and what is registered, in Report121's names.
 */
final class NeoRuntime121 implements RemoteRuntime {
    @Override
    public Object[] call(Peer peer, String method, Object[] args) throws Exception {
        // Before anything of the mods' runs: one that calls OpenGL with none here would end the runtime.
        Gl121.here();
        switch (method) {
            case "ping":
                return new Object[] {"pong"};
            case "start":
            case "report":
                return new Object[] {report()};
            case "facts":
                // The mods' content for Horizon (Content121): the facts file the carry-over reads.
                return new Object[] {Content121.exportFacts((String) args[0])};
            case "standalone":
                // Tests: the mirror keeps its own blocks, no Horizon behind it.
                Mirror121.standalone = true;
                return new Object[] {"ok"};
            default:
                return mirror(method, args);
        }
    }

    private boolean hooked;
    /** How many calls are being run, one within the other. */
    private int depth;

    /** Mirror121's method of that name, as Boot121 calls it: the arguments as it takes them. */
    private Object[] mirror(String method, Object[] args) throws Exception {
        if (!hooked) {
            Mirror121.call = (question, asked) -> {
                if (!Lag121.on) return dev.horizonlab.bridge.remote.Host.call(question, asked);
                long began = System.nanoTime();
                try {
                    return dev.horizonlab.bridge.remote.Host.call(question, asked);
                } finally {
                    Lag121.spent("ask", question, began);
                }
            };
            Mirror121.aside = dev.horizonlab.bridge.remote.Host::aside;
            Mirror121.here = dev.horizonlab.bridge.remote.Host::here;
            Mirror121.event = dev.horizonlab.bridge.remote.Host::event;
            hooked = true;
        }
        for (var m : METHODS.get(Mirror121.class)) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length
                    && java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                Object[] converted = new Object[args.length];
                Class<?>[] types = m.getParameterTypes();
                for (int i = 0; i < args.length; i++) converted[i] = convert(args[i], types[i]);
                long began = Lag121.on && depth == 0 ? System.nanoTime() : 0;
                depth++;
                try {
                    return (Object[]) m.invoke(null, converted);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    var trace = new java.io.StringWriter();
                    e.getCause().printStackTrace(new java.io.PrintWriter(trace));
                    trace.toString().lines().limit(25).forEach(l -> dev.horizonlab.bridge.remote.Host.log("Mirror121." + method + ": " + l));
                    throw e.getCause() instanceof Exception x ? x : e;
                } finally {
                    depth--;
                    if (began != 0) Lag121.spent("call", method, began);
                }
            }
        }
        throw new UnsupportedOperationException("Mirror121." + method + "/" + args.length);
    }

    /** A wire value as a parameter: the wire's ints for booleans and doubles too. */
    private static Object convert(Object v, Class<?> type) {
        if (type == boolean.class) return v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
        if (type == double.class) return ((Number) v).doubleValue();
        if (type == float.class) return ((Number) v).floatValue();
        if (type == int.class) return ((Number) v).intValue();
        if (type == long.class) return ((Number) v).longValue();
        return v;
    }

    /** The loader, the mods (id -> {version, name}), the registries (Report121's sections). */
    static String report() {
        StringBuilder out = new StringBuilder("{\"minecraft\":\"1.21.1\",\"loader\":\"neoforge\",\"java\":")
                .append(quote(Runtime.version().toString())).append(",\"mods\":{");
        Map<String, String[]> mods = new TreeMap<>();
        for (var mod : net.neoforged.fml.ModList.get().getMods()) {
            mods.put(mod.getModId(), new String[] {mod.getVersion().toString(), mod.getDisplayName()});
        }
        boolean first = true;
        for (var mod : mods.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append(quote(mod.getKey())).append(":{\"version\":").append(quote(mod.getValue()[0]))
                    .append(",\"name\":").append(quote(mod.getValue()[1])).append('}');
        }
        out.append('}');
        // Blocks with their state counts, as Report121's "blocks".
        out.append(",\"blocks\":{");
        first = true;
        for (var block : BuiltInRegistries.BLOCK) {
            if (!first) out.append(',');
            first = false;
            out.append(quote(BuiltInRegistries.BLOCK.getKey(block).toString())).append(":{\"states\":")
                    .append(block.getStateDefinition().getPossibleStates().size()).append('}');
        }
        out.append('}');
        keys(out, "items", BuiltInRegistries.ITEM);
        keys(out, "entity_types", BuiltInRegistries.ENTITY_TYPE);
        keys(out, "fluids", BuiltInRegistries.FLUID);
        keys(out, "block_entity_types", BuiltInRegistries.BLOCK_ENTITY_TYPE);
        keys(out, "menus", BuiltInRegistries.MENU);
        return out.append('}').toString();
    }

    private static void keys(StringBuilder out, String name, Registry<?> registry) {
        out.append(',').append(quote(name)).append(":[");
        boolean first = true;
        for (var key : new java.util.TreeSet<>(registry.keySet().stream().map(Object::toString).toList())) {
            if (!first) out.append(',');
            first = false;
            out.append(quote(key));
        }
        out.append(']');
    }

    static String quote(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    /** A class's public methods, listed once (getMethods copies the whole list each time it is asked; every call
     *  from Horizon asked: docs/bridge-performance.md S10). */
    private static final ClassValue<java.lang.reflect.Method[]> METHODS = new ClassValue<>() {
        @Override
        protected java.lang.reflect.Method[] computeValue(Class<?> type) {
            return type.getMethods();
        }
    };
}
