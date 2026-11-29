package com.luckgoose.hardtack.storage;

import com.luckgoose.hardtack.GooseHardtackMod;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 饼干食物数据存储管理器
 *
 * <p>负责在物品 NBT 中存储和管理食物列表，包括序列化、反序列化和批量消费。
 * 支持可选地保留原始食物的自定义 NBT（如谜之炖菜效果、重命名或模组食物属性）。
 *
 * <p><b>NBT 数据结构：</b>
 * <pre>
 * {
 *   "Foods": [
 *     {"id": "minecraft:apple", "count": 1},
 *     {"id": "minecraft:suspicious_stew", "count": 1, "tag": {...}}
 *   ],
 *   "FoodCount": 2,
 *   "TotalUseTicks": 64,
 *   "ExpectedGain": 2,
 *   "CustomModelData": 1
 * }
 * </pre>
 *
 * @author LuckGoose
 * @see com.luckgoose.hardtack.item.GooseFoodBagItem 物品实现
 * @see HardtackEatingSessions 进食会话管理
 * @since 1.0.0
 */
public final class HardtackFoodStorage {

    /** 食物列表 NBT 标签 */
    private static final String FOODS_TAG = "Foods";

    /** 食物 ID NBT 标签（在 Foods 列表的每个条目中） */
    private static final String ID_TAG = "id";

    /** 食物数量 NBT 标签（在 Foods 列表的每个条目中） */
    private static final String COUNT_TAG = "count";

    /** 食物原始物品 NBT 标签（可选，仅在原食物带有自定义 NBT 时写入） */
    private static final String ITEM_TAG_KEY = "tag";

    /** 食物总数缓存标签（所有条目 count 之和） */
    private static final String FOOD_COUNT_TAG = "FoodCount";

    /** 进食总时长标签（累加所有食物的 useDuration） */
    private static final String TOTAL_USE_TICKS_TAG = "TotalUseTicks";

    /** 期望最大生命值提升标签（点数，1 心 = 2 点生命值） */
    private static final String EXPECTED_GAIN_TAG = "ExpectedGain";

    /** 自定义模型数据标签（用于切换模型） */
    private static final String CUSTOM_MODEL_DATA_TAG = "CustomModelData";

    /** 装满状态的模型数据值 */
    private static final int FILLED_MODEL_DATA = 1;

    /** 最大食物种类数（防止内存溢出，RS 收集上限亦以此为准） */
    public static final int MAX_FOOD_TYPES = 8192;

    /** 最大进食时长（ticks = 60 分钟，防止数值溢出） */
    private static final int MAX_USE_DURATION_TICKS = 72000;

    /** 最小进食时长（ticks，兜底值） */
    private static final int MIN_USE_DURATION_TICKS = 32;

    private HardtackFoodStorage() {
    }

    /**
     * 检查饼干是否存储了食物
     */
    public static boolean hasFoods(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        return tag != null && tag.getInt(FOOD_COUNT_TAG) > 0;
    }

    /**
     * 获取饼干中存储的食物总个数（所有条目数量之和；正常收集时每种 1 个，数值等于种类数）
     */
    public static int getFoodCount(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        return tag == null ? 0 : tag.getInt(FOOD_COUNT_TAG);
    }

    /**
     * 获取进食动画的总时长（ticks，最小 32，最大 72000）
     */
    public static int getTotalUseTicks(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        if (tag == null) return MIN_USE_DURATION_TICKS;
        int ticks = tag.getInt(TOTAL_USE_TICKS_TAG);
        return Math.max(MIN_USE_DURATION_TICKS, Math.min(ticks, MAX_USE_DURATION_TICKS));
    }

    /**
     * 获取期望最大生命值提升（点数，1 心 = 2 点生命值）
     */
    public static int getExpectedGain(ItemStack bag) {
        CompoundTag tag = bag.getTag();
        return tag == null ? 0 : tag.getInt(EXPECTED_GAIN_TAG);
    }

    /**
     * 设置期望最大生命值提升（<= 0 时移除该标签，若根 NBT 为空则清理）
     */
    public static void setExpectedGain(ItemStack bag, int gain) {
        if (gain <= 0) {
            if (bag.hasTag()) {
                CompoundTag tag = bag.getTag();
                tag.remove(EXPECTED_GAIN_TAG);
                if (tag.isEmpty()) bag.setTag(null);
            }
            return;
        }
        bag.getOrCreateTag().putInt(EXPECTED_GAIN_TAG, gain);
    }

    /**
     * 从 NBT 读取食物列表
     */
    public static List<Entry> read(ItemStack bag) {
        List<Entry> entries = new ArrayList<>();
        CompoundTag tag = bag.getTag();
        if (tag == null) return entries;

        ListTag list = tag.getList(FOODS_TAG, Tag.TAG_COMPOUND);
        for (Tag itemTag : list) {
            CompoundTag entryTag = (CompoundTag) itemTag;
            ResourceLocation id = ResourceLocation.tryParse(entryTag.getString(ID_TAG));
            int count = entryTag.getInt(COUNT_TAG);
            if (id == null || count <= 0) continue;

            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item.isEdible()) {
                CompoundTag savedTag = entryTag.contains(ITEM_TAG_KEY, Tag.TAG_COMPOUND)
                        ? entryTag.getCompound(ITEM_TAG_KEY).copy()
                        : null;
                entries.add(new Entry(id, count, savedTag));
            }
        }
        return entries;
    }

    /**
     * 将食物列表写入 NBT
     *
     * <p>若条目种类超出 {@link #MAX_FOOD_TYPES}，截断保留前 {@value #MAX_FOOD_TYPES} 种并记录警告，
     * 不会清空已有食物数据。
     */
    public static void write(ItemStack bag, List<Entry> entries) {
        Map<ResourceLocation, Entry> merged = new LinkedHashMap<>();
        boolean truncated = false;
        for (Entry entry : entries) {
            if (entry.count() <= 0) continue;
            Item item = ForgeRegistries.ITEMS.getValue(entry.id());
            if (item == null || !item.isEdible()) continue;

            Entry existing = merged.get(entry.id());
            if (existing != null) {
                CompoundTag keptTag = existing.tag() != null ? existing.tag() : entry.tag();
                merged.put(entry.id(), new Entry(entry.id(), safeAdd(existing.count(), entry.count()), keptTag));
            } else {
                if (merged.size() >= MAX_FOOD_TYPES) {
                    truncated = true;
                    continue;
                }
                merged.put(entry.id(), entry);
            }
        }

        if (truncated) {
            GooseHardtackMod.LOGGER.warn("Hardtack food entries exceeded limit ({}); extra entries were truncated instead of clearing bag", MAX_FOOD_TYPES);
        }

        if (merged.isEmpty()) {
            clear(bag);
            return;
        }

        ListTag list = new ListTag();
        int foodCount = 0;
        int totalUseTicks = 0;

        for (Entry entry : merged.values()) {
            Item item = ForgeRegistries.ITEMS.getValue(entry.id());
            if (item == null) continue;

            int count = entry.count();
            CompoundTag entryTag = new CompoundTag();
            entryTag.putString(ID_TAG, entry.id().toString());
            entryTag.putInt(COUNT_TAG, count);
            if (entry.tag() != null && !entry.tag().isEmpty()) {
                entryTag.put(ITEM_TAG_KEY, entry.tag().copy());
            }
            list.add(entryTag);

            foodCount = safeAdd(foodCount, count);

            ItemStack sampleStack = createStack(entry, 1);
            int useDuration = Math.max(0, item.getUseDuration(sampleStack));
            if (count > 0 && useDuration > Integer.MAX_VALUE / count) {
                totalUseTicks = MAX_USE_DURATION_TICKS;
            } else {
                totalUseTicks = safeAdd(totalUseTicks, useDuration * count);
            }
        }

        if (foodCount <= 0) {
            clear(bag);
            return;
        }

        CompoundTag tag = bag.getOrCreateTag();
        tag.put(FOODS_TAG, list);
        tag.putInt(FOOD_COUNT_TAG, foodCount);
        tag.putInt(TOTAL_USE_TICKS_TAG, Math.min(Math.max(MIN_USE_DURATION_TICKS, totalUseTicks), MAX_USE_DURATION_TICKS));
        tag.putInt(CUSTOM_MODEL_DATA_TAG, FILLED_MODEL_DATA);
    }

    /**
     * 写入食物列表（ItemStack 版本，保留食物自定义 NBT）
     */
    public static void writeItems(ItemStack bag, List<ItemStack> foods) {
        List<Entry> entries = new ArrayList<>(foods.size());
        for (ItemStack food : foods) {
            if (food.isEmpty()) continue;
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(food.getItem());
            if (id != null && food.isEdible()) {
                CompoundTag itemTag = food.hasTag() ? food.getTag().copy() : null;
                entries.add(new Entry(id, Math.max(1, food.getCount()), itemTag));
            }
        }
        write(bag, entries);
    }

    /**
     * 批量消费食物（O(n) 单次读取 + 单次写回）
     *
     * @param bag      饼干物品（会被修改）
     * @param maxCount 最多消费的食物数量（&lt; 0 = 全部，0 = 不消费，&gt; 0 = 至多 maxCount 个）
     * @return 消费的食物 ItemStack 列表（每个数量为 1，保留原 NBT）
     */
    public static List<ItemStack> consumeMultiple(ItemStack bag, int maxCount) {
        if (maxCount == 0) {
            return List.of();
        }

        List<Entry> entries = read(bag);
        if (entries.isEmpty()) {
            clear(bag);
            return List.of();
        }

        List<ItemStack> foods = new ArrayList<>();
        List<Entry> remaining = new ArrayList<>();
        int consumed = 0;
        boolean hasLimit = maxCount > 0;

        for (Entry entry : entries) {
            if (hasLimit && consumed >= maxCount) {
                remaining.add(entry);
                continue;
            }

            int available = entry.count();
            int toTake = hasLimit ? Math.min(available, maxCount - consumed) : available;

            for (int i = 0; i < toTake; i++) {
                ItemStack food = createStack(entry, 1);
                if (!food.isEmpty()) {
                    foods.add(food);
                    consumed++;
                }
            }

            int leftover = available - toTake;
            if (leftover > 0) {
                remaining.add(entry.withCount(leftover));
            }
        }

        write(bag, remaining);
        return foods;
    }

    /**
     * 清空饼干中的所有食物数据
     */
    public static void clear(ItemStack bag) {
        if (!bag.hasTag()) return;
        CompoundTag tag = bag.getTag();
        tag.remove(FOODS_TAG);
        tag.remove(FOOD_COUNT_TAG);
        tag.remove(TOTAL_USE_TICKS_TAG);
        tag.remove(EXPECTED_GAIN_TAG);
        tag.remove(CUSTOM_MODEL_DATA_TAG);
        if (tag.isEmpty()) bag.setTag(null);
    }

    /**
     * 根据 Entry 创建 ItemStack（保留原始自定义 NBT）
     */
    public static ItemStack createStack(Entry entry, int count) {
        Item item = ForgeRegistries.ITEMS.getValue(entry.id());
        if (item == null) return ItemStack.EMPTY;
        ItemStack stack = item.getDefaultInstance();
        stack.setCount(count);
        if (entry.tag() != null && !entry.tag().isEmpty()) {
            stack.setTag(entry.tag().copy());
        }
        return stack;
    }

    private static int safeAdd(int first, int second) {
        long value = (long) first + second;
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    /**
     * 食物条目（不可变记录）
     *
     * @param id    物品注册 ID
     * @param count 数量（必须 &gt; 0）
     * @param tag   可选的原始物品 NBT（null 表示无自定义 NBT）
     */
    public record Entry(ResourceLocation id, int count, @Nullable CompoundTag tag) {

        public Entry(ResourceLocation id, int count) {
            this(id, count, null);
        }

        public Entry withCount(int newCount) {
            return new Entry(id, newCount, tag);
        }
    }
}
