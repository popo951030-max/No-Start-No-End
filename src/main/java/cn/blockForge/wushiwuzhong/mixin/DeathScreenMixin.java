package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.client.ClientProtection;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.DeathScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 死亡界面渲染兜底：任何路径走到 DeathScreen 都不画。 */
@Mixin(value = DeathScreen.class, priority = 2000)
public abstract class DeathScreenMixin {

    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$blockDeathScreenRender(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                                      CallbackInfo ci) {
        if (ClientProtection.shouldBlockDeathScreen()) {
            ci.cancel();
        }
    }
}
