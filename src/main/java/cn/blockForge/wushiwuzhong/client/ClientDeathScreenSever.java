package cn.blockforge.wushiwuzhong.client;

import cn.blockforge.wushiwuzhong.agent.WswzCoreAgent;
import cn.blockforge.wushiwuzhong.boot.WswzLog;
import cn.blockforge.wushiwuzhong.logic.VoidRetransformer;
import net.minecraft.client.gui.screens.Screen;
import sun.misc.Unsafe;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第三方模组死亡画面的「断根」：不只把死亡屏关掉，而是把它赖以重新弹出来的静态引用一并摘掉。
 *
 * <p>实现移植自 gemini 的 ClientDeathScreenSever：</p>
 * <ol>
 *   <li>用 JavaAgent（{@link WswzCoreAgent#inst()}，退回 {@link VoidRetransformer#obtainInstrumentation()}）
 *       拿到全量已加载类清单；</li>
 *   <li>按可疑死亡屏类名的前 3 段包前缀锁定敌对的第三方模组，遍历它所有已加载类；</li>
 *   <li>用 {@link Unsafe} 读静态字段（不触发类初始化），把静态 {@link ArrayList} 就地清空并换成新的空表，
 *       静态 {@link HashMap} 同样清空换新；</li>
 *   <li>对继承自 {@link Screen} 且可重变换的类调 {@code retransformClasses}，交给已安装的
 *       JavaAgent 变换器（空壳化 render/init）把画面本身按住。</li>
 * </ol>
 *
 * <p>每个包前缀只做一次（{@link #DONE} 去重），避免每帧重复重变换。所有步骤都吞异常，绝不影响主流程。</p>
 */
public final class ClientDeathScreenSever {

    private static final Unsafe UNSAFE = getUnsafe();
    private static Field LIST_DATA_FIELD;
    private static Field LIST_SIZE_FIELD;
    private static Field MAP_TABLE_FIELD;
    private static Field MAP_SIZE_FIELD;

    static {
        try {
            LIST_DATA_FIELD = ArrayList.class.getDeclaredField("elementData");
            LIST_SIZE_FIELD = ArrayList.class.getDeclaredField("size");
            LIST_DATA_FIELD.setAccessible(true);
            LIST_SIZE_FIELD.setAccessible(true);
        } catch (Throwable ignored) {
        }
        try {
            MAP_TABLE_FIELD = HashMap.class.getDeclaredField("table");
            MAP_SIZE_FIELD = HashMap.class.getDeclaredField("size");
            MAP_TABLE_FIELD.setAccessible(true);
            MAP_SIZE_FIELD.setAccessible(true);
        } catch (Throwable ignored) {
        }
    }

    /** 已经断过根的包前缀。 */
    private static final Set<String> DONE = ConcurrentHashMap.newKeySet();

    /** 不属于第三方模组的包前缀（原版 / Forge / Mixin / 本模组 / JDK）。 */
    private static final String[] VANILLA_PREFIXES = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "com.mojang.",
            "net.minecraftforge.", "cpw.mods.", "org.spongepowered.", "org.objectweb.",
            "org.lwjgl.", "org.slf4j.", "org.apache.", "com.google.", "io.netty.",
            "it.unimi.", "com.llamalad7.", "net.java.dev.jna.", "cn.blockforge.wushiwuzhong."
    };

    private ClientDeathScreenSever() {
    }

    /**
     * 当 setScreen 或 runTick 读到可疑死亡画面时调用。
     *
     * @param suspiciousScreen 被拦下来的异常 Screen 实例
     */
    public static void severEnemyGui(Screen suspiciousScreen) {
        if (suspiciousScreen == null) {
            return;
        }
        try {
            String enemyPkg = extractPackagePrefix(suspiciousScreen.getClass().getName());
            if (enemyPkg == null || !DONE.add(enemyPkg)) {
                return;
            }
            Instrumentation inst = instrumentation();
            if (inst == null) {
                DONE.remove(enemyPkg);
                return;
            }
            Class<?>[] allLoaded = inst.getAllLoadedClasses();
            int cleared = 0;
            int retransformed = 0;
            for (Class<?> cls : allLoaded) {
                String name = cls.getName();
                if (!name.startsWith(enemyPkg)) {
                    continue;
                }
                if (clearStaticGuiState(cls)) {
                    cleared++;
                }
                if (Screen.class.isAssignableFrom(cls) && inst.isModifiableClass(cls)) {
                    try {
                        inst.retransformClasses(cls);
                        retransformed++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            WswzLog.get().info("死亡画面断根：package=" + enemyPkg + " 清静态类=" + cleared
                    + " 重变换Screen=" + retransformed);
        } catch (Throwable ignored) {
        }
    }

    private static Instrumentation instrumentation() {
        try {
            Instrumentation inst = WswzCoreAgent.inst();
            if (inst != null) {
                return inst;
            }
        } catch (Throwable ignored) {
        }
        try {
            return VoidRetransformer.obtainInstrumentation();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 用 Unsafe 不触发初始化地清空可疑类的静态渲染容器，防止下一帧继续画出来。 */
    private static boolean clearStaticGuiState(Class<?> cls) {
        if (UNSAFE == null) {
            return false;
        }
        boolean changed = false;
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (f.getType().isPrimitive()) {
                continue;
            }
            try {
                Object base = UNSAFE.staticFieldBase(f);
                long offset = UNSAFE.staticFieldOffset(f);
                Object val = UNSAFE.getObject(base, offset);
                if (val instanceof ArrayList<?> list) {
                    clearArrayListInPlace(list);
                    UNSAFE.putObject(base, offset, new ArrayList<>());
                    changed = true;
                } else if (val instanceof HashMap<?, ?> map) {
                    clearHashMapInPlace(map);
                    UNSAFE.putObject(base, offset, new HashMap<>());
                    changed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return changed;
    }

    private static void clearArrayListInPlace(ArrayList<?> list) {
        if (LIST_DATA_FIELD == null || LIST_SIZE_FIELD == null) {
            return;
        }
        try {
            long sizeOffset = UNSAFE.objectFieldOffset(LIST_SIZE_FIELD);
            long dataOffset = UNSAFE.objectFieldOffset(LIST_DATA_FIELD);
            Object[] data = (Object[]) UNSAFE.getObject(list, dataOffset);
            if (data != null) {
                for (int i = 0; i < data.length; i++) {
                    data[i] = null;
                }
            }
            UNSAFE.putInt(list, sizeOffset, 0);
        } catch (Throwable ignored) {
        }
    }

    private static void clearHashMapInPlace(HashMap<?, ?> map) {
        if (MAP_TABLE_FIELD == null || MAP_SIZE_FIELD == null) {
            return;
        }
        try {
            long tableOffset = UNSAFE.objectFieldOffset(MAP_TABLE_FIELD);
            long sizeOffset = UNSAFE.objectFieldOffset(MAP_SIZE_FIELD);
            Object[] table = (Object[]) UNSAFE.getObject(map, tableOffset);
            if (table != null) {
                for (int i = 0; i < table.length; i++) {
                    table[i] = null;
                }
            }
            UNSAFE.putInt(map, sizeOffset, 0);
        } catch (Throwable ignored) {
        }
    }

    /** 取前三段包名作为敌对模组边界（例如 com.enemy.modid.）；原版/本模组返回 null。 */
    private static String extractPackagePrefix(String className) {
        if (className == null) {
            return null;
        }
        for (String prefix : VANILLA_PREFIXES) {
            if (className.startsWith(prefix)) {
                return null;
            }
        }
        String[] parts = className.split("\\.");
        if (parts.length < 4) {
            return null;
        }
        return parts[0] + "." + parts[1] + "." + parts[2] + ".";
    }

    /** 世界重载时清空去重表。 */
    public static void clearState() {
        DONE.clear();
    }

    private static Unsafe getUnsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
