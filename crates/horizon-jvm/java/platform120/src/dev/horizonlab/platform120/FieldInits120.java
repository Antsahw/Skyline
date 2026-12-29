package dev.horizonlab.platform120;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The fields a mod's mixin adds to a class with a value ({@code private final Sandstorm data = new Sandstorm();}): Mixin
 * puts the making of them into the target's constructor, which an object the mirror makes doesn't run. The mixin's own
 * constructor is followed step by step here: calls, fields and constants; an initializer with anything else in it (a
 * lambda, a condition) is left out and its field stays empty.
 */
final class FieldInits120 {
    private FieldInits120() {}

    /** A {@code new T} whose constructor hasn't been called yet. */
    private static final class Made {
        final Class<?> type;
        Object value;

        Made(Class<?> type) {
            this.type = type;
        }
    }

    private static final class Unknown extends RuntimeException {
        Unknown(String what) {
            super(what, null, false, false);
        }
    }

    static void run(Class<?> owner, Object self, ClassNode mixin) {
        for (var method : mixin.methods) {
            if (!method.name.equals("<init>")) continue;
            var stack = new ArrayDeque<Object[]>();
            boolean begun = false, lost = false;
            for (AbstractInsnNode step = method.instructions.getFirst(); step != null; step = step.getNext()) {
                if (step.getOpcode() < 0) continue;
                if (!begun) {
                    // What the superclass is given is none of a field's.
                    begun = step instanceof MethodInsnNode call && call.name.equals("<init>") && call.owner.equals(mixin.superName);
                    continue;
                }
                boolean ends = step instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTFIELD && put.owner.equals(mixin.name);
                if (lost) {
                    if (ends) {
                        lost = false;
                        stack.clear();
                    }
                    continue;
                }
                try {
                    follow(owner, self, mixin, step, stack);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    lost = !ends;
                    stack.clear();
                    if (e instanceof Unknown) continue;
                    var why = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
                    System.err.println("Mirror120: a field " + mixin.name.replace('/', '.') + " adds to " + owner.getSimpleName() + " wasn't made: " + why);
                }
            }
            return;
        }
    }

    private static void follow(Class<?> owner, Object self, ClassNode mixin, AbstractInsnNode step, ArrayDeque<Object[]> stack)
            throws ReflectiveOperationException {
        var loader = owner.getClassLoader();
        int op = step.getOpcode();
        if (step instanceof VarInsnNode local && op == Opcodes.ALOAD && local.var == 0) push(stack, self);
        else if (step instanceof TypeInsnNode type && op == Opcodes.NEW) push(stack, new Made(named(type.desc, loader)));
        else if (op == Opcodes.CHECKCAST || op == Opcodes.RETURN || op == Opcodes.NOP) return;
        else if (op == Opcodes.DUP) stack.push(stack.element());
        else if (op == Opcodes.POP) stack.pop();
        else if (op == Opcodes.ACONST_NULL) push(stack, null);
        else if (step instanceof InsnNode && op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) push(stack, op - Opcodes.ICONST_0);
        else if (op == Opcodes.LCONST_0 || op == Opcodes.LCONST_1) push(stack, (long) (op - Opcodes.LCONST_0));
        else if (op >= Opcodes.FCONST_0 && op <= Opcodes.FCONST_2) push(stack, (float) (op - Opcodes.FCONST_0));
        else if (op == Opcodes.DCONST_0 || op == Opcodes.DCONST_1) push(stack, (double) (op - Opcodes.DCONST_0));
        else if (step instanceof IntInsnNode number && (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH)) push(stack, number.operand);
        else if (step instanceof LdcInsnNode constant) push(stack, constant.cst instanceof Type t ? type(t, loader) : constant.cst);
        else if (step instanceof TypeInsnNode type && op == Opcodes.ANEWARRAY) push(stack, Array.newInstance(named(type.desc, loader), (int) pop(stack)));
        else if (step instanceof FieldInsnNode at) {
            Class<?> holder = at.owner.equals(mixin.name) ? owner : named(at.owner, loader);
            if (op == Opcodes.PUTFIELD) {
                Object value = pop(stack);
                Object on = pop(stack);
                if (on != self || !at.owner.equals(mixin.name)) throw new Unknown(at.name);
                Field field;
                try {
                    field = owner.getDeclaredField(at.name);
                } catch (NoSuchFieldException e) {
                    // Renamed as another mod's has the name.
                    return;
                }
                field.setAccessible(true);
                Object now = field.get(self);
                boolean empty = now == null || Boolean.FALSE.equals(now) || now instanceof Number n && n.doubleValue() == 0;
                if (!empty || Modifier.isStatic(field.getModifiers())) return;
                put(field, self, fit(value, field.getType()));
            } else {
                Object on = op == Opcodes.GETFIELD ? pop(stack) : null;
                Field field = null;
                for (Class<?> c = holder; c != null && field == null; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) if (f.getName().equals(at.name)) field = f;
                }
                if (field == null) field = holder.getField(at.name);
                field.setAccessible(true);
                push(stack, field.get(on));
            }
        } else if (step instanceof MethodInsnNode call) {
            Type[] types = Type.getArgumentTypes(call.desc);
            Class<?>[] params = new Class<?>[types.length];
            Object[] given = new Object[types.length];
            for (int i = types.length - 1; i >= 0; i--) {
                params[i] = type(types[i], loader);
                given[i] = fit(pop(stack), params[i]);
            }
            if (call.name.equals("<init>")) {
                if (!(stack.pop()[0] instanceof Made made) || made.value != null) throw new Unknown("super");
                var how = made.type.getDeclaredConstructor(params);
                how.setAccessible(true);
                made.value = how.newInstance(given);
                return;
            }
            Object on = op == Opcodes.INVOKESTATIC ? null : pop(stack);
            Class<?> holder = call.owner.equals(mixin.name) ? owner : named(call.owner, loader);
            Method method = null;
            for (Class<?> c = holder; c != null && method == null; c = c.getSuperclass()) {
                try {
                    method = c.getDeclaredMethod(call.name, params);
                } catch (NoSuchMethodException e) {
                    // The one above it has it.
                }
            }
            if (method == null) method = holder.getMethod(call.name, params);
            method.setAccessible(true);
            Object back = method.invoke(on, given);
            if (Type.getReturnType(call.desc) != Type.VOID_TYPE) push(stack, back);
        } else throw new Unknown("step " + op);
    }

    private static final sun.misc.Unsafe UNSAFE = unsafe();

    private static sun.misc.Unsafe unsafe() {
        try {
            var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A final field too. */
    @SuppressWarnings("deprecation")
    private static void put(Field field, Object self, Object value) throws IllegalAccessException {
        if (field.getType().isPrimitive()) field.set(self, value);
        else UNSAFE.putObject(self, UNSAFE.objectFieldOffset(field), value);
    }

    private static void push(ArrayDeque<Object[]> stack, Object value) {
        // (A deque holds no null; and a copy of a `new` is the same one.)
        stack.push(new Object[] {value});
    }

    private static Object pop(ArrayDeque<Object[]> stack) {
        Object value = stack.pop()[0];
        return value instanceof Made made ? made.value : value;
    }

    /** Bytecode's int as the smaller kind it stands for. */
    private static Object fit(Object value, Class<?> type) {
        if (!(value instanceof Integer n)) return value;
        if (type == boolean.class) return n != 0;
        if (type == byte.class) return n.byteValue();
        if (type == short.class) return n.shortValue();
        if (type == char.class) return (char) n.intValue();
        return value;
    }

    private static Class<?> named(String internal, ClassLoader loader) throws ClassNotFoundException {
        return internal.startsWith("[") ? type(Type.getType(internal), loader) : Class.forName(internal.replace('/', '.'), true, loader);
    }

    private static Class<?> type(Type type, ClassLoader loader) throws ClassNotFoundException {
        return switch (type.getSort()) {
            case Type.BOOLEAN -> boolean.class;
            case Type.BYTE -> byte.class;
            case Type.SHORT -> short.class;
            case Type.CHAR -> char.class;
            case Type.INT -> int.class;
            case Type.LONG -> long.class;
            case Type.FLOAT -> float.class;
            case Type.DOUBLE -> double.class;
            case Type.ARRAY -> type(type.getElementType(), loader).arrayType();
            default -> Class.forName(type.getClassName(), true, loader);
        };
    }
}
