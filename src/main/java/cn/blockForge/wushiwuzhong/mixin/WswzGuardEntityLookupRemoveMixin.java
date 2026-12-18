package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 实体索引移除守卫（复刻自永恒之爱 EntityLookupMixin）：受保护实体的索引项永不被摘除。 */
@Mixin(EntityLookup.class)
public abstract class WswzGuardEntityLookupRemoveMixin {

    @Inject(method = "remove(Lnet/minecraft/world/level/entity/EntityAccess;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockLookupRemove(EntityAccess access, CallbackInfo ci) {
        try {
            if (access instanceof Entity entity && WswzDefenseHandler.isLifecycleGuarded(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
