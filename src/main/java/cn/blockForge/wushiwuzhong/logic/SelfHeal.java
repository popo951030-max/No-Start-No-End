package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模组代码自癒与反拦截。
 *
 * <p>三条自癒手段：</p>
 * <ol>
 *   <li><b>事件总线复挂</b>：Forge 的 {@code EventBus.register} 是幂等的，周期性把所有
 *       事件处理器类重新注册一遍，被别的模组反注册 / 清空监听表后能自己回来；</li>
 *   <li><b>关键类核验</b>：核心类加载失败时，尝试从自身 class 字节码定义回同包类；</li>
 *   <li><b>通道心跳</b>：服务端刻 / 事件总线两条链路各自打心跳，任何一条长时间没声音
 *       就重新注册并重装拦截通道。</li>
 * </ol>
 */
public final class SelfHeal {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String NS = "cn.blockforge.wushiwuzhong.logic.";

    private static final Class<?>[] HANDLERS = {
            AttackHandler.class,
            ProtectionHandler.class,
            CommandGuard.class,
            HolderRights.class,
            AntiDisarm.class,
            AbilityHandler.class,
            BlockDevourer.class,
            CraftAmplifier.class,
            InventoryGuard.class,
            SwordKeeper.class,
            TotemGuard.class
    };

    private static final String[] CRITICAL = {
            NS + "AttackHandler",
            NS + "AttackSuite",
            NS + "ProtectionHandler",
            NS + "VoidPurge",
            NS + "HealthRewrite",
            NS + "ForceDeath",
            NS + "DurabilityGuard",
            NS + "AntiDisarm",
            NS + "DoomBook",
            NS + "ExitBlocker",
            NS + "ExitHook",
            NS + "MemorySweep",
            NS + "SpecialHealth"
    };

    private static final Map<String, Long> HEARTBEAT = new ConcurrentHashMap<>();
    private static volatile long lastRepairTick = Long.MIN_VALUE;
    private static volatile int repairCount;

    private SelfHeal() {
    }

    /** 任何链路活着都在这里打一拍。 */
    public static void beat(String channel) {
        HEARTBEAT.put(channel, System.nanoTime());
    }

    public static void tickServer(MinecraftServer server) {
        if (server == null || !WswzConfig.isEnabled("JavaAgent自愈")) {
            return;
        }
        beat("server.tick");
        long tickCount = server.getTickCount();
        if (tickCount - lastRepairTick < 40L) {
            return;
        }
        lastRepairTick = tickCount;
        repair(server);
    }

    /** 周期巡检 + 修复。 */
    public static void repair(MinecraftServer server) {
        try {
            boolean repaired = false;
            // 1. 关键类是否都还在（有类被删/加载不了时尝试从资源补定义）。
            for (String name : CRITICAL) {
                try {
                    Class.forName(name, false, SelfHeal.class.getClassLoader());
                } catch (Throwable missing) {
                    if (defineFromResource(name)) {
                        repaired = true;
                        LOGGER.warn("[WSWZ] selfheal: redefined missing class {}", name);
                    }
                }
            }
            // 2. 重新挂事件处理器（走 registerClass 的原生幂等语义）。
            for (Class<?> handler : HANDLERS) {
                try {
                    MinecraftForge.EVENT_BUS.register(handler);
                } catch (Throwable ignored) {
                    // 单个处理器注册失败不影响其它。
                }
            }
            // 3. 重装退出拦截 / 把面板属性同步一遍。
            ExitBlocker.sync();
            // 4. 反拦截冗余通道：事件总线通道心跳检查（Mixin 通道在 ServerTickMixin 打拍）。
            if (WswzConfig.isEnabled("selfheal.antiintercept.enabled")) {
                Long eventBeat = HEARTBEAT.get("event.tick");
                Long serverBeat = HEARTBEAT.get("server.tick");
                if (eventBeat != null && serverBeat != null
                        && (serverBeat - eventBeat) > 200_000_000L) {
                    // 事件通道停了超过 0.2 秒，重挂一次事件处理器。
                    for (Class<?> handler : HANDLERS) {
                        MinecraftForge.EVENT_BUS.register(handler);
                    }
                    repaired = true;
                    LOGGER.warn("[WSWZ] selfheal: event channel heartbeat stale, handlers re-registered");
                }
            }
            if (repaired) {
                repairCount++;
            }
        } catch (Throwable t) {
            LOGGER.warn("[WSWZ] selfheal pass failed: {}", t.toString());
        }
    }

    public static int repairCount() {
        return repairCount;
    }

    /** 同包类的字节码定义（同一个 mod classloader + 同一个包）。 */
    private static boolean defineFromResource(String className) {
        try {
            String resource = "/" + className.replace('.', '/') + ".class";
            try (var in = SelfHeal.class.getResourceAsStream(resource)) {
                if (in == null) {
                    return false;
                }
                byte[] bytes = in.readAllBytes();
                MethodHandles.lookup().defineClass(bytes);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }
}
