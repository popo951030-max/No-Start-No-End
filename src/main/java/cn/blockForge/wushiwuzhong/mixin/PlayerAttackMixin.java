package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.AttackHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 玩家 attack 入口拦截（Event 总线之外的第二通道）。 */
@Mixin(value = Player.class, priority = 2000)
public abstract class PlayerAttackMixin {

    @Inject(method = "attack(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$onPlayerAttack(Entity target, CallbackInfo ci) {
        Player self = (Player) (Object) this;
        if (AttackHandler.strikeFromMixin(self, target) && !self.level().isClientSide()) {
            ci.cancel();
        }
    }
}
