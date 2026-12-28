package io.github.ybshayu.ns.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 * 区级 420102 都能用，唯独"市辖区"码 110100 无效）。所以先从高德或系统定位拿经纬度，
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
 * 定位或网络暂时失效时保留已核实的快照，过期后由各页面统一隐藏。
 */
public class WeatherProvider {

    /** 手动刷新的回执（主线程回调）。 */
    public interface Done {
        void onDone(boolean ok, String msg);
    }

    private static final String TAG = "Weather";

    private static final String URL_WEATHER = "https://www.amap.com/service/weather?adcode=";
    private static final String URL_REGEO = "https://www.amap.com/service/regeo?longitude=";
    private static final String UA = "Mozilla/5.0 (Linux; Android 4.4.3; NisaLauncher) AppleWebKit/537.36";

    private static final int CONNECT_TIMEOUT = 8000;
    private static final int READ_TIMEOUT = 10000;
    /* 安全：只允许 https://www.amap.com/service/* 的固定接口；响应体上限 64KB
     * （正常天气/逆地理 JSON 仅几 KB，超限视为异常响应直接丢弃）。 */
    private static final String AMAP_HOST = "www.amap.com";
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;

    /** 成功之后再隔多久重取。 */
    private static final long FRESH_MS = 30 * 60 * 1000L;
    /** 失败之后隔多久重试。 */
    private static final long RETRY_MS = 3 * 60 * 1000L;
    /** 超过这么久没成功，界面上就当作"没有天气"（宁可空着也不显示昨天的数据）。 */
    public static final long STALE_MS = 12 * 60 * 60 * 1000L;
    /** 轮询周期：只做"该不该刷新"的判断，不发请求。 */
    private static final long POLL_MS = 60 * 1000L;
    private static final long LOC_FRESH_MS = 30 * 60 * 1000L;
    private static final long AMAP_PRIORITY_MS = 60 * 1000L;
    private static final long AMAP_CITY_FRESH_MS = 5 * 60 * 1000L;
    private static final long MOVE_INTERVAL_MS = 5 * 60 * 1000L;
    private static final int MOVE_METERS = 5000;
    private static final long POSITION_RECHECK_MS = 5000L;
    static final String WAIT_CLOCK = "等待车机校时";
    static final String WAIT_POSITION = "等待定位，可手动选城市";
    static final String NO_NETWORK = "当前没有网络";

    /** v2.9.15 兼容：网络诊断页读取的定位状态摘要。 */
    public static volatile String diagStatus = "尚未定位";
    public static volatile String diagResult = "";

    public static String diagStatus() {
        return diagStatus;
    }

    public static String diagResult() {
        return diagResult;
    }

    private final DataHub hub;
    private final Handler main;
    private final Prefs prefs;
    private Context ctx;
    private BroadcastReceiver netWatcher;
    private ExecutorService bg;
    private boolean started;
    private boolean clockReady;
    private volatile boolean waitingForPosition;
    private long nextPositionCheckMs;
    // 主线程调度。切换城市或停止服务后，正在等待网络的旧请求只能丢弃。
    private volatile int generation;
    private long nextFetchMs;
    private long nextMoveCheckMs;
    private Position lastPosition;

    // GPS 和高德都可能连续通知。只在等位置时检查，并合并短时间内的重复通知。
    private final Runnable positionRetry = new Runnable() {
        @Override public void run() {
            if (!waitingForPosition || !started) return;
            main.removeCallbacks(this);
            long now = SystemClock.elapsedRealtime();
            if (now < nextPositionCheckMs) {
                main.postDelayed(this, nextPositionCheckMs - now);
                return;
            }
            nextPositionCheckMs = now + POSITION_RECHECK_MS;
            checkWeather();
        }
    };

    void onPositionAvailable() {
        if (waitingForPosition) main.post(positionRetry);
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!started) return;
            checkWeather();
            if (started) main.postDelayed(this, POLL_MS);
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
        bg = Executors.newSingleThreadExecutor();
        restoreSelection(System.currentTimeMillis());
        netWatcher = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!started || isInitialStickyBroadcast()) return;
                if (Intent.ACTION_TIME_CHANGED.equals(i.getAction()) && !hub.weather.loading
                        && !hub.weather.usable()) {
                    restoreSelection(System.currentTimeMillis());
                }
                checkWeather();
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            ctx.registerReceiver(netWatcher, filter);
        } catch (RuntimeException ignored) {
            // 未提供联网广播的设备仍走定时检查。
        }
        main.postDelayed(poll, 4000L);
    }

    public void stop() {
        if (!started) return;
        started = false;
        generation++;
        hub.weather.loading = false;
        waitingForPosition = false;
        main.removeCallbacks(positionRetry);
        main.removeCallbacks(poll);
        bg.shutdownNow();
        hub.notifyWeatherPublic();
        try {
            ctx.unregisterReceiver(netWatcher);
        } catch (RuntimeException ignored) {
        }
        netWatcher = null;
    }

    public void refreshNow(Done done) {
        if (!started || hub.weather.loading) {
            if (done != null) done.onDone(false, started ? "正在获取天气…" : "天气服务未启动");
            return;
        }
        fetch(null, done);
    }

    public void setManualCity(int adcode, String name) {
        prefs.setWeatherManual(adcode, name == null ? "" : name);
        hub.weather.clear();
        restoreSelection(System.currentTimeMillis());
        if (started && clockReady) fetch(null, null);
    }

    public String manualCityName() {
        return prefs.getWeatherManualName();
    }

    public int manualCityAdcode() {
        return prefs.getWeatherManualAdcode();
    }

    private void restoreSelection(long wallMs) {
        generation++;
        lastPosition = null;
        nextFetchMs = 0L;
        waitingForPosition = false;
        nextPositionCheckMs = 0L;
        main.removeCallbacks(positionRetry);
        clockReady = CarClock.isValid(wallMs);
        if (!clockReady) {
            // 短暂休眠后可能再次出现初始日期。已有天气按经过时长继续过期。
            hub.weather.loading = false;
            hub.weather.cached = hub.weather.usableAt(wallMs, SystemClock.elapsedRealtime());
            hub.weather.failMsg = WAIT_CLOCK;
            diagStatus = WAIT_CLOCK;
            hub.logPublic("WEA", WAIT_CLOCK + "，暂缓检查缓存");
            hub.notifyWeatherPublic();
            return;
        }
        hub.weather.clear();
        restoreCache(wallMs);
        // 自动模式每次启动都核对城市，即使上一次查天气才过去几分钟。
        if (manualCityAdcode() > 0 && hub.weather.usable()) {
            long age = wallMs - hub.weather.fetchedAtMs;
            nextFetchMs = SystemClock.elapsedRealtime() + Math.max(0L, FRESH_MS - age);
        }
        hub.notifyWeatherPublic();
    }

    /** 部分车机校时没有系统广播，复用桌面每秒刷新的时钟。 */
    public void onClockTick(long wallMs) {
        if (!started || clockReady == CarClock.isValid(wallMs)) return;
        checkWeather(wallMs);
    }

    private void checkWeather() {
        checkWeather(System.currentTimeMillis());
    }

    private void checkWeather(long wallMs) {
        if (!started) return;
        if (clockReady != CarClock.isValid(wallMs)) {
            restoreSelection(wallMs);
            if (clockReady) hub.logPublic("WEA", "系统校时完成，已重新核对天气缓存");
        }
        if (!clockReady || hub.weather.loading) return;
        long now = SystemClock.elapsedRealtime();
        if (now >= nextFetchMs) {
            fetch(null, null);
        } else if (lastPosition != null && now >= nextMoveCheckMs) {
            fetch(lastPosition, null);
        }
    }

    boolean hasNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    /** previous 非空时只检查是否移动了 5 公里，定位和网络都在后台进行。 */
    private void fetch(final Position previous, final Done done) {
        if (!clockReady) {
            if (done != null) done.onDone(false, WAIT_CLOCK);
            return;
        }
        final int request = generation;
        final int manual = manualCityAdcode();
        final String name = manualCityName();
        waitingForPosition = false;
        hub.weather.loading = true;
        bg.execute(new Runnable() {
            @Override public void run() {
                if (generation != request) return;
                Position position = null;
                DataHub.Weather result = new DataHub.Weather();
                try {
                    if (!hasNetwork()) {
                        result.failMsg = NO_NETWORK;
                        diagStatus = "无网络（等待联网）";
                    } else if (manual > 0) {
                        diagStatus = "手动城市：" + name;
                        diagResult = "手动指定 adcode=" + manual;
                        download(result, name, new int[]{manual}, "manual", request);
                    } else {
                        diagStatus = "正在定位（高德位置 / 系统 GPS / 网络）…";
                        position = currentLocation(previous == null);
                        if (previous != null && (position == null || !position.movedFrom(previous))) {
                            result = null;
                        } else if (position == null) {
                            result.failMsg = WAIT_POSITION;
                            diagStatus = "等待定位（高德位置 5 分钟内优先，其次系统 GPS / 网络定位）";
                        } else if (generation == request) {
                            diagStatus = "定位源=" + position.source + " 年龄=" + (position.ageMs / 1000L) + "s";
                            hub.logPublic("WEA", "定位源=" + position.source + " 年龄=" + position.ageMs + "ms");
                            JSONObject re = regeo(position.lon, position.lat);
                            String city = re == null ? "" : re.optString("city", "").trim();
                            if (re != null && (city.isEmpty() || "[]".equals(city) || "null".equals(city))) {
                                city = re.optString("province", "").trim();
                            }
                            if (city.isEmpty() || "[]".equals(city) || "null".equals(city)) {
                                result.failMsg = "暂时无法确认城市";
                            } else {
                                download(result, city, candidates(re), position.source, request);
                            }
                        }
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "天气刷新异常 " + e.getClass().getSimpleName());
                    result.failMsg = "天气获取失败";
                }
                final Position used = position;
                final DataHub.Weather snapshot = result;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!started || generation != request) {
                            if (done != null) done.onDone(false, "本次天气刷新已取消");
                            return;
                        }
                        hub.weather.loading = false;
                        if (snapshot != null) publish(snapshot, used, manual > 0, done);
                    }
                });
            }
        });
    }

    private void download(DataHub.Weather result, String city, int[] codes, String source, int request) {
        for (int code : codes) {
            if (generation != request) return;
            String body = httpGet(URL_WEATHER + code);
            if (body == null) {
                result.failMsg = "天气获取失败（网络）";
                return;
            }
            if (parseWeather(body, city, result)) {
                result.adcode = code;
                result.source = source;
                return;
            }
        }
        result.failMsg = "该地区暂无天气数据";
    }

    private void publish(DataHub.Weather result, Position position, boolean manual, Done done) {
        long now = SystemClock.elapsedRealtime();
        boolean ok = result.failMsg.isEmpty() && result.ok() && result.adcode > 0;
        String msg;
        if (ok) {
            hub.weather.copyFrom(result);
            if (CarClock.isValid(result.fetchedAtMs)) persistCache(result, manual);
            if (position != null) {
                prefs.setWeatherLastFix(position.lon + "," + position.lat + ","
                        + System.currentTimeMillis() + "," + position.source);
            }
            lastPosition = position;
            nextFetchMs = now + FRESH_MS;
            nextMoveCheckMs = now + MOVE_INTERVAL_MS;
            msg = "天气已更新：" + result.city + " " + result.temp + "° " + result.text;
            diagResult = "成功：" + result.city + "（" + result.source + "）adcode=" + result.adcode;
            hub.logPublic("WEA", msg + " 来源=" + result.source + " adcode=" + result.adcode);
        } else {
            // 缺少定位、网络时等相应事件。接口错误仍按 3 分钟退避。
            lastPosition = null;
            waitingForPosition = WAIT_POSITION.equals(result.failMsg);
            nextFetchMs = waitingForPosition || NO_NETWORK.equals(result.failMsg) ? 0L : now + RETRY_MS;
            DataHub.Weather w = hub.weather;
            w.cached = w.usable();
            w.failMsg = result.failMsg;
            msg = w.failMsg;
            diagResult = "失败：" + w.failMsg + (w.cached ? "（继续使用 " + w.city + " 的缓存）" : "");
            if (w.cached) msg += "，暂用" + w.city + "的缓存天气";
            hub.logPublic("WEA", msg + " 缓存来源=" + w.source);
        }
        hub.notifyWeatherPublic();
        if (done != null) done.onDone(ok, msg);
    }

    private static final class Position {
        final double lat, lon;
        final String source;
        final long ageMs;

        Position(double lat, double lon, String source, long ageMs) {
            this.lat = lat;
            this.lon = lon;
            this.source = source;
            this.ageMs = ageMs;
        }

        boolean movedFrom(Position previous) {
            float[] distance = new float[1];
            Location.distanceBetween(previous.lat, previous.lon, lat, lon, distance);
            return distance[0] > MOVE_METERS;
        }
    }

    private Position currentLocation(boolean log) {
        Position amap = null;
        DataHub.CarPos p = hub.carPos;
        synchronized (p) {
            long age = SystemClock.elapsedRealtime() - p.updatedMs;
            if (p.valid() && validCoordinates(p.lat, p.lon) && age >= 0 && age <= AMAP_CITY_FRESH_MS) {
                amap = new Position(p.lat, p.lon, "amap", age);
            } else if (log) {
                hub.logPublic("WEA", p.valid() ? "跳过高德位置 年龄=" + age + "ms" : "暂无高德位置");
            }
        }
        if (amap != null && amap.ageMs <= AMAP_PRIORITY_MS) return amap;
        Position gps = systemPosition(LocationManager.GPS_PROVIDER, log);
        if (amap != null && (gps == null || amap.ageMs <= gps.ageMs)) return amap;
        if (gps != null) return gps;
        return systemPosition(LocationManager.NETWORK_PROVIDER, log);
    }

    Location lastKnown(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) {
            Location recent = Heading.recentGpsFix();
            if (recent != null) return recent;
        }
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        return lm == null ? null : lm.getLastKnownLocation(provider);
    }

    private Position systemPosition(String provider, boolean log) {
        Location fix;
        try {
            fix = lastKnown(provider);
        } catch (SecurityException denied) {
            diagStatus = provider + " 无定位权限";
            if (log) hub.logPublic("WEA", provider + " 无定位权限");
            return null;
        } catch (RuntimeException unavailable) {
            diagStatus = provider + " 定位服务不可用";
            if (log) hub.logPublic("WEA", provider + " 定位服务不可用");
            return null;
        }
        if (fix == null) {
            diagStatus = provider + " 暂无位置";
            if (log) hub.logPublic("WEA", provider + " 暂无位置");
            return null;
        }
        long age = locationAgeMs(fix);
        float accuracy = fix.getAccuracy();
        String reason = null;
        if (!validCoordinates(fix.getLatitude(), fix.getLongitude())) reason = "坐标无效";
        else if (age < 0 || age > LOC_FRESH_MS) reason = "时间无效或已过期";
        else if (fix.hasAccuracy() && !(accuracy >= 0 && accuracy <= MOVE_METERS)) reason = "精度不足";
        else if (!fix.hasAccuracy() && LocationManager.NETWORK_PROVIDER.equals(provider)) reason = "缺少精度";
        if (reason != null) diagStatus = provider + " 跳过：" + reason + "（年龄 " + (age / 1000L) + "s）";
        if (log) {
            hub.logPublic("WEA", provider + " 年龄=" + age + "ms 精度="
                    + (fix.hasAccuracy() ? accuracy + "m" : "未知") + (reason == null ? " 可用" : " 跳过：" + reason));
        }
        if (reason != null) return null;
        return new Position(fix.getLatitude(), fix.getLongitude(), provider, age);
    }

    // 部分 MTK 固件把 GPS 日期映射到 1024 周前。只在完全缺少开机时间戳时使用日期。
    static long locationAgeMs(Location fix) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 17) {
                Object value = Location.class.getMethod("getElapsedRealtimeNanos").invoke(fix);
                if (value instanceof Long) {
                    long stamp = ((Long) value).longValue();
                    if (stamp < 0) return -1L;
                    if (stamp > 0) return SystemClock.elapsedRealtime() - stamp / 1000000L;
                }
            }
        } catch (Exception ignored) {
            // API 17 以上但 ROM 未实现该方法时，继续使用受限的墙钟兜底。
        }
        long stamp = fix.getTime();
        long now = System.currentTimeMillis();
        if (stamp <= 0 || !CarClock.isValid(now) || stamp > now) return -1L;
        return now - stamp;
    }

    private static boolean validCoordinates(double lat, double lon) {
        return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 && (lat != 0 || lon != 0);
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

    private boolean parseWeather(String body, String city, DataHub.Weather w) {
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
            return w.ok() && !"null".equals(w.text);
        } catch (Throwable t) {
            Log.w(TAG, "天气数据格式异常");
            return false;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            float value = Float.parseFloat(s.trim());
            if (Float.isNaN(value) || Float.isInfinite(value)) return def;
            return (int) value;
        } catch (Throwable t) {
            return def;
        }
    }

    /* ---------- HTTP ---------- */

    /** 白名单校验：只允许 https://www.amap.com/service/*（防止被改写成内网/明文地址）。 */
    private static boolean allowedUrl(String url) {
        try {
            URL u = new URL(url);
            return "https".equalsIgnoreCase(u.getProtocol())
                    && AMAP_HOST.equalsIgnoreCase(u.getHost())
                    && u.getPath() != null && u.getPath().startsWith("/service/");
        } catch (Throwable t) {
            return false;
        }
    }

    String httpGet(String url) {
        String body = tryGet(url, false);
        if (body == null && url.startsWith("https://")) {
            // API 19 的 HttpsURLConnection 默认只谈到 TLSv1.0，个别网关会拒；这里补一枪 TLSv1.2
            body = tryGet(url, true);
        }
        return body;
    }

    private String tryGet(String url, boolean forceTls12) {
        if (!allowedUrl(url)) {
            Log.w(TAG, "天气请求被拒绝（非 HTTPS 白名单地址）");
            return null;
        }
        HttpURLConnection c = null;
        InputStream in = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(CONNECT_TIMEOUT);
            c.setReadTimeout(READ_TIMEOUT);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            /* 安全：禁止跟随重定向（防止被 30x 引到 HTTP 或内网地址），3xx 直接按失败处理。 */
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            if (forceTls12 && c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
                sc.init(null, null, null);
                ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(sc.getSocketFactory());
            }
            int code = c.getResponseCode();
            if (code != 200) {
                Log.w(TAG, "天气服务 HTTP " + code);
                return null;
            }
            in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                /* 安全：响应体上限，避免异常大响应一次分配大内存（3GB 车机上会形成峰值）。 */
                if (total > MAX_RESPONSE_BYTES) {
                    Log.w(TAG, "天气响应超过 " + MAX_RESPONSE_BYTES + " 字节，已丢弃");
                    return null;
                }
                bo.write(buf, 0, n);
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Log.w(TAG, "天气连接失败 " + t.getClass().getSimpleName());
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (c != null) c.disconnect();
        }
    }

    /* ---------- 缓存（跨重启） ---------- */

    private void persistCache(DataHub.Weather w, boolean manual) {
        try {
            JSONObject o = new JSONObject();
            o.put("source", w.source);
            o.put("adcode", w.adcode);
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
            prefs.setWeatherCache(manual, o.toString());
        } catch (org.json.JSONException e) {
            hub.logPublic("WEA", "缓存写入失败");
        }
    }

    private void restoreCache(long now) {
        int manual = manualCityAdcode();
        String json = prefs.getWeatherCache(manual > 0);
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(json);
            DataHub.Weather w = new DataHub.Weather();
            w.source = o.optString("source", "");
            w.adcode = o.optInt("adcode", 0);
            w.city = o.optString("city", "");
            w.text = o.optString("text", "");
            w.temp = o.optInt("temp", Integer.MIN_VALUE);
            w.fetchedAtMs = o.optLong("at", 0L);
            if (!w.ok() || w.city.isEmpty() || !CarClock.isValid(w.fetchedAtMs)
                    || w.fetchedAtMs > now || now - w.fetchedAtMs >= STALE_MS) {
                hub.logPublic("WEA", "跳过过期或无效天气缓存");
                return;
            }
            if (manual > 0) {
                if (w.source.isEmpty() && manual == prefs.legacyWeatherAdcode()
                        && w.city.equals(manualCityName())) {
                    w.source = "manual";
                    w.adcode = manual;
                }
                if (!"manual".equals(w.source) || manual != w.adcode) return;
            } else if (w.adcode <= 0 || !("gps".equals(w.source) || "amap".equals(w.source)
                    || "network".equals(w.source))) {
                // 旧版可能缓存了运营商出口城市，只在设置页提示用户核对。
                hub.weather.failMsg = "待定位（旧天气 " + w.city + " " + w.temp + "°）";
                hub.logPublic("WEA", "旧天气来源未核实，等待本机定位");
                return;
            }
            w.code = o.optInt("code", -1);
            w.tempMax = o.optInt("tmax", Integer.MIN_VALUE);
            w.tempMin = o.optInt("tmin", Integer.MIN_VALUE);
            w.windDir = o.optString("wind", "");
            w.windPower = o.optString("power", "");
            w.reportTime = o.optString("rt", "");
            w.updatedMs = SystemClock.elapsedRealtime() - (now - w.fetchedAtMs);
            w.cached = true;
            hub.weather.copyFrom(w);
            hub.logPublic("WEA", "恢复缓存 来源=" + w.source + " adcode=" + w.adcode);
        } catch (org.json.JSONException e) {
            hub.logPublic("WEA", "忽略损坏的天气缓存");
        }
    }
}
