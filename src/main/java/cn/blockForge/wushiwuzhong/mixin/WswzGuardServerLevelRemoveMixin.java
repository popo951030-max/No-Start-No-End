package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** ServerLevel.removePlayerImmediately 守卫（复刻自永恒之爱 ServerLevelMixin）。 */
@Mixin(ServerLevel.class)
public abstract class WswzGuardServerLevelRemoveMixin {

    @Inject(method = "removePlayerImmediately(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockRemovePlayerImmediately(ServerPlayer player, Entity.RemovalReason reason, CallbackInfo ci) {
        try {
            if (WswzDefenseHandler.isLifecycleGuarded(player)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
