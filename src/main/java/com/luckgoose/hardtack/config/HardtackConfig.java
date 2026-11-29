package com.luckgoose.hardtack.config;

import com.luckgoose.hardtack.storage.HardtackFoodStorage;
import net.minecraftforge.common.ForgeConfigSpec;

/**
 * 压缩饼干配置管理器
 *
 * <p>配置文件位于 {@code config/goose/goose-hardtack.toml}（以 {@code COMMON} 类型注册以保留原路径），
 * 其中影响客户端进食时长与 Tooltip 显示的配置项通过 {@link com.luckgoose.hardtack.network.SyncConfigPacket}
 * 在玩家登录及配置重载时由服务端主动同步至客户端。
 *
 * @author LuckGoose
 * @see com.luckgoose.hardtack.storage.HardtackEatingSessions 进食会话管理
 * @see com.luckgoose.hardtack.compat.RefinedStorageCompat RS 兼容层
 * @since 1.0.0
 */
public final class HardtackConfig {

    public static final String MODE_CUMULATIVE = "cumulative";
    public static final String MODE_FIXED = "fixed";
    private static final int DEFAULT_FOODS_PER_TICK = -1;
    private static final int DEFAULT_FIXED_EAT_TIME_TICKS = 32;
    private static final int DEFAULT_MAX_RS_SCAN_ENTRIES = 5000;
    private static final int DEFAULT_MAX_RS_COLLECTED_FOODS = HardtackFoodStorage.MAX_FOOD_TYPES;

    /** 配置规范（以 COMMON 类型注册，关键展示/时长项由服务端发包同步） */
    public static final ForgeConfigSpec SERVER_SPEC;

    /** 每 tick 消费的食物数量（-1 = 无限制，或 >= 1；禁止 0 以免会话挂起） */
    public static final ForgeConfigSpec.ConfigValue<Integer> FOODS_PER_TICK;

    /** 进食时长计算模式（cumulative 或 fixed，默认 cumulative） */
    public static final ForgeConfigSpec.ConfigValue<String> EAT_TIME_MODE;

    /** 固定进食时长（ticks，仅当 eatTimeMode = fixed 时使用，默认 32） */
    public static final ForgeConfigSpec.IntValue FIXED_EAT_TIME_TICKS;

    /** RS 网络扫描条目上限（-1 = 无限制，默认 5000） */
    public static final ForgeConfigSpec.IntValue MAX_RS_SCAN_ENTRIES;

    /** RS 网络收集食物上限（-1 = 跟随存储上限 8192，最大 8192） */
    public static final ForgeConfigSpec.IntValue MAX_RS_COLLECTED_FOODS;

    /** 客户端接收到的服务端同步覆盖值（断开连接时清空） */
    private static volatile String syncedEatTimeMode;
    private static volatile Integer syncedFixedEatTimeTicks;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.push("performance");

        FOODS_PER_TICK = builder
                .comment("Maximum foods consumed per server tick while eating hardtack. Set to -1 for no limit, or a positive integer >= 1 (0 is not allowed).")
                .define("foodsPerTick", DEFAULT_FOODS_PER_TICK,
                        value -> value instanceof Integer count && (count == -1 || count >= 1));

        EAT_TIME_MODE = builder
                .comment("How hardtack use duration is calculated. Allowed values: cumulative, fixed. cumulative sums all stored food use times; fixed uses a single configured duration.")
                .define("eatTimeMode", MODE_CUMULATIVE,
                        value -> MODE_CUMULATIVE.equals(value) || MODE_FIXED.equals(value));

        FIXED_EAT_TIME_TICKS = builder
                .comment("Use duration in ticks when eatTimeMode is fixed.")
                .defineInRange("fixedEatTimeTicks", DEFAULT_FIXED_EAT_TIME_TICKS, 1, Integer.MAX_VALUE);

        MAX_RS_SCAN_ENTRIES = builder
                .comment("Maximum uneaten edible food entries queried per Refined Storage collect action (uses O(1) indexed lookup by food item). Set to -1 for no limit. Max: 100000.")
                .defineInRange("maxRsScanEntries", DEFAULT_MAX_RS_SCAN_ENTRIES, -1, 100000);

        MAX_RS_COLLECTED_FOODS = builder
                .comment("Maximum foods collected from Refined Storage per collect action. Set to -1 for storage limit (" + HardtackFoodStorage.MAX_FOOD_TYPES + "). Max: " + HardtackFoodStorage.MAX_FOOD_TYPES + ".")
                .defineInRange("maxRsCollectedFoods", DEFAULT_MAX_RS_COLLECTED_FOODS, -1, HardtackFoodStorage.MAX_FOOD_TYPES);

        builder.pop();
        SERVER_SPEC = builder.build();
    }

    private HardtackConfig() {
    }

    public static String normalizeEatTimeMode(String mode) {
        return MODE_FIXED.equals(mode) ? MODE_FIXED : MODE_CUMULATIVE;
    }

    /** 服务端本地配置值（带未加载兜底） */
    public static String getServerEatTimeMode() {
        return SERVER_SPEC.isLoaded() ? normalizeEatTimeMode(EAT_TIME_MODE.get()) : MODE_CUMULATIVE;
    }

    /** 服务端本地固定时长配置值（带未加载兜底） */
    public static int getServerFixedEatTimeTicks() {
        return SERVER_SPEC.isLoaded() ? Math.max(1, FIXED_EAT_TIME_TICKS.get()) : DEFAULT_FIXED_EAT_TIME_TICKS;
    }

    /** 获取当前生效的进食时长模式（多人服客户端优先使用服务端同步值） */
    public static String getEffectiveEatTimeMode() {
        String synced = syncedEatTimeMode;
        return synced != null ? synced : getServerEatTimeMode();
    }

    /** 获取当前生效的固定进食时长（多人服客户端优先使用服务端同步值） */
    public static int getEffectiveFixedEatTimeTicks() {
        Integer synced = syncedFixedEatTimeTicks;
        return synced != null ? synced : getServerFixedEatTimeTicks();
    }

    /** 获取每 tick 消费食物上限（-1 = 无限制，否则 >= 1） */
    public static int getFoodsPerTick() {
        if (!SERVER_SPEC.isLoaded()) return DEFAULT_FOODS_PER_TICK;
        int value = FOODS_PER_TICK.get();
        return value == 0 ? 1 : value;
    }

    /** 获取 RS 扫描上限 */
    public static int getMaxRsScanEntries() {
        return SERVER_SPEC.isLoaded() ? MAX_RS_SCAN_ENTRIES.get() : DEFAULT_MAX_RS_SCAN_ENTRIES;
    }

    /** 获取 RS 收集上限（已限制在存储容量上限之内） */
    public static int getMaxRsCollectedFoods() {
        int configured = SERVER_SPEC.isLoaded() ? MAX_RS_COLLECTED_FOODS.get() : DEFAULT_MAX_RS_COLLECTED_FOODS;
        if (configured < 0) return HardtackFoodStorage.MAX_FOOD_TYPES;
        return Math.min(configured, HardtackFoodStorage.MAX_FOOD_TYPES);
    }

    /** 应用服务端下发的配置覆盖（仅客户端收到 SyncConfigPacket 时调用） */
    public static void applySyncedServerConfig(String eatTimeMode, int fixedEatTimeTicks) {
        syncedEatTimeMode = normalizeEatTimeMode(eatTimeMode);
        syncedFixedEatTimeTicks = Math.max(1, fixedEatTimeTicks);
    }

    /** 清空客户端保存的服务端同步配置（断连/退出世界时调用） */
    public static void clearSyncedServerConfig() {
        syncedEatTimeMode = null;
        syncedFixedEatTimeTicks = null;
    }
}
