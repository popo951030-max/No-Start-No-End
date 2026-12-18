package cn.blockforge.wushiwuzhong.sever;

import cn.blockforge.wushiwuzhong.logic.EntityTable;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 断根用的实体清扫门面。
 *
 * <p>星辉剑原版这里有一整套「移除核心」（prepare → 各层集合清扫 → 回读验证 → finish），
 * 其中大部分集合级清扫无始无终已经在 {@link EntityTable#purge(ServerLevel, Entity)} 里实现
 * （stopTicking / stopTracking + EntityLookup / EntityTickList / EntitySection / knownUuids /
 * callbacks 的反射清扫）。移植时不再重写一遍，直接复用 {@code EntityTable}，
 * 只保留断根需要的两个入口。</p>
 */
public final class EntityRemover {

    private EntityRemover() {
    }

    /**
     * 字段级身份清扫：把实体从服务端所有实体集合里彻底抹掉。
     * <b>不依赖目标模组的 {@code remove()} / {@code discard()}</b>，因此对把这两个方法掏空的
     * 代理实体同样有效。
     *
     * @return 清扫后是否真的查不到了
     */
    public static boolean clearFromLists(LivingEntity living, ServerLevel level) {
        if (living == null || level == null) {
            return false;
        }
        return EntityTable.purge(level, living);
    }

    /**
     * 周期性复查：无始无终的清扫是一次性完成的，没有待复查队列，
     * 保留此入口只为与断根引擎的调用约定一致。
     */
    public static void tickRechecks(MinecraftServer server) {
        // 无待复查队列。
    }

    /** 清空复查状态（世界退出时调用）。 */
    public static void clearRechecks() {
        // 无待复查队列。
    }
}