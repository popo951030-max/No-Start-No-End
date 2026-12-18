package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.CommandGuard;
import cn.blockforge.wushiwuzhong.logic.HealthRewrite;
import cn.blockforge.wushiwuzhong.logic.Probe;
import cn.blockforge.wushiwuzhong.logic.SwordHolder;
import cn.blockforge.wushiwuzhong.logic.VoidMark;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 拦截 SynchedEntityData.set：持剑者血槽不被写低/清零；被处决者血槽不被写高。 */
@Mixin(value = SynchedEntityData.class, priority = 2000)
public abstract class SynchedEntityDataMixin {

    @Shadow
    @Final
    private Entity entity;

    @Inject(
            method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private <T> void wushiwuzhong$interceptSet(EntityDataAccessor<T> accessor, T value, boolean force, CallbackInfo ci) {
        if (entity == null) {
            return;
        }

        if (entity instanceof Player player
                && (VoidMark.isProtected(player) || (player.level().isClientSide() && SwordHolder.holdsSword(player)))
                && !CommandGuard.isDeathAllowed(player)) {
            if (HealthRewrite.isHealthAccessor(player, accessor) && value instanceof Number num) {
                float val = num.floatValue();
                float current = player.getHealth();
                if (!Float.isFinite(val) || val <= 0.0F || (current > 0.0F && val < current)) {
                    ci.cancel();
                    return;
                }
            }
        }

        if (entity instanceof LivingEntity living && VoidMark.isCondemned(living)) {
            if (HealthRewrite.isHealthAccessor(living, accessor) && value instanceof Number num) {
                float val = num.floatValue();
                if (val > 0.0F) {
                    ci.cancel();
                    Probe.recordHealBlocked(living, accessor.getId(), val);
                }
            }
        }
    }
}
