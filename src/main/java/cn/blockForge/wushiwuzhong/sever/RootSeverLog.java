package cn.blockforge.wushiwuzhong.sever;

import cn.blockforge.wushiwuzhong.boot.WswzLog;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 断根的日志桥：把 SeverEngine 的 SeverLog 与限频日志接到无始无终的 {@link WswzLog}。
 *
 * <p>原版（星辉剑）里这一层直接写 ModLog；移植到无始无终后统一走 {@link WswzLog}，
 * 消息内容本身已经带「RootSever ...」前缀，这里不再重复加前缀。</p>
 */
final class RootSeverLog {

    /** 限频日志的默认周期（tick，1 tick = 50ms）。 */
    static final int TICK_INTERVAL = 40;

    /** 每个 key 最近一次输出的时间戳（nanoTime）。 */
    private static final Map<String, Long> LAST = new ConcurrentHashMap<>();

    private RootSeverLog() {
    }

    /** 输出一行断根日志（不抛异常、不阻塞）。 */
    static void log(String message) {
        try {
            WswzLog.get().info(message);
        } catch (Throwable ignored) {
            // 日志失败绝不影响断根本身。
        }
    }

    /** 同一个 key 每 intervalTicks tick 最多输出一行，避免逐实体刷屏。 */
    static void logThrottled(String key, int intervalTicks, String message) {
        long intervalNanos = Math.max(1, intervalTicks) * 50_000_000L;
        long now = System.nanoTime();
        Long last = LAST.get(key);
        if (last != null && now - last < intervalNanos) {
            return;
        }
        LAST.put(key, now);
        log(message);
    }

    /** 兼容带分类名的调用（分类信息已包含在消息前缀里，这里忽略 category）。 */
    static void logThrottled(String key, int intervalTicks, String category, String message) {
        logThrottled(key, intervalTicks, message);
    }

    /** 清理限频表（世界退出时调用）。 */
    static void clear() {
        LAST.clear();
    }
}