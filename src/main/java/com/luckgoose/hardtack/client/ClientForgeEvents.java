package com.luckgoose.hardtack.client;

import com.luckgoose.hardtack.GooseHardtackMod;
import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端 Forge 事件监听器
 *
 * <p>负责短状态消息渲染，以及长按压缩饼干超过 3 秒后的客户端自动保持右键功能。
 * 在玩家断连、重连、死亡、打开 GUI 界面或切换手持物时均会可靠重置状态，防止右键卡死。
 */
@Mod.EventBusSubscriber(modid = GooseHardtackMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public class ClientForgeEvents {

    private static final int AUTO_EAT_TRIGGER_TICKS = 60;
    private static final int AUTO_EAT_STATUS_REFRESH_TICKS = 40;

    private static int foodBagUseTickCount;
    private static boolean autoEatRunning;
    private static int autoEatTrackedSlot = -1;
    private static InteractionHand autoEatHand;
    private static int autoEatStatusRefreshTimer;

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (autoEatRunning) {
                if (minecraft.player != null && !minecraft.player.isDeadOrDying() && minecraft.screen == null) {
                    minecraft.options.keyUse.setDown(true);
                } else {
                    resetAutoEat();
                }
            }
            return;
        }
        ShortStatusMessageClient.tick();
        tickAutoEat(minecraft);
    }

    @SubscribeEvent
    public static void onRenderGui(RenderGuiEvent.Post event) {
        ShortStatusMessageClient.render(event.getGuiGraphics());
    }

    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        if (!autoEatRunning) return;
        if (event.getAction() != GLFW.GLFW_PRESS) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null) {
            resetAutoEat();
            return;
        }

        InputConstants.Key inputKey = InputConstants.getKey(event.getKey(), event.getScanCode());
        if (matchesAllowedMovementKey(minecraft, inputKey)) return;

        // 包括 Shift、ESC 及其他功能键在内均立即中断自动保持
        interruptAutoEat();
    }

    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        resetAutoEat();
        ShortStatusMessageClient.clear();
        HardtackConfig.clearSyncedServerConfig();
    }

    @SubscribeEvent
    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        resetAutoEat();
        ShortStatusMessageClient.clear();
    }

    @SubscribeEvent
    public static void onClientClone(ClientPlayerNetworkEvent.Clone event) {
        resetAutoEat();
    }

    private static boolean matchesAllowedMovementKey(Minecraft minecraft, InputConstants.Key inputKey) {
        return isKeyMatch(minecraft.options.keyUp, inputKey)
                || isKeyMatch(minecraft.options.keyDown, inputKey)
                || isKeyMatch(minecraft.options.keyLeft, inputKey)
                || isKeyMatch(minecraft.options.keyRight, inputKey)
                || isKeyMatch(minecraft.options.keyJump, inputKey)
                || isKeyMatch(minecraft.options.keySprint, inputKey);
    }

    private static boolean isKeyMatch(KeyMapping mapping, InputConstants.Key inputKey) {
        return mapping.isActiveAndMatches(inputKey);
    }

    private static void tickAutoEat(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || player.isDeadOrDying() || minecraft.screen != null) {
            resetAutoEat();
            return;
        }

        int currentSlot = player.getInventory().selected;
        boolean usingFoodBag = isUsingFoodBag(player);

        if (autoEatRunning) {
            if (player.isShiftKeyDown()) { interruptAutoEat(); return; }
            if (autoEatHand == InteractionHand.MAIN_HAND && currentSlot != autoEatTrackedSlot) { interruptAutoEat(); return; }
            if (minecraft.options.keyAttack.isDown()) { interruptAutoEat(); return; }
            if (!isTrackedHandHoldingFoodBag(player)) { finishAutoEat(); return; }

            minecraft.options.keyUse.setDown(true);

            if (usingFoodBag) {
                autoEatStatusRefreshTimer--;
                if (autoEatStatusRefreshTimer <= 0) {
                    autoEatStatusRefreshTimer = AUTO_EAT_STATUS_REFRESH_TICKS;
                    ShortStatusMessageClient.show(
                            Component.translatable("item.goose_hardtack.goose_hardtack.auto_eat.hold"),
                            AUTO_EAT_STATUS_REFRESH_TICKS + 10);
                }
            }
            return;
        }

        if (usingFoodBag) {
            InteractionHand usedHand = player.getUsedItemHand();
            if (foodBagUseTickCount == 0 || autoEatHand != usedHand || (usedHand == InteractionHand.MAIN_HAND && autoEatTrackedSlot != currentSlot)) {
                foodBagUseTickCount = 0;
                autoEatHand = usedHand;
                autoEatTrackedSlot = currentSlot;
            }
            foodBagUseTickCount++;

            if (foodBagUseTickCount >= AUTO_EAT_TRIGGER_TICKS) {
                autoEatRunning = true;
                autoEatStatusRefreshTimer = AUTO_EAT_STATUS_REFRESH_TICKS;
                ShortStatusMessageClient.show(
                        Component.translatable("item.goose_hardtack.goose_hardtack.auto_eat.hold"),
                        AUTO_EAT_STATUS_REFRESH_TICKS + 10);
            }
        } else {
            foodBagUseTickCount = 0;
            autoEatTrackedSlot = -1;
            autoEatHand = null;
        }
    }

    private static void interruptAutoEat() {
        resetAutoEat();
        ShortStatusMessageClient.show(
                Component.translatable("item.goose_hardtack.goose_hardtack.auto_eat.interrupted"), 20);
    }

    private static void finishAutoEat() {
        resetAutoEat();
    }

    private static void resetAutoEat() {
        if (autoEatRunning) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft != null && minecraft.options != null) {
                minecraft.options.keyUse.setDown(false);
            }
        }
        autoEatRunning = false;
        foodBagUseTickCount = 0;
        autoEatTrackedSlot = -1;
        autoEatHand = null;
        autoEatStatusRefreshTimer = 0;
    }

    /**
     * 检查玩家当前正在使用的物品本身是否为装有食物的压缩饼干（避免副手持饼干、主手举盾/拉弓时误触发）
     */
    private static boolean isUsingFoodBag(LocalPlayer player) {
        if (!player.isUsingItem()) return false;
        ItemStack useItem = player.getUseItem();
        return isFoodBagWithFoods(useItem);
    }

    private static boolean isTrackedHandHoldingFoodBag(LocalPlayer player) {
        if (autoEatHand == null) return false;
        return isFoodBagWithFoods(player.getItemInHand(autoEatHand));
    }

    private static boolean isFoodBagWithFoods(ItemStack stack) {
        return stack.is(ModItems.GOOSE_HARDTACK.get()) && GooseFoodBagItem.hasStoredFoods(stack);
    }
}
