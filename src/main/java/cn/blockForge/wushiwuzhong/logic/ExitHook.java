package cn.blockforge.wushiwuzhong.logic;

/**
 * 注入到 {@code java.lang.System / Runtime / Shutdown} 的退出方法里的小钩子。
 *
 * <p>这个类会被追加进 bootstrap classloader 的搜索路径（见 {@link ExitBlocker}），
 * 所以只能依赖 {@code java.*}，绝不能引用任何模组或 Minecraft 的类。</p>
 *
 * <p>只拦截「第三方调用方」的退出请求：直接调用者若属于原版 / Forge / JDK 自身的
 * 关服与关窗链路就放行，避免把玩家自己正常退出游戏也关进小黑屋。</p>
 */
public final class ExitHook {

    public static final String PROPERTY = "wswz.block_exit";

    private static final String[] TRUSTED_PREFIXES = {
            "net.minecraft.",
            "net.minecraftforge.",
            "cpw.mods.",
            "com.mojang.",
            "org.lwjgl.",
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "org.apache.",
            "org.spongepowered.",
            "com.google.",
            "org.slf4j."
    };

    private ExitHook() {
    }

    /** 开关打开且直接调用方不是原版 / 平台代码时，用 {@link SecurityException} 把退出请求顶回去。 */
    public static void blockIfEnabled() {
        if (!Boolean.parseBoolean(System.getProperty(PROPERTY, "false"))) {
            return;
        }
        if (trustedCaller()) {
            return;
        }
        throw new SecurityException("[WSWZ] process exit intercepted");
    }

    /** 判断直接调用方是否属于原版 / 平台自身链路。只看最靠近栈顶的非内部帧。 */
    private static boolean trustedCaller() {
        try {
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (StackTraceElement frame : stack) {
                String cls = frame.getClassName();
                if (isInternal(cls)) {
                    continue;
                }
                for (String prefix : TRUSTED_PREFIXES) {
                    if (cls.startsWith(prefix)) {
                        return true;
                    }
                }
                return false;
            }
        } catch (Throwable ignored) {
            // 取栈失败时保守放行，不乱杀正常退出。
        }
        return true;
    }

    private static boolean isInternal(String cls) {
        return "cn.blockforge.wushiwuzhong.logic.ExitHook".equals(cls)
                || cls.startsWith("cn.blockforge.wushiwuzhong.logic.ExitBlocker")
                || "java.lang.System".equals(cls)
                || "java.lang.Runtime".equals(cls)
                || "java.lang.Shutdown".equals(cls)
                || "java.lang.Thread".equals(cls)
                || cls.startsWith("java.lang.StackTraceElement")
                || cls.startsWith("java.lang.Throwable");
    }
}
