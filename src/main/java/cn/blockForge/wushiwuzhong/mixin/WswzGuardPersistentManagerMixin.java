package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 持久实体管理器停止追踪守卫（复刻自永恒之爱 PersistentEntitySectionManagerMixin）。 */
@Mixin(PersistentEntitySectionManager.class)
public abstract class WswzGuardPersistentManagerMixin {

    @Inject(method = "stopTicking(Lnet/minecraft/world/level/entity/EntityAccess;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockStopTicking(EntityAccess access, CallbackInfo ci) {
        try {
            if (access instanceof Entity entity && WswzDefenseHandler.isLifecycleGuarded(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "stopTracking(Lnet/minecraft/world/level/entity/EntityAccess;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockStopTracking(EntityAccess access, CallbackInfo ci) {
        try {
            if (access instanceof Entity entity && WswzDefenseHandler.isLifecycleGuarded(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
