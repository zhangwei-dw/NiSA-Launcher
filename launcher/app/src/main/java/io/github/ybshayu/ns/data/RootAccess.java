package io.github.ybshayu.ns.data;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;

/**
 * Root 权限检测 / 获取（v2.0.2）。
 *
 * <p>「检测」和「获取」走同一条通道：执行 {@code su -c id}。
 * <ul>
 *   <li>设备根本没有 su 二进制 → {@link #STATE_NONE}（未 root）；</li>
 *   <li>有 su 但尚未授权 → su 管理程序（Magisk / SuperSU 等）会弹授权窗，用户点允许后
 *       命令返回 {@code uid=0} → {@link #STATE_GRANTED}，这一步即「获取 root」；</li>
 *   <li>用户拒绝 / 超时 / 被系统策略拦截 → {@link #STATE_DENIED}（可再次点击重新申请）。</li>
 * </ul>
 *
 * <p>和 {@code WirelessAdb} / {@code AppRepo} 一样不信任 su 的退出码：只认 stdout 里的
 * {@code uid=0}。探测可能弹出授权窗、耗时数秒，因此只在后台线程执行，结果回调到主线程；
 * 最近一次结果缓存在 {@link #last()}，供设置页回显而不重复触发 su。
 */
public final class RootAccess {

    /** 还没检测过。 */
    public static final int STATE_UNKNOWN = 0;
    /** 已获取 root（su 返回 uid=0）。 */
    public static final int STATE_GRANTED = 1;
    /** 有 su 但未授权 / 被拒绝 / 超时。 */
    public static final int STATE_DENIED = 2;
    /** 系统中没有 su（设备未 root）。 */
    public static final int STATE_NONE = 3;

    /** 检测结果。 */
    public static final class Result {
        public final int state;
        /** 给副标 / toast 用的简短说明（已含原因，不再拼前缀）。 */
        public final String detail;

        Result(int state, String detail) {
            this.state = state;
            this.detail = detail == null ? "" : detail;
        }

        public boolean granted() {
            return state == STATE_GRANTED;
        }

        /** 一句话状态（无前缀，可直接显示）。 */
        public String label() {
            switch (state) {
                case STATE_GRANTED:
                    return "已获取 root · " + detail;
                case STATE_DENIED:
                    return "未授权 · " + detail;
                case STATE_NONE:
                    return "未检测到 su · " + detail;
                default:
                    return "未检测";
            }
        }
    }

    public interface Callback {
        /** 在主线程回调。 */
        void onDone(Result r);
    }

    /** 常见 su 安装路径（仅用于区分「没 root」与「有 su 但没授权」）。 */
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/system/sbin/su", "/sbin/su",
            "/su/bin/su", "/magisk/.core/bin/su", "/data/adb/magisk/su",
            "/system/bin/failsafe/su", "/system/xbin/daemonsu",
    };

    private static volatile Result sLast;

    private RootAccess() {
    }

    /** 最近一次检测结果；从未检测过返回 null。 */
    public static Result last() {
        return sLast;
    }

    /** 设置页只做回显 / 缓存用：外部把已知结果写回来（例如启动时没有跑过 su）。 */
    public static void remember(Result r) {
        if (r != null) sLast = r;
    }

    /** 系统中是否存在 su 文件（不执行，不触发授权）。 */
    public static boolean suBinaryExists() {
        try {
            for (int i = 0; i < SU_PATHS.length; i++) {
                if (new File(SU_PATHS[i]).exists()) return true;
            }
        } catch (Throwable ignored) {
        }
        String path = System.getenv("PATH");
        if (path != null) {
            try {
                String[] dirs = path.split(":");
                for (int i = 0; i < dirs.length; i++) {
                    if (dirs[i] == null || dirs[i].length() == 0) continue;
                    if (new File(dirs[i], "su").exists()) return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String suPath() {
        for (int i = 0; i < SU_PATHS.length; i++) {
            try {
                if (new File(SU_PATHS[i]).exists()) return SU_PATHS[i];
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 同步检测并申请授权（可能弹出 root 授权窗，最长等 12 秒）。<b>请勿在主线程调用</b>。
     */
    public static Result probe() {
        Exec e = exec("id", 12000L);
        Result r;
        if (e.ioError) {
            r = suBinaryExists()
                    ? new Result(STATE_DENIED, "su 无法启动（可能被系统策略拦截）")
                    : new Result(STATE_NONE, "设备未 root");
        } else if (e.timedOut) {
            r = new Result(STATE_DENIED, "su 无响应（未授权或超时）");
        } else if (e.out != null && e.out.contains("uid=0")) {
            String p = suPath();
            r = new Result(STATE_GRANTED, p == null ? "uid=0" : "uid=0 · " + p);
        } else {
            String hint = firstLine(e.err != null && e.err.length() > 0 ? e.err : e.out);
            r = hint.length() > 0
                    ? new Result(STATE_DENIED, hint)
                    : new Result(STATE_DENIED, "su 未返回 root 身份（授权被拒绝）");
        }
        sLast = r;
        return r;
    }

    /** 异步检测 / 申请 root：后台线程执行 su，结果回主线程。 */
    public static void request(final Callback cb) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                final Result r = probe();
                if (cb != null) {
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        public void run() {
                            cb.onDone(r);
                        }
                    });
                }
            }
        }, "root-probe");
        t.setDaemon(true);
        t.start();
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int nl = s.indexOf('\n');
        String line = (nl >= 0 ? s.substring(0, nl) : s).trim();
        if (line.length() > 60) line = line.substring(0, 60) + "…";
        return line;
    }

    /* ==================== su 执行 ==================== */

    /** 一次 root 命令的执行结果。 */
    public static final class Exec {
        /** 连 su 都启动不了（无 su 或策略阻止 fork）。 */
        public boolean ioError;
        /** 超过 timeoutMs 未退出（已 kill）。 */
        public boolean timedOut;
        public String out = "";
        public String err = "";
    }

    /**
     * 执行 {@code su -c cmd}，最多等待 timeoutMs；stdout / stderr 各用守护线程排空防阻塞。
     * 退出码不作为判据（车机上 su 退出码不可靠），调用方自行检查 out 或系统状态。
     */
    public static Exec exec(String cmd, long timeoutMs) {
        Exec r = new Exec();
        Process p;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        } catch (Throwable t) {
            r.ioError = true;
            return r;
        }
        final String[] out = {""};
        final String[] err = {""};
        Thread to = drain(p.getInputStream(), out, "su-out");
        Thread te = drain(p.getErrorStream(), err, "su-err");
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        boolean exited = false;
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                p.exitValue();
                exited = true;
                break;
            } catch (IllegalThreadStateException running) {
                sleep(60L);
            }
        }
        if (!exited) {
            r.timedOut = true;
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
        try {
            to.join(150L);
            te.join(150L);
        } catch (InterruptedException ignored) {
        }
        r.out = out[0] == null ? "" : out[0];
        r.err = err[0] == null ? "" : err[0];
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

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
