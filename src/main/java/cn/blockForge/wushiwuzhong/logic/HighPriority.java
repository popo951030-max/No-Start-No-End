package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 最高优先级血量读侧裁决。
 *
 * <p>由两条通道共同调用：</p>
 * <ul>
 *   <li>Mixin 层（{@code priority = 2000}，高于其它模组的默认 1000）；</li>
 *   <li>Java Agent 层的字节码变换器（在 {@code LivingEntity.getHealth / isDeadOrDying / isAlive}
 *       的每个 return 前直接插入对这三个方法的调用），因此在方法返回的最后一刻生效，
 *       排在其它模组 coremod / Mixin 对返回值的所有改写之后。</li>
 * </ul>
 *
 * <p>规则只有两条：持剑且处于防御开启状态时，血量读数永远不低于 20、永远不死；
 * 被处决的目标，血量读数永远为 0。其余实体原样返回，不干预正常游戏。</p>
 */
public final class HighPriority {

    public static final float GUARANTEED_HEALTH = 20.0F;

    private HighPriority() {
    }

    public static float adjustHealth(LivingEntity entity, float value) {
        if (entity == null) {
            return value;
        }
        try {
            if (VoidMark.isCondemned(entity) && value > 0.0F) {
                return 0.0F;
            }
            if (guardsHolder(entity)) {
                if (!Float.isFinite(value)) {
                    return GUARANTEED_HEALTH;
                }
                return Math.max(value, GUARANTEED_HEALTH);
            }
        } catch (Throwable ignored) {
            // 读侧裁决绝不向游戏抛异常。
        }
        return value;
    }

    public static boolean adjustDeadOrDying(LivingEntity entity, boolean value) {
        if (entity == null) {
            return value;
        }
        try {
            if (guardsHolder(entity)) {
                return false;
            }
            if (VoidMark.isCondemned(entity)) {
                return true;
            }
        } catch (Throwable ignored) {
            // 同上。
        }
        return value;
    }

    public static boolean adjustAlive(LivingEntity entity, boolean value) {
        if (entity == null) {
            return value;
        }
        try {
            if (guardsHolder(entity)) {
                return true;
            }
        } catch (Throwable ignored) {
            // 同上。
        }
        return value;
    }

    /** 该实体此刻是否处于「持剑者免死」状态（服务端看每刻重建的名单，客户端额外看本地持剑判定）。 */
    public static boolean guardsHolder(LivingEntity entity) {
        if (entity == null || !WswzConfig.isEnabled("defend.active")) {
            return false;
        }
        if (VoidMark.isProtected(entity)) {
            return !(entity instanceof Player player && CommandGuard.isDeathAllowed(player));
        }
        if (entity.level() != null && entity.level().isClientSide()) {
            return entity instanceof Player player && SwordHolder.holdsSword(player);
        }
        return false;
    }
}
