package cn.blockforge.wushiwuzhong.agent;

import java.lang.instrument.Instrumentation;

/**
 * 极简纯 JDK Agent 入口，仅用于在运行期自挂载获取 {@link Instrumentation} 句柄，
 * 不包含任何 Minecraft/Forge/ASM 依赖，以免在系统类加载器下出现缺类异常。
 */
public final class WswzAgent {

    private static volatile Instrumentation instrumentation;

    private WswzAgent() {
    }

    public static void premain(String args, Instrumentation inst) {
        if (inst != null) {
            instrumentation = inst;
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        if (inst != null) {
            instrumentation = inst;
        }
    }

    public static Instrumentation getInstrumentation() {
        return instrumentation;
    }
}
