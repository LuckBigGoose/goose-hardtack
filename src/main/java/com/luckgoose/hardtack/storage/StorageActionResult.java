package com.luckgoose.hardtack.storage;

/**
 * 存储交互操作结果（不可变记录）
 *
 * <p>独立于可选模组兼容层（如 Refined Storage），供原版容器与第三方存储网络共用。
 *
 * @param handled       是否处理了交互请求（false 表示目标不是受支持的存储方块）
 * @param changed       是否修改了饼干内容
 * @param collecting    是否为收集操作（true = 收集，false = 归还）
 * @param moved         移动的食物数量
 * @param remaining     剩余的食物数量
 * @param failureReason 失败原因（成功时为 {@link FailureReason#NONE}）
 */
public record StorageActionResult(
        boolean handled,
        boolean changed,
        boolean collecting,
        int moved,
        int remaining,
        FailureReason failureReason
) {

    /**
     * 存储交互失败原因枚举
     */
    public enum FailureReason {
        /** 操作成功 */
        NONE,
        /** 未找到未品尝的食物 */
        NO_FOOD,
        /** 归还失败（容器已满） */
        RETURN_FAILED,
        /** RS 网络不可用（未连接、断电或未激活） */
        RS_UNAVAILABLE,
        /** RS 网络已满 */
        RS_FULL,
        /** 没有访问 RS 网络的权限 */
        RS_NO_PERMISSION
    }

    /** 未找到未品尝的食物 */
    public static StorageActionResult noFood() {
        return new StorageActionResult(true, false, true, 0, 0, FailureReason.NO_FOOD);
    }

    /** 归还失败（容器已满） */
    public static StorageActionResult returnFailed(int remaining) {
        return new StorageActionResult(true, false, false, 0, remaining, FailureReason.RETURN_FAILED);
    }

    /** 成功收集食物 */
    public static StorageActionResult collected(int moved) {
        return new StorageActionResult(true, true, true, moved, moved, FailureReason.NONE);
    }

    /** 成功归还食物（可能部分归还） */
    public static StorageActionResult returned(int moved, int remaining) {
        return new StorageActionResult(true, true, false, moved, remaining, FailureReason.NONE);
    }

    /** RS 网络不可用 */
    public static StorageActionResult rsUnavailable() {
        return new StorageActionResult(true, false, false, 0, 0, FailureReason.RS_UNAVAILABLE);
    }

    /** RS 网络已满 */
    public static StorageActionResult rsFull(int remaining) {
        return new StorageActionResult(true, false, false, 0, remaining, FailureReason.RS_FULL);
    }

    /** 没有 RS 网络权限 */
    public static StorageActionResult rsNoPermission() {
        return new StorageActionResult(true, false, false, 0, 0, FailureReason.RS_NO_PERMISSION);
    }
}
