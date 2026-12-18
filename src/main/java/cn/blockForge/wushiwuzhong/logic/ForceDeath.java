package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.mixin.LivingEntityAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;

/**
 * 「把死亡这件事真正做完」的唯一入口。
 *
 * <p>1.20.1 里一次死亡要跨过四道闸门，任何一道被别人守住，生物就杀不死或者死得不对：</p>
 * <ol>
 *   <li>{@code hurt()} 一开头就 {@code if (isDeadOrDying()) return false;}——血量已经被按到 0
 *       的目标，伤害根本进不去；</li>
 *   <li>模组重写 {@code hurt()} / {@code setHealth()}，伤害被减伤、上限、护盾吃掉；</li>
 *   <li>{@code die()} 的第一条指令是 {@code ForgeHooks.onLivingDeath}，别的模组取消
 *       {@code LivingDeathEvent} 就会让它当场 {@code return}——于是没有掉落、没有死亡动画；</li>
 *   <li>死亡否决之后，生物只剩一具「血量 0 但没死」的空壳，只能被强行摘除，
 *       玩家看到的就是「血量归 0 之后凭空消失」。</li>
 * </ol>
 *
 * <p>所以这里不再依赖任何单一通道，而是三段递进：</p>
 * <ol>
 *   <li>{@code hurt(MAX_VALUE)}：正常结算，保住模组自己的掉落表、统计数据、死亡音效；</li>
 *   <li>{@code die(source)}：{@code hurt} 被拦、或者被无敌帧吃掉时，直接进死亡流程。
 *       {@code die()} 内部有 {@code !dead} 门闩，重复调用不会二次掉落；</li>
 *   <li>死亡仍被 {@code LivingDeathEvent} 否决时，由 {@link #completeDeathOutOfBand}
 *       自己把掉落结算做完、把 {@code dead} 标记按下去——这是「解除限制」的最后一段。</li>
 * </ol>
 *
 * <p>判定死活一律看 {@code LivingEntity.dead} 字段（{@link LivingEntityAccess} 暴露），
 * 不看 {@code isAlive()}：字节码层会把被处决目标的 {@code getHealth()} 摁成 0，
 * {@code isAlive()} 因此恒为 {@code false}，拿它判定会导致「已经死了却当成还活着」。</p>
 */
public final class ForceDeath {

    private ForceDeath() {
    }

    /** 真正的死亡标记。取不到 Accessor 时退回原版判定，绝不抛异常。 */
    public static boolean isDead(LivingEntity target) {
        if (target == null) {
            return true;
        }
        try {
            return ((LivingEntityAccess) (Object) target).wushiwuzhong$isDead();
        } catch (Throwable ignored) {
            return target.isRemoved() || target.isDeadOrDying();
        }
    }

    /**
     * 「血量归 0」这件事的唯一写入口，**不管死活、每刻都可以调**。
     *
     * <p>为什么不能只在临死那一刻写一次：Goety 使徒这类 Boss 的 {@code hurt()} 在阶段切换、
     * 无敌收招、剧情补血时会把自己治回去（日志里 646 → 649 就是这么来的）。
     * 我们的 {@code dead} 标记一旦置位，追查循环就以为「它已经死了」而不再补刀，
     * 于是它就带着「原版已死 + 自己满血」的状态继续站着。</p>
     *
     * <p>所以这里做两件事，缺一不可：</p>
     * <ol>
     *   <li>{@code setHealth(0)}：走正常写入端，能生效的模组用它就够了；</li>
     *   <li>直接改同步数据表里的血量项：{@code getHealth()} 读的就是这一格。
     *       有些模组把 {@code setHealth} 重写成空实现，但只要它没重写 {@code getHealth}，
     *       这一刀就一定读得出 0。</li>
     * </ol>
     */
    public static void zero(LivingEntity target) {
        if (target == null) {
            return;
        }
        HealthRewrite.zero(target);
    }

    /**
     * 读「它自己认为自己还有多少血」。
     *
     * <p>原版 {@code getHealth()} 只看同步表那一格，而重写了 {@code getHealth()} 的模组实体
     * 根本不看那一格——r17 日志里 {@code after=646.0} 就是这么来的。这里改问它自己声明的
     * 读血量方法，拿到的才是它真正在用的数字。</p>
     */
    public static float trueHealth(LivingEntity target) {
        if (target == null) {
            return 0.0F;
        }
        float own = HealthRewrite.peakNamedHealth(target);
        float vanilla;
        try {
            vanilla = target.getHealth();
        } catch (Throwable ignored) {
            vanilla = 0.0F;
        }
        return Math.max(own, vanilla);
    }

    /** 统一的虚空伤害源：既不算玩家、也不吃任何"免疫某种生物伤害"的判定。 */
    public static DamageSource source(ServerLevel level) {
        return level.damageSources().genericKill();
    }

    /**
     * 对目标执行必杀。
     *
     * @return 死亡是否已经真的成立（掉落、动画、{@code dead} 标记都已到位）
     */
    public static boolean strike(ServerLevel level, LivingEntity target) {
        if (target == null || target.isRemoved()) {
            return true;
        }
        DamageSource source = source(level);
        // 第一段：正常伤害结算。
        if (!isDead(target)) {
            target.invulnerableTime = 0;
            try {
                target.hurt(source, Float.MAX_VALUE);
            } catch (Throwable ignored) {
                // 模组的 hurt 重写抛异常也不影响后面的判死。
            }
        }
        // 第二段：伤害没打进去就直接判死。
        if (!isDead(target) && !target.isRemoved()) {
            // 先撬开「死亡门槛」：不少 Boss 的 die() 第一行是「自己还没开始死就直接 return」。
            unlockDeath(target);
            try {
                target.die(source);
            } catch (Throwable ignored) {
                // 同上，交给第三段。
            }
        }
        if (isDead(target)) {
            return true;
        }
        // 第三段：死亡被否决，自己把死亡结算补完。
        return completeDeathOutOfBand(level, target, source);
    }

    /**
     * 只补「死亡结算」这一段：掉落 + {@code dead} 标记 + 死亡姿势 + 动画广播。
     *
     * <p>被强制摘除的顽固 Boss 走这一手，摘之前先掉东西——不然「打不动的那类」
     * 被摘掉时玩家什么都拿不到。</p>
     */
    public static void settle(ServerLevel level, LivingEntity target) {
        if (target == null || target.isRemoved() || isDead(target)) {
            return;
        }
        completeDeathOutOfBand(level, target, source(level));
    }

    /**
     * 绕过 {@code LivingDeathEvent} 的死亡否决，手动把一次死亡结算做完。
     *
     * <p>做的是 {@code die()} 在被否决之前本来要做的事：掉落表、{@code dead} 标记、
     * 死亡姿势、死亡动画广播。经验与统计在大多数情况下由掉落链本身带出，这里不额外补发，
     * 免得重复给。</p>
     */
    private static boolean completeDeathOutOfBand(ServerLevel level, LivingEntity target, DamageSource source) {
        try {
            LivingEntityAccess access = (LivingEntityAccess) (Object) target;
            access.wushiwuzhong$dropAllDeathLoot(source);
            access.wushiwuzhong$setDead(true);
            target.setPose(Pose.DYING);
            level.broadcastEntityEvent(target, (byte) 3);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 撬开模组 Boss 的「死亡门槛」。
     *
     * <p>Goety 的使徒是典型例子：它的 {@code die()} 第一行就是
     * {@code if (this.deathTime > 0) super.die(source); else this.deathBlow = source;}——
     * 而它自己的 {@code deathTime} 计数要等进入死亡流程才会开始加。于是第一次 {@code die()}
     * 只记了个伤害源就返回，永远死不了。</p>
     *
     * <p>这里只扫模组自己声明的类层级（遇到 {@code net.minecraft.} 立即停手），
     * 把名为 {@code deathTime} / {@code deathTimer} 的数值字段抬到至少 1，
     * 让它的判死分支进得去。原版字段一个都不动。</p>
     */
    private static void unlockDeath(LivingEntity target) {
        for (Class<?> type = target.getClass();
             type != null && !type.getName().startsWith("net.minecraft.");
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String name = field.getName().toLowerCase(Locale.ROOT);
                if (!name.equals("deathtime") && !name.equals("deathtimer")) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Class<?> kind = field.getType();
                    if (kind == int.class) {
                        field.setInt(target, Math.max(field.getInt(target), 1));
                    } else if (kind == float.class) {
                        field.setFloat(target, Math.max(field.getFloat(target), 1.0F));
                    }
                } catch (Throwable ignored) {
                    // 只读字段/被替换过的类型：跳过
                }
            }
        }
    }
}
