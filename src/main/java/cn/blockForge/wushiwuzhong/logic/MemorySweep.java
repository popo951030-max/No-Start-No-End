package cn.blockforge.wushiwuzhong.logic;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 值匹配式的「血量抹除」：不认识你的字段名，只认识你的数值。
 *
 * <h2>为什么还要多这一层</h2>
 * <p>{@link SpecialHealth} 是按<b>名字</b>找血条的（字段名里得有 health / hp / life …）。
 * 诡厄巫法：启示录 的亚波伦（下界型态）不吃这一套：它的血存在自己命名的字段里，
 * 甚至可能是 {@code Map} 或数组里的某一格，名字上看不出任何「血」的痕迹。
 * 于是走另一条通用路线：<b>先读 {@code getHealth()} / {@code getMaxHealth()}，
 * 再把目标身上所有「值等于这两个数」的数值字段全部改成 0</b>。</p>
 *
 * <p>这不需要知道它叫什么，也不需要反编译它——只要它把「当前血量」存在某个数值槽里，
 * 那个槽的值就必然等于读出来的血量；把同值的槽全清零，它自己下一次读血就是 0，
 * 它自己的死亡判定就会走它自己的死法。这就是「堆扫描」在小范围内的实用形态。</p>
 *
 * <h2>安全边界</h2>
 * <ul>
 *   <li>只扫<b>模组自己声明</b>的类（类名以 {@code net.minecraft.} / {@code java.} /
 *       {@code com.mojang.} 开头就停），原版字段一个都不碰；</li>
 *   <li>只认「值恰好等于当前血量或最大血量」的数值槽，别的数字不动；</li>
 *   <li>名字里带 {@code time / tick / age / cooldown / delay / pos / rot / x / y / z / scale}
 *       的一律跳过，免得把位置、动画计时之类按成 0 把客户端搞崩；</li>
 *   <li>写入优先走反射；反射因 {@code final} 失败时，回退到 {@code sun.misc.Unsafe}
 *       的字段偏移写入（只在写到 final 字段时才用，正常路径不依赖 Unsafe）；</li>
 *   <li>另有一小步：把模组自己声明的 {@code boolean} 无敌/免伤开关（名字里带
 *       {@code invuln / immortal / godmode / immune / untouchable}）置 {@code false}。</li>
 * </ul>
 */
public final class MemorySweep {

    /** 数值相等判定的容差：浮点血条经常是 646.0001 这种。 */
    private static final double EPSILON = 0.01D;

    /** 允许深入到 Context/Lambda/Atomic 等嵌套包装对象内部（最多 4 层，受已访问数量上限保护）。 */
    private static final int MAX_DEPTH = 4;

    /** 单次扫堆最多深入的嵌套对象数，防止超大对象图拖慢服务器刻。 */
    private static final int MAX_VISITED = 128;

    /** 数组/Maps 的扫描上限，防止碰到巨大的表拖慢服务器刻。 */
    private static final int CONTAINER_LIMIT = 256;

    /** 名字里带这些词的一律不碰：时间、坐标、朝向、缩放（不再含单字母 x/y/z，避免误伤 vitality/entity/max/ctx）。 */
    private static final String[] SKIP =
            {"time", "tick", "age", "cooldown", "delay", "pos", "rot", "scale",
                    "width", "height", "size", "count"};

    /** 仅在精确匹配或分隔符边界时跳过的纯坐标字段名。 */
    private static final String[] COORD_NAMES = {"x", "y", "z", "xo", "yo", "zo", "xold", "yold", "zold"};

    /** 无敌/免伤开关的名字特征。 */
    private static final String[] FLAGS =
            {"invuln", "immortal", "godmode", "god_mode", "immune", "untouchable", "undying"};

    private static final Object UNSAFE = unsafe();
    private static final Method FIELD_OFFSET = unsafeMethod("objectFieldOffset", Field.class);
    private static final Method PUT_INT = unsafeMethod("putInt", Object.class, long.class, int.class);
    private static final Method PUT_LONG = unsafeMethod("putLong", Object.class, long.class, long.class);
    private static final Method PUT_SHORT = unsafeMethod("putShort", Object.class, long.class, short.class);
    private static final Method PUT_BYTE = unsafeMethod("putByte", Object.class, long.class, byte.class);
    private static final Method PUT_FLOAT = unsafeMethod("putFloat", Object.class, long.class, float.class);
    private static final Method PUT_DOUBLE = unsafeMethod("putDouble", Object.class, long.class, double.class);
    private static final Method PUT_OBJECT = unsafeMethod("putObject", Object.class, long.class, Object.class);

    private MemorySweep() {
    }

    /**
     * 把这个实体身上「等于当前血量 / 最大血量」的数值槽全部清零，并把无敌开关关掉。
     *
     * @return 本次真正改写的槽位数量
     */
    public static int erase(Entity entity) {
        if (!(entity instanceof LivingEntity living)) {
            return 0;
        }
        double health = living.getHealth();
        double max = living.getMaxHealth();
        double[] wanted = {health, max};
        int hits = 0;
        try {
            hits += sweep(living, living.getClass(), living, wanted, 0, new IdentityHashMap<>());
        } catch (Throwable ignored) {
            // 扫描是尽力而为：任何一步炸了都只影响这一层。
        }
        try {
            hits += clearFlags(living, living.getClass(), living, 0, new IdentityHashMap<>());
        } catch (Throwable ignored) {
            // 同上。
        }
        // 第三刀：同步数据表。原版血量就活在这里（`SynchedEntityData` 的 Float 项），
        // 模组自己的血条也常常是一个 EntityDataAccessor，所以这一层必须扫。
        try {
            hits += wipeSynced(living, wanted);
        } catch (Throwable ignored) {
            // 同步表结构变了就放弃这一层，不影响前两层。
        }
        return hits;
    }

    /**
     * 抹同步数据表里等于血量的数值项。
     *
     * <p>1.20.1 的 {@code getHealth()} 就是读 {@code SynchedEntityData} 里的 {@code Float} 项，
     * 所以这一刀是真正意义上的「把血改成 0」；模组自己开的 {@code EntityDataAccessor<Float>}
     * 也会被同一套规则命中。</p>
     */
    private static int wipeSynced(net.minecraft.world.entity.Entity entity, double[] wanted) {
        Object data = entity.getEntityData();
        if (data == null) {
            return 0;
        }
        java.lang.reflect.Field items = syncedTable();
        if (items == null) {
            return 0;
        }
        Object tableValue;
        try {
            tableValue = items.get(data);
        } catch (Throwable ignored) {
            return 0;
        }
        if (!(tableValue instanceof Map<?, ?> table)) {
            return 0;
        }
        java.lang.reflect.Field valueField = dataItemValue();
        if (valueField == null) {
            return 0;
        }
        int hits = 0;
        for (Object item : table.values()) {
            if (item == null) {
                continue;
            }
            try {
                Object value = valueField.get(item);
                if (value instanceof Number number && matches(number.doubleValue(), wanted)
                        && write(item, valueField, zeroOf(value.getClass()))) {
                    hits++;
                }
            } catch (Throwable ignored) {
                // 单个同步项读不了就跳过。
            }
        }
        return hits;
    }

    private static java.lang.reflect.Field syncedTable() {
        for (String name : new String[]{"f_135345_", "itemsById", "items"}) {
            try {
                java.lang.reflect.Field field = net.minecraft.network.syncher.SynchedEntityData.class
                        .getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable ignored) {
                // 换下一个名字
            }
        }
        return null;
    }

    private static java.lang.reflect.Field dataItemValue() {
        for (String name : new String[]{"f_135391_", "value"}) {
            try {
                java.lang.reflect.Field field = net.minecraft.network.syncher.SynchedEntityData.DataItem.class
                        .getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable ignored) {
                // 换下一个名字
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 数值槽清零
    // ------------------------------------------------------------------

    private static int sweep(Object owner, Class<?> type, Object root, double[] wanted, int depth,
                             IdentityHashMap<Object, Boolean> seen) {
        if (owner == null || type == null || depth > MAX_DEPTH || scanStop(type) || seen.size() >= MAX_VISITED) {
            return 0;
        }
        if (seen.put(owner, Boolean.TRUE) != null) {
            return 0;
        }
        int hits = 0;
        for (Class<?> c = type; c != null && !scanStop(c); c = c.getSuperclass()) {
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field field : fields) {
                int mod = field.getModifiers();
                if (Modifier.isStatic(mod) || skipName(field.getName())) {
                    continue;
                }
                Class<?> fieldType = field.getType();
                try {
                    if (!field.trySetAccessible()) {
                        continue;
                    }
                    if (isNumeric(fieldType)) {
                        Object value = field.get(owner);
                        if (value instanceof Number number && matches(number.doubleValue(), wanted)) {
                            Class<?> targetType = fieldType.isPrimitive() ? fieldType : number.getClass();
                            if (write(owner, field, zeroOf(targetType))) {
                                hits++;
                            }
                        }
                    } else if (fieldType.isArray()) {
                        hits += sweepArray(field.get(owner), wanted);
                    } else if (Map.class.isAssignableFrom(fieldType)) {
                        hits += sweepMap(field.get(owner), wanted);
                    } else {
                        Object nested = field.get(owner);
                        if (nested == null) {
                            continue;
                        }
                        if (nested instanceof Number number) {
                            if (matches(number.doubleValue(), wanted) && write(owner, field, zeroOf(number.getClass()))) {
                                hits++;
                            }
                        } else if (nested instanceof AtomicInteger ai) {
                            if (matches(ai.get(), wanted)) {
                                ai.set(0);
                                hits++;
                            }
                        } else if (nested instanceof AtomicLong al) {
                            if (matches(al.get(), wanted)) {
                                al.set(0L);
                                hits++;
                            }
                        } else if (nested instanceof AtomicReference<?> ref) {
                            Object inner = ref.get();
                            if (inner instanceof Number num && matches(num.doubleValue(), wanted)) {
                                @SuppressWarnings("unchecked")
                                AtomicReference<Object> rawRef = (AtomicReference<Object>) ref;
                                rawRef.set(zeroOf(num.getClass()));
                                hits++;
                            } else if (inner != null && depth < MAX_DEPTH && canRecurseRuntime(inner, root, seen)) {
                                hits += sweep(inner, inner.getClass(), root, wanted, depth + 1, seen);
                            }
                        } else if (nested instanceof Collection<?> col) {
                            hits += sweepCollection(col, root, wanted, depth, seen);
                        } else if (depth < MAX_DEPTH && canRecurseRuntime(nested, root, seen)) {
                            hits += sweep(nested, nested.getClass(), root, wanted, depth + 1, seen);
                        }
                    }
                } catch (Throwable ignored) {
                    // 单个字段读不了就跳过，不影响其它字段。
                }
            }
        }
        return hits;
    }

    private static int sweepCollection(Collection<?> col, Object root, double[] wanted, int depth,
                                       IdentityHashMap<Object, Boolean> seen) {
        if (col == null || col.isEmpty() || col.size() > 64) {
            return 0;
        }
        int hits = 0;
        if (col instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                Object elem = list.get(i);
                if (elem instanceof Number num && matches(num.doubleValue(), wanted)) {
                    try {
                        @SuppressWarnings("unchecked")
                        List<Object> mutable = (List<Object>) list;
                        mutable.set(i, zeroOf(num.getClass()));
                        hits++;
                    } catch (Throwable ignored) {
                    }
                } else if (elem != null && depth < MAX_DEPTH && canRecurseRuntime(elem, root, seen)) {
                    hits += sweep(elem, elem.getClass(), root, wanted, depth + 1, seen);
                }
            }
            return hits;
        }
        for (Object elem : col) {
            if (elem != null && depth < MAX_DEPTH && canRecurseRuntime(elem, root, seen)) {
                hits += sweep(elem, elem.getClass(), root, wanted, depth + 1, seen);
            }
        }
        return hits;
    }

    /** 数值数组：把等于血量的格子按 0。 */
    private static int sweepArray(Object array, double[] wanted) {
        if (array == null) {
            return 0;
        }
        int hits = 0;
        int length = Math.min(Array.getLength(array), CONTAINER_LIMIT);
        for (int i = 0; i < length; i++) {
            Object value = Array.get(array, i);
            if (!(value instanceof Number number) || !matches(number.doubleValue(), wanted)) {
                continue;
            }
            Class<?> component = array.getClass().getComponentType();
            try {
                Array.set(array, i, zeroOf(component));
                hits++;
            } catch (Throwable ignored) {
                // 单个格子写不进去就跳过。
            }
        }
        return hits;
    }

    /** 小 Map：把等于血量的数值项按 0（不关心键叫什么）。 */
    private static int sweepMap(Object map, double[] wanted) {
        if (!(map instanceof Map<?, ?> values) || values.isEmpty() || values.size() > 64) {
            return 0;
        }
        int hits = 0;
        try {
            for (Map.Entry<?, ?> entry : values.entrySet()) {
                Object raw = entry.getValue();
                if (!(raw instanceof Number number) || !matches(number.doubleValue(), wanted)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<Object, Object> mutable = (Map<Object, Object>) values;
                mutable.put(entry.getKey(), zeroOf(raw.getClass()));
                hits++;
            }
        } catch (Throwable ignored) {
            // 只读 Map：放弃。
        }
        return hits;
    }

    // ------------------------------------------------------------------
    // 无敌开关
    // ------------------------------------------------------------------

    private static int clearFlags(Object owner, Class<?> type, Object root, int depth,
                                  IdentityHashMap<Object, Boolean> seen) {
        if (owner == null || type == null || depth > MAX_DEPTH || scanStop(type)) {
            return 0;
        }
        if (seen.put(root, Boolean.TRUE) != null) {
            return 0;
        }
        int hits = 0;
        for (Class<?> c = type; c != null && !scanStop(c); c = c.getSuperclass()) {
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field field : fields) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != boolean.class) {
                    continue;
                }
                String name = field.getName().toLowerCase(Locale.ROOT);
                boolean wanted = false;
                for (String flag : FLAGS) {
                    if (name.contains(flag)) {
                        wanted = true;
                        break;
                    }
                }
                if (!wanted) {
                    continue;
                }
                try {
                    if (!field.trySetAccessible()) {
                        continue;
                    }
                    if (Boolean.TRUE.equals(field.get(owner)) && write(owner, field, Boolean.FALSE)) {
                        hits++;
                    }
                } catch (Throwable ignored) {
                    // 单个开关读不了就跳过。
                }
            }
        }
        return hits;
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static boolean matches(double value, double[] wanted) {
        if (value == 0.0D) {
            return false;
        }
        for (double target : wanted) {
            if (target > 0.0D && Math.abs(value - target) <= EPSILON) {
                return true;
            }
        }
        return false;
    }

    private static boolean skipName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String coord : COORD_NAMES) {
            if (lower.equals(coord) || lower.endsWith("_" + coord) || lower.startsWith(coord + "_")) {
                return true;
            }
        }
        for (String token : SKIP) {
            if (lower.equals(token) || lower.startsWith(token) || lower.endsWith(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean scanStop(Class<?> type) {
        if (type == null || type.isEnum()) {
            return true;
        }
        String name = type.getName();
        return name.startsWith("net.minecraft.") || name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("com.mojang.") || name.startsWith("org.slf4j.")
                || name.startsWith("it.unimi.") || name.startsWith("sun.") || name.startsWith("com.sun.")
                || name.startsWith("jdk.") || name.startsWith("io.netty.")
                || name.startsWith("org.apache.") || name.startsWith("org.lwjgl.")
                || name.startsWith("com.google.");
    }

    private static boolean canRecurseRuntime(Object nested, Object root, IdentityHashMap<Object, Boolean> seen) {
        if (nested == null || nested == root || seen.containsKey(nested) || seen.size() >= MAX_VISITED) {
            return false;
        }
        if (nested instanceof Entity || nested instanceof Level) {
            return false;
        }
        Class<?> type = nested.getClass();
        return !type.isPrimitive() && !type.isArray() && !type.isEnum() && !scanStop(type);
    }

    private static boolean isNumeric(Class<?> type) {
        return type == int.class || type == long.class || type == float.class || type == double.class
                || type == short.class || type == byte.class
                || type == Integer.class || type == Long.class || type == Float.class
                || type == Double.class || type == Short.class || type == Byte.class
                || type == Number.class;
    }

    private static Object zeroOf(Class<?> type) {
        if (type == int.class || type == Integer.class) {
            return 0;
        }
        if (type == long.class || type == Long.class) {
            return 0L;
        }
        if (type == short.class || type == Short.class) {
            return (short) 0;
        }
        if (type == byte.class || type == Byte.class) {
            return (byte) 0;
        }
        if (type == double.class || type == Double.class) {
            return 0.0D;
        }
        return 0.0F;
    }

    /** 先反射写；反射因 final 之类失败时回退 Unsafe 偏移写。 */
    private static boolean write(Object owner, Field field, Object value) {
        try {
            field.set(owner, value);
            return true;
        } catch (Throwable ignored) {
            // 落到 Unsafe。
        }
        if (UNSAFE == null || FIELD_OFFSET == null) {
            return false;
        }
        try {
            long offset = (Long) FIELD_OFFSET.invoke(UNSAFE, field);
            if (field.getType() == int.class) {
                PUT_INT.invoke(UNSAFE, owner, offset, ((Number) value).intValue());
            } else if (field.getType() == long.class) {
                PUT_LONG.invoke(UNSAFE, owner, offset, ((Number) value).longValue());
            } else if (field.getType() == short.class) {
                PUT_SHORT.invoke(UNSAFE, owner, offset, ((Number) value).shortValue());
            } else if (field.getType() == byte.class) {
                PUT_BYTE.invoke(UNSAFE, owner, offset, ((Number) value).byteValue());
            } else if (field.getType() == float.class) {
                PUT_FLOAT.invoke(UNSAFE, owner, offset, ((Number) value).floatValue());
            } else if (field.getType() == double.class) {
                PUT_DOUBLE.invoke(UNSAFE, owner, offset, ((Number) value).doubleValue());
            } else if (PUT_OBJECT != null) {
                PUT_OBJECT.invoke(UNSAFE, owner, offset, value);
            } else {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object unsafe() {
        try {
            Class<?> type = Class.forName("sun.misc.Unsafe");
            Field field = type.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method unsafeMethod(String name, Class<?>... parameters) {
        if (UNSAFE == null) {
            return null;
        }
        try {
            Method method = UNSAFE.getClass().getMethod(name, parameters);
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
