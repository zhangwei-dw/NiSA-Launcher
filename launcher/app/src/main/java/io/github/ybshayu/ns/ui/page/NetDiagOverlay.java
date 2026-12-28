package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WeatherProvider;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;

/**
 * 网络诊断浮层（v1.6.1）。
 *
 * <p>为什么需要它：NTDA3这台车机的 TCU 是**定向流量**——只有白名单里的应用能上网
 * （已知高德地图、百度地图、车机自带天气能通，其它未知）。天气功能靠桌面自己发 HTTP，
 * 所以必须先搞清楚车机的拦截是**按应用**还是**按域名**：
 * <ul>
 *   <li>按域名拦 → 高德地图能通说明 {@code *.amap.com} 在白名单里，天气链路可能本来就能用；</li>
 *   <li>按应用拦 → 桌面的包名不在名单里，TCU 这条路发不出任何包，只能走 WiFi/热点。</li>
 * </ul>
 *
 * <p>诊断按"分层"来，每层单独给结论，这样一眼能看出断在哪：
 * 活动网络 → 本机 IP → DNS → TCP 443 → HTTP 各端点。
 * 结果同时写进飞行日志（日志开着的话），方便把车机日志拿回来。
 */
public class NetDiagOverlay extends FrameLayout {

    public interface Listener {
        void onClose();
        void onToast(String msg);
    }

    private static final int OK = 0, BAD = 1, INFO = 2;

    private static final int CONNECT_TIMEOUT = 5000;
    private static final int READ_TIMEOUT = 6000;
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 4.4.3; NisaLauncher) AppleWebKit/537.36";

    private final LinearLayout lines;
    private final ScrollView scroll;
    /** 本轮诊断的所有行（"落盘到日志"时整体写进飞行日志）。 */
    private final java.util.ArrayList<String> recorded = new java.util.ArrayList<String>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private final FlightLog log;
    private Listener listener;
    private volatile boolean stopped;

    public NetDiagOverlay(Context c, final Listener l) {
        super(c);
        ctx = c.getApplicationContext();
        log = FlightLog.get(ctx);
        listener = l;

        setBackgroundColor(0xF2080B12);
        setPadding(30, 30, 30, 30 + Page.DOCK_SPACE);
        setClickable(true);

        LinearLayout col = Ui.col(c);
        addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "网络诊断", 20, Palette.TX, true));
        TextView hint = Ui.text(c, "车机是定向流量，这页用来看哪一层被拦", 11, Palette.TX, false);
        hint.setAlpha(0.45f);
        head.addView(hint, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));

        TextView again = Ui.text(c, "重新诊断", 14, Palette.TX, true);
        again.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        again.setPadding(20, 10, 20, 10);
        again.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                lines.removeAllViews();
                start();
            }
        });
        head.addView(again);

        /* 诊断结果除了上屏，还会写进飞行日志（NET 标签）。
         * 这里加一个"落盘"按钮：mark() 会立刻 flush + 镜像 U 盘，
         * 用户拔 U 盘就能把结果带走，不用拍照。 */
        TextView save = Ui.text(c, "落盘到日志", 14, Palette.TX, false);
        save.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        save.setPadding(18, 10, 18, 10);
        save.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                /* P1-12：原实现逐行 logForce，每行都触发一次 flush + U 盘全量镜像
                 * （几十行 = 几十次数秒级同步 I/O）。合并成一条，只落盘一次。 */
                StringBuilder sb = new StringBuilder();
                sb.append("==== 诊断结果落盘（下面是最近一次诊断的全部行）====\n");
                for (int i = 0; i < recorded.size(); i++) {
                    sb.append(recorded.get(i));
                    if (i + 1 < recorded.size()) sb.append('\n');
                }
                log.logForce("NET", sb.toString());
                log.mark("网络诊断结果已要求带出（U 盘 /sdcard/nisalog/）");
                if (listener != null) listener.onToast("已写入飞行日志，U 盘 /sdcard/nisalog/");
            }
        });
        head.addView(save, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));

        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                stopped = true;
                if (l != null) l.onClose();
            }
        });
        head.addView(close, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* v2.9.15：天气定位诊断入口。天气城市显示深圳/石家庄这类"跨省"问题时，
         * 点一下这里立刻重跑定位（主动 GPS/网络最多等 16s）并打印定位源，
         * 不用重启车机、也不用等 30 分钟轮询。 */
        LinearLayout weatherBar = Ui.row(c);
        weatherBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView weatherBtn = Ui.text(c, "重测天气定位", 14, Palette.TX, true);
        weatherBtn.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        weatherBtn.setPadding(20, 8, 20, 8);
        weatherBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                recheckWeather();
            }
        });
        weatherBar.addView(weatherBtn);
        TextView weatherHint = Ui.text(c, "定位显示跨省（深圳/石家庄）时点这里看定位源", 11, Palette.TX, false);
        weatherHint.setAlpha(0.45f);
        weatherBar.addView(weatherHint, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        weatherBar.addView(Ui.spacer(c));
        col.addView(weatherBar, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 0, 0));

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        lines = Ui.col(c);
        scroll.addView(lines, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(scroll, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        start();
    }

    /* ================= 跑诊断 ================= */

    private void start() {
        stopped = false;
        recorded.clear();
        new Thread(new Runnable() {
            public void run() {
                try {
                    run2();
                } catch (Throwable t) {
                    line("诊断中断：" + t, BAD);
                }
            }
        }, "netdiag").start();
    }

    private void run2() {
        line("—— 网络诊断 " + new java.text.SimpleDateFormat("MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date()) + " ——", INFO);

        /* 1. 系统认为有没有网 */
        NetworkInfo ni = null;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            ni = cm.getActiveNetworkInfo();
        } catch (Throwable t) {
            line("读网络状态失败：" + t, BAD);
        }
        if (ni == null) {
            line("活动网络：无（系统层就没连上）", BAD);
        } else {
            line("活动网络：" + ni.getTypeName() + " / " + ni.getState()
                    + (ni.getExtraInfo() != null ? " / " + ni.getExtraInfo() : ""),
                    ni.isConnected() ? OK : BAD);
        }
        line("本机 IP：" + localIp(), INFO);

        /* 2. DNS */
        String amapIp = null;
        try {
            InetAddress a = InetAddress.getByName("www.amap.com");
            amapIp = a.getHostAddress();
            line("DNS www.amap.com → " + amapIp, OK);
        } catch (Throwable t) {
            line("DNS www.amap.com 失败：" + t.getClass().getSimpleName(), BAD);
        }
        try {
            InetAddress a = InetAddress.getByName("www.baidu.com");
            line("DNS www.baidu.com → " + a.getHostAddress(), OK);
        } catch (Throwable t) {
            line("DNS www.baidu.com 失败：" + t.getClass().getSimpleName(), BAD);
        }

        /* 3. TCP 直连（把 DNS/TCP 和 HTTP 分开，才知道是不是只挡应用层） */
        tcp("www.amap.com", 443);
        tcp("www.amap.com", 80);
        tcp("ip-api.com", 80);

        /* 4. HTTP 各端点 —— 天气链路要用到的全测一遍 */
        http("高德天气", "https://www.amap.com/service/weather?adcode=420100", 70);
        http("高德逆地理", "https://www.amap.com/service/regeo?longitude=114.31&latitude=30.59", 70);
        http("高德官方 restapi", "https://restapi.amap.com/v3/ip?key=probe", 70);
        http("IP 定位 ip-api", "http://ip-api.com/json/", 70);
        http("对照组 百度", "http://www.baidu.com", 50);

        /* 5. 天气定位诊断：直接回答"为什么显示深圳/石家庄而不是唐山"。 */
        weatherDiag();

        line("—— 诊断结束 ——", INFO);
        line("把这一页拍照或抄下来即可判断拦截层级与定位来源", INFO);
    }

    /** v2.9.15：输出天气定位的权限 / 开关 / 定位源 / 上次真实定位诊断。 */
    private void weatherDiag() {
        line("—— 天气定位诊断 ——", INFO);
        String status = WeatherProvider.diagStatus();
        line("定位条件：" + (status == null || status.length() == 0
                ? "尚未定位（等一次天气刷新）" : status), INFO);
        String result = WeatherProvider.diagResult();
        line("上次定位结果：" + (result == null || result.length() == 0
                ? "尚未完成" : result), INFO);

        DataHub hub = DataHub.get(ctx);
        String city = hub.weather.city;
        String src = hub.weather.source + (hub.weather.cached ? "（缓存）" : "");
        String age = "";
        if (hub.weather.fetchedAtMs > 0) {
            age = " · " + (System.currentTimeMillis() - hub.weather.fetchedAtMs) / 60000 + " 分钟前";
        }
        line("当前天气：" + (city == null || city.length() == 0 ? "无" : city)
                + "（定位源：" + (src == null || src.length() == 0 ? "未知" : src)
                + "）" + age, INFO);

        Prefs p = hub.prefs();
        String lastFix = p == null ? "" : p.getWeatherLastFix();
        line("上次真实定位缓存：" + summarizeLastFix(lastFix), INFO);

        /* 给出可执行的结论，而不是让用户自己猜。 */
        String advice = weatherAdvice(status, result, src);
        if (advice != null) line(advice, BAD);
    }

    /** "lon,lat,wallTimeMs,src" → 一行人话摘要。 */
    private String summarizeLastFix(String s) {
        if (s == null || s.length() == 0) return "无（还没成功定位过）";
        try {
            String[] p = s.split(",");
            if (p.length < 4) return "格式异常";
            double lon = Double.parseDouble(p[0]);
            double lat = Double.parseDouble(p[1]);
            long at = Long.parseLong(p[2]);
            long hours = Math.max(0, (System.currentTimeMillis() - at) / 3600000L);
            return String.format(java.util.Locale.US, "%.4f,%.4f", lat, lon)
                    + " · " + hours + " 小时前 · " + p[3];
        } catch (Throwable t) {
            return "解析失败";
        }
    }

    /** 根据定位状态给出结论（v1.1.0：天气定位已改走高德位置/系统 GPS/网络，不再用 IP 猜城市）。 */
    private String weatherAdvice(String status, String result, String src) {
        String all = (status == null ? "" : status) + " " + (result == null ? "" : result)
                + " " + (src == null ? "" : src);
        if (all.contains("等待车机校时")) {
            return "结论：车机刚上电、日期尚未校准，天气先等待校时。\n"
                    + "    处理：等系统校时后会自动重新检查；也可在设置→天气城市手动选城市。";
        }
        if (all.contains("无定位权限") || all.contains("FINE=无") || all.contains("COARSE=无")) {
            return "结论：缺少定位权限（FINE/COARSE），系统 GPS / 网络定位被跳过。\n"
                    + "    处理：系统设置→应用→NiSA桌面→权限→允许位置信息，再点「重测天气定位」。";
        }
        if (all.contains("暂无位置") || all.contains("等待定位")) {
            return "结论：暂时拿不到高德位置或系统定位，天气等待定位中。\n"
                    + "    处理：到开阔处或等待高德定位后自动刷新；也可在设置→天气城市手动选城市。";
        }
        if (all.contains("无网络") || all.contains("当前没有网络")) {
            return "结论：车机当前没有网络，天气请求发不出去。\n"
                    + "    处理：连上 WiFi / 热点 / 4G 后会自动重试。";
        }
        if (all.contains("精度不足") || all.contains("时间无效或已过期") || all.contains("坐标无效")) {
            return "结论：系统定位数据不可用（" + status + "）。\n"
                    + "    处理：打开位置信息/GPS 等一次有效定位，或改用手动城市。";
        }
        return null;
    }

    /** 点「重测天气定位」：强制刷新一次定位并打印定位源。 */
    private void recheckWeather() {
        final DataHub hub = DataHub.get(ctx);
        if (hub == null || hub.weather() == null) {
            if (listener != null) listener.onToast("天气服务未启动");
            return;
        }
        stopped = false;
        lines.removeAllViews();
        recorded.clear();
        line("—— 重测天气定位 " + new java.text.SimpleDateFormat("MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date()) + " ——", INFO);
        line("正在重新定位（高德位置 5 分钟内优先，其次系统 GPS / 网络定位）…", INFO);
        hub.weather().refreshNow(new WeatherProvider.Done() {
            public void onDone(boolean ok, String msg) {
                weatherDiag();
                line("重测结果：" + (msg == null ? (ok ? "成功" : "失败") : msg),
                        ok ? OK : BAD);
            }
        });
    }

    private void tcp(String host, int port) {
        Socket s = null;
        long t0 = System.currentTimeMillis();
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT);
            line("TCP " + host + ":" + port + " 通（"
                    + (System.currentTimeMillis() - t0) + "ms）", OK);
        } catch (Throwable t) {
            line("TCP " + host + ":" + port + " 不通：" + t.getClass().getSimpleName(), BAD);
        } finally {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void http(String name, String url, int bodyChars) {
        HttpURLConnection c = null;
        long t0 = System.currentTimeMillis();
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(CONNECT_TIMEOUT);
            c.setReadTimeout(READ_TIMEOUT);
            c.setRequestProperty("User-Agent", UA);
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (in != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 4096) bo.write(buf, 0, n);
                in.close();
                body = new String(bo.toByteArray(), "UTF-8").replaceAll("\\s+", " ");
                if (body.length() > bodyChars) body = body.substring(0, bodyChars) + "…";
            }
            line(name + " → HTTP " + code + "（" + (System.currentTimeMillis() - t0)
                    + "ms）" + (body.length() > 0 ? "\n    " + body : ""),
                    code == 200 ? OK : BAD);
        } catch (Throwable t) {
            line(name + " → 失败：" + t.getClass().getSimpleName()
                    + "（" + (System.currentTimeMillis() - t0) + "ms）", BAD);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 取本机 IPv4（WiFi / 移动网络的地址，判断走的是哪条链路）。 */
    private String localIp() {
        try {
            StringBuilder sb = new StringBuilder();
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(nis)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    String ip = a.getHostAddress();
                    if (ip == null || ip.indexOf(':') >= 0) continue;   // 只看 IPv4
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(ni.getName()).append('=').append(ip);
                }
            }
            return sb.length() == 0 ? "无 IPv4 地址" : sb.toString();
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }

    /* ================= 输出 ================= */

    private void line(final String text, final int kind) {
        recorded.add(text.replace('\n', ' '));
        log.log("NET", text.replace('\n', ' '));
        if (stopped) return;
        main.post(new Runnable() {
            public void run() {
                if (stopped || lines == null) return;
                TextView t = Ui.text(getContext(), text, 13,
                        kind == OK ? Palette.GRN : kind == BAD ? Palette.RED : Palette.TX, false);
                t.setLineSpacing(0, 1.4f);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(10f);
                bg.setColor(kind == OK ? 0x1A34C77B : kind == BAD ? 0x1AFF5D5D : 0x0FFFFFFF);
                t.setBackground(bg);
                t.setPadding(14, 9, 14, 9);
                lines.addView(t, Ui.lpm(LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT, 0, 0, 0, 6, 0));
                scroll.post(new Runnable() {
                    public void run() {
                        scroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        });
    }
}
