package cn.blockforge.wushiwuzhong.logic;

import com.mojang.logging.LogUtils;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;

import java.io.File;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * 手术级运行期字节码重变换器（参考 wushiwuzhong 纯 Java 自挂载架构，但绝不破坏第三方模组）。
 *
 * <p>仅在常规 {@link LivingEntity} Mixin 与内存清零无法压低目标读数时（例如其它模组在子类上直接重写了
 * {@code m_21223_ / getHealth}），按需自挂载 {@link Instrumentation}，只对目标实体类自身重写的
 * {@code getHealth / setHealth / heal / isAlive / isDeadOrDying} 开头插入受 {@link VoidMark#isCondemnedObject}
 * 门控的短路分支；未处决实体和其它任何模组类均完全不受影响。</p>
 */
public final class VoidRetransformer {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String AGENT_CLASS = "cn.blockforge.wushiwuzhong.agent.WswzAgent";
    private static final String VOID_MARK_INTERNAL = "cn/blockforge/wushiwuzhong/logic/VoidMark";

    private static final Set<Class<?>> PROCESSED_CLASSES = ConcurrentHashMap.newKeySet();
    private static final Set<Class<?>> PATCHED_CLASSES = ConcurrentHashMap.newKeySet();
    private static final Set<Class<?>> PENDING_TARGETS = ConcurrentHashMap.newKeySet();

    private static volatile Instrumentation cachedInst;
    private static volatile boolean transformerRegistered;
    private static volatile boolean attachUnavailable;

    private VoidRetransformer() {
    }

    /**
     * 对仍报告正血量的被处决目标检查并重变换其模组继承链上的生命方法重写。
     *
     * @return 是否新完成了至少一个类的重变换
     */
    public static boolean ensurePatchedIfNeeded(LivingEntity target) {
        if (target == null || target instanceof Player || attachUnavailable) {
            return false;
        }
        boolean anyNewlyPatched = false;
        for (Class<?> c = target.getClass(); isModClass(c); c = c.getSuperclass()) {
            if (!PROCESSED_CLASSES.add(c)) {
                continue;
            }
            if (!declaresTargetHealthMethod(c)) {
                continue;
            }
            if (retransformSingleClass(c)) {
                PATCHED_CLASSES.add(c);
                anyNewlyPatched = true;
            }
        }
        return anyNewlyPatched;
    }

    private static boolean declaresTargetHealthMethod(Class<?> clazz) {
        try {
            for (Method m : clazz.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                if (matchKind(m.getName(), methodDescriptorSimple(m)) != 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String methodDescriptorSimple(Method m) {
        Class<?>[] p = m.getParameterTypes();
        if (p.length == 0 && m.getReturnType() == float.class) {
            return "()F";
        }
        if (p.length == 0 && m.getReturnType() == boolean.class) {
            return "()Z";
        }
        if (p.length == 1 && p[0] == float.class && m.getReturnType() == void.class) {
            return "(F)V";
        }
        return "";
    }

    /**
     * @return 1=getHealth, 2=setHealth/heal, 3=isAlive, 4=isDeadOrDying, 0=无关方法
     */
    private static int matchKind(String name, String desc) {
        if ("()F".equals(desc) && ("m_21223_".equals(name) || "getHealth".equals(name))) {
            return 1;
        }
        if ("(F)V".equals(desc) && ("m_21153_".equals(name) || "setHealth".equals(name)
                || "m_5634_".equals(name) || "heal".equals(name))) {
            return 2;
        }
        if ("()Z".equals(desc) && ("m_6084_".equals(name) || "isAlive".equals(name))) {
            return 3;
        }
        if ("()Z".equals(desc) && ("m_21224_".equals(name) || "isDeadOrDying".equals(name))) {
            return 4;
        }
        return 0;
    }

    private static synchronized boolean retransformSingleClass(Class<?> targetClass) {
        Instrumentation inst = obtainInstrumentation();
        if (inst == null || !inst.isRetransformClassesSupported()) {
            return false;
        }
        if (!transformerRegistered) {
            inst.addTransformer(new SurgicalTransformer(), true);
            transformerRegistered = true;
        }
        bridgeModules(inst, targetClass.getModule(), VoidMark.class.getModule());
        PENDING_TARGETS.add(targetClass);
        try {
            inst.retransformClasses(targetClass);
            LOGGER.info("[WSWZ] surgically retransformed class={}", targetClass.getName());
            return true;
        } catch (Throwable t) {
            Probe.resolveFail("VoidRetransformer.retransform." + targetClass.getSimpleName(),
                    t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        } finally {
            PENDING_TARGETS.remove(targetClass);
        }
    }

    private static void bridgeModules(Instrumentation inst, Module targetMod, Module voidMarkMod) {
        if (targetMod == null || voidMarkMod == null || targetMod == voidMarkMod) {
            return;
        }
        try {
            if (targetMod.isNamed()) {
                inst.redefineModule(targetMod, Set.of(voidMarkMod), Map.of(), Map.of(), Set.of(), Map.of());
            }
            if (voidMarkMod.isNamed()) {
                inst.redefineModule(voidMarkMod, Set.of(),
                        Map.of("cn.blockforge.wushiwuzhong.logic", Set.of(targetMod)),
                        Map.of(), Set.of(), Map.of());
            }
        } catch (Throwable t) {
            Probe.resolveFail("VoidRetransformer.redefineModule",
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    public static synchronized Instrumentation obtainInstrumentation() {
        if (cachedInst != null) {
            return cachedInst;
        }
        if (attachUnavailable) {
            return null;
        }
        // 先检查是否已通过 -javaagent 或先前挂载注入
        Instrumentation existing = fetchAgentInst();
        if (existing != null) {
            cachedInst = existing;
            return existing;
        }
        try {
            Path jar = writeTempAgentJar();
            String lastError = null;
            try {
                JnaAttach.attach(jar);
            } catch (Throwable jnaErr) {
                lastError = "JNA=" + jnaErr.getClass().getSimpleName() + ":" + jnaErr.getMessage();
                try {
                    attachViaVirtualMachine(jar);
                } catch (Throwable vmErr) {
                    attachUnavailable = true;
                    LOGGER.warn("[WSWZ] self-attach unavailable ({}; VM={}:{})",
                            lastError, vmErr.getClass().getSimpleName(), vmErr.getMessage());
                    return null;
                }
            }
            cachedInst = fetchAgentInst();
            if (cachedInst == null) {
                attachUnavailable = true;
                LOGGER.warn("[WSWZ] agent attached but Instrumentation handle was null");
            }
            return cachedInst;
        } catch (Throwable t) {
            attachUnavailable = true;
            LOGGER.warn("[WSWZ] failed to initialize runtime retransformer: {}", t.toString());
            return null;
        }
    }

    private static Instrumentation fetchAgentInst() {
        try {
            Class<?> agentCls = Class.forName(AGENT_CLASS, true, ClassLoader.getSystemClassLoader());
            Method getter = agentCls.getMethod("getInstrumentation");
            return (Instrumentation) getter.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Path writeTempAgentJar() throws Exception {
        Path jar = Files.createTempFile("wswz-agent-", ".jar");
        jar.toFile().deleteOnExit();
        Manifest mf = new Manifest();
        Attributes attrs = mf.getMainAttributes();
        attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attrs.putValue("Agent-Class", AGENT_CLASS);
        attrs.putValue("Premain-Class", AGENT_CLASS);
        attrs.putValue("Can-Redefine-Classes", "true");
        attrs.putValue("Can-Retransform-Classes", "true");
        String resourcePath = "/" + AGENT_CLASS.replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = VoidRetransformer.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Missing agent resource: " + resourcePath);
            }
            bytes = in.readAllBytes();
        }
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar), mf)) {
            jos.putNextEntry(new JarEntry(AGENT_CLASS.replace('.', '/') + ".class"));
            jos.write(bytes);
            jos.closeEntry();
        }
        return jar;
    }

    private static void attachViaVirtualMachine(Path jar) throws Throwable {
        String pid = String.valueOf(ProcessHandle.current().pid());
        Class<?> vmClass = Class.forName("com.sun.tools.attach.VirtualMachine");
        Object vm = vmClass.getMethod("attach", String.class).invoke(null, pid);
        try {
            vmClass.getMethod("loadAgent", String.class, String.class)
                    .invoke(vm, jar.toAbsolutePath().toString(), "");
        } finally {
            try {
                vmClass.getMethod("detach").invoke(vm);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 独立内部类隔离 JNA 符号，避免在无 JNA 环境中触发类验证错误。 */
    private static final class JnaAttach {
        private static void attach(Path jar) {
            String javaHome = System.getProperty("java.home", "");
            com.sun.jna.NativeLibrary jvmLib = com.sun.jna.NativeLibrary.getInstance(firstExisting(javaHome,
                    "bin/server/jvm.dll", "bin/jvm.dll",
                    "lib/server/libjvm.so", "lib/libjvm.so",
                    "lib/server/libjvm.dylib", "lib/libjvm.dylib"));
            com.sun.jna.Function getVms = jvmLib.getFunction("JNI_GetCreatedJavaVMs");
            com.sun.jna.Memory vmBuffer = new com.sun.jna.Memory(8L * com.sun.jna.Native.POINTER_SIZE);
            com.sun.jna.ptr.IntByReference count = new com.sun.jna.ptr.IntByReference();
            int rc = getVms.invokeInt(new Object[]{vmBuffer, 8, count.getPointer()});
            if (rc != 0 || count.getValue() < 1) {
                throw new IllegalStateException("JNI_GetCreatedJavaVMs rc=" + rc + " count=" + count.getValue());
            }
            com.sun.jna.Pointer javaVm = vmBuffer.getPointer(0L);
            com.sun.jna.NativeLibrary instLib = com.sun.jna.NativeLibrary.getInstance(firstExisting(javaHome,
                    "bin/instrument.dll", "lib/libinstrument.so", "lib/libinstrument.dylib"));
            com.sun.jna.Function agentOnAttach = instLib.getFunction("Agent_OnAttach");
            int result = agentOnAttach.invokeInt(new Object[]{
                    javaVm, jar.toAbsolutePath().toString(), com.sun.jna.Pointer.NULL});
            if (result != 0) {
                throw new IllegalStateException("Agent_OnAttach result=" + result);
            }
        }

        private static String firstExisting(String javaHome, String... relPaths) {
            for (String rel : relPaths) {
                File f = new File(javaHome, rel);
                if (f.isFile()) {
                    return f.getAbsolutePath();
                }
            }
            return new File(javaHome, relPaths[0]).getAbsolutePath();
        }
    }

    private static final class SurgicalTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (classBeingRedefined == null || !PENDING_TARGETS.contains(classBeingRedefined)) {
                return null;
            }
            try {
                ClassReader cr = new ClassReader(classfileBuffer);
                ClassNode cn = new ClassNode();
                cr.accept(cn, 0);
                boolean modified = false;
                for (MethodNode mn : cn.methods) {
                    if ((mn.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
                            || mn.instructions == null || mn.instructions.size() == 0) {
                        continue;
                    }
                    int kind = matchKind(mn.name, mn.desc);
                    if (kind == 0) {
                        continue;
                    }
                    prependCondemnedGuard(mn, kind);
                    modified = true;
                }
                if (!modified) {
                    return null;
                }
                ClassLoader targetLoader = loader != null ? loader : classBeingRedefined.getClassLoader();
                ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, targetLoader);
                cn.accept(cw);
                return cw.toByteArray();
            } catch (Throwable t) {
                Probe.resolveFail("SurgicalTransformer." + classBeingRedefined.getSimpleName(),
                        t.getClass().getSimpleName() + ": " + t.getMessage());
                return null;
            }
        }
    }

    private static void prependCondemnedGuard(MethodNode mn, int kind) {
        LabelNode continueLabel = new LabelNode();
        InsnList prefix = new InsnList();
        prefix.add(new VarInsnNode(Opcodes.ALOAD, 0));
        prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, VOID_MARK_INTERNAL,
                "isCondemnedObject", "(Ljava/lang/Object;)Z", false));
        prefix.add(new JumpInsnNode(Opcodes.IFEQ, continueLabel));
        switch (kind) {
            case 1 -> {
                prefix.add(new InsnNode(Opcodes.FCONST_0));
                prefix.add(new InsnNode(Opcodes.FRETURN));
            }
            case 2 -> prefix.add(new InsnNode(Opcodes.RETURN));
            case 3 -> {
                prefix.add(new InsnNode(Opcodes.ICONST_0));
                prefix.add(new InsnNode(Opcodes.IRETURN));
            }
            case 4 -> {
                prefix.add(new InsnNode(Opcodes.ICONST_1));
                prefix.add(new InsnNode(Opcodes.IRETURN));
            }
            default -> {
                return;
            }
        }
        prefix.add(continueLabel);
        mn.instructions.insert(prefix);
    }

    private static volatile boolean healthHookRegistered;
    private static volatile boolean healthHookApplied;

    private static final String HIGH_PRIORITY_INTERNAL = "cn/blockforge/wushiwuzhong/logic/HighPriority";
    private static final String LIVING_ENTITY_INTERNAL = "net/minecraft/world/entity/LivingEntity";

    /**
     * Java Agent 层最高优先级血量接管。
     *
     * <p>在 Mod 构造阶段自挂载 Instrumentation，注册一个可重变换的
     * {@link ClassFileTransformer}，在 {@code LivingEntity.getHealth() / isDeadOrDying() / isAlive()}
     * 的每个 return 指令前插入 {@link HighPriority} 裁决调用，然后立即重变换
     * {@code LivingEntity}。由于重变换时后注册的变换器先执行、且插入点在最终 return 前，
     * 其它模组通过 coremod / Mixin 对返回值的改写都会被这里兜住。</p>
     */
    public static void installHealthHook() {
        if (healthHookRegistered) {
            return;
        }
        try {
            Instrumentation inst = obtainInstrumentation();
            if (inst == null) {
                LOGGER.warn("[WSWZ] health hook skipped: instrumentation unavailable");
                return;
            }
            healthHookRegistered = true;
            inst.addTransformer(new HealthHookTransformer(), true);
            try {
                inst.retransformClasses(LivingEntity.class);
                healthHookApplied = true;
                LOGGER.info("[WSWZ] health hook installed; LivingEntity retransformed");
            } catch (Throwable t) {
                LOGGER.warn("[WSWZ] health hook retransform deferred: {}", t.toString());
            }
        } catch (Throwable t) {
            LOGGER.warn("[WSWZ] health hook install failed: {}", t.toString());
        }
    }

    public static boolean healthHookApplied() {
        return healthHookApplied;
    }

    private static final class HealthHookTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (!LIVING_ENTITY_INTERNAL.equals(className)) {
                return null;
            }
            try {
                ClassReader cr = new ClassReader(classfileBuffer);
                ClassNode cn = new ClassNode();
                cr.accept(cn, 0);
                boolean modified = false;
                for (MethodNode mn : cn.methods) {
                    if (("getHealth".equals(mn.name) || "m_21223_".equals(mn.name)) && "()F".equals(mn.desc)) {
                        modified |= hookReturns(mn, Opcodes.FRETURN, "adjustHealth",
                                "(Lnet/minecraft/world/entity/LivingEntity;F)F");
                    } else if (("isDeadOrDying".equals(mn.name) || "m_21224_".equals(mn.name)) && "()Z".equals(mn.desc)) {
                        modified |= hookReturns(mn, Opcodes.IRETURN, "adjustDeadOrDying",
                                "(Lnet/minecraft/world/entity/LivingEntity;Z)Z");
                    } else if (("isAlive".equals(mn.name) || "m_6084_".equals(mn.name)) && "()Z".equals(mn.desc)) {
                        modified |= hookReturns(mn, Opcodes.IRETURN, "adjustAlive",
                                "(Lnet/minecraft/world/entity/LivingEntity;Z)Z");
                    }
                }
                if (!modified) {
                    return null;
                }
                ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_MAXS, loader);
                cn.accept(cw);
                return cw.toByteArray();
            } catch (Throwable t) {
                LOGGER.warn("[WSWZ] health hook transform failed: {}", t.toString());
                return null;
            }
        }
    }

    private static boolean hookReturns(MethodNode mn, int returnOpcode, String hookName, String hookDesc) {
        for (AbstractInsnNode insn : mn.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                    && HIGH_PRIORITY_INTERNAL.equals(call.owner) && hookName.equals(call.name)) {
                return false;
            }
        }
        boolean modified = false;
        for (AbstractInsnNode insn : mn.instructions.toArray()) {
            if (insn.getOpcode() != returnOpcode) {
                continue;
            }
            InsnList before = new InsnList();
            before.add(new VarInsnNode(Opcodes.ALOAD, 0));
            before.add(new InsnNode(Opcodes.SWAP));
            before.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HIGH_PRIORITY_INTERNAL, hookName, hookDesc, false));
            mn.instructions.insertBefore(insn, before);
            modified = true;
        }
        return modified;
    }

    private static final class SafeClassWriter extends ClassWriter {
        private final ClassLoader loader;

        private SafeClassWriter(ClassReader cr, int flags, ClassLoader loader) {
            super(cr, flags);
            this.loader = loader;
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            if (loader == null) {
                return "java/lang/Object";
            }
            try {
                Class<?> c1 = Class.forName(type1.replace('/', '.'), false, loader);
                Class<?> c2 = Class.forName(type2.replace('/', '.'), false, loader);
                if (c1.isAssignableFrom(c2)) {
                    return type1;
                }
                if (c2.isAssignableFrom(c1)) {
                    return type2;
                }
                if (c1.isInterface() || c2.isInterface()) {
                    return "java/lang/Object";
                }
                do {
                    c1 = c1.getSuperclass();
                } while (c1 != null && !c1.isAssignableFrom(c2));
                return c1 == null ? "java/lang/Object" : c1.getName().replace('.', '/');
            } catch (Throwable ignored) {
                return "java/lang/Object";
            }
        }
    }

    private static boolean isModClass(Class<?> type) {
        if (type == null || type == Object.class || type.isEnum()) {
            return false;
        }
        String name = type.getName();
        return !name.startsWith("net.minecraft.")
                && !name.startsWith("java.")
                && !name.startsWith("javax.")
                && !name.startsWith("com.mojang.")
                && !name.startsWith("org.slf4j.")
                && !name.startsWith("it.unimi.")
                && !name.startsWith("sun.")
                && !name.startsWith("cn.blockforge.wushiwuzhong.");
    }
}
