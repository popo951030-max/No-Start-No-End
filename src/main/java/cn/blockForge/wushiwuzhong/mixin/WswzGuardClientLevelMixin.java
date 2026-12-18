package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.defense.WswzDefenseHandler;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 客户端实体移除守卫（复刻自永恒之爱 ClientLevelMixin）。 */
@Mixin(ClientLevel.class)
public abstract class WswzGuardClientLevelMixin {

    @Inject(method = "removeEntity(ILnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void wswzGuard$blockClientRemove(int id, Entity.RemovalReason reason, CallbackInfo ci) {
        try {
            ClientLevel level = (ClientLevel) (Object) this;
            Entity entity = level.getEntity(id);
            if (entity instanceof LocalPlayer player && WswzDefenseHandler.isProtected(player)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "tickEntities", at = @At("HEAD"))
    private void wswzGuard$reinsertPlayer(CallbackInfo ci) {
        try {
            cn.blockforge.wushiwuzhong.defense.WswzClientDefense.reinsertLocalPlayer(net.minecraft.client.Minecraft.getInstance());
        } catch (Throwable ignored) {
        }
    }
}
