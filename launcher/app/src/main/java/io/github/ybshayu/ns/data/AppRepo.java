package io.github.ybshayu.ns.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 应用仓库：PackageManager 动态查询 + 安装/卸载广播实时同步。
 *
 * 不硬编码应用清单，装了什么就显示什么；
 * 规范 §12 的 17 个应用只用来决定**排序与图标语义**，不是白名单。
 */
public final class AppRepo {

    /** 一个可启动的应用。 */
    public static final class Entry {
        public final String label;
        public final String pkg;
        public final String desc;     // 规范 §12 的描述；未收录的应用为 ""
        public final String iconPath; // 规范 §12 的线条图标；未收录为 null
        /** 应用页分类用：系统预装 = PackageManager 的 FLAG_SYSTEM（商店更新过仍是 true）。 */
        public final boolean system;

        Entry(String label, String pkg, String desc, String iconPath, boolean system) {
            this.label = label;
            this.pkg = pkg;
            this.desc = desc;
            this.iconPath = iconPath;
            this.system = system;
        }

        /** 是否是我们认识的核心应用（有规范 §12 的图标与描述）。 */
        public boolean known() {
            return iconPath != null;
        }
    }

    public interface Listener {
        void onAppsChanged();
    }

    /**
     * 图标缓存。车机 Dalvik 堆上限只有 384MB，一次把几十上百个应用图标
     * 全 loadIcon 出来在实车上有 OOM 和卡顿风险，所以：
     * 查询只拿清单，图标按需后台加载 + LRU 限量。
     * 容量必须大于应用总数——小于的话，加载完后面的会把前面的挤掉，
     * 而列表从头显示，前几个就永远是占位符（60 时就踩过这个坑）。
     */
    /**
     * P2：图标缓存按「字节」限容（原按 200 条计，图标大小不一，常驻可达 10~30MB）。
     * 8MB 足够覆盖 3GB 车机上全部应用的图标，同时在低内存时自动回收旧条目。
     */
    private static final int ICON_CACHE_BYTES = 8 * 1024 * 1024;
    private static final LruCache<String, Drawable> ICON_CACHE =
            new LruCache<String, Drawable>(ICON_CACHE_BYTES) {
                @Override
                protected int sizeOf(String key, Drawable value) {
                    if (value instanceof android.graphics.drawable.BitmapDrawable) {
                        android.graphics.Bitmap b =
                                ((android.graphics.drawable.BitmapDrawable) value).getBitmap();
                        if (b != null) return Math.max(1, b.getByteCount());
                    }
                    return 64 * 1024;   // 非位图图标（极少）按 64KB 估算
                }
            };

    /** P0-4/P2：内存紧张时丢弃图标缓存（下次使用会按需重新加载）。 */
    public static void trimMemory() {
        ICON_CACHE.evictAll();
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Entry> apps = new ArrayList<Entry>();
    private final List<Listener> listeners = new ArrayList<Listener>();
    private final Set<String> iconRequested = Collections.synchronizedSet(new HashSet<String>());
    private final ExecutorService iconPool = Executors.newSingleThreadExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "app-icon");
            t.setDaemon(true);
            return t;
        }
    });
    private boolean iconNotifyPending;
    private final Runnable iconNotify = new Runnable() {
        public void run() {
            iconNotifyPending = false;
            notifyChanged();
        }
    };
    private BroadcastReceiver pkgWatcher;
    private boolean started;

    public AppRepo(Context c) {
        ctx = c.getApplicationContext();
    }

    /* ---------- 生命周期 ---------- */

    public void start() {
        if (started) return;
        started = true;
        pkgWatcher = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String a = intent.getAction();
                if (Intent.ACTION_PACKAGE_ADDED.equals(a)
                        || Intent.ACTION_PACKAGE_REMOVED.equals(a)
                        || Intent.ACTION_PACKAGE_REPLACED.equals(a)) {
                    main.post(new Runnable() {
                        public void run() {
                            reload();
                            notifyChanged();
                        }
                    });
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addDataScheme("package");   // 不加这个收不到这三个广播
        try {
            ctx.registerReceiver(pkgWatcher, f);
        } catch (Throwable ignored) {
        }
        reload();
    }

    public void stop() {
        if (!started) return;
        started = false;
        try {
            if (pkgWatcher != null) ctx.unregisterReceiver(pkgWatcher);
        } catch (Throwable ignored) {
        }
        pkgWatcher = null;
        /* P1-14：Activity 每次重建都会新建 AppRepo，旧实例的图标线程必须回收。 */
        try {
            iconPool.shutdownNow();
        } catch (Throwable ignored) {
        }
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyChanged() {
        for (Listener l : new ArrayList<Listener>(listeners)) {
            try {
                l.onAppsChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    /* ---------- 查询 ---------- */

    public List<Entry> apps() {
        return apps;
    }

    /** 重新查询 PackageManager 并重建列表。 */
    public void reload() {
        List<Entry> out = new ArrayList<Entry>();
        try {
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            PackageManager pm = ctx.getPackageManager();
            List<ResolveInfo> ris = pm.queryIntentActivities(mainIntent, 0);
            for (ResolveInfo ri : ris) {
                String pkg = ri.activityInfo.packageName;
                if (pkg == null) continue;
                if (pkg.equals(ctx.getPackageName())) continue;   // 排除桌面自己
                String label = String.valueOf(ri.loadLabel(pm));
                Apps.App meta = Apps.byPkg(pkg);
                boolean sys = ri.activityInfo != null
                        && ri.activityInfo.applicationInfo != null
                        && (ri.activityInfo.applicationInfo.flags
                            & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
                Entry e = new Entry(
                        meta != null && meta.name.length() > 0 ? meta.name : label,
                        pkg,
                        meta != null ? meta.desc : "",
                        meta != null ? meta.icon : null,
                        sys);
                out.add(e);
            }
        } catch (Throwable ignored) {
        }

        sort(out);
        synchronized (apps) {
            apps.clear();
            apps.addAll(out);
        }
    }

    /** 规范 §12 的 17 个应用排在前面（按规范顺序），其余按名称排。 */
    private static void sort(List<Entry> list) {
        Collections.sort(list, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                int ia = Apps.orderOf(a.pkg);
                int ib = Apps.orderOf(b.pkg);
                if (ia >= 0 && ib >= 0) return ia - ib;
                if (ia >= 0) return -1;
                if (ib >= 0) return 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
    }

    /* ---------- 图标（按需 + 异步） ---------- */

    /**
     * 取应用图标。命中缓存直接返回；未命中返回 null 并在后台加载，
     * 加载完会防抖通知一次（攒够 250ms 再刷，避免 80 个图标刷 80 次界面）。
     */
    public Drawable iconOf(Entry e) {
        if (e == null || e.pkg == null) return null;
        Drawable d = ICON_CACHE.get(e.pkg);
        if (d != null) return d;
        requestIcon(e.pkg);
        return null;
    }

    private void requestIcon(final String pkg) {
        if (!iconRequested.add(pkg)) return;
        try {
            iconPool.execute(new Runnable() {
                public void run() {
                    Drawable d = null;
                    try {
                        PackageManager pm = ctx.getPackageManager();
                        Intent i = pm.getLaunchIntentForPackage(pkg);
                        if (i != null) {
                            ResolveInfo ri = pm.resolveActivity(i, 0);
                            if (ri != null) d = ri.loadIcon(pm);
                        }
                        if (d == null) d = pm.getApplicationIcon(pkg);
                    } catch (Throwable ignored) {
                    }
                    boolean loaded = d != null;
                    if (loaded) ICON_CACHE.put(pkg, d);
                    /* v1.9.30：加载结束后一定要从“请求中”集合移除。
                     * 原来成功时不移除，图标一旦被 LRU 淘汰，iconOf 再也不会重新请求，
                     * 该应用就会永久显示占位图。失败时不发通知，避免“失败→重建→再请求”
                     * 的无限循环；UI 侧还有有限次重试。 */
                    iconRequested.remove(pkg);
                    if (loaded) {
                        main.post(new Runnable() {
                            public void run() {
                                scheduleIconNotify();
                            }
                        });
                    }
                }
            });
        } catch (Throwable rejected) {
            iconRequested.remove(pkg);   // 线程池已回收（Activity 正在销毁）
        }
    }

    private void scheduleIconNotify() {
        if (iconNotifyPending) return;
        iconNotifyPending = true;
        main.postDelayed(iconNotify, 250);
    }

    /* ---------- 卸载 ---------- */

    /**
     * 静默卸载：先试 root（`su -c pm uninstall`），4 秒超时。
     * 返回 true 表示确实卸载成功；false 表示没 root 或失败，调用方应降级到系统卸载页。
     */
    public static boolean uninstallSilently(Context c, String pkg) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "pm uninstall " + pkg});
            // 必须排空输出流，否则子进程可能阻塞
            final java.io.InputStream is = p.getInputStream();
            final byte[] buf = new byte[512];
            Thread drain = new Thread(new Runnable() {
                public void run() {
                    try {
                        while (is.read(buf) >= 0) { /* 丢弃 */ }
                    } catch (Throwable ignored) {
                    }
                }
            }, "pm-drain");
            drain.setDaemon(true);
            drain.start();

            long deadline = SystemClock.uptimeMillis() + 4000;
            Integer exit = null;
            while (SystemClock.uptimeMillis() < deadline) {
                try {
                    exit = p.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
            if (exit == null) {
                p.destroy();
                return false;
            }
            return exit == 0 && isGone(c, pkg);
        } catch (Throwable t) {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    }

    /** 包是否真的没了（卸载成功的第二道确认）。 */
    public static boolean isGone(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 降级路径：拉起系统卸载确认页。 */
    public static void openSystemUninstaller(Context c, String pkg) {
        Intent it = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(it);
    }

    /** 启动应用；返回 false 表示没找到入口。 */
    public static boolean launch(Context c, String pkg) {
        try {
            Intent it = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null) return false;
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            c.startActivity(it);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 供 U 盘/壁纸等复用：判断某个文件是否在可移动存储上。 */
    public static boolean onRemovable(String path) {
        if (path == null) return false;
        if (path.startsWith("/sdcard/") || path.startsWith("/storage/emulated/")) return false;
        File f = new File(path);
        return f.exists();
    }
}
