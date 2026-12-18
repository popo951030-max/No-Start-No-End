package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** ServerChunkCache 移除守卫（复刻自永恒之爱 ServerChunkCacheMixin）。 */
@Mixin(ServerChunkCache.class)
public abstract class WswzGuardServerChunkCacheMixin {

    @Inject(method = "removeEntity(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockChunkCacheRemove(Entity entity, CallbackInfo ci) {
        try {
            if (WswzDefenseHandler.isLifecycleGuarded(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
