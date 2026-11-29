package com.luckgoose.hardtack.menu;

import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.init.ModMenuTypes;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkHooks;
import org.jetbrains.annotations.NotNull;

/**
 * 黑名单配置容器菜单
 *
 * <p>提供 27 格黑名单槽位（3 行 × 9 列），用于配置哪些食物不应被自动收集。
 * 打开时锁定压缩饼干所在背包槽位，禁止拿起、替换及数字键 SWAP 绕过。
 *
 * @author LuckGoose
 * @see GooseFoodBagItem#getFoodBlacklist(ItemStack) 黑名单数据读取
 * @see com.luckgoose.hardtack.client.screen.GooseFoodBlacklistScreen GUI 渲染
 * @since 1.0.0
 */
public class GooseFoodBlacklistMenu extends AbstractContainerMenu {

    /** 黑名单槽位数量（27 格） */
    public static final int BLACKLIST_SLOTS = GooseFoodBagItem.FOOD_BLACKLIST_SLOTS;

    /** 黑名单行数（3 行） */
    public static final int BLACKLIST_ROWS = 3;

    /** 黑名单列数（9 列） */
    public static final int BLACKLIST_COLUMNS = 9;
    public static final int PLAYER_INVENTORY_Y = 85;

    /** 玩家主背包 + 快捷栏槽位总数（界面中仅渲染并锁定 0..35 槽位） */
    private static final int MAIN_INVENTORY_SIZE = 36;

    private final Inventory playerInventory;
    private final int bagSlot;
    private final ItemStack bagStack;
    private final SimpleContainer blacklistContainer;
    private final boolean validBag;
    private Slot lockedBagSlot;

    public GooseFoodBlacklistMenu(int containerId, Inventory playerInventory, FriendlyByteBuf extraData) {
        this(containerId, playerInventory, extraData.readVarInt());
    }

    public GooseFoodBlacklistMenu(int containerId, Inventory playerInventory, int bagSlot) {
        super(ModMenuTypes.GOOSE_HARDTACK_BLACKLIST.get(), containerId);
        this.playerInventory = playerInventory;
        this.bagSlot = bagSlot;
        this.bagStack = getBagStack(playerInventory, bagSlot);
        this.validBag = !this.bagStack.isEmpty();
        this.blacklistContainer = new SimpleContainer(BLACKLIST_SLOTS);
        java.util.List<ItemStack> blacklist = GooseFoodBagItem.getFoodBlacklist(this.bagStack);
        for (int slot = 0; slot < BLACKLIST_SLOTS; slot++) {
            this.blacklistContainer.setItem(slot, blacklist.get(slot).copy());
        }

        int startX = 8;
        int startY = 18;
        for (int row = 0; row < BLACKLIST_ROWS; row++) {
            for (int col = 0; col < BLACKLIST_COLUMNS; col++) {
                this.addSlot(new BlacklistSlot(this.blacklistContainer, col + row * BLACKLIST_COLUMNS, startX + col * 18, startY + row * 18));
            }
        }
        layoutPlayerInventorySlots(playerInventory, 8, PLAYER_INVENTORY_Y);
    }

    /**
     * 在服务端打开黑名单配置界面（校验存活状态、非旁观者、合法主背包槽位与物品类型）
     */
    public static void open(ServerPlayer player, int slot) {
        if (!player.isAlive() || player.isDeadOrDying() || player.isSpectator()) return;
        if (slot < 0 || slot >= MAIN_INVENTORY_SIZE) return;

        ItemStack stack = player.getInventory().getItem(slot);
        if (!stack.is(ModItems.GOOSE_HARDTACK.get())) return;

        if (player.containerMenu instanceof GooseFoodBlacklistMenu menu) {
            if (menu.getBagSlot() == slot) return;
            player.doCloseContainer();
        }

        NetworkHooks.openScreen(player, new SimpleMenuProvider(
                (containerId, inventory, p) -> new GooseFoodBlacklistMenu(containerId, inventory, slot),
                Component.translatable("container.goose_hardtack.goose_hardtack_blacklist")
        ), buf -> buf.writeVarInt(slot));
    }

    private void layoutPlayerInventorySlots(Inventory inventory, int leftCol, int topRow) {
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addPlayerSlot(inventory, col + row * 9 + 9, leftCol + col * 18, topRow + row * 18);
            }
        }
        for (int col = 0; col < 9; col++) {
            addPlayerSlot(inventory, col, leftCol + col * 18, topRow + 58);
        }
    }

    private void addPlayerSlot(Inventory inventory, int slot, int x, int y) {
        Slot added = this.addSlot(slot == this.bagSlot ? new LockedBagSlot(inventory, slot, x, y) : new Slot(inventory, slot, x, y));
        if (slot == this.bagSlot) this.lockedBagSlot = added;
    }

    private static ItemStack getBagStack(Inventory inventory, int slot) {
        if (slot >= 0 && slot < MAIN_INVENTORY_SIZE && slot < inventory.getContainerSize()) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.is(ModItems.GOOSE_HARDTACK.get())) return stack;
        }
        return ItemStack.EMPTY;
    }

    public boolean markFood(int slot, ItemStack stack) {
        if (!this.validBag || slot < 0 || slot >= BLACKLIST_SLOTS) return false;
        boolean changed = GooseFoodBagItem.setFoodBlacklistEntry(this.bagStack, slot, stack);
        if (changed) {
            this.blacklistContainer.setItem(slot, GooseFoodBagItem.getFoodBlacklistEntry(this.bagStack, slot));
            this.broadcastChanges();
        }
        return changed;
    }

    public boolean clearFood(int slot) {
        return markFood(slot, ItemStack.EMPTY);
    }

    public int getBagSlot() {
        return this.bagSlot;
    }

    @Override
    public @NotNull ItemStack quickMoveStack(@NotNull Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(@NotNull Player player) {
        if (!this.validBag || !player.isAlive() || player.isDeadOrDying() || player.isSpectator()) return false;
        if (this.bagSlot < 0 || this.bagSlot >= MAIN_INVENTORY_SIZE || this.bagSlot >= this.playerInventory.getContainerSize()) {
            return false;
        }
        ItemStack current = this.playerInventory.getItem(this.bagSlot);
        // 服务端严格比对同一 ItemStack 引用，防止通过替换另一块饼干保持打开状态；客户端兼容槽位同步重建实例
        return player.level().isClientSide ? current.is(ModItems.GOOSE_HARDTACK.get()) : current == this.bagStack;
    }

    @Override
    public void clicked(int slotId, int button, @NotNull ClickType clickType, @NotNull Player player) {
        if (!this.validBag) return;
        if (isBlockedClick(slotId, button, clickType)) return;
        if (slotId >= 0 && slotId < BLACKLIST_SLOTS && clickType == ClickType.PICKUP) {
            ItemStack carried = this.getCarried();
            if (button == 0 && !carried.isEmpty()) {
                markFood(slotId, carried);
                return;
            }
            if (button == 0 && carried.isEmpty()) {
                clearFood(slotId);
                return;
            }
        }
        if (slotId >= 0 && slotId < BLACKLIST_SLOTS) return;
        super.clicked(slotId, button, clickType, player);
    }

    private boolean isBlockedClick(int slotId, int button, ClickType clickType) {
        if (this.getCarried() == this.bagStack) return true;
        // 拦截数字键 1-9 / 副手键 SWAP 绕过锁定槽位移动打开中的饼干
        if (clickType == ClickType.SWAP && button == this.bagSlot) {
            return true;
        }
        if (slotId >= 0 && slotId < this.slots.size()) {
            Slot clickedSlot = this.slots.get(slotId);
            return isOpenedBagSlot(clickedSlot);
        }
        return false;
    }

    private boolean isOpenedBagSlot(Slot slot) {
        return slot == this.lockedBagSlot || slot != null && slot.container == this.playerInventory && slot.getContainerSlot() == this.bagSlot;
    }

    private static class BlacklistSlot extends Slot {

        public BlacklistSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPlace(@NotNull ItemStack stack) {
            return GooseFoodBagItem.isSupportedBlacklistFood(stack);
        }

        @Override
        public boolean mayPickup(@NotNull Player player) {
            return false;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }
    }

    private static class LockedBagSlot extends Slot {

        public LockedBagSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPickup(@NotNull Player player) {
            return false;
        }

        @Override
        public boolean mayPlace(@NotNull ItemStack stack) {
            return false;
        }

        @Override
        public boolean allowModification(@NotNull Player player) {
            return false;
        }
    }
}
