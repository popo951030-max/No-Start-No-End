package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.CommandGuard;
import cn.blockforge.wushiwuzhong.logic.VoidMark;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 持剑者的 remove / setRemoved 阻断（KILLED / DISCARDED）。 */
@Mixin(value = Entity.class, priority = 2000)
public abstract class EntityMixin {

    @Inject(method = "remove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refuseRemovalOfHolder(Entity.RemovalReason reason, CallbackInfo ci) {
        if (wushiwuzhong$blocksRemoval(reason)) {
            ci.cancel();
        }
    }

    @Inject(method = "setRemoved(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refuseRemovalFlagOfHolder(Entity.RemovalReason reason, CallbackInfo ci) {
        if (wushiwuzhong$blocksRemoval(reason)) {
            ci.cancel();
        }
    }

    private boolean wushiwuzhong$blocksRemoval(Entity.RemovalReason reason) {
        if (reason != Entity.RemovalReason.KILLED && reason != Entity.RemovalReason.DISCARDED) {
            return false;
        }
        Entity self = (Entity) (Object) this;
        if (!VoidMark.isProtected(self)) {
            return false;
        }
        if (self instanceof Player player && CommandGuard.isDeathAllowed(player)) {
            return false;
        }
        return true;
    }
}
