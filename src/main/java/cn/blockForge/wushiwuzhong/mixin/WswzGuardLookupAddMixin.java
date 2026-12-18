package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.DoomBook;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 禁生成表最终防线：EntityLookup.add（byId/byUuid 的最后一道门）。
 * 被禁类型不可进入任何实体表（客户端/服务端通用）。
 */
@Mixin(EntityLookup.class)
public abstract class WswzGuardLookupAddMixin {

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockBannedAdd(EntityAccess entityAccess, CallbackInfo ci) {
        if (entityAccess instanceof Entity entity && DoomBook.isBanned(entity)) {
            ci.cancel();
        }
    }
}
