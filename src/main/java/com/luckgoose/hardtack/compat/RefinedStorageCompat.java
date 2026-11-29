package com.luckgoose.hardtack.compat;

import com.luckgoose.hardtack.GooseHardtackMod;
import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.luckgoose.hardtack.storage.HardtackFoodStorage;
import com.luckgoose.hardtack.storage.StorageActionResult;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.IGrid;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeManager;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeProxy;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.storage.IStorageProvider;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.network.node.RootNetworkNode;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.blockentity.StorageBlockEntity;
import com.refinedmods.refinedstorage.blockentity.grid.GridBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Refined Storage 兼容层（可选依赖，由调用方在 {@code ModList.get().isLoaded("refinedstorage")} 守卫下调用）
 *
 * <p>支持以下已激活且通电的 RS 方块：
 * <ul>
 *   <li>所有 RS 网格（普通、合成、样板、流体、染色及实现 {@link IGrid} 的第三方附属网格）</li>
 *   <li>RS 磁盘驱动器与存储方块（实现 {@link IStorageProvider} 的存储节点，例如装有 RS Integration 万界归墟盘的磁盘仓）</li>
 *   <li>RS 控制器与创造控制器</li>
 * </ul>
 *
 * <p><b>查询策略（兼容 RS Integration 万界归墟盘超大库存）：</b>
 * 原版 RS {@code ItemStackList} 与 RSI {@code IndexedStackList} 均将 {@link IStackList#getStacks(Object)}
 * 实现为按 {@link Item} 类型的 O(1) 哈希桶查询。本类直接针对玩家未品尝的可食用物品执行 O(1) 桶直查，
 * 避免线性遍历几十万条非食物条目触发截断或卡顿；对磁盘缓存偶发脱节的条目再执行仅限 {@link IStorageDisk} 的 O(1) 兜底探测。
 *
 * @author LuckGoose
 * @see GooseFoodBagItem#interactWithStorage 交互入口
 * @since 1.0.0
 */
public final class RefinedStorageCompat {

    private static final String MOD_ID = "refinedstorage";

    /** 单种食物最多记录的候选 NBT 变体数（防止单一食物存在极多 NBT 变体时拖慢扫描） */
    private static final int MAX_VARIANTS_PER_FOOD = 16;

    /** 单次收集最大时间预算（纳秒 = 100ms），避免极端环境卡服 */
    private static final long MAX_SCAN_NANOS = 100_000_000L;

    /** 仅匹配磁盘存储的过滤器（跳过可能触发方块实体扫描的外部存储） */
    private static final Predicate<IStorage<ItemStack>> DISK_ONLY_FILTER =
            storage -> storage instanceof IStorageDisk<?> && storage.getAccessType() != AccessType.INSERT;

    /** 冻结注册表中的所有可食用物品缓存（懒加载，线程安全） */
    private static volatile List<Item> cachedEdibleItems;

    private record FoodCandidate(Item item, List<ItemStack> variants) {
    }

    private RefinedStorageCompat() {
    }

    /**
     * 检查目标方块是否为受支持的 RS 网络交互节点（网格、磁盘驱动器、存储方块、控制器及第三方 RS 附属网格）
     */
    public static boolean mightHandle(Level level, BlockPos pos) {
        if (level instanceof ServerLevel serverLevel) {
            return isSupportedServerBlock(serverLevel, pos);
        }
        return isSupportedClientBlock(level, pos);
    }

    /**
     * 从 RS 网络收集未品尝的食物
     */
    public static StorageActionResult collectFoods(ItemStack bag, Level level, BlockPos pos, Player player) {
        INetwork network = getActiveNetwork(level, pos);
        if (network == null) return StorageActionResult.rsUnavailable();

        if (!network.getSecurityManager().hasPermission(Permission.EXTRACT, player)) {
            return StorageActionResult.rsNoPermission();
        }

        IStorageCache<ItemStack> cache = network.getItemStorageCache();
        IStackList<ItemStack> stackList = cache == null ? null : cache.getList();
        if (stackList == null) return StorageActionResult.rsUnavailable();

        int maxScanEntries = HardtackConfig.getMaxRsScanEntries();
        int maxCollectedFoods = HardtackConfig.getMaxRsCollectedFoods();
        if (maxCollectedFoods == 0) return StorageActionResult.noFood();

        boolean hasExtractableDisk = hasExtractableDiskStorage(cache);
        int expectedCapacity = Math.min(maxCollectedFoods, 512);
        List<FoodCandidate> candidates = new ArrayList<>(expectedCapacity);
        List<ItemStack> foods = new ArrayList<>(expectedCapacity);
        Set<ResourceLocation> blacklisted = GooseFoodBagItem.getFoodBlacklistIds(bag);
        int scanned = 0;

        try {
            long startTime = System.nanoTime();
            List<Item> edibleItems = getEdibleItems();

            for (int i = 0; i < edibleItems.size(); i++) {
                if ((i & 31) == 0 && (System.nanoTime() - startTime) > MAX_SCAN_NANOS) {
                    GooseHardtackMod.LOGGER.warn("RS food lookup interrupted after 100ms, scanned {} food entries", scanned);
                    break;
                }
                if (candidates.size() >= maxCollectedFoods) break;
                if (maxScanEntries >= 0 && scanned >= maxScanEntries) break;

                Item foodItem = edibleItems.get(i);
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(foodItem);
                if (id == null || blacklisted.contains(id) || !SolCarrotCompat.isUneaten(player, foodItem)) {
                    continue;
                }
                scanned++;

                try {
                    ItemStack probe = foodItem.getDefaultInstance();
                    if (probe.isEmpty()) continue;

                    List<ItemStack> variants = findCachedVariants(stackList, probe);
                    if (!variants.isEmpty()) {
                        candidates.add(new FoodCandidate(foodItem, variants));
                        continue;
                    }

                    // 兜底：当磁盘（如万界归墟盘）与原生缓存偶发脱节时，直接对内存磁盘做 O(1) 探测
                    if (hasExtractableDisk) {
                        ItemStack diskSimulated = network.extractItem(probe, 1, 0, Action.SIMULATE, DISK_ONLY_FILTER);
                        if (!diskSimulated.isEmpty()) {
                            candidates.add(new FoodCandidate(foodItem, List.of(diskSimulated.copyWithCount(1))));
                        }
                    }
                } catch (Exception e) {
                    GooseHardtackMod.LOGGER.debug("Failed to query RS food entry {}", id, e);
                }
            }

            // 两阶段提取：先精确 NBT 提取，失败则回退到同物品类型提取（flags = 0）
            for (FoodCandidate candidate : candidates) {
                if (foods.size() >= maxCollectedFoods) break;
                try {
                    ItemStack extracted = extractOneFood(network, candidate);
                    if (!extracted.isEmpty()) {
                        extracted.setCount(1);
                        foods.add(extracted);
                    }
                } catch (Exception e) {
                    GooseHardtackMod.LOGGER.warn("Failed to extract food {} from RS network",
                            ForgeRegistries.ITEMS.getKey(candidate.item()), e);
                }
            }
        } catch (ConcurrentModificationException e) {
            GooseHardtackMod.LOGGER.warn(
                    "RS network modified during scan for player {}, collected {} of {} candidates before interruption",
                    player.getName().getString(), foods.size(), candidates.size());
        } catch (Exception e) {
            GooseHardtackMod.LOGGER.error("Unexpected error during RS food collection", e);
            if (!foods.isEmpty()) {
                GooseFoodBagItem.setStoredFoodsForCompat(bag, foods);
                HardtackFoodStorage.setExpectedGain(bag, SolCarrotCompat.expectedMaxHealthGain(player, foods));
                return StorageActionResult.collected(foods.size());
            }
            return StorageActionResult.rsUnavailable();
        } finally {
            candidates.clear();
        }

        if (foods.isEmpty()) return StorageActionResult.noFood();
        GooseFoodBagItem.setStoredFoodsForCompat(bag, foods);
        HardtackFoodStorage.setExpectedGain(bag, SolCarrotCompat.expectedMaxHealthGain(player, foods));
        return StorageActionResult.collected(foods.size());
    }

    /**
     * 将饼干中的食物归还到 RS 网络
     */
    public static StorageActionResult returnFoods(ItemStack bag, Level level, BlockPos pos, Player player, List<ItemStack> storedFoods) {
        INetwork network = getActiveNetwork(level, pos);
        if (network == null) return StorageActionResult.rsUnavailable();
        if (storedFoods.isEmpty()) return StorageActionResult.noFood();

        if (!network.getSecurityManager().hasPermission(Permission.INSERT, player)) {
            return StorageActionResult.rsNoPermission();
        }

        List<ItemStack> remaining = new ArrayList<>(storedFoods.size());
        int returned = 0;
        int remainingCount = 0;

        for (int i = 0; i < storedFoods.size(); i++) {
            ItemStack stored = storedFoods.get(i);
            try {
                ItemStack simulated = network.insertItem(stored.copy(), stored.getCount(), Action.SIMULATE);
                int canInsert = stored.getCount() - (simulated.isEmpty() ? 0 : simulated.getCount());
                if (canInsert <= 0) {
                    remaining.add(stored);
                    remainingCount += stored.getCount();
                    continue;
                }

                ItemStack toInsert = stored.copy();
                toInsert.setCount(canInsert);
                ItemStack leftover = network.insertItem(toInsert, canInsert, Action.PERFORM);
                int inserted = canInsert - (leftover.isEmpty() ? 0 : leftover.getCount());
                returned += inserted;

                if (inserted < stored.getCount()) {
                    ItemStack remainder = stored.copy();
                    remainder.setCount(stored.getCount() - inserted);
                    remaining.add(remainder);
                    remainingCount += remainder.getCount();
                }
            } catch (Exception e) {
                GooseHardtackMod.LOGGER.error("Failed to return item to RS network; preserving remaining foods", e);
                for (int j = i; j < storedFoods.size(); j++) {
                    ItemStack untouched = storedFoods.get(j);
                    remaining.add(untouched);
                    remainingCount += untouched.getCount();
                }
                break;
            }
        }

        GooseFoodBagItem.setStoredFoodsForCompat(bag, remaining);

        if (returned == 0) {
            return StorageActionResult.rsFull(remainingCount);
        }

        return StorageActionResult.returned(returned, remainingCount);
    }

    private static List<Item> getEdibleItems() {
        List<Item> cached = cachedEdibleItems;
        if (cached != null) return cached;
        List<Item> edible = new ArrayList<>();
        for (Item item : ForgeRegistries.ITEMS) {
            if (item != null && item.isEdible()) {
                edible.add(item);
            }
        }
        List<Item> immutable = List.copyOf(edible);
        cachedEdibleItems = immutable;
        return immutable;
    }

    private static boolean hasExtractableDiskStorage(IStorageCache<ItemStack> cache) {
        for (IStorage<ItemStack> storage : cache.getStorages()) {
            if (DISK_ONLY_FILTER.test(storage)) return true;
        }
        return false;
    }

    private static List<ItemStack> findCachedVariants(IStackList<ItemStack> stackList, ItemStack probe) {
        Collection<StackListEntry<ItemStack>> bucket = stackList.getStacks(probe);
        if (bucket == null || bucket.isEmpty()) return List.of();

        List<ItemStack> variants = new ArrayList<>(Math.min(bucket.size(), MAX_VARIANTS_PER_FOOD));
        for (StackListEntry<ItemStack> entry : bucket) {
            ItemStack stack = entry.getStack();
            if (stack == null || stack.isEmpty() || stack.getCount() <= 0) continue;
            variants.add(stack.copyWithCount(1));
            if (variants.size() >= MAX_VARIANTS_PER_FOOD) break;
        }
        return variants;
    }

    private static ItemStack extractOneFood(INetwork network, FoodCandidate candidate) {
        for (ItemStack template : candidate.variants()) {
            ItemStack simulated = network.extractItem(template, 1, IComparer.COMPARE_NBT, Action.SIMULATE);
            if (simulated.isEmpty()) continue;
            ItemStack extracted = network.extractItem(template, 1, IComparer.COMPARE_NBT, Action.PERFORM);
            if (!extracted.isEmpty()) return extracted;
        }

        // 兜底：按物品类型提取（应对极少数空 NBT/能力归一化差异）
        ItemStack fallbackProbe = candidate.item().getDefaultInstance();
        ItemStack simulated = network.extractItem(fallbackProbe, 1, 0, Action.SIMULATE);
        if (simulated.isEmpty()) return ItemStack.EMPTY;
        return network.extractItem(fallbackProbe, 1, 0, Action.PERFORM);
    }

    private static boolean isSupportedServerBlock(ServerLevel serverLevel, BlockPos pos) {
        if (API.instance().getNetworkManager(serverLevel).getNetwork(pos) != null) {
            return true;
        }
        INetworkNode node = API.instance().getNetworkNodeManager(serverLevel).getNode(pos);
        if (node != null) {
            return isSupportedNetworkNode(node);
        }
        BlockEntity blockEntity = serverLevel.getBlockEntity(pos);
        if (blockEntity instanceof ControllerBlockEntity) return true;
        if (blockEntity instanceof INetworkNodeProxy<?> proxy) {
            INetworkNode proxyNode = proxy.getNode();
            if (proxyNode != null) return isSupportedNetworkNode(proxyNode);
        }
        return isKnownRsStorageOrGridBlockId(serverLevel, pos);
    }

    private static boolean isSupportedClientBlock(Level level, BlockPos pos) {
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity instanceof ControllerBlockEntity
                || blockEntity instanceof GridBlockEntity
                || blockEntity instanceof DiskDriveBlockEntity
                || blockEntity instanceof StorageBlockEntity) {
            return true;
        }
        if (blockEntity instanceof INetworkNodeProxy<?>) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
            if (id != null && isStorageOrGridPath(id.getPath())) {
                return true;
            }
        }
        return isKnownRsStorageOrGridBlockId(level, pos);
    }

    private static boolean isSupportedNetworkNode(INetworkNode node) {
        return node instanceof IGrid
                || node instanceof IStorageProvider
                || node instanceof RootNetworkNode;
    }

    /**
     * 获取已激活且通电运行的 RS 网络实例（支持控制器、网格、磁盘驱动器、存储方块及第三方 RS 附属节点）
     */
    @Nullable
    private static INetwork getActiveNetwork(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel serverLevel)) return null;

        INetwork controllerNetwork = API.instance().getNetworkManager(serverLevel).getNetwork(pos);
        if (controllerNetwork != null) {
            return controllerNetwork.canRun() ? controllerNetwork : null;
        }

        INetworkNodeManager manager = API.instance().getNetworkNodeManager(serverLevel);
        INetworkNode node = manager.getNode(pos);
        if (node == null) {
            BlockEntity blockEntity = serverLevel.getBlockEntity(pos);
            if (blockEntity instanceof ControllerBlockEntity controller) {
                INetwork net = controller.getNetwork();
                return net != null && net.canRun() ? net : null;
            }
            if (blockEntity instanceof INetworkNodeProxy<?> proxy) {
                node = proxy.getNode();
            }
        }
        if (node == null || !isSupportedNetworkNode(node) || !node.isActive()) return null;
        INetwork network = node.getNetwork();
        if (network == null || !network.canRun()) return null;
        return network;
    }

    private static boolean isKnownRsStorageOrGridBlockId(Level level, BlockPos pos) {
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        if (id == null || !MOD_ID.equals(id.getNamespace())) return false;
        return isStorageOrGridPath(id.getPath());
    }

    private static boolean isStorageOrGridPath(String path) {
        return path.equals("grid")
                || path.endsWith("_grid")
                || path.equals("disk_drive")
                || path.endsWith("_disk_drive")
                || path.equals("controller")
                || path.endsWith("_controller")
                || path.endsWith("_storage_block");
    }
}
