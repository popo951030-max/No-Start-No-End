package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.VoidMark;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 被处决的实体不允许重新登记进 EntityLookup。 */
@Mixin(value = EntityLookup.class, priority = 2000)
public abstract class EntityLookupMixin {

    @Inject(method = "add", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refuseRegistration(EntityAccess entity, CallbackInfo callback) {
        if (entity instanceof Entity condemned && VoidMark.isCondemned(condemned)) {
            callback.cancel();
        }
    }

    @Inject(method = "remove", at = @At("HEAD"), require = 0)
    private void wushiwuzhong$noteRemoval(EntityAccess entity, CallbackInfo callback) {
        // 预留观测点
    }
}
