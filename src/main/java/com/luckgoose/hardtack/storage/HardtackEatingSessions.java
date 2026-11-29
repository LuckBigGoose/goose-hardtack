package com.luckgoose.hardtack.storage;

import com.luckgoose.hardtack.GooseHardtackMod;
import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.luckgoose.hardtack.network.ModNetwork;
import com.luckgoose.hardtack.network.ShortStatusMessagePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自动进食会话管理器
 *
 * <p>当玩家持续使用饼干达到其配置的进食时长（{@link ItemStack#getUseDuration()}）后启动会话，
 * 在服务端每个 tick 中批量消费饼干中的食物并触发原版/Forge 进食事件。
 *
 * <p><b>安全保障：</b>
 * <ul>
 *   <li>跨受击保留累积使用进度（按槽位绑定，超时清零）</li>
 *   <li>先将扣减后的饼干写回背包，再逐个执行 {@link #eat}，防止进食副作用导致食物复制</li>
 *   <li>单个食物异常隔离，避免会话卡死或无限循环</li>
 *   <li>玩家死亡、切维度、登出及服务器停止时彻底清理会话状态</li>
 * </ul>
 *
 * @author LuckGoose
 * @see HardtackFoodStorage 食物数据存储
 * @since 1.0.0
 */
@Mod.EventBusSubscriber(modid = GooseHardtackMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HardtackEatingSessions {

    /**
     * 进食会话信息
     *
     * @param slot      饼干所在的背包槽位索引
     * @param foodCount 会话启动时饼干中的食物总数（用于完成消息显示）
     */
    private record SessionInfo(int slot, int foodCount) {
    }

    /**
     * 累积使用进度（按槽位绑定，防止切换不同饼干时继承进度）
     */
    private record UseProgress(int slot, int ticks) {
    }

    /** 活跃进食会话映射表 */
    private static final Map<UUID, SessionInfo> SESSIONS = new ConcurrentHashMap<>();

    /** 累积使用计时（ticks），跨受击中断保留 */
    private static final Map<UUID, UseProgress> ACCUMULATED_USE = new ConcurrentHashMap<>();

    /** 使用中断超时（ticks）。超过此阈值视为玩家主动停止，清零累积 */
    private static final int USE_TIMEOUT_TICKS = 10;
    private static final Map<UUID, Integer> USE_TIMEOUT = new ConcurrentHashMap<>();

    private HardtackEatingSessions() {
    }

    /**
     * 检查玩家是否正在进行进食会话
     */
    public static boolean isRunning(ServerPlayer player) {
        return SESSIONS.containsKey(player.getUUID());
    }

    /**
     * 启动进食会话
     */
    public static void start(ServerPlayer player, int slot) {
        if (!player.isAlive() || player.isDeadOrDying()) return;
        if (slot < 0 || slot >= player.getInventory().getContainerSize()) return;
        ItemStack bag = player.getInventory().getItem(slot);
        if (bag.isEmpty() || !bag.is(ModItems.GOOSE_HARDTACK.get())) return;
        int foodCount = HardtackFoodStorage.getFoodCount(bag);
        if (foodCount > 0) {
            UUID id = player.getUUID();
            SESSIONS.put(id, new SessionInfo(slot, foodCount));
            ACCUMULATED_USE.remove(id);
            USE_TIMEOUT.remove(id);
        }
    }

    /**
     * 累积使用计时（由 {@link GooseFoodBagItem#onUseTick} 每 tick 调用）。
     * 跨受击中断保留计数值，累积达到物品实际 {@link ItemStack#getUseDuration()} 后启动进食会话。
     */
    public static void accumulateUse(ServerPlayer player, ItemStack stack) {
        if (!player.isAlive() || player.isDeadOrDying()) {
            resetAccumulatedUse(player.getUUID());
            return;
        }
        int slot = GooseFoodBagItem.findBagSlot(player, stack);
        if (slot < 0) return;

        UUID id = player.getUUID();
        UseProgress updated = ACCUMULATED_USE.compute(id, (key, existing) -> {
            if (existing == null || existing.slot() != slot) {
                return new UseProgress(slot, 1);
            }
            return new UseProgress(slot, existing.ticks() + 1);
        });
        USE_TIMEOUT.put(id, 0);

        int requiredTicks = Math.max(1, stack.getUseDuration());
        if (updated != null && updated.ticks() >= requiredTicks) {
            ACCUMULATED_USE.remove(id);
            USE_TIMEOUT.remove(id);
            player.stopUsingItem();
            start(player, slot);
        }
    }

    private static void resetAccumulatedUse(UUID id) {
        ACCUMULATED_USE.remove(id);
        USE_TIMEOUT.remove(id);
    }

    private static void clearPlayerState(UUID id) {
        SESSIONS.remove(id);
        ACCUMULATED_USE.remove(id);
        USE_TIMEOUT.remove(id);
    }

    /**
     * 服务器玩家 Tick 事件处理（服务端主线程执行）
     */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.player.level().isClientSide || !(event.player instanceof ServerPlayer player)) {
            return;
        }

        UUID id = player.getUUID();

        // 死亡状态立即清理所有进行中状态
        if (!player.isAlive() || player.isDeadOrDying()) {
            clearPlayerState(id);
            return;
        }

        // 累积使用超时检测：持续不使用饼干超过阈值视为主动停止，清零累积
        if (ACCUMULATED_USE.containsKey(id)) {
            if (!player.isUsingItem() || !player.getUseItem().is(ModItems.GOOSE_HARDTACK.get())) {
                int timeout = USE_TIMEOUT.merge(id, 1, Integer::sum);
                if (timeout > USE_TIMEOUT_TICKS) {
                    resetAccumulatedUse(id);
                }
            }
        }

        SessionInfo info = SESSIONS.get(id);
        if (info == null) return;
        int slot = info.slot();

        if (slot < 0 || slot >= player.getInventory().getContainerSize()) {
            SESSIONS.remove(id);
            return;
        }

        ItemStack currentBag = player.getInventory().getItem(slot);
        if (currentBag.isEmpty() || !currentBag.is(ModItems.GOOSE_HARDTACK.get())) {
            SESSIONS.remove(id);
            return;
        }

        if (!HardtackFoodStorage.hasFoods(currentBag)) {
            SESSIONS.remove(id);
            return;
        }

        int limit = HardtackConfig.getFoodsPerTick();
        if (limit == 0) {
            // 防御性兜底：拒绝永久挂起会话
            SESSIONS.remove(id);
            GooseHardtackMod.LOGGER.warn("Eating session cancelled for player {} because foodsPerTick evaluated to 0", player.getName().getString());
            return;
        }

        // 先在副本上批量消费并立即写回背包，再执行 eat()
        // 避免进食副作用（死亡、传送、事件监听器修改背包）导致食物复制或丢失状态
        ItemStack modifiedBag = currentBag.copy();
        List<ItemStack> foods = HardtackFoodStorage.consumeMultiple(modifiedBag, limit);
        boolean hasRemaining = HardtackFoodStorage.hasFoods(modifiedBag);

        if (!foods.isEmpty() || !hasRemaining) {
            player.getInventory().setItem(slot, modifiedBag);
            if (!hasRemaining) {
                SESSIONS.remove(id);
            }
        }

        for (ItemStack food : foods) {
            if (!player.isAlive() || player.isDeadOrDying()) {
                SESSIONS.remove(id);
                return;
            }
            try {
                eat(player, food);
            } catch (Exception exception) {
                GooseHardtackMod.LOGGER.error(
                        "Failed to consume food {} during hardtack eating session for player {}",
                        ForgeRegistries.ITEMS.getKey(food.getItem()),
                        player.getName().getString(),
                        exception);
            }
        }

        // 所有食物耗尽且玩家仍存活时，发送完成反馈和音效
        if (!hasRemaining && player.isAlive() && !player.isDeadOrDying()) {
            ModNetwork.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> player),
                    new ShortStatusMessagePacket(
                            Component.translatable("item.goose_hardtack.goose_hardtack.message.eaten", info.foodCount()),
                            35));
            player.level().playSound(null, player.blockPosition(),
                    SoundEvents.PLAYER_BURP, SoundSource.PLAYERS, 0.8F, 1.0F);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        clearPlayerState(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        clearPlayerState(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onPlayerClone(PlayerEvent.Clone event) {
        clearPlayerState(event.getOriginal().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        SESSIONS.clear();
        ACCUMULATED_USE.clear();
        USE_TIMEOUT.clear();
    }

    /**
     * 模拟玩家吃掉一个食物，触发原版进食逻辑与 Forge 事件（SolCarrot 监听此事件记录进度）
     */
    private static void eat(Player player, ItemStack food) {
        LivingEntity entity = player;
        ItemStack eating = food.copy();
        eating.setCount(1);
        ItemStack eventFood = eating.copy();

        ItemStack result = eating.finishUsingItem(player.level(), entity);
        result = ForgeEventFactory.onItemUseFinish(entity, eventFood, 0, result);

        // 处理进食后的返还容器（如空碗、玻璃瓶）
        if (!result.isEmpty() && result != eating) {
            ItemStack resultCopy = result.copy();
            ItemStack leftover = player.getInventory().add(resultCopy) ? ItemStack.EMPTY : resultCopy;
            if (!leftover.isEmpty()) player.drop(leftover, false);
        }
    }
}
