package cn.blockforge.wushiwuzhong.logic;

import net.minecraft.world.entity.Entity;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 字节码层的「点名册」。
 *
 * <p>Mixin 注入点每 tick 会被成千上万次调用，如果在那里现场扫背包会直接拖垮主线程。
 * 所以判定全部提前算好，放在这里：</p>
 * <ul>
 *   <li>{@link #PROTECTED}：此刻手持（背包里有）无始无终的玩家实体 id，
 *       由服务器刻统一刷新，整份名单一次替换；</li>
 *   <li>{@link #CONDEMNED}：被无始无终判死的目标实体 id，带到期刻数，
 *       只在这段窗口内对字节码生效。</li>
 * </ul>
 *
 * <p>用实体 id 而不是 UUID：这里是每次受伤、每次判活都会被查的热路径，
 * int 集合的开销比 UUID 小两个数量级；单人游戏里跨维度 id 撞车不影响判定。</p>
 */
public final class VoidMark {

    /** 持剑者名单：id 一旦在这里，任何伤害与死亡调用都落不到他身上。 */
    private static final Set<Integer> PROTECTED = ConcurrentHashMap.newKeySet();

    /** 被处决的目标：id → 到期刻。 */
    private static final Map<Integer, Long> CONDEMNED = new ConcurrentHashMap<>();

    /** 一次处决的生效窗口（刻）。够跑完死亡动画与掉落，又不至于永久污染实体 id。 */
    private static final long CONDEMN_TICKS = 200L;

    /** 单调递增的服务器刻。 */
    private static long clock;

    private VoidMark() {
    }

    /** 由服务器刻推进时钟并清理过期条目。 */
    public static void tickServer() {
        clock++;
        if (clock % 20L == 0L) {
            CONDEMNED.entrySet().removeIf(entry -> entry.getValue() < clock);
        }
    }

    /** 整份替换持剑者名单（服务器刻每刻调用一次，登出也会自动清掉）。 */
    public static void setProtected(Collection<Integer> ids) {
        PROTECTED.clear();
        PROTECTED.addAll(ids);
    }

    public static boolean isProtected(Entity entity) {
        return entity != null && PROTECTED.contains(entity.getId());
    }

    /** 把目标挂进处决窗口，让字节码层开始对它的伤害 / 死亡 / 血量动手。 */
    public static void condemn(Entity entity) {
        if (entity != null) {
            CONDEMNED.put(entity.getId(), clock + CONDEMN_TICKS);
        }
    }

    public static void release(Entity entity) {
        if (entity != null) {
            CONDEMNED.remove(entity.getId());
        }
    }

    public static boolean isCondemned(Entity entity) {
        if (entity == null) {
            return false;
        }
        Long until = CONDEMNED.get(entity.getId());
        return until != null && until >= clock;
    }

    /** 供运行期字节码重变换调用的宽松入口（入参为 Object，避免目标模块解析额外签名）。 */
    public static boolean isCondemnedObject(Object obj) {
        return obj instanceof Entity entity && isCondemned(entity);
    }
}
