package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import com.mojang.logging.LogUtils;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;

import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Permission;
import java.security.ProtectionDomain;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

/**
 * 拦截「关闭游戏进程」。
 *
 * <p>两条通道，能装哪条装哪条：</p>
 * <ol>
 *   <li><b>SecurityManager</b>：JDK 17 可用，{@code checkExit} 直接把退出请求顶回去；</li>
 *   <li><b>字节码注入</b>：JDK 18+ 默认禁用 {@code System.setSecurityManager}，改用
 *       {@link VoidRetransformer} 借来的 {@link Instrumentation} 给
 *       {@code System.exit / Runtime.exit / Runtime.halt / Shutdown.exit / Shutdown.halt}
 *       的方法头插一条 {@code ExitHook.blockIfEnabled()}，钩子类追加进 bootstrap 搜索路径。</li>
 * </ol>
 *
 * <p>两条通道都由系统属性 {@code wswz.block_exit} 控制；每 20 刻按面板开关同步一次。</p>
 */
public final class ExitBlocker {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String HOOK_INTERNAL = "cn/blockforge/wushiwuzhong/logic/ExitHook";
    private static final String HOOK_RESOURCE = "/cn/blockforge/wushiwuzhong/logic/ExitHook.class";

    private static volatile boolean guardInstalled;
    private static volatile boolean hookInjected;
    private static volatile boolean bootstrapAppended;

    private ExitBlocker() {
    }

    /** 按面板开关开启/关闭拦截；已开启时保证通道就位。 */
    public static void sync() {
        boolean enabled = WswzConfig.isEnabled("JavaAgent拦截关闭进程");
        try {
            System.setProperty(ExitHook.PROPERTY, Boolean.toString(enabled));
        } catch (Throwable ignored) {
            // 属性写不进去不影响后面的通道安装。
        }
        if (!enabled) {
            return;
        }
        // r27：只有字节码通道。SecurityManager 会拦下第三方注入的 System.getProperty，
        // 与其调用方形成无限递归（checkPropertyAccess -> checkPermission -> getProperty）。
        if (!hookInjected) {
            installBytecodeHook();
        }
    }

    /** 是否处于拦截状态（供其它模块判断）。 */
    public static boolean blocked() {
        return Boolean.parseBoolean(System.getProperty(ExitHook.PROPERTY, "false"));
    }

    // ------------------------------------------------------------------
    // 字节码注入 System.exit / Runtime.exit / Runtime.halt / Shutdown
    // ------------------------------------------------------------------

    private static synchronized void installBytecodeHook() {
        if (hookInjected) {
            return;
        }
        try {
            Instrumentation inst = VoidRetransformer.obtainInstrumentation();
            if (inst == null) {
                return;
            }
            appendHookToBootstrap(inst);
            inst.addTransformer(new ExitTransformer(), true);
            boolean any = false;
            for (String name : new String[]{"java.lang.System", "java.lang.Runtime", "java.lang.Shutdown"}) {
                try {
                    Class<?> clazz = Class.forName(name, false, null);
                    if (!inst.isModifiableClass(clazz)) {
                        continue;
                    }
                    inst.retransformClasses(clazz);
                    any = true;
                } catch (Throwable t) {
                    LOGGER.warn("[WSWZ] exit hook skipped {}: {}", name, t.toString());
                }
            }
            hookInjected = any;
            if (any) {
                LOGGER.info("[WSWZ] exit bytecode hook installed");
            }
        } catch (Throwable t) {
            LOGGER.warn("[WSWZ] exit bytecode hook failed: {}", t.toString());
        }
    }

    private static void appendHookToBootstrap(Instrumentation inst) {
        if (bootstrapAppended) {
            return;
        }
        try {
            byte[] bytes;
            try (InputStream in = ExitBlocker.class.getResourceAsStream(HOOK_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("missing ExitHook.class resource");
                }
                bytes = in.readAllBytes();
            }
            Path jar = Files.createTempFile("wswz-exit-hook-", ".jar");
            jar.toFile().deleteOnExit();
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
                out.putNextEntry(new JarEntry(HOOK_INTERNAL + ".class"));
                out.write(bytes);
                out.closeEntry();
            }
            inst.appendToBootstrapClassLoaderSearch(new JarFile(jar.toFile()));
            bootstrapAppended = true;
        } catch (Throwable t) {
            LOGGER.warn("[WSWZ] could not append ExitHook to bootstrap classpath: {}", t.toString());
        }
    }

    private static final class ExitTransformer implements ClassFileTransformer {

        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (className == null) {
                return null;
            }
            boolean target = ("java/lang/System".equals(className) && className != null)
                    || "java/lang/Runtime".equals(className)
                    || "java/lang/Shutdown".equals(className);
            if (!target) {
                return null;
            }
            try {
                ClassNode node = new ClassNode();
                new ClassReader(classfileBuffer).accept(node, 0);
                boolean modified = false;
                for (MethodNode method : node.methods) {
                    boolean match = isExitMethod(className, method.name, method.desc);
                    if (!match) {
                        continue;
                    }
                    InsnList hook = new InsnList();
                    hook.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_INTERNAL, "blockIfEnabled", "()V", false));
                    method.instructions.insert(hook);
                    modified = true;
                }
                if (!modified) {
                    return null;
                }
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                return writer.toByteArray();
            } catch (Throwable t) {
                return null;
            }
        }

        private static boolean isExitMethod(String className, String name, String desc) {
            if ("java/lang/System".equals(className)) {
                return "exit".equals(name) && "(I)V".equals(desc);
            }
            if ("java/lang/Runtime".equals(className)) {
                return ("exit".equals(name) || "halt".equals(name)) && "(I)V".equals(desc);
            }
            if ("java/lang/Shutdown".equals(className)) {
                return ("exit".equals(name) || "halt".equals(name)) && "(I)V".equals(desc);
            }
            return false;
        }
    }
}
