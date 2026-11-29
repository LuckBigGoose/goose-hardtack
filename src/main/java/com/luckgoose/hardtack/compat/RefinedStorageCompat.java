package com.luckgoose.hardtack.compat;

import com.luckgoose.hardtack.GooseHardtackMod;
import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.luckgoose.hardtack.storage.HardtackFoodStorage;
import com.luckgoose.hardtack.storage.StorageActionResult;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.apiimpl.API;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Refined Storage 兼容层（可选依赖，由调用方在 {@code ModList.get().isLoaded("refinedstorage")} 守卫下调用）
 *
 * <p>支持对已激活且通电的 Refined Storage 网格方块（各类 {@code grid} / {@code *_grid}）进行收集与归还操作，
 * 并严格遵循 RS 网络的 {@code ISecurityManager} 权限（{@link Permission#EXTRACT} / {@link Permission#INSERT}）。
 *
 * @author LuckGoose
 * @see GooseFoodBagItem#interactWithStorage 交互入口
 * @since 1.0.0
 */
public final class RefinedStorageCompat {

    private static final String MOD_ID = "refinedstorage";

    private RefinedStorageCompat() {
    }

    /**
     * 检查目标方块是否为受支持的 RS 网格方块
     */
    public static boolean mightHandle(Level level, BlockPos pos) {
        return isGridBlock(level, pos);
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

        int scanned = 0;
        int maxScanEntries = HardtackConfig.getMaxRsScanEntries();
        int maxCollectedFoods = HardtackConfig.getMaxRsCollectedFoods();
        if (maxCollectedFoods == 0) return StorageActionResult.noFood();

        int expectedCapacity = Math.min(maxCollectedFoods, 512);
        List<ItemStack> candidates = new ArrayList<>(expectedCapacity);
        List<ItemStack> foods = new ArrayList<>(expectedCapacity);
        Set<ResourceLocation> seen = new HashSet<>(expectedCapacity);
        Set<ResourceLocation> blacklisted = GooseFoodBagItem.getFoodBlacklistIds(bag);

        try {
            long startTime = System.nanoTime();
            for (StackListEntry<ItemStack> entry : getNetworkStackEntries(network)) {
                if ((System.nanoTime() - startTime) > 50_000_000L) {
                    GooseHardtackMod.LOGGER.warn("RS network scan interrupted after 50ms, scanned {} entries", scanned);
                    break;
                }

                if (candidates.size() >= maxCollectedFoods) break;
                if (maxScanEntries >= 0 && scanned >= maxScanEntries) break;
                scanned++;

                try {
                    ItemStack stack = entry.getStack();
                    if (stack.isEmpty()) continue;
                    ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                    if (id == null || seen.contains(id) || blacklisted.contains(id) || !SolCarrotCompat.isUneaten(player, stack.getItem())) continue;
                    candidates.add(stack.copy());
                    seen.add(id);
                } catch (Exception e) {
                    GooseHardtackMod.LOGGER.debug("Failed to process RS entry", e);
                }
            }

            for (ItemStack candidate : candidates) {
                if (foods.size() >= maxCollectedFoods) break;
                try {
                    ItemStack simulated = network.extractItem(candidate, 1, IComparer.COMPARE_NBT, Action.SIMULATE);
                    if (simulated.isEmpty()) continue;
                    ItemStack extracted = network.extractItem(candidate, 1, IComparer.COMPARE_NBT, Action.PERFORM);
                    if (extracted.isEmpty()) continue;
                    extracted.setCount(1);
                    foods.add(extracted);
                } catch (Exception e) {
                    GooseHardtackMod.LOGGER.warn("Failed to extract item from RS network", e);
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
            seen.clear();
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

    /**
     * 获取已激活且通电运行的 RS 网络实例
     */
    @Nullable
    private static INetwork getActiveNetwork(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel serverLevel)) return null;
        INetworkNodeManager manager = API.instance().getNetworkNodeManager(serverLevel);
        INetworkNode node = manager.getNode(pos);
        if (node == null || !node.isActive()) return null;
        INetwork network = node.getNetwork();
        if (network == null || !network.canRun()) return null;
        return network;
    }

    private static boolean isGridBlock(Level level, BlockPos pos) {
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        if (id == null || !MOD_ID.equals(id.getNamespace())) return false;
        String path = id.getPath();
        return path.equals("grid") || path.endsWith("_grid");
    }

    private static Iterable<StackListEntry<ItemStack>> getNetworkStackEntries(INetwork network) {
        IStorageCache<ItemStack> cache = network.getItemStorageCache();
        return cache.getList().getStacks();
    }
}
