package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 实体存活/伤害系统劫持（主 Mixin 路径，不依赖 Forge 事件总线）：
 *  - hurt / actuallyHurt：受保护玩家受伤时取消（伤害不落地 → 防改血）；
 *  - die / kill：受保护玩家死亡时取消并回拉存活数据（防死亡）；
 *  - getHealth / getMaxHealth / isDeadOrDying / isAlive：受保护实体（及维度切换窗口内的实体）
 *    恒返回存活值（复刻自永恒之爱的生命周期读取保护）。
 */
@Mixin(LivingEntity.class)
public abstract class WswzGuardDefenseMixin {

    @Inject(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$cancelAttack(net.minecraft.world.damagesource.DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isProtected(self)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$cancelHurt(net.minecraft.world.damagesource.DamageSource source, float amount, CallbackInfo ci) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isProtected(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "die(Lnet/minecraft/world/damagesource/DamageSource;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$cancelDeath(net.minecraft.world.damagesource.DamageSource source, CallbackInfo ci) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isProtected(self)) {
                ci.cancel();
                WswzDefenseHandler.onDeathBlocked(self);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "kill", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$cancelKill(CallbackInfo ci) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isProtected(self)) {
                ci.cancel();
                WswzDefenseHandler.onDeathBlocked(self);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "isDeadOrDying", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackDeadState(CallbackInfoReturnable<Boolean> cir) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "isAlive", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackAlive(CallbackInfoReturnable<Boolean> cir) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(true);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackHealth(CallbackInfoReturnable<Float> cir) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(fullHealth(self));
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "getMaxHealth", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$hijackMaxHealth(CallbackInfoReturnable<Float> cir) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (WswzDefenseHandler.isLifecycleGuarded(self)) {
                cir.setReturnValue(fullHealth(self));
            }
        } catch (Throwable ignored) {
        }
    }

    private static float fullHealth(LivingEntity self) {
        try {
            double max = self.getAttributeValue(Attributes.MAX_HEALTH);
            if (Double.isFinite(max)) {
                return (float) Math.max(1.0D, max);
            }
        } catch (Throwable ignored) {
        }
        return 20.0F;
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void wswzGuard$suppressHurtRender(CallbackInfo ci) {
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 防受击渲染：受保护玩家每 tick 清空受伤/死亡渲染字段（红屏/镜头晃动/死亡镜头）
            if (WswzDefenseHandler.isProtected(self)) {
                self.hurtTime = 0;
                self.hurtDuration = 0;
                self.deathTime = 0;
            }
        } catch (Throwable ignored) {
        }
    }
}
