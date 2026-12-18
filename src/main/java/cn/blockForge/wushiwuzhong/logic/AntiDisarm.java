package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.player.PlayerDestroyItemEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 防缴械加强。
 *
 * <p>四条路一起守：</p>
 * <ol>
 *   <li>{@link ItemTossEvent}：玩家扔剑的动作整条取消，剑回背包；</li>
 *   <li>{@link PlayerDestroyItemEvent}：剑被「用坏」时回填一把新的；</li>
 *   <li>每刻巡检：剑从背包消失（被其它模组删掉 / 清空）时，按备份在快捷栏或槽 0 回填；</li>
 *   <li>掉在地上的剑 8 格内自动回收，鼠标上拖着的剑在普通背包界面自动放回。</li>
 * </ol>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class AntiDisarm {

    private static final Map<UUID, ItemStack> BACKUP = new ConcurrentHashMap<>();
    private static int lastServerTick = Integer.MIN_VALUE;

    private AntiDisarm() {
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onItemToss(ItemTossEvent event) {
        if (!WswzConfig.isEnabled("antidisarm.enabled")) {
            return;
        }
        if (!(event.getPlayer() instanceof ServerPlayer player)) {
            return;
        }
        ItemEntity entity = event.getEntity();
        if (entity == null || !SwordHolder.isSword(entity.getItem())) {
            return;
        }
        event.setCanceled(true);
        ItemStack stack = entity.getItem().copy();
        entity.discard();
        if (!insertSword(player, stack)) {
            player.drop(stack, false);
        }
    }

    @SubscribeEvent
    public static void onDestroyItem(PlayerDestroyItemEvent event) {
        if (!WswzConfig.isEnabled("antidisarm.enabled")) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!SwordHolder.isSword(event.getOriginal())) {
            return;
        }
        ItemStack restore = event.getOriginal().copy();
        restore.setCount(1);
        DurabilityGuard.sanitize(restore);
        insertSword(player, restore);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (event.player instanceof ServerPlayer player) {
            tickPlayer(player);
        }
    }

    /** 服务端主刻巡检入口（ServerTickMixin 兜底调用，同刻去重）。 */
    public static void tickServer(MinecraftServer server) {
        if (server == null) {
            return;
        }
        int tick = server.getTickCount();
        if (lastServerTick == tick) {
            return;
        }
        lastServerTick = tick;
        if (!WswzConfig.isEnabled("antidisarm.enabled")) {
            BACKUP.clear();
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            tickPlayer(player);
        }
    }

    public static void tickPlayer(ServerPlayer player) {
        if (player == null) {
            return;
        }
        if (!WswzConfig.isEnabled("antidisarm.enabled")) {
            BACKUP.remove(player.getUUID());
            return;
        }
        UUID id = player.getUUID();
        ItemStack sword = locateSword(player);
        if (sword != null) {
            DurabilityGuard.sanitize(sword);
            BACKUP.put(id, sword.copy());
            reclaimCarried(player);
            reclaimDropped(player);
            return;
        }
        ItemStack backup = BACKUP.get(id);
        if (backup == null || player.isDeadOrDying()) {
            return;
        }
        ItemStack restore = backup.copy();
        restore.setCount(1);
        DurabilityGuard.sanitize(restore);
        if (insertSword(player, restore)) {
            BACKUP.put(id, restore.copy());
            reclaimDropped(player);
        }
    }

    // ------------------------------------------------------------------

    private static ItemStack locateSword(Player player) {
        Inventory inventory = player.getInventory();
        if (inventory != null) {
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (SwordHolder.isSword(stack)) {
                    return stack;
                }
            }
        }
        InventoryMenu menu = player.inventoryMenu;
        if (menu != null) {
            if (SwordHolder.isSword(menu.getCarried())) {
                return menu.getCarried();
            }
            for (Slot slot : menu.slots) {
                if (SwordHolder.isSword(slot.getItem())) {
                    return slot.getItem();
                }
            }
        }
        return null;
    }

    /** 优先放回当前手持的快捷栏格，其次槽 0，最后任意空格。 */
    private static boolean insertSword(ServerPlayer player, ItemStack stack) {
        Inventory inventory = player.getInventory();
        if (!SwordHolder.holdsSword(player)) {
            int selected = inventory.selected;
            if (inventory.getItem(selected).isEmpty()) {
                inventory.setItem(selected, stack);
                return true;
            }
            if (inventory.getItem(0).isEmpty()) {
                inventory.setItem(0, stack);
                return true;
            }
        }
        return inventory.add(stack);
    }

    private static void reclaimCarried(ServerPlayer player) {
        InventoryMenu menu = player.inventoryMenu;
        if (menu == null || !SwordHolder.isSword(menu.getCarried())) {
            return;
        }
        if (!(player.containerMenu instanceof InventoryMenu) || player.containerMenu != menu) {
            return;
        }
        ItemStack carried = menu.getCarried();
        menu.setCarried(ItemStack.EMPTY);
        if (!insertSword(player, carried)) {
            menu.setCarried(carried);
        }
    }

    private static void reclaimDropped(ServerPlayer player) {
        if (!player.isAlive()) {
            return;
        }
        List<ItemEntity> drops = player.level().getEntitiesOfClass(
                ItemEntity.class,
                player.getBoundingBox().inflate(8.0D),
                entity -> entity != null && SwordHolder.isSword(entity.getItem()));
        for (ItemEntity drop : drops) {
            if (drop.isRemoved()) {
                continue;
            }
            ItemStack stack = drop.getItem().copy();
            DurabilityGuard.sanitize(stack);
            if (insertSword(player, stack)) {
                drop.discard();
            }
        }
    }
}
