package cn.blockforge.wushiwuzhong.mixin;

import cn.blockforge.wushiwuzhong.logic.VoidMark;
import cn.blockforge.wushiwuzhong.logic.HighPriority;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 字节码层的无始无终。
 *
 * <p>事件层能拦的东西已经拦完了，剩下的都是不经过事件的硬桩子，只能从
 * {@link LivingEntity} 里直接改：</p>
 *
 * <h2>打穿目标</h2>
 * <ul>
 *   <li>{@code hurt} 里的 {@code isInvulnerableTo}：模组 Boss 常见的「伤害免疫」就写在这里，
 *       被处决的目标直接判为不免疫；</li>
 *   <li>{@code die} 里的 {@code ForgeHooks.onLivingDeath}：别的模组靠取消
 *       {@code LivingDeathEvent} 把死亡摁回去，被处决的目标直接跳过这道闸；</li>
 *   <li>{@code setHealth}：被处决的目标不管被谁写血，一律摁成 0——这是「血量归 0」
 *       在字节码层的兜底，哪怕对方每 tick 自愈也顶不住；</li>
 *   <li>{@code getHealth}：被处决的目标读血一律给 0——有些模组实体自己记血、
 *       只把 {@code setHealth} 当摆设，光堵写入端挡不住它，得连读取端一起摁住；</li>
 *   <li>{@code isDeadOrDying} / {@code isAlive}：被处决的目标在字节码层被认成「已死」。
 *       这是为了打穿模组自己的「血量 > 0 才吃伤害」「未死亡才吃伤害」这类前置判断，
 *       让他们那套无敌逻辑自己短路。</li>
 * </ul>
 *
 * <h2>保住持有者</h2>
 * <ul>
 *   <li>{@code hurt} 开头直接返回 {@code false}：伤害连进门的机会都没有，
 *       什么 {@code LivingHurtEvent}、减伤、真伤、穿甲都不再需要判断；</li>
 *   <li>{@code die} 开头直接吞掉：跳过死亡事件取消的博弈，压根不进死亡流程；</li>
 *   <li>{@code isAlive} / {@code isDeadOrDying}：对持有者恒定返回「活着」，</li>
 *   <li>{@code setHealth}：任何人想把持有者写成 0 或负数，都被改写成满血。</li>
 * </ul>
 *
 * <p>判定全部走 {@link VoidMark} 里提前算好的 id 名单，热路径上只有一次
 * {@code HashSet.contains(int)}，不会因为扫背包把主线程拖垮。</p>
 */
@Mixin(value = LivingEntity.class, priority = 2000)
public abstract class LivingEntityMixin {

    /** 持有者：伤害进门即被拒。 */
    @Inject(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At("HEAD"), cancellable = true)
    private void wushiwuzhong$refuseDamageToHolder(DamageSource source, float amount,
                                                   CallbackInfoReturnable<Boolean> cir) {
        if (VoidMark.isProtected((LivingEntity) (Object) this)) {
            cir.setReturnValue(false);
        }
    }

    /** 持有者：绕过 hurt() 直调 actuallyHurt 的模组真实伤害在这里一样进不来。 */
    @Inject(method = "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refuseActuallyHurtToHolder(DamageSource source, float amount, CallbackInfo ci) {
        if (VoidMark.isProtected((LivingEntity) (Object) this)) {
            ci.cancel();
        }
    }

    /** 持有者：直调 Entity.kill() (/kill 或虚空绝杀) 在字节码层直接拦截。 */
    @Inject(method = "kill()V", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$refuseKillHolder(CallbackInfo ci) {
        if (VoidMark.isProtected((LivingEntity) (Object) this)) {
            ci.cancel();
        }
    }

    /** 持有者：不进死亡流程。 */
    @Inject(method = "die(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true)
    private void wushiwuzhong$refuseDeathOfHolder(DamageSource source, CallbackInfo ci) {
        if (VoidMark.isProtected((LivingEntity) (Object) this)) {
            ci.cancel();
        }
    }

    /**
     * 死亡状态闸口。
     *
     * <p>持有者：永远不「正在死亡」，死亡动画、死亡界面、致死判定都碰不到他。<br>
     * 被处决的目标：一律认成「已死」，让模组自己写的「活着才掉血」判定短路。</p>
     */
    @Inject(method = "isDeadOrDying()Z", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$overrideDying(CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (VoidMark.isProtected(self)) {
            cir.setReturnValue(false);
            return;
        }
        if (VoidMark.isCondemned(self)) {
            cir.setReturnValue(true);
        }
    }

    /**
     * 读取端血量闸口。
     *
     * <p>被处决的目标：{@code getHealth()} 一律返回 0。有些模组实体把血量记在自己的字段里，
     * {@code setHealth} 被重写成了空实现，只摁写入端它照样满血站着；读端一起摁住，
     * 它的「血量大于 0」分支就全部走不到了。</p>
     */
    @Inject(method = "getHealth()F", at = @At("RETURN"), cancellable = true, require = 0)
    private void wushiwuzhong$rewriteHealthRead(CallbackInfoReturnable<Float> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        float original = cir.getReturnValueF();
        float adjusted = HighPriority.adjustHealth(self, original);
        if (VoidMark.isCondemned(self) && original > 0.0F && adjusted == 0.0F) {
            cn.blockforge.wushiwuzhong.logic.Probe.readHit(self, original);
        }
        if (adjusted != original) {
            cir.setReturnValue(adjusted);
        }
    }

    /** 持有者：永远「活着」。 */
    @Inject(method = "isAlive()Z", at = @At("HEAD"), cancellable = true, require = 0)
    private void wushiwuzhong$holderAlwaysAlive(CallbackInfoReturnable<Boolean> cir) {
        if (VoidMark.isProtected((LivingEntity) (Object) this)) {
            cir.setReturnValue(true);
        }
    }

    /**
     * 血量闸口。
     *
     * <p>被处决的目标：写多少都变 0。<br>
     * 持有者：写 0 或负数一律改成当前上限——模组用 {@code setHealth(0)} 直接抹人的手段
     * 在这里失效。</p>
     */
    @ModifyVariable(method = "setHealth(F)V", at = @At("HEAD"), argsOnly = true, index = 1)
    private float wushiwuzhong$rewriteHealth(float health) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (VoidMark.isCondemned(self)) {
            return 0.0F;
        }
        if (VoidMark.isProtected(self) && health <= 0.0F) {
            return Math.max(self.getMaxHealth(), 1.0F);
        }
        return health;
    }

    /** 被处决的目标跳过「伤害免疫」判定（{@code hurt} 里唯一挡住真伤的地方）。 */
    @Redirect(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/LivingEntity;isInvulnerableTo(Lnet/minecraft/world/damagesource/DamageSource;)Z"),
            require = 0)
    private boolean wushiwuzhong$bypassInvulnerability(LivingEntity self, DamageSource source) {
        if (VoidMark.isCondemned(self)) {
            return false;
        }
        return self.isInvulnerableTo(source);
    }

    /**
     * 持有者的每刻复位：{@code tick} 返回之后再擦一遍状态位。
     *
     * <p>这一手借自旧版永爱之刃与永恒之爱那套「免伤护符」的做法——它们不靠拦截伤害，
     * 而是每刻把「正在死亡」的痕迹全部抹掉。放在 {@code RETURN} 而不是 {@code HEAD}，
     * 是因为要让原版这一帧的 tick 逻辑先跑完，再统一收尾，避免和它的内部状态机互相打架。</p>
     *
     * <p>擦的四样东西各有用途：{@code deathTime}/{@code hurtTime}/{@code hurtDuration}
     * 是死亡与受击动画的进度，不清就会被别的模组的一次真伤推进死亡流程；
     * {@code dead} 标记一旦被别人置位，{@code isDeadOrDying()} 立刻为真，
     * 后续任何伤害判定都会走「已死」分支。四样一起清，才叫「免伤」。</p>
     */
    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void wushiwuzhong$restoreHolderState(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!VoidMark.isProtected(self)) {
            return;
        }
        self.deathTime = 0;
        self.hurtTime = 0;
        self.hurtDuration = 0;
        try {
            LivingEntityAccess access = (LivingEntityAccess) (Object) self;
            access.wushiwuzhong$setDead(false);
        } catch (Throwable ignored) {
            // 拿不到 Accessor 就只靠上面三个公开字段。
        }
    }

    // 注：曾经还想 Redirect 掉 die() 里的静态调用 ForgeHooks.onLivingDeath，
    // 用来跳过别的模组对 LivingDeathEvent 的否决。但 Mixin 0.8.5 会把
    // 「静态调用 + 非静态宿主方法」判成修饰符不匹配并直接抛异常崩游戏
    // （InvalidInjectionException: 'static' modifier of handler method does not match target），
    // 这条注入点已经移除。死亡否决改由 Java 侧的 ForceDeath 三段式补完：
    // die() 被否决后由它手动结算掉落并置位 dead 标记，不再和字节码硬碰。
}
