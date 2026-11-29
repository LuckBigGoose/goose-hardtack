package com.luckgoose.hardtack.network;

import com.luckgoose.hardtack.client.ClientPacketHandlers;
import com.luckgoose.hardtack.config.HardtackConfig;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 服务端配置同步数据包（服务端 → 客户端）
 *
 * <p>由于 {@link HardtackConfig} 以 {@code COMMON} 类型注册以保持配置文件路径不变，
 * 在玩家登录和配置重载时通过此包将影响进食时长与 Tooltip 的配置项同步到客户端，
 * 避免多人服双端进食时长不一致。
 */
public class SyncConfigPacket {

    private final String eatTimeMode;
    private final int fixedEatTimeTicks;

    public SyncConfigPacket(String eatTimeMode, int fixedEatTimeTicks) {
        this.eatTimeMode = HardtackConfig.normalizeEatTimeMode(eatTimeMode);
        this.fixedEatTimeTicks = Math.max(1, fixedEatTimeTicks);
    }

    public static SyncConfigPacket fromCurrentConfig() {
        return new SyncConfigPacket(
                HardtackConfig.getServerEatTimeMode(),
                HardtackConfig.getServerFixedEatTimeTicks()
        );
    }

    public static void encode(SyncConfigPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.eatTimeMode, 32);
        buf.writeVarInt(msg.fixedEatTimeTicks);
    }

    public static SyncConfigPacket decode(FriendlyByteBuf buf) {
        String mode = buf.readUtf(32);
        int fixedTicks = buf.readVarInt();
        return new SyncConfigPacket(mode, fixedTicks);
    }

    public static void handle(SyncConfigPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketHandlers.handleSyncConfig(msg.eatTimeMode, msg.fixedEatTimeTicks)));
        ctx.get().setPacketHandled(true);
    }
}
