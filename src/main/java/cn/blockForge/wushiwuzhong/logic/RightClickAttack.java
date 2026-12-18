package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.boot.WswzLog;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import cn.blockforge.wushiwuzhong.sever.SeverEngine;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 右键攻击（复刻自 Echoes 原武器「回响物语」神器的右键逻辑）：
 *
 * <ul>
 *   <li><b>右键</b>：遍历全存档真实实体列表，秒杀所有非玩家实体，并写入禁生成表；
 *       「强力处决」开启时再补一轮残留清理（结构性移除 + 空实体顶替）；</li>
 *   <li><b>处决链</b>：原版 hurt(MAX) → 多路改血锁 0 → 真实移除 → 结构性移除 + 空实体顶替
 *       → 运行时类空壳（{@link RuntimeClassShell}）与类/包封禁（{@link DoomBook}）。</li>
 * </ul>
 */
public final class RightClickAttack {

    private static final UUID DOOM_UUID = UUID.fromString("a2f7e3c1-4b5d-4e1a-9c8f-1e2d3c4b5a6f");

    private static sun.misc.Unsafe UNSAFE;

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (sun.misc.Unsafe) f.get(null);
        } catch (Throwable ignored) {
            UNSAFE = null;
        }
    }

    private RightClickAttack() {
    }

    /**
     * 右键入口：全存档秒杀所有非玩家实体 + 禁生成表（复刻自 Echoes 原武器右键）。
     *
     * @return 本次清除的实体数量
     */
    public static int onRightClick(LivingEntity holder, Level level) {
        if (!WswzConfig.isEnabled("attack.right_click")) {
            return 0;
        }
        if (level == null || level.isClientSide || level.getServer() == null) {
            return 0;
        }
        MinecraftServer server = level.getServer();
        String killerName = holder == null ? null : holder.getDisplayName().getString();
        int killed = 0;
        for (ServerLevel sl : server.getAllLevels()) {
            for (Entity e : realEntities(sl)) {
                if (e instanceof Player || e instanceof Marker) {
                    continue;
                }
                instakill(e, true, killerName);
                // r37：断根（清引用）——摘掉第三方静态容器里对该实体的引用。
                SeverEngine.trySever(e, holder instanceof Player p ? p : null, sl, "rightClick");
                killed++;
            }
        }
        // 残留清除：对仍留在真实列表的实例做结构性移除 + 空实体顶替（防幽灵）
        if (WswzConfig.isEnabled("attack.force")) {
            for (ServerLevel sl : server.getAllLevels()) {
                for (Entity e : realEntities(sl)) {
                    if (e instanceof Player || e instanceof Marker) {
                        continue;
                    }
                    EntityTable.purge(sl, e);
                    replaceInstance(sl, e.getId(), e, null);
                }
            }
        }
        WswzLog.get().info("右键秒杀完成：清除 " + killed + " 个实体；禁生成表 "
                + DoomBook.bannedCount() + " 类");
        return killed;
    }

    /** 秒杀并（可选）把实体类型写入黑名单。 */
    public static void instakill(Entity e, boolean ban, String killerName) {
        if (e == null) {
            return;
        }
        Class<?> originalClass = e.getClass();
        EntityType<?> type = null;
        try {
            type = e.getType();
        } catch (Throwable ignored) {
        }
        killInternal(e, killerName);
        if (ban) {
            try {
                if (type != null) {
                    DoomBook.banType(type);
                }
            } catch (Throwable ignored) {
                // 拿不到注册表不影响处决结果。
            }
            // 按运行时类 + 模组包封禁：不写死任何模组名，新生成的同族实体在入世界前即被拒绝。
            try {
                DoomBook.banRuntimeClass(originalClass);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 处决核心：幽灵猎杀 → 原版 hurt(MAX) → 多路改血锁 0 → 真实移除 →
     * 结构性移除 + 空实体顶替 → 特征标记。全程 try/catch，任何一步失败不影响其余步骤。
     */
    private static void killInternal(Entity e, String killerName) {
        int origId = e.getId();
        ServerLevel serverLevel = e.level() instanceof ServerLevel sl ? sl : null;
        // 1) 幽灵猎杀：把隐形/假死标志拉回「可见、可杀」
        try {
            e.setInvisible(false);
            e.setNoGravity(false);
        } catch (Throwable ignored) {
        }
        unsetRemoved(e);
        // 2) 原版死亡流程（掉落/经验/死亡动画）
        if (e instanceof LivingEntity le) {
            try {
                le.hurt(le.damageSources().genericKill(), Float.MAX_VALUE);
            } catch (Throwable ignored) {
            }
            // 3) 多路改血锁 0（防自定义血量系统/吸收甲/属性修饰器复活）
            if (WswzConfig.isEnabled("health.rewrite")) {
                zeroFloatDataKeys(le);
                try {
                    le.getPersistentData().putFloat("Health", 0.0F);
                } catch (Throwable ignored) {
                }
                try {
                    AttributeInstance max = le.getAttribute(Attributes.MAX_HEALTH);
                    if (max != null) {
                        max.setBaseValue(0.0D);
                        max.addPermanentModifier(new AttributeModifier(DOOM_UUID, "wushiwuzhong_doom",
                                -max.getBaseValue(), AttributeModifier.Operation.ADDITION));
                    }
                } catch (Throwable ignored) {
                }
                writeHealthFields(le);
                runSetHealthMethods(le);
                forceWriteHealthFields(le);
                try {
                    le.setHealth(0.0F);
                } catch (Throwable ignored) {
                }
            }
        }
        // 4) 全布尔字段归零（杀状态；在移除标记之前）
        if (WswzConfig.isEnabled("health.rewrite")) {
            writeBooleanFields(e);
        }
        // 5) 真实移除
        try {
            e.remove(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
        }
        try {
            e.discard();
        } catch (Throwable ignored) {
        }
        try {
            e.setRemoved(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
        }
        setRemovalReasonField(e, Entity.RemovalReason.KILLED);
        // 6) 终态：隐形 / 无重力 / 静音
        try {
            e.setInvisible(true);
            e.setNoGravity(true);
            e.setSilent(true);
        } catch (Throwable ignored) {
        }
        // 7) 反复活：无 AI + 目标选择器清空
        try {
            if (e instanceof Mob mob) {
                mob.setNoAi(true);
                mob.goalSelector.getAvailableGoals().clear();
                mob.targetSelector.getAvailableGoals().clear();
            }
        } catch (Throwable ignored) {
        }
        // 8) 结构性同步移除（实体管理器索引/追踪/区块存储）——必须在换壳之前，
        //    因为换壳后 getUUID()/getId() 等方法也会变成空壳桩。
        if (serverLevel != null) {
            EntityTable.purge(serverLevel, e);
            if (WswzConfig.isEnabled("attack.force") && origId >= 0) {
                replaceInstance(serverLevel, origId, e, killerName);
            }
        }
        // 9) 把这具对象换成运行时生成的空壳类实例：目标类自带的 hurt/setHealth/
        //    setRemoved/discard/die/tick/isDeadOrDying 等防御覆写全部失效，每刻自愈、
        //    拒绝移除、4 tick 破防窗口之类的机制不再起作用。
        try {
            RuntimeClassShell.swap(e);
        } catch (Throwable ignored) {
        }
    }

    /** 服务端真实实体列表（实体管理器可见列表 + 区块存储残留，按身份去重）。 */
    static List<Entity> realEntities(ServerLevel sl) {
        List<Entity> out = new ArrayList<>();
        Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (Entity e : sl.getEntities().getAll()) {
                if (seen.add(e)) {
                    out.add(e);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Entity e : EntityTable.collectSectionEntities(sl)) {
                if (seen.add(e)) {
                    out.add(e);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 空实体顶替：原版零体积 Marker 以相同 id 占住被移除实例的槽位。
     * 只在当前 tick 内占位（放置后立即置移除标记），下一 tick 管理器会自然摘除。
     */
    private static void replaceInstance(ServerLevel sl, int id, Entity e, String killerName) {
        try {
            if (id < 0) {
                return;
            }
            Entity existing = sl.getEntity(id);
            if (existing instanceof Marker) {
                return;
            }
            Marker marker = EntityType.MARKER.create(sl);
            if (marker == null) {
                return;
            }
            marker.moveTo(e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot());
            marker.setId(id);
            marker.setNoGravity(true);
            marker.setSilent(true);
            if (killerName != null && !killerName.isEmpty()) {
                marker.setCustomName(Component.literal(killerName));
                marker.setCustomNameVisible(true);
            }
            sl.addFreshEntity(marker);
            marker.setRemoved(Entity.RemovalReason.DISCARDED);
        } catch (Throwable ignored) {
        }
    }

    private static void unsetRemoved(Entity e) {
        for (String name : new String[]{"unsetRemoved", "m_146912_"}) {
            try {
                Method unset = Entity.class.getDeclaredMethod(name);
                unset.setAccessible(true);
                unset.invoke(e);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    // ===== 改血工具 =====

    /** 全部 Float 同步数据键 → 0（只写确实是 Float 的槽位）。 */
    private static void zeroFloatDataKeys(LivingEntity le) {
        Class<?> c = LivingEntity.class;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) || f.getType() != EntityDataAccessor.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object acc = f.get(null);
                    if (acc instanceof EntityDataAccessor<?> raw) {
                        Object current = le.getEntityData().get((EntityDataAccessor<?>) raw);
                        if (current instanceof Float) {
                            @SuppressWarnings("unchecked")
                            EntityDataAccessor<Float> typed = (EntityDataAccessor<Float>) raw;
                            le.getEntityData().set(typed, 0.0F);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /** setter 扫描：所有 setHealth/setHealthAmount 形方法归零。 */
    private static void runSetHealthMethods(LivingEntity le) {
        Class<?> c = le.getClass();
        while (c != null && c != Object.class) {
            for (Method m : c.getDeclaredMethods()) {
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!n.equals("sethealth") && !n.equals("sethealthamount") && !n.equals("m_21153_")) {
                    continue;
                }
                if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1
                        || m.getParameterTypes()[0] != float.class) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    m.invoke(le, 0.0F);
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /** 类层级内全部实例 boolean 字段 → false。 */
    private static void writeBooleanFields(Entity e) {
        Class<?> c = e.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != boolean.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    f.setBoolean(e, false);
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /** 按字段类型定位并写入移除原因（不依赖开发字段名）。 */
    private static void setRemovalReasonField(Entity e, Entity.RemovalReason reason) {
        try {
            Class<?> c = Entity.class;
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != Entity.RemovalReason.class) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        f.set(e, reason);
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 遍历类层级：float 类型、名字含 health 的实例字段 → 0。 */
    private static void writeHealthFields(LivingEntity le) {
        Class<?> c = le.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !f.getName().toLowerCase(Locale.ROOT).contains("health")) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    f.setFloat(le, 0.0F);
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /** Unsafe 兜底写 health 字段（跳过访问控制）。 */
    private static void forceWriteHealthFields(LivingEntity le) {
        if (UNSAFE == null) {
            return;
        }
        Class<?> c = le.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (f.getType() != float.class && f.getType() != Float.class) {
                    continue;
                }
                if (!f.getName().toLowerCase(Locale.ROOT).contains("health")) {
                    continue;
                }
                try {
                    UNSAFE.putFloat(le, UNSAFE.objectFieldOffset(f), 0.0F);
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }
}
