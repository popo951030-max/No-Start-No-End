package cn.blockforge.wushiwuzhong.client;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.logic.ExitBlocker;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 客户端事件：热键开面板、第三方死亡画面巡检、退出拦截属性同步。
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class WswzClientEvents {

    private static int tickCounter;

    private WswzClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        while (WswzKeyBindings.OPEN_PANEL.consumeClick()) {
            if (minecraft.screen == null) {
                minecraft.setScreen(new WswzConfigScreen());
            }
        }
        if (minecraft.player != null) {
            ClientProtection.enforceDeathGuard(minecraft);
        }
        if (++tickCounter % 20 == 0) {
            ExitBlocker.sync();
        }
    }
}
