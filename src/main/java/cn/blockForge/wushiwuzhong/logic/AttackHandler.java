package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import cn.blockforge.wushiwuzhong.sever.SeverEngine;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.entity.PartEntity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 无始无终的左键攻击：左键点到活物，把它的血量按到 0。
 *
 * <p>用户要的语义很干净：<b>左键只负责血量归 0 + 死亡计时归 0，绝不负责移除</b>。
 * 移除是右键的职责（见 {@link VoidPurge#remove}）。</p>
 *
 * <h2>这一版为什么把「摘除」整条链删了</h2>
 * <p>r18 之前这里有一条 {@code GIVE_UP_TICKS} 兜底：血量按不下去、追满 30 刻就
 * {@code vanish()}——先冻结、再 {@link VoidPurge#evict} 把它从服务端的实体表里抠掉。
 * 那本来是给「打不动的 Boss」准备的，但它违反了左键的语义：玩家实测看到的就是
 * 「左键点一下，1.4 秒后生物凭空消失」，和右键的效果没有区别。</p>
 *
 * <p>现在这条链整条删除，连 {@code EVICTING} 反复摘除名单一起去掉。左键能做的事只剩下：</p>
 * <ol>
 *   <li>走完 {@link ForceDeath#strike} 的三段死亡流程（伤害 → 判死 → 死亡否决时手动补结算）；</li>
 *   <li>把血量从各条通道按到 0（{@link HealthRewrite}），并每刻续压，销掉它的回血口子；</li>
 *   <li>剥夺行动能力（{@link #suppress}），让它在被处决的这段时间里打不了人也走不了路。</li>
 * </ol>
 *
 * <p>目标留在世界里。原版死亡流程如果走通，它会像正常生物一样走完死亡动画、
 * 由游戏自己清理；走不通，它就带着 0 血站在那里——那也是玩家要的「血量归 0」。</p>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class AttackHandler {

    /**
     * 目标最多被追着压多少刻，防止残留条目永久占着内存。
     *
     * <p>400 刻 = 20 秒：够走完一遍死亡动画，也够把模组 Boss 的几轮自愈全部压回去。
     * 用完就放手，目标留在世界里，不会被摘掉。</p>
     */
    private static final int MAX_CHASE_TICKS = 400;

    /** 处决名单：实体 UUID → 剩余追查刻数。 */
    private static final Map<UUID, Integer> CONDEMNED = new ConcurrentHashMap<>();

    /** 同刻防重入表：避免 Interact/Attack/EventBus 三路在同一个服务器刻对同一目标重复执行三次。 */
    private static final Map<UUID, Integer> LAST_STRIKE_TICK = new ConcurrentHashMap<>();

    private static int lastServerTick = Integer.MIN_VALUE;

    private AttackHandler() {
    }

    /** 左键攻击：先接过来，改写成一刀见血。 */
    @SubscribeEvent
    public static void onAttack(AttackEntityEvent event) {
        Player attacker = event.getEntity();
        if (!WswzConfig.isEnabled("attack.left_click") || !SwordHolder.holdsSword(attacker)) {
            return;
        }
        Entity target = event.getTarget();
        if (target == null || target == attacker) {
            return;
        }
        // 原版结算整个取消，改由下面这条链负责。
        event.setCanceled(true);
        AttackSuite.onLeftClick(attacker, target);
    }

    /** Mixin 直连左键入口（Player.attack / ServerboundInteractPacket），不依赖 Forge 事件总线。 */
    public static boolean strikeFromMixin(Player attacker, Entity rawTarget) {
        if (attacker == null || !WswzConfig.isEnabled("attack.left_click") || !SwordHolder.holdsSword(attacker)) {
            return false;
        }
        if (rawTarget == null || rawTarget == attacker) {
            return false;
        }
        return AttackSuite.onLeftClick(attacker, rawTarget);
    }

    public static void strikeResolved(LivingEntity living) {
        if (!(living.level() instanceof ServerLevel level)) {
            return;
        }
        int tick = level.getServer().getTickCount();
        if (Integer.valueOf(tick).equals(LAST_STRIKE_TICK.put(living.getUUID(), tick))) {
            return;
        }
        // 取证：把这个目标的类、血量、是否活体记一笔（同类只记一次）。
        Probe.hit(living);
        if (living instanceof Player) {
            boolean died = execute(level, living, true);
            // r37：先出伤害再挂处决窗口。
            // 旧顺序是先 condemn 再 execute——处决窗口会让 LivingEntity.isDeadOrDying()
            // 直接返回 true，而 1.20.1 的 hurt() 开头就拿它当「已经死了」提前 return false，
            // 于是第一刀根本没有伤害结算（血条不动、客户端也收不到掉血），
            // 同时死透的实体 AI 被冻住、死亡动画又被每刻清零，表现就是「点一下、没伤害、AI 停几秒」。
            condemn(living);
            DoomBook.mark(living);
            // r37：断根（清引用）——把静态容器里指向目标的引用摘掉。
            SeverEngine.trySever(living, living instanceof Player p ? p : null, level, "leftClick-player");
            return;
        }
        instakillLiving(level, living);
    }

    /**
     * 对一个活物执行完整处决：改血 → 判死 → 强力移除 → 记进禁忌/追命名单。
     *
     * @return 死亡是否真的成立
     */
    public static boolean instakillLiving(ServerLevel level, LivingEntity target) {
        if (level == null || target == null || target instanceof Player) {
            return false;
        }
        // 第一刀必须在「未进处决窗口」的状态下打出去，否则 hurt() 会被 isDeadOrDying 提前挡掉。
        boolean died = execute(level, target, true);
        condemn(target);
        DoomBook.banType(target.getType());
        DoomBook.mark(target);
        // r37：断根（清引用）——静态根 BFS 摘掉第三方容器里对目标的引用。
        SeverEngine.trySever(target, null, level, "leftClick");
        // r27：左键只改血 + 清引用（禁忌/追命名单）。不再摘除实体、不夺渲染、不动碰撞箱与位置。
        return died;
    }

    /** 把 Forge 多部位实体（如末影龙及模组多段 Boss 的 PartEntity）剥回母体 LivingEntity。 */
    public static LivingEntity unwrapLiving(Entity target) {
        Entity current = target;
        int guard = 0;
        while (current instanceof PartEntity<?> part && guard++ < 8) {
            current = part.getParent();
        }
        return current instanceof LivingEntity living ? living : null;
    }

    /**
     * 把目标挂进追查名单。
     *
     * <p>除了左键，防御侧的「谁打我我就杀谁」也走这一条，外部模组由此可以把
     * 攻击者直接拉进处决队列。</p>
     */
    public static void condemn(LivingEntity target) {
        CONDEMNED.put(target.getUUID(), MAX_CHASE_TICKS);
        // 同步给字节码层：让它的伤害免疫、死亡否决、自愈全部失效。
        VoidMark.condemn(target);
    }

    /** 每一刻把处决名单里的目标再按一遍，别的模组护住也留不住它的命。 */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            tickServer(event.getServer());
        }
    }

    /** 服务端主刻清扫入口：同时供 ServerTickEvent 与 MinecraftServer.tickServer TAIL Mixin 调用（同刻去重）。 */
    public static void tickServer(MinecraftServer server) {
        if (server == null) {
            return;
        }
        int tick = server.getTickCount();
        if (lastServerTick == tick) {
            return;
        }
        lastServerTick = tick;
        if (!LAST_STRIKE_TICK.isEmpty()) {
            LAST_STRIKE_TICK.clear();
        }
        // 时钟要先走，字节码层的处决窗口与持剑者名单都按这个刻数计时。
        VoidMark.tickServer();
        // 启动后第一刻核对一次：字节码层的处理器到底挂上了几个。
        Probe.handlers();
        if (!WswzConfig.isEnabled("attack.cycle")) {
            CONDEMNED.clear();
        } else if (!CONDEMNED.isEmpty()) {
            Iterator<Map.Entry<UUID, Integer>> iterator = CONDEMNED.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<UUID, Integer> entry = iterator.next();
                LivingEntity target = locate(server, entry.getKey());
                int left = entry.getValue() - 1;
                if (target == null || left <= 0) {
                    iterator.remove();
                    continue;
                }
                if (target.isRemoved()) {
                    // 它已经被游戏自己清理掉了（正常死亡流程走完），追查到此为止。
                    iterator.remove();
                    continue;
                }
                if (!(target.level() instanceof ServerLevel level)) {
                    iterator.remove();
                    continue;
                }
                int attempt = MAX_CHASE_TICKS - left + 1;
                entry.setValue(left);
                // 第一层：按名字找血条字段（health / hp / life …）。
                SpecialHealth.neuter(target);
                // 第二层：不看名字，只把「值等于当前血量 / 最大血量」的数值槽抹成 0。
                if (WswzConfig.isEnabled("health.sweep")) {
                    Probe.sweep(target, MemorySweep.erase(target));
                }
                // 判死活看 dead 标记，不看 isAlive()——见类注释。
                // 这里刻意不加 `if (!ForceDeath.isDead(target))`：死了也要继续压血，
                // 否则模组 Boss 会在「原版已死 + 自己回血」的状态下继续站桩放技能。
                // 追查期的补刀：死亡计时不再每刻归零，否则死亡动画永远停在第一帧、AI 一直僵着。
                execute(level, target, false);
                Probe.present(target, attempt);
                // 到此为止。**不再有摘除**：目标留在世界里，血量、行动、回血都被摁住，
                // 追查窗口一过就放手。历史上那条 GIVE_UP_TICKS → vanish 的兜底
                // 正是「左键点一下、生物凭空消失」的来源，已经整条删除。
            }
        }
        // 禁忌类型 / 追命名单：照 wushiwuzhong 的循环处决，每刻补刀。
        DoomBook.sweep(server);
        // 断根后的清理窗口（下一 tick 清残留 / 同包孤儿 / 延迟摘除）。
        SeverEngine.tickPostSeverPurge(server);
        // 面板里「拦截关闭游戏进程」开关每 20 刻同步到系统属性。
        if (tick % 20 == 0) {
            ExitBlocker.sync();
        }
        // 代码自癒 / 反拦截巡检。
        SelfHeal.tickServer(server);
    }

    /**
     * 一刀见血。
     *
     * <p>先交给 {@link ForceDeath#strike} 走完「伤害 → 直接判死 → 死亡否决时手动补结算」三段，
     * 成功后再把血量钉在 0、死亡计时归 0。血量放在判死之后写，是因为 1.20.1 的
     * {@code hurt()} 开头就把 {@code getHealth() <= 0} 的目标当已死直接返回，
     * 先写 0 会让必杀的第一段自己挡住自己。</p>
     *
     * @return 死亡是否真的成立
     */
    private static boolean execute(ServerLevel level, LivingEntity target, boolean resetDeathTime) {
        VoidPurge.stripTotems(target);
        // 自带血条的 Boss：先把第二条血也按到 0，再走死亡链。
        SpecialHealth.neuter(target);
        target.addTag(VoidPurge.STRIKE_TAG);
        // 进入本刀之前是否已经死过：DoomBook.sweep 每刻会对追命目标重入 instakillLiving，
        // 已进入死亡流程的实体不能再把 deathTime 归零（否则 tickDeath 永远到不了 20，卡在倒地状态）。
        boolean alreadyDead = ForceDeath.isDead(target);
        try {
            boolean died = ForceDeath.strike(level, target);
            // 血量归 0 —— 不管死亡成不成立都写。
            // 只在死亡后才写是不够的：`dead` 一旦置位，追查循环就以为「已经死了」不再补刀，
            // 而模组 Boss 的阶段切换、无敌收招会把自己治回去（日志里 646 → 649 就这么来的）。
            // 所以「写血」这一刀每刻都落，销的是它回血的口子，不是死亡结算。
            if (WswzConfig.isEnabled("health.rewrite")) {
                Probe.zeroing(target);
                // getHealth() 在处决窗口内被 Mixin 固定成 0，不能当条件；ensurePatched 只负责给
                // 「自己重写了 getHealth 的模组类」补一次重变换，两者都不该挡住真正的写血。
                VoidRetransformer.ensurePatchedIfNeeded(target);
                if (target.getHealth() > 0.0F || VoidMark.isCondemnedObject(target)) {
                    HealthRewrite.zero(target);
                }
            }
            // 死亡计时归 0：只对「本刀之前还没死」的目标做一次；已在死亡动画中的实体保持进度。
            if (resetDeathTime && !alreadyDead) {
                target.deathTime = 0;
            }
            return died;
        } finally {
            target.removeTag(VoidPurge.STRIKE_TAG);
        }
    }

    /**
     * 处决窗口内剥夺行为：不攻击、不移动、不索敌。
     *
     * <p>这一步是为了「一刀下去就该停手」的体感——不管它的血条藏在哪里，先让它这一两秒
     * 打不了人也走不了路，剩下的交给抹血。</p>
     */
    private static void suppress(LivingEntity target) {
        try {
            target.setDeltaMovement(0.0D, 0.0D, 0.0D);
            target.setInvulnerable(false);
            target.hurtTime = 0;
            target.invulnerableTime = 0;
            if (target instanceof net.minecraft.world.entity.Mob mob) {
                mob.setNoAi(true);
                mob.setTarget(null);
                mob.getNavigation().stop();
                mob.setPersistenceRequired();
            }
        } catch (Throwable throwable) {
            // 剥夺失败不影响后面的抹血，但失败要留痕——静默吞掉的话，
            // 现场只会表现成「处决期里它还在动」，日志上一个字都查不到。
            Probe.resolveFail(target.getClass().getName(),
                    "suppress: " + throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
        }
    }

    /** 按 UUID 在全部维度里找回目标。 */
    private static LivingEntity locate(MinecraftServer server, UUID id) {
        for (ServerLevel level : levels(server)) {
            Entity entity = level.getEntity(id);
            if (entity instanceof LivingEntity living) {
                return living;
            }
        }
        return null;
    }

    private static List<ServerLevel> levels(MinecraftServer server) {
        List<ServerLevel> all = new ArrayList<>();
        server.getAllLevels().forEach(all::add);
        return all;
    }
}
