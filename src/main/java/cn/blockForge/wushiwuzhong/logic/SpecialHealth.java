package cn.blockforge.wushiwuzhong.logic;

import com.mojang.logging.LogUtils;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「自定义血条」压制器：把模组 Boss 自己那条血按到 0。
 *
 * <h2>为什么需要这一层</h2>
 * <p>有些模组 Boss 的存活状态压根不挂在原版的 {@code LivingEntity} 血量上——它们另开一条血条
 * （一个 {@code int}/{@code float} 字段，或者一个 {@code Map} 里的数值），自己的 {@code tick}
 * 里读那条血决定要不要死、要不要继续放技能。于是原版血条被摁到 0、{@code dead} 也置位了，
 * 它照样站着打人。</p>
 *
 * <p>这一层不去猜它叫什么名字、也不去改它的类文件，而是**在运行时按名字找它**：</p>
 * <ul>
 *   <li>只扫目标自己的类层级里**模组自己声明**的字段（碰到 {@code net.minecraft.} 就停手，
 *       绝不碰原版字段，免得把 {@code tickCount}、{@code airSupply} 之类按成 0）；</li>
 *   <li>只认名字里带 {@code health / hp / life / blood / vitality / hitpoint / shield} 的字段，
 *       并且排除 {@code time / tick / age / cooldown / max} 这类一看就不是当前血量、
 *       或者抹了会算出 NaN 的字段；</li>
 *   <li>{@code Map} 型的容器字段也扫一遍，键名符合上述规则的数值项同样按 0——这是为了照顾
 *       「属性表 / 状态表」式的血条实现；</li>
 *   <li>结果按类缓存，热路径上只是一次列表遍历 + 几次字段写，没有反射查找开销。</li>
 * </ul>
 *
 * <p>每刻按一次：模组要是每 tick 把血补回去，它补一次我们按一次，最后动手的永远是我们
 * （服务器刻的 END 阶段晚于实体 tick）。第一次命中时会在日志里打印命中的字段名，
 * 方便确认到底是哪条血条在顶着。</p>
 */
public final class SpecialHealth {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 名字里带这些词的字段算「血条」。 */
    private static final Set<String> TARGETS =
            Set.of("health", "hp", "life", "blood", "vitality", "hitpoint", "shield");

    /** 名字里带这些词的字段一律跳过：时间/计数/上限，按 0 只会坏事。 */
    private static final Set<String> BANS =
            Set.of("time", "tick", "age", "cooldown", "delay", "max", "invuln", "immortal",
                    "permanent", "temporary", "rate", "speed", "interval", "duration");

    /** 类 → 命中的血条字段，只算一次。 */
    private static final Map<Class<?>, List<Field>> CACHE = new ConcurrentHashMap<>();

    /** 已经打过日志的类，避免每刻刷屏。 */
    private static final Set<Class<?>> REPORTED = ConcurrentHashMap.newKeySet();

    private SpecialHealth() {
    }

    /**
     * 把这个实体身上所有「血条类」字段按 0。
     *
     * @return 本次真正被改写的字段数量（0 表示这个实体身上没找到血条字段）
     */
    public static int neuter(Entity entity) {
        if (entity == null) {
            return 0;
        }
        int changed = 0;
        List<String> names = null;
        for (Field field : healthFields(entity.getClass())) {
            try {
                Object value = field.get(entity);
                if (value == null) {
                    continue;
                }
                Class<?> type = field.getType();
                if (isNumeric(type)) {
                    double number = ((Number) value).doubleValue();
                    if (number != 0.0D) {
                        field.set(entity, zeroOf(type));
                        changed++;
                        if (names == null) {
                            names = new ArrayList<>();
                        }
                        names.add(field.getName());
                    }
                } else if (value instanceof Map<?, ?> map) {
                    int cleared = zeroMap(map);
                    if (cleared > 0) {
                        changed += cleared;
                        if (names == null) {
                            names = new ArrayList<>();
                        }
                        names.add(field.getName() + "[map]");
                    }
                }
            } catch (Throwable ignored) {
                // 只读字段、被别的模组替换过的字段类型：跳过，绝不因为一次压制失败就中断整条链。
            }
        }
        if (changed > 0 && REPORTED.add(entity.getClass())) {
            LOGGER.info("无始无终：在 {} 上按灭了自定义血条字段 {}", entity.getClass().getName(), names);
        }
        return changed;
    }

    /** 扫一遍命中的字段，看还有没有「大于 0」的残血（用于判断对方的血条是不是又被补回来了）。 */
    public static boolean hasLiveBar(Entity entity) {
        if (entity == null) {
            return false;
        }
        for (Field field : healthFields(entity.getClass())) {
            try {
                Object value = field.get(entity);
                if (!(value instanceof Number number) || !isNumeric(field.getType())) {
                    continue;
                }
                if (number.doubleValue() > 0.0D) {
                    return true;
                }
            } catch (Throwable ignored) {
                // 同 neuter：单字段失败不影响整体判定。
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 反射零件
    // ------------------------------------------------------------------

    private static List<Field> healthFields(Class<?> type) {
        return CACHE.computeIfAbsent(type, clazz -> {
            List<Field> found = new ArrayList<>();
            for (Class<?> current = clazz;
                 current != null && !current.getName().startsWith("net.minecraft.");
                 current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    if (!isHealthName(field.getName())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    found.add(field);
                }
            }
            return List.copyOf(found);
        });
    }

    private static boolean isHealthName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ban : BANS) {
            if (lower.contains(ban)) {
                return false;
            }
        }
        for (String target : TARGETS) {
            if (lower.contains(target)) {
                return true;
            }
        }
        return false;
    }

    private static int zeroMap(Map<?, ?> map) {
        if (map.isEmpty() || map.size() > 64) {
            return 0;
        }
        int cleared = 0;
        try {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object key = entry.getKey();
                Object value = entry.getValue();
                if (!(key instanceof String name) || !(value instanceof Number number)) {
                    continue;
                }
                if (!isHealthName(name) || number.doubleValue() == 0.0D) {
                    continue;
                }
                setMapValue(map, key, value.getClass());
                cleared++;
            }
        } catch (Throwable ignored) {
            // 只读 Map、并发修改：抓到就放弃这一项。
        }
        return cleared;
    }

    private static void setMapValue(Map<?, ?> map, Object key, Class<?> valueType) {
        Map<Object, Object> raw = (Map<Object, Object>) map;
        if (valueType == Integer.class) {
            raw.put(key, 0);
        } else if (valueType == Long.class) {
            raw.put(key, 0L);
        } else if (valueType == Short.class) {
            raw.put(key, (short) 0);
        } else if (valueType == Byte.class) {
            raw.put(key, (byte) 0);
        } else {
            raw.put(key, 0.0D);
        }
    }

    private static boolean isNumeric(Class<?> type) {
        return type == int.class || type == long.class || type == float.class || type == double.class
                || type == short.class || type == byte.class;
    }

    private static Object zeroOf(Class<?> type) {
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        return 0.0F;
    }
}
