package cn.blockforge.wushiwuzhong.logic;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * 把实体从服务端的「实体登记表」里真正注销。
 *
 * <p>只调 {@code remove(KILLED)} / {@code setRemoved} / {@code discard} 是不够的：这三步
 * 只写「已移除」标记，服务端替身表（{@code EntityLookup}，也就是 {@code level.getEntity(uuid)}
 * 查的那张表）和每刻的 tick 名单（{@code EntityTickList}）里还留着它。于是会出现最糟的情况——
 * 生物血量归 0、{@code dead} 也置位了，却仍然每刻被调度、仍然放技能、仍然回血，
 * 用 {@code level.getEntity} 还能查到它（Goety 的使徒就是这样）。</p>
 *
 * <p>原版自己摘实体走的是 {@code PersistentEntitySectionManager} 的两条收尾动作：</p>
 * <ul>
 *   <li>{@code stopTicking(entity)} → 回调 {@code onTickingEnd} → 从 {@code EntityTickList} 删除；</li>
 *   <li>{@code stopTracking(entity)} → 回调 {@code onTrackingEnd}（摘区块追踪、清 AI 索敌）
 *       并额外调 {@code EntityLookup.remove(entity)}，把 byUuid / byId 两条索引一起清掉。</li>
 * </ul>
 *
 * <p>这两个方法是包级私有的，模组拿不到，所以这里用反射按下标找（SRG 名优先，
 * 找不到再试官方名）。万一它们没找着、或者调用完还查得到，就退到最后一手：
 * 直接按字段名把 byUuid / byId / tick 名单 / 区块段存储里的引用逐个删掉。</p>
 */
public final class EntityTable {

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private static final Method STOP_TICKING = method("m_157570_", "stopTicking");
    private static final Method STOP_TRACKING = method("m_157580_", "stopTracking");
    private static final Field MANAGER = field(ServerLevel.class, "f_143244_", "entityManager");
    private static final Field LOOKUP = field(PersistentEntitySectionManager.class, "f_157494_", "entityLookup");
    private static final Field SECTIONS = field(PersistentEntitySectionManager.class, "f_157495_", "sectionStorage");
    private static final Field TICK_LIST = field(ServerLevel.class, "f_143243_", "entityTickList");
    private static final Field KNOWN_UUIDS = field(PersistentEntitySectionManager.class, "f_157491_", "knownUuids");
    private static final Field CALLBACKS = field(PersistentEntitySectionManager.class, "f_157492_", "callbacks");

    private EntityTable() {
    }

    /**
     * 把这具实体从世界里注销：tick 名单、区块追踪、byUuid / byId 索引一起清。
     *
     * @return 清完之后是否真的查不到了
     */
    public static boolean purge(ServerLevel level, Entity entity) {
        if (entity == null) {
            return false;
        }
        if (!REPORTED.getAndSet(true)) {
            LOGGER.info("[WSWZ] entitytable resolved stopTicking={} stopTracking={} manager={} lookup={} sections={} tickList={} knownUuids={} callbacks={}",
                    STOP_TICKING != null, STOP_TRACKING != null, MANAGER != null, LOOKUP != null, SECTIONS != null, TICK_LIST != null,
                    KNOWN_UUIDS != null, CALLBACKS != null);
        }
        Object manager = get(MANAGER, level);
        if (manager != null) {
            invoke(STOP_TICKING, manager, entity);
            invoke(STOP_TRACKING, manager, entity);
        }
        // 无论正常注销是否成功，均执行 hardClear 彻底扫荡所有底层集合，防止第三方 Mixin 拦截导致残留
        hardClear(level, entity, manager);
        return !stillRegistered(level, entity);
    }

    /** 这个实体现在还能不能被 {@code level.getEntity(uuid)} 查到。 */
    public static boolean stillRegistered(ServerLevel level, Entity entity) {
        return level.getEntity(entity.getUUID()) != null;
    }

    /** 这个 UUID 现在还能不能被 {@code level.getEntity(uuid)} 查到。 */
    public static boolean stillRegistered(ServerLevel level, UUID uuid) {
        return level.getEntity(uuid) != null;
    }

    /**
     * 收集区块 Section 存储（{@code EntitySectionStorage}）中的所有实体实例，
     * 用于补全脱离了 {@code EntityLookup} 却仍滞留在区块槽中的幽灵/半移除实体。
     */
    public static List<Entity> collectSectionEntities(ServerLevel level) {
        List<Entity> out = new ArrayList<>();
        if (level == null) {
            return out;
        }
        Object manager = get(MANAGER, level);
        if (manager == null) {
            return out;
        }
        Object primary = get(SECTIONS, manager);
        if (primary != null) {
            collectFromStorageObject(primary, out);
        }
        for (Field f : PersistentEntitySectionManager.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || !EntitySectionStorage.class.isAssignableFrom(f.getType())) {
                continue;
            }
            Object extra = get(f, manager);
            if (extra != null && extra != primary) {
                collectFromStorageObject(extra, out);
            }
        }
        return out;
    }

    private static void collectFromStorageObject(Object sections, List<Entity> out) {
        try {
            Method allChunks = declaredMethod(sections.getClass(), "m_156857_", "getAllChunksWithExistingSections");
            Method secsInChunk = declaredMethod(sections.getClass(), "m_156888_", "getExistingSectionsInChunk", long.class);
            if (allChunks != null && secsInChunk != null) {
                Object chunksObj = allChunks.invoke(sections);
                if (chunksObj instanceof Collection<?> chunkSet) {
                    for (Object chunkKey : chunkSet) {
                        long chunkLong = chunkKey instanceof Long l ? l : ((Number) chunkKey).longValue();
                        Object streamObj = secsInChunk.invoke(sections, chunkLong);
                        if (streamObj instanceof Stream<?> stream) {
                            for (Object sec : stream.toList()) {
                                collectEntitiesFromSection(sec, out);
                            }
                        }
                    }
                    return;
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("[WSWZ] collectFromStorageObject stream fallback: {}", t.getMessage());
        }
        Map<?, ?> sectionMap = getMap(null, "f_156852_", "sections", sections);
        if (sectionMap != null) {
            for (Object sec : sectionMap.values()) {
                collectEntitiesFromSection(sec, out);
            }
        }
    }

    private static void collectEntitiesFromSection(Object section, List<Entity> out) {
        if (section == null) {
            return;
        }
        Object storage = getField(section, "f_156827_", "storage");
        if (storage instanceof Collection<?> col) {
            for (Object item : col) {
                if (item instanceof Entity e) {
                    out.add(e);
                }
            }
            return;
        }
        for (Field f : section.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Object val = get(f, section);
            if (val instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item instanceof Entity e) {
                        out.add(e);
                    }
                }
            }
        }
    }

    private static Method declaredMethod(Class<?> owner, String srg, String official, Class<?>... params) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            for (String name : new String[]{srg, official}) {
                if (name == null) {
                    continue;
                }
                try {
                    Method m = c.getDeclaredMethod(name, params);
                    m.setAccessible(true);
                    return m;
                } catch (NoSuchMethodException ignored) {
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 兜底：直接按字段名删引用
    // ------------------------------------------------------------------

    private static void hardClear(ServerLevel level, Entity entity, Object manager) {
        // 1. EntityLookup: byUuid / byId
        Object lookup = lookupOf(manager);
        if (lookup != null) {
            Map<?, ?> byUuid = getMap(EntityLookup.class, "f_156808_", "byUuid", lookup);
            if (byUuid != null) {
                byUuid.remove(entity.getUUID());
            }
            Map<?, ?> byId = getMap(EntityLookup.class, "f_156807_", "byId", lookup);
            if (byId != null) {
                byId.remove(entity.getId());
            }
        }

        // 2. knownUuids (Set<UUID>)
        if (manager != null) {
            Object known = get(KNOWN_UUIDS, manager);
            if (known instanceof java.util.Set<?> set) {
                set.remove(entity.getUUID());
            }

            // 尝试通知 callbacks.onDestroyed(entity)
            Object callbacks = get(CALLBACKS, manager);
            if (callbacks != null) {
                for (String mName : new String[]{"m_142468_", "onDestroyed"}) {
                    try {
                        Method m = callbacks.getClass().getDeclaredMethod(mName, EntityAccess.class);
                        m.setAccessible(true);
                        m.invoke(callbacks, entity);
                        break;
                    } catch (NoSuchMethodException ignored) {
                    } catch (Throwable t) {
                        LOGGER.debug("[WSWZ] callbacks.onDestroyed invocation failed: {}", t.getMessage());
                        break;
                    }
                }
            }
        }

        // 3. entityTickList（只清理 active/passive，绝不动正在遍历的 iterated 缓冲以免破坏 EntityTickList.forEach）
        Object tickList = get(TICK_LIST, level);
        if (tickList != null) {
            for (String name : new String[]{"f_156903_", "f_156904_", "active", "passive"}) {
                Map<?, ?> map = getMap(tickList.getClass(), name, null, tickList);
                if (map != null) {
                    map.remove(entity.getId());
                }
            }
        }

        // 4. sectionStorage（优先按 SRG/官方名 sections 查 map；拿不到就扫描全部 Long2ObjectMap / Collection）
        Object sections = get(SECTIONS, manager);
        if (sections != null) {
            Map<?, ?> sectionMap = getMap(null, "f_156852_", "sections", sections);
            if (sectionMap == null) {
                sectionMap = getMap(sections.getClass(), "f_156852_", "sections", sections);
            }
            if (sectionMap == null) {
                sectionMap = getMap(sections.getClass(), "f_156852_", "sectionToSection", sections);
            }
            if (sectionMap != null) {
                for (Object section : sectionMap.values()) {
                    purgeSectionObject(section, entity);
                }
            } else {
                for (Field f : sections.getClass().getDeclaredFields()) {
                    Object val = get(f, sections);
                    if (val instanceof Map<?, ?> fallbackMap) {
                        for (Object section : fallbackMap.values()) {
                            purgeSectionObject(section, entity);
                        }
                    }
                }
            }
        }

        // 5. stopSeenByPlayer（摘掉向玩家网络同步的实体可见性追踪）
        try {
            for (net.minecraft.server.level.ServerPlayer sp : level.players()) {
                entity.stopSeenByPlayer(sp);
            }
        } catch (Throwable t) {
            LOGGER.debug("[WSWZ] stopSeenByPlayer error: {}", t.getMessage());
        }

        // 6. ChunkMap.entityMap 追踪表直清（清理客户端跟踪与同步包装对象）
        removeFromChunkMap(level, entity);
    }

    private static void removeFromChunkMap(ServerLevel level, Entity entity) {
        try {
            Object chunkSource = level.getChunkSource();
            if (chunkSource == null) {
                return;
            }
            for (Field f : chunkSource.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !ChunkMap.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                Object chunkMap = get(f, chunkSource);
                if (chunkMap == null) {
                    continue;
                }
                Map<?, ?> entityMap = getMap(ChunkMap.class, "f_140150_", "entityMap", chunkMap);
                if (entityMap != null) {
                    entityMap.remove(entity.getId());
                }
                for (Field mf : ChunkMap.class.getDeclaredFields()) {
                    if (Modifier.isStatic(mf.getModifiers()) || !Map.class.isAssignableFrom(mf.getType())) {
                        continue;
                    }
                    Object rawMap = get(mf, chunkMap);
                    if (!(rawMap instanceof Map<?, ?> map) || map.isEmpty()) {
                        continue;
                    }
                    Object sample = map.values().iterator().next();
                    if (sample == null || (!(sample instanceof Entity) && !hasEntityField(sample.getClass()))) {
                        continue;
                    }
                    Iterator<?> it = map.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<?, ?> en = (Map.Entry<?, ?>) it.next();
                        Object v = en.getValue();
                        if (v == entity || (v != null && identityContainsEntity(v, entity))) {
                            it.remove();
                        }
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("[WSWZ] removeFromChunkMap error: {}", t.getMessage());
        }
    }

    private static boolean hasEntityField(Class<?> type) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && Entity.class.isAssignableFrom(f.getType())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean identityContainsEntity(Object wrapper, Entity target) {
        for (Class<?> c = wrapper.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && Entity.class.isAssignableFrom(f.getType())) {
                    if (get(f, wrapper) == target) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void purgeSectionObject(Object section, Entity entity) {
        if (section == null) {
            return;
        }
        Method secRemove = declaredMethod(section.getClass(), "m_188355_", "remove", EntityAccess.class);
        if (secRemove != null) {
            try {
                secRemove.invoke(section, entity);
            } catch (Throwable ignored) {
            }
        }
        Object storage = getField(section, "f_156827_", "storage");
        if (storage instanceof Collection<?> collection) {
            collection.remove(entity);
            return;
        }
        for (Field f : section.getClass().getDeclaredFields()) {
            Object val = get(f, section);
            if (val instanceof Collection<?> collection) {
                collection.remove(entity);
            }
        }
    }

    private static Object lookupOf(Object manager) {
        Object raw = get(LOOKUP, manager);
        if (raw == null) {
            return null;
        }
        if (raw instanceof EntityLookup<?>) {
            return raw;
        }
        Object inner = getField(raw, "f_156940_", "visibleEntities");
        if (inner instanceof EntityLookup<?>) {
            return inner;
        }
        if (inner != null) {
            return inner;
        }
        for (Field f : raw.getClass().getDeclaredFields()) {
            if (EntityLookup.class.isAssignableFrom(f.getType())) {
                Object val = get(f, raw);
                if (val != null) {
                    return val;
                }
            }
        }
        return raw;
    }

    private static Object get(Field field, Object owner) {
        if (field == null || owner == null) {
            return null;
        }
        try {
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Object getField(Object owner, String srg, String official) {
        if (owner == null) {
            return null;
        }
        for (Class<?> type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[]{srg, official}) {
                if (name == null) {
                    continue;
                }
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(owner);
                } catch (NoSuchFieldException ignored) {
                    // 换下一个名字
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> getMap(Class<?> owner, String srg, String official, Object target) {
        Object value = owner == null
                ? getField(target, srg, official)
                : get(field(owner, srg, official), target);
        return value instanceof Map<?, ?> map ? map : null;
    }

    private static void invoke(Method method, Object owner, Entity entity) {
        if (method == null || owner == null) {
            return;
        }
        try {
            method.invoke(owner, entity);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 实体可能已经被别的路径摘过，继续走下一步。
        }
    }

    private static Method method(String srg, String official) {
        for (String name : new String[]{srg, official}) {
            if (name == null) {
                continue;
            }
            try {
                Method method = PersistentEntitySectionManager.class.getDeclaredMethod(name, EntityAccess.class);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // 换下一个名字。
            }
        }
        return null;
    }

    private static Field field(Class<?> owner, String srg, String official) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[]{srg, official}) {
                if (name == null) {
                    continue;
                }
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (NoSuchFieldException ignored) {
                    // 换下一个名字。
                }
            }
        }
        return null;
    }
}
