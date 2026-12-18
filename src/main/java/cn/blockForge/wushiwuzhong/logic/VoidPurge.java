package cn.blockforge.wushiwuzhong.logic;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import net.minecraftforge.entity.PartEntity;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 「虚空移除」：右键长按 1 tick 触发，把已加载区块里的敌对生物从世界上抹掉。
 *
 * <p>右键只保留两件事：<b>移除</b>与<b>格挡</b>（格挡在物品自身的
 * {@code use} / {@code getUseAnimation} 里）。所以这里不再有音效、粒子、
 * 贴图剥离、掉落物回收、黑名单封禁之类的附加反馈，整条链只做一件事——
 * 让目标从这一局里消失。</p>
 *
 * <p>移除链的顺序参考了旧版永爱之刃、砧板之刃·神、寰宇支配之剑三把神器的做法：</p>
 * <ol>
 *   <li>摘掉不死图腾，原版的图腾判定根本找不到它；</li>
 *   <li>交给 {@link ForceDeath#strike} 走三段式必杀：灌入 {@link Float#MAX_VALUE} 虚空伤害 →
 *       伤害被吃住就直接 {@code die()} → 死亡仍被否决就手动结算掉落并置位 {@code dead}；</li>
 *   <li>再把血量按到 0（连最大生命基值一起按，见 {@code zeroHealth}）；</li>
 *   <li>脱载具、抬出世界边界，最后走完 {@code remove} / {@code setRemoved} /
 *       {@code discard} 三道移除，并从区块的实体管理器里摘掉。</li>
 * </ol>
 */
public final class VoidPurge {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 临时打在目标身上的标签，供不死图腾拦截认人与外部模组点名。 */
    public static final String PURGE_TAG = "wswz_void_target";

    /** 左键处决链用的标签（与右键移除分开，便于各自精确点名）。 */
    public static final String STRIKE_TAG = "wswz_strike_target";

    private static final Field LEVEL_CALLBACK = resolveEntityField("f_146801_", "levelCallback");
    private static final Field POSITION_FIELD = resolveEntityField("f_19825_", "position");
    private static final Field BLOCK_POS_FIELD = resolveEntityField("f_19826_", "blockPosition");
    private static final Field CHUNK_POS_FIELD = resolveEntityField("f_185933_", "chunkPosition");

    private VoidPurge() {
    }

    /**
     * 右键移除：把这一维度里已加载的敌对生物全部抹掉。
     *
     * @return 本次被移除的敌对生物数量
     */
    public static int unleash(ServerLevel level, ServerPlayer caster) {
        Set<LivingEntity> candidates = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Entity entity : level.getAllEntities()) {
            collectHostileTarget(entity, caster, candidates);
        }
        // 联集补扫区块 Section 存储中的残留/半移除实体（有些实体脱离了 EntityLookup 却仍滞留在区块槽中）
        for (Entity entity : EntityTable.collectSectionEntities(level)) {
            collectHostileTarget(entity, caster, candidates);
        }

        int purged = 0;
        for (LivingEntity target : candidates) {
            target.addTag(PURGE_TAG);
            try {
                if (remove(level, target, true)) {
                    purged++;
                }
            } finally {
                target.removeTag(PURGE_TAG);
            }
        }
        return purged;
    }

    private static void collectHostileTarget(Entity entity, ServerPlayer caster, Set<LivingEntity> out) {
        if (entity == null || entity == caster) {
            return;
        }
        if (entity instanceof PartEntity<?> part) {
            entity = part.getParent();
            if (entity == null || entity == caster) {
                return;
            }
        }
        if (!(entity instanceof LivingEntity living)) {
            return;
        }
        boolean condemned = VoidMark.isCondemned(living);
        if (living.isRemoved() && !condemned) {
            return;
        }
        if (!isHostile(living)) {
            return;
        }
        // 刻意不判 isAlive()：血量归零但尚未被世界清除的实体也是玩家眼里的「还站着」，
        // 判存活会把正在播放死亡动画的生物整批漏掉，右键清场看起来就像没生效。
        out.add(living);
    }

    /**
     * 完整的移除链，右键移除与左键处决的兜底共用。
     *
     * @param includePlayers 是否连玩家一起处理（左键允许点玩家，右键只清敌对生物）
     * @return 是否真的处理了
     */
    public static boolean remove(ServerLevel level, LivingEntity target, boolean includePlayers) {
        if (!includePlayers && target instanceof Player) {
            return false;
        }

        // 1. 先摘掉两只手里的不死图腾
        stripTotems(target);

        // 2. 挂进字节码层的处决窗口：免疫判定、死亡否决、自愈回血全部失效
        VoidMark.condemn(target);

        // 3. 自带血条的 Boss：先把第二条血也按到 0
        SpecialHealth.neuter(target);
        // 3.5 不看名字，只把「值等于当前血量 / 最大血量」的数值槽抹成 0
        MemorySweep.erase(target);
        // 3.6 按名字把它自己声明的写血量方法全调一遍，再直写同步表，
        //     专治「自己 override 了 getHealth / setHealth」的模组 Boss。
        HealthRewrite.invokeNamedSetters(target, 0.0F);
        HealthRewrite.zeroSyncedHealth(target);

        // 4. 三段式必杀：伤害 → 直接判死 → 死亡被否决时手动补结算（掉落与 dead 标记）
        if (!ForceDeath.strike(level, target)) {
            return false;
        }

        // 5. 血量按到 0
        zeroHealth(target);

        // 6. 从世界上彻底摘掉
        evict(level, target);
        return true;
    }

    /** 这个目标算不算「敌对 / 威胁生物」：兼容未实现 Enemy 的模组 Boss、多部件泰坦与正在攻击玩家的生物。 */
    public static boolean isHostile(LivingEntity entity) {
        if (entity == null || entity instanceof Player) {
            return false;
        }
        if (entity instanceof OwnableEntity ownable && ownable.getOwnerUUID() != null) {
            return false;
        }
        if (entity instanceof Enemy
                || entity instanceof Monster
                || entity.getType().getCategory() == MobCategory.MONSTER
                || entity.getType().is(Tags.EntityTypes.BOSSES)
                || VoidMark.isCondemned(entity)
                || entity.isMultipartEntity()) {
            return true;
        }
        return entity instanceof Mob mob
                && !(entity instanceof AbstractVillager)
                && (mob.isAggressive() || mob.getTarget() instanceof Player);
    }

    // ------------------------------------------------------------------
    // 移除链的各个零件
    // ------------------------------------------------------------------

    /**
     * 把实体从世界彻底摘掉。
     *
     * <p>旧版永爱之刃的做法是「把坐标写成 NaN 再连调三个移除 API」，
     * 寰宇支配之剑的做法是「传送到 -9999 再 discard + setRemoved」。这里取两者之长：</p>
     * <ul>
     *   <li>先脱掉载具与乘客，免得挂在船 / 矿车 / 坐骑上的实体被载具带着跑；</li>
     *   <li>再把坐标抬到世界之下，任何还残存的寻路 / 索敌都不再把它当成这个世界的东西；</li>
     *   <li>最后走完 {@code remove(KILLED)}、{@code setRemoved(KILLED)}、{@code discard()}，
     *       并从 {@code ServerChunkCache} 的实体表里摘掉，这一格区块的实体列表才不会残留。</li>
     * </ul>
     */
    public static void evict(ServerLevel level, Entity target) {
        try {
            target.stopRiding();
            target.ejectPassengers();
            target.setDeltaMovement(0.0D, 0.0D, 0.0D);
            target.setInvisible(true);

            // 1. EnderDragon 击杀与龙战进度结算保护（防止末地传送门生成中断或陷入死循环）
            if (target instanceof EnderDragon dragon) {
                try {
                    dragon.dragonDeathTime = 180;
                    EndDragonFight fight = dragon.getDragonFight();
                    if (fight != null) {
                        fight.setDragonKilled(dragon);
                        fight.saveData();
                    }
                } catch (Throwable t) {
                    LOGGER.debug("[WSWZ] dragon fight preservation failed: {}", t.getMessage());
                }
            }

            // 2. 切断实体与世界的生命周期回调 (levelCallback severing)
            severLevelCallback(target);

            // 3. 坐标投毒：NaN 浮点坐标与极端整数块坐标，击穿碰撞箱与区块索敌
            poisonCoordinates(level, target);
        } catch (RuntimeException e) {
            LOGGER.debug("[WSWZ] evict preliminary steps failed: {}", e.getMessage());
        }

        // 4. 若为多部件实体（末影龙、泰坦等），连同子部件一并注销摘除
        if (target.isMultipartEntity()) {
            PartEntity<?>[] parts = target.getParts();
            if (parts != null) {
                for (PartEntity<?> part : parts) {
                    if (part == null) {
                        continue;
                    }
                    severLevelCallback(part);
                    poisonCoordinates(level, part);
                    part.remove(Entity.RemovalReason.KILLED);
                    part.setRemoved(Entity.RemovalReason.KILLED);
                    part.discard();
                    removeFromEntityList(level, part);
                }
            }
        }

        // 5. 三道标准注销 API 连调
        target.remove(Entity.RemovalReason.KILLED);
        target.setRemoved(Entity.RemovalReason.KILLED);
        target.discard();

        // 6. 从区块追踪与服务端实体登记表中深度擦除
        removeFromEntityList(level, target);
    }

    private static void severLevelCallback(Entity target) {
        if (LEVEL_CALLBACK != null) {
            try {
                Object cb = LEVEL_CALLBACK.get(target);
                if (cb instanceof EntityInLevelCallback callback) {
                    callback.onRemove(Entity.RemovalReason.KILLED);
                }
                LEVEL_CALLBACK.set(target, EntityInLevelCallback.NULL);
            } catch (Throwable t) {
                LOGGER.debug("[WSWZ] severLevelCallback failed: {}", t.getMessage());
            }
        }
    }

    private static void poisonCoordinates(ServerLevel level, Entity target) {
        try {
            target.setPos(Double.NaN, Double.NaN, Double.NaN);
        } catch (Throwable ignored) {
            try {
                target.setPos(target.getX(), level.getMinBuildHeight() - 1024.0D, target.getZ());
            } catch (Throwable ignored2) {}
        }

        if (POSITION_FIELD != null) {
            try {
                POSITION_FIELD.set(target, new Vec3(Double.NaN, Double.NaN, Double.NaN));
            } catch (Throwable t) {
                LOGGER.debug("[WSWZ] write NaN position failed: {}", t.getMessage());
            }
        }
        if (BLOCK_POS_FIELD != null) {
            try {
                BLOCK_POS_FIELD.set(target, new BlockPos(Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE));
            } catch (Throwable t) {
                LOGGER.debug("[WSWZ] write extreme blockPos failed: {}", t.getMessage());
            }
        }
        if (CHUNK_POS_FIELD != null) {
            try {
                CHUNK_POS_FIELD.set(target, new ChunkPos(Integer.MAX_VALUE, Integer.MAX_VALUE));
            } catch (Throwable t) {
                LOGGER.debug("[WSWZ] write extreme chunkPos failed: {}", t.getMessage());
            }
        }
    }

    private static Field resolveEntityField(String srg, String official) {
        for (Class<?> type = Entity.class; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[]{srg, official}) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (NoSuchFieldException ignored) {
                } catch (Throwable t) {
                    LOGGER.debug("[WSWZ] resolveEntityField {} failed: {}", name, t.getMessage());
                }
            }
        }
        return null;
    }

    /**
     * 从世界的实体列表里摘掉。
     *
     * <p>{@code setRemoved} 只打标记，{@code ServerChunkCache.removeEntity} 只摘区块追踪，
     * 两者都不会动 {@code EntityLookup}（{@code level.getEntity(uuid)} 查的那张表）
     * 和 {@code EntityTickList}。真正把生物从「还活着」的名单里划掉的是
     * {@link EntityTable#purge}，它走的是原版自己的两条收尾动作。</p>
     */
    public static void removeFromEntityList(ServerLevel level, Entity entity) {
        try {
            level.getChunkSource().removeEntity(entity);
        } catch (RuntimeException ignored) {
            // 已经被别的路径摘走过一次，忽略即可。
        }
        EntityTable.purge(level, entity);
    }

    /**
     * 把血量按到 0。
     *
     * <p>先动最大生命的「基值」，再走 {@link HealthRewrite#zero} 的三条通道：原版
     * {@code setHealth}、按名字把它自己声明的写血量方法全调一遍、最后直写同步数据表那一格。
     * 有些模组 Boss 自己重写了 {@code getHealth} / {@code setHealth}（r17 日志里
     * {@code getHealthDecl=Apostle/m_21223_} 就是），原版那一格按到 0 它也不认，
     * 三条一起走才叫「归零」。玩家目标不动属性，免得把对方的角色面板改坏。</p>
     */
    public static void zeroHealth(LivingEntity target) {
        if (!(target instanceof Player)) {
            var maxHealth = target.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (maxHealth != null && maxHealth.getBaseValue() > 0.0D) {
                maxHealth.setBaseValue(0.0D);
            }
        }
        HealthRewrite.zero(target);
    }

    /** 把不死图腾从目标手里摘掉，让原版的图腾判定根本找不到它。 */
    public static void stripTotems(LivingEntity target) {
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = target.getItemInHand(hand);
            if (stack.is(Items.TOTEM_OF_UNDYING)) {
                target.setItemInHand(hand, ItemStack.EMPTY);
            }
        }
    }
}
