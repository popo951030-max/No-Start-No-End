package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.mixin.LivingEntityAccess;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「把血量按到 0」这件事的最终形态（r20 增强版）。
 *
 * <p>吸收 mhzy、WswzRebuild、SilentLoveSwordTrial 及 MS-Mod-Doc 的精髓：</p>
 * <ol>
 *   <li><b>泛型反射定位血槽</b>：不再写死 {@code DATA_HEALTH_ID}，而是扫描目标全类继承树上的
 *       {@code static EntityDataAccessor<Float>} 字段，自适应任何自定义血槽；</li>
 *   <li><b>按名字调 setter</b>：沿目标类的继承链找出所有「名字像写血量、收一个数值参数」的方法，全部用 0 调一遍；</li>
 *   <li><b>直接改同步数据项 + Dirty 传播</b>：通过官方 setter 写入、并直写 {@code DataItem.value}，
 *       同时设置 dirty 位，确保客户端与服务端血条彻底归零；</li>
 *   <li><b>属性基值归零</b>：将非玩家目标的 {@code MAX_HEALTH} 基值置 0。</li>
 * </ol>
 */
public final class HealthRewrite {

    /** 名字里出现这些词就算「血量」。 */
    private static final String[] HEALTH_WORDS = {"health", "hitpoint", "vitality"};

    /** 写方法的动词前缀。 */
    private static final String[] SET_WORDS = {"set", "update", "apply", "write", "sync"};

    /** 读方法的动词前缀。 */
    private static final String[] GET_WORDS = {"get", "is", "read", "current", "fetch"};

    /** 名字里带这些词的一律排除：它们是计时/上限/伤害，不是当前血量。 */
    private static final String[] REJECT = {
            "max", "min", "time", "tick", "timer", "age", "delay", "cooldown", "rate", "speed",
            "interval", "duration", "damage", "permanent", "temp", "regen", "ratio", "percent",
            "scale", "modifier", "bonus", "limit", "cap", "threshold", "display", "bar", "last"
    };

    /** 类 → 该类的写血量方法。 */
    private static final Map<Class<?>, List<Method>> SETTERS = new ConcurrentHashMap<>();

    /** 类 → 该类的读血量方法。 */
    private static final Map<Class<?>, List<Method>> GETTERS = new ConcurrentHashMap<>();

    /** 类 → 该类识别出的所有健康值数据键。 */
    private static final Map<Class<?>, Set<EntityDataAccessor<?>>> ACCESSORS_BY_CLASS = new ConcurrentHashMap<>();

    /** 同步表字段与条目值字段的缓存（只解析一次）。 */
    private static Field syncedTable;
    private static Field dataItemValue;
    private static Field isDirtyField;
    private static boolean syncedResolved;

    private static final Object UNSAFE = resolveUnsafe();
    private static final Method UNSAFE_FIELD_OFFSET = resolveUnsafeMethod("objectFieldOffset", Field.class);
    private static final Method UNSAFE_PUT_OBJECT = resolveUnsafeMethod("putObject", Object.class, long.class, Object.class);

    private static Object defaultHealthAccessor;
    private static boolean accessorResolved;

    private HealthRewrite() {
    }

    /**
     * 血量归 0 的总入口：多通道全走一遍，绝不遗漏任何血槽。
     *
     * @return 这次真正走通的通道数
     */
    public static int zeroEverywhere(LivingEntity target) {
        if (target == null) {
            return 0;
        }
        int channels = 0;

        // 通道一：原版写入端
        try {
            target.setHealth(0.0F);
            channels++;
        } catch (Throwable ignored) {
            // 被模组重写成抛异常的也继续
        }

        // 通道二：按名字把它自己声明的写血量方法全调一遍
        if (invokeNamedSetters(target, 0.0F) > 0) {
            channels++;
        }

        // 通道三、四：同步表全血槽遍历写入（严格按序列化器类型分派，绝不把 Float 塞进 String 等非浮点槽位）
        Set<EntityDataAccessor<?>> accessors = getHealthAccessors(target);
        SynchedEntityData data = target.getEntityData();
        if (data != null && !accessors.isEmpty()) {
            for (EntityDataAccessor<?> key : accessors) {
                Object zeroValue = typedValueForAccessor(key, 0.0F);
                if (zeroValue == null) {
                    continue;
                }
                try {
                    data.set(castAccessor(key), zeroValue);
                    channels++;
                } catch (Throwable ignored) {
                }
                if (forceItemValue(data, key, zeroValue)) {
                    channels++;
                }
            }
        }

        // 通道五：重置非玩家的最大生命属性基值
        if (!(target instanceof Player)) {
            try {
                var maxAttr = target.getAttribute(Attributes.MAX_HEALTH);
                if (maxAttr != null && maxAttr.getBaseValue() > 0.0D) {
                    maxAttr.setBaseValue(0.0D);
                    channels++;
                }
            } catch (Throwable ignored) {
            }
        }

        // r38：这里不再碰 deathTime。zero() 在追查期每刻都会调，把死亡动画时钟每刻清零会让
        // 1.20.1 的 tickDeath()（++deathTime，>=20 才 remove(KILLED)）永远到不了 20：
        // 生物血量归 0、倒地，但服务端永不把它从世界移除，客户端就一直躺在原地。
        // deathTime 只在击杀入口首刀时归零（见 AttackHandler.execute）。
        return channels;
    }

    /**
     * 把同步表里某一格的 {@code DataItem.value} 字段直接写成给定值，并打上 dirty 标记。
     */
    private static boolean forceItemValue(SynchedEntityData data, EntityDataAccessor<?> key, Object value) {
        if (value == null) {
            return false;
        }
        try {
            Field table = syncedTable();
            if (table == null || !(table.get(data) instanceof Map<?, ?> map)) {
                return false;
            }
            Object item = map.get(key.getId());
            if (item == null) {
                return false;
            }
            Field valueField = dataItemValue();
            if (valueField == null) {
                return false;
            }
            valueField.setAccessible(true);
            Object current = valueField.get(item);
            if (current != null && !current.getClass().isInstance(value)) {
                Probe.resolveFail("forceItemValue.typeMismatch#" + key.getId(),
                        "expected=" + current.getClass().getSimpleName() + " actual=" + value.getClass().getSimpleName());
                return false;
            }
            if (!writeFieldObject(item, valueField, value)) {
                return false;
            }

            // 顺带触发 dirty 位，确保网络广播
            if (item instanceof SynchedEntityData.DataItem<?> dataItem) {
                dataItem.setDirty(true);
            }
            Field dirtyF = isDirtyField();
            if (dirtyF != null) {
                dirtyF.setBoolean(data, true);
            }
            return true;
        } catch (Throwable e) {
            Probe.resolveFail("forceItemValue", e.getMessage());
            return false;
        }
    }

    private static boolean writeFieldObject(Object owner, Field field, Object value) {
        try {
            field.set(owner, value);
            return true;
        } catch (Throwable ignored) {
        }
        if (UNSAFE != null && UNSAFE_FIELD_OFFSET != null && UNSAFE_PUT_OBJECT != null) {
            try {
                long offset = (Long) UNSAFE_FIELD_OFFSET.invoke(UNSAFE, field);
                UNSAFE_PUT_OBJECT.invoke(UNSAFE, owner, offset, value);
                return true;
            } catch (Throwable e) {
                Probe.resolveFail("writeFieldObject." + field.getName(), e.getMessage());
            }
        }
        return false;
    }

    /**
     * 判断某个 accessor 是否为该实体的生命值数据槽。
     */
    public static boolean isHealthAccessor(LivingEntity entity, EntityDataAccessor<?> accessor) {
        if (accessor == null) {
            return false;
        }
        EntityDataAccessor<?> def = defaultHealthAccessor();
        if (def != null && def.getId() == accessor.getId()) {
            return true;
        }
        return getHealthAccessors(entity).contains(accessor);
    }

    /**
     * 获取指定实体类链上的所有健康值 accessor。
     */
    public static Set<EntityDataAccessor<?>> getHealthAccessors(LivingEntity entity) {
        if (entity == null) {
            EntityDataAccessor<?> def = defaultHealthAccessor();
            return def != null ? Set.of(def) : Set.of();
        }
        return ACCESSORS_BY_CLASS.computeIfAbsent(entity.getClass(), HealthRewrite::findHealthAccessors);
    }

    private static Set<EntityDataAccessor<?>> findHealthAccessors(Class<?> clazz) {
        Set<EntityDataAccessor<?>> result = new HashSet<>();
        EntityDataAccessor<?> def = defaultHealthAccessor();
        if (def != null) {
            result.add(def);
        }

        // 仅扫描模组自身继承层（LivingEntity.DATA_HEALTH_ID 已在上方加入），避免误抓原版 Entity.DATA_AIR_SUPPLY_ID 等非血槽
        for (Class<?> current = clazz; isModClass(current); current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (!EntityDataAccessor.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                String name = field.getName().toUpperCase(Locale.ROOT);
                boolean hasHealthName = (name.contains("HEALTH") || name.contains("HP") || name.contains("VITALITY"))
                        && !name.contains("MAX") && !name.contains("LIMIT") && !name.contains("CAP")
                        && !name.contains("AIR") && !name.contains("TIME") && !name.contains("TICK")
                        && !name.contains("COUNT") && !name.contains("COLOR") && !name.contains("INVUL")
                        && !name.contains("ABSORPTION") && !name.contains("ARMOR");
                boolean matches = hasHealthName;
                // 泛型参数检查: Float/Double 默认放行（排除显式非血量字段）；Integer 必须同时命中健康字段名，防止误把氧气/阶段/计时器当血条
                if (!matches && field.getGenericType() instanceof ParameterizedType pt) {
                    Type[] args = pt.getActualTypeArguments();
                    if (args.length > 0) {
                        String argName = args[0].getTypeName();
                        boolean isFloatLike = args[0] == Float.class || "java.lang.Float".equals(argName)
                                || args[0] == Double.class || "java.lang.Double".equals(argName);
                        if (isFloatLike && !hasRejectWord(field.getName().toLowerCase(Locale.ROOT))) {
                            matches = true;
                        }
                    }
                }
                if (matches) {
                    try {
                        field.setAccessible(true);
                        Object val = field.get(null);
                        if (val instanceof EntityDataAccessor<?> acc) {
                            if (isNumericSerializer(acc.getSerializer())) {
                                result.add(acc);
                            } else {
                                Probe.resolveFail("findHealthAccessors.skipNonNumeric#" + acc.getId(),
                                        clazz.getSimpleName() + "." + field.getName());
                            }
                        }
                    } catch (Throwable e) {
                        Probe.resolveFail("findHealthAccessors." + field.getName(), e.getMessage());
                    }
                }
            }
        }
        return Set.copyOf(result);
    }

    /** 三条独立通道把血读回来，用一条字符串报出去（判定「它的血到底存在哪」）。 */
    public static String readout(LivingEntity target) {
        if (target == null) {
            return "n/a";
        }
        String api;
        try {
            api = Float.toString(target.getHealth());
        } catch (Throwable failure) {
            api = "!" + failure.getClass().getSimpleName();
        }
        String synced = "n/a";
        String raw = "n/a";
        try {
            EntityDataAccessor<?> key = defaultHealthAccessor();
            SynchedEntityData data = target.getEntityData();
            if (key != null && data != null) {
                Object value = data.get(castAccessor(key));
                synced = value instanceof Number number ? number.toString() : String.valueOf(value);
                Field table = syncedTable();
                Field valueField = dataItemValue();
                if (table != null && valueField != null && table.get(data) instanceof Map<?, ?> map) {
                    Object item = map.get(key.getId());
                    if (item != null) {
                        valueField.setAccessible(true);
                        Object inner = valueField.get(item);
                        raw = inner instanceof Number number ? number.toString() : String.valueOf(inner);
                    } else {
                        raw = "noItem";
                    }
                }
            }
        } catch (Throwable failure) {
            raw = "!" + failure.getClass().getSimpleName();
        }
        return "getHealth=" + api + " synced=" + synced + " raw=" + raw;
    }

    /** {@code SynchedEntityData.get/set} 收了泛型，这里统一做一次裸类型转换。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static EntityDataAccessor castAccessor(EntityDataAccessor<?> key) {
        return (EntityDataAccessor) key;
    }

    /**
     * 只读同步表的两条底层通道，<b>绝不调用 {@code getHealth()}</b>。
     */
    public static String rawReadout(LivingEntity target) {
        if (target == null) {
            return "raw=n/a";
        }
        String synced = "n/a";
        String raw = "n/a";
        try {
            EntityDataAccessor<?> key = defaultHealthAccessor();
            SynchedEntityData data = target.getEntityData();
            if (key != null && data != null) {
                Object value = data.get(castAccessor(key));
                synced = value instanceof Number number ? number.toString() : String.valueOf(value);
                Field table = syncedTable();
                Field valueField = dataItemValue();
                if (table != null && valueField != null && table.get(data) instanceof Map<?, ?> map) {
                    Object item = map.get(key.getId());
                    if (item != null) {
                        valueField.setAccessible(true);
                        Object inner = valueField.get(item);
                        raw = inner instanceof Number number ? number.toString() : String.valueOf(inner);
                    } else {
                        raw = "noItem";
                    }
                }
            }
        } catch (Throwable failure) {
            raw = "!" + failure.getClass().getSimpleName();
        }
        return "synced=" + synced + " raw=" + raw;
    }

    /**
     * 把目标的血量从所有已知通道按到 0。
     *
     * @return 写完回读时仍然读到的最大值；返回 0 表示三条通道全部生效
     */
    public static float zero(LivingEntity target) {
        if (target == null) {
            return 0.0F;
        }
        zeroEverywhere(target);
        return peakNamedHealth(target);
    }

    // ------------------------------------------------------------------
    // 防守端：把持剑者的血顶回去
    // ------------------------------------------------------------------

    /**
     * 把血量顶到至少 {@code floor}。
     */
    public static void restore(LivingEntity target, float floor) {
        if (target == null || floor <= 0.0F) {
            return;
        }
        target.deathTime = 0;
        target.hurtTime = 0;
        target.hurtDuration = 0;
        try {
            LivingEntityAccess access = (LivingEntityAccess) (Object) target;
            access.wushiwuzhong$setDead(false);
        } catch (Throwable ignored) {
        }
        try {
            target.setHealth(floor);
        } catch (Throwable ignored) {
        }
        invokeNamedSetters(target, floor);
        Set<EntityDataAccessor<?>> accessors = getHealthAccessors(target);
        SynchedEntityData data = target.getEntityData();
        if (data != null && !accessors.isEmpty()) {
            for (EntityDataAccessor<?> key : accessors) {
                Object typed = typedValueForAccessor(key, floor);
                if (typed == null) {
                    continue;
                }
                try {
                    touchSynced(data, key, typed);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 通道二：按名字调 setter
    // ------------------------------------------------------------------

    /** 把目标类链上所有「名字像写血量、收一个数值参数」的方法用给定值调一遍。 */
    public static int invokeNamedSetters(LivingEntity target, float value) {
        int called = 0;
        for (Method method : SETTERS.computeIfAbsent(target.getClass(), HealthRewrite::findSetters)) {
            try {
                Class<?> kind = method.getParameterTypes()[0];
                Object argument;
                if (kind == float.class || kind == Float.class) {
                    argument = value;
                } else if (kind == double.class || kind == Double.class) {
                    argument = (double) value;
                } else if (kind == int.class || kind == Integer.class) {
                    argument = (int) value;
                } else if (kind == long.class || kind == Long.class) {
                    argument = (long) value;
                } else if (kind == short.class || kind == Short.class) {
                    argument = (short) value;
                } else {
                    continue;
                }
                method.setAccessible(true);
                method.invoke(target, argument);
                called++;
            } catch (Throwable ignored) {
            }
        }
        return called;
    }

    private static List<Method> findSetters(Class<?> type) {
        List<Method> found = new ArrayList<>();
        for (Class<?> owner = type; isModClass(owner); owner = owner.getSuperclass()) {
            for (Method method : owner.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 1) {
                    continue;
                }
                if (!isNumeric(method.getParameterTypes()[0])) {
                    continue;
                }
                String name = method.getName().toLowerCase(Locale.ROOT);
                if ("m_21153_".equals(name)) {
                    found.add(method);
                    continue;
                }
                if (!hasHealthWord(name) || hasRejectWord(name)) {
                    continue;
                }
                if (!startsWithAny(name, SET_WORDS) && !name.contains("sethp")) {
                    continue;
                }
                found.add(method);
            }
        }
        return List.copyOf(found);
    }

    // ------------------------------------------------------------------
    // 通道三：直接改同步数据项
    // ------------------------------------------------------------------

    /** 把 {@code SynchedEntityData} 里那一格血量写成 0，绕过任何 {@code setHealth} 重写。 */
    public static boolean zeroSyncedHealth(LivingEntity target) {
        Set<EntityDataAccessor<?>> accessors = getHealthAccessors(target);
        if (accessors.isEmpty()) {
            return false;
        }
        try {
            SynchedEntityData data = target.getEntityData();
            if (data == null) {
                return false;
            }
            for (EntityDataAccessor<?> key : accessors) {
                Object zeroValue = typedValueForAccessor(key, 0.0F);
                if (zeroValue != null) {
                    touchSynced(data, key, zeroValue);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNumericSerializer(EntityDataSerializer<?> serializer) {
        return serializer == EntityDataSerializers.FLOAT || serializer == EntityDataSerializers.INT;
    }

    private static Object typedValueForAccessor(EntityDataAccessor<?> key, float floatValue) {
        if (key == null) {
            return null;
        }
        EntityDataSerializer<?> serializer = key.getSerializer();
        if (serializer == EntityDataSerializers.FLOAT) {
            return floatValue;
        }
        if (serializer == EntityDataSerializers.INT) {
            return (int) floatValue;
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void touchSynced(SynchedEntityData data, EntityDataAccessor<?> key, Object value) {
        try {
            data.set((EntityDataAccessor) key, value);
            return;
        } catch (Throwable ignored) {
        }
        forceItemValue(data, key, value);
    }

    // ------------------------------------------------------------------
    // 回读校验
    // ------------------------------------------------------------------

    /** 把它自己声明的读血量方法全调一遍，返回读到的最大值（0 表示它自己也只能读到 0 了）。 */
    public static float peakNamedHealth(LivingEntity target) {
        float peak = 0.0F;
        for (Method method : GETTERS.computeIfAbsent(target.getClass(), HealthRewrite::findGetters)) {
            try {
                method.setAccessible(true);
                Object result = method.invoke(target);
                float value = result instanceof Number number ? number.floatValue() : 0.0F;
                if (value > peak) {
                    peak = value;
                }
            } catch (Throwable ignored) {
            }
        }
        return peak;
    }

    private static List<Method> findGetters(Class<?> type) {
        List<Method> found = new ArrayList<>();
        for (Class<?> owner = type; isModClass(owner); owner = owner.getSuperclass()) {
            for (Method method : owner.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0) {
                    continue;
                }
                if (!isNumeric(method.getReturnType())) {
                    continue;
                }
                String name = method.getName().toLowerCase(Locale.ROOT);
                if ("m_21223_".equals(name)) {
                    found.add(method);
                    continue;
                }
                if (!hasHealthWord(name) || hasRejectWord(name)) {
                    continue;
                }
                if (!startsWithAny(name, GET_WORDS) && !name.contains("hp")) {
                    continue;
                }
                found.add(method);
            }
        }
        return List.copyOf(found);
    }

    // ------------------------------------------------------------------
    // 名字判定与字段解析
    // ------------------------------------------------------------------

    /** 只扫模组自己声明的类：遇到原版 / JDK / 第三方基础库就停手，一个原版方法都不碰。 */
    private static boolean isModClass(Class<?> type) {
        if (type == null || type == Object.class) {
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
                && !type.isEnum();
    }

    private static boolean hasHealthWord(String name) {
        for (String word : HEALTH_WORDS) {
            if (name.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRejectWord(String name) {
        for (String word : REJECT) {
            if (name.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithAny(String name, String[] prefixes) {
        for (String prefix : prefixes) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNumeric(Class<?> kind) {
        return kind == float.class || kind == Float.class
                || kind == double.class || kind == Double.class
                || kind == int.class || kind == Integer.class
                || kind == long.class || kind == Long.class
                || kind == short.class || kind == Short.class;
    }

    /** 取 {@code LivingEntity.DATA_HEALTH_ID}（SRG {@code f_20961_}）。 */
    public static EntityDataAccessor<?> defaultHealthAccessor() {
        if (!accessorResolved) {
            accessorResolved = true;
            for (String name : new String[]{"f_20961_", "DATA_HEALTH_ID"}) {
                try {
                    Field field = LivingEntity.class.getDeclaredField(name);
                    field.setAccessible(true);
                    defaultHealthAccessor = field.get(null);
                    break;
                } catch (Throwable ignored) {
                }
            }
        }
        return defaultHealthAccessor instanceof EntityDataAccessor<?> accessor ? accessor : null;
    }

    private static Field syncedTable() {
        resolveSynced();
        return syncedTable;
    }

    private static Field dataItemValue() {
        resolveSynced();
        return dataItemValue;
    }

    private static Field isDirtyField() {
        resolveSynced();
        return isDirtyField;
    }

    private static void resolveSynced() {
        if (syncedResolved) {
            return;
        }
        syncedResolved = true;
        for (String name : new String[]{"f_135345_", "itemsById", "items"}) {
            try {
                Field field = SynchedEntityData.class.getDeclaredField(name);
                field.setAccessible(true);
                syncedTable = field;
                break;
            } catch (Throwable ignored) {
            }
        }
        for (String name : new String[]{"f_135391_", "value"}) {
            try {
                Field field = SynchedEntityData.DataItem.class.getDeclaredField(name);
                field.setAccessible(true);
                dataItemValue = field;
                break;
            } catch (Throwable ignored) {
            }
        }
        for (String name : new String[]{"f_135348_", "isDirty"}) {
            try {
                Field field = SynchedEntityData.class.getDeclaredField(name);
                field.setAccessible(true);
                isDirtyField = field;
                break;
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object resolveUnsafe() {
        try {
            Class<?> type = Class.forName("sun.misc.Unsafe");
            Field field = type.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method resolveUnsafeMethod(String name, Class<?>... parameters) {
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
