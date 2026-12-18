package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 实体移除系统劫持（主 Mixin 路径）：受保护玩家调用的 {@code remove(RemovalReason)} /
 * {@code setRemoved(RemovalReason)} 一律取消——玩家永远不会被移出世界；生命周期状态读取
 * （isRemoved / getRemovalReason）对受保护实体与维度切换窗口内实体恒为「未移除」。
 */
@Mixin(Entity.class)
public abstract class WswzGuardRemovalMixin {

    @Inject(method = "remove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockRemoval(Entity.RemovalReason reason, CallbackInfo ci) {
        try {
            Entity self = (Entity) (Object) this;
            if (self instanceof LivingEntity le && WswzDefenseHandler.isProtected(le)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "setRemoved(Lnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
        try {
            Entity self = (Entity) (Object) this;
            if (reason == Entity.RemovalReason.CHANGED_DIMENSION) {
                return;
            }
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "isRemoved", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackRemoved(CallbackInfoReturnable<Boolean> cir) {
        try {
            Entity self = (Entity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "getRemovalReason", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackRemovalReason(CallbackInfoReturnable<Entity.RemovalReason> cir) {
        try {
            Entity self = (Entity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) {
        }
    }
}
