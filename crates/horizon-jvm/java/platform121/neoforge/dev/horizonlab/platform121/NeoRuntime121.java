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
        switch (method) {
            case "ping":
                return new Object[] {"pong"};
            case "start":
            case "report":
                return new Object[] {report()};
            default:
                throw new UnsupportedOperationException(method);
        }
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
}
