package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.AttackHandler;
import cn.blockforge.wushiwuzhong.logic.SwordHolder;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 交互包层拦截：ATTACK 动作在 3 格距离校验之前处理。 */
@Mixin(value = ServerGamePacketListenerImpl.class, priority = 2000)
public abstract class ServerInteractMixin {

    @Inject(method = "handleInteract(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$onHandleInteract(ServerboundInteractPacket packet, CallbackInfo ci) {
        ServerGamePacketListenerImpl self = (ServerGamePacketListenerImpl) (Object) this;
        ServerPlayer sp = self.player;
        if (sp == null) {
            return;
        }
        MinecraftServer server = sp.getServer();
        if (server == null || !server.isSameThread() || !SwordHolder.holdsSword(sp)) {
            return;
        }
        Entity rawTarget = packet.getTarget(sp.serverLevel());
        if (AttackHandler.unwrapLiving(rawTarget) == null) {
            return;
        }
        final boolean[] attacked = {false};
        packet.dispatch(new ServerboundInteractPacket.Handler() {
            @Override
            public void onInteraction(InteractionHand hand) {
            }

            @Override
            public void onInteraction(InteractionHand hand, Vec3 location) {
            }

            @Override
            public void onAttack() {
                attacked[0] = AttackHandler.strikeFromMixin(sp, rawTarget);
            }
        });
        if (attacked[0]) {
            ci.cancel();
        }
    }
}
