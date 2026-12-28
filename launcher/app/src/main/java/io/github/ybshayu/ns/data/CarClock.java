package io.github.ybshayu.ns.data;

/** 只给桌面显示用。车机刚上电时可能从一个很早的日期开始计时。 */
public final class CarClock {
    // 沿用天气缓存对系统日期的有效下限。不能按小时过滤，真实的 08:00 也要显示。
    private static final long MIN_WALL_MS = 1600000000000L;
    private long lastWallMs;
    private long lastElapsedMs;

    public static boolean isValid(long wallMs) {
        return wallMs >= MIN_WALL_MS;
    }

    /** 同一进程从休眠恢复时可用开机计时接续。冷启动没有可靠基准就返回 0。 */
    public long displayTime(long wallMs, long elapsedMs) {
        if (isValid(wallMs)) {
            lastWallMs = wallMs;
            lastElapsedMs = elapsedMs;
            return wallMs;
        }
        if (elapsedMs < lastElapsedMs) lastWallMs = 0L;
        if (lastWallMs == 0L) return 0L;
        return lastWallMs + (elapsedMs - lastElapsedMs);
    }
}
