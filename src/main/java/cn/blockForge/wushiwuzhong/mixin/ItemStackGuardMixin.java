package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.DurabilityGuard;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;

/** 武器耐久防护：吞掉掉耐久、拒绝 setDamageValue 非零、getDamageValue 恒 0。 */
@Mixin(value = ItemStack.class, priority = 2000)
public abstract class ItemStackGuardMixin {

    @Inject(method = "hurtAndBreak(ILnet/minecraft/world/entity/LivingEntity;Ljava/util/function/Consumer;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void wswz$cancelHurt(int amount, LivingEntity entity, Consumer<LivingEntity> onBroken, CallbackInfo ci) {
        if (DurabilityGuard.intercepts((ItemStack) (Object) this)) {
            ci.cancel();
        }
    }

    @Inject(method = "setDamageValue", at = @At("HEAD"), cancellable = true, require = 0)
    private void wswz$cancelSetDamage(int damage, CallbackInfo ci) {
        if (damage != 0 && DurabilityGuard.intercepts((ItemStack) (Object) this)) {
            ci.cancel();
        }
    }

    @Inject(method = "getDamageValue", at = @At("HEAD"), cancellable = true, require = 0)
    private void wswz$forceZeroDamage(CallbackInfoReturnable<Integer> cir) {
        if (DurabilityGuard.intercepts((ItemStack) (Object) this)) {
            cir.setReturnValue(0);
        }
    }
}
