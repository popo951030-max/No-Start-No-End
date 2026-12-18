package cn.blockforge.wushiwuzhong.logic;

import com.mojang.logging.LogUtils;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 诊断探针：只在「左键打不死」的时候说话，把那个实体的底细摊到日志里。
 *
 * <p>输出刻意全用 ASCII：这台机器上的 {@code latest.log} 是 GBK 记的，中文写进去会被
 * 编码器换成 {@code ?}，取证信息全废，所以这里只用英文键值对，任何编码下都读得出来。
 * 检索用 {@code [WSWZ]} 前缀。</p>
 *
 * <p>同一个类只报告一次，避免每刻刷屏。</p>
 */
public final class Probe {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String TAG = "[WSWZ]";

    /** 已经报告过的条目，避免重复刷屏。 */
    private static final Set<String> ONCE = ConcurrentHashMap.newKeySet();

    /** 一次最多倾泻多少个字段，防止某些数据驱动的实体把日志写爆。 */
    private static final int MAX_FIELDS = 80;

    /** 单个值的文本最长多少字符。 */
    private static final int MAX_TEXT = 60;

    private Probe() {
    }

    /** 左键命中时报告一次：这东西到底是不是活体、原版血量是多少。 */
    public static void hit(Entity target) {
        if (target == null || !ONCE.add("hit:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} hit class={} living={} health={} max={}",
                TAG, target.getClass().getName(), target instanceof LivingEntity,
                brief(target instanceof LivingEntity living ? living.getHealth() : null),
                brief(target instanceof LivingEntity living ? living.getMaxHealth() : null));
    }

    /**
     * 处决链跑过一遍之后，它还待在世界上：把状态、字段、同步数据全打出来。
     *
     * <p>第 1 / 20 / 60 / 140 刻各打一次（看它的真血条在哪个字段、哪条数值被它自己补回去）。
     * 字段与同步表的完整快照只在「这个类第一次被观测到」时打一次——
     * 以前写成 {@code attempt == 1}，可第一刻那一条会被别的日志吞掉，
     * 导致现场只剩 attempt=20，一条字段都没留下。</p>
     */
    public static void present(LivingEntity target, int attempt) {
        if (attempt != 1 && attempt != 20 && attempt != 60 && attempt != 140) {
            return;
        }
        String type = target.getClass().getName();
        if (ONCE.add("dump:" + type)) {
            LOGGER.info("{} present attempt={} class={} dead={} removed={} invuln={} deathTime={} health={} trueHealth={} max={} ai={} condemned={} protected={}",
                    TAG, attempt, type, ForceDeath.isDead(target), target.isRemoved(),
                    target.isInvulnerable(), target.deathTime, target.getHealth(), ForceDeath.trueHealth(target),
                    target.getMaxHealth(),
                    target instanceof Mob mob ? !mob.isNoAi() : "n/a",
                    VoidMark.isCondemned(target), VoidMark.isProtected(target));
            LOGGER.info("{} readout class={} {}", TAG, type, HealthRewrite.readout(target));
            dumpFields(target);
            dumpSyncedData(target);
            return;
        }
        if (!ONCE.add("present:" + type + ":" + attempt)) {
            return;
        }
        LOGGER.info("{} present attempt={} class={} dead={} removed={} invuln={} deathTime={} health={} trueHealth={} max={} ai={} condemned={} protected={}",
                TAG, attempt, type, ForceDeath.isDead(target), target.isRemoved(),
                target.isInvulnerable(), target.deathTime, target.getHealth(), ForceDeath.trueHealth(target),
                target.getMaxHealth(),
                target instanceof Mob mob ? !mob.isNoAi() : "n/a",
                VoidMark.isCondemned(target), VoidMark.isProtected(target));
    }

    /**
     * 写血链跑过一遍之后回报：四条通道各走通了没有、它自己还承认多少血。
     *
     * <p>这是本版最重要的一条日志。判读方式：</p>
     * <ul>
     *   <li>{@code channels=0}：四条通道全被挡——{@code setHealth} 抛异常、没有名字带 health 的
     *       setter、同步表条目也写不进，这种情况几乎只可能是它的 {@code SynchedEntityData}
     *       自己整张被换了；</li>
     *   <li>{@code 0 < channels < 4}：部分通道失效，看 {@code readout} 里哪一项还是非 0 就知道谁在护驾；</li>
     *   <li>{@code getHealth=0 synced=0 raw=0}：血槽已经空了，它还在世界里是因为它自己不认死
     *       （交给 {@link ForceDeath} 的三段式），不再是我的问题。</li>
     * </ul>
     */
    public static void zeroing(LivingEntity target) {
        if (target == null) {
            return;
        }
        String type = target.getClass().getName();
        float before = safeHealth(target);
        int channels = HealthRewrite.zeroEverywhere(target);
        String readout = HealthRewrite.readout(target);
        float after = safeHealth(target);
        // 只在「第一次写」与「写完了又涨回去」这两种时机说话，避免每刻刷屏。
        String key = "zeroing:" + type;
        boolean first = ONCE.add(key + ":first");
        boolean regrew = after > 0.0F && before <= 0.0F;
        if (!first && !(regrew && ONCE.add(key + ":regrew"))) {
            return;
        }
        LOGGER.info("{} zeroing class={} before={} after={} channels={} {}", TAG, type,
                before, after, channels, readout);
    }

    private static float safeHealth(LivingEntity target) {
        try {
            return target.getHealth();
        } catch (Throwable ignored) {
            return -1.0F;
        }
    }

    /**
     * {@code LivingEntity.getHealth()} 的 RETURN 注入被真正调用了一次。
     *
     * <p>这条日志是判定「我的读血改写到底有没有落到这个目标身上」的唯一证据：</p>
     * <ul>
     *   <li>日志里出现 {@code readhit}：目标的 {@code getHealth()} 确实穿过挂在我身上的注入点，
     *       那么 {@code condemned=true} 时读回非 0 就说明改写条件没命中，而不是注入没生效；</li>
     *   <li>完全没有 {@code readhit}：它的 {@code getHealth()} 调用根本不经过
     *       {@code LivingEntity} 的那段字节码（目标类自己有一份同样的方法，或被别的 Mixin 抢先改写了），
     *       此时只能靠直接写同步表字段。</li>
     * </ul>
     */
    public static void readHit(LivingEntity target, float value) {
        if (target == null) {
            return;
        }
        String key = "readhit:" + target.getClass().getName();
        boolean first = ONCE.add(key + ":first");
        boolean escalated = value > 0.0F && ONCE.add(key + ":value");
        if (!first && !escalated) {
            return;
        }
        // 注意：这条日志是从 getHealth() 的 RETURN 注入里出来的，
        // 所以下面绝不能再碰 getHealth()（readout 会调它），否则直接无限递归。
        LOGGER.info("{} readhit class={} value={} condemned={} removed={} raw={}", TAG,
                target.getClass().getName(), value, VoidMark.isCondemned(target), target.isRemoved(),
                HealthRewrite.rawReadout(target));
    }

    /**
     * 值匹配抹除跑过一遍之后，报告抹掉了多少槽、抹完它自己报的血量是多少。
     *
     * <p>只看两件事：{@code hits} 大于 0 说明「值等于血量」的槽确实存在并被我们按掉了；
     * {@code health} 降下来说明它自己读血也读到了 0——那一刻它的死亡判定就该自己走了。</p>
     */
    public static void sweep(LivingEntity target, int hits) {
        if (target == null || hits <= 0) {
            return;
        }
        if (!ONCE.add("sweep:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} sweep class={} hits={} health={} max={}", TAG, target.getClass().getName(),
                hits, target.getHealth(), target.getMaxHealth());
    }

    /**
     * 写血跑到「按名字调 setter + 直写同步表」之后，报告它自己还承认多少血。
     *
     * <p>{@code setters} 是被调到的写血量方法数，{@code peak} 是把它自己声明的读血量方法
     * 全调一遍之后读到的最大值。{@code peak=0} 才是真的把它按死了；
     * {@code peak} 仍是几百，说明它的血既不在原版同步表、也不在任何叫 health 的方法后面。</p>
     */
    public static void rewrite(LivingEntity target, float before, int setters) {
        if (target == null) {
            return;
        }
        String key = "rewrite:" + target.getClass().getName();
        if (!ONCE.add(key + ":first") || before <= 0.0F) {
            return;
        }
        LOGGER.info("{} rewrite class={} before={} setters={} vanilla={} peak={} getHealthDecl={} setHealthDecl={}",
                TAG, target.getClass().getName(), before, setters, target.getHealth(),
                HealthRewrite.peakNamedHealth(target),
                declaring(target.getClass(), "getHealth"), declaring(target.getClass(), "setHealth"));
    }

    /**
     * 写血量到底生不生效：先读一次，写 0，再读一次。
     *
     * <p>这是判定「它的类有没有自己重写 {@code setHealth} / {@code getHealth}」最直接的办法——
     * 写进去读回 0 说明写入端是通的，读回非 0 说明它那套血根本不在原版字段里。</p>
     */
    public static void writeBack(LivingEntity target, float before) {
        if (target == null || !ONCE.add("writeback:" + target.getClass().getName())) {
            return;
        }
        try {
            target.setHealth(0.0F);
        } catch (Throwable failure) {
            LOGGER.info("{} writeback class={} failed={}", TAG, target.getClass().getName(),
                    failure.getClass().getSimpleName());
            return;
        }
        LOGGER.info("{} writeback class={} before={} after={} getHealthDecl={} setHealthDecl={}",
                TAG, target.getClass().getName(), before, target.getHealth(),
                declaring(target.getClass(), "getHealth"), declaring(target.getClass(), "setHealth"));
    }

    /** 这些方法到底声明在哪个类上：返回 LivingEntity = 没有重写，返回模组类 = 被它自己接管了。 */
    private static String declaring(Class<?> type, String method) {
        String[] candidates = method.equals("setHealth")
                ? new String[]{"m_21153_", "setHealth"}
                : new String[]{"m_21223_", "getHealth"};
        for (String name : candidates) {
            try {
                Class<?> owner = method.equals("setHealth")
                        ? type.getMethod(name, float.class).getDeclaringClass()
                        : type.getMethod(name).getDeclaringClass();
                return owner.getSimpleName() + "/" + name;
            } catch (Throwable ignored) {
                // 运行时是 SRG 名，先试 SRG 再试官方名。
            }
        }
        return "n/a";
    }

    /** 启动时报告字节码层的处理器到底挂上了几个（Mixin 静默失败时看不见，这里点名核对）。 */
    public static void handlers() {
        if (!ONCE.add("handlers")) {
            return;
        }
        LOGGER.info("{} handlers LivingEntity={} Entity={}", TAG,
                handlerNames(LivingEntity.class), handlerNames(Entity.class));
    }

    /**
     * 列出字节码层真实挂上的处理器。
     *
     * <p>Mixin 落地后处理方法会被改名成 {@code handler$zzz000$wushiwuzhong$xxx}，
     * 所以按「名字里含 {@code wushiwuzhong$}」来收，而不是以前缀匹配——之前那版前缀匹配
     * 把 8 个注入点全漏掉了，只留下三个 {@code @Accessor}，白白误导了一轮排查。</p>
     */
    private static String handlerNames(Class<?> owner) {
        List<String> names = new ArrayList<>();
        try {
            for (java.lang.reflect.Method method : owner.getDeclaredMethods()) {
                String name = method.getName();
                int at = name.indexOf("wushiwuzhong$");
                if (at < 0) {
                    continue;
                }
                String shortName = name.substring(at + "wushiwuzhong$".length());
                names.add(name.startsWith("handler$") ? shortName + "*" : shortName);
            }
        } catch (Throwable failure) {
            return "<" + failure.getClass().getSimpleName() + ">";
        }
        java.util.Collections.sort(names);
        return names.toString();
    }

    /** 摘除动作做完之后，服务端替身表里还查不查得到它（ASCII，任何编码都读得出）。 */
    public static void purged(Entity target, boolean stillRegistered) {
        if (target == null) {
            return;
        }
        if (!ONCE.add("purged:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} purged class={} stillRegistered={}", TAG, target.getClass().getName(), stillRegistered);
    }

    /** 冻结并摘除时报告一次。 */
    public static void vanish(Entity target) {
        if (target == null || !ONCE.add("vanish:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} vanish class={} frozen=true reEvict=40", TAG, target.getClass().getName());
    }

    /** 摘除之后它还在世界里（自己挂回去了，或者摘除被拦了）。 */
    public static void stillHere(Entity target) {
        if (target == null || !ONCE.add("still:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} stillHere class={} removed={} dead={}", TAG, target.getClass().getName(),
                target.isRemoved(), target instanceof LivingEntity living && ForceDeath.isDead(living));
    }

    /** 摘除 40 刻后它还在世界里：说明它有复活/驻留逻辑，重新开一轮处决。 */
    public static void revived(Entity target) {
        if (target == null || !ONCE.add("revived:" + target.getClass().getName())) {
            return;
        }
        LOGGER.info("{} revived class={} removed={} dead={}", TAG, target.getClass().getName(),
                target.isRemoved(), target instanceof LivingEntity living && ForceDeath.isDead(living));
    }

    // ------------------------------------------------------------------
    // 现场取证
    // ------------------------------------------------------------------

    /** 把实体整条类链上的实例字段值列出来；模组自己声明的类排在前面。 */
    private static void dumpFields(LivingEntity target) {
        List<String> lines = new ArrayList<>();
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || lines.size() >= MAX_FIELDS) {
                    continue;
                }
                String label = type.getSimpleName() + "." + field.getName() + " (" + field.getType().getSimpleName() + ")";
                try {
                    field.setAccessible(true);
                    lines.add(label + " = " + brief(field.get(target)));
                } catch (Throwable failure) {
                    lines.add(label + " = <unreadable " + failure.getClass().getSimpleName() + ">");
                }
            }
            if (lines.size() >= MAX_FIELDS) {
                break;
            }
        }
        LOGGER.info("{} fields class={} count={} :: {}", TAG, target.getClass().getSimpleName(),
                lines.size(), String.join(" | ", lines));
    }

    /** 把 SynchedEntityData 里所有同步项打出来——很多模组血条就在这里面。 */
    private static void dumpSyncedData(LivingEntity target) {
        try {
            SynchedEntityData data = target.getEntityData();
            Field items = fieldOf(SynchedEntityData.class, "f_135345_", "itemsById", "items");
            if (items == null) {
                LOGGER.info("{} synced class={} skipped=noField", TAG, target.getClass().getSimpleName());
                return;
            }
            items.setAccessible(true);
            if (!(items.get(data) instanceof Map<?, ?> map)) {
                LOGGER.info("{} synced class={} skipped=notMap", TAG, target.getClass().getSimpleName());
                return;
            }
            Field itemValue = fieldOf(SynchedEntityData.DataItem.class, "f_135391_", "value");
            List<String> lines = new ArrayList<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object value = entry.getValue();
                if (itemValue != null) {
                    try {
                        itemValue.setAccessible(true);
                        value = itemValue.get(value);
                    } catch (Throwable ignored) {
                        // 拿不到内部值就退回到条目本身的文本
                    }
                }
                lines.add("#" + entry.getKey() + "=" + brief(value));
            }
            LOGGER.info("{} synced class={} count={} :: {}", TAG, target.getClass().getSimpleName(),
                    lines.size(), String.join(" | ", lines));
        } catch (Throwable failure) {
            LOGGER.info("{} synced class={} failed={}:{}", TAG, target.getClass().getSimpleName(),
                    failure.getClass().getSimpleName(), failure.getMessage());
        }
    }

    /** 按名字找字段：SRG 名优先，找不到再试官方名，最后沿父类往上找。 */
    private static Field fieldOf(Class<?> owner, String... names) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : names) {
                try {
                    return type.getDeclaredField(name);
                } catch (NoSuchFieldException ignored) {
                    // 换下一个名字
                }
            }
        }
        return null;
    }

    /** 当某个 condemned 目标的回血/自愈写入被 SynchedEntityDataMixin 拦下时记录。 */
    public static void recordHealBlocked(LivingEntity living, int accessorId, float amount) {
        String key = "heal:" + living.getClass().getName() + ":" + accessorId;
        if (ONCE.add(key)) {
            LOGGER.info("{} heal-blocked class={} accessorId={} attemptedAmount={}",
                    TAG, living.getClass().getName(), accessorId, amount);
        }
    }

    /** 记录反射或解析失败，避免静默吞异常。 */
    public static void resolveFail(String targetName, String detail) {
        LOGGER.warn("{} resolve-fail target={} detail={}", TAG, targetName, detail);
    }

    /** 值转短文本：数字照抄，字符串截断，容器只报数量，其它报类名。 */
    private static String brief(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number number) {
            return number.toString();
        }
        if (value instanceof CharSequence text) {
            String s = text.toString();
            return "\"" + (s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s) + "\"";
        }
        if (value instanceof Map<?, ?> map) {
            return value.getClass().getSimpleName() + "(size=" + map.size() + ")";
        }
        if (value instanceof Collection<?> collection) {
            return value.getClass().getSimpleName() + "(size=" + collection.size() + ")";
        }
        String text = value.getClass().getSimpleName();
        try {
            String printed = String.valueOf(value);
            if (!printed.equals(value.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(value)))) {
                text += "(" + (printed.length() > MAX_TEXT ? printed.substring(0, MAX_TEXT) : printed) + ")";
            }
        } catch (Throwable ignored) {
            // toString 抛异常就别打内容了
        }
        return text;
    }
}
