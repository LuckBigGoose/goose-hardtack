package com.luckgoose.hardtack.client.screen;

import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.luckgoose.hardtack.menu.GooseFoodBlacklistMenu;
import com.luckgoose.hardtack.network.FoodBlacklistMarkPacket;
import com.luckgoose.hardtack.network.ModNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * 黑名单配置界面屏幕
 *
 * <p>渲染黑名单配置界面的客户端 GUI：
 * <ul>
 *   <li>常规点击/拖拽槽位通过原版容器点击协议交由 {@link GooseFoodBlacklistMenu#clicked} 统一处理，避免重复发包</li>
 *   <li>JEI Ghost Ingredient 拖拽通过 {@link #markFromJei} 发送 {@link FoodBlacklistMarkPacket} 同步至服务端</li>
 * </ul>
 *
 * @author LuckGoose
 * @see GooseFoodBlacklistMenu 容器菜单
 * @see GooseFoodBlacklistGhostIngredientHandler JEI Ghost 拖拽处理
 * @since 1.0.0
 */
public class GooseFoodBlacklistScreen extends AbstractContainerScreen<GooseFoodBlacklistMenu> {

    private static final int BG = 0xFF_C6_C6_C6;
    private static final int SLOT_INNER = 0xFF_8B_8B_8B;
    private static final int SLOT_HIGHLIGHT = 0xFF_FF_FF_FF;
    private static final int SLOT_SHADOW = 0xFF_37_37_37;
    private static final int BORDER = 0xFF_37_37_37;
    private static final int ACCEPT = 0x66_30_D1_58;
    private static final int REJECT = 0x66_E0_31_31;

    public GooseFoodBlacklistScreen(GooseFoodBlacklistMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
        this.titleLabelY = 6;
        this.inventoryLabelY = GooseFoodBlacklistMenu.PLAYER_INVENTORY_Y - 11;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        g.fill(x + 1, y + 1, x + imageWidth - 1, y + imageHeight - 1, BG);

        g.fill(x, y, x + imageWidth, y + 1, BORDER);
        g.fill(x, y, x + 1, y + imageHeight, BORDER);
        g.fill(x, y + imageHeight - 1, x + imageWidth, y + imageHeight, BORDER);
        g.fill(x + imageWidth - 1, y, x + imageWidth, y + imageHeight, BORDER);

        for (int row = 0; row < GooseFoodBlacklistMenu.BLACKLIST_ROWS; row++) {
            for (int col = 0; col < GooseFoodBlacklistMenu.BLACKLIST_COLUMNS; col++) {
                drawSlot(g, x + 7 + col * 18, y + 17 + row * 18);
            }
        }

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                drawSlot(g, x + 7 + col * 18, y + GooseFoodBlacklistMenu.PLAYER_INVENTORY_Y - 1 + row * 18);
            }
        }

        for (int col = 0; col < 9; col++) {
            drawSlot(g, x + 7 + col * 18, y + GooseFoodBlacklistMenu.PLAYER_INVENTORY_Y - 1 + 58);
        }

        drawHoveredBlacklistHint(g, mouseX, mouseY);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        super.render(g, mouseX, mouseY, partialTick);
        this.renderTooltip(g, mouseX, mouseY);
    }

    /**
     * 从 JEI 标记食物（Ghost Ingredient）
     */
    public void markFromJei(int slot, ItemStack stack) {
        mark(slot, stack);
    }

    private void mark(int slot, ItemStack stack) {
        if (!GooseFoodBagItem.isSupportedBlacklistFood(stack)) return;
        ItemStack copy = stack.copy();
        copy.setCount(1);
        if (copy.hasTag()) copy.setTag(null);
        this.menu.markFood(slot, copy);
        ModNetwork.CHANNEL.sendToServer(new FoodBlacklistMarkPacket(slot, copy));
    }

    private Slot findBlacklistSlot(double mouseX, double mouseY) {
        for (int i = 0; i < GooseFoodBlacklistMenu.BLACKLIST_SLOTS; i++) {
            Slot slot = this.menu.slots.get(i);
            int x = this.leftPos + slot.x;
            int y = this.topPos + slot.y;
            if (mouseX >= x && mouseX < x + 16 && mouseY >= y && mouseY < y + 16) return slot;
        }
        return null;
    }

    private void drawHoveredBlacklistHint(GuiGraphics g, int mouseX, int mouseY) {
        Slot slot = findBlacklistSlot(mouseX, mouseY);
        if (slot == null) return;
        ItemStack carried = this.menu.getCarried();
        if (carried.isEmpty()) return;
        int color = GooseFoodBagItem.isSupportedBlacklistFood(carried) ? ACCEPT : REJECT;
        g.fill(this.leftPos + slot.x, this.topPos + slot.y, this.leftPos + slot.x + 16, this.topPos + slot.y + 16, color);
    }

    private void drawSlot(GuiGraphics g, int x, int y) {
        g.fill(x + 1, y + 1, x + 17, y + 17, SLOT_INNER);
        g.fill(x, y, x + 18, y + 1, SLOT_SHADOW);
        g.fill(x, y, x + 1, y + 18, SLOT_SHADOW);
        g.fill(x, y + 17, x + 18, y + 18, SLOT_HIGHLIGHT);
        g.fill(x + 17, y, x + 18, y + 18, SLOT_HIGHLIGHT);
    }
}
