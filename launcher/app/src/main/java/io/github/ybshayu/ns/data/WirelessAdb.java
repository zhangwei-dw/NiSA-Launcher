package io.github.ybshayu.ns.data;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Collections;
import java.util.Enumeration;

/**
 * 无线 ADB（ADB over TCP/IP，端口 5555）开关 + 本机局域网 IP 查询。
 *
 * <p>车机没有 USB 调试线可用，装机后要靠无线 ADB 连 adb。Android 9 上开启 ADB over TCP
 * 唯一可行的入口是 root 改系统属性并重启 adbd：
 * <pre>
 *   setprop service.adb.tcp.port 5555
 *   setprop persist.adb.tcp.port 5555
 *   stop adbd; start adbd
 * </pre>
 * 关闭时把两个属性清空再重启 adbd。普通应用没有权限写这些属性，所以全部命令走
 * {@code su -c}（与 {@link AppRepo} 的 pm disable / uninstall 同一条 root 通道）；
 * 无 root 时明确返回失败原因，由调用方提示，绝不假装成功。
 *
 * <p>成功判据不只看退出码（车机上 su 的退出码不可靠）：开启后轮询探测
 * {@code 127.0.0.1:5555} 是否真的在监听；关闭后轮询探测端口是否已关闭。
 * 同时提供 {@link #ipv4(Context)} 给左下角胶囊与设置页显示连接地址。
 */
public final class WirelessAdb {

    /** 无线 ADB 默认端口（与 {@code adb tcpip 5555} 一致）。 */
    public static final int PORT = 5555;

    public interface Callback {
        /**
         * 在主线程回调。
         *
         * @param ok      是否成功
         * @param enabled 目标状态（true = 开启，false = 关闭）
         * @param detail  失败原因；成功时开启为当前 ip:port（可能为 null，表示未连网），关闭为 ""
         */
        void onDone(boolean ok, boolean enabled, String detail);
    }

    private static final long IP_CACHE_MS = 2000L;
    private static final String PROP_SERVICE = "service.adb.tcp.port";
    private static final String PROP_PERSIST = "persist.adb.tcp.port";

    private static volatile String sIpCache;
    private static volatile long sIpCacheAt;

    private WirelessAdb() {
    }

    /* ==================== 本机 IP ==================== */

    /** 当前局域网 IPv4（优先 wlan / 热点 / 有线口），没有网络返回 null。带 2 秒缓存。 */
    public static String ipv4(Context c) {
        long now = SystemClock.uptimeMillis();
        if (sIpCacheAt != 0L && now - sIpCacheAt < IP_CACHE_MS) return sIpCache;
        String ip = resolveIpv4(c);
        sIpCache = ip;
        sIpCacheAt = now;
        return ip;
    }

    /** 无线 ADB 连接地址 {@code ip:5555}；没有网络返回 null。 */
    public static String endpoint(Context c) {
        String ip = ipv4(c);
        return ip == null ? null : (ip + ":" + PORT);
    }

    /** 主动让 IP 缓存失效（Wi-Fi 连着变化后由调用方立刻重查）。 */
    public static void invalidateIpCache() {
        sIpCache = null;
        sIpCacheAt = 0L;
    }

    private static String resolveIpv4(Context c) {
        /* 1) 遍历网卡：wlan0 优先（连手机热点 / 路由器的地址），其次热点 ap0/softap、有线 eth0。 */
        String best = null;
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                for (NetworkInterface ni : Collections.list(nis)) {
                    if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                    String name = ni.getName() == null ? "" : ni.getName().toLowerCase();
                    int score = 10;
                    if (name.startsWith("wlan")) score = 100;
                    else if (name.startsWith("ap") || name.contains("softap")
                            || name.startsWith("swlan")) score = 90;
                    else if (name.startsWith("eth")) score = 80;
                    else if (name.startsWith("rmnet") || name.startsWith("ccmni")
                            || name.startsWith("ppp")) score = 20;
                    for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                        if (!(a instanceof Inet4Address)) continue;
                        if (a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                        String ip = a.getHostAddress();
                        if (ip == null || ip.length() == 0) continue;
                        if (score > bestScore) {
                            best = ip;
                            bestScore = score;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (best != null) return best;

        /* 2) 兜底：WifiManager 的当前连接信息（部分固件 getNetworkInterfaces 受限）。 */
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
            int raw = wi == null ? 0 : wi.getIpAddress();
            if (raw != 0) {
                return (raw & 0xff) + "." + ((raw >> 8) & 0xff) + "."
                        + ((raw >> 16) & 0xff) + "." + ((raw >> 24) & 0xff);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* ==================== 开关 ==================== */

    /**
     * 异步开启 / 关闭无线 ADB。耗时操作（su、重启 adbd、端口探测）都在后台线程，
     * 结果回调到主线程。成功后才由调用方写 {@link Prefs#setAdbWifi(boolean)}。
     */
    public static void setEnabled(Context ctx, final boolean enable, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            public void run() {
                final Result r = apply(app, enable);
                final String ep = enable ? endpoint(app) : "";
                Handler h = new Handler(Looper.getMainLooper());
                h.post(new Runnable() {
                    public void run() {
                        if (cb != null) cb.onDone(r.ok, enable, r.ok ? ep : r.detail);
                    }
                });
            }
        }, "adb-wifi-toggle");
        t.setDaemon(true);
        t.start();
    }

    /** 开机恢复：用户上次开启过无线 ADB 时在后台重新应用（BootReceiver 调用，不阻塞广播）。 */
    public static void reapplyOnBoot(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        boolean want;
        try {
            want = new Prefs(app).getAdbWifi();
        } catch (Throwable t) {
            return;
        }
        if (!want) return;
        Thread t = new Thread(new Runnable() {
            public void run() {
                Result r = apply(app, true);
                try {
                    io.github.ybshayu.ns.diag.FlightLog fl =
                            io.github.ybshayu.ns.diag.FlightLog.get(app);
                    fl.log("ADB", "开机恢复无线 ADB：" + (r.ok ? "成功 " + endpoint(app)
                            : "失败 " + r.detail));
                    fl.flushAsync();
                } catch (Throwable ignored) {
                }
            }
        }, "adb-wifi-boot");
        t.setDaemon(true);
        t.start();
    }

    private static final class Result {
        boolean ok;
        String detail;
    }

    private static Result apply(Context c, boolean enable) {
        Result r = new Result();
        /* 无 root 先拦住，给出明确原因（避免 su 弹窗/超时拖 6 秒）。 */
        ShellResult id = su("id", 2500);
        if (id.error != null || id.out == null || !id.out.contains("uid=0")) {
            r.ok = false;
            r.detail = "需要 root 权限（su 不可用）";
            return r;
        }

        String cmd;
        if (enable) {
            cmd = "setprop " + PROP_SERVICE + " " + PORT
                    + "; setprop " + PROP_PERSIST + " " + PORT
                    + "; stop adbd; start adbd";
        } else {
            cmd = "setprop " + PROP_SERVICE + " \"\""
                    + "; setprop " + PROP_PERSIST + " \"\""
                    + "; stop adbd; start adbd";
        }
        ShellResult sr = su(cmd, 6000);
        if (sr.error != null) {
            r.ok = false;
            r.detail = sr.error;
            return r;
        }

        /* 以端口真实监听状态为准：adbd 重启需要一点时间，轮询约 2.5 秒。 */
        boolean listening = isListening();
        for (int i = 0; i < 12; i++) {
            if (listening == enable) break;
            sleep(200);
            listening = isListening();
        }
        if (listening == enable) {
            r.ok = true;
            r.detail = "";
        } else if (enable) {
            ShellResult prop = su("getprop " + PROP_SERVICE, 2000);
            String val = prop.out == null ? "" : prop.out.trim();
            r.ok = false;
            r.detail = val.length() > 0 && !"0".equals(val)
                    ? "属性已设为 " + val + "，但 5555 端口未监听（adbd 未重启，可能被系统限制）"
                    : "5555 端口未监听（adbd 未能开启 TCP 模式）";
        } else {
            r.ok = false;
            r.detail = "5555 端口仍在监听（关闭失败）";
        }
        return r;
    }

    /** 探测本机 5555 端口是否在监听（adbd 开启 TCP 后会监听该端口）。 */
    public static boolean isListening() {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 250);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /* ==================== su 执行 ==================== */

    private static final class ShellResult {
        String out = "";
        String error;
    }

    /**
     * 执行 {@code su -c cmd}，最多等待 timeoutMs。stdout / stderr 各用一条守护线程排空，
     * 防止子进程阻塞；退出码不作为成功判据（车机上 su 退出码不可靠）。
     */
    private static ShellResult su(String cmd, long timeoutMs) {
        ShellResult r = new ShellResult();
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        } catch (Throwable t) {
            r.error = "su 不可用";
            return r;
        }
        final Process proc = p;
        final String[] out = {""};
        final String[] err = {""};
        Thread to = drain(proc.getInputStream(), out, "su-out");
        Thread te = drain(proc.getErrorStream(), err, "su-err");
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        boolean exited = false;
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                proc.exitValue();
                exited = true;
                break;
            } catch (IllegalThreadStateException running) {
                sleep(60);
            }
        }
        if (!exited) {
            try {
                proc.destroy();
            } catch (Throwable ignored) {
            }
            r.error = "su 执行超时（可能未授权 root）";
            return r;
        }
        try {
            to.join(150);
            te.join(150);
        } catch (InterruptedException ignored) {
        }
        r.out = out[0] == null ? "" : out[0];
        return r;
    }

    private static Thread drain(final InputStream is, final String[] holder, String name) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                if (is == null) return;
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[512];
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        if (bos.size() < 4096) bos.write(buf, 0, n);
                    }
                    holder[0] = new String(bos.toByteArray(), "UTF-8");
                } catch (Throwable ignored) {
                } finally {
                    try {
                        is.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
