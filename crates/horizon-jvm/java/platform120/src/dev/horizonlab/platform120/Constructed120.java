package dev.horizonlab.platform120;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/**
 * What mods add at the end of a constructor, for an object the mirror makes without it
 * (Mirror120's server and levels): Lithium caches a level's height there, other mods set up
 * per-level state. For each class from the top down, the mixins merged into it (their handlers'
 * {@code @MixinMerged}) are read from their mods' jars,
 * and their {@code @Inject(method = "<init>", at = @At("RETURN" | "TAIL"))} handlers, merged into
 * the class, are called. A handler's parameters are the constructor's: each gets a value of its
 * type from {@code arguments} (what the constructor would have been given), else from the
 * object's own fields, else null (zero). A failing handler is logged and the rest go on.
 * (The 26.3 bridge's HorizonHooks.constructed, smaller: no wrapped calls. The fields mixins add with a value are made first: {@link FieldInits120}.)
 */
final class Constructed120 {
    private Constructed120() {}

    static void run(Object self, Object... arguments) {
        List<Class<?>> chain = new ArrayList<>();
        for (Class<?> c = self.getClass(); c != null && c != Object.class; c = c.getSuperclass()) chain.add(0, c);
        for (Class<?> owner : chain) {
            // The mixins merged into the class, from their handlers' @MixinMerged.
            java.util.Set<String> mixins = new java.util.LinkedHashSet<>();
            for (Method m : owner.getDeclaredMethods()) {
                MixinMerged merged = m.getAnnotation(MixinMerged.class);
                if (merged != null) mixins.add(merged.mixin());
            }
            for (String mixin : mixins) {
                ClassNode node = read(owner.getClassLoader(), mixin);
                if (node == null) continue;
                FieldInits120.run(owner, self, node);
                for (MethodNode m : node.methods) {
                    if (!endOfConstructor(m)) continue;
                    Method handler = merged(owner, m, mixin);
                    if (handler == null) continue;
                    call(owner, self, handler, arguments, mixin);
                }
            }
        }
    }

    /** A mixin's class as its mod's jar has it as written. */
    private static ClassNode read(ClassLoader loader, String mixin) {
        try (var in = loader.getResourceAsStream(mixin.replace('.', '/') + ".class")) {
            if (in == null) return null;
            ClassNode node = new ClassNode();
            new org.objectweb.asm.ClassReader(in.readAllBytes()).accept(node,
                    org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return node;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /** An @Inject into a constructor at its end (RETURN or TAIL). */
    private static boolean endOfConstructor(MethodNode m) {
        return inConstructor(m, java.util.Set.of("RETURN", "TAIL"));
    }

    /**
     * A packet the client's listener would have been sent, for what mods attached to its handler (EMI starts on the recipes
     * and the tags a server sends as one joins): vanilla's own part is done already. Known by the packet they take, as a
     * mixin's own names for the handlers are its build's.
     */
    static void heard(Object listener, Object packet) {
        for (Class<?> c = listener.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String handles = null;
            var mixins = new java.util.LinkedHashSet<String>();
            for (Method m : c.getDeclaredMethods()) {
                MixinMerged merged = m.getAnnotation(MixinMerged.class);
                Class<?>[] takes = m.getParameterTypes();
                if (merged != null) {
                    if (!merged.mixin().startsWith("dev.horizonlab.")) mixins.add(merged.mixin());
                } else if (takes.length == 1 && takes[0] == packet.getClass()) {
                    handles = m.getName();
                }
            }
            if (handles == null) continue;
            // In the order the method has their places: its head, somewhere in it, its end (REI starts its reload at one and
            // ends it at the other).
            var found = new java.util.TreeMap<Integer, List<Object[]>>();
            for (String mixin : mixins) {
                ClassNode node = read(c.getClassLoader(), mixin);
                if (node == null) continue;
                for (MethodNode m : node.methods) {
                    if (!injectsInto(m, mixin, handles)) continue;
                    Method handler = merged(c, m, mixin);
                    if (handler == null || Modifier.isStatic(handler.getModifiers())) continue;
                    boolean known = true;
                    for (var takes : handler.getParameterTypes()) known &= takes == packet.getClass() || takes == CallbackInfo.class;
                    if (known) found.computeIfAbsent(place(m), at -> new ArrayList<>()).add(new Object[] {handler, mixin});
                }
            }
            if (System.getenv("HORIZON_SCREEN_DUMP") != null) {
                System.out.println("Constructed120: " + packet.getClass().getSimpleName() + " heard by "
                        + found.values().stream().flatMap(List::stream).map(e -> String.valueOf(e[1])).toList() + " of " + mixins.size());
            }
            for (var here : found.values()) {
                for (Object[] each : here) call(c, listener, (Method) each[0], new Object[] {packet}, (String) each[1]);
            }
        }
    }

    /** Where in its method an injection is: 0 the head, 2 the end, 1 between. */
    private static int place(MethodNode m) {
        for (AnnotationNode a : annotations(m)) {
            if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(a.desc)) continue;
            Object at = get(a, "at");
            for (Object one : at instanceof List<?> l ? l : List.of(at)) {
                if (!(one instanceof AnnotationNode point)) continue;
                String value = String.valueOf(get(point, "value"));
                return value.equals("HEAD") ? 0 : value.equals("RETURN") || value.equals("TAIL") ? 2 : 1;
            }
        }
        return 1;
    }

    private record Around(Method handler, boolean after, String mixin) {}

    private static final java.util.Map<String, List<Around>> AROUND = new java.util.HashMap<>();

    /**
     * What mods put before and after the call of `called` somewhere in `owner`, for a call the bridge makes itself
     * (Architectury around the game renderer's drawing of a screen: REI is drawn there). A handler's parameters are the
     * method's and the locals there: each gets the next of `arguments` of its type. True when one of them cancelled.
     */
    static synchronized boolean around(Object owner, Method called, boolean after, Object... arguments) {
        var type = owner.getClass();
        var all = AROUND.computeIfAbsent(type.getName() + " " + called, k -> {
            var found = new ArrayList<Around>();
            var mixins = new java.util.LinkedHashSet<String>();
            for (Method m : type.getDeclaredMethods()) {
                MixinMerged merged = m.getAnnotation(MixinMerged.class);
                if (merged != null && !merged.mixin().startsWith("dev.horizonlab.") && !merged.mixin().startsWith("net.fabricmc.")) mixins.add(merged.mixin());
            }
            for (String mixin : mixins) {
                ClassNode node = read(type.getClassLoader(), mixin);
                if (node == null) continue;
                for (MethodNode m : node.methods) {
                    for (AnnotationNode a : annotations(m)) {
                        if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(a.desc)) continue;
                        Object at = get(a, "at");
                        for (Object one : at instanceof List<?> l ? l : List.of(at)) {
                            if (!(one instanceof AnnotationNode point) || !"INVOKE".equals(get(point, "value")) || get(point, "target") == null) continue;
                            String real = mapped(mixin, String.valueOf(get(point, "target")));
                            int open = real.indexOf('(');
                            String name = open < 0 ? real : real.substring(0, open);
                            name = name.substring(Math.max(name.lastIndexOf(';'), name.lastIndexOf('.')) + 1);
                            Method handler = name.equals(called.getName()) ? merged(type, m, mixin) : null;
                            if (handler != null) found.add(new Around(handler, "AFTER".equals(String.valueOf(get(point, "shift"))), mixin));
                        }
                    }
                }
            }
            if (System.getenv("HORIZON_SCREEN_DUMP") != null) System.out.println("Constructed120: around " + called.getName() + " in " + type.getSimpleName() + ": " + found + " of " + mixins);
            return found;
        });
        boolean cancelled = false;
        for (var each : all) {
            if (each.after != after) continue;
            var takes = each.handler.getParameterTypes();
            var values = new Object[takes.length];
            var left = new ArrayList<Object>(List.of(arguments));
            CallbackInfo info = null;
            for (int i = 0; i < takes.length; i++) {
                if (CallbackInfo.class.isAssignableFrom(takes[i])) {
                    values[i] = info = new CallbackInfo(called.getName(), true);
                    continue;
                }
                var boxed = java.lang.invoke.MethodType.methodType(takes[i]).wrap().returnType();
                for (int j = 0; j < left.size() && values[i] == null; j++) if (boxed.isInstance(left.get(j))) values[i] = left.remove(j);
                if (values[i] == null && takes[i].isPrimitive()) values[i] = zero(takes[i]);
            }
            try {
                each.handler.setAccessible(true);
                each.handler.invoke(Modifier.isStatic(each.handler.getModifiers()) ? null : owner, values);
                cancelled |= info != null && info.isCancelled();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                if (SAID.add(each.mixin + each.handler.getName())) {
                    System.out.println("Constructed120: " + each.mixin + " failed around " + called.getName() + ": " + (e.getCause() == null ? e : e.getCause()));
                }
            }
        }
        return cancelled;
    }

    private static final java.util.Set<String> SAID = new java.util.HashSet<>();

    /** An @Inject into the method `name` has here: a mixin's own name for it is its build's, which its reference map has here. */
    private static boolean injectsInto(MethodNode m, String mixin, String name) {
        for (AnnotationNode a : annotations(m)) {
            if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(a.desc) || !(get(a, "method") instanceof List<?> targets)) continue;
            for (Object target : targets) {
                String real = mapped(mixin, String.valueOf(target));
                int owner = real.indexOf(';'), open = real.indexOf('(');
                if (owner >= 0 && (open < 0 || owner < open)) real = real.substring(owner + 1);
                open = real.indexOf('(');
                if ((open < 0 ? real : real.substring(0, open)).equals(name)) return true;
            }
        }
        return false;
    }

    /** `reference` as the reference map of the mixin's config has it. */
    private static String mapped(String mixin, String reference) {
        try {
            var type = Class.forName("org.spongepowered.asm.mixin.transformer.Config");
            var all = type.getDeclaredField("allConfigs");
            all.setAccessible(true);
            for (Object config : ((java.util.Map<?, ?>) all.get(null)).values()) {
                var its = type.getDeclaredMethod("getConfig");
                its.setAccessible(true);
                Object made = its.invoke(config);
                if (made == null || !mixin.startsWith(((org.spongepowered.asm.mixin.extensibility.IMixinConfig) made).getMixinPackage())) continue;
                var mapper = made.getClass().getDeclaredMethod("getReferenceMapper");
                mapper.setAccessible(true);
                try {
                    if (mapper.invoke(made) instanceof org.spongepowered.asm.mixin.refmap.IReferenceMapper map) {
                        String real = map.remap(mixin.replace('.', '/'), reference);
                        if (real != null && !real.equals(reference)) return real;
                    }
                } catch (java.lang.reflect.InvocationTargetException none) {
                    // (A config with no reference map: another of the same mod's may have it.)
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Its own name, then.
            if (System.getenv("HORIZON_SCREEN_DUMP") != null && SAID.add("mapped " + e.getClass())) System.out.println("Constructed120: " + mixin + "'s names can't be read: " + e);
        }
        return reference;
    }

    private static boolean begun;

    /**
     * What mods do in the middle of the client's constructor, which never runs here: once every mod's client half has
     * started and before the client's resources load (Fusion closes its list of model types there, and reads no model
     * until it has). Only what asks for nothing the constructor has.
     */
    static synchronized void clientBegins(net.minecraft.client.Minecraft client) {
        if (begun) return;
        begun = true;
        var owner = net.minecraft.client.Minecraft.class;
        java.util.Set<String> mixins = new java.util.LinkedHashSet<>();
        for (Method m : owner.getDeclaredMethods()) {
            MixinMerged merged = m.getAnnotation(MixinMerged.class);
            if (merged != null && !merged.mixin().startsWith("dev.horizonlab.") && !merged.mixin().startsWith("net.fabricmc.")) mixins.add(merged.mixin());
        }
        for (String mixin : mixins) {
            ClassNode node = read(owner.getClassLoader(), mixin);
            if (node == null) continue;
            for (MethodNode m : node.methods) {
                if (!m.desc.endsWith("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V")
                        || !inConstructor(m, java.util.Set.of("INVOKE"))) continue;
                Method handler = merged(owner, m, mixin);
                if (handler == null) continue;
                // (With the options the game was started with: the folders, which SpectreLib reads its configs from.)
                boolean options = handler.getParameterCount() == 2
                        && handler.getParameterTypes()[0] == net.minecraft.client.main.GameConfig.class;
                if (options || handler.getParameterCount() == 1) call(owner, client, handler, options ? new Object[] {started(client)} : new Object[0], mixin);
            }
        }
    }

    /** What a launcher would have started the client with. */
    private static net.minecraft.client.main.GameConfig started(net.minecraft.client.Minecraft client) {
        var folder = client.gameDirectory;
        return new net.minecraft.client.main.GameConfig(
                new net.minecraft.client.main.GameConfig.UserData(client.getUser(), new com.mojang.authlib.properties.PropertyMap(),
                        new com.mojang.authlib.properties.PropertyMap(), java.net.Proxy.NO_PROXY),
                new com.mojang.blaze3d.platform.DisplayData(854, 480, java.util.OptionalInt.empty(), java.util.OptionalInt.empty(), false),
                new net.minecraft.client.main.GameConfig.FolderData(folder, new java.io.File(folder, "resourcepacks"), new java.io.File(folder, "assets"), null),
                new net.minecraft.client.main.GameConfig.GameData(false, "1.20.1", "release", true, true),
                new net.minecraft.client.main.GameConfig.QuickPlayData(null, null, null, null));
    }

    private static boolean inConstructor(MethodNode m, java.util.Set<String> places) {
        for (AnnotationNode a : annotations(m)) {
            if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(a.desc)) continue;
            Object methods = get(a, "method");
            boolean constructor = methods instanceof List<?> l && l.stream().anyMatch(s -> String.valueOf(s).startsWith("<init>"));
            if (!constructor) continue;
            Object at = get(a, "at");
            List<?> ats = at instanceof List<?> l ? l : List.of(at);
            for (Object one : ats) {
                if (one instanceof AnnotationNode point) {
                    Object value = get(point, "value");
                    if (places.contains(String.valueOf(value))) return true;
                }
            }
        }
        return false;
    }

    private static List<AnnotationNode> annotations(MethodNode m) {
        List<AnnotationNode> all = new ArrayList<>();
        if (m.visibleAnnotations != null) all.addAll(m.visibleAnnotations);
        if (m.invisibleAnnotations != null) all.addAll(m.invisibleAnnotations);
        return all;
    }

    private static Object get(AnnotationNode a, String key) {
        if (a.values == null) return null;
        for (int i = 0; i + 1 < a.values.size(); i += 2) {
            if (key.equals(a.values.get(i))) {
                Object v = a.values.get(i + 1);
                // An enum value: [descriptor, name].
                if (v instanceof String[] e && e.length == 2) return e[1];
                return v;
            }
        }
        return null;
    }

    /** The handler as merged into the target: `handler$<id>$<mod>$<name>`, same descriptor. */
    private static Method merged(Class<?> owner, MethodNode m, String mixin) {
        for (Method candidate : owner.getDeclaredMethods()) {
            MixinMerged merged = candidate.getAnnotation(MixinMerged.class);
            if (merged == null || !merged.mixin().equals(mixin)) continue;
            String name = candidate.getName();
            if (!(name.equals(m.name) || name.endsWith("$" + m.name) || shortened(name, m.name))) continue;
            if (!Type.getMethodDescriptor(candidate).equals(m.desc)) continue;
            return candidate;
        }
        return null;
    }

    /** `handler$<id>$<mod>$<name>` where Mixin left the mod's id off the front of the name it had (`<mod>_<name>`). */
    private static boolean shortened(String merged, String name) {
        String[] parts = merged.split("\\$", 4);
        return parts.length == 4 && name.length() == parts[2].length() + 1 + parts[3].length()
                && name.startsWith(parts[2]) && name.endsWith(parts[3]);
    }

    private static void call(Class<?> owner, Object self, Method handler, Object[] arguments, String mixin) {
        Class<?>[] params = handler.getParameterTypes();
        Object[] values = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            Class<?> type = params[i];
            if (CallbackInfo.class.isAssignableFrom(type)) {
                values[i] = new CallbackInfo("<init>", false);
                continue;
            }
            Object value = of(type, arguments);
            if (value == null) value = field(self, type);
            if (value == null && type.isPrimitive()) value = zero(type);
            values[i] = value;
        }
        try {
            handler.setAccessible(true);
            handler.invoke(Modifier.isStatic(handler.getModifiers()) ? null : self, values);
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : t;
            Mirror120.log("a mod failed at the end of " + owner.getSimpleName() + "'s constructor (" + mixin + "): " + cause);
        }
    }

    private static Object of(Class<?> type, Object[] values) {
        for (Object v : values) {
            if (v == null) continue;
            if (type.isInstance(v) || (type.isPrimitive() && box(type).isInstance(v))) return v;
        }
        return null;
    }

    private static Object field(Object self, Class<?> type) {
        if (type.isPrimitive() || type == Object.class) return null;
        for (Class<?> c = self.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !type.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(self);
                    if (v != null) return v;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // not reachable: try the next
                }
            }
        }
        return null;
    }

    private static Class<?> box(Class<?> type) {
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }

    private static Object zero(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        if (type == char.class) return (char) 0;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        return 0;
    }
}
