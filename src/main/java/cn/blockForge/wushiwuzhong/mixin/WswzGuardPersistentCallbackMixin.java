package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 持久实体回调 onRemove 守卫（复刻自永恒之爱 PersistentEntitySectionManagerCallbackMixin）。 */
@Mixin(targets = "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback")
public abstract class WswzGuardPersistentCallbackMixin {

    @Shadow
    @Final
    private EntityAccess entity;

    @Inject(method = "onRemove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockOnRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        try {
            if (this.entity instanceof Entity realEntity && WswzDefenseHandler.isLifecycleGuarded(realEntity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
