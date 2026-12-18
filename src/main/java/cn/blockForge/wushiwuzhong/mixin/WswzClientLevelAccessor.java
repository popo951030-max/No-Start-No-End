package cn.blockforge.wushiwuzhong.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 客户端关卡内部访问器（复刻自永恒之爱 ClientLevelAccessor）。 */
@Mixin(ClientLevel.class)
public interface WswzClientLevelAccessor {

    @Invoker("addEntity")
    void wswz$addEntity(int id, Entity entity);

    @Accessor("tickingEntities")
    EntityTickList wswz$tickingEntities();
}
