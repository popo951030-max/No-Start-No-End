package cn.blockforge.wushiwuzhong.defense;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import cn.blockforge.wushiwuzhong.boot.WswzLog;
import cn.blockforge.wushiwuzhong.client.ClientProtection;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import cn.blockforge.wushiwuzhong.item.WushiwuzhongSwordItem;
import cn.blockforge.wushiwuzhong.mixin.WswzClientLevelAccessor;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

/**
 * 神器 · 客户端防御（渲染相关）。
 *
 * <ul>
 *   <li><b>防御模式</b>（{@code 防御模式}）：<b>潜行+左键开启 / 潜行+右键关闭</b>——
 *       HUD 全隐藏 + 一切 GUI 关闭（纯 3D 世界视图）+ 右上角"ON"指示器；</li>
 *   <li><b>死亡 GUI 拦截</b>（受 {@code 基础防御} 总闸控制）：受保护玩家死亡界面永不渲染，
 *       每 tick 兜底清除被注入的死亡界面；</li>
 *   <li><b>护盾</b>（受 {@code 基础防御} 总闸控制）：死亡瞬间启动全屏护盾覆盖，覆盖一切画面。</li>
 * </ul>
 *
 * <p>★ 本类的 {@link #clientProtected(Player)} 是<b>客户端一侧</b>的受保护判定入口，
 * 与 {@link WswzDefenseHandler#isProtected(Player)} 同源同闸 —— 两者都不读细分开关，
 * 只看 {@link WswzDefenseHandler#BASE_DEFENSE} 总闸 + 四来源判定。</p>
 */
public final class WswzClientDefense {

    /** 防御模式（手动，潜行+左键开 / 潜行+右键关）。 */
    public static volatile boolean modeActive = false;
    /** 护盾重绘剩余帧数（0 = 关闭）。 */
    public static int shieldTimer = 0;

    private static boolean prevAttack = false;
    private static boolean prevUse = false;
    private static final Map<UUID, Vec3> SAFE_POSITIONS = new ConcurrentHashMap<>();

    private WswzClientDefense() {
    }

    /** 客户端每 tick（由 WswzBackendRenderEvents 调用）。 */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.options == null) {
            return;
        }
        // 防御模式开关：潜行+左键开 / 潜行+右键关（边沿触发，按住不重复）
        // 只在玩家确实持有防御资格（背包持有神器）时才生效——没有资格按快捷键无效
        if (WswzConfig.isEnabled("defend.active")) {
            try {
                boolean shift = mc.player.isShiftKeyDown();
                boolean atk = mc.options.keyAttack.isDown();
                boolean use = mc.options.keyUse.isDown();
                if (shift && atk && !prevAttack && clientProtected(mc.player)) {
                    setMode(true);
                } else if (shift && use && !prevUse) {
                    setMode(false);
                }
                prevAttack = shift && atk;
                prevUse = shift && use;
            } catch (Throwable ignored) {
            }
        }
        // 护盾计时
        if (shieldTimer > 0) {
            shieldTimer--;
        }
        // 复刻永恒之爱的客户端保护：受保护玩家每 tick 回写死亡/移除/渲染状态，
        // 并把自己塞回客户端实体表（被目标模组移出后仍继续渲染与移动）。
        if (clientProtected(mc.player)) {
            try {
                rememberSafePosition(mc.player);
                restoreLocalPlayerState(mc);
            } catch (Throwable ignored) {
            }
        }
        // 死亡 GUI 兜底（GameRenderer Mixin 每帧也会调用；此处 tick 冗余）
        clearDeathScreens();
        // 防御模式：一切 GUI 关闭（第三方直写 mc.screen 也在此清掉）
        if (modeActive && mc.screen != null) {
            try {
                mc.setScreen(null);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 死亡界面清除（tick 与 GameRenderer 每帧共用）：受保护玩家强制清除死亡界面并启动护盾。 */
    public static void clearDeathScreens() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        if (!clientProtected(mc.player) && !ClientProtection.shouldBlockDeathScreen()) {
            return;
        }
        try {
            boolean hadDeathGui = mc.screen instanceof DeathScreen;
            if (hadDeathGui) {
                mc.setScreen(null);
            }
            for (Field f : Minecraft.class.getDeclaredFields()) {
                if (Screen.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object v = f.get(mc);
                    if (v instanceof DeathScreen) {
                        f.set(mc, null);
                        hadDeathGui = true;
                    }
                }
            }
            if (hadDeathGui) {
                startShield();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 防御模式开/关（开启瞬间关闭当前界面）。 */
    public static void setMode(boolean on) {
        modeActive = on;
        if (on) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.screen != null) {
                try {
                    mc.setScreen(null);
                } catch (Throwable ignored) {
                }
            }
            WswzLog.get().info("防御模式开启（HUD 隐藏 + GUI 拦截）；潜行+右键 关闭");
        } else {
            WswzLog.get().info("防御模式关闭");
        }
    }

    public static boolean defenseModeActive() {
        return modeActive;
    }

    public static boolean shieldActive() {
        return shieldTimer > 0;
    }

    public static void startShield() {
        if (!WswzDefenseHandler.baseDefense()) {
            return;
        }
        shieldTimer = 60;
    }

    /** Gui.render 守卫（HEAD）：返回 true ⇒ 取消整个 HUD 渲染。 */
    public static boolean hudGuard(GuiGraphics g) {
        if (shieldTimer > 0) {
            renderShield(g);
            return true;
        }
        if (modeActive) {
            renderIndicator(g);
            return true;
        }
        return false;
    }

    /** 右上角 "ON" 指示器（HUD 全隐藏后唯一状态凭据）。 */
    public static void renderIndicator(GuiGraphics g) {
        if (!modeActive) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null) {
            return;
        }
        int w = mc.getWindow().getGuiScaledWidth();
        String s = "\u00a7bON";
        int tw = mc.font.width(s);
        int x1 = w - tw - 14;
        int y1 = 4;
        g.fill(x1, y1, w - 4, y1 + 12, 0xAA000000);
        g.drawString(mc.font, s, x1 + 5, y1 + 2, 0xFFFFFF);
    }

    /** 最高图层护盾覆盖（覆盖世界与全部 GUI）。 */
    public static void renderShield(GuiGraphics g) {
        int w = g.guiWidth();
        int h = g.guiHeight();
        float f = Math.min(1.0F, shieldTimer / 60.0F);
        int a = (int) (90 * f);
        g.fill(0, 0, w, h, (a << 24) | 0x3D7BFF);
    }

    /**
     * 客户端受保护判定：背包（含副手）持有神器，或本地版本目录有持久化标记（曾持有，丢剑后仍受保护）。
     *
     * <p>★ 总闸在这里 —— {@code 基础防御=false} 时恒 {@code false}，与
     * {@link WswzDefenseHandler#isProtected(Player)} 的入口闸保持一致。</p>
     */
    public static boolean clientProtected(Player p) {
        if (!WswzDefenseHandler.baseDefense()) {
            return false;
        }
        if (p == null) {
            return false;
        }
        try {
            for (ItemStack s : p.getInventory().items) {
                if (s != null && s.getItem() instanceof WushiwuzhongSwordItem) {
                    return true;
                }
            }
            if (p.getOffhandItem().getItem() instanceof WushiwuzhongSwordItem) {
                return true;
            }
        } catch (Throwable t) {
            return false;
        }
        try {
            // 本地持久化：曾持有神器（wushiwuzhong-defense-marks.txt 记录）
            return WswzDefenseHandler.isLocallyMarked(p.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 客户端生命周期保护（复刻自永恒之爱 ClientEvents.ProtectionEvents）
    // ------------------------------------------------------------------

    /** 把本地受保护玩家塞回 ClientLevel 的 byId 表与 tickingEntities 表。 */
    public static void reinsertLocalPlayer(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (!clientProtected(player)) {
            return;
        }
        try {
            if (level.getEntity(player.getId()) != player) {
                ((WswzClientLevelAccessor) level).wswz$addEntity(player.getId(), player);
            }
            EntityTickList ticking = ((WswzClientLevelAccessor) level).wswz$tickingEntities();
            if (ticking != null && !ticking.contains(player)) {
                ticking.add(player);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 清掉被目标模组写入的死亡/移除状态字段，并回写同步血量。 */
    public static void restoreLocalPlayerState(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) {
            return;
        }
        try {
            player.hurtTime = 0;
            player.hurtDuration = 0;
            player.deathTime = 0;
            player.invulnerableTime = 0;
        } catch (Throwable ignored) {
        }
        try {
            player.setAirSupply(player.getMaxAirSupply());
            player.setTicksFrozen(0);
            player.setNoGravity(false);
            player.setDiscardFriction(false);
            player.fallDistance = 0.0F;
            // r37：这里以前每刻都 setDeltaMovement(Vec3.ZERO)，把客户端自己算出来的水平速度与重力
            // 抹掉——表现就是「召唤生物后移速极慢」，生存模式下每刻下落速度被清零、重力永远攒不起来，
            // 人吊在半空下不来。速度只在安全传送（下方 setPos 兜底）时归零，其余时候交给原版物理。
            if (player.getPose() == Pose.DYING) {
                // 只纠正死亡姿势，不覆盖游泳/潜行/爬行等正常姿态。
                player.setPose(Pose.STANDING);
            }
            player.canUpdate(true);
        } catch (Throwable ignored) {
        }
        try {
            Field dead = ObfuscationReflectionHelper.findField(Entity.class, "dead");
            dead.setBoolean(player, false);
        } catch (Throwable ignored) {
        }
        try {
            Field reason = ObfuscationReflectionHelper.findField(Entity.class, "removalReason");
            reason.set(player, null);
        } catch (Throwable ignored) {
        }
        float max = rawMaxHealth(player);
        try {
            player.setHealth(max);
        } catch (Throwable ignored) {
        }
        try {
            WswzDefenseHandler.forceRestoreSyncedHealth(player, max);
        } catch (Throwable ignored) {
        }
        reinsertLocalPlayer(mc);
        if (!isPositionUsable(player, level)) {
            Vec3 safe = SAFE_POSITIONS.get(player.getUUID());
            if (safe == null) {
                safe = fallbackPosition(level);
            }
            try {
                player.setPos(safe.x, safe.y, safe.z);
                player.setDeltaMovement(Vec3.ZERO);
            } catch (Throwable ignored) {
            }
        }
    }

    private static float rawMaxHealth(net.minecraft.world.entity.LivingEntity le) {
        try {
            double max = le.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (Double.isFinite(max)) {
                return (float) Math.max(1.0D, max);
            }
        } catch (Throwable ignored) {
        }
        return 20.0F;
    }

    private static void rememberSafePosition(LocalPlayer player) {
        try {
            if (isPositionUsable(player, (ClientLevel) player.level())) {
                SAFE_POSITIONS.put(player.getUUID(), player.position());
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isPositionUsable(Entity entity, ClientLevel level) {
        try {
            Vec3 pos = entity.position();
            if (!Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)) {
                return false;
            }
            double minY = level.getMinBuildHeight() - 64.0D;
            double maxY = level.getMaxBuildHeight() + 64.0D;
            return pos.y >= minY && pos.y <= maxY
                    && Math.abs(pos.x) <= 30000000.0D && Math.abs(pos.z) <= 30000000.0D;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Vec3 fallbackPosition(ClientLevel level) {
        try {
            BlockPos spawn = level.getSharedSpawnPos();
            double y = Math.max(spawn.getY(), level.getMinBuildHeight() + 1);
            return new Vec3(spawn.getX() + 0.5D, y, spawn.getZ() + 0.5D);
        } catch (Throwable ignored) {
            return new Vec3(0.5D, 64.0D, 0.5D);
        }
    }

}
