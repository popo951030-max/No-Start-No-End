package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.entity.PartEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 攻击逻辑总调度：照 wushiwuzhong 的左右键流程加强无始无终。
 *
 * <ul>
 *   <li><b>左键</b>：命中点周围 2 格横扫，只对活物走处决链（只改血与清引用，不移除、不传送）；</li>
 *   <li><b>右键</b>：全维真实实体按右键处决链清净（照参考实现），再补清敌对生物。</li>
 * </ul>
 */
public final class AttackSuite {

    private AttackSuite() {
    }

    /**
     * 左键入口（事件与 Mixin 都汇到这里）。
     *
     * @param player 持剑者
     * @param target 原始命中目标（可为任意实体）
     * @return 是否处理了
     */
    public static boolean onLeftClick(Player player, Entity target) {
        if (player == null || target == null || !WswzConfig.isEnabled("attack.left_click")) {
            return false;
        }
        if (!SwordHolder.holdsSword(player)) {
            return false;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return false;
        }
        boolean handled = false;
        Set<Entity> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (WswzConfig.isEnabled("attack.sweep")) {
            List<Entity> swept = new ArrayList<>();
            try {
                swept.addAll(player.level().getEntitiesOfClass(
                        Entity.class,
                        target.getBoundingBox().inflate(2.0D, 1.0D, 2.0D),
                        entity -> entity != null && unwrap(entity) instanceof LivingEntity));
            } catch (Throwable ignored) {
                // 边界框异常时不横扫，只处理命中目标。
            }
            for (Entity entity : swept) {
                if (entity instanceof Player || entity instanceof Marker) {
                    continue;
                }
                Entity candidate = unwrap(entity);
                if (!(candidate instanceof LivingEntity living) || living == player) {
                    continue;
                }
                if (!visited.add(entity)) {
                    continue;
                }
                visited.add(candidate);
                handled |= strikeLiving(level, living);
            }
        }
        Entity candidate = unwrap(target);
        if (candidate instanceof LivingEntity living && living != player && !(candidate instanceof Marker)
                && (visited.add(target) || visited.add(candidate))) {
            handled |= strikeLiving(level, living);
        }
        return handled;
    }

    /** 左键只对活物生效：命中玩家走原有追查链，其余活物走处决链（都不会移除实体或挪动位置）。 */
    private static boolean strikeLiving(ServerLevel level, LivingEntity living) {
        if (living instanceof Player) {
            AttackHandler.strikeResolved(living);
            return true;
        }
        return AttackHandler.instakillLiving(level, living);
    }

    /**
     * 右键入口：走 {@link RightClickAttack} 的同款右键处决链，随后按开关补清敌对生物。
     *
     * @return 处理掉的实体数量
     */
    public static int onRightClick(ServerPlayer caster) {
        if (caster == null || caster.getServer() == null) {
            return 0;
        }
        int count = RightClickAttack.onRightClick(caster, caster.level());
        return count;
    }

    /** 非活物（掉落物、箭、船、矿车、展示框……）的立即抹除。 */
    public static boolean killNonLiving(ServerLevel level, Entity entity) {
        if (entity == null || entity instanceof Player) {
            return false;
        }
        try {
            entity.setInvisible(true);
            entity.setNoGravity(true);
            entity.setSilent(true);
        } catch (Throwable ignored) {
            // 属性写不进去不影响移除。
        }
        try {
            entity.remove(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
            // 继续走后面的兜底。
        }
        try {
            entity.setRemoved(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
            // 继续走后面的兜底。
        }
        try {
            entity.discard();
        } catch (Throwable ignored) {
            // 继续走后面的兜底。
        }
        try {
            if (level != null && WswzConfig.isEnabled("attack.force")) {
                VoidPurge.evict(level, entity);
            }
        } catch (Throwable ignored) {
            // evict 内部已有兜底。
        }
        DoomBook.mark(entity);
        DoomBook.banType(entity.getType());
        return true;
    }

    private static Entity unwrap(Entity entity) {
        Entity current = entity;
        int guard = 0;
        while (current instanceof PartEntity<?> part && guard++ < 8) {
            current = part.getParent();
        }
        return current;
    }
}
