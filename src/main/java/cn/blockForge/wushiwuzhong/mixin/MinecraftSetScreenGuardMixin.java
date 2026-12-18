package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.client.ClientDeathScreenSever;
import cn.blockforge.wushiwuzhong.client.ClientProtection;
import cn.blockforge.wushiwuzhong.client.WswzConfigScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 学习 star_sword 的 FakeDeathScreenGuard：在 {@code Minecraft.setScreen} 的字节码入口
 * 直接拦下第三方从事件之外塞进来的死亡画面（不走 ScreenEvent.Opening）。
 */
@Mixin(value = Minecraft.class, priority = 2000)
public abstract class MinecraftSetScreenGuardMixin {

    @Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$blockThirdPartyDeathScreen(Screen screen, CallbackInfo ci) {
        try {
            if (screen != null && ClientProtection.shouldBlockDeathScreen()
                    && !(screen instanceof WswzConfigScreen)
                    && (screen instanceof DeathScreen || ClientProtection.looksLikeDeathScreen(screen))) {
                ClientDeathScreenSever.severEnemyGui(screen);
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
