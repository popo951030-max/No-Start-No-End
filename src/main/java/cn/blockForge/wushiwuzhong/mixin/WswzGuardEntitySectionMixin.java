package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 实体分区移除守卫（复刻自永恒之爱 EntitySectionMixin）：受保护实体留在分区中。 */
@Mixin(EntitySection.class)
public abstract class WswzGuardEntitySectionMixin {

    @Inject(method = "remove(Lnet/minecraft/world/level/entity/EntityAccess;)Z", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockSectionRemove(EntityAccess access, CallbackInfoReturnable<Boolean> cir) {
        try {
            if (access instanceof Entity entity && WswzDefenseHandler.isLifecycleGuarded(entity)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }
}
