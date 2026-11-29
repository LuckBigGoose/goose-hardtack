package com.luckgoose.hardtack;

import com.luckgoose.hardtack.config.HardtackConfig;
import com.luckgoose.hardtack.event.GooseFoodBagEvents;
import com.luckgoose.hardtack.init.ModCreativeTabs;
import com.luckgoose.hardtack.init.ModItems;
import com.luckgoose.hardtack.init.ModMenuTypes;
import com.luckgoose.hardtack.network.ModNetwork;
import com.luckgoose.hardtack.network.SyncConfigPacket;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;

/**
 * 大鹅的压缩饼干 Mod 主类
 *
 * <p>提供一个可以收集、存储和批量进食未品尝食物的道具，
 * 配合 Spice of Life: Carrot Edition 解锁食物里程碑。
 *
 * @author LuckGoose
 * @version 1.0.2
 * @since 1.0.0
 */
@Mod(GooseHardtackMod.MOD_ID)
public class GooseHardtackMod {

    /** Mod ID，用于所有资源注册和命名空间 */
    public static final String MOD_ID = "goose_hardtack";

    /** 全局日志记录器，用于调试和错误追踪 */
    public static final Logger LOGGER = LogUtils.getLogger();

    public GooseHardtackMod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();

        LOGGER.info("Initializing Goose Hardtack mod...");

        // 注册游戏内容
        ModItems.register(modBus);
        ModMenuTypes.register(modBus);
        ModCreativeTabs.register(modBus);

        // 注册网络通信
        ModNetwork.register();

        // 注册配置文件（位于 config/goose/goose-hardtack.toml，由 SyncConfigPacket 负责同步至客户端）
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, HardtackConfig.SERVER_SPEC, "goose/goose-hardtack.toml");
        modBus.addListener(this::onConfigReloading);

        // 注册 Forge 游戏事件
        MinecraftForge.EVENT_BUS.register(new GooseFoodBagEvents());

        LOGGER.info("Goose Hardtack mod initialized successfully");
    }

    private void onConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() != HardtackConfig.SERVER_SPEC) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.execute(() -> ModNetwork.CHANNEL.send(
                    PacketDistributor.ALL.noArg(),
                    SyncConfigPacket.fromCurrentConfig()));
        }
    }
}
