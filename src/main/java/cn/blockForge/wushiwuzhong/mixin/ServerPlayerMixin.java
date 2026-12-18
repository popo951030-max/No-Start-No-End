package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.VoidMark;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** ServerPlayer 层免伤/免死（绕开事件总线）。 */
@Mixin(value = ServerPlayer.class, priority = 2000)
public abstract class ServerPlayerMixin {

    @Inject(method = "hurt", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refusePlayerDamage(DamageSource source, float amount,
                                                 CallbackInfoReturnable<Boolean> callback) {
        if (VoidMark.isProtected((ServerPlayer) (Object) this)) {
            callback.setReturnValue(Boolean.FALSE);
        }
    }

    @Inject(method = "die", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refusePlayerDeath(DamageSource source, CallbackInfo callback) {
        if (VoidMark.isProtected((ServerPlayer) (Object) this)) {
            callback.cancel();
        }
    }

    @Inject(method = "isInvulnerableTo", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$holderNeverInvulnerable(DamageSource source,
                                                      CallbackInfoReturnable<Boolean> callback) {
        if (VoidMark.isProtected((ServerPlayer) (Object) this)) {
            callback.setReturnValue(Boolean.FALSE);
        }
    }
}
