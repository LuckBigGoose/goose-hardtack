package com.luckgoose.hardtack.event;

import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.item.GooseFoodBagItem;
import com.luckgoose.hardtack.network.ModNetwork;
import com.luckgoose.hardtack.network.SyncConfigPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 压缩饼干 Forge 事件监听器
 *
 * <p>处理左键存储交互、交互防连点冷却、玩家生命周期状态清理以及服务端配置同步。
 *
 * @author LuckGoose
 * @see GooseFoodBagItem#interactWithStorage 存储交互处理
 * @since 1.0.0
 */
public class GooseFoodBagEvents {

    /** 两次左键交互之间的最小冷却时间（ticks），防止快速连点导致收集后立即归还 */
    private static final long INTERACT_COOLDOWN_TICKS = 8L;

    /** 按服务端全局单调 tick 记录上次交互时间（避免 player.tickCount 在死亡重生/切维度时归零导致永久冷却锁死） */
    private static final Map<UUID, Long> LAST_INTERACT_TICK = new ConcurrentHashMap<>();

    /**
     * 左键方块事件处理（使用 NORMAL 优先级并遵循事件取消状态，避免绕过领地/容器保护模组）
     */
    @SubscribeEvent(priority = EventPriority.NORMAL)
    public void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        Player player = event.getEntity();
        if (player.isSpectator()) return;
        ItemStack stack = player.getMainHandItem();
        if (!stack.is(ModItems.GOOSE_HARDTACK.get())) return;
        if (!player.level().mayInteract(player, event.getPos())) return;

        event.setCanceled(true);
        event.setUseBlock(Event.Result.DENY);
        event.setUseItem(Event.Result.DENY);

        if (!player.level().isClientSide) {
            UUID id = player.getUUID();
            long currentTick = getMonotonicTick(player);
            Long lastTick = LAST_INTERACT_TICK.get(id);
            if (lastTick != null && currentTick >= lastTick && currentTick - lastTick < INTERACT_COOLDOWN_TICKS) {
                return;
            }
            if (GooseFoodBagItem.interactWithStorage(stack, player.level(), event.getPos(), event.getFace(), player)) {
                LAST_INTERACT_TICK.put(id, currentTick);
            }
        }
    }

    private static long getMonotonicTick(Player player) {
        if (player.getServer() != null) {
            return player.getServer().getTickCount();
        }
        return player.level().getGameTime();
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer serverPlayer) {
            ModNetwork.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> serverPlayer),
                    SyncConfigPacket.fromCurrentConfig());
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST_INTERACT_TICK.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerClone(PlayerEvent.Clone event) {
        LAST_INTERACT_TICK.remove(event.getOriginal().getUUID());
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        LAST_INTERACT_TICK.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        LAST_INTERACT_TICK.clear();
    }
}
