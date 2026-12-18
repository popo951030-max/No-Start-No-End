package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** ChunkMap 移除守卫（复刻自永恒之爱 ChunkMapMixin）。 */
@Mixin(ChunkMap.class)
public abstract class WswzGuardChunkMapMixin {

    @Inject(method = "removeEntity(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockChunkMapRemove(Entity entity, CallbackInfo ci) {
        try {
            if (WswzDefenseHandler.isLifecycleGuarded(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
