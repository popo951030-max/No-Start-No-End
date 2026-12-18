package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

/**
 * 武器耐久的硬拦截。
 *
 * <p>某些模组会把武器的耐久（{@code Damage} 标签）改成 {@code null} 或者异常值，
 * 企图把剑弄坏 / 让剑变成不可用。这里做两件事：</p>
 * <ul>
 *   <li>在 {@code ItemStack.setDamageValue / hurt / hurtAndBreak} 的入口直接取消（见
 *       {@code mixin.ItemStackGuardMixin}），耐久根本写不进去；</li>
 *   <li>每刻巡检把被写成 null / 非数值 / 非 0 的 {@code Damage} 修回 {@code 0}。</li>
 * </ul>
 */
public final class DurabilityGuard {

    private DurabilityGuard() {
    }

    /** 这个物品栈是否是需要保耐久的剑，且开关开着。 */
    public static boolean intercepts(ItemStack stack) {
        return SwordHolder.isSword(stack) && WswzConfig.isEnabled("intercept.item_damage");
    }

    /** 把 {@code Damage} 标签修回合法的 0。 */
    public static void sanitize(ItemStack stack) {
        if (!SwordHolder.isSword(stack)) {
            return;
        }
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains("Damage")) {
            return;
        }
        Tag raw = tag.get("Damage");
        if (!(raw instanceof NumericTag numeric) || numeric.getAsInt() != 0) {
            tag.putInt("Damage", 0);
        }
    }
}
