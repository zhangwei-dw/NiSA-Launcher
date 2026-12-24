package io.github.ybshayu.ns.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 天气（高德）。
 *
 * <p>数据源是**高德官网自己的天气服务**，2026-10-14 实测**不需要 key**：
 * <pre>
 * GET https://www.amap.com/service/weather?adcode=420100
 * {"status":"1","data":{"code":"1","result":"true","data":[
 *    {"report_time":"2026-10-14 19:20:00",
 *     "live":{"weather_name":"阴","weather_code":"02","temperature":"22"},
 *     "forecast_data":[{"wind_direction_desc":"东南风","wind_power_desc":"4-5",
 *                       "max_temp":"27","min_temp":"18","daynight":0}, ...]}]}}
 * </pre>
 *
 * <p>为什么要 adcode 而不是城市名：这个接口只认行政区划码（实测城市级 420100 与
 * 区级 420102 都能用，唯独"市辖区"码 110100 无效）。所以先用 GPS / IP 拿经纬度，
 * 再走高德的逆地理编码换 adcode：
 * <pre>
 * GET https://www.amap.com/service/regeo?longitude=114.31&amp;latitude=30.59
 * {"status":"1","data":{"city":"武汉市","cityadcode":"420100","provinceadcode":"420000",
 *                       "adcode":"420102", ...}}
 * </pre>
 * 直辖市（北京/上海/天津/重庆）的 cityadcode 是 110100 这种"市辖区"码，在天气接口里
 * 查不到，所以候选顺序是 cityadcode → 区级 adcode → provinceadcode，逐个试到有数据为止。
 *
 * <p>网络这一层**全部在后台线程**：车机 API 19 上任何一次主线程网络调用都是卡桌面的风险。
 * 定位失败 / 没网 / 接口挂了，就把快照标成不可用，UI 整段隐藏（车机上不留占位）。
 */
public final class WeatherProvider {

    /** 手动刷新的回执（主线程回调）。 */
    public interface Done {
        void onDone(boolean ok, String msg);
    }

    private static final String TAG = "Weather";

    private static final String URL_WEATHER = "https://www.amap.com/service/weather?adcode=";
    private static final String URL_REGEO = "https://www.amap.com/service/regeo?longitude=";
    private static final String URL_IP = "http://ip-api.com/json/?fields=status,lat,lon,city";

    /* 车机上这几个接口都是明文/普通 TLS，UA 用浏览器串最稳（有的网关按 UA 拦） */
    private static final String UA = "Mozilla/5.0 (Linux; Android 4.4.3; NisaLauncher) AppleWebKit/537.36";

    private static final int CONNECT_TIMEOUT = 8000;
    private static final int READ_TIMEOUT = 10000;

    /** 成功之后再隔多久重取。 */
    private static final long FRESH_MS = 30 * 60 * 1000L;
    /** 失败之后隔多久重试。 */
    private static final long RETRY_MS = 3 * 60 * 1000L;
    /** 超过这么久没成功，界面上就当作"没有天气"（宁可空着也不显示昨天的数据）。 */
    public static final long STALE_MS = 12 * 60 * 60 * 1000L;
    /** 轮询周期：只做"该不该刷新"的判断，不发请求。 */
    private static final long POLL_MS = 60 * 1000L;
    /* ---- v2.9.5 定位准确性改进 ---- */
    /** 系统 last-known 直接可用（不必主动等 GPS）：GPS 10 分钟内 / 网络定位 2 分钟内。 */
    private static final long KNOWN_GPS_OK_MS = 10 * 60 * 1000L;
    private static final long KNOWN_NET_OK_MS = 2 * 60 * 1000L;
    /** 主动定位失败时，last-known 兜底的最大年龄。 */
    private static final long LOC_FRESH_MS = 30 * 60 * 1000L;
    /** 后台主动单点定位等待上限（只堵后台线程，不卡 UI）。v2.9.15：9s→16s，车机冷启动 GPS 定位更慢。 */
    private static final long FIX_WAIT_MS = 16000L;
    /** v2.9.15：上次真实定位（高德/GPS/网络）最多复用多久；比跨省错乱的 IP 定位可靠得多。 */
    private static final long LAST_FIX_MAX_AGE_MS = 12 * 60 * 60 * 1000L;

    /** v2.9.15：定位诊断（网络诊断浮层 / 飞行日志用）。 */
    public static volatile String diagStatus = "尚未定位";
    public static volatile String diagResult = "";

    public static String diagStatus() {
        return diagStatus;
    }

    public static String diagResult() {
        return diagResult;
    }
    /** 高德 10001 车辆位置：60s 内直接当主定位；10 分钟内仍可作次选（停车未导航时比 IP 可靠）。 */
    private static final long AMAP_FRESH_MS = 60000L;
    private static final long AMAP_CITY_OK_MS = 10 * 60 * 1000L;

    private final DataHub hub;
    private final Handler main;
    private final Prefs prefs;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private Context ctx;
    private BroadcastReceiver netWatcher;
    private boolean started;

    /** 一次只允许一个请求在跑（poll 与手动刷新会撞车）。 */
    private volatile boolean busy;
    private long lastAttemptMs;

    /* v1.9.30：上一次成功取天气时用的位置，用于“移动超过 5km 就刷新”。
     * 后台线程写、主线程读，加 volatile 保证可见性。 */
    private volatile double lastFetchLat = Double.NaN, lastFetchLon = Double.NaN;
    private volatile boolean lastFetchPosValid;

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!started) return;
            if (shouldRefresh()) fetch(null);
            main.postDelayed(this, POLL_MS);
        }
    };

    public WeatherProvider(DataHub hub, Handler main) {
        this.hub = hub;
        this.main = main;
        this.prefs = hub.prefs();
    }

    public void start() {
        if (started) return;
        ctx = VehicleProvider.AppCtx.get();
        if (ctx == null) return;
        started = true;

        /* 先把上次成功的快照读出来——冷启动就能显示，不用等网络 */
        restoreCache();
        hub.notifyWeatherPublic();

        /* v2.1.0：冷启动按缓存的“墙钟年龄”判断，而不是 lastAttemptMs=0 与开机计时比较。
         * 2026-10-20 实车：车机 17:05 重启后开机不到 30 分钟，shouldRefresh 认为
         * “30 分钟还没到”，17:27 仍显示 13:15 的旧天气。这里把 lastAttemptMs 拉到
         * 该刷新的位置，第一次 poll（+4s）就会取新数据。 */
        long cacheAge = hub.weather.fetchedAtMs > 0
                ? System.currentTimeMillis() - hub.weather.fetchedAtMs
                : Long.MAX_VALUE;
        if (hub.weather.ok() && cacheAge > FRESH_MS) {
            lastAttemptMs = SystemClock.elapsedRealtime() - FRESH_MS;
            hub.logPublic("WEA", "冷启动缓存 " + (cacheAge / 60000) + " 分钟 → 立即刷新");
        } else if (!hub.weather.ok()) {
            lastAttemptMs = SystemClock.elapsedRealtime() - RETRY_MS;
        }

        /* 网络恢复时立刻试一次（手机热点刚连上那种场景） */
        netWatcher = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (shouldRefresh()) fetch(null);
            }
        };
        IntentFilter f = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
        try {
            ctx.registerReceiver(netWatcher, f);
        } catch (Throwable ignored) {
        }

        main.postDelayed(poll, 4000);
    }

    public void stop() {
        started = false;
        main.removeCallbacks(poll);
        if (netWatcher != null && ctx != null) {
            try {
                ctx.unregisterReceiver(netWatcher);
            } catch (Throwable ignored) {
            }
        }
        netWatcher = null;
    }

    /* ================= 对外 ================= */

    /** 手动刷新（设置页/出行卡点击）。回调在主线程。 */
    public void refreshNow(final Done done) {
        if (!started) {
            if (done != null) done.onDone(false, "天气服务未启动");
            return;
        }
        fetch(done);
    }

    /** 设置页选城市：adcode = 0 表示回到自动定位。 */
    public void setManualCity(int adcode, String name) {
        prefs.setWeatherManual(adcode, name == null ? "" : name);
        lastFetchPosValid = false;
        // 手动改城市后缓存作废，避免旧城市的数据先闪一下
        hub.weather.clear();
        hub.notifyWeatherPublic();
        lastAttemptMs = 0;
        fetch(null);
    }

    public String manualCityName() {
        return prefs.getWeatherManualName();
    }

    public int manualCityAdcode() {
        return prefs.getWeatherManualAdcode();
    }

    /* ================= 调度 ================= */

    private boolean shouldRefresh() {
        if (busy) return false;
        if (!hasNetwork()) return false;
        long now = SystemClock.elapsedRealtime();
        /* v2.1.0：缓存墙钟年龄超过 30 分钟就刷新，避免冷启动后一直拿旧数据。 */
        if (hub.weather.ok() && hub.weather.fetchedAtMs > 0
                && System.currentTimeMillis() - hub.weather.fetchedAtMs > FRESH_MS) {
            return true;
        }
        long min = hub.weather.ok() ? FRESH_MS : RETRY_MS;
        if (now - lastAttemptMs >= min) return true;
        /* v1.9.30：跟随高德/GPS 位置——移动超过 5km 且距上次请求 >=5 分钟，
         * 也触发一次；城市/adcode 变化会在这次请求里被 regeo 识别出来。 */
        if (now - lastAttemptMs < 5 * 60 * 1000L) return false;
        if (!lastFetchPosValid) return false;
        double[] ll = currentLocation();
        if (ll == null) return false;
        return distanceMeters(lastFetchLat, lastFetchLon, ll[1], ll[0]) > 5000;
    }

    /** v1.9.30：优先高德 10001 车辆位置，其次系统 GPS/网络。返回 {lon, lat}。 */
    private double[] currentLocation() {
        double[] ll = amapLocation(AMAP_FRESH_MS);
        if (ll == null) ll = lastLocation(KNOWN_GPS_OK_MS, KNOWN_NET_OK_MS);
        return ll;
    }

    /** 高德 10001 车辆位置（GCJ-02）。maxAgeMs 控制新鲜度。 */
    private double[] amapLocation(long maxAgeMs) {
        DataHub.CarPos p = hub.carPos;
        synchronized (p) {
            if (!p.valid()) return null;
            if (SystemClock.elapsedRealtime() - p.updatedMs > maxAgeMs) return null;
            return new double[]{p.lon, p.lat};
        }
    }

    /** 球面距离（米）。 */
    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000d;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private boolean hasNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return true;   // 拿不到状态就别挡着，让请求自己去失败
        }
    }

    /* ================= 取数 ================= */

    private void fetch(final Done done) {
        if (busy) {
            if (done != null) done.onDone(false, "正在获取天气…");
            return;
        }
        busy = true;
        lastAttemptMs = SystemClock.elapsedRealtime();
        hub.weather.loading = true;

        bg.execute(new Runnable() {
            public void run() {
                boolean ok = false;
                String msg = "天气获取失败";
                try {
                    if (!hasNetwork()) {
                        msg = "当前没有网络";
                    } else {
                        msg = doFetch();
                        ok = hub.weather.ok();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "fetch: " + t);
                    msg = "天气获取失败";
                    ok = false;
                } finally {
                    busy = false;
                    hub.weather.loading = false;
                    final boolean fOk = ok;
                    final String fMsg = msg;
                    main.post(new Runnable() {
                        public void run() {
                            hub.notifyWeatherPublic();
                            if (done != null) done.onDone(fOk, fMsg);
                        }
                    });
                }
            }
        });
    }

    /** 后台线程。返回给用户看的一句话。 */
    private String doFetch() {
        /* 1. 定 adcode */
        int[] cands;
        String city;
        double[] usedPos = null;
        String locSrc = "";
        int manual = prefs.getWeatherManualAdcode();
        if (manual > 0) {
            cands = new int[]{manual};
            city = prefs.getWeatherManualName();
            locSrc = "手动";
        } else {
            /* v2.9.5 定位优先级（解决"定位不准"）：
             *   1) 高德 10001 车辆经纬度，60s 内（导航/巡航时就是车实际位置，GCJ-02）
             *   2) 系统定位：够新的 last-known 直接用；否则后台主动单点定位
             *      （GPS + 网络，最多等 9s；GPS 优先，WGS-84 → GCJ-02）
             *   3) 高德 10001 位置 10 分钟内的旧值（停车后比 IP 准）
             *   4) IP 定位（出口 IP 常落在省会/运营商机房，只作最后手段）
             *   5) 上次成功用的 adcode（定位全失败时兜底）
             */
            diagStatus = locStatusLine();
            String src = "高德";
            double[] ll = amapLocation(AMAP_FRESH_MS);
            if (ll == null) {
                SysFix fix = systemFix();
                if (fix != null) {
                    ll = new double[]{fix.lon, fix.lat};
                    src = fix.src;
                }
            }
            if (ll == null) {
                ll = amapLocation(AMAP_CITY_OK_MS);
                if (ll != null) src = "高德(旧)";
            }
            if (ll == null) {
                /* v2.9.15：上次真实定位（高德/GPS/网络）12 小时内可复用，
                 * 避免车机 GPS 偶发失败时掉到 IP 被跨省识别（唐山→深圳/石家庄）。 */
                String[] cachedSrc = new String[1];
                double[] oldFix = lastRealFix(cachedSrc);
                if (oldFix != null) {
                    ll = oldFix;
                    src = cachedSrc[0];
                }
            }
            if (ll == null) {
                src = "IP(ipapi.co)";
                ll = ipLocation2();
            }
            if (ll == null) {
                src = "IP(ip-api)";
                ll = ipLocation();
            }
            locSrc = src;

            if (ll == null) {
                /* 定不了位：退回上次成功用的 adcode，总比没有强 */
                int cached = prefs.getWeatherAdcode();
                if (cached > 0) {
                    cands = new int[]{cached};
                    city = prefs.getWeatherCity();
                    locSrc = "上次城市";
                    hub.logPublic("WEA", "定位失败 → 用上次的 adcode=" + cached);
                } else {
                    hub.logPublic("WEA", "定位失败且没有历史 adcode，天气不可用");
                    return "定位失败，天气不可用";
                }
            } else {
                hub.logPublic("WEA", "定位源=" + src + " " + ll[0] + "," + ll[1] + " → 反查城市");
                JSONObject re = regeo(ll[0], ll[1]);
                if (re == null) {
                    int cached = prefs.getWeatherAdcode();
                    if (cached > 0) {
                        cands = new int[]{cached};
                        city = prefs.getWeatherCity();
                        locSrc = "上次城市";
                        hub.logPublic("WEA", "反查失败 → 用上次的 adcode=" + cached);
                    } else {
                        return "定位解析失败，天气不可用";
                    }
                } else {
                    city = re.optString("city");
                    if (city == null || city.length() == 0) city = re.optString("province");
                    cands = candidates(re);
                    if (cands.length == 0) return "定位解析失败，天气不可用";
                    usedPos = ll;
                    if (locSrc.startsWith("高德") || locSrc.startsWith("GPS")
                            || locSrc.startsWith("网络")) {
                        saveLastFix(ll[0], ll[1], locSrc);
                    }
                    diagResult = "定位源=" + locSrc + " · "
                            + String.format(java.util.Locale.US, "%.4f,%.4f", ll[1], ll[0])
                            + (city != null && city.length() > 0 ? " → " + city : "");
                }
            }
        }

        /* 2. 逐个候选 adcode 取天气 */
        for (int i = 0; i < cands.length; i++) {
            int adcode = cands[i];
            String body = httpGet(URL_WEATHER + adcode);
            if (body == null) return "天气获取失败（网络）";
            if (parseWeather(body, city)) {
                synchronized (hub.weather) {
                    hub.weather.locSrc = locSrc == null ? "" : locSrc;
                }
                prefs.setWeatherAdcode(adcode);
                prefs.setWeatherCity(city == null ? "" : city);
                persistCache();
                if (usedPos != null) {
                    lastFetchLat = usedPos[1];
                    lastFetchLon = usedPos[0];
                    lastFetchPosValid = true;
                }
                hub.logPublic("WEA", "天气 " + city + " " + hub.weather.text + " "
                        + hub.weather.temp + "° " + hub.weather.tempMin + "~"
                        + hub.weather.tempMax + "° (" + hub.weather.reportTime
                        + ", adcode=" + adcode + ")");
                return "天气已更新：" + city + " " + hub.weather.temp + "° "
                        + hub.weather.text
                        + (locSrc.length() > 0 ? "（定位源：" + locSrc + "）" : "");
            }
        }
        hub.logPublic("WEA", "天气接口没有该城市的返回，adcode 候选=" + cands.length);
        return "该地区暂无天气数据";
    }

    /* ---------- 定位 ---------- */

    /** 系统 last-known 位置（不阻塞）。优先 GPS，其次网络；按各自允许的年龄过滤。 */
    private double[] lastLocation(long gpsMaxAge, long netMaxAge) {
        Location l = lastKnownBest(gpsMaxAge, netMaxAge);
        return l == null ? null : new double[]{l.getLongitude(), l.getLatitude()};
    }

    /**
     * v2.9.5：在各 provider 的 last-known 里挑最可信的。
     * 旧实现按 GPS → 网络顺序取第一个 30 分钟内的值，会出现"25 分钟前 GPS 旧位置
     * 压过 10 秒前的网络定位"的情况；现在 GPS（在年龄内）优先于网络，同类取更新者。
     */
    private Location lastKnownBest(long gpsMaxAge, long netMaxAge) {
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            long now = System.currentTimeMillis();
            Location best = null;
            boolean bestGps = false;
            String[] providers = {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER};
            for (String p : providers) {
                Location l;
                try {
                    l = lm.getLastKnownLocation(p);
                } catch (Throwable t) {
                    continue;
                }
                if (l == null) continue;
                long age = now - l.getTime();
                boolean gps = LocationManager.GPS_PROVIDER.equals(p);
                if (age > (gps ? gpsMaxAge : netMaxAge)) continue;
                if (age < -5 * 60 * 1000L) continue;   // 时钟乱跳产生的未来时间不采信
                if (best == null || (gps && !bestGps)
                        || (gps == bestGps && l.getTime() > best.getTime())) {
                    best = l;
                    bestGps = gps;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class SysFix {
        double lat, lon;
        String src;
    }

    /**
     * v2.9.5：系统定位（后台线程调用）。
     * 先用够新的 last-known，免得每次刷新都干等 GPS；否则主动请求一次单点定位：
     * GPS + 网络同时挂着，GPS 到达立刻用；只有网络则先记下，等满 FIX_WAIT_MS 仍无 GPS
     * 再用网络；都失败退回 30 分钟内的旧 last-known。GPS 原始坐标 WGS-84 转 GCJ-02
     * 再交给高德 regeo（偏移 300~600m，跨区/跨市边界时会影响归属）。
     */
    private SysFix systemFix() {
        if (android.os.Build.VERSION.SDK_INT >= 23
                && !hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION)
                && !hasPerm(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
            hub.logPublic("WEA", "无定位权限（FINE/COARSE 均未授予）→ 跳过系统定位，只能 IP");
            return null;
        }
        Location known = lastKnownBest(KNOWN_GPS_OK_MS, KNOWN_NET_OK_MS);
        if (known != null) return toFix(known);
        SysFix active = activeFix();
        if (active != null) return active;
        Location old = lastKnownBest(LOC_FRESH_MS, LOC_FRESH_MS);
        if (old != null) {
            SysFix f = toFix(old);
            if (f != null) f.src = f.src + "(旧)";
            return f;
        }
        return null;
    }

    private static SysFix toFix(Location l) {
        if (l == null) return null;
        double lat = l.getLatitude(), lon = l.getLongitude();
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180 || (lat == 0 && lon == 0)) return null;
        SysFix f = new SysFix();
        boolean gps = LocationManager.GPS_PROVIDER.equals(l.getProvider());
        if (gps && !outOfChina(lat, lon)) {
            double[] g = wgs84ToGcj02(lon, lat);
            f.lon = g[0];
            f.lat = g[1];
        } else {
            f.lon = lon;
            f.lat = lat;
        }
        f.src = gps ? "GPS" : "网络";
        return f;
    }

    /** 主动单点定位：阻塞后台线程最多 FIX_WAIT_MS；系统回调走主线程 Looper。 */
    private SysFix activeFix() {
        LocationManager lm;
        try {
            lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        } catch (Throwable t) {
            return null;
        }
        if (lm == null) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final Location[] gpsGot = new Location[1];
        final Location[] netGot = new Location[1];
        final boolean[] gpsAsked = new boolean[1];
        final boolean[] netAsked = new boolean[1];
        LocationListener li = new LocationListener() {
            public void onLocationChanged(Location loc) {
                if (loc == null) return;
                if (LocationManager.GPS_PROVIDER.equals(loc.getProvider())) {
                    gpsGot[0] = loc;
                    latch.countDown();
                } else {
                    Location prev = netGot[0];
                    if (prev == null || loc.getTime() > prev.getTime()) netGot[0] = loc;
                    if (!gpsAsked[0]) latch.countDown();   // 没挂 GPS 时，网络结果一到就走
                }
            }

            public void onStatusChanged(String provider, int status, android.os.Bundle extras) {
            }

            public void onProviderEnabled(String provider) {
            }

            public void onProviderDisabled(String provider) {
            }
        };
        boolean gpsOn = false, netOn = false;
        try {
            gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
            netOn = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Throwable ignored) {
        }
        try {
            if (gpsOn) {
                lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, li, Looper.getMainLooper());
                gpsAsked[0] = true;
            }
        } catch (Throwable t) {
            gpsAsked[0] = false;
            hub.logPublic("WEA", "GPS 单点请求异常：" + t.getClass().getSimpleName());
        }
        try {
            if (netOn) {
                lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, li, Looper.getMainLooper());
                netAsked[0] = true;
            }
        } catch (Throwable t) {
            netAsked[0] = false;
        }
        if (!gpsAsked[0] && !netAsked[0]) {
            hub.logPublic("WEA", "主动定位未发起：GPS开=" + gpsOn + " 网络定位开=" + netOn);
            return null;
        }
        hub.logPublic("WEA", "系统定位：last-known 不够新，主动单点定位（GPS="
                + gpsAsked[0] + " 网络=" + netAsked[0] + "，最多等 "
                + (FIX_WAIT_MS / 1000) + "s）");
        try {
            latch.await(FIX_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        try {
            lm.removeUpdates(li);
        } catch (Throwable ignored) {
        }
        Location r = gpsGot[0] != null ? gpsGot[0] : netGot[0];
        hub.logPublic("WEA", "主动定位结束：GPS=" + (gpsGot[0] != null ? "有" : "无")
                + " 网络=" + (netGot[0] != null ? "有" : "无")
                + (r == null ? "（超时/无信号）" : ""));
        return r == null ? null : toFix(r);
    }

    /** v2.9.15：运行时权限检查（反射避开 API 19 编译期限制）。 */
    private boolean hasPerm(String perm) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 23) return true;
            Object r = ctx.getClass().getMethod("checkSelfPermission", String.class)
                    .invoke(ctx, perm);
            return r instanceof Integer
                    && ((Integer) r).intValue() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;   // 查询失败不拦着，让定位调用自己报错
        }
    }

    /** 权限 / 定位开关 / 高德位置状态，一行给诊断页和日志看。 */
    private String locStatusLine() {
        String fine = hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION) ? "有" : "无";
        String coarse = hasPerm(android.Manifest.permission.ACCESS_COARSE_LOCATION) ? "有" : "无";
        boolean gpsOn = false, netOn = false;
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null) {
                gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
                netOn = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            }
        } catch (Throwable ignored) {
        }
        String amap = amapLocation(AMAP_FRESH_MS) != null ? "有" : "无";
        return "权限 FINE=" + fine + " COARSE=" + coarse + " · 系统GPS=" + (gpsOn ? "开" : "关")
                + " 网络定位=" + (netOn ? "开" : "关") + " · 高德位置=" + amap;
    }

    /** 保存上次真实定位："lon,lat,wallTimeMs,src"。 */
    private void saveLastFix(double lon, double lat, String src) {
        try {
            prefs.setWeatherLastFix(lon + "," + lat + "," + System.currentTimeMillis() + ","
                    + (src == null ? "" : src));
        } catch (Throwable ignored) {
        }
    }

    /** 读取上次真实定位（12 小时内）；不是 IP、不是手动城市。 */
    private double[] lastRealFix(String[] srcOut) {
        try {
            String s = prefs.getWeatherLastFix();
            if (s == null || s.length() == 0) return null;
            String[] p = s.split(",");
            if (p.length < 4) return null;
            double lon = Double.parseDouble(p[0]);
            double lat = Double.parseDouble(p[1]);
            long at = Long.parseLong(p[2]);
            long age = System.currentTimeMillis() - at;
            if (age < 0 || age > LAST_FIX_MAX_AGE_MS) return null;
            if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return null;
            if (srcOut != null && srcOut.length > 0) {
                srcOut[0] = p[3] + "(上次定位)";
            }
            return new double[]{lon, lat};
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean outOfChina(double lat, double lon) {
        return lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    /** WGS-84 → GCJ-02（GPS 原始坐标 → 高德 regeo 用的火星坐标）。 */
    private static double[] wgs84ToGcj02(double lon, double lat) {
        double a = 6378245.0, ee = 0.00669342162296594323;
        double dLat = transformLat(lon - 105.0, lat - 35.0);
        double dLon = transformLon(lon - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * Math.PI;
        double magic = Math.sin(radLat);
        magic = 1 - ee * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((a * (1 - ee)) / (magic * sqrtMagic) * Math.PI);
        dLon = (dLon * 180.0) / (a / sqrtMagic * Math.cos(radLat) * Math.PI);
        return new double[]{lon + dLon, lat + dLat};
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y
                + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI))
                * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI))
                * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0))
                * 2.0 / 3.0;
        return ret;
    }

    private static double transformLon(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y
                + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI))
                * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI))
                * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI))
                * 2.0 / 3.0;
        return ret;
    }

    /** IP 定位（不需要权限，车机走热点/4G 时按出口 IP 判城市）。 */
    private double[] ipLocation() {
        String body = httpGet(URL_IP);
        if (body == null) return null;
        try {
            JSONObject o = new JSONObject(body);
            if (!"success".equals(o.optString("status"))) return null;
            double lat = o.optDouble("lat", Double.NaN);
            double lon = o.optDouble("lon", Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) return null;
            return new double[]{lon, lat};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 备用 IP 定位（第一个挂了才走这里）。 */
    private double[] ipLocation2() {
        String body = httpGet("https://ipapi.co/json/");
        if (body == null) return null;
        try {
            JSONObject o = new JSONObject(body);
            double lat = o.optDouble("latitude", Double.NaN);
            double lon = o.optDouble("longitude", Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) return null;
            return new double[]{lon, lat};
        } catch (Throwable t) {
            return null;
        }
    }

    private JSONObject regeo(double lon, double lat) {
        String body = httpGet(URL_REGEO + lon + "&latitude=" + lat);
        if (body == null) return null;
        try {
            JSONObject root = new JSONObject(body);
            if (!"1".equals(root.optString("status"))) return null;
            JSONObject d = root.optJSONObject("data");
            if (d == null || !"1".equals(d.optString("code"))) return null;
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * adcode 候选：城市级 → 区级 → 省级。
     * 直辖市的"市辖区"码（110100 / 310100 / 500100 …）在天气接口里查不到，
     * 所以不能只用 cityadcode。
     */
    private static int[] candidates(JSONObject re) {
        int city = num(re, "cityadcode");
        int dist = num(re, "adcode");
        int prov = num(re, "provinceadcode");
        java.util.ArrayList<Integer> out = new java.util.ArrayList<Integer>();
        addIf(out, city);
        addIf(out, dist);
        addIf(out, prov);
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }

    private static void addIf(java.util.ArrayList<Integer> list, int v) {
        if (v <= 0) return;
        if (!list.contains(Integer.valueOf(v))) list.add(Integer.valueOf(v));
    }

    private static int num(JSONObject o, String key) {
        try {
            return Integer.parseInt(o.optString(key, "0").trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /* ---------- 解析 ---------- */

    private boolean parseWeather(String body, String city) {
        try {
            JSONObject root = new JSONObject(body);
            if (!"1".equals(root.optString("status"))) return false;
            JSONObject d = root.optJSONObject("data");
            if (d == null || !"1".equals(d.optString("code"))) return false;
            JSONArray arr = d.optJSONArray("data");
            if (arr == null || arr.length() == 0) return false;
            JSONObject today = arr.optJSONObject(0);
            if (today == null) return false;

            JSONObject live = today.optJSONObject("live");
            DataHub.Weather w = hub.weather;
            synchronized (w) {
                w.city = city == null ? "" : city;
                w.text = live == null ? "" : live.optString("weather_name");
                w.code = live == null ? -1 : parseInt(live.optString("weather_code"), -1);
                w.temp = live == null ? Integer.MIN_VALUE
                        : parseInt(live.optString("temperature"), Integer.MIN_VALUE);
                w.reportTime = today.optString("report_time");
                w.tempMax = Integer.MIN_VALUE;
                w.tempMin = Integer.MIN_VALUE;
                w.windDir = "";
                w.windPower = "";

                JSONArray fc = today.optJSONArray("forecast_data");
                if (fc != null) {
                    // daynight 0 = 白天，1 = 夜间；取白天那条的风向与温度区间
                    for (int i = 0; i < fc.length(); i++) {
                        JSONObject f = fc.optJSONObject(i);
                        if (f == null) continue;
                        if (i == 0 || f.optInt("daynight", 0) == 0) {
                            w.windDir = f.optString("wind_direction_desc");
                            w.windPower = f.optString("wind_power_desc");
                            w.tempMax = parseInt(f.optString("max_temp"), Integer.MIN_VALUE);
                            w.tempMin = parseInt(f.optString("min_temp"), Integer.MIN_VALUE);
                        }
                        if (f.optInt("daynight", 0) == 0) break;
                    }
                }
                w.updatedMs = SystemClock.elapsedRealtime();
                w.fetchedAtMs = System.currentTimeMillis();
                w.failMsg = "";
            }
            return w.text != null && w.text.length() > 0;
        } catch (Throwable t) {
            Log.w(TAG, "parse: " + t);
            return false;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return (int) Float.parseFloat(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /* ---------- HTTP ---------- */

    private String httpGet(String url) {
        String body = tryGet(url, false);
        if (body == null && url.startsWith("https://")) {
            // API 19 的 HttpsURLConnection 默认只谈到 TLSv1.0，个别网关会拒；这里补一枪 TLSv1.2
            body = tryGet(url, true);
        }
        return body;
    }

    private String tryGet(String url, boolean forceTls12) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(CONNECT_TIMEOUT);
            c.setReadTimeout(READ_TIMEOUT);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            c.setInstanceFollowRedirects(true);
            if (forceTls12 && c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
                sc.init(null, null, null);
                ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(sc.getSocketFactory());
            }
            int code = c.getResponseCode();
            if (code != 200) {
                Log.w(TAG, "http " + code + " " + url);
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Log.w(TAG, "get " + url + ": " + t);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ---------- 缓存（跨重启） ---------- */

    private void persistCache() {
        try {
            DataHub.Weather w = hub.weather;
            JSONObject o = new JSONObject();
            synchronized (w) {
                o.put("city", w.city);
                o.put("text", w.text);
                o.put("code", w.code);
                o.put("temp", w.temp);
                o.put("tmax", w.tempMax);
                o.put("tmin", w.tempMin);
                o.put("wind", w.windDir);
                o.put("power", w.windPower);
                o.put("rt", w.reportTime);
                o.put("at", w.fetchedAtMs);
            }
            prefs.setWeatherCache(o.toString());
        } catch (Throwable ignored) {
        }
    }

    private void restoreCache() {
        String s = prefs.getWeatherCache();
        if (s == null || s.length() == 0) return;
        try {
            JSONObject o = new JSONObject(s);
            DataHub.Weather w = hub.weather;
            synchronized (w) {
                w.city = o.optString("city");
                w.text = o.optString("text");
                w.code = o.optInt("code", -1);
                w.temp = o.optInt("temp", Integer.MIN_VALUE);
                w.tempMax = o.optInt("tmax", Integer.MIN_VALUE);
                w.tempMin = o.optInt("tmin", Integer.MIN_VALUE);
                w.windDir = o.optString("wind");
                w.windPower = o.optString("power");
                w.reportTime = o.optString("rt");
                w.fetchedAtMs = o.optLong("at", 0L);
                w.updatedMs = SystemClock.elapsedRealtime();
            }
        } catch (Throwable ignored) {
        }
    }
}
