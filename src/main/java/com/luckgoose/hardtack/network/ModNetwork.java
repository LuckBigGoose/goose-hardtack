package com.luckgoose.hardtack.network;

import com.luckgoose.hardtack.GooseHardtackMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/**
 * 网络通信管理器
 *
 * <p>负责注册和管理客户端-服务端之间的网络数据包通信。
 *
 * <p><b>注册的数据包：</b>
 * <ul>
 *   <li>ID 0: {@link ShortStatusMessagePacket}（服务端 → 客户端）</li>
 *   <li>ID 1: {@link FoodBlacklistMarkPacket}（客户端 → 服务端，供 JEI Ghost 拖拽同步）</li>
 *   <li>ID 2: {@link SyncConfigPacket}（服务端 → 客户端，同步进食时长配置）</li>
 * </ul>
 *
 * @author LuckGoose
 * @since 1.0.0
 */
public class ModNetwork {

    /** 网络协议版本号（包结构/ID 变更时递增以确保双端版本一致） */
    private static final String PROTOCOL_VERSION = "2";

    /** 网络通信通道：{@code goose_hardtack:main} */
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(GooseHardtackMod.MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    /**
     * 注册所有网络数据包
     */
    public static void register() {
        int id = 0;

        // 服务端 → 客户端：显示短消息
        CHANNEL.registerMessage(id++, ShortStatusMessagePacket.class,
                ShortStatusMessagePacket::encode,
                ShortStatusMessagePacket::decode,
                ShortStatusMessagePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        // 客户端 → 服务端：同步黑名单配置（JEI Ghost 拖拽）
        CHANNEL.registerMessage(id++, FoodBlacklistMarkPacket.class,
                FoodBlacklistMarkPacket::encode,
                FoodBlacklistMarkPacket::decode,
                FoodBlacklistMarkPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        // 服务端 → 客户端：同步进食时长配置
        CHANNEL.registerMessage(id++, SyncConfigPacket.class,
                SyncConfigPacket::encode,
                SyncConfigPacket::decode,
                SyncConfigPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
}
