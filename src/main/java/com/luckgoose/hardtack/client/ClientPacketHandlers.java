package com.luckgoose.hardtack.client;

import com.luckgoose.hardtack.config.HardtackConfig;
import net.minecraft.network.chat.Component;

/**
 * 客户端网络包处理器
 *
 * <p>所有方法必须在客户端环境中通过 {@link net.minecraftforge.fml.DistExecutor} 调用。
 *
 * @author LuckGoose
 * @since 1.0.0
 */
public final class ClientPacketHandlers {

    private ClientPacketHandlers() {
    }

    /**
     * 处理短消息数据包
     */
    public static void handleShortStatusMessage(Component message, int durationTicks) {
        ShortStatusMessageClient.show(message, durationTicks);
    }

    /**
     * 处理服务端配置同步数据包
     */
    public static void handleSyncConfig(String eatTimeMode, int fixedEatTimeTicks) {
        HardtackConfig.applySyncedServerConfig(eatTimeMode, fixedEatTimeTicks);
    }
}
