package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.AttackHandler;
import cn.blockforge.wushiwuzhong.logic.AntiDisarm;
import cn.blockforge.wushiwuzhong.logic.Probe;
import cn.blockforge.wushiwuzhong.logic.ProtectionHandler;
import cn.blockforge.wushiwuzhong.logic.SelfHeal;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 服务端 tick 兜底通道（Event 总线之外）。 */
@Mixin(value = MinecraftServer.class, priority = 2000)
public abstract class ServerTickMixin {

    @Inject(method = "tickServer(Ljava/util/function/BooleanSupplier;)V", at = @At("TAIL"), require = 0)
    private void wushiwuzhong$onServerTickTail(CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        try {
            AttackHandler.tickServer(server);
        } catch (Throwable t) {
            Probe.resolveFail("ServerTickMixin.attack", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        try {
            SelfHeal.beat("mixin.tick");
            AntiDisarm.tickServer(server);
        } catch (Throwable t) {
            Probe.resolveFail("ServerTickMixin.mixinChannel", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        try {
            ProtectionHandler.tickServer(server);
        } catch (Throwable t) {
            Probe.resolveFail("ServerTickMixin.protection", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }
}
