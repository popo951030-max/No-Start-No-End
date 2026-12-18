package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 维度切换窗口保护（复刻自永恒之爱的 DimensionTransition）。
 *
 * <p>玩家跨维度时，实体生命周期会经历「移除标记 → 卸载 → 在新维度重建」的中间态。
 * 受保护实体在这段窗口里会被任何生命周期方法误判成「已死/已移除」，进而被目标模组
 * 趁机清掉。这里记录正在跨维度的实体，并在 {@link #PROTECT_TICKS} 刻内把它们的
 * 生命周期读取与移除调用一律视作受保护。</p>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DimensionTransitionGuard {

    private static final int PROTECT_TICKS = 100;
    private static final Map<UUID, Integer> PENDING = new ConcurrentHashMap<>();

    private DimensionTransitionGuard() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTravel(EntityTravelToDimensionEvent event) {
        try {
            Entity entity = event.getEntity();
            if (!(entity instanceof LivingEntity) || entity.level() == null || entity.level().isClientSide) {
                return;
            }
            if (entity.getServer() == null) {
                return;
            }
            PENDING.put(entity.getUUID(), entity.getServer().getTickCount() + PROTECT_TICKS);
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        try {
            PENDING.remove(event.getEntity().getUUID());
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        try {
            PENDING.remove(event.getEntity().getUUID());
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        PENDING.clear();
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.getServer() == null) {
            return;
        }
        int now = event.getServer().getTickCount();
        PENDING.entrySet().removeIf(entry -> now >= entry.getValue());
    }

    /** 该实体是否正处在维度切换窗口内。 */
    public static boolean isInTransition(Entity entity) {
        if (entity == null || entity.level() == null || entity.level().isClientSide) {
            return false;
        }
        Integer end = PENDING.get(entity.getUUID());
        if (end == null) {
            return false;
        }
        if (entity.getServer() == null) {
            return true;
        }
        return entity.getServer().getTickCount() < end;
    }
}
