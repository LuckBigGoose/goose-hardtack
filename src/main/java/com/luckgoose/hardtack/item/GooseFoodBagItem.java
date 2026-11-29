package com.luckgoose.hardtack.item;

import com.luckgoose.hardtack.client.ClientHelper;
import com.luckgoose.hardtack.compat.RefinedStorageCompat;
import com.luckgoose.hardtack.compat.SolCarrotCompat;
import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.menu.GooseFoodBlacklistMenu;
import com.luckgoose.hardtack.network.ModNetwork;
import com.luckgoose.hardtack.network.ShortStatusMessagePacket;
import com.luckgoose.hardtack.storage.HardtackEatingSessions;
import com.luckgoose.hardtack.storage.HardtackFoodStorage;
import com.luckgoose.hardtack.storage.StorageActionResult;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 大鹅的压缩饼干物品实现
 *
 * <p>这是一个可以收集、存储和批量进食未品尝食物的道具，
 * 配合 Spice of Life: Carrot Edition 快速解锁食物里程碑。
 *
 * <p><b>交互方式：</b>
 * <ul>
 *   <li><b>左键容器</b>：收集容器中未品尝的食物（每种 1 个），或归还已收集的食物</li>
 *   <li><b>右键使用</b>：开始进食动画，累积达到配置时长后触发批量进食</li>
 *   <li><b>Shift+右键（主手）</b>：打开黑名单配置界面（27 格）</li>
 * </ul>
 *
 * @author LuckGoose
 * @see HardtackEatingSessions 自动进食会话管理
 * @see HardtackFoodStorage 食物数据存储
 * @since 1.0.0
 */
public class GooseFoodBagItem extends Item {

    /** 黑名单 NBT 标签名 */
    private static final String FOOD_BLACKLIST_TAG = "FoodBlacklist";

    /** 短消息显示时长（ticks） */
    private static final int MESSAGE_DURATION_TICKS = 35;

    /** 黑名单槽位数量（3 行 x 9 列） */
    public static final int FOOD_BLACKLIST_SLOTS = 27;

    /** Refined Storage Mod ID */
    private static final String REFINED_STORAGE_MOD_ID = "refinedstorage";

    public GooseFoodBagItem(Properties properties) {
        super(properties);
    }

    /**
     * 处理右键使用物品
     *
     * <ul>
     *   <li>主手潜行时：打开黑名单配置界面（进食会话运行中忽略）</li>
     *   <li>副手潜行时：返回 PASS，不吞掉主手交互</li>
     *   <li>非潜行且已存储食物：开始进食动画</li>
     *   <li>空饼干：无操作</li>
     * </ul>
     */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        // Shift+右键：仅主手打开黑名单配置，副手透传不拦截
        if (player.isShiftKeyDown()) {
            if (hand != InteractionHand.MAIN_HAND) {
                return InteractionResultHolder.pass(stack);
            }
            if (!level.isClientSide && player instanceof ServerPlayer serverPlayer) {
                if (!HardtackEatingSessions.isRunning(serverPlayer)) {
                    GooseFoodBlacklistMenu.open(serverPlayer, player.getInventory().selected);
                }
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }

        // 右键：开始进食（如果有食物且当前未在运行进食会话）
        if (!hasStoredFoods(stack)) return InteractionResultHolder.pass(stack);
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer && HardtackEatingSessions.isRunning(serverPlayer)) {
            return InteractionResultHolder.fail(stack);
        }
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    /**
     * 完成进食动画后触发（兜底入口：正常情况下 onUseTick 累计到阈值会提前启动）
     */
    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (!level.isClientSide && entity instanceof ServerPlayer player) {
            if (hasStoredFoods(stack) && !HardtackEatingSessions.isRunning(player)) {
                int slot = findBagSlot(player, stack);
                if (slot >= 0) {
                    HardtackEatingSessions.start(player, slot);
                }
            }
        }
        return stack;
    }

    /**
     * 物品使用中每 tick 回调：累积使用时长（跨受击中断保留），达到物品实际 useDuration 后启动会话。
     */
    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseTicks) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) return;
        if (!hasStoredFoods(stack) || HardtackEatingSessions.isRunning(player)) return;
        HardtackEatingSessions.accumulateUse(player, stack);
    }

    /**
     * 在玩家背包中查找饼干所在的槽位（优先引用匹配，兜底 NBT 匹配）
     */
    public static int findBagSlot(ServerPlayer player, ItemStack targetBag) {
        int fallback = -1;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack == targetBag) return i;
            if (fallback < 0 && stack.is(ModItems.GOOSE_HARDTACK.get()) && ItemStack.isSameItemSameTags(stack, targetBag)) {
                fallback = i;
            }
        }
        return fallback;
    }

    /**
     * 获取进食动画的总时长（ticks）
     */
    @Override
    public int getUseDuration(ItemStack stack) {
        return calculateTotalUseDuration(stack);
    }

    private static int calculateTotalUseDuration(ItemStack stack) {
        String mode = HardtackConfig.getEffectiveEatTimeMode();
        if (HardtackConfig.MODE_FIXED.equals(mode)) {
            return HardtackConfig.getEffectiveFixedEatTimeTicks();
        }
        return HardtackFoodStorage.getTotalUseTicks(stack);
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.EAT;
    }

    /**
     * 添加物品提示文本（通过 ClientHelper 隔离客户端类，支持 level == null 的 JEI/搜索界面）
     */
    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        boolean shiftDown = FMLEnvironment.dist.isClient() && ClientHelper.isShiftDown();

        int foodCount = HardtackFoodStorage.getFoodCount(stack);
        if (foodCount <= 0) {
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.empty").withStyle(ChatFormatting.DARK_GRAY));
        } else {
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.count", foodCount).withStyle(ChatFormatting.GRAY));
            int gain = SolCarrotCompat.isAvailable() ? HardtackFoodStorage.getExpectedGain(stack) : 0;
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.gain", gain).withStyle(gain > 0 ? ChatFormatting.GREEN : ChatFormatting.DARK_GREEN));
            int useTicks = calculateTotalUseDuration(stack);
            double useSeconds = useTicks / 20.0;
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.eat_time", String.format(Locale.ROOT, "%.1f", useSeconds)).withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.blacklist").withStyle(ChatFormatting.DARK_GRAY));

        if (shiftDown) {
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.controls.header").withStyle(ChatFormatting.GOLD));
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.controls.collect").withStyle(ChatFormatting.GRAY));
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.controls.eat").withStyle(ChatFormatting.GRAY));
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.controls.blacklist").withStyle(ChatFormatting.GRAY));
        } else {
            tooltip.add(Component.translatable("item.goose_hardtack.goose_hardtack.tooltip.shift_hint").withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        }
    }

    /**
     * 与存储方块交互（收集或归还食物）
     */
    public static boolean interactWithStorage(ItemStack bag, Level level, BlockPos pos, @Nullable Direction side, Player player) {
        if (bag.isEmpty() || !bag.is(ModItems.GOOSE_HARDTACK.get())) return false;
        if (player.isSpectator()) return false;
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer && HardtackEatingSessions.isRunning(serverPlayer)) {
            return false;
        }

        // 优先检测 RS 网络（通过 ModList 守卫可选依赖，避免未安装 RS 时加载 RS 兼容类）
        boolean useRefinedStorage = ModList.get().isLoaded(REFINED_STORAGE_MOD_ID) && RefinedStorageCompat.mightHandle(level, pos);
        IItemHandler handler = null;
        if (!useRefinedStorage) {
            BlockEntity blockEntity = level.getBlockEntity(pos);
            handler = getItemHandler(blockEntity, side);
            if (handler == null) return false;
        }
        if (level.isClientSide) return true;

        boolean hasFoods = hasStoredFoods(bag);
        List<ItemStack> storedFoods = hasFoods ? getStoredFoods(bag) : List.of();

        StorageActionResult result = useRefinedStorage
                ? (!hasFoods ? RefinedStorageCompat.collectFoods(bag, level, pos, player) : RefinedStorageCompat.returnFoods(bag, level, pos, player, storedFoods))
                : (!hasFoods ? collectFoods(bag, handler, player) : returnFoods(bag, handler, storedFoods));

        if (!result.handled()) return false;

        if (result.changed()) {
            if (!result.collecting()) refreshExpectedGain(bag, player);
            sendShortMessage(player, result.collecting()
                    ? Component.translatable("item.goose_hardtack.goose_hardtack.message.collected", result.moved())
                    : Component.translatable("item.goose_hardtack.goose_hardtack.message.returned", result.moved(), result.remaining()));
            level.playSound(null, pos, SoundEvents.BUNDLE_INSERT, SoundSource.PLAYERS, 0.8F, 1.0F);
            return true;
        }

        sendShortMessage(player, failureMessage(result));
        return true;
    }

    private static void refreshExpectedGain(ItemStack bag, Player player) {
        if (!hasStoredFoods(bag)) {
            HardtackFoodStorage.setExpectedGain(bag, 0);
            return;
        }
        HardtackFoodStorage.setExpectedGain(bag, SolCarrotCompat.expectedMaxHealthGain(player, getStoredFoods(bag)));
    }

    private static void sendShortMessage(Player player, Component message) {
        if (player instanceof ServerPlayer serverPlayer) {
            ModNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> serverPlayer), new ShortStatusMessagePacket(message, MESSAGE_DURATION_TICKS));
        }
    }

    private static Component failureMessage(StorageActionResult result) {
        return switch (result.failureReason()) {
            case RETURN_FAILED -> Component.translatable("item.goose_hardtack.goose_hardtack.message.return_failed");
            case RS_UNAVAILABLE -> Component.translatable("item.goose_hardtack.goose_hardtack.message.rs_unavailable");
            case RS_FULL -> Component.translatable("item.goose_hardtack.goose_hardtack.message.rs_full");
            case RS_NO_PERMISSION -> Component.translatable("item.goose_hardtack.goose_hardtack.message.rs_no_permission");
            case NO_FOOD, NONE -> Component.translatable("item.goose_hardtack.goose_hardtack.message.no_food");
        };
    }

    /** 检查饼干是否存储了食物 */
    public static boolean hasStoredFoods(ItemStack bag) {
        return HardtackFoodStorage.hasFoods(bag);
    }

    /** 获取饼干中存储的所有食物列表 */
    public static List<ItemStack> getStoredFoods(ItemStack bag) {
        List<ItemStack> foods = new ArrayList<>();
        for (HardtackFoodStorage.Entry entry : HardtackFoodStorage.read(bag)) {
            ItemStack food = HardtackFoodStorage.createStack(entry, entry.count());
            if (!food.isEmpty()) foods.add(food);
        }
        return foods;
    }

    public static List<ItemStack> getFoodBlacklist(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        if (tag == null) {
            return createEmptyBlacklist();
        }

        List<ItemStack> foods = createEmptyBlacklist();
        ListTag list = tag.getList(FOOD_BLACKLIST_TAG, Tag.TAG_COMPOUND);
        Set<ResourceLocation> seen = new HashSet<>();
        int nextLegacySlot = 0;
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.contains("Slot", Tag.TAG_INT) ? entry.getInt("Slot") : nextLegacySlot++;
            if (slot < 0 || slot >= FOOD_BLACKLIST_SLOTS) continue;
            ItemStack food = ItemStack.of(entry);
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(food.getItem());
            if (!food.isEmpty() && id != null && isSupportedBlacklistFood(food) && !seen.contains(id)) {
                food.setCount(1);
                if (food.hasTag()) food.setTag(null);
                foods.set(slot, food);
                seen.add(id);
            }
        }
        return foods;
    }

    private static List<ItemStack> createEmptyBlacklist() {
        List<ItemStack> list = new ArrayList<>(FOOD_BLACKLIST_SLOTS);
        for (int slot = 0; slot < FOOD_BLACKLIST_SLOTS; slot++) {
            list.add(ItemStack.EMPTY);
        }
        return list;
    }

    public static ItemStack getFoodBlacklistEntry(ItemStack bag, int slot) {
        if (slot < 0 || slot >= FOOD_BLACKLIST_SLOTS) return ItemStack.EMPTY;
        List<ItemStack> foods = getFoodBlacklist(bag);
        return foods.get(slot).copy();
    }

    public static boolean setFoodBlacklistEntry(ItemStack bag, int slot, ItemStack stack) {
        if (slot < 0 || slot >= FOOD_BLACKLIST_SLOTS) return false;
        List<ItemStack> foods = getFoodBlacklist(bag);
        if (stack.isEmpty()) {
            foods.set(slot, ItemStack.EMPTY);
            setFoodBlacklist(bag, foods);
            return true;
        }
        if (!isSupportedBlacklistFood(stack)) return false;
        for (int i = 0; i < foods.size(); i++) {
            if (i != slot && !foods.get(i).isEmpty() && isSameItem(foods.get(i), stack)) return false;
        }
        // 统一规范化：数量固定为 1 且清除自定义 NBT，防止任意交互路径注入 NBT
        ItemStack copy = stack.copy();
        copy.setCount(1);
        if (copy.hasTag()) copy.setTag(null);
        foods.set(slot, copy);
        setFoodBlacklist(bag, foods);
        return true;
    }

    public static boolean isSupportedBlacklistFood(ItemStack stack) {
        return !stack.isEmpty() && stack.isEdible();
    }

    /**
     * 获取黑名单食物 ID 集合（直接从 NBT 读取，跳过空槽位，避免将 minecraft:air 加入集合）
     */
    public static Set<ResourceLocation> getFoodBlacklistIds(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        if (tag == null || !tag.contains(FOOD_BLACKLIST_TAG, Tag.TAG_LIST)) {
            return Collections.emptySet();
        }
        ListTag list = tag.getList(FOOD_BLACKLIST_TAG, Tag.TAG_COMPOUND);
        if (list.isEmpty()) return Collections.emptySet();

        Set<ResourceLocation> ids = new HashSet<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            ItemStack food = ItemStack.of(list.getCompound(i));
            if (food.isEmpty() || !isSupportedBlacklistFood(food)) continue;
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(food.getItem());
            if (id != null) ids.add(id);
        }
        return ids;
    }

    @Nullable
    private static IItemHandler getItemHandler(@Nullable BlockEntity blockEntity, @Nullable Direction side) {
        if (blockEntity == null) return null;
        if (side != null) {
            IItemHandler handler = blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
            if (handler != null) return handler;
        }
        IItemHandler handler = blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) return handler;
        for (Direction direction : Direction.values()) {
            if (direction == side) continue;
            handler = blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER, direction).orElse(null);
            if (handler != null) return handler;
        }
        return null;
    }

    private static StorageActionResult collectFoods(ItemStack bag, IItemHandler handler, Player player) {
        Set<ResourceLocation> blacklisted = getFoodBlacklistIds(bag);
        int maxCollect = Math.min(handler.getSlots(), HardtackFoodStorage.MAX_FOOD_TYPES);
        List<ItemStack> foods = new ArrayList<>(Math.min(maxCollect, 512));
        Set<ResourceLocation> seen = new HashSet<>(Math.min(maxCollect, 512));

        try {
            for (int slot = 0; slot < handler.getSlots() && foods.size() < maxCollect; slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                if (id == null || seen.contains(id) || blacklisted.contains(id) || !SolCarrotCompat.isUneaten(player, stack.getItem())) continue;
                ItemStack simulated = handler.extractItem(slot, 1, true);
                if (simulated.isEmpty()) continue;
                ItemStack extracted = handler.extractItem(slot, 1, false);
                if (!extracted.isEmpty()) {
                    extracted.setCount(1);
                    foods.add(extracted);
                    seen.add(id);
                }
            }
        } catch (RuntimeException exception) {
            if (!foods.isEmpty()) {
                HardtackFoodStorage.writeItems(bag, foods);
                HardtackFoodStorage.setExpectedGain(bag, SolCarrotCompat.expectedMaxHealthGain(player, foods));
                return StorageActionResult.collected(foods.size());
            }
            throw exception;
        } finally {
            seen.clear();
        }

        if (foods.isEmpty()) return StorageActionResult.noFood();
        HardtackFoodStorage.writeItems(bag, foods);
        HardtackFoodStorage.setExpectedGain(bag, SolCarrotCompat.expectedMaxHealthGain(player, foods));
        return StorageActionResult.collected(foods.size());
    }

    private static StorageActionResult returnFoods(ItemStack bag, IItemHandler handler, List<ItemStack> storedFoods) {
        List<ItemStack> remaining = new ArrayList<>(storedFoods.size());
        int returned = 0;
        int remainingCount = 0;
        for (ItemStack stored : storedFoods) {
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(handler, stored.copy(), false);
            if (leftover.isEmpty()) {
                returned += stored.getCount();
            } else {
                remaining.add(leftover);
                remainingCount += leftover.getCount();
                returned += stored.getCount() - leftover.getCount();
            }
        }

        if (returned == 0) {
            return StorageActionResult.returnFailed(HardtackFoodStorage.getFoodCount(bag));
        }

        HardtackFoodStorage.writeItems(bag, remaining);
        return StorageActionResult.returned(returned, remainingCount);
    }

    public static void setStoredFoodsForCompat(ItemStack bag, List<ItemStack> foods) {
        HardtackFoodStorage.writeItems(bag, foods);
    }

    private static void setFoodBlacklist(ItemStack bag, List<ItemStack> foods) {
        ListTag list = new ListTag();
        Set<ResourceLocation> seen = new HashSet<>();
        for (int slot = 0; slot < foods.size() && slot < FOOD_BLACKLIST_SLOTS; slot++) {
            ItemStack food = foods.get(slot);
            if (food.isEmpty()) continue;
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(food.getItem());
            if (id == null || seen.contains(id) || !isSupportedBlacklistFood(food)) continue;
            ItemStack copy = food.copy();
            copy.setCount(1);
            if (copy.hasTag()) copy.setTag(null);
            CompoundTag entry = copy.save(new CompoundTag());
            entry.putInt("Slot", slot);
            list.add(entry);
            seen.add(id);
        }
        if (list.isEmpty()) {
            if (bag.hasTag()) {
                CompoundTag tag = bag.getTag();
                tag.remove(FOOD_BLACKLIST_TAG);
                if (tag.isEmpty()) bag.setTag(null);
            }
        } else {
            bag.getOrCreateTag().put(FOOD_BLACKLIST_TAG, list);
        }
    }

    private static boolean isSameItem(ItemStack first, ItemStack second) {
        ResourceLocation firstId = ForgeRegistries.ITEMS.getKey(first.getItem());
        ResourceLocation secondId = ForgeRegistries.ITEMS.getKey(second.getItem());
        return firstId != null && firstId.equals(secondId);
    }
}
