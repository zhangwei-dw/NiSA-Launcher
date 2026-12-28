package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import io.github.ybshayu.ns.binder.HmiClient;
import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.diag.FlightLog;

/** Only selects the P350 volume control. Actual volume and mixing stay with AutoCore. */
final class NaviVolumeBridge {
    // 12-23: the longest observed phrase was 12.919 s. Recover even if the end is lost.
    private static final long MAX_PHRASE_MS = 30000;
    private static final String PENDING_RELEASE = "pendingHmiRelease";
    private final Context context;
    private final SharedPreferences recovery;
    private volatile Handler worker;
    private volatile boolean speaking;
    private volatile boolean enabled;
    private volatile boolean requested;
    private int retries;

    NaviVolumeBridge(Context context, boolean enabled) {
        this.context = context;
        this.enabled = enabled;
        recovery = context.getSharedPreferences("nisa_navigation_volume", Context.MODE_PRIVATE);
        requested = recovery.getBoolean(PENDING_RELEASE, false);
        if (requested) reset("上次退出时播报未结束");
    }

    // Serialize synchronous vendor calls off the UI thread, including closely spaced 14/13 pairs.
    private synchronized void post(Runnable task) {
        if (worker == null) {
            HandlerThread thread = new HandlerThread("nisa-navigation-volume");
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        worker.post(task);
    }

    void setEnabled(boolean on) {
        enabled = on;
        if (!on) reset("关闭独立音量");
    }

    void onAmapTtsState(boolean start) {
        if (!start) {
            reset("播报结束");
            return;
        }
        final long receivedAt = SystemClock.elapsedRealtime();
        post(new Runnable() {
            @Override public void run() {
                if (speaking) return;
                long remaining = MAX_PHRASE_MS - (SystemClock.elapsedRealtime() - receivedAt);
                if (remaining <= 0) return;
                speaking = true;
                worker.postDelayed(timeout, remaining);
                if (!enabled) {
                    log("播报开始 联动关闭");
                    return;
                }
                SourceClient source = SourceClient.connect();
                int current = source == null ? -1 : source.current();
                if (SourceClient.isCallOrVoice(current)) {
                    release("通话或语音优先 音源=" + current);
                    return;
                }
                worker.removeCallbacks(retryRelease);
                if (send(true, "播报开始 音源=" + current)) {
                    requested = true;
                    recovery.edit().putBoolean(PENDING_RELEASE, true).apply();
                }
            }
        });
    }

    void reset(final String reason) {
        if (worker == null && !requested) return;
        post(new Runnable() {
            @Override public void run() {
                if (!speaking && !requested) return;
                worker.removeCallbacks(timeout);
                speaking = false;
                release(reason);
            }
        });
    }

    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            speaking = false;
            release("播报超时");
        }
    };

    private void release(String reason) {
        worker.removeCallbacks(retryRelease);
        retries = 0;
        if (requested) tryRelease(reason);
        else log(reason + " 无待复位请求");
    }

    private final Runnable retryRelease = new Runnable() {
        @Override public void run() {
            tryRelease("重试复位" + retries);
        }
    };

    private void tryRelease(String reason) {
        if (send(false, reason)) {
            requested = false;
            recovery.edit().remove(PENDING_RELEASE).apply();
        } else if (retries < 3) {
            long delay = 500L << retries;
            retries++;
            worker.postDelayed(retryRelease, delay);
        }
    }

    private boolean send(boolean active, String reason) {
        try {
            boolean sent = HmiClient.setNaviTtsPlayState(active);
            log(reason + " 导航标志=" + active + " HMI=" + (sent ? "调用完成" : "不可用"));
            return sent;
        } catch (Exception failure) {
            log(reason + " 导航标志=" + active + " HMI调用异常=" + failure.getClass().getSimpleName());
            return false;
        }
    }

    void onVolume(int type, int value) {
        if (type != 1 && type != 10) return;
        int max = type == 10 ? 11 : 40;
        String level = value < 0 || value > max ? "超范围" : String.valueOf(type == 10 ? value + 1 : value);
        log("原车回调 type=" + type + " " + (type == 10 ? "导航" : "系统和语音")
                + " 原始值=" + value + " 显示档位=" + level + " 高德播报中=" + speaking
                + " 联动=" + enabled + " 已发导航请求=" + requested);
    }

    private void log(String message) {
        FlightLog.get(context).log("NAV_VOLUME", message);
    }
}
