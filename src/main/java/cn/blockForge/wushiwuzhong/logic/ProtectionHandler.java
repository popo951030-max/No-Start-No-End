package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingBreatheEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.LivingKnockBackEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 持有者不死 + 死亡事件取消 + 数据回溯。
 *
 * <p>背包里有剑时：</p>
 * <ul>
 *   <li>取消 {@link LivingAttackEvent}、{@link LivingHurtEvent}，任何来源都削不掉血；
 *       指令里靠 {@code hurt()} 造成伤害的（含 {@code /kill}、模组的伤害指令）同样被拦；</li>
 *   <li>取消 {@link LivingDeathEvent}，死亡判定根本不成立；</li>
 *   <li>每 tick 把血量顶回满、把 deathTime / hurtTime / 缺氧值一起复位，
 *       顺带把受伤红屏也一并压掉；</li>
 *   <li>如果别的模组绕过伤害系统直接把玩家实体 {@code setRemoved} 掉，
 *       服务器刻巡检时会把移除标记清掉并把玩家重新挂回世界，血量与状态一并复原。</li>
 * </ul>
 *
 * <p>唯一的例外是 {@link CommandGuard} 判定「玩家正被其它模组的事件推着走」
 * 时放行的 {@code /kill}：那时本处理器会让路，死亡正常发生。</p>
 *
 * <p>死亡界面的屏蔽在客户端侧（见 {@code client.ClientProtection}）。</p>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ProtectionHandler {

    private static final float GUARANTEED_HEALTH = 20.0F;

    /** {@code Entity#unsetRemoved()}，用来把外部塞进来的移除标记抹掉。 */
    private static final Method UNSET_REMOVED = resolveUnsetRemoved();

    private static int lastServerTick = Integer.MIN_VALUE;

    private ProtectionHandler() {
    }

    private static Method resolveUnsetRemoved() {
        try {
            Method method = ObfuscationReflectionHelper.findMethod(Entity.class, "unsetRemoved");
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player
                && SwordHolder.holdsSword(player)
                && !CommandGuard.isDeathAllowed(player)) {
            // 打过来的箭头与投掷物不会因为伤害被取消而消失，插在身上会一直算「正在受伤」，
            // 这里直接把它们扔掉。
            if (event.getSource().getDirectEntity() instanceof Projectile projectile) {
                projectile.discard();
            }
            // 谁动手就处决谁：伤害来源里带着施暴的那只生物，直接把它塞进处决队列。
            // 这一手学自寰宇支配之剑——「打到持剑者身上的伤害，反手让打人的消失」。
            if (event.getSource().getEntity() instanceof LivingEntity attacker
                    && !(attacker instanceof Player)
                    && WswzConfig.isEnabled("defend.reflect")) {
                // r37：处决窗口交给 instakillLiving 在出伤害之后自己挂，这里不再抢先 condemn，
                // 否则 hurt() 会被 isDeadOrDying 挡掉，反击只剩「AI 停住、血没掉」。
                AttackHandler.instakillLiving(attacker.level() instanceof ServerLevel lv ? lv : null, attacker);
            }
            event.setCanceled(true);
        }
    }

    /**
     * 伤害结算的最后一道闸门。
     *
     * <p>{@link LivingHurtEvent} 之后就是 {@code LivingDamageEvent}，此时护甲、附魔、
     * 抗性提升都已经算完，只剩下往血条上扣血。和其它模组（尤其是自带减伤/护盾的）
     * 抢这一层，比只拦 {@code hurt}/{@code attack} 要稳得多。</p>
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDamage(LivingDamageEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player
                && SwordHolder.holdsSword(player)
                && !CommandGuard.isDeathAllowed(player)) {
            event.setCanceled(true);
            player.setHealth(Math.max(GUARANTEED_HEALTH, player.getMaxHealth()));
        }
    }

    /**
     * 摔落伤害走的是 {@link LivingFallEvent}，既不经过 {@code hurt} 也不经过
     * {@code LivingAttackEvent}，是纯旁路。取消事件之外还要把 {@code fallDistance}
     * 清零，否则每 tick 都会重新累积、每 tick 都判一次落地。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onFall(LivingFallEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player && SwordHolder.holdsSword(player)) {
            event.setCanceled(true);
            event.setDistance(0.0F);
            player.resetFallDistance();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingHurt(LivingHurtEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player
                && SwordHolder.holdsSword(player)
                && !CommandGuard.isDeathAllowed(player)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player
                && SwordHolder.holdsSword(player)
                && !CommandGuard.isDeathAllowed(player)) {
            event.setCanceled(true);
            player.setHealth(GUARANTEED_HEALTH);
            player.clearFire();
            player.setRemainingFireTicks(0);
            player.resetFallDistance();
            player.deathTime = 0;
            player.hurtTime = 0;
            player.hurtDuration = 0;
        }
    }

    /**
     * 无始无终的每一次攻击都清空敌对生物的受击冷却（无敌帧）。
     *
     * <p>{@link LivingAttackEvent} 是 {@code hurt()} 最前面发出的，此时把
     * {@code invulnerableTime} 归零，后面那道
     * 「{@code invulnerableTime > 10 就忽略本次伤害}」的判定就永远拦不住这一击；
     * 每次攻击都会重新归零，于是连续攻击也不再被无敌帧吃掉。</p>
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onSwordStrike(LivingAttackEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (!(event.getSource().getEntity() instanceof Player attacker)) {
            return;
        }
        if (!SwordHolder.holdsSword(attacker)) {
            return;
        }
        LivingEntity target = event.getEntity();
        if (target instanceof Enemy) {
            target.invulnerableTime = 0;
        }
    }

    /** 攻击、爆炸、生物行为推来的击退一律取消。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onKnockback(LivingKnockBackEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player && SwordHolder.holdsSword(player)) {
            event.setCanceled(true);
        }
    }

    /**
     * 爆炸的冲击走的是 {@code setDeltaMovement}，绕过了
     * {@link LivingKnockBackEvent}，所以直接把持有者从爆炸影响名单里摘掉，
     * 伤害与击退就都落不到他身上。
     */
    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getLevel().isClientSide()) {
            return;
        }
        event.getAffectedEntities().removeIf(entity ->
                entity instanceof Player player && SwordHolder.holdsSword(player));
    }

    /**
     * 溺水不进血：水下的呼吸判定走的不是伤害事件，只能拦呼吸本身。
     *
     * <p>把 {@code canBreathe} 置真、耗气量置 0，持有者在水里、在细雪里都不会掉气。</p>
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBreathe(LivingBreatheEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.getEntity() instanceof Player player
                && SwordHolder.holdsSword(player)
                && !CommandGuard.isDeathAllowed(player)) {
            event.setCanBreathe(true);
            event.setConsumeAirAmount(0);
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (!WswzConfig.isEnabled("defend.active")) {
            return;
        }
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Player player = event.player;
        if (!SwordHolder.holdsSword(player) || CommandGuard.isDeathAllowed(player)) {
            return;
        }
        // 放行的死亡已经发生：别再把人从死亡状态里拽回来。
        if (player.isDeadOrDying()) {
            return;
        }
        // 血条上限保底 20：有些模组会把最大生命改小（诅咒、成长型血量），
        // 那样「顶回 20」会被原版 clamp 到更低的值，先把上限抬起来。
        AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth != null && maxHealth.getBaseValue() < GUARANTEED_HEALTH) {
            maxHealth.setBaseValue(GUARANTEED_HEALTH);
        }
        // 顶血走 HealthRewrite.restore：它不只调 setHealth，还直写同步数据表那一格、
        // 顺带清 dead 标记与死亡/受击计时。别的模组若重写了 setHealth，
        // 光靠 setHealth(20) 是写不进去的（攻击端就是这个坑，详见 HealthRewrite 的类注释）。
        HealthRewrite.restore(player, GUARANTEED_HEALTH);
        if (player.getAirSupply() < player.getMaxAirSupply()) {
            player.setAirSupply(player.getMaxAirSupply());
        }
        // 火、箭、摔落这三条旁路都不经过伤害事件，逐 tick 单独抹一遍。
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.setArrowCount(0);
        player.setTicksFrozen(0);
        player.resetFallDistance();
        // 虚空伤害也绕开伤害事件：先走虚空救援（末地→基座周围可行走方块、下界→地狱门、其余→重生点/出生点），
        // 救援成功后 y 已被抬高；万一同刻被别的逻辑跳过或救援失败，再用原兜底拉回世界上方。
        Level currentLevel = player.level();
        if (player instanceof ServerPlayer rescuePlayer && player.getY() < currentLevel.getMinBuildHeight() - 2.0D) {
            VoidRescue.watch(rescuePlayer);
        }
        if (player.getY() < currentLevel.getMinBuildHeight() - 8.0D) {
            player.teleportTo(player.getX(), currentLevel.getMinBuildHeight() + 64.0D, player.getZ());
            player.setDeltaMovement(0.0D, 0.0D, 0.0D);
            player.resetFallDistance();
        }
        // 饥饿只补不降：饱食度拉满，饱和度补一点，饥饿效果由 AbilityHandler 拦掉。
        player.getFoodData().eat(20, 1.0F);
        player.deathTime = 0;
        player.hurtTime = 0;
        player.hurtDuration = 0;
    }

    /**
     * 防「Remove 型攻击」。
     *
     * <p>有些模组不走伤害系统，而是直接给玩家实体打一个移除标记
     * （{@code setRemoved(RemovalReason)}），玩家就从世界里消失了。
     * 这里在服务器刻上巡检所有在线的持剑者：一旦发现被移除标记过，
     * 就把标记抹掉、把玩家重新挂回所在维度，再把血量与受伤状态复原。</p>
     *
     * <p>只处理「非正常死亡」的情况：真的走完了放行死亡流程的玩家不会被拽回来。
     * 底层调用全部包在 try/catch 里，任何一步不成立就放弃，绝不让服务器因为
     * 一次恢复失败而崩掉。</p>
     */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            SelfHeal.beat("event.tick");
            tickServer(event.getServer());
        }
    }

    /** 服务端主刻防御巡检入口：同时供 ServerTickEvent 与 MinecraftServer.tickServer TAIL Mixin 调用（同刻去重）。 */
    public static void tickServer(MinecraftServer server) {
        if (server == null) {
            return;
        }
        int tick = server.getTickCount();
        if (lastServerTick == tick) {
            return;
        }
        lastServerTick = tick;
        AntiDisarm.tickServer(server);
        if (!WswzConfig.isEnabled("defend.active")) {
            VoidMark.setProtected(Set.of());
            return;
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        // 字节码层的持剑者名单：每刻整份重建，登出、丢剑、放行死亡都会自动从名单里消失。
        Set<Integer> guarded = new HashSet<>();
        for (ServerPlayer player : players) {
            if (SwordHolder.holdsSword(player)
                    && !CommandGuard.isDeathAllowed(player)
                    && !player.isDeadOrDying()) {
                guarded.add(player.getId());
            }
        }
        VoidMark.setProtected(guarded);
        for (ServerPlayer player : players) {
            if (!player.isRemoved() || player.isDeadOrDying() || CommandGuard.isDeathAllowed(player)) {
                continue;
            }
            if (!SwordHolder.holdsSword(player)) {
                continue;
            }
            restoreRemoved(player);
        }
    }

    private static void restoreRemoved(ServerPlayer player) {
        if (UNSET_REMOVED == null) {
            return;
        }
        try {
            UNSET_REMOVED.invoke(player);
            ServerLevel level = player.serverLevel();
            if (level.getEntity(player.getUUID()) == null) {
                // 先把上一次残留的 UUID / ID 登记从底层集合里扫干净，避免 PESM 重复 UUID 警告
                // 以及 ServerLevel.addPlayer 的 "Force-added player with duplicate UUID" 冲突。
                EntityTable.purge(level, player);
                level.addFreshEntity(player);
            }
            HealthRewrite.restore(player, Math.min(GUARANTEED_HEALTH, player.getMaxHealth()));
            player.setAirSupply(player.getMaxAirSupply());
            player.deathTime = 0;
            player.hurtTime = 0;
            player.hurtDuration = 0;
        } catch (Throwable ignored) {
            // 恢复失败就算了，至少不要让服务端因此崩溃。
        }
    }
}
