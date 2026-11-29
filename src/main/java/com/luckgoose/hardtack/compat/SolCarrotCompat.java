package com.luckgoose.hardtack.compat;

import com.cazsius.solcarrot.SOLCarrotConfig;
import com.cazsius.solcarrot.api.FoodCapability;
import com.cazsius.solcarrot.api.SOLCarrotAPI;
import com.cazsius.solcarrot.tracking.FoodList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Spice of Life: Carrot Edition 兼容层
 *
 * <p>提供与 SolCarrot mod 的集成，负责查询玩家的食物进度、计算期望最大生命值提升以及执行管理员命令操作。
 *
 * @author LuckGoose
 * @see com.luckgoose.hardtack.storage.HardtackEatingSessions 自动进食会话
 * @see com.luckgoose.hardtack.command.GooseHardtackCommand 管理员命令
 * @since 1.0.0
 */
public final class SolCarrotCompat {

    /** SolCarrot Mod ID */
    private static final String MOD_ID = "solcarrot";

    /** SolCarrot 的 FoodCapability NBT 标签名 */
    private static final String FOOD_LIST_NBT_KEY = "foodList";

    private SolCarrotCompat() {
    }

    /**
     * 检查 SolCarrot mod 是否已加载（线程安全，使用 Forge ModList）
     */
    public static boolean isAvailable() {
        return ModList.get().isLoaded(MOD_ID);
    }

    /**
     * 检查食物是否应该计入进度
     */
    public static boolean shouldCount(Item item) {
        return item.isEdible() && SOLCarrotConfig.shouldCount(item);
    }

    /**
     * 检查食物是否未被品尝
     */
    public static boolean isUneaten(Player player, Item item) {
        if (!item.isEdible() || !shouldCount(item)) return false;
        FoodCapability capability = SOLCarrotAPI.getFoodCapability(player);
        return !capability.hasEaten(item);
    }

    /**
     * 计算期望的最大生命值提升（点数，1 心 = 2 点生命值，已按 Item 去重）
     *
     * @param player 玩家
     * @param stacks 待进食的食物列表
     * @return 期望增加的最大生命值点数（>= 0）
     */
    public static int expectedMaxHealthGain(Player player, List<ItemStack> stacks) {
        if (player == null || stacks.isEmpty()) return 0;

        FoodList foodList = FoodList.get(player);
        int currentFoods = foodList.getProgressInfo().foodsEaten;

        int addedFoods = 0;
        Set<Item> seen = new HashSet<>();
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            Item item = stack.getItem();
            if (seen.add(item) && item.isEdible() && shouldCount(item) && !foodList.hasEaten(item)) {
                addedFoods++;
            }
        }

        int currentMilestones = milestonesAchieved(currentFoods);
        int nextMilestones = milestonesAchieved(currentFoods + addedFoods);

        return Math.max(0, nextMilestones - currentMilestones) * SOLCarrotConfig.getHeartsPerMilestone() * 2;
    }

    /**
     * 解锁食物（标记为已品尝）
     */
    public static boolean unlockFood(Player player, Item item) {
        if (!item.isEdible() || !shouldCount(item)) return false;
        boolean changed = FoodList.get(player).addFood(item);
        if (changed) sync(player);
        return changed;
    }

    /**
     * 解锁所有可计入的食物
     */
    public static int unlockAllFoods(Player player) {
        int changed = 0;
        FoodList foodList = FoodList.get(player);
        for (Item item : ForgeRegistries.ITEMS) {
            if (!item.isEdible() || !shouldCount(item)) continue;
            if (foodList.addFood(item)) changed++;
        }
        if (changed > 0) sync(player);
        return changed;
    }

    /**
     * 重置指定食物（标记为未品尝，仅供管理员命令使用）
     */
    public static boolean resetFood(Player player, Item item) {
        if (!item.isEdible()) return false;
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id == null) return false;
        FoodCapability capability = SOLCarrotAPI.getFoodCapability(player);
        CompoundTag tag = capability.serializeNBT().copy();
        if (!tag.contains(FOOD_LIST_NBT_KEY, Tag.TAG_LIST)) return false;
        ListTag foods = tag.getList(FOOD_LIST_NBT_KEY, Tag.TAG_STRING);
        ListTag updated = new ListTag();
        boolean removed = false;
        for (Tag entry : foods) {
            String value = entry.getAsString();
            if (id.toString().equals(value)) {
                removed = true;
                continue;
            }
            updated.add(StringTag.valueOf(value));
        }
        if (!removed) return false;
        tag.put(FOOD_LIST_NBT_KEY, updated);
        capability.deserializeNBT(tag);
        sync(player);
        return true;
    }

    /**
     * 重置所有食物（清空进度，仅供管理员命令使用）
     */
    public static int resetAllFoods(Player player) {
        FoodList foodList = FoodList.get(player);
        int count = foodList.getEatenFoodCount();
        foodList.clearFood();
        sync(player);
        return count;
    }

    private static void sync(Player player) {
        if (player == null || player.level().isClientSide) return;
        SOLCarrotAPI.syncFoodList(player);
    }

    private static int milestonesAchieved(int foods) {
        int achieved = 0;
        for (int milestone : getMilestones()) {
            if (foods >= milestone) achieved++;
        }
        return achieved;
    }

    private static int[] getMilestones() {
        List<Integer> milestones = SOLCarrotConfig.getMilestones();
        int[] values = new int[milestones.size()];
        for (int i = 0; i < milestones.size(); i++) {
            values[i] = milestones.get(i);
        }
        return values;
    }
}
