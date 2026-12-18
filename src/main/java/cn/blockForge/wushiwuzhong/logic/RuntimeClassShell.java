package cn.blockforge.wushiwuzhong.logic;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行时“空壳类”：不看实体来自哪个模组，也不用知道它的类名。
 *
 * <p>对目标实体的运行时类 {@code actual.getClass()} 用 ASM 动态生成一个直接子类，
 * 把所有可被覆写的实例方法替换成最小桩（void / 0 / false / null），
 * 再把目标对象的 HotSpot 对象头 klass 指针（压缩类指针，偏移 8）改指向该子类。
 * 目标所有自带防御逻辑（免疫伤害、禁止改血、拒绝移除、死亡计时回弹、每刻自愈……）
 * 从此不再是目标类的方法，而变成空壳，因而失效。</p>
 *
 * <p>与按类名/包名判断第三方模组无关：任何实体都能现场生成，只依赖 JVM 与 ASM。
 * 生成失败（final 类、隐藏类、压缩指针不可用等）时静默返回 false，由调用方退回字段级移除。</p>
 */
public final class RuntimeClassShell {

    private static final long KLASS_POINTER_OFFSET = 8L;
    private static final String SHELL_SUFFIX = "$WswzShell";

    private static final Set<String> KEEP_ORIGINAL = Set.of(
            "level", "getUUID", "getId", "getX", "getY", "getZ", "getYRot", "getXRot",
            "getType", "blockPosition", "position", "getBoundingBox", "getEyePosition",
            "getEyeHeight", "isRemoved", "isAlive", "isAddedToWorld", "getRemovalReason",
            "getBoundingBoxForCulling", "getPose", "getDimensions", "getBbWidth", "getBbHeight"
    );

    private static final sun.misc.Unsafe UNSAFE = findUnsafe();
    private static final Map<Class<?>, Optional<Class<?>>> CACHE = new ConcurrentHashMap<>();

    private RuntimeClassShell() {
    }

    private static sun.misc.Unsafe findUnsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 把对象换成空壳类的实例（只改对象头 klass 指针）。 */
    public static boolean swap(Object target) {
        if (target == null || UNSAFE == null) {
            return false;
        }
        if (target.getClass().getName().contains(SHELL_SUFFIX)) {
            return true;
        }
        Class<?> shell = shellFor(target.getClass());
        if (shell == null) {
            return false;
        }
        try {
            Object probe = UNSAFE.allocateInstance(shell);
            int klassPtr = UNSAFE.getIntVolatile(probe, KLASS_POINTER_OFFSET);
            UNSAFE.putIntVolatile(target, KLASS_POINTER_OFFSET, klassPtr);
            return target.getClass() == shell;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 取（或生成）actual 的空壳子类；不支持时返回 null。 */
    public static Class<?> shellFor(Class<?> actual) {
        if (actual == null || actual.isPrimitive() || actual.isArray() || actual.isInterface()) {
            return null;
        }
        if (Modifier.isFinal(actual.getModifiers()) || actual.isHidden()) {
            return null;
        }
        return CACHE.computeIfAbsent(actual, RuntimeClassShell::build).orElse(null);
    }

    private static Optional<Class<?>> build(Class<?> actual) {
        try {
            byte[] bytes = generate(actual);
            Class<?> defined = define(actual, bytes);
            return Optional.ofNullable(defined);
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    private static byte[] generate(Class<?> actual) {
        String actualInternal = Type.getInternalName(actual);
        String shellInternal = actualInternal + SHELL_SUFFIX;
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC,
                shellInternal, null, actualInternal, null);

        // 如果父类有无参构造器，就给空壳一个（正常 new 也能用；实际走 Unsafe.allocateInstance）。
        Constructor<?> noArg = findNoArgConstructor(actual);
        if (noArg != null) {
            String desc = "()V";
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, actualInternal, "<init>", desc, false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 1);
            mv.visitEnd();
        }

        Set<String> seen = new HashSet<>();
        for (Class<?> c = actual; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isStatic(mod) || Modifier.isPrivate(mod) || m.isSynthetic()) {
                    continue;
                }
                if (!Modifier.isPublic(mod) && !Modifier.isProtected(mod)) {
                    continue;
                }
                String name = m.getName();
                String desc = Type.getMethodDescriptor(m);
                String key = name + desc;
                if (!seen.add(key)) {
                    continue;
                }
                if (Modifier.isFinal(mod)) {
                    continue;
                }
                if (KEEP_ORIGINAL.contains(name)) {
                    continue;
                }
                emitStub(cw, name, desc, Modifier.isPublic(mod));
            }
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static Constructor<?> findNoArgConstructor(Class<?> actual) {
        try {
            Constructor<?> c = actual.getDeclaredConstructor();
            return Modifier.isPrivate(c.getModifiers()) ? null : c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void emitStub(ClassWriter cw, String name, String desc, boolean isPublic) {
        int access = (isPublic ? Opcodes.ACC_PUBLIC : Opcodes.ACC_PROTECTED) | Opcodes.ACC_SYNTHETIC;
        MethodVisitor mv = cw.visitMethod(access, name, desc, null, null);
        mv.visitCode();
        Type ret = Type.getReturnType(desc);
        switch (ret.getSort()) {
            case Type.VOID -> mv.visitInsn(Opcodes.RETURN);
            case Type.BOOLEAN -> {
                boolean trueQuery = name.equals("isDeadOrDying") || name.equals("m_21224_")
                        || name.equals("isRemoved") || name.equals("m_213877_");
                mv.visitInsn(trueQuery ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                mv.visitInsn(Opcodes.IRETURN);
            }
            case Type.BYTE, Type.SHORT, Type.CHAR, Type.INT -> {
                mv.visitInsn(Opcodes.ICONST_0);
                mv.visitInsn(Opcodes.IRETURN);
            }
            case Type.LONG -> {
                mv.visitInsn(Opcodes.LCONST_0);
                mv.visitInsn(Opcodes.LRETURN);
            }
            case Type.FLOAT -> {
                mv.visitLdcInsn(0.0F);
                mv.visitInsn(Opcodes.FRETURN);
            }
            case Type.DOUBLE -> {
                mv.visitInsn(Opcodes.DCONST_0);
                mv.visitInsn(Opcodes.DRETURN);
            }
            default -> {
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitInsn(Opcodes.ARETURN);
            }
        }
        int slots = 1;
        for (Type arg : Type.getArgumentTypes(desc)) {
            slots += arg.getSize();
        }
        mv.visitMaxs(2, slots);
        mv.visitEnd();
    }

    private static Class<?> define(Class<?> actual, byte[] bytes) {
        MethodHandles.Lookup base = MethodHandles.lookup();
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(actual, base);
            return lookup.defineClass(bytes);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> hidden = base.defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE).lookupClass();
            return hidden;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
