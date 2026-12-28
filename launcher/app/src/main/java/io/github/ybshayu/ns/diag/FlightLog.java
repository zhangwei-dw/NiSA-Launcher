package io.github.ybshayu.ns.diag;

import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Environment;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;

/**
 * Built-in flight recorder (v2.3.0).
 *
 * Every data event the desktop receives is buffered in memory and flushed
 * to /sdcard/nisalog/log-<date>.txt every ~10 s + on every user mark, then
 * mirrored to a USB stick when one is mounted (tmp+rename, yank-safe).
 *
 * Flush uses open-append-close instead of a persistent stream: a transient
 * IOException can never wedge the logger (v2.3.0 phone testing showed a
 * persistent FileOutputStream dying silently ~100 ms after boot).
 * Falls back to the app-private external dir when shared storage refuses.
 */
public final class FlightLog {

    private static final String TAG = "FlightLog";
    private static final String DIR = "nisalog";
    private static final int PENDING_MAX = 3000;
    private static final long USB_POLL_MS = 10000;
    // v3.3.2: own flush timer. Flushing used to be driven by the UI's 1 s tick,
    // which stops the moment the launcher goes to background - so that whole
    // stretch of log (navigation, reversing, settings) was never written.
    private static final long AUTO_FLUSH_MS = 5000;
    // v3.5.4: main-thread heartbeat watchdog - if the UI thread stops
    // responding the fact lands in the log (per-60 s throttle) instead of
    // leaving a "车机卡了一下" mystery.
    private volatile long mainBeatAt = SystemClock.elapsedRealtime();
    private long lastWatchdogLogAt;

    private static FlightLog sInstance;

    private final SimpleDateFormat ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS");
    private final SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd");
    private final Deque<String> pending = new ArrayDeque<String>(PENDING_MAX);
    private final Object lock = new Object();
    private final Context ctx;

    // v2.5.0: all disk/USB I/O on a worker thread - the 10 s main-thread
    // backup used to freeze the UI for ~2 s on slow sticks.
    private final java.util.concurrent.ExecutorService io =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean closing;

    private long lastFlush;
    private long lastUsbBackup;
    private int markCount;
    private long startedAt;
    private boolean reportedFail;
    private String lastAmapIdentity;
    private volatile long amapGeneration;

    private FlightLog(Context c) {
        ctx = c.getApplicationContext();
        startedAt = SystemClock.elapsedRealtime();
        /* v2.1.8：原来这里写 "记录启动 v…"，但此刻 logEnabled 还是 false
         * （字段初始化在构造体之前），这句永远被 log() 丢掉。版本行改由
         * setLogEnabled(true) 负责写。 */
        /* v3.9.3：先恢复上次的开关状态，再启动定时器。
         * 原来每次重启都复位成 OFF，导致「上车测完、拔电、回来读日志」这条
         * 链路中间只要重启过一次，日志就是空的。 */
        try {
            if (ctx.getSharedPreferences("nisa_prefs", android.content.Context.MODE_PRIVATE)
                    .getBoolean(PREF_LOG_ON, false)) {
                logEnabled = true;
                mirrorEnabled = true;
                logSync("FLIGHT", "日志记录已恢复（上次开启，重启后自动继续）");
                logSync("FLIGHT", "版本 v" + ver());
                logSync("FLIGHT", "高德 " + amapFingerprint());
                logSync("FLIGHT", "设备 " + android.os.Build.MODEL
                        + " Android " + android.os.Build.VERSION.RELEASE
                        + "(" + android.os.Build.VERSION.SDK_INT + ")");
            }
        } catch (Throwable ignored) {
        }
        recordAmapEnvironment("NiSA进程启动");
        watchAmapPackages();
        startAutoFlush();
        cleanupOldLogs();
    }

    /** v3.5.4: keep 14 days of log-<date>.txt, drop older ones (both the
     *  primary dir now and any USB stick when it mounts). */
    private void cleanupOldLogs() {
        submit(new Runnable() {
            @Override
            public void run() {
                deleteOldLogs(new File(Environment.getExternalStorageDirectory(), DIR));
            }
        });
    }

    // v3.7.0: user-controlled logging (settings page switch). OFF stops every
    // write AND the USB mirror - for long-term use the head unit storage and
    // the stick must not grow forever.
    private static final String PREF_LOG_ON = "flightLogOn";
    private volatile boolean logEnabled = false;
    private volatile boolean mirrorEnabled = false;

    public boolean isLogEnabled() {
        return logEnabled;
    }

    /** OFF also stops the USB mirror; ON restores both. */
    public void setLogEnabled(boolean en) {
        // v3.9.2: order matters - the status line itself must survive the
        // switch (log() drops lines while OFF, so announce BEFORE turning OFF
        // and AFTER turning ON)
        if (en) {
            logEnabled = true;
            mirrorEnabled = true;
            logSync("FLIGHT", "日志记录已开启");
            /* v2.1.8：版本行必须写在这里。构造函数里那句 "记录启动 v…" 是在
             * logEnabled 还是 false 的时候写的，会被 log() 直接丢掉——
             * 所以 2026-10-28 那份日志从头到尾找不到版本号。 */
            logSync("FLIGHT", "版本 v" + ver());
            logSync("FLIGHT", "高德 " + amapFingerprint());
            logSync("FLIGHT", "设备 " + android.os.Build.MODEL
                    + " Android " + android.os.Build.VERSION.RELEASE
                    + "(" + android.os.Build.VERSION.SDK_INT + ")");
            recordAmapEnvironment("开启日志");
        } else {
            logSync("FLIGHT", "日志记录已关闭（U盘镜像同步停止）");
            logEnabled = false;
            mirrorEnabled = false;
        }
        /* v3.9.3：状态落盘，重启后由构造函数读回。 */
        try {
            ctx.getSharedPreferences("nisa_prefs", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_LOG_ON, en).apply();
        } catch (Throwable ignored) {
        }
    }

    /** v3.7.0: delete ALL log-*.txt today included, both dirs (settings button). */
    public void cleanNow() {
        submit(new Runnable() {
            @Override
            public void run() {
                deleteAllLogs(new File(Environment.getExternalStorageDirectory(), DIR));
                deleteAllLogs(new File(ctx.getFilesDir(), DIR));
            }
        });
    }

    private static void deleteAllLogs(File dir) {
        try {
            File[] fs = dir == null ? null : dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith("log-") && n.endsWith(".txt") && f.delete()) {
                    Log.i(TAG, "cleaned log " + n);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void deleteOldLogs(File dir) {
        try {
            File[] fs = dir == null ? null : dir.listFiles();
            if (fs == null) return;
            long cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000;
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyyMMdd");
            for (File f : fs) {
                String n = f.getName();
                if (!n.startsWith("log-") || !n.endsWith(".txt")) continue;
                try {
                    df.setLenient(false);
                    java.util.Date d = df.parse(n.substring(4, n.length() - 4));
                    if (d.getTime() < cutoff && f.delete()) {
                        Log.i(TAG, "deleted old log " + n);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** v3.3.2: periodic flush that does not depend on any Activity. */
    private void startAutoFlush() {
        try {
            java.util.concurrent.ScheduledExecutorService s =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            s.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    if (logEnabled) recordAmapEnvironment("定时核对");
                    pollUsb(true);
                }
            }, AUTO_FLUSH_MS, AUTO_FLUSH_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            // v3.5.4: main-thread watchdog - post a beat every 5 s, log when
            // the last beat is >8 s stale (the UI thread was wedged).
            // v3.5.6: when wedged, capture the main thread's stack from this
            // background thread (no main-thread cooperation needed) so the
            // log shows WHERE the UI thread is stuck - the 20260917 run
            // logged 6 hangs without saying what caused them.
            final android.os.Handler main =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            final Thread mainThread = android.os.Looper.getMainLooper().getThread();
            s.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    long now = SystemClock.elapsedRealtime();
                    long lag = now - mainBeatAt;
                    if (lag > 8000 && now - lastWatchdogLogAt > 60000) {
                        lastWatchdogLogAt = now;
                        StringBuilder sb = new StringBuilder("主线程 ")
                                .append(lag / 1000).append("s 未响应（疑似卡顿/ANR）栈:");
                        StackTraceElement[] st = mainThread.getStackTrace();
                        for (int i = 0; i < st.length && i < 20; i++) {
                            sb.append(" | ").append(st[i].toString());
                        }
                        log("WATCHDOG", sb.toString());
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            mainBeatAt = SystemClock.elapsedRealtime();
                        }
                    });
                }
            }, 5000, 5000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private String ver() {
        try {
            android.content.pm.PackageInfo pi =
                    ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            /* v2.1.8：带上 versionCode。之前只写 versionName，日志里分不清
             * 2.1.7 和 2.1.8 的包（versionCode 才是唯一可靠的判据）。 */
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "?";
        }
    }

    /* v3.9.3：高德环境指纹。
     *
     * 为什么必须有：2026-12 换上了「已导入巡航补丁」的改签名包，而日志里只记
     * NiSA 自己的版本，事后完全无法判断某份日志跑在哪个高德上。签名摘要能一眼
     * 区分原厂包和改签名包——两者行为不同（改签名包会额外发 60073）。
     *
     * 已知摘要（SHA-256 前 16 位）：
     *   b36c0b80cb2417e7  原厂 autonavi/minimap 签名
     *   a40da80a59d170ca  AOSP 平台测试签名（改包重签常用）
     */
    private static final String AMAP_PKG = "com.autonavi.amapauto";

    /** 跟随设置里的高德控制包（兼容改包名/共存版）；查询失败回退官方包名。 */
    private String amapPkg() {
        try {
            return new io.github.ybshayu.ns.data.Prefs(ctx).getAmapPkg();
        } catch (Throwable t) {
            return AMAP_PKG;
        }
    }

    private String amapFingerprint() {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(amapPkg(), android.content.pm.PackageManager.GET_SIGNATURES);
            StringBuilder sb = new StringBuilder();
            sb.append(pi.versionName).append(" (").append(pi.versionCode).append(')');
            String sig = signaturePrefix(pi);
            sb.append(" 签名=").append(sig);
            String known = knownSigner(sig);
            if (known != null) sb.append('(').append(known).append(')');
            /* 首次安装时间能区分「升级覆盖」和「卸载重装」：换签名必须卸载重装，
             * 所以首次安装时间很新就说明这个包是刚换过的。 */
            SimpleDateFormat installDate = new SimpleDateFormat("yyyyMMdd");
            sb.append(" 首装=").append(installDate.format(new Date(pi.firstInstallTime)));
            if (pi.lastUpdateTime != pi.firstInstallTime) {
                sb.append(" 更新=").append(installDate.format(new Date(pi.lastUpdateTime)));
            }
            sb.append(" 首装毫秒=").append(pi.firstInstallTime)
                    .append(" 更新毫秒=").append(pi.lastUpdateTime);
            return sb.toString();
        } catch (Throwable t) {
            /* 没装 / 查询失败都要落日志，否则「高德没装」和「日志没写」分不清 */
            return "未安装或查询失败(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static String signaturePrefix(android.content.pm.PackageInfo pi) {
        try {
            android.content.pm.Signature[] sigs = pi.signatures;
            if (sigs == null || sigs.length == 0) return "?";
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < d.length; i++) {
                sb.append(String.format("%02x", Integer.valueOf(d[i] & 0xff)));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String knownSigner(String prefix) {
        if (prefix == null) return null;
        if (prefix.equals("b36c0b80cb2417e7")) return "原厂签名";
        if (prefix.equals("a40da80a59d170ca")) return "平台测试签名/改包";
        return null;
    }

    public synchronized void recordAmapEnvironment(String reason) {
        String identity = amapFingerprint();
        if (identity.equals(lastAmapIdentity)) return;
        if (lastAmapIdentity != null) amapGeneration++;
        lastAmapIdentity = identity;
        if (logEnabled) log("AMAP_ENV", "高德身份变化(" + reason + ") 序号=" + amapGeneration + " " + identity);
    }

    public long amapGeneration() {
        return amapGeneration;
    }

    private void watchAmapPackages() {
        if (amapPkgWatcher != null) return;   // P1-12：避免重复注册（原匿名 receiver 永不反注册）
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        amapPkgWatcher = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getData() == null
                        || !amapPkg().equals(intent.getData().getSchemeSpecificPart())) return;
                if (logEnabled) log("AMAP_ENV", "安装事件 " + intent.getAction()
                        + " 覆盖安装=" + intent.getBooleanExtra(Intent.EXTRA_REPLACING, false));
                recordAmapEnvironment("安装事件");
            }
        };
        try {
            ctx.registerReceiver(amapPkgWatcher, filter);
        } catch (Throwable failure) {
            amapPkgWatcher = null;
            log("AMAP_ENV", "安装监听失败，使用定时核对 " + failure);
        }
    }

    private BroadcastReceiver amapPkgWatcher;

    public static synchronized FlightLog get(Context c) {
        if (sInstance == null) sInstance = new FlightLog(c);
        return sInstance;
    }

    public void log(String tag, String msg) {
        // v3.7.0: user switch - OFF stops queueing entirely (no file, no mirror)
        if (!logEnabled) return;
        enqueue(tag, msg);
    }

    private void enqueue(String tag, String msg) {
        synchronized (lock) {
            if (pending.size() >= PENDING_MAX) pending.pollFirst();
            pending.addLast("[" + ts.format(new Date()) + "][" + tag + "] " + msg);
        }
    }

    private void submit(final Runnable r) {
        try {
            io.execute(r);
        } catch (Throwable t) {
            // executor already shut down (activity recreated in the same
            // process) - fall back to an inline run so we never lose data
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /** User-visible bookmark: tap or long-press triggers this. */
    public void mark(String note) {
        markCount++;
        log("MARK", "===== 第" + markCount + "个标记: "
                + (note == null || note.length() == 0 ? "用户标记" : note)
                + " (运行" + ((SystemClock.elapsedRealtime() - startedAt) / 1000) + "s) =====");
        // flush + USB mirror off the main thread
        submit(new Runnable() {
            @Override
            public void run() {
                doFlush();
                doBackupToUsb(true);
            }
        });
    }

    /** Periodic call (every ~1 s tick) - self-throttled, runs on the worker. */
    public void pollUsb() {
        pollUsb(false);
    }

    private void pollUsb(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastFlush < 10000 && pending.size() < 200) return;
        submit(new Runnable() {
            @Override
            public void run() {
                doFlush();
                doBackupToUsb(false);
            }
        });
    }

    /**
     * v3.3.2: write + flush + mirror synchronously. Used where the process may
     * lose power right afterwards (ACC OFF), so an async flush would never run.
     *
     * <p>内部走 {@code log()}，所以受"日志开关"约束。需要"开关关着也要写"的场景
     * （网络诊断落盘）改用下面的 {@link #logForce}。
     */
    public void logSync(String tag, String msg) {
        log(tag, msg);
        try {
            doFlush();
            doBackupToUsb(true);
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.7.8：**无视日志开关**的落盘（只给用户主动触发的诊断用，例如网络诊断页的
     * "落盘到日志"）。理由：那个按钮是用户明确要求把结果带出来的动作，
     * 而日志开关的意图是"停掉后台噪音"，不该拦用户主动的操作。
     *
     * <p>P1-12：改为异步入队 + 后台线程落盘，避免 UI 线程上的同步 flush / U 盘镜像
     * 造成数秒阻塞（NetDiagOverlay 曾逐行调用，几十行就是几十次全量镜像）。
     */
    public void logForce(String tag, String msg) {
        enqueue(tag, msg);
        flushAsync();
    }

    /**
     * P0-6 / P1-12：异步落盘 + U 盘镜像（不阻塞调用线程）。
     * 用于广播回调 / 主线程场景；真正的"掉电前必须落盘"仍可用 {@link #logSync}。
     */
    public void flushAsync() {
        submit(new Runnable() {
            @Override
            public void run() {
                try {
                    doFlush();
                    doBackupToUsb(true);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** v3.3.2: the real versionName (the startup line used to hardcode one). */
    public String versionName() {
        return ver();
    }

    /**
     * v3.3.2: full stack trace into the log file. The car has no adb, so before
     * this a crash left nothing behind at all. Written straight to the file -
     * not through the pending queue, which the dying thread may still hold -
     * then mirrored before the process goes away.
     */
    public void crash(Thread thread, Throwable e) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('\n')
                .append("========== [CRASH] ==========\n")
                .append("[CRASH] v").append(ver()).append(" 运行 ")
                .append((SystemClock.elapsedRealtime() - startedAt) / 1000)
                .append("s 线程=").append(thread == null ? "?" : thread.getName())
                .append('\n')
                .append("[CRASH] ").append(String.valueOf(e)).append('\n');
        if (e != null) {
            java.io.StringWriter sw = new java.io.StringWriter();
            java.io.PrintWriter pw = new java.io.PrintWriter(sw);
            e.printStackTrace(pw);
            pw.flush();
            sb.append(sw.toString());
        }
        sb.append("========== [CRASH END] ==========\n");
        try {
            byte[] bytes = sb.toString().getBytes("UTF-8");
            File f = resolveFile();
            if (f != null) {
                FileOutputStream out = new FileOutputStream(f, true);
                out.write(bytes);
                out.flush();
                out.close();
            }
        } catch (Throwable ignored) {
        }
        try {
            doBackupToUsb(true);
        } catch (Throwable ignored) {
        }
    }

    /** Synchronous flush (used by close()). */
    public void flush() {
        doFlush();
    }

    private void doFlush() {
        lastFlush = SystemClock.elapsedRealtime();
        String[] lines;
        synchronized (lock) {
            if (pending.isEmpty()) return;
            lines = pending.toArray(new String[pending.size()]);
            pending.clear();
        }
        File f = resolveFile();
        if (f == null) {
            synchronized (lock) {
                for (int i = lines.length - 1; i >= 0; i--) {
                    if (pending.size() >= PENDING_MAX) break;
                    pending.addFirst(lines[i]);
                }
            }
            return;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, true);
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();
            reportedFail = false;
        } catch (Throwable t) {
            if (!reportedFail) {
                Log.e(TAG, "flush failed: " + t);
                reportedFail = true;
            }
            synchronized (lock) {
                for (int i = lines.length - 1; i >= 0; i--) {
                    if (pending.size() >= PENDING_MAX) break;
                    pending.addFirst(lines[i]);
                }
            }
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private File resolveFile() {
        String fileName;
        synchronized (day) {
            fileName = "log-" + day.format(new Date()) + ".txt";
        }
        // primary: shared external (the car writes here, CarProbe-proven)
        try {
            File base = new File(Environment.getExternalStorageDirectory(), DIR);
            if (!base.exists()) base.mkdirs();
            File f = new File(base, fileName);
            if (base.canWrite() || f.canWrite()) return f;
            if (!f.exists()) {
                try {
                    if (f.createNewFile()) return f;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        // fallback: app-private external dir (always writable, no permission)
        try {
            File base = ctx.getExternalFilesDir(null);
            if (base == null) base = ctx.getFilesDir();
            if (!base.exists()) base.mkdirs();
            return new File(base, fileName);
        } catch (Throwable t) {
            return null;
        }
    }

    private String lastUsbPath;
    private long lastUsbFailAt;

    /** tmp+rename copy so yanking the stick mid-write can't corrupt it. */
    private void doBackupToUsb(boolean force) {
        if (!mirrorEnabled) return;   // v3.7.0: logging OFF also stops the mirror
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastUsbBackup < USB_POLL_MS) return;
        lastUsbBackup = now;
        final File src = resolveFile();
        if (src == null || !src.exists()) return;
        try {
            final File usb = findUsbDir();
            if (usb == null) {
                if (lastUsbPath != null) {
                    log("USB", "U 盘已移除 (原挂载 " + lastUsbPath + ")");
                    lastUsbPath = null;
                }
                return;
            }
            if (!usb.getPath().equals(lastUsbPath)) {
                lastUsbPath = usb.getPath();
                log("USB", "U 盘挂载 " + lastUsbPath + " · 日志将镜像到其 "
                        + DIR + " 目录");
                // v3.5.4: prune pre-14-day logs on the stick as well
                final File usbDir = usb;
                submit(new Runnable() {
                    @Override
                    public void run() {
                        deleteOldLogs(usbDir);
                    }
                });
            }
            // v3.9.1: the copy+rename of a growing multi-hundred-KB log onto
            // slow U-disk flash used to run on the CALLER's thread - the
            // 20260920 log caught it wedging the main thread for 10 s from
            // KeepAliveService.onCreate's logSync. The whole mirror now runs
            // on the log worker; callers only pay the local doFlush.
            submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        File tmp = new File(usb, src.getName() + ".tmp");
                        copyTo(src, tmp);
                        File dst = new File(usb, src.getName());
                        if (dst.exists()) dst.delete();
                        tmp.renameTo(dst);
                    } catch (Throwable t) {
                        long now2 = SystemClock.elapsedRealtime();
                        if (now2 - lastUsbFailAt > 60000) {
                            lastUsbFailAt = now2;
                            log("USB", "镜像失败: " + t);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            long now2 = SystemClock.elapsedRealtime();
            if (now2 - lastUsbFailAt > 60000) {
                lastUsbFailAt = now2;
                log("USB", "镜像失败: " + t);
            }
        }
    }

    private static File findUsbDir() {
        String[] roots = {"/storage", "/mnt"};
        for (String r : roots) {
            File dir = new File(r);
            File[] subs = dir.listFiles();
            if (subs == null) continue;
            for (File s : subs) {
                String n = s.getName().toLowerCase();
                if (n.contains("sdcard") || n.contains("emulated")
                        || n.contains("legacy") || n.contains("secure")
                        || n.contains("obb") || n.contains("asec")
                        || n.contains("shell") || n.contains("self")) continue;
                if (s.isDirectory() && s.canWrite()) {
                    File out = new File(s, DIR);
                    if (!out.exists() && !out.mkdirs()) continue;
                    if (out.canWrite()) return out;
                }
            }
        }
        return null;
    }

    private static void copyTo(File src, File dst) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
        out.close();
        in.close();
    }

    public void close() {
        log("FLIGHT", "========== 记录结束, 共" + markCount + "个标记 ==========");
        doFlush();
        doBackupToUsb(true);
        // NOTE: do NOT shut the executor down - a recreated activity in the
        // same process reuses this singleton and submit() falls back inline.
    }

    public int markCount() {
        return markCount;
    }
}
