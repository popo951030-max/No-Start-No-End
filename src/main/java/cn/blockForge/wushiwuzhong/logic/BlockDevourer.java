package cn.blockforge.wushiwuzhong.logic;

import cn.blockforge.wushiwuzhong.WushiwuzhongMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全方块秒破 + 掉落物直入背包（r39 重构）。
 *
 * <p>背包里带着无始无终时，左键点中任意方块立刻破坏，不需要挖掘进度，
 * 也不管方块原本硬度多少（基岩、命令方块、屏障、结构方块等原版不可破坏方块照破）。</p>
 *
 * <p>新的挖掘逻辑：</p>
 * <ol>
 *   <li>先按原版战利品表算出掉落（用主手工具）；没有掉落的方块（基岩、命令方块、刷怪笼等）
 *       把方块本体变成物品；容器内容物（箱子/木桶/熔炉/发射器……）一并收走，
 *       潜影盒保留 NBT 随盒走，自动唱片机 / 营火 / 讲台里的物品也会先取出再清空，
 *       避免移除方块时原版又把东西吐成掉落物实体。</li>
 *   <li>用 {@code Level#destroyBlock(pos, false, player, 512)} 移除方块：不掉落任何
 *       {@code ItemEntity}，只保留音效、粒子与方块更新。</li>
 *   <li>所有战利品直接写入玩家背包（{@code Inventory#add}），绝不调用 {@code Player#drop}；
 *       背包满时剩下的部分进入该玩家的待收队列，由每刻的 {@code PlayerTickEvent} 在背包
 *       腾出空间后继续放入，直到全部到手，因此被破坏的方块不会在世界里留下任何掉落物。</li>
 * </ol>
 */
@Mod.EventBusSubscriber(modid = WushiwuzhongMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class BlockDevourer {

    /** 背包满时暂存待收物品的队列（按玩家 UUID）；只在服务端线程访问。 */
    private static final Map<UUID, Deque<ItemStack>> OVERFLOW = new ConcurrentHashMap<>();

    private BlockDevourer() {
    }

    @SubscribeEvent
    public static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        if (event.getSide() != LogicalSide.SERVER) {
            return;
        }
        Player player = event.getEntity();
        if (!SwordHolder.holdsSword(player)) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        // 只要剑在身，就别让原版的那套挖掘逻辑插手（进度、疲劳、挖不挖得动）
        event.setUseBlock(Event.Result.DENY);
        event.setUseItem(Event.Result.DENY);
        event.setCanceled(true);

        if (event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) {
            return;
        }

        BlockPos pos = event.getPos();
        if (!level.isLoaded(pos) || level.isOutsideBuildHeight(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return;
        }

        harvest(level, player, pos, state);
    }

    /** 每刻把背包满时暂存的物品继续塞回背包，直到背包再次放不下。 */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Player player = event.player;
        if (player.level().isClientSide) {
            return;
        }
        flushOverflow(player);
    }

    private static void harvest(ServerLevel level, Player player, BlockPos pos, BlockState state) {
        ItemStack tool = player.getMainHandItem().copy();
        BlockEntity blockEntity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;

        // 1) 原版战利品：用主手工具、在动方块之前算好
        List<ItemStack> collected = new ArrayList<>();
        try {
            for (ItemStack drop : Block.getDrops(state, level, pos, blockEntity, player, tool)) {
                if (!drop.isEmpty()) {
                    collected.add(drop.copy());
                }
            }
        } catch (Throwable ignored) {
            // 第三方方块战利品计算抛异常也要能破坏，下面用本体兜底
        }
        if (collected.isEmpty()) {
            // 基岩、命令方块、刷怪笼、屏障这类没有战利品表的方块：直接给本体
            try {
                Item item = state.getBlock().asItem();
                if (item != Items.AIR) {
                    collected.add(new ItemStack(item));
                }
            } catch (Throwable ignored) {
                // 没有对应物品的方块（如纯技术方块、传送门方块）就只破坏不给东西
            }
        }

        // 2) 方块实体里存的东西：先取出并清空，防止移除方块时原版弹出 ItemEntity
        try {
            collectStoredItems(level, pos, blockEntity, collected);
        } catch (Throwable ignored) {
            // 内容物收集失败不阻断破坏
        }

        // 3) 移除方块：dropBlock=false，世界里不会产生任何掉落物实体
        boolean removed;
        try {
            removed = level.destroyBlock(pos, false, player, 512);
        } catch (Throwable ignored) {
            removed = false;
        }
        if (!removed) {
            try {
                removed = level.removeBlock(pos, false);
            } catch (Throwable ignored) {
                removed = false;
            }
        }
        if (!removed) {
            return;
        }

        // 4) 直接进背包；背包放不下的进待收队列，下一件腾出空间就补进去
        give(player, collected);
    }

    /**
     * 收集方块实体中保存的物品并清空，使原版 {@code onRemove} 不再把它们吐成实体。
     */
    private static void collectStoredItems(ServerLevel level, BlockPos pos, BlockEntity blockEntity,
                                           List<ItemStack> out) {
        if (blockEntity == null) {
            return;
        }
        if (blockEntity instanceof Container container
                && !(blockEntity instanceof ShulkerBoxBlockEntity)) {
            // 箱子、木桶、漏斗、熔炉、发射器、投掷器、酿造台、雕纹书架等所有 Container
            int size = container.getContainerSize();
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = container.getItem(slot);
                if (!stack.isEmpty()) {
                    out.add(stack.copy());
                }
            }
            container.clearContent();
            return;
        }
        if (blockEntity instanceof JukeboxBlockEntity jukebox) {
            // 唱片机：原版 onRemove 会 popOutRecord 弹 ItemEntity
            ItemStack record = jukebox.getItem(0);
            if (!record.isEmpty()) {
                out.add(record.copy());
            }
            jukebox.clearContent();
            return;
        }
        if (blockEntity instanceof CampfireBlockEntity campfire) {
            // 营火/灵魂营火：原版 onRemove 会 dropContents 弹 ItemEntity
            for (ItemStack stack : campfire.getItems()) {
                if (!stack.isEmpty()) {
                    out.add(stack.copy());
                }
            }
            campfire.clearContent();
            return;
        }
        if (blockEntity instanceof LecternBlockEntity lectern) {
            // 讲台：原版 onRemove 会 popBook 弹 ItemEntity；同时把 HAS_BOOK 复位，双保险
            ItemStack book = lectern.getBook();
            if (!book.isEmpty()) {
                out.add(book.copy());
            }
            lectern.clearContent();
            BlockState current = level.getBlockState(pos);
            if (current.hasProperty(LecternBlock.HAS_BOOK) && current.getValue(LecternBlock.HAS_BOOK)) {
                level.setBlock(pos, current.setValue(LecternBlock.HAS_BOOK, Boolean.FALSE), 2);
            }
        }
    }

    /** 直接写入背包；放不下的部分留在待收队列，绝不在世界生成掉落物。 */
    private static void give(Player player, List<ItemStack> stacks) {
        if (stacks.isEmpty()) {
            return;
        }
        Inventory inventory = player.getInventory();
        Deque<ItemStack> overflow = null;
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                continue;
            }
            if (inventory.add(stack)) {
                continue;
            }
            if (stack.isEmpty()) {
                continue;
            }
            if (overflow == null) {
                overflow = OVERFLOW.computeIfAbsent(player.getUUID(), id -> new ArrayDeque<>());
            }
            overflow.addLast(stack);
        }
    }

    private static void flushOverflow(Player player) {
        Deque<ItemStack> overflow = OVERFLOW.get(player.getUUID());
        if (overflow == null) {
            return;
        }
        Inventory inventory = player.getInventory();
        while (!overflow.isEmpty()) {
            ItemStack stack = overflow.peekFirst();
            if (stack.isEmpty()) {
                overflow.pollFirst();
                continue;
            }
            int before = stack.getCount();
            if (inventory.add(stack)) {
                overflow.pollFirst();
            } else if (stack.getCount() < before) {
                // 只塞进去一部分：剩下的继续排队，等下一件腾位置
                break;
            } else {
                break;
            }
        }
        if (overflow.isEmpty()) {
            OVERFLOW.remove(player.getUUID(), overflow);
        }
    }
}
