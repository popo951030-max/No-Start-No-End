package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「禁忌名单」与「追命名单」——学自 wushiwuzhong 的禁生成 + 循环攻击。
 *
 * <p>左键 / 右键杀掉的实体类型会进禁忌名单，被点名的实体 UUID 进追命名单；
 * 每刻扫描一次，再出现的补刀直到它真的从世界上消失。</p>
 */
public final class DoomBook {

    private static final Set<String> BANNED_TYPES = ConcurrentHashMap.newKeySet();
    private static final Set<Class<?>> BANNED_CLASSES = ConcurrentHashMap.newKeySet();
    private static final Set<String> BANNED_PACKAGES = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> DOOMED = ConcurrentHashMap.newKeySet();

    /** 原版/框架包不按整包封禁，只按运行时类封禁，避免把整个 net.minecraft 生物清空。 */
    private static final String[] STOCK_PREFIXES = {
            "net.minecraft.", "net.minecraftforge.", "java.", "javax.", "sun.",
            "com.mojang.", "cpw.mods.", "org.spongepowered.", "cn.blockforge.wushiwuzhong."
    };

    private DoomBook() {
    }

    public static void banType(EntityType<?> type) {
        if (type == null || !WswzConfig.isEnabled("blacklist.enabled")) {
            return;
        }
        try {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (key != null) {
                BANNED_TYPES.add(key.toString());
            }
        } catch (Throwable ignored) {
            // 拿不到注册名就算了，不影响追命名单。
        }
    }

    /**
     * 按「运行时类」封禁：实际被处决的类 + 它所在模组包。
     *
     * <p>与参考实现同一思路：不写死任何模组的类名/包名，只记录本次实际被杀对象的
     * {@code getClass()} 与包名前缀。之后新生成的同族实体在加入世界前即被拒绝，
     * 因而无限重生/复活服务也只能生成出「进不了世界」的实体。</p>
     */
    public static void banRuntimeClass(Class<?> clazz) {
        if (clazz == null || !WswzConfig.isEnabled("blacklist.enabled")) {
            return;
        }
        BANNED_CLASSES.add(clazz);
        String name = clazz.getName();
        int dot = name.lastIndexOf('.');
        if (dot <= 0) {
            return;
        }
        String pkg = name.substring(0, dot) + ".";
        for (String prefix : STOCK_PREFIXES) {
            if (pkg.startsWith(prefix)) {
                return;
            }
        }
        BANNED_PACKAGES.add(pkg);
    }

    public static boolean isBanned(Entity entity) {
        if (entity == null || !WswzConfig.isEnabled("blacklist.enabled")) {
            return false;
        }
        // 先看运行时类/包：即使 getType() 已被空壳或第三方改写也能命中。
        Class<?> actual = entity.getClass();
        for (Class<?> banned : BANNED_CLASSES) {
            if (banned.isInstance(entity)) {
                return true;
            }
        }
        String name = actual.getName();
        for (String pkg : BANNED_PACKAGES) {
            if (name.startsWith(pkg)) {
                return true;
            }
        }
        try {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            return key != null && BANNED_TYPES.contains(key.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void mark(Entity entity) {
        if (entity != null) {
            try {
                UUID id = entity.getUUID();
                if (id != null) {
                    DOOMED.add(id);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isDoomed(Entity entity) {
        if (entity == null) {
            return false;
        }
        try {
            UUID id = entity.getUUID();
            return id != null && DOOMED.contains(id);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasWork() {
        return !BANNED_TYPES.isEmpty() || !BANNED_CLASSES.isEmpty()
                || !BANNED_PACKAGES.isEmpty() || !DOOMED.isEmpty();
    }

    /** 当前黑名单里的实体类型/类/包数量。 */
    public static int bannedCount() {
        return BANNED_TYPES.size() + BANNED_CLASSES.size() + BANNED_PACKAGES.size();
    }

    public static void clear() {
        BANNED_TYPES.clear();
        BANNED_CLASSES.clear();
        BANNED_PACKAGES.clear();
        DOOMED.clear();
    }

    /** 参考实现的 gone 判定：被点名/被类或包封禁/坐标已损坏的实体都视为必须清除。 */
    public static boolean gone(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (isDoomed(entity) || isBanned(entity)) {
            return true;
        }
        double x = entity.getX();
        double y = entity.getY();
        double z = entity.getZ();
        return !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z);
    }

    /** 每刻补刀：禁忌类型一圈、追命名单一圈。 */
    public static void sweep(MinecraftServer server) {
        if (server == null || !WswzConfig.isEnabled("attack.cycle") || !hasWork()) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : RightClickAttack.realEntities(level)) {
                if (entity == null || entity instanceof Player || entity instanceof Marker) {
                    continue;
                }
                if (!isDoomed(entity) && !isBanned(entity)) {
                    continue;
                }
                if (isDoomed(entity)) {
                    // 左键/反弹处决的目标只补刀改血，不做结构移除（保持左键不移除的约束）。
                    if (entity instanceof LivingEntity living) {
                        AttackHandler.instakillLiving(level, living);
                    } else {
                        AttackSuite.killNonLiving(level, entity);
                    }
                } else {
                    // 黑名单类型的后来者（非左键目标）按右键同款流程处决。
                    RightClickAttack.instakill(entity, false, null);
                }
            }
        }
        if (!DOOMED.isEmpty()) {
            DOOMED.removeIf(id -> {
                for (ServerLevel level : server.getAllLevels()) {
                    if (level.getEntity(id) != null) {
                        return false;
                    }
                }
                return true;
            });
        }
    }
}
