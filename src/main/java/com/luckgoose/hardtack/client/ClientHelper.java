package com.luckgoose.hardtack.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * 客户端环境隔离辅助类
 *
 * <p>将 {@code net.minecraft.client.*} 引用封装在独立客户端类中，
 * 避免公共物品/逻辑类在专用服务端直接引用客户端类。
 */
public final class ClientHelper {

    private ClientHelper() {
    }

    /**
     * 检查客户端当前是否按住 Shift 键
     *
     * @return 如果客户端窗口已初始化且按住 Shift 键返回 true
     */
    public static boolean isShiftDown() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.getWindow() != null && Screen.hasShiftDown();
    }
}
