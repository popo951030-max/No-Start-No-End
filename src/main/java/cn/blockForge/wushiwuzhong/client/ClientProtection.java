package cn.blockforge.wushiwuzhong.client;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import cn.blockforge.wushiwuzhong.logic.SwordHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Locale;

/**
 * 客户端侧的死亡界面 / 红屏屏蔽。
 *
 * <p>只有背包里带着无始无终时才生效，所以不影响其他玩家。</p>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID,
        bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientProtection {

    private ClientProtection() {
    }

    /** 死亡界面永不出现——除非是无始无终特意放行的模组事件死亡。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onScreenOpening(ScreenEvent.Opening event) {
        Screen next = event.getNewScreen();
        if (!clientHoldsSword() || !clientAlive() || next == null || next instanceof WswzConfigScreen) {
            return;
        }
        if (next instanceof DeathScreen) {
            if (WswzConfig.isEnabled("defend.active") || WswzConfig.isEnabled("intercept.third_party_death")) {
                ClientDeathScreenSever.severEnemyGui(next);
                event.setCanceled(true);
            }
            return;
        }
        if (WswzConfig.isEnabled("intercept.third_party_death")
                && (looksLikeDeathScreen(next) || isDeathState())) {
            ClientDeathScreenSever.severEnemyGui(next);
            event.setCanceled(true);
        }
    }

    /** 低血量红屏（VIGNETTE 叠加层）一并隐藏。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRenderOverlay(RenderGuiOverlayEvent.Pre event) {
        if (WswzConfig.isEnabled("defend.active")
                && clientHoldsSword()
                && event.getOverlay().id().equals(VanillaGuiOverlay.VIGNETTE.id())) {
            event.setCanceled(true);
        }
    }

    /** 供 DeathScreenMixin 调用的公共守卫判断，确保与 ScreenEvent.Opening 逻辑一致。 */
    public static boolean shouldBlockDeathScreen() {
        return (WswzConfig.isEnabled("defend.active") || WswzConfig.isEnabled("intercept.third_party_death"))
                && clientHoldsSword() && clientAlive();
    }

    /** 客户端每刻巡检：第三方死亡界面绕开 ScreenEvent.Opening 直接 setScreen 时拖回来。 */
    public static void enforceDeathGuard(Minecraft minecraft) {
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        boolean guardEnabled = WswzConfig.isEnabled("defend.active")
                || WswzConfig.isEnabled("intercept.third_party_death");
        boolean wasDead = isDeathState();
        // 客户端侧血量与死亡状态修复：第三方模组把本地玩家的同步血量写成 0、或推进死亡计时，
        // 会导致渲染层（RenderLivingEvent.Pre 判定 getHealth <= 0 / deathTime > 0）把玩家隐藏、
        // 并弹出自绘死亡画面。这里每刻把持剑者的可见状态拉回满血、清零死亡计时。
        if (guardEnabled && SwordHolder.holdsSword(player)) {
            if (player.deathTime != 0) {
                player.deathTime = 0;
            }
            if (player.hurtTime != 0) {
                player.hurtTime = 0;
            }
            float health = player.getHealth();
            if (!Float.isFinite(health) || health <= 0.0F) {
                player.setHealth(Math.max(20.0F, player.getMaxHealth()));
            }
        }
        if (minecraft.screen == null || !shouldBlockDeathScreen()) {
            return;
        }
        Screen screen = minecraft.screen;
        if (screen instanceof WswzConfigScreen) {
            return;
        }
        if (screen instanceof DeathScreen || looksLikeDeathScreen(screen)
                || (WswzConfig.isEnabled("intercept.third_party_death") && wasDead)) {
            ClientDeathScreenSever.severEnemyGui(screen);
            minecraft.setScreen(null);
        }
    }

    /** 本地玩家是否处于死亡/濒死表现（不依赖任何模组的类名）。 */
    private static boolean isDeathState() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        return player.isDeadOrDying() || player.deathTime > 0
                || player.getHealth() <= 0.0F || !Float.isFinite(player.getHealth());
    }

    /** 按类名判断第三方死亡画面（DeathScreen 子类之外的自绘界面）。 */
    public static boolean looksLikeDeathScreen(Screen screen) {
        if (screen == null) {
            return false;
        }
        for (Class<?> c = screen.getClass(); c != null && c != Screen.class; c = c.getSuperclass()) {
            String name = c.getSimpleName().toLowerCase(Locale.ROOT);
            if (name.contains("death") || name.contains("dead") || name.contains("die")
                    || name.contains("respawn") || name.contains("youdied") || name.contains("you_died")
                    || name.contains("gameover") || name.contains("game_over") || name.contains("fatal")) {
                return true;
            }
        }
        return false;
    }

    private static boolean clientHoldsSword() {
        LocalPlayer player = Minecraft.getInstance().player;
        return player != null && SwordHolder.holdsSword(player);
    }

    /** 真被放行死亡时血量会归零，此时不能挡住死亡界面，否则玩家卡在死亡状态出不来。 */
    private static boolean clientAlive() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        if (player.getHealth() > 0.0F) {
            return true;
        }
        // 第三方模组可在同一帧把同步血量写成 0 并弹死亡屏，此时仍按持剑免死处理，
        // 由 enforceDeathGuard 在该刻把血量副本拉回满血。
        return (WswzConfig.isEnabled("defend.active")
                || WswzConfig.isEnabled("intercept.third_party_death"))
                && SwordHolder.holdsSword(player);
    }
}
