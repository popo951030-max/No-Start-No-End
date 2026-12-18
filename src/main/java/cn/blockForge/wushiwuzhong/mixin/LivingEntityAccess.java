package cn.blockforge.wushiwuzhong.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** LivingEntity 私有状态访问器（ForceDeath 使用）。 */
@Mixin(value = LivingEntity.class, priority = 2000)
public interface LivingEntityAccess {

    @Accessor("dead")
    boolean wushiwuzhong$isDead();

    @Accessor("dead")
    void wushiwuzhong$setDead(boolean dead);

    @Invoker("dropAllDeathLoot")
    void wushiwuzhong$dropAllDeathLoot(DamageSource source);
}
