package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.item.WushiwuzhongSwordItem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * 「持有者」判定：只要无始无终在背包（含快捷栏、护甲槽、副手）里就算持有，
 * 不需要真的拿在手上。
 */
public final class SwordHolder {

    private SwordHolder() {
    }

    /** 这一格是不是无始无终。 */
    public static boolean isSword(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        // 不能走 ModItems.WUSHIWUZHONG.get()：ItemStack 构造器里的 getDamageValue()
        // 会被 ItemStackGuardMixin 拦到本方法，而 Bootstrap 阶段注册表还没加载，
        // RegistryObject.get() 会抛 "Registry Object not present"。按类型判定最稳。
        return stack.getItem() instanceof WushiwuzhongSwordItem;
    }

    /**
     * 剑是否「在身」。
     *
     * <p>除了背包里的格子，还算上玩家自己背包界面里鼠标正拖着的那一格，
     * 以及合成格、护甲格。这样玩家在背包里随意拖拽时，剑不会被保护逻辑
     * 误判成「弄丢了」而抢回去。</p>
     *
     * <h2>为什么这里必须全程判空</h2>
     * <p>本方法会被 {@code SynchedEntityData} 的写入回调调用，而玩家的
     * {@code SynchedEntityData} 是在 {@code LivingEntity.<init>} 里建好的——
     * 那一刻 {@code Player.<init>} 还没跑，{@code inventory} 与 {@code inventoryMenu}
     * 都还是 null。r20 直接 {@code menu.getCarried()} 就吃了一个 NPE，
     * 死在登录阶段（服务端只会留一句 {@code Couldn't place player in world}）。</p>
     *
     * <p>构造期一律当「没持有」返回——那时目标是满血，压血逻辑本来也不需要生效。</p>
     */
    public static boolean holdsSword(Player player) {
        if (player == null) {
            return false;
        }
        Inventory inventory = player.getInventory();
        if (inventory != null) {
            int size = inventory.getContainerSize();
            for (int slot = 0; slot < size; slot++) {
                if (isSword(inventory.getItem(slot))) {
                    return true;
                }
            }
        }
        InventoryMenu menu = player.inventoryMenu;
        if (menu != null) {
            if (isSword(menu.getCarried())) {
                return true;
            }
            for (Slot slot : menu.slots) {
                if (isSword(slot.getItem())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 返回背包里找到的第一把无始无终，找不到返回 {@link ItemStack#EMPTY}。 */
    public static ItemStack findSword(Player player) {
        Inventory inventory = player.getInventory();
        int size = inventory.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (isSword(stack)) {
                return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    /**
     * 把耐久值强行抹回 0。
     *
     * <p>剑本身已经 {@code canBeDepleted() == false}，正常途径掉不了耐久；
     * 这一手专门对付指令、NBT 编辑这类绕过常规逻辑、直接往 {@code Damage}
     * 标签里写数的做法。</p>
     */
    public static void sealDamage(ItemStack stack) {
        if (!isSword(stack)) {
            return;
        }
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.contains("Damage") && tag.getInt("Damage") != 0) {
            tag.putInt("Damage", 0);
        }
        // Damage 被写成 null / 非数值标签时也一并修回合法的 0。
        DurabilityGuard.sanitize(stack);
    }
}
