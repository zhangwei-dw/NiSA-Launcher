package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import io.github.ybshayu.ns.HsaeService;
import io.github.ybshayu.ns.recv.A2dpMusicReceiver;
import io.github.ybshayu.ns.recv.ANaviReceiver;
import io.github.ybshayu.ns.binder.BtMusicClient;
import io.github.ybshayu.ns.binder.RadioClient;
import io.github.ybshayu.ns.binder.SourceClient;
import io.github.ybshayu.ns.binder.UsbMusicClient;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Central data bus. Receivers and Binder callbacks write snapshots here and
 * notify domain listeners - always on the main thread. The UI layer knows
 * nothing about broadcasts or Binders, only about DataHub.
 *
 * All field names below were verified against the 0910 real-car log
 * (8397 lines, probe-20260910-153227.txt).
 */
public final class DataHub {

    private static DataHub sInstance;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    /* P0-3：高德广播解析专用后台线程（仅做解析，状态更新仍 post 回主线程）。 */
    private android.os.HandlerThread rxThread;
    private Handler rxHandler;
    /* P0-5：车况/诊断/设置三个 Binder 轮询共用一个后台线程（主线程不再做同步 Binder 调用）。 */
    private android.os.HandlerThread pollThread;
    private Handler pollHandler;

    // ---------------------------------------------------------------- data

    /** 60073 traffic light. status: 1 red / 4 green / -1 invalid. */
    public static final class TrafficLight {
        public int status = -99;
        public int redLeft, greenLast, dir, waitRound;
        public long updatedMs;
        private long countdownAt;
        private long settleUntil;
        public boolean routeBacked;
        public int framesRoute, framesCruise;

        /* v3.9.3：补丁帧统计。
         *
         * 2026-12 换上「已导入巡航补丁」的改签名高德后，巡航时也会收到 60073，
         * 但这条广播和导航时高德自己发的是**同一个 KEY_TYPE**，NiSA 侧混在一起
         * 收。若两路同时到达且灯态不同，界面就会跳变——而旧日志根本区分不了。
         *
         * 判据：补丁帧一定带 lightsData（原包从不发）。所以
         *   framesPatched > 0  改包补丁生效
         *   framesVanilla > 0  原厂广播仍在（导航态），两路并存
         *   conflictCount      两路灯态打架的次数
         */
        public int framesPatched, framesVanilla, conflictCount;
        public int sourceSwitches;
        public int prevFrameDirection;
        /** 最近一帧补丁帧的灯数（lightsCount），-1 表示还没见过补丁帧。 */
        public int lastPatchedCount = -1;
        /** 最近一次补丁帧的 lightsData 原文（已解析失败时保留原文便于排查）。 */
        public String lastPatchedJson;
        /** 上一帧来源，用来识别「两路交替」而不是「两路同时」。 */
        public boolean lastFramePatched;
        /** 上一帧灯态，冲突判定用。 */
        public int prevStatus = -99;
        public long prevStatusAt;
        /* v3.10.0：改包补丁的 60073 走 CameraLightInfo 协议：
         * status 0=红、1/2=绿（原厂导航帧则是 1=红、4=绿），dir 1/2/3=左/直/右。
         * 补丁帧带 lightsData，必须和原厂帧分开解析，不能再把 1 当成红灯。 */
        public TrafficSignal[] patchSignals = TrafficSignal.EMPTY;
        public boolean patched;
        // 灯灭（status=-99）或引导段切换的时刻，UI 拿它做极短冷却。
        // v2.1.7：实车统计（66 次过路口）证明下一盏灯中位 2.5 秒就到，
        // 原来的 8 秒冷却会把 97% 的「下一个路口」吞掉，现降为 1 秒，
        // 只压掉亚秒级翻回。见 tlVisible()。
        public long clearedAt;

        /**
         * v3.3.3: 6 s was shorter than the gap between frames on this car
         * (60073 arrives 13~64 times a minute, i.e. up to 4.6 s apart), so the
         * lamp kept vanishing mid-count. It now stays up until the countdown
         * runs out or a new state arrives.
         *
         * v3.5.7: tightened 20 s -> 10 s. The old window kept a far lamp on
         * screen long after its crossing was behind us (user report 1A:
         * "a light where there is none"). 10 s still covers the observed
         * 4.6 s worst-case frame gap.
         */
        public boolean fresh() {
            return updatedMs > 0 && SystemClock.elapsedRealtime() - updatedMs < TrafficLightMux.MAX_AGE_MS;
        }

        /**
         * v3.3.3: countdown derived from the last frame minus the time since,
         * so the number ticks locally every second instead of jumping every
         * time a frame lands. Previously the raw value was shown as-is, which
         * is why a 5 s old frame displayed a 5 s old number.
         *
         * v3.5.6: green phase now shows its full remaining time, not just the
         * 3 s tail. 20260917 real-car logs proved greenLightLastSecond is
         * a constant 3 while redLightCountDownSeconds ticks the CURRENT phase
         * down (green 18->2 then red): during green, base on redLeft (falling
         * back to greenLast when a frame carries 0).
         *
         * v3.5.7: subtract a 3 s lead. The user measured our countdown running
         * ~3 s behind Amap's own display repeatedly (1B) - the 60073 payload
         * carries the phase length, not Amap's displayed remainder. A constant
         * 3 s offset is the real-car calibration.
         */
        public int leftNow() {
            if (!fresh() || (status != 1 && status != 4)) return 0;
            int base = status == 4 && redLeft <= 0 ? greenLast : redLeft;
            if (patched) base = patchSignals.length == 0 ? 0 : patchSignals[0].seconds;
            long start = countdownAt > 0 ? countdownAt : updatedMs;
            long elapsed = (SystemClock.elapsedRealtime() - start) / 1000;
            int lead = patched ? 0 : TrafficLightMux.STANDARD_LEAD_SECONDS;
            return (int) Math.max(0, base - elapsed - lead);
        }
    }


    /** v3.3.3: 13011 TMC segment - traffic conditions on the route ahead. */
    public static final class TmcSeg {
        public int number;
        public int distance;
        public int percent;
        public int status;
    }

    public static final class Tmc {
        public boolean enabled;
        public int finishDis = -1, residualDis = -1, totalDis = -1;
        public TmcSeg[] segs = new TmcSeg[0];
        public long updatedMs;

        public boolean fresh() {
            return SystemClock.elapsedRealtime() - updatedMs < 60000;
        }
    }

    /** 10001 navigation guide (also delivered while cruising). */
    public static final class Guide {
        public volatile long amapGeneration; // 仅在更换高德安装包时改变，短暂断流不影响它
        public String curRoad = "";
        public String nextRoad = "";
        public String nextNextRoad = "";
        public int icon = -1, newIcon = -1, nextNextIcon = -1;
        public int segRemainDis = -1, segRemainTime = -1;
        public int routeRemainDis = -1, routeRemainTime = -1;
        public int limitedSpeed, cameraDist = -1, cameraType = -1, cameraSpeed = -1;
        public int curSpeed = -1;
        public int direction = -1;      // CAR_DIRECTION (heading, for turn debugging)
        /* ---- v1.9.11: 接入 10001 的额外字段（原来没接的三个）---- */
        public int routeAllDis = -1, routeAllTime = -1;  // ROUTE_ALL_DIS/TIME 全程里程·时间
        public int roundaboutNum = 0;                    // ROUNG_ABOUT_NUM 环岛第几个出口（1~10）
        public long updatedMs;
        public boolean fresh() {
            return updatedMs > 0 && SystemClock.elapsedRealtime() - updatedMs < 30000;
        }
        public boolean hasRoute() {
            return fresh() && routePresent(routeRemainDis, routeAllDis, routeRemainTime,
                    icon, segRemainDis, nextRoad);
        }
        private static boolean routePresent(int distance, int total, int time, int icon,
                                            int segment, String next) {
            if (distance > 0) return true;
            if (icon <= 0 || icon == 15) return false;
            return total > 0 || (distance < 0 && (time > 0 || (segment > 0 && n(next).length() > 0)));
        }
        public String currentRoad() {
            if (cruiseRoadFresh() && cruiseRoad.length() > 0
                    && (cruiseRoadAt >= updatedMs || curRoad.length() == 0)) return cruiseRoad;
            return fresh() ? curRoad : "";
        }
        // ---- v2.6.0: cruise-mode extras (60021 + 10019, real-car verified) ----
        public String cruiseRoad = "";  // 60021 curRoadName; cruises only
        public long cruiseRoadAt;
        public int amapState = -1;      // 40 is an alive signal, also seen during navigation.
        public long amapStateAt;
        private long lastCruiseAt;
        /** Recent cruise activity. An actual route takes precedence over this signal. */
        public boolean cruiseActive() {
            return lastCruiseAt > 0 && SystemClock.elapsedRealtime() - lastCruiseAt < 60000;
        }
        /**
         * 最近收到过 60021 巡航帧（**只看时间戳**）。
         *
         * 判据只负责时间戳，**空路名由调用点自己判断**；本项目的调用点都带长度检查。
         */
        public boolean cruiseRoadFresh() {
            return cruiseRoadAt > 0 && SystemClock.elapsedRealtime() - cruiseRoadAt < 30000;
        }
        /** Camera/e-eye warning still worth showing (cruise + navigation). */
        public boolean cameraFresh() {
            return cameraDist >= 0
                    && SystemClock.elapsedRealtime() - updatedMs < 30000;
        }
    }

    /** 13012 lane row. trafficLaneType: -1 invalid / 0 straight / rest TBD on car. */
    public static final class Lane {
        public int number, type = -1;
        public int backIcon = -1;   // drive_way_lane_Back_icon (real turn icon, v2.4.0)
        public boolean advised;
        public long updatedMs;
    }

    /** Bluetooth music, dual channel (A2DP broadcast + BTMusic binder). */
    public static final class Music {
        public String lyricLine = "";
        public String title = "", artist = "", album = "";
        public long durationMs;
        public boolean playing;
        public long trackStartMs;   // for progress estimation
        public long playedMs;       // accumulated while playing
        public long lastPauseMs;
        // v3.5.6: last time ANY AVRCP metadata landed. BluetoothAdapter.isEnabled()
        // reports false on this head unit even while BT music streams (20260917
        // real-car logs), so ConnectivityProvider falls back to this as a live proof.
        public long lastMetaAt;

        /* ---- v2.8.0 多音源 ----
         * music 这个对象永远是「蓝牙槽」，由 A2dpMusicReceiver / BtMusicClient 写，
         * 那些方法一行都没改。USB 和收音机各自是独立对象（usbSlot / radioSlot），
         * 由 arbitrate() 决定 hub.now 指向谁。
         * 绝不让 USB/FM 写 music —— 会污染 ConnectivityProvider 的 lastMetaAt
         * 和 ScenarioEngine 的 playing 判断。 */
        public int source = 4;          // SourceClient.SRC_BT_MUSIC（蓝牙槽的固定值）
        public int band = -1;           // FM: 1=AM1 2=AM2 3=FM1 4=FM2 5=FM3
        public double freq = -1;        // FM: 90.5
        public boolean stereo;          // FM: 立体声（Client 层已做 3 秒滞回压抖）
        public long presetIndex = -1;   // FM: 预设位序
        /** >=0 表示有真实进度（USB），-1 表示沿用蓝牙那套「playedMs + 流逝时间」估算。 */
        public long realPosMs = -1;

        /**
         * v2.9.7：5 行歌词窗口（USB 本地 LRC 专用；下标 2 = 当前句，前后为空串补位），
         * 由 lyricDoc 生成，null 表示没有多行歌词（蓝牙单句 / 无 LRC）。
         * 极简音乐卡据此画 5 行滚动+中间高亮。
         */
        public volatile String[] lyricWindow = null;

        /* ---- USB 本地歌词（上游 v1.0.7 融合）：只挂在 usbSlot 上，蓝牙继续用 lyricLine ---- */
        public LyricDocument lyricDoc;
        /** 当前高亮行；-1 表示还没到第一句或没有歌词。 */
        public int lyricIndex = -1;
        /** 用户调整量，正数 = 歌词提前显示。 */
        public int lyricOffsetMs;
        public boolean lyricLoading;
        public boolean lyricManual;
        public String lyricStatus = "";
        public String lyricPath = "";
        /** 文档/索引/状态变化时递增，UI 用来避免无谓重建。 */
        public long lyricRevision;

        /**
         * v2.9.16：USB 本地专辑封面（从 U 盘 MP3 内嵌 ID3 APIC 提取，换歌后台解码一次，
         * 主线程只查 LRU 缓存）；null = 没有封面 / 非 USB 源，UI 回退默认音符。
         */
        public volatile Bitmap cover = null;

        public boolean hasData() {
            return title.length() > 0 || lyricLine.length() > 0;
        }
        public int progressSec() {
            if (realPosMs >= 0) {
                long cap = durationMs > 0 ? durationMs : realPosMs;
                return (int) (Math.min(realPosMs, Math.max(0, cap)) / 1000L);
            }
            if (durationMs <= 0) return 0;
            long ms = playing
                    ? playedMs + (SystemClock.elapsedRealtime() - trackStartMs)
                    : playedMs;
            return (int) Math.min(durationMs, Math.max(0, ms)) / 1000;
        }
    }

    /** Vehicle bus snapshot (binder callbacks + polling fallback). */
    public static final class Car {
        public int speed = -1, rpm = -1, fuelPercent = -1, avgFuel = -1;
        public int batteryPercent = -1, gear = -1, parkState = -1;
        public long totalMileage = -1;
        public boolean[] doors = new boolean[5];
        public boolean ign, acc;
        public boolean beamLight, highBeam, rearLight, frontFog;
        public boolean illKnown;      // true once an ILL frame arrived
        public boolean serviceOnline;
        public long updatedMs;

        // ---- v2.4.0: diagnose channel (IBINDER_DIAGNOSE) ----
        public int[] diagDoors = {-1, -1, -1, -1, -1}; // FL,FR,RL,RR,trunk raw
        public int lights = -1;                      // raw lights bitfield
        public boolean diagOnline, doorsKnown;

        /** 诊断灯光优先，只有收到过 ILL 才能用它推断开关状态。 */
        private synchronized Boolean headlightsOn() {
            if (lights >= 0) return lights != 0;
            if (illKnown) return beamLight || rearLight || frontFog;
            return null;
        }
    }

    /**
     * 天气快照（高德官网接口，见 {@link WeatherProvider}）。
     *
     * 车机上的规矩：**没有数据就整段隐藏**，不做 `--` 占位；
     * 超过 12 小时没更新过的旧数据也不显示——宁可空着，不能拿昨天的天气糊弄人。
     */
    public static final class Weather {
        public String city = "";
        public String text = "";          // 晴 / 多云 / 阴 / 小雨…
        public int code = -1;             // 高德 weather_code（决定图标）
        public int temp = Integer.MIN_VALUE;
        public int tempMax = Integer.MIN_VALUE, tempMin = Integer.MIN_VALUE;
        public String windDir = "", windPower = "";
        public String reportTime = "";    // 接口给的数据时间
        // 按开机计时折算的获取时刻。上次开机保存的缓存可以早于本次开机（负数）。
        public long updatedMs = Long.MIN_VALUE;
        public long fetchedAtMs;          // 本地取到的时刻（墙钟，跨重启判过期）
        public boolean loading;
        public String failMsg = "";
        public int adcode;
        public String source = "";
        public boolean cached;

        /** 有可显示的天气内容。 */
        public boolean ok() {
            return text != null && text.length() > 0 && temp != Integer.MIN_VALUE;
        }

        public String unavailableHint() {
            if (loading) return "天气获取中…";
            if (WeatherProvider.WAIT_CLOCK.equals(failMsg)) return failMsg;
            if (WeatherProvider.WAIT_POSITION.equals(failMsg)) return "等待定位 · 点此重试";
            if (WeatherProvider.NO_NETWORK.equals(failMsg)) return "等待联网 · 点此重试";
            return "暂无天气 · 点此重试";
        }

        /** 还值得显示（数据没过期）。 */
        public boolean usable() {
            return usableAt(System.currentTimeMillis(), SystemClock.elapsedRealtime());
        }

        boolean usableAt(long now, long elapsedMs) {
            if (!ok()) return false;
            // 系统日期回跳时，只沿用本进程已经核实过有效期的快照。
            if (!CarClock.isValid(now) || !CarClock.isValid(fetchedAtMs)) {
                if (updatedMs == Long.MIN_VALUE) return false;
                long elapsed = elapsedMs - updatedMs;
                return elapsed >= 0 && elapsed < WeatherProvider.STALE_MS;
            }
            return now >= fetchedAtMs && now - fetchedAtMs < WeatherProvider.STALE_MS;
        }

        /** 主线程一次发布完整天气，所有页面共享同一份快照。 */
        void copyFrom(Weather other) {
            city = other.city;
            text = other.text;
            code = other.code;
            temp = other.temp;
            tempMax = other.tempMax;
            tempMin = other.tempMin;
            windDir = other.windDir;
            windPower = other.windPower;
            reportTime = other.reportTime;
            updatedMs = other.updatedMs;
            fetchedAtMs = other.fetchedAtMs;
            failMsg = other.failMsg;
            adcode = other.adcode;
            source = other.source;
            cached = other.cached;
        }

        public void clear() {
            copyFrom(new Weather());
            loading = false;
        }
    }

    /** Connectivity strip state. */
    public static final class Conn {
        public boolean wifi, hotspot, bluetooth;
        public String phoneName = "";
        public boolean phoneConnected;
        public int phoneBattery = -1; // BT_PHONE on car only; -1 = unknown
    }

    public final TrafficLight tl = new TrafficLight();
    public final Tmc tmc = new Tmc();
    public final Guide guide = new Guide();
    public volatile Lane[] lanes = new Lane[0];
    /** v1.9.29：车道帧到达时的引导段快照（见 {@link #laneLive(boolean)}）。 */
    public volatile String laneCurRoad = "", laneNextRoad = "";
    private boolean laneRouteBacked, laneRouteKnown;
    private static final long GUIDE_BATCH_MS = 100;
    // 12-23 路口：巡航先到 23/98 ms，导航先到 232 ms。与旧引导去重分开计时。
    private static final long LANE_GUIDE_BATCH_MS = 500;
    private static final long LANE_UNAVAILABLE_GRACE_MS = 1500;
    private static final long ROUTE_END_GRACE_MS = 1500;
    private long routeStartedAt, routeEndedAt;
    private boolean laneAwaitingGuide;
    private long laneUnavailableAt;
    private int laneFrames, laneValidFrames, laneDisabledFrames, laneInvalidFrames;
    private final TrafficLightMux trafficLightMux = new TrafficLightMux();
    private String lastNavigationPresentation = "";
    private String amapWindow = "未知";
    private String amapGuidance = "未知";

    /**
     * v1.9.30：高德 10001 里的车辆经纬度（CAR_LATITUDE/CAR_LONGITUDE）。
     *
     * <p>天气跟随城市优先用它：高德自己就在用这个位置，与高德的城市查询使用同一坐标系。
     * 保存快照。天气正在等待定位时，新位置可触发一次检查。
     */
    public static final class CarPos {
        public double lat = Double.NaN, lon = Double.NaN;
        public long updatedMs;
        public boolean valid() {
            return updatedMs > 0 && !Double.isNaN(lat) && !Double.isNaN(lon)
                    && (lat != 0 || lon != 0);
        }
    }
    public final CarPos carPos = new CarPos();
    public final Music music = new Music();
    /**
     * v2.8.0：USB 音乐槽。独立对象，<b>绝不写 music</b>。
     * 数据由 UsbMusicClient 的回调屯在它自己的缓存里，这里每秒同步一次。
     */
    public final Music usbSlot = new Music();
    /** v2.9.6：上一首记过 LRC 匹配日志的歌名（换歌才记一次，防刷日志）。 */
    private String lastLrcLogged = "";
    /** v2.8.0：收音机槽。数据由 RadioClient 的 IRadioStateListener 驱动。 */
    public final Music radioSlot = new Music();
    /**
     * v2.8.0：<b>当前该显示的槽</b>，UI 一律读它。
     *
     * <p>音源是蓝牙时它就是 {@link #music} 本身（<b>同一引用，零拷贝</b>），
     * 所以蓝牙路径的行为和改动前完全一致。切到 USB/FM 时指向对应槽。
     * 之所以必须这样：实测音源切到 FM 后，USB 的进度回调仍每秒推 2 次，
     * 按「谁推数据就显示谁」写会永远卡在上一首。
     */
    public volatile Music now = music;
    /** v2.8.0：上一次仲裁出来的音源（SourceConst.App ordinal）。三键按它分发。 */
    private int curSource = 4;
    public final Car car = new Car();
    public final Conn conn = new Conn();
    public final CarClock clock = new CarClock();
    public final Weather weather = new Weather();

    // ---------------------------------------------------------------- listeners

    public interface NavListener { void onNav(); }
    public interface MusicListener { void onMusic(); }
    public interface CarListener { void onCar(); }
    public interface ConnListener { void onConn(); }

    private final CopyOnWriteArrayList<NavListener> navLs = new CopyOnWriteArrayList<NavListener>();
    private final CopyOnWriteArrayList<MusicListener> musicLs = new CopyOnWriteArrayList<MusicListener>();
    private final CopyOnWriteArrayList<CarListener> carLs = new CopyOnWriteArrayList<CarListener>();
    private final CopyOnWriteArrayList<ConnListener> connLs = new CopyOnWriteArrayList<ConnListener>();

    private ANaviReceiver naviReceiver;
    private A2dpMusicReceiver a2dpReceiver;
    private VehicleProvider vehicleProvider;
    private ConnectivityProvider connectivity;
    private AirProvider airProvider;
    private DiagnoseProvider diagnoseProvider;
    private SettingsProvider settingsProvider;
    private WeatherProvider weatherProvider;
    private Prefs prefs;
    private final NaviVolumeBridge naviVolumeBridge;
    private boolean started;

    // music de-bounce (v2.4.0: dual channels used to flap the title every few
    // seconds because BTM fields were space-truncated - see handleBtEvent)
    private String lastLyricLine = "";
    private String prevTitle = "";
    private long lastTrackChangeAt;
    private long lastBtLogAt;

    /* USB 歌词后台匹配（上游 v1.0.7 融合）：磁盘 I/O 在 lyricExecutor，
     * 结果 post 回主线程；arbitrate 每秒只重算一次当前行。 */
    private LyricRepository lyricRepository;
    private ExecutorService lyricExecutor;
    private String usbLyricKey = "";
    private int usbLyricToken;
    private long usbLyricAttemptAt;

    // AUTONAVI KEY_TYPE histogram (dump every 60 s - settles the cruise-mode
    // traffic-light mystery by showing exactly what Amap broadcasts)
    private final java.util.HashMap<Integer, Integer> keyTypeCounts =
            new java.util.HashMap<Integer, Integer>();
    private int anaviTotal;

    private DataHub(Context c) {
        ctx = c.getApplicationContext();
        prefs = new Prefs(ctx);
        /* v2.9.18：开机即还原 USB 随机播放偏好，配合 ensureUsbShuffle 在 U 盘挂载后补发。 */
        usbShuffleOn = prefs.getUsbShuffle();
        naviVolumeBridge = new NaviVolumeBridge(ctx, prefs.getNaviVoiceVolumeFollow());
        lyricRepository = new LyricRepository(ctx, prefs);
        ensureLyricExecutor();
    }

    public static synchronized DataHub get(Context c) {
        if (sInstance == null) sInstance = new DataHub(c);
        return sInstance;
    }

    public void start() {
        if (started) return;
        started = true;
        VehicleProvider.AppCtx.set(ctx);

        naviReceiver = new ANaviReceiver(this);
        a2dpReceiver = new A2dpMusicReceiver(this);
        /* P0-3：解析放后台线程（主线程只触发 Bundle 解包并收快照）。 */
        try {
            rxThread = new android.os.HandlerThread("nisa-nav-rx");
            rxThread.start();
            rxHandler = new Handler(rxThread.getLooper());
            naviReceiver = new ANaviReceiver(this, rxHandler, main);
        } catch (Throwable ignored) {
            rxThread = null;
            rxHandler = null;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(ANaviReceiver.ACTION);
        try {
            ctx.registerReceiver(naviReceiver, filter);
        } catch (Throwable failure) {
            fl().log("ANAVI", "高德广播注册失败 " + failure);
        }
        IntentFilter musicFilter = new IntentFilter();
        musicFilter.addAction(A2dpMusicReceiver.ACTION_METADATA);
        musicFilter.addAction(A2dpMusicReceiver.ACTION_PLAYSTATUS);
        try {
            ctx.registerReceiver(a2dpReceiver, musicFilter);
        } catch (Throwable failure) {
            fl().log("BTM", "音乐广播注册失败 " + failure);
        }

        vehicleProvider = new VehicleProvider(this, main, pollHandler());
        vehicleProvider.start();
        connectivity = new ConnectivityProvider(this, main);
        // v3.7.0: re-arm 计划任务 alarms on every start (boot path included)
        connectivity.start();
        airProvider = new AirProvider(this, main);
        airProvider.start();
        diagnoseProvider = new DiagnoseProvider(this, main, pollHandler());
        diagnoseProvider.start();
        settingsProvider = new SettingsProvider(this, main, pollHandler());
        settingsProvider.start();
        // 天气：高德官网接口，无 key；有网才取，取不到就整段隐藏
        weatherProvider = new WeatherProvider(this, main);
        weatherProvider.start();
        connectBtMusic();
        connectExtraSources();
        main.postDelayed(keyTypeDump, 60000);
        main.postDelayed(navigationTick, 1000);
        /* v2.1.5：服务层看门狗（首次巡检在 30 秒后，给各 provider 自己连接的时间） */
        main.removeCallbacks(healthTick);
        main.postDelayed(healthTick, HEALTH_MS);
    }

    /** P0-5：懒创建共享轮询线程（车况/诊断/设置三个 Provider 共用一个后台串行 Handler）。 */
    private synchronized Handler pollHandler() {
        if (pollHandler == null) {
            pollThread = new android.os.HandlerThread("nisa-poll");
            pollThread.start();
            pollHandler = new Handler(pollThread.getLooper());
        }
        return pollHandler;
    }

    private final Runnable keyTypeDump = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            synchronized (keyTypeCounts) {
                fl().log("ANAVI", "60s 关键帧 10001=" + keyCount(10001)
                        + " 60021=" + keyCount(60021) + " 60073=" + keyCount(60073)
                        + " 13012=" + keyCount(13012) + " 总数=" + anaviTotal);
                if (anaviTotal > 0) {
                    StringBuilder sb = new StringBuilder();
                    java.util.List<java.util.Map.Entry<Integer, Integer>> list =
                            new java.util.ArrayList<java.util.Map.Entry<Integer, Integer>>(
                                    keyTypeCounts.entrySet());
                    java.util.Collections.sort(list,
                            new java.util.Comparator<java.util.Map.Entry<Integer, Integer>>() {
                                @Override
                                public int compare(java.util.Map.Entry<Integer, Integer> a,
                                                   java.util.Map.Entry<Integer, Integer> b) {
                                    return b.getValue() - a.getValue();
                                }
                            });
                    int shown = 0;
                    for (java.util.Map.Entry<Integer, Integer> e : list) {
                        if (shown++ > 0) sb.append(' ');
                        sb.append(e.getKey()).append('x').append(e.getValue());
                        if (shown >= 12) break;
                    }
                    fl().log("ANAVI", "60s KEY_TYPE 直方图 (总" + anaviTotal + "): " + sb);
                    synchronized (tl) {
                        fl().log("TL", "帧来源 有路线=" + tl.framesRoute
                                + " 无路线=" + tl.framesCruise
                                + " 当前" + (tl.routeBacked ? "有路线" : "无路线"));
                        /* v3.9.3：补丁生效情况 + 双路冲突。
                         * 一行看完：补丁帧有没有涨、原厂帧还在不在、打架几次。 */
                        fl().log("TLP", "多灯协议帧=" + tl.framesPatched
                                + " 标准单灯帧=" + tl.framesVanilla
                                + " 来源交替=" + tl.sourceSwitches
                                + " 按导航方向推断冲突=" + tl.conflictCount
                                + " 最近灯数=" + tl.lastPatchedCount
                                + " 高德状态=" + guide.amapState
                                + " 高德窗口=" + amapWindow + " 最近引导状态=" + amapGuidance);
                    }
                    keyTypeCounts.clear();
                    anaviTotal = 0;
                }
            }
            logNavigationPresentation(true);
            main.postDelayed(this, 60000);
        }
    };

    private int keyCount(int keyType) {
        Integer count = keyTypeCounts.get(Integer.valueOf(keyType));
        return count == null ? 0 : count.intValue();
    }

    private final Runnable navigationTick = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            refreshAmapGeneration();
            checkBackgroundSetting();
            if (refreshTrafficLightSelection()) notifyNav();
            logNavigationPresentation(false);
            main.postDelayed(this, 1000);
        }
    };

    /** Called by ANaviReceiver for every AUTONAVI broadcast. */
    public void countKeyType(int keyType) {
        synchronized (keyTypeCounts) {
            Integer c = keyTypeCounts.get(Integer.valueOf(keyType));
            keyTypeCounts.put(Integer.valueOf(keyType),
                    Integer.valueOf(c == null ? 1 : c.intValue() + 1));
            anaviTotal++;
        }
    }

    private BtMusicClient btMusic;

    /* ---- v2.8.0 多音源 ---- */
    private RadioClient radioClient;
    private UsbMusicClient usbClient;
    private SourceClient sourceClient;
    /** FM 没有"是否在播"的可靠查询，用本地 toggle 记一个。 */
    private boolean radioPlaying = true;
    /** 音源仲裁周期。1 秒一次，和 refresh 同频。 */
    private static final long ARB_MS = 1000;
    /** 三个客户端的重连间隔（启动竞态兜底）。 */
    private static final long RECONNECT_MS = 10000;
    private long lastReconnectMs;
    /** v2.9.11：USB 看门狗节流 / 快照拉取节流 / 音源切换防连点。 */
    private long lastUsbWatchMs;
    private long lastUsbPullMs;
    private long lastSelectMs;
    /** v2.9.18：USB 随机播放偏好与自愈检查节流。 */
    private volatile boolean usbShuffleOn;
    private long lastShuffleCheckMs;
    private boolean wasUsbConnected;
    private long lastShuffleLogMs;

    /* v2.1.4：BTM 连接失败后的递增重试（2/5/10/30/60s，连上即停）。
     * 2026-10-25 实车：启动竞态导致 connect 拿到 null 后永不重试，
     * 上一曲/下一曲/暂停全天静默无效（日志 [BTM] 0 条）。 */
    private int btRetryIdx;
    private static final long[] BT_RETRY_DELAYS = {2000, 5000, 10000, 30000, 60000};

    private final Runnable btRetryTask = new Runnable() {
        public void run() {
            connectBtMusic();
        }
    };

    /** BTM binder = second lyrics channel + real progress + connection state.
     *  v2.1.4：connect 拿到 null（服务未发布）不再静默放弃——递增重试，每次尝试都写飞行日志。 */
    private void connectBtMusic() {
        if (btMusic != null) return;   // 已连上（重试任务的保护）
        try {
            btMusic = BtMusicClient.connect(new BtMusicClient.Listener() {
                @Override
                public void onEvent(String what, String detail) {
                    handleBtEvent(what, detail);
                }
            });
            if (btMusic == null) {
                scheduleBtRetry("Binder 未就绪（服务未发布）");
                return;
            }
            if (!btMusic.register()) {
                btMusic = null;
                scheduleBtRetry("Binder 注册失败");
                return;
            }
            btRetryIdx = 0;
            fl().log("BTM", "Binder 注册成功, connected=" + btMusic.isConnected());
        } catch (Throwable t) {
            btMusic = null;
            scheduleBtRetry("Binder 连接异常: " + t);
        }
    }

    /** v2.1.4：按 2/5/10/30/60s 递增重试，封顶 60s，连上即停。 */
    private void scheduleBtRetry(String reason) {
        long delay = BT_RETRY_DELAYS[Math.min(btRetryIdx, BT_RETRY_DELAYS.length - 1)];
        btRetryIdx++;
        fl().log("BTM", reason + " → " + (delay / 1000) + "s 后重试（第 " + btRetryIdx + " 次）");
        /* v2.1.5：保证同一时刻只有一个待重试。看门狗也会触发 connectBtMusic，
         * 两处各自 post 会让重试次数翻倍（2s 变 4 条链）。 */
        main.removeCallbacks(btRetryTask);
        main.postDelayed(btRetryTask, delay);
    }

    /* ==================================================================
     * v2.8.0：多音源（USB / 收音机）
     *
     * 两条铁律，来自实测而不是设计洁癖：
     *  1) USB 的 onTrackProgress 每秒推 2 次，只写 UsbMusicClient 的内部缓存，
     *     绝不 notify。取数在 arbitrate() 里每秒一次。否则就是每秒 2 次全量 refresh，
     *     384MB 车机上会把导航拖死（代码里早有"主线程被占满导致导航滞后"的记录）。
     *  2) 音源仲裁只能靠 getCurrentSource()，不能靠"谁在推数据"。
     *     实测音源切到 FM 后，USB 回调仍在推 —— 按推数据判定会永远卡在上一首。
     * ================================================================== */

    private void connectExtraSources() {
        connectSource();
        connectUsb();
        connectRadio();
        main.removeCallbacks(arbTick);
        main.postDelayed(arbTick, ARB_MS);
    }

    /**
     * 启动竞态兜底：车机上这几个服务经常比桌面晚发布，启动那一下连不上很正常。
     * 蓝牙那边有 2/5/10/30/60 的递增重试；这里简化成每 10 秒补一次（见 arbitrate）。
     * 失败不刷日志（否则每 10 秒一条把日志冲爆），只在连上时记一条。
     */
    private void connectSource() {
        if (sourceClient != null) return;
        try {
            sourceClient = SourceClient.connect();
            if (sourceClient != null) fl().log("SRC", "ISource 已连接");
        } catch (Throwable t) {
            sourceClient = null;
        }
    }

    private void connectUsb() {
        if (usbClient != null) return;
        try {
            UsbMusicClient c = UsbMusicClient.connect();
            if (c != null && c.register()) {
                usbClient = c;
                fl().log("USB", "binder 注册成功");
            } else {
                usbClient = null;
            }
        } catch (Throwable t) {
            usbClient = null;
        }
    }

    /** v2.9.11：按钮动作前确保 USB 客户端可用（不可用就立刻重连一次）。 */
    private boolean ensureUsb() {
        if (usbClient != null && usbClient.isAlive()) return true;
        usbClient = null;
        connectUsb();
        return usbClient != null && usbClient.isAlive();
    }

    /**
     * v2.9.11：USB 音乐看门狗——解决「开机后只显示 USB、没有歌名歌词、上一曲/播放/下一曲没反应」。
     *
     * <p>根因：桌面（HOME）比 UsbMedia 服务起得早，bind/register 那一枪可能落在了服务就绪之前
     * （或服务此后重启把监听丢了）：{@code usbClient != null} 所以重连块不再重试，
     * 但实际一个回调都收不到、控制 transact 也石沉大海。表现为音源是 USB、数据全空、按钮全哑。
     * <ul>
     *   <li>binder 死了 → 立即丢弃，让重连块重连；</li>
     *   <li>当前音源是 USB 但无曲目 → 每 2.5s 主动拉一次快照；超过 8s 仍然空 → 注销重建并重新注册；</li>
     *   <li>有曲目但回调静默超过 2.5s → 主动拉快照兜底（正常回调每秒 2 次时不会触发）。</li>
     * </ul>
     */
    private void usbWatchdog(long nowMs) {
        if (usbClient != null && !usbClient.isAlive()) {
            fl().log("USB", "binder 失效 → 重连");
            usbClient = null;
            lastReconnectMs = 0;
            lastUsbWatchMs = 0;
        }
        boolean usbActive = curSource == SourceClient.SRC_USB_MUSIC;
        if (!usbActive) {
            if (usbClient != null && usbClient.hasData()
                    && nowMs - usbClient.lastActivityAt() > 2500
                    && nowMs - lastUsbPullMs >= 2000) {
                lastUsbPullMs = nowMs;
                usbClient.refreshSnapshot();
            }
            return;
        }
        if (usbClient == null) {
            if (nowMs - lastUsbWatchMs >= 2000) {
                lastUsbWatchMs = nowMs;
                connectUsb();
            }
            return;
        }
        if (!usbClient.hasData()) {
            if (nowMs - lastUsbWatchMs >= 2500) {
                lastUsbWatchMs = nowMs;
                usbClient.refreshSnapshot();
                if (!usbClient.hasData() && nowMs - usbClient.registeredAt() > 8000) {
                    fl().log("USB", "注册后长时间收不到曲目 → 重新注册");
                    try {
                        usbClient.unregister();
                    } catch (Throwable ignored) {
                    }
                    usbClient = null;
                    connectUsb();
                }
            }
        } else if (nowMs - usbClient.lastActivityAt() > 2500
                && nowMs - lastUsbPullMs >= 2000) {
            lastUsbPullMs = nowMs;
            usbClient.refreshSnapshot();
        }
    }

    /**
     * v2.9.18：USB 随机播放偏好与自愈。
     *
     * <p>根因：每次重插 U 盘，UsbMedia 会重建播放队列并把 shuffle 复位为顺序播放
     * （服务端 {@code UsbMusicStub.setShuffleMode} 实测 1=开随机、2=关随机），
     * 而桌面侧 binder 往往仍存活、不会触发重连，所以没人重新下发随机模式。
     * <ul>
     *   <li>用户开关写入 {@link Prefs} 持久化，开机/重启 App 自动还原；</li>
     *   <li>{@link #ensureUsbShuffle(long)} 在 USB 连接边沿立即补发，稳态每 12s 幂等补发一次
     *       （服务端已是随机时直接 return，无广播副作用），因此无论 U 盘重挂还是服务重建都能自愈。</li>
     * </ul>
     */
    public boolean isUsbShuffle() {
        return usbShuffleOn;
    }

    /** 开关 USB 随机播放；开启时立即下发，未连接 U 盘则等连接后由 ensureUsbShuffle 补发。 */
    public void setUsbShuffle(boolean on) {
        usbShuffleOn = on;
        prefs.setUsbShuffle(on);
        long nowMs = SystemClock.elapsedRealtime();
        lastShuffleCheckMs = nowMs;
        lastShuffleLogMs = nowMs;
        if (on) {
            if (!ensureUsb()) {
                fl().log("USBSHUFFLE", "开启随机（已保存偏好，待 USB 连接后生效）");
                return;
            }
            boolean ok = usbClient.setShuffleMode(1);
            fl().log("USBSHUFFLE", "开启随机 setShuffleMode(1) -> " + (ok ? "ok" : "fail")
                    + " · shuffleMode=" + usbClient.getShuffleMode());
        } else {
            if (usbClient != null && usbClient.isAlive()) {
                boolean ok = usbClient.setShuffleMode(2);
                fl().log("USBSHUFFLE", "关闭随机 setShuffleMode(2) -> " + (ok ? "ok" : "fail")
                        + " · shuffleMode=" + usbClient.getShuffleMode());
            } else {
                fl().log("USBSHUFFLE", "关闭随机（USB 未连接，已保存偏好）");
            }
        }
    }

    /** 由 arbitrate 每秒调用：检测到 USB 在位且偏好开启时，补发随机模式（幂等、强节流）。 */
    private void ensureUsbShuffle(long nowMs) {
        boolean usbHere = usbClient != null && usbClient.isAlive()
                && (usbClient.isConnected() || usbClient.hasData());
        if (!usbHere) {
            wasUsbConnected = false;
            return;
        }
        boolean edge = !wasUsbConnected;
        wasUsbConnected = true;
        if (!usbShuffleOn) return;
        /* 连接/重插边沿立刻补发；稳态每 12s 补发一次，均为幂等 one-way transact。 */
        long interval = edge ? 0L : 12000L;
        if (nowMs - lastShuffleCheckMs < interval) return;
        boolean ok = usbClient.setShuffleMode(1);
        lastShuffleCheckMs = nowMs;
        if (edge || !ok || nowMs - lastShuffleLogMs >= 60000L) {
            lastShuffleLogMs = nowMs;
            fl().log("USBSHUFFLE", (edge ? "USB 连接/重插边沿" : "周期自检")
                    + " 补发随机 setShuffleMode(1) -> " + (ok ? "ok" : "fail")
                    + " · shuffleMode=" + usbClient.getShuffleMode());
        }
    }

    private void connectRadio() {
        if (radioClient != null) return;
        try {
            RadioClient c = RadioClient.connect(new RadioClient.Listener() {
                @Override
                public void onRadioState(RadioClient.RadioInfo i) {
                    applyRadio(i);
                }
            });
            if (c != null && c.register()) {
                radioClient = c;
                fl().log("RADIO", "binder 注册成功 manager=" + c.hasManager());
            } else {
                radioClient = null;
            }
        } catch (Throwable t) {
            radioClient = null;
        }
    }

    private final Runnable arbTick = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            try {
                arbitrate();
            } catch (Throwable t) {
                fl().log("SRC", "仲裁异常: " + t);
            }
            main.postDelayed(this, ARB_MS);
        }
    };

    /**
     * 每秒一次：把 USB 缓存同步进 usbSlot，再读当前音源决定 {@link #now} 指向谁。
     *
     * <p>只有「音源真的变了」才 notifyMusic。USB 数据每分钟都在变，<b>不</b> notify。
     */
    private void arbitrate() {
        if (!started) return;

        /* 启动竞态兜底：车机上 ISource / USB / RADIO 常比桌面晚发布，
         * 启动那一下连不上不能就此永久降级。每 10 秒补一次，连上即停。 */
        long nowMs = SystemClock.elapsedRealtime();
        if (nowMs - lastReconnectMs >= RECONNECT_MS) {
            lastReconnectMs = nowMs;
            if (sourceClient == null) connectSource();
            if (usbClient == null) connectUsb();
            if (radioClient == null) connectRadio();
        }
        usbWatchdog(nowMs);
        /* v2.9.18：U 盘连接/重插后自愈恢复随机播放（偏好开启时才动作，强节流）。 */
        ensureUsbShuffle(nowMs);

        /* USB：从 Client 缓存搬进槽。不管当前音源是不是 USB 都保持新鲜，
         * 这样切过去的第一秒就有正确数据。 */
        if (usbClient != null) {
            usbClient.tick();
            if (usbClient.hasData()) {
                usbSlot.source = SourceClient.SRC_USB_MUSIC;
                usbSlot.title = usbClient.track();
                usbSlot.artist = usbClient.artist();
                usbSlot.album = usbClient.album();
                usbSlot.durationMs = usbClient.durationMs();
                usbSlot.realPosMs = usbClient.positionMs();
                usbSlot.playing = usbClient.isPlaying();
                /* USB 本地歌词（整合版）：后台线程匹配/缓存，主线程每秒只重算当前行；
                 * 结果写 lyricDoc + lyricWindow（5 行滚动窗口）+ lyricLine（当前句兼容）。 */
                syncUsbLyricState(nowMs);
                /* v2.9.16：USB 本地封面——主线程只查内存 LRU，未命中提交后台解码，
                 * 下一秒刷新自然上屏，不阻塞 arbiter。 */
                usbSlot.cover = UsbCover.coverFor(usbSlot.title, usbSlot.artist);
                if (!usbSlot.title.equals(lastLrcLogged)) {
                    lastLrcLogged = usbSlot.title;
                    String cp = UsbCover.debugPathFor(usbSlot.title, usbSlot.artist);
                    fl().log("COVER", cp.length() > 0
                            ? "USB 封面候选 " + cp
                            : "USB 无本地封面（" + usbSlot.title + " / " + usbSlot.artist
                            + "）· " + UsbCover.debugSummary());
                }
            } else if (usbSlot.title.length() > 0 || usbSlot.lyricLine.length() > 0) {
                usbSlot.title = "";
                usbSlot.artist = "";
                usbSlot.album = "";
                usbSlot.durationMs = 0;
                usbSlot.realPosMs = -1;
                usbSlot.playing = false;
                usbSlot.lyricLine = "";
                usbSlot.lyricWindow = null;
                usbSlot.cover = null;
                clearUsbLyricState();
                UsbCover.reset();
                lastLrcLogged = "";
            }
        }

        if (sourceClient == null) return;
        int src = sourceClient.current();
        if (src < 0) return;              // 读失败：保持原状，不要乱切
        if (src == curSource) return;     // 没变：什么都不做（避免无谓刷新）

        Music before = now;
        curSource = src;
        if (SourceClient.isCallOrVoice(src)) naviVolumeBridge.reset("通话或语音接管 音源=" + src);
        switch (src) {
            case SourceClient.SRC_RADIO:
                now = radioSlot;
                if (radioClient != null) radioClient.refresh();
                break;
            case SourceClient.SRC_USB_MUSIC:
                now = usbSlot;
                break;
            default:
                now = music;
                break;
        }
        fl().log("SRC", "音源 -> " + SourceClient.name(src)
                + (before != now ? "（视图已切换）" : ""));
        if (before != now) notifyMusic();
    }

    /** 收音机回调落槽。频率变化是低频事件，可以 notify。 */
    private void applyRadio(RadioClient.RadioInfo i) {
        radioSlot.source = SourceClient.SRC_RADIO;
        radioSlot.band = i.band;
        radioSlot.freq = i.freq;
        radioSlot.stereo = i.stereo;
        radioSlot.presetIndex = i.index;
        radioSlot.realPosMs = -1;
        radioSlot.durationMs = 0;
        radioSlot.playing = radioPlaying;
        radioSlot.title = freqText(i.band, i.freq);
        /* Dock 用 title + "artist · album" 两行显示，这里把波段和立体声塞进去，
         * 卡片那边不读这两个字段（它自己有专门的副标题排版）。 */
        radioSlot.artist = RadioClient.bandName(i.band);
        radioSlot.album = i.stereo ? "立体声" : "";
        if (curSource == SourceClient.SRC_RADIO) notifyMusic();
    }

    /** 90.5 -> "90.5"；AM 639.0 -> "639"（AM 是整数 kHz，别显示小数点）。 */
    public static String freqText(int band, double freq) {
        if (freq <= 0) return "";
        if (band == 1 || band == 2) return String.valueOf((int) freq);
        return String.format(java.util.Locale.US, "%.1f", freq);
    }

    /** v2.8.0：当前音源（SourceConst.App ordinal）。UI 用它决定要不要显示音乐卡。 */
    public int currentSource() {
        return curSource;
    }

    /**
     * v2.9.11：通过车机 ISource.mainAudioChanged 切换主音源（与方控 SOURCE 键同一条系统通道，
     * transact 10）。target 取 {@link SourceClient#SRC_RADIO}(FM/AM)、
     * {@link SourceClient#SRC_USB_MUSIC}、{@link SourceClient#SRC_BT_MUSIC}。
     *
     * <p>切之前先暂停当前正在放的源（避免两路声音叠放），切完 0.8s 给目标源补一次 play
     * （USB 宿主/蓝牙 AVRCP 偶尔不会自己续播），0.35s 后立即仲裁一次让界面音源高亮跟上。
     *
     * @return true = 已发出切换请求或已经是该源；false = ISource 未连接 / 参数非法
     */
    public boolean selectSource(final int target, String via) {
        if (target != SourceClient.SRC_RADIO && target != SourceClient.SRC_USB_MUSIC
                && target != SourceClient.SRC_BT_MUSIC) {
            return false;
        }
        if (target == curSource) {
            fl().log("SRC", "切源忽略：已是 " + SourceClient.name(target) + " via=" + via);
            return true;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastSelectMs < 400) return true;      // 防连点
        lastSelectMs = now;
        connectSource();
        if (sourceClient == null) {
            fl().log("SRC", "切源失败：ISource 未连接 via=" + via);
            return false;
        }
        int from = curSource;
        /* 先暂停旧源（尽力而为） */
        try {
            if (from == SourceClient.SRC_USB_MUSIC && usbClient != null) {
                if (usbClient.isPlaying() || usbSlot.playing) {
                    usbClient.pause();
                    usbSlot.playing = false;
                    fl().log("USB", "切源暂停 USB（" + via + "）");
                }
            } else if (from == SourceClient.SRC_RADIO && radioClient != null) {
                if (radioPlaying) {
                    radioClient.pause();
                    radioPlaying = false;
                    radioSlot.playing = false;
                    fl().log("RADIO", "切源暂停 FM（" + via + "）");
                }
            } else if (from == SourceClient.SRC_BT_MUSIC && music.playing) {
                musicPause();
            }
        } catch (Throwable t) {
            fl().log("SRC", "切源暂停旧源异常: " + t);
        }
        boolean ok = sourceClient.mainAudioChanged(target, true);
        fl().log("SRC", "切源 via=" + via + " " + SourceClient.name(from) + " → "
                + SourceClient.name(target) + " ok=" + ok);
        if (!ok) return false;
        if (target == SourceClient.SRC_USB_MUSIC) ensureUsb();
        /* 稍后补一次 play（仅当确实切到目标源且目标源还没在播） */
        main.postDelayed(new Runnable() {
            public void run() {
                if (!started || curSource != target) return;
                try {
                    if (target == SourceClient.SRC_USB_MUSIC && usbClient != null && !usbClient.isPlaying()) {
                        usbClient.play();
                        fl().log("USB", "切源后补发 play");
                    } else if (target == SourceClient.SRC_RADIO && radioClient != null && !radioPlaying) {
                        radioClient.play();
                        radioPlaying = true;
                        radioSlot.playing = true;
                        fl().log("RADIO", "切源后补发 play");
                    } else if (target == SourceClient.SRC_BT_MUSIC && !music.playing) {
                        musicPlay();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 800);
        /* 尽快刷新界面（平时 1s tick 也会仲裁） */
        main.postDelayed(new Runnable() {
            public void run() {
                if (started) arbitrate();
            }
        }, 350);
        return true;
    }

    /** 自检结果回调（异步，2.5 秒后出结论）。 */
    public interface DiagCallback {
        void onResult(String msg);
    }

    /**
     * <b>验收用</b>：试调一次「下一台」，<b>2.5 秒后自动比对频率</b>，把结论写进日志。
     *
     * <p><b>当前没有 UI 入口</b>（v2.8.1 已把设置页那个按钮撤掉 —— 任务完成，
     * 2026-11-09 18:22 实车 6/6 成功）。方法保留：以后 FM/USB 按键出问题，
     * 在设置页加回一行按钮就能复测，判定逻辑不用重写。
     *
     * <p><b>为什么不让人眼看</b>：返回值不可信（{@code tryToSwitchSource} 就是返回 true
     * 却纹丝不动的先例），唯一可靠的判据是「频率变没变」—— 那就让程序自己比前后值，
     * 别让人盯着屏幕判断、更不用拍照。
     *
     * <p>三处都会落盘：飞行日志（{@code [DIAG]}）、logcat（{@code SRCDIAG}）、
     * 以及 2.5 秒后的 toast。
     */
    public void diagRadioNext(final DiagCallback cb) {
        StringBuilder base = new StringBuilder();
        base.append("源=").append(SourceClient.name(curSource));
        base.append(" radio=").append(radioClient != null ? "有" : "无");
        base.append(" usb=").append(usbClient != null ? "有" : "无");
        base.append(" src=").append(sourceClient != null ? "有" : "无");

        if (radioClient == null) {
            base.append(" · 收音机 binder 未连，测不了");
            report(cb, base.toString());
            return;
        }
        if (curSource != SourceClient.SRC_RADIO) {
            base.append(" · 当前不是 FM，先用方控切到收音机再点");
            report(cb, base.toString());
            return;
        }

        final int band0 = radioSlot.band;
        final double freq0 = radioSlot.freq;
        boolean ok = radioClient.next();
        base.append(" · next()=").append(ok);
        base.append(" · 切前=").append(freqText(band0, freq0)).append(" ").append(RadioClient.bandName(band0));

        fl().log("DIAG", "音源自检 开始: " + base);
        Log.i("SRCDIAG", "音源自检 开始: " + base);

        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                int band1 = radioSlot.band;
                double freq1 = radioSlot.freq;
                boolean changed = band1 != band0 || Math.abs(freq1 - freq0) > 0.01;
                String tail = "切后=" + freqText(band1, freq1) + " " + RadioClient.bandName(band1)
                        + "  →  " + (changed ? "成功，频率确实变了" : "失败，2.5 秒内频率没变");
                fl().log("DIAG", "音源自检 结果: " + tail);
                Log.i("SRCDIAG", "音源自检 结果: " + tail);
                if (cb != null) cb.onResult(tail);
            }
        }, 2500);
    }

    /** 不用测的情况（连不上 / 音源不对）：同样要落盘，不能只在屏幕上闪一下。 */
    private void report(DiagCallback cb, String msg) {
        fl().log("DIAG", "音源自检: " + msg);
        Log.i("SRCDIAG", "音源自检: " + msg);
        if (cb != null) cb.onResult(msg);
    }

    /* ==================================================================
     * USB 本地歌词（上游 v1.0.7 + 本地 5 行窗口融合）
     * 磁盘 I/O 在 lyricExecutor 单线程，结果 post 回主线程；
     * 每秒只重算一次当前行（在 arbitrate 里），行变化才 notifyMusic。
     * ================================================================== */

    private synchronized void ensureLyricExecutor() {
        if (lyricExecutor != null && !lyricExecutor.isShutdown()) return;
        lyricExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "nisa-lyrics");
                t.setDaemon(true);
                return t;
            }
        });
    }

    private void syncUsbLyricState(long nowMs) {
        String key = LyricRepository.trackKey(usbSlot.title, usbSlot.artist, usbSlot.album);
        if (!key.equals(usbLyricKey)) {
            usbLyricKey = key;
            resetUsbLyricFields();
            usbSlot.lyricOffsetMs = prefs.getUsbLyricOffset(key);
            usbSlot.lyricLoading = true;
            usbSlot.lyricStatus = "正在匹配歌词…";
            usbSlot.lyricRevision++;
            usbLyricAttemptAt = nowMs;
            fl().log("LRC", "USB 切歌 → " + usbSlot.title
                    + (usbSlot.artist.length() > 0 ? " · " + usbSlot.artist : ""));
            startUsbLyricLoad(key, usbSlot.title, usbSlot.artist,
                    usbSlot.album, usbSlot.durationMs);
            notifyMusic();
            return;
        }
        if (usbSlot.lyricDoc == null && !usbSlot.lyricLoading
                && nowMs - usbLyricAttemptAt > 15000L) {
            usbLyricAttemptAt = nowMs;
            usbSlot.lyricLoading = true;
            usbSlot.lyricStatus = "正在匹配歌词…";
            usbSlot.lyricRevision++;
            startUsbLyricLoad(key, usbSlot.title, usbSlot.artist,
                    usbSlot.album, usbSlot.durationMs);
            notifyMusic();
        }
        updateUsbLyricIndex();
    }

    private void resetUsbLyricFields() {
        usbSlot.lyricDoc = null;
        usbSlot.lyricWindow = null;
        usbSlot.lyricIndex = -1;
        usbSlot.lyricLoading = false;
        usbSlot.lyricManual = false;
        usbSlot.lyricStatus = "";
        usbSlot.lyricPath = "";
    }

    private void clearUsbLyricState() {
        usbLyricToken++;
        usbLyricKey = "";
        resetUsbLyricFields();
        usbSlot.lyricOffsetMs = 0;
        usbSlot.lyricRevision++;
        notifyMusic();
    }

    private void startUsbLyricLoad(final String key, final String title,
                                   final String artist, final String album,
                                   final long durationMs) {
        final int token = ++usbLyricToken;
        ensureLyricExecutor();
        final ExecutorService executor = lyricExecutor;
        if (executor == null) return;
        executor.execute(new Runnable() {
            public void run() {
                final LyricRepository.Result result =
                        lyricRepository.load(key, title, artist, album, durationMs);
                main.post(new Runnable() {
                    public void run() {
                        if (!started || token != usbLyricToken
                                || !key.equals(usbLyricKey)) return;
                        usbSlot.lyricDoc = result.document;
                        usbSlot.lyricPath = result.path;
                        usbSlot.lyricManual = result.manual;
                        usbSlot.lyricStatus = result.status;
                        usbSlot.lyricLoading = false;
                        usbSlot.lyricRevision++;
                        updateUsbLyricIndex();
                        fl().log("LRC", "USB 歌词结果: " + result.status
                                + (result.path.length() > 0 ? " · " + result.path : ""));
                        notifyMusic();
                    }
                });
            }
        });
    }

    private void updateUsbLyricIndex() {
        int old = usbSlot.lyricIndex;
        int next = -1;
        String[] window = null;
        if (usbSlot.lyricDoc != null) {
            long pos = usbSlot.realPosMs >= 0 ? usbSlot.realPosMs : 0;
            next = usbSlot.lyricDoc.indexAt(pos, usbSlot.lyricOffsetMs);
            window = usbSlot.lyricDoc.windowAt(next, 2);
        }
        usbSlot.lyricWindow = window;
        if (window != null) {
            usbSlot.lyricLine = next >= 0 ? usbSlot.lyricDoc.textAt(next) : "";
        }
        if (old != next) {
            usbSlot.lyricIndex = next;
            usbSlot.lyricRevision++;
            if (started && now == usbSlot) notifyMusic();
        }
    }

    /** 当前行文本：蓝牙仍是原有单行，USB 取已同步的当前句。 */
    public String currentLyricLine() {
        Music m = now;
        if (m == null) return "";
        if (m.source == SourceClient.SRC_USB_MUSIC) {
            if (m.lyricDoc != null && m.lyricIndex >= 0) {
                return m.lyricDoc.textAt(m.lyricIndex);
            }
            return "";
        }
        return m.lyricLine == null ? "" : m.lyricLine;
    }

    public boolean hasUsbLyrics() {
        return usbSlot.lyricDoc != null && usbSlot.lyricDoc.hasLines();
    }

    public String usbLyricStatusText() {
        if (usbSlot.title == null || usbSlot.title.length() == 0) {
            return "播放 USB 音乐后自动匹配同名 .lrc";
        }
        if (usbSlot.lyricLoading) return "正在匹配歌词…";
        if (usbSlot.lyricDoc != null && usbSlot.lyricDoc.hasLines()) {
            String name = baseName(usbSlot.lyricPath);
            String s = (usbSlot.lyricManual ? "手动：" : "已匹配：")
                    + (name.length() > 0 ? name : "歌词");
            if (usbSlot.lyricOffsetMs != 0) {
                s += " · 偏移 " + formatOffset(usbSlot.lyricOffsetMs);
            }
            return s;
        }
        String status = usbSlot.lyricStatus == null ? "" : usbSlot.lyricStatus;
        return (status.length() > 0 ? status : "未找到歌词") + " · 点此选择 .lrc";
    }

    public boolean adjustUsbLyricOffset(int deltaMs) {
        if (usbLyricKey.length() == 0 || usbSlot.title.length() == 0) return false;
        int next = Math.max(-10000, Math.min(10000,
                usbSlot.lyricOffsetMs + deltaMs));
        usbSlot.lyricOffsetMs = next;
        prefs.setUsbLyricOffset(usbLyricKey, next);
        updateUsbLyricIndex();
        usbSlot.lyricRevision++;
        notifyMusic();
        return true;
    }

    public boolean bindManualUsbLyric(String path) {
        if (usbLyricKey.length() == 0 || usbSlot.title.length() == 0) return false;
        prefs.setUsbLyricManual(usbLyricKey, path);
        usbSlot.lyricLoading = true;
        usbSlot.lyricStatus = "正在读取手动歌词…";
        usbSlot.lyricRevision++;
        startUsbLyricLoad(usbLyricKey, usbSlot.title, usbSlot.artist,
                usbSlot.album, usbSlot.durationMs);
        notifyMusic();
        return true;
    }

    public boolean clearManualUsbLyric() {
        if (usbLyricKey.length() == 0 || usbSlot.title.length() == 0) return false;
        prefs.clearUsbLyricManual(usbLyricKey);
        usbSlot.lyricLoading = true;
        usbSlot.lyricStatus = "正在重新匹配歌词…";
        usbSlot.lyricRevision++;
        startUsbLyricLoad(usbLyricKey, usbSlot.title, usbSlot.artist,
                usbSlot.album, usbSlot.durationMs);
        notifyMusic();
        return true;
    }

    public interface LyricListCallback {
        void onList(java.util.ArrayList<String> paths);
    }

    public void listUsbLyrics(final LyricListCallback callback) {
        ensureLyricExecutor();
        final ExecutorService executor = lyricExecutor;
        if (executor == null) {
            if (callback != null) callback.onList(new java.util.ArrayList<String>());
            return;
        }
        final String title = usbSlot.title;
        final String artist = usbSlot.artist;
        executor.execute(new Runnable() {
            public void run() {
                final java.util.ArrayList<String> paths =
                        lyricRepository.listLyrics(title, artist);
                main.post(new Runnable() {
                    public void run() {
                        if (callback != null) callback.onList(paths);
                    }
                });
            }
        });
    }

    private static String baseName(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    public static String formatOffset(int offsetMs) {
        int abs = Math.abs(offsetMs);
        String sign = offsetMs > 0 ? "+" : offsetMs < 0 ? "-" : "";
        if (abs % 1000 == 0) return sign + (abs / 1000) + "s";
        return String.format(java.util.Locale.US, "%s%.1fs", sign, abs / 1000f);
    }

    /** v2.8.0：进度条跳转，按当前音源分发。FM 没有进度，忽略。 */
    public void seekTo(long posMs) {
        if (curSource == SourceClient.SRC_RADIO) return;
        if (curSource == SourceClient.SRC_USB_MUSIC) {
            if (usbClient != null) usbClient.seek(posMs);
            usbSlot.realPosMs = posMs;
            updateUsbLyricIndex();
            notifyMusic();
            return;
        }
        updateProgress(posMs, music.durationMs);
    }

    /**
     * <b>仅供验收</b>：adb shell am start --ei fakeSource 1|2 注入假数据，
     * 让手机（没有任何车机服务）也能看到 FM / USB 卡片的真实布局。
     *
     * <p>不会写进 Prefs，重启即消失。真车上有 ISource 时 arbitrate() 会覆盖它 ——
     * 但真车上不会有人传这个参数。
     */
    public void debugForceSource(int src) {
        if (src == SourceClient.SRC_RADIO) {
            radioSlot.source = SourceClient.SRC_RADIO;
            radioSlot.band = 3;          // FM1
            radioSlot.freq = 90.5;
            radioSlot.stereo = true;
            radioSlot.presetIndex = 4;
            radioSlot.title = "90.5";
            radioSlot.artist = "FM1";
            radioSlot.album = "立体声";
            radioSlot.realPosMs = -1;
            radioSlot.playing = true;
            now = radioSlot;
            curSource = SourceClient.SRC_RADIO;
        } else if (src == SourceClient.SRC_USB_MUSIC) {
            usbSlot.source = SourceClient.SRC_USB_MUSIC;
            usbSlot.title = "苦行僧 (Live)";
            usbSlot.artist = "GAI";
            usbSlot.album = "乐人live";
            usbSlot.durationMs = 296000;
            usbSlot.realPosMs = 83000;
            usbSlot.playing = true;
            now = usbSlot;
            curSource = SourceClient.SRC_USB_MUSIC;
        } else if (src == 3) {
            /* 假蓝牙：往蓝牙槽塞一组数据，用来和 FM / USB 对比三种布局。
             * 只会被 --ei fakeSource 3 触发，且不写 Prefs。 */
            music.source = SourceClient.SRC_BT_MUSIC;
            music.title = "苦行僧 (Live)";
            music.artist = "GAI";
            music.album = "乐人live";
            music.lyricLine = "我要穿越这片沙漠";
            music.durationMs = 296000;
            music.playedMs = 83000;
            music.trackStartMs = SystemClock.elapsedRealtime();
            music.playing = true;
            music.realPosMs = -1;
            now = music;
            curSource = SourceClient.SRC_BT_MUSIC;
        } else {
            now = music;
            curSource = SourceClient.SRC_BT_MUSIC;
        }
        notifyMusic();
    }

    /* ------------------------------------------------------------------
     * v2.1.5：服务层看门狗
     *
     * 起因：6 个手写 Binder 客户端都是「连上就把代理记住、从此不再复查」。
     * 车机服务一旦中途重启，代理就成了死对象，功能静默失效且永远不会自愈
     * （2026-10-25 的蓝牙按键失效就是这个形态，只是那次发生在开机时）。
     *
     * 做法：每 30 秒探一次 ServiceManager，比对「当前 binder」与「我们连上时那个」：
     *   · 服务没了        → 丢掉死代理，等它回来（不反复重试，免得刷日志）
     *   · binder 变了     → 服务重启过，重连一次
     *   · 服务在但没连上  → 补连一次，60 秒内不重复
     * 一处代码管住 6 个客户端，不用给每个客户端单独写重试。
     * ------------------------------------------------------------------ */

    private static final long HEALTH_MS = 30000;
    private static final long REPAIR_GAP_MS = 60000;

    /** 我们连上时那个 binder 的引用，用来发现「服务重启换了对象」。 */
    private final Map<String, IBinder> boundBinder = new HashMap<String, IBinder>();
    /** 每个服务上次修复的时刻，避免连不上时每 30 秒刷一遍。 */
    private final Map<String, Long> lastRepairMs = new HashMap<String, Long>();

    private final Runnable healthTick = new Runnable() {
        public void run() {
            if (!started) return;
            healthCheck();
            main.postDelayed(this, HEALTH_MS);
        }
    };

    private void healthCheck() {
        watch(HsaeService.VEHICLE,
                vehicleProvider != null && vehicleProvider.isBound(), vehicleRepair);
        watch(HsaeService.AIR,
                airProvider != null && airProvider.isBound(), airRepair);
        watch(HsaeService.DIAGNOSE,
                diagnoseProvider != null && diagnoseProvider.isBound(), diagnoseRepair);
        watch(HsaeService.SETTINGS,
                settingsProvider != null && settingsProvider.isBound(), settingsRepair);
        watch(HsaeService.BT_MUSIC_MANAGER, btMusic != null, btRepair);
    }

    private final Runnable vehicleRepair = new Runnable() {
        public void run() {
            if (vehicleProvider == null) return;
            vehicleProvider.stop();
            vehicleProvider.start();
        }
    };
    private final Runnable airRepair = new Runnable() {
        public void run() {
            if (airProvider == null) return;
            airProvider.stop();
            airProvider.start();
        }
    };
    private final Runnable diagnoseRepair = new Runnable() {
        public void run() {
            if (diagnoseProvider == null) return;
            diagnoseProvider.stop();
            diagnoseProvider.start();
        }
    };
    private final Runnable settingsRepair = new Runnable() {
        public void run() {
            if (settingsProvider == null) return;
            settingsProvider.stop();
            settingsProvider.start();
        }
    };
    private final Runnable btRepair = new Runnable() {
        public void run() {
            if (btMusic != null) {
                try {
                    btMusic.unregister();
                } catch (Throwable ignored) {
                }
            }
            btMusic = null;
            btRetryIdx = 0;
            main.removeCallbacks(btRetryTask);
            connectBtMusic();
        }
    };

    /**
     * 单个 binder 的巡检。见上面 healthCheck 的注释。
     *
     * @param bound  当前是否持有连接
     * @param repair 重连动作（内部会先断开再连）
     */
    private void watch(String service, boolean bound, Runnable repair) {
        IBinder cur = HsaeService.get(service);
        boolean up = cur != null && HsaeService.isAlive(service);

        if (!up) {
            /* 服务不在了：把死代理丢掉，等它回来再连。
             * 不在这里反复重试——服务没了重试也没用，只会刷日志。 */
            if (bound) {
                repair.run();
                fl().log("HLT", service + " 服务消失 → 断开，等待恢复");
            }
            boundBinder.remove(service);
            return;
        }

        IBinder old = boundBinder.put(service, cur);
        boolean restarted = old != null && old != cur;
        if (!bound || restarted) {
            long now = SystemClock.elapsedRealtime();
            Long last = lastRepairMs.get(service);
            if (last != null && now - last.longValue() < REPAIR_GAP_MS) return;
            lastRepairMs.put(service, Long.valueOf(now));
            repair.run();
            fl().log("HLT", service
                    + (restarted ? " 服务重启（binder 变了）→ 重连"
                    : bound ? " 连接丢失 → 重连" : " 服务在但未连接 → 补连"));
        }
    }

    /**
     * v2.1.5：设置页「系统自检」用——现场探一次，把结果填进清单再返回。
     * 每次调用都重新探测，所以界面点开看到的永远是此刻的状态。
     */
    public Health.Item[] healthSnapshot() {
        for (Health.Item it : Health.BINDERS) {
            it.up = HsaeService.isAlive(it.service);
            it.bound = isBound(it.service);
        }
        return Health.BINDERS;
    }

    /** 桌面当前是否持有某个服务的连接（看门狗与自检页共用）。 */
    public boolean isBound(String service) {
        if (HsaeService.VEHICLE.equals(service)) {
            return vehicleProvider != null && vehicleProvider.isBound();
        }
        if (HsaeService.AIR.equals(service)) {
            return airProvider != null && airProvider.isBound();
        }
        if (HsaeService.DIAGNOSE.equals(service)) {
            return diagnoseProvider != null && diagnoseProvider.isBound();
        }
        if (HsaeService.SETTINGS.equals(service)) {
            return settingsProvider != null && settingsProvider.isBound();
        }
        if (HsaeService.HMI.equals(service)) {
            /* v2.5.7：方控取消后不再连 HMI binder，这一路永远算"不可用"。 */
            return false;
        }
        if (HsaeService.BT_MUSIC_MANAGER.equals(service)) {
            return btMusic != null;
        }
        return false;
    }

    private void handleBtEvent(String what, String detail) {
        try {
            if ("syncBtMusicInfo".equals(what)) {
                // raw detail sample for verification (max once per 10 s)
                long now = SystemClock.elapsedRealtime();
                if (now - lastBtLogAt > 10000) {
                    lastBtLogAt = now;
                    fl().log("BTM", "原文 " + (detail == null ? "null"
                            : detail.length() > 160 ? detail.substring(0, 160) : detail));
                }
                if ("null".equals(detail) || detail == null) return;
                // v2.4.0 fix: values (lyric lines / "song - artists") contain
                // spaces - split by FIELD MARKERS, never by space.
                String name = fieldValue(detail, "name=", " artist=");
                String artist = fieldValue(detail, "artist=", " album=");
                String album = fieldValue(detail, "album=", " artwork=");
                if (artist != null && artist.length() > 0) {
                    updateTrack(artist, null, album, 0);
                }
                if (name != null && name.length() > 0) {
                    updateLyricLine(name);
                }
            } else if ("onPlaybackStateChanged".equals(what)) {
                String s = fieldValue(detail, "state=", null);
                if (s != null) {
                    updatePlayStatus("1".equals(s.trim()));
                }
            } else if ("onTrackProgress".equals(what)) {
                String pos = fieldValue(detail, "pos=", " dur=");
                String dur = fieldValue(detail, "dur=", null);
                if (pos != null && dur != null) {
                    try {
                        updateProgress(Long.parseLong(pos.trim()),
                                Long.parseLong(dur.trim()));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Extract a field between {@code startMarker} and {@code endMarker}
     * (or end of string). Markers include their leading space so a value
     * containing spaces is preserved intact.
     */
    private static String fieldValue(String s, String startMarker, String endMarker) {
        if (s == null) return null;
        int i = s.indexOf(startMarker);
        if (i < 0) return null;
        int start = i + startMarker.length();
        int end = endMarker != null ? s.indexOf(endMarker, start) : -1;
        if (end < 0) end = s.length();
        return s.substring(start, end).trim();
    }

    /** UI consumed the pending line - clear so it is not appended twice. */
    public void consumeLyricLine() {
        synchronized (music) {
            music.lyricLine = "";
        }
    }

    /** Real progress from BTM (when the protocol pushes it). */
    public void updateProgress(long posMs, long durMs) {
        synchronized (music) {
            if (durMs > 0) music.durationMs = durMs;
            music.playedMs = Math.max(0, posMs);
            music.trackStartMs = SystemClock.elapsedRealtime();
        }
        notifyMusic();
    }

    /** Bluetooth-music connection for the status chip (car side). */
    public boolean isBtMusicConnected() {
        if (btMusic != null) {
            try {
                return btMusic.isConnected();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    // ---- playback control (v2.5.0) ----

    /**
     * v2.1.5：按键失败时不再只是吞掉异常。
     *
     * <p>车机服务重启后，手里的 binder 代理会抛 {@code DeadObjectException}，
     * 旧代码 catch(Throwable ignored) 把这件事咽下去，于是「按了没反应」且
     * 日志里什么都看不到。现在一旦发现代理已死，立刻丢弃并走重试链。
     */
    private void btFail(Throwable t) {
        btMusic = null;
        btRetryIdx = 0;
        scheduleBtRetry("指令异常: " + t);
    }

    /** 点击播控后的乐观播放态窗口（ms）：车机回推可能延迟或不来，按钮不能卡在旧图标。 */
    private static final long OPTIMISTIC_PLAY_MS = 900L;
    private long optimisticPlayUntilMs;
    private boolean optimisticPlayValue;

    /** 发出蓝牙播控指令后乐观翻转本地 playing，并开一个短抑制窗防止迟到旧回推把按钮打回。 */
    private void optimisticPlay(boolean playing) {
        optimisticPlayValue = playing;
        optimisticPlayUntilMs = SystemClock.elapsedRealtime() + OPTIMISTIC_PLAY_MS;
        updatePlayStatus(playing);
    }

    public void musicPlay() {
        fl().log("BTM", "指令 play, binder=" + (btMusic != null ? "已连接" : "未连接"));
        if (btMusic == null) return;
        try {
            btMusic.play();
            optimisticPlay(true);
        } catch (Throwable t) {
            btFail(t);
        }
    }

    public void musicPause() {
        fl().log("BTM", "指令 pause, binder=" + (btMusic != null ? "已连接" : "未连接"));
        if (btMusic == null) return;
        try {
            btMusic.pause();
            optimisticPlay(false);
        } catch (Throwable t) {
            btFail(t);
        }
    }

    /** 上一首：返回是否成功发出指令，供 UI 在未连接时给反馈。 */
    public boolean musicPrev() {
        if (curSource == SourceClient.SRC_RADIO) {
            fl().log("RADIO", "指令 prev, binder=" + (radioClient != null ? "已连接" : "未连接"));
            if (radioClient == null) return false;
            radioClient.prev();
            return true;
        }
        if (curSource == SourceClient.SRC_USB_MUSIC) {
            if (!ensureUsb()) {
                fl().log("USB", "指令 prev 失败：binder 不可用");
                return false;
            }
            fl().log("USB", "指令 prev, binder=已连接");
            usbClient.prev();
            return true;
        }
        fl().log("BTM", "指令 prev, binder=" + (btMusic != null ? "已连接" : "未连接"));
        if (btMusic == null) return false;
        try {
            btMusic.prev();
            return true;
        } catch (Throwable t) {
            btFail(t);
            return false;
        }
    }

    /** 下一首：返回是否成功发出指令，供 UI 在未连接时给反馈。 */
    public boolean musicNext() {
        if (curSource == SourceClient.SRC_RADIO) {
            fl().log("RADIO", "指令 next, binder=" + (radioClient != null ? "已连接" : "未连接"));
            if (radioClient == null) return false;
            radioClient.next();
            return true;
        }
        if (curSource == SourceClient.SRC_USB_MUSIC) {
            if (!ensureUsb()) {
                fl().log("USB", "指令 next 失败：binder 不可用");
                return false;
            }
            fl().log("USB", "指令 next, binder=已连接");
            usbClient.next();
            return true;
        }
        fl().log("BTM", "指令 next, binder=" + (btMusic != null ? "已连接" : "未连接"));
        if (btMusic == null) return false;
        try {
            btMusic.next();
            return true;
        } catch (Throwable t) {
            btFail(t);
            return false;
        }
    }

    /** 播放/暂停：返回是否成功发出指令，供 UI 在未连接时给反馈。 */
    public boolean musicPlayPause() {
        if (curSource == SourceClient.SRC_RADIO) {
            if (radioClient == null) return false;
            if (radioPlaying) {
                radioClient.pause();
                radioPlaying = false;
            } else {
                radioClient.play();
                radioPlaying = true;
            }
            radioSlot.playing = radioPlaying;
            fl().log("RADIO", "指令 playPause -> " + (radioPlaying ? "播放" : "暂停"));
            notifyMusic();
            return true;
        }
        if (curSource == SourceClient.SRC_USB_MUSIC) {
            if (!ensureUsb()) {
                fl().log("USB", "指令 playPause 失败：binder 不可用");
                return false;
            }
            boolean wasPlaying = usbClient.isPlaying();
            if (wasPlaying) usbClient.pause(); else usbClient.play();
            usbSlot.playing = !wasPlaying;   // 乐观翻转，下一秒 arbTick 会用真实 isPlaying 校正
            fl().log("USB", "指令 playPause -> " + (!wasPlaying ? "播放" : "暂停"));
            notifyMusic();
            return true;
        }
        boolean playing = music.playing;
        if (btMusic == null) return false;
        if (playing) musicPause(); else musicPlay();
        return true;
    }

    public void stop() {
        naviVolumeBridge.reset("桌面停止");
        main.removeCallbacks(showSettledCountdown);
        main.removeCallbacks(expireDisabledLanes);
        if (!started) return;
        started = false;
        main.removeCallbacks(btRetryTask);
        main.removeCallbacks(healthTick);
        main.removeCallbacks(navigationTick);
        main.removeCallbacks(dayNightRetry);
        /* v2.8.0：注销多音源回调，否则服务端会一直往死掉的 stub 推 */
        main.removeCallbacks(arbTick);
        if (radioClient != null) {
            try {
                radioClient.unregister();
            } catch (Throwable ignored) {
            }
            radioClient = null;
        }
        if (usbClient != null) {
            try {
                usbClient.unregister();
            } catch (Throwable ignored) {
            }
            usbClient = null;
        }
        sourceClient = null;
        now = music;
        curSource = SourceClient.SRC_BT_MUSIC;
        boundBinder.clear();
        lastRepairMs.clear();
        try {
            ctx.unregisterReceiver(naviReceiver);
        } catch (Throwable ignored) {
        }
        try {
            ctx.unregisterReceiver(a2dpReceiver);
        } catch (Throwable ignored) {
        }
        /* 回收歌词后台线程。 */
        if (lyricExecutor != null) {
            lyricExecutor.shutdownNow();
            lyricExecutor = null;
        }
        usbLyricToken++;
        /* P0-3：回收解析线程。 */
        if (rxThread != null) {
            try {
                rxThread.quit();
            } catch (Throwable ignored) {
            }
            rxThread = null;
            rxHandler = null;
        }
        /* P0-5：回收轮询线程。 */
        if (pollThread != null) {
            try {
                pollThread.quit();
            } catch (Throwable ignored) {
            }
            pollThread = null;
            pollHandler = null;
        }
        if (vehicleProvider != null) vehicleProvider.stop();
        if (connectivity != null) connectivity.stop();
        if (airProvider != null) airProvider.stop();
        if (diagnoseProvider != null) diagnoseProvider.stop();
        if (settingsProvider != null) settingsProvider.stop();
        if (weatherProvider != null) weatherProvider.stop();
        main.removeCallbacks(keyTypeDump);
        if (btMusic != null) {
            try {
                btMusic.unregister();
            } catch (Throwable ignored) {
            }
            btMusic = null;
        }
    }

    // ---------------------------------------------------------------- subscribe

    public void addNavListener(NavListener l) { if (l != null) navLs.addIfAbsent(l); }
    public void removeNavListener(NavListener l) { navLs.remove(l); }
    public void addMusicListener(MusicListener l) { if (l != null) musicLs.addIfAbsent(l); }
    public void removeMusicListener(MusicListener l) { musicLs.remove(l); }
    public void addCarListener(CarListener l) { if (l != null) carLs.addIfAbsent(l); }
    public void removeCarListener(CarListener l) { carLs.remove(l); }
    public void addConnListener(ConnListener l) { if (l != null) connLs.addIfAbsent(l); }
    public void removeConnListener(ConnListener l) { connLs.remove(l); }

    // v3.6.0: background mute. The Amap broadcast receivers are registered on
    // the application context, so the launcher keeps parsing + dispatching
    // navigation data to the MAIN thread even while another app is on screen.
    // 20260918 real-car log: returning to the launcher while navigating took
    // 11 s (onResume queued behind a pile of main-thread dispatch work).
    // When muted the DATA layers keep updating but the main-thread UI tasks
    // are skipped; the host unmutes + calls notifyAllUi() on resume.
    private volatile boolean uiMuted;

    public void setUiMuted(boolean m) {
        if (uiMuted != m) fl().log("NAV_UI", m ? "NiSA 离开前台" : "NiSA 回到前台");
        uiMuted = m;
    }

    /** Unmute + one full UI refresh pass (call from onResume). */
    public void notifyAllUi() {
        setUiMuted(false);
        notifyNav();
        notifyMusic();
        notifyCar();
        notifyConn();
    }

    void notifyNav() { if (uiMuted) return; main.post(new Runnable() { public void run() { if (uiMuted) return; for (NavListener l : navLs) try { l.onNav(); } catch (Throwable ignored) { } } }); }
    void notifyMusic() { if (uiMuted) return; main.post(new Runnable() { public void run() { if (uiMuted) return; for (MusicListener l : musicLs) try { l.onMusic(); } catch (Throwable ignored) { } } }); }
    void notifyCar() { if (uiMuted) return; main.post(new Runnable() { public void run() { if (uiMuted) return; for (CarListener l : carLs) try { l.onCar(); } catch (Throwable ignored) { } } }); }
    public void notifyCarPublic() { notifyCar(); }
    public void notifyConn() { if (uiMuted) return; main.post(new Runnable() { public void run() { if (uiMuted) return; for (ConnListener l : connLs) try { l.onConn(); } catch (Throwable ignored) { } } }); }

    // ---------------------------------------------------------------- writers (called by receivers/providers)

    /**
     * v3.9.3：红绿灯日志行里的「当时高德在什么状态」。
     *
     * <p>原来 EXTRA_STATE 单独记在 NAV 标签下，要和 TL 行按时间戳手工对齐才能
     * 判断「这盏灯是巡航收到的还是导航收到的」——实车排查时这一步最容易出错。
     * 现在直接写进 TL 行。
     */
    private String amapStateLabel() {
        int s = guide.amapState;
        long age = SystemClock.elapsedRealtime() - guide.amapStateAt;
        /* 超过 60 秒的 10019 已经不可信（高德退出后不一定补发），标过期 */
        String stale = age > 60000 ? "(过期)" : "";
        if (s == 40) return (guide.hasRoute() ? "导航" : "巡航") + stale;
        return s + stale;
    }

    /**
     * v3.9.3：处理补丁帧（带 lightsData 的 60073）。
     *
     * <p>这里只做<b>记录和判重</b>，不动 {@link #updateTrafficLight} 的灯态显示
     * 逻辑。原因：单灯显示走原来的 status/countdown 字段已经完全够用，多灯渲染
     * 是独立的一步（需要 UI 侧改造）。先把证据采全，再决定要不要动 UI。
     *
     * <p>关键产出是三条日志，实车回来能直接回答三个问题：
     * <ol>
     *   <li>补丁到底生效没有 —— {@code framesPatched} 是否在涨</li>
     *   <li>原厂广播还在不在 —— {@code framesVanilla} 是否同时涨（导航态两路并存）</li>
     *   <li>两路会不会打架 —— {@code conflictCount}，以及每次冲突的具体值</li>
     * </ol>
     */
    public void notePatchedFrame(Intent intent) {
        notePatchedFrame(parsePatchedFrame(intent));
    }

    /** P0-3：消费后台线程已解析好的补丁帧快照（主线程调用，不再重复解析 JSON）。 */
    public void notePatchedFrame(PatchedFrame f) {
        String json = f.json;
        int declared = f.declared;
        boolean clear = f.clear;
        boolean patched = f.patched;
        int parsed = f.parseFailed ? -1 : f.arrayCount;
        String detail = f.detail;
        int comparedStatus = -99;
        int comparedDirection = guide.hasRoute()
                ? TrafficSignal.navigationDirection(guide.newIcon >= 0 ? guide.newIcon : guide.icon)
                : TrafficSignal.UNKNOWN;
        if (!f.parseFailed && f.rawDir != null) {
            for (int i = 0; i < f.rawDir.length; i++) {
                if (f.rawDir[i] == comparedDirection && f.rawStatus != null
                        && i < f.rawStatus.length) {
                    comparedStatus = normalizePatchStatus(f.rawStatus[i]);
                }
            }
        }
        if (!patched) comparedStatus = f.standardStatus;

        synchronized (tl) {
            if (patched) {
                tl.framesPatched++;
                tl.lastPatchedCount = declared >= 0 ? declared : parsed;
                tl.lastPatchedJson = json;
            } else {
                tl.framesVanilla++;
            }
            /* 两路并存检测：来源在补丁/原厂之间来回切，说明同一时刻有两个
             * 发送者。真同时到达时 Android 会串行投递，所以「交替」就是
             * 「并存」的可观测特征。 */
            boolean alternating = tl.framesPatched > 0 && tl.framesVanilla > 0
                    && tl.lastFramePatched != patched;
            tl.lastFramePatched = patched;
            if (alternating) {
                tl.sourceSwitches++;
                if (comparedDirection != TrafficSignal.UNKNOWN
                        && comparedDirection == tl.prevFrameDirection
                        && (comparedStatus == 1 || comparedStatus == 4)
                        && (tl.prevStatus == 1 || tl.prevStatus == 4)
                        && comparedStatus != tl.prevStatus
                        && SystemClock.elapsedRealtime() - tl.prevStatusAt < 2000) {
                    tl.conflictCount++;
                    fl().log("TLP", "按导航方向推断冲突 方向=" + comparedDirection
                            + " 上次=" + tl.prevStatus + " 本次=" + comparedStatus);
                }
            }
            tl.prevStatus = comparedStatus;
            tl.prevFrameDirection = comparedDirection;
            tl.prevStatusAt = SystemClock.elapsedRealtime();
        }

        /* 只在「第一帧」和「灯数变化」时打，避免每秒刷屏。 */
        if (patched && (tl.framesPatched == 1 || declared != prevPatchedCount)) {
            fl().log("TLP", "多灯协议帧 lightsCount=" + declared + " 解析=" + parsed
                    + (clear ? " clearLights=true" : "")
                    + (detail == null ? "" : " " + detail));
            prevPatchedCount = declared;
        } else if (!patched && tl.framesVanilla == 1) {
            fl().log("TLP", "标准单灯帧（无 lightsData），此标记不代表原版 APK");
        }
    }

    /* notePatchedFrame 用的去重游标，独立于 TrafficLight 里的字段，
     * 避免把「日志去重」和「业务状态」混在一起。 */
    private int prevPatchedCount = Integer.MIN_VALUE;

    public void updateTrafficLight(int status, int redLeft, int greenLast, int dir, int waitRound) {
        long now = SystemClock.elapsedRealtime();
        boolean rawRouteBacked = guide.hasRoute();
        synchronized (tl) {
            if (rawRouteBacked) tl.framesRoute++; else tl.framesCruise++;
        }
        int turn = TrafficSignal.navigationDirection(guide.newIcon >= 0 ? guide.newIcon : guide.icon);
        trafficLightMux.updateStandard(status, redLeft, greenLast, dir, waitRound, now, rawRouteBacked, turn);
        boolean changed = refreshTrafficLightSelection();
        int selectedSeconds;
        synchronized (tl) {
            selectedSeconds = tl.redLeft;
        }
        fl().log("TL", "标准单灯 status=" + status + " cd=" + redLeft
                + " 主页计时基准=" + selectedSeconds
                + " greenLast=" + greenLast + " dir=" + dir + " waitRound=" + waitRound
                + " 选用=" + lightSource()
                + " 状态=" + amapStateLabel());
        if (changed) notifyNav();
    }

    private final Runnable showSettledCountdown = new Runnable() {
        @Override public void run() {
            refreshTrafficLightSelection();
            notifyNav();
        }
    };

    private void setCountdownTiming(long countdownAt, long settleUntil, long now) {
        tl.countdownAt = countdownAt;
        if (tl.settleUntil == settleUntil) return;
        tl.settleUntil = settleUntil;
        main.removeCallbacks(showSettledCountdown);
        if (settleUntil > now) main.postDelayed(showSettledCountdown, settleUntil - now);
    }

    public boolean refreshTrafficLightSelection() {
        if (!trafficLightMux.managed()) return false;
        long now = SystemClock.elapsedRealtime();
        TrafficLightMux.Selection selection = trafficLightMux.select(now);
        synchronized (tl) {
            if (selection == null) {
                if (tl.status == -99 && tl.patchSignals.length == 0) return false;
                // 多灯清除后可能紧跟标准单灯。防闪烁冷却只针对同来源的单灯翻回。
                tl.clearedAt = tl.patched ? 0 : now;
                tl.status = -99;
                tl.redLeft = 0;
                tl.greenLast = 0;
                tl.dir = 0;
                tl.updatedMs = 0;
                setCountdownTiming(0, 0, now);
                tl.patchSignals = TrafficSignal.EMPTY;
                tl.patched = false;
                tl.routeBacked = false;
                tl.waitRound = 0;
                fl().log("TL", "两路灯态均已清除或过期");
                return true;
            }
            TrafficSignal primary = selection.signals[0];
            boolean sourceChanged = tl.patched != selection.patched;
            int direction = selection.patched ? primary.direction : selection.rawDirection;
            boolean changed = sourceChanged || tl.status != primary.status || tl.redLeft != primary.seconds
                    || tl.greenLast != selection.greenLast || tl.waitRound != selection.waitRound
                    || tl.dir != direction || tl.settleUntil != selection.settleUntil
                    || tl.routeBacked != selection.routeBacked || !tl.fresh()
                    || (selection.patched && !sameSignals(tl.patchSignals, selection.signals));
            if (!changed && tl.updatedMs == selection.receivedMs) return false;
            tl.patched = selection.patched;
            tl.patchSignals = selection.patched ? selection.signals : TrafficSignal.EMPTY;
            tl.status = primary.status;
            tl.redLeft = primary.seconds;
            tl.greenLast = selection.greenLast;
            tl.dir = direction;
            tl.waitRound = selection.waitRound;
            tl.updatedMs = selection.receivedMs;
            setCountdownTiming(selection.countdownAt, selection.settleUntil, now);
            tl.routeBacked = selection.routeBacked;
            if (selection.patched || sourceChanged) tl.clearedAt = 0;
            if (sourceChanged) fl().log("TL", "灯态来源切换 → "
                    + (selection.patched ? "多灯协议" : "标准单灯"));
            return changed;
        }
    }

    private String lightSource() {
        if (tl.updatedMs == 0) return "无";
        return tl.patched ? "多灯协议" : "标准单灯";
    }

    /** Force-clear the traffic light (called when the guide road changes). */
    public void clearTrafficLight() {
        trafficLightMux.reset();
        synchronized (tl) {
            tl.status = -99;
            tl.redLeft = 0;
            tl.greenLast = 0;
            tl.dir = 0;
            tl.updatedMs = 0;
            tl.clearedAt = SystemClock.elapsedRealtime();
            setCountdownTiming(0, 0, tl.clearedAt);
            tl.patchSignals = TrafficSignal.EMPTY;
            tl.patched = false;
            tl.routeBacked = false;
            tl.waitRound = 0;
            tl.prevStatus = -99;
            tl.prevFrameDirection = TrafficSignal.UNKNOWN;
            tl.prevStatusAt = 0;
        }
    }

    /** v3.10.0: 补丁帧（带 lightsData）是否属于 CameraLightInfo 协议。 */
    public static boolean isPatchedFrame(Intent intent) {
        if (intent == null) return false;
        if (intent.hasExtra("lightsData") || intent.hasExtra("lightsCount")) return true;
        try {
            return intent.getBooleanExtra("clearLights", false)
                    || intent.getBooleanExtra("EXTRA_CLEAR_LIGHTS", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int normalizePatchStatus(int raw) {
        /* CameraLightInfo.d → 原厂 60073 语义（1=红、4=绿）。 */
        if (raw == 0) return 1;
        if (raw == 1 || raw == 2) return 4;
        if (raw == 4) return 4; // 兼容外部按原厂语义注入的测试帧
        return -99;
    }

    /**
     * P0-3：60073 补丁帧 lightsData 的单次解析快照。
     * 后台线程调用 {@link #parsePatchedFrame(Intent)} 生成，主线程只消费结果：
     * 原来 updatePatchedTrafficLight 与 notePatchedFrame 对同一 JSON 各解析一遍，
     * 现在合并为一次并移出主线程。
     */
    public static final class PatchedFrame {
        public String json;
        public int declared;
        public boolean clear;
        public boolean patched;
        public int arrayCount = -1;
        public boolean parseFailed;
        public String parseError;
        public String detail;
        public TrafficSignal[] signals = TrafficSignal.EMPTY;
        public int waitRound;
        public int[] rawStatus;
        public int[] rawDir;
        public int standardStatus = -99;
    }

    /** P0-3：只解析一次 lightsData（后台线程调用；纯函数，不读写 DataHub 状态）。 */
    public static PatchedFrame parsePatchedFrame(Intent intent) {
        PatchedFrame f = new PatchedFrame();
        if (intent == null) return f;
        try {
            f.json = intent.getStringExtra("lightsData");
        } catch (Throwable ignored) {
        }
        try {
            f.declared = ANaviReceiver.intExtra(intent, "lightsCount", -1);
        } catch (Throwable ignored) {
        }
        try {
            f.clear = intent.getBooleanExtra("clearLights", false)
                    || intent.getBooleanExtra("EXTRA_CLEAR_LIGHTS", false);
        } catch (Throwable ignored) {
        }
        f.patched = isPatchedFrame(intent);
        try {
            f.standardStatus = ANaviReceiver.intExtra(intent, "trafficLightStatus", -99);
        } catch (Throwable ignored) {
        }
        if (f.json == null) return f;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(f.json);
            f.arrayCount = arr.length();
            int n = Math.min(arr.length(), 6);
            f.rawStatus = new int[n];
            f.rawDir = new int[n];
            java.util.Arrays.fill(f.rawStatus, -99);
            java.util.Arrays.fill(f.rawDir, -1);
            StringBuilder sb = new StringBuilder();
            java.util.ArrayList<TrafficSignal> signals = new java.util.ArrayList<TrafficSignal>(3);
            int waitRound = 0;
            for (int i = 0; i < n; i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int raw = o.optInt("status", -99);
                int dir = o.optInt("dir", -1);
                f.rawStatus[i] = raw;
                f.rawDir[i] = dir;
                if (sb.length() > 0) sb.append(' ');
                sb.append('#').append(i)
                        .append(" st=").append(raw)
                        .append(" cd=").append(o.optInt("countdown", -1))
                        .append(" dir=").append(dir)
                        .append(" wait=").append(o.optInt("waitNum", -1))
                        .append(" show=").append(o.optInt("showType", -1));
                if (!f.clear && i < 3) {
                    int status = normalizePatchStatus(raw);
                    if (status >= 0) {
                        int direction = dir >= TrafficSignal.LEFT && dir <= TrafficSignal.RIGHT
                                ? dir : TrafficSignal.UNKNOWN;
                        int countdown = o.optInt("countdown", -1);
                        if (signals.isEmpty()) waitRound = o.optInt("waitNum", 0);
                        signals.add(new TrafficSignal(direction, status,
                                countdown >= 0 ? countdown : -1));
                    }
                }
            }
            f.detail = sb.toString();
            f.signals = signals.toArray(new TrafficSignal[signals.size()]);
            f.waitRound = waitRound;
        } catch (Throwable t) {
            f.parseFailed = true;
            f.parseError = String.valueOf(t);
            f.rawStatus = null;
            f.rawDir = null;
            f.signals = TrafficSignal.EMPTY;
            f.detail = "解析失败(" + t.getClass().getSimpleName() + ") 原文="
                    + (f.json.length() > 300 ? f.json.substring(0, 300) + ".." : f.json);
        }
        return f;
    }

    /**
     * v3.10.0: 解析巡航补丁的 lightsData，并按 CameraLightInfo 的原始语义
     * （0=红、1/2=绿，dir 1/2/3=左/直/右）转成 NiSA 的 TrafficSignal。
     * clearLights / 空数组是明确的清灯信号，不能把 status=0 的红灯当成清灯。
     */
    public void updatePatchedTrafficLight(Intent intent) {
        applyPatchedTrafficLight(parsePatchedFrame(intent));
    }

    /** P0-3：消费后台线程已解析好的补丁帧快照（主线程调用，不再重复解析 JSON）。 */
    public void applyPatchedTrafficLight(PatchedFrame f) {
        if (!f.clear && f.json != null && f.parseFailed) {
            fl().log("TLP", "多灯 JSON 解析失败，保留尚未过期的数据: " + f.parseError);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (f.clear || f.declared == 0 || f.arrayCount == 0) {
            trafficLightMux.clearPatched();
            if (refreshTrafficLightSelection()) notifyNav();
            fl().log("TLP", "多灯来源明确清除，标准单灯来源独立保留");
            return;
        }
        TrafficSignal[] next = f.signals;
        if (next == null || next.length == 0) {
            fl().log("TLP", "多灯帧无可解析灯态，保留尚未过期的数据");
            return;
        }
        boolean rawRouteBacked = guide.hasRoute();
        synchronized (tl) {
            if (rawRouteBacked) tl.framesRoute++; else tl.framesCruise++;
        }
        trafficLightMux.updatePatched(next, now, rawRouteBacked, f.waitRound);
        boolean changed = refreshTrafficLightSelection();
        fl().log("TL", "补丁灯态 " + debugSignals(next)
                + " 状态=" + amapStateLabel());
        if (changed) notifyNav();
    }

    private static String debugSignals(TrafficSignal[] signals) {
        StringBuilder sb = new StringBuilder("(").append(signals.length).append(")");
        for (int i = 0; i < signals.length; i++) {
            TrafficSignal s = signals[i];
            if (i > 0) sb.append(' ');
            sb.append('#').append(i)
                    .append(" dir=").append(s.direction)
                    .append(" status=").append(s.status == 1 ? "红" : "绿")
                    .append(" cd=").append(s.seconds);
        }
        return sb.toString();
    }

    private static boolean sameSignals(TrafficSignal[] a, TrafficSignal[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].direction != b[i].direction || a[i].status != b[i].status
                    || a[i].seconds != b[i].seconds) return false;
        }
        return true;
    }

    /** v3.10.0: UI 用的多灯快照；补丁倒计时直接按帧内 countdown 递减。 */
    public TrafficSignal[] trafficSignals() {
        refreshTrafficLightSelection();
        synchronized (tl) {
            if (tl.patched) {
                if (tl.patchSignals.length == 0 || !tl.fresh()) return TrafficSignal.EMPTY;
                long elapsed = (SystemClock.elapsedRealtime() - tl.updatedMs) / 1000;
                TrafficSignal[] out = new TrafficSignal[tl.patchSignals.length];
                for (int i = 0; i < out.length; i++) {
                    TrafficSignal s = tl.patchSignals[i];
                    int seconds = s.seconds < 0 ? -1
                            : (int) Math.max(0, s.seconds - elapsed);
                    out[i] = new TrafficSignal(s.direction, s.status, seconds);
                }
                return TrafficSignal.visible(out);
            }
            int seconds = tl.leftNow();
            if (seconds > 0) {
                if (SystemClock.elapsedRealtime() < tl.settleUntil) seconds = -1;
                return new TrafficSignal[]{new TrafficSignal(
                        TrafficSignal.UNKNOWN, tl.status, seconds)};
            }
            return TrafficSignal.EMPTY;
        }
    }

    // ---- v3.3.3: 13011 TMC (route-ahead traffic) --------------------------

    private int lastTmcHash = Integer.MIN_VALUE;
    private long lastTmcLogAt;

    /**
     * v3.3.3: traffic segments ahead. Previously this key type was not handled
     * at all, even though it arrives 25~60 times a minute while navigating.
     * Logged on change plus a 60 s heartbeat, so a real-car run shows whether
     * the field names parsed.
     */
    public void updateTmc(boolean enabled, int finishDis, int residualDis,
                          int totalDis, TmcSeg[] segs) {
        boolean changed, log;
        StringBuilder sb = new StringBuilder();
        /* v2.1.0：只保留“剩余路段”。13011 的段里包含已经走过的部分（实车
         * 17:24 第一段 s10 9840m/73%，其实已走过），原样画出来路况条会变成
         * 73% 灰 + 27% 绿。这里按 totalDis - residualDis 把已走过部分裁掉，
         * 再按剩余距离重算百分比。 */
        TmcSeg[] remain = trimTmc(segs, totalDis, residualDis);
        synchronized (tmc) {
            tmc.enabled = enabled;
            tmc.finishDis = finishDis;
            tmc.residualDis = residualDis;
            tmc.totalDis = totalDis;
            tmc.segs = remain == null ? new TmcSeg[0] : remain;
            tmc.updatedMs = SystemClock.elapsedRealtime();
            int h = enabled ? 1 : 0;
            for (TmcSeg s : tmc.segs) {
                h = h * 31 + s.status * 7 + s.distance + s.number + s.percent * 13;
            }
            changed = h != lastTmcHash;
            log = changed || tmc.updatedMs - lastTmcLogAt > 60000;
            if (log) {
                lastTmcHash = h;
                lastTmcLogAt = tmc.updatedMs;
                for (TmcSeg s : tmc.segs) {
                    sb.append("[#").append(s.number).append(' ')
                            .append(s.distance).append("m ")
                            .append(s.percent).append("% s").append(s.status).append(']');
                }
            }
        }
        if (log) {
            fl().log("TMC", "路况 enabled=" + enabled + " 剩余=" + residualDis
                    + "m 总=" + totalDis + "m 段=" + tmc.segs.length
                    + " " + sb);
        }
        /* v1.9.29：路况没变化就不触发 UI 刷新（导航中 13011 ~48 条/分钟）。 */
        if (changed) notifyNav();
    }

    /**
     * 把 13011 的整段路况裁成“从当前位置到终点”的剩余段。
     *
     * <p>实车（2026-10-20 17:24:28）：
     * {@code 剩余=3699m 总=13550m [#1 9840m 73% s10][#2 3677m 27% s1][#3 22m 0% s0]}。
     * 第一段 s10 是已经走过的 9840m；原样画出来就是 73% 灰。裁掉后只剩
     * 3677m 绿 + 22m 灰，百分比按 3699m 重算。
     */
    private static TmcSeg[] trimTmc(TmcSeg[] segs, int totalDis, int residualDis) {
        if (segs == null || segs.length == 0) return segs;
        if (totalDis <= 0 || residualDis < 0 || residualDis >= totalDis) return segs;
        int passed = totalDis - residualDis;
        java.util.ArrayList<TmcSeg> out = new java.util.ArrayList<TmcSeg>();
        int cumulative = 0;
        for (TmcSeg s : segs) {
            int d = Math.max(0, s.distance);
            int start = cumulative;
            int end = cumulative + d;
            cumulative = end;
            if (end <= passed) continue;           // 整段都走过了
            int kept = end - Math.max(start, passed);
            if (kept <= 0) continue;
            TmcSeg copy = new TmcSeg();
            copy.number = s.number;
            copy.status = s.status;
            copy.distance = kept;
            copy.percent = Math.max(1, Math.round(kept * 100f / residualDis));
            out.add(copy);
        }
        if (out.isEmpty()) return new TmcSeg[0];
        int sum = 0;
        for (TmcSeg s : out) sum += s.percent;
        if (sum > 0 && sum != 100) {
            TmcSeg last = out.get(out.size() - 1);
            last.percent = Math.max(1, last.percent + (100 - sum));
        }
        return out.toArray(new TmcSeg[0]);
    }

    public void updateGuide(String curRoad, String nextRoad, String nextNextRoad,
                            int icon, int newIcon, int nextNextIcon,
                            int segDis, int segTime, int routeDis, int routeTime,
                            int limited, int camDist, int camType, int camSpeed,
                            int curSpeed, int direction,
                            int routeAllDis, int routeAllTime, int roundaboutNum) {
        boolean roadChanged = false;
        boolean modeChanged;
        int prevSeg = -1;
        synchronized (guide) {
            long gap = SystemClock.elapsedRealtime() - guide.updatedMs;
            if (gap >= 0 && gap <= GUIDE_BATCH_MS && guide.routeRemainDis > 0
                    && routeAllDis > 0 && routeAllDis == guide.routeAllDis
                    && routeDis > guide.routeRemainDis && segDis > 0 && guide.segRemainDis > 0
                    && (Math.abs(segDis - guide.segRemainDis) > 50 || !n(nextRoad).equals(guide.nextRoad))) {
                fl().log("NAV", "忽略同批回退引导 间隔ms=" + gap + " 剩余=" + guide.routeRemainDis
                        + "→" + routeDis + " 距离=" + guide.segRemainDis + "→" + segDis);
                return;
            }
            if (recentRouteEnd() && Guide.routePresent(routeDis, routeAllDis, routeTime, icon, segDis, nextRoad)) {
                fl().log("NAV", "忽略结束通知后的旧路线引导 剩余=" + routeDis + "m");
                return;
            }
            boolean previousRoute = guide.hasRoute();
            boolean previousKnown = guide.fresh() || guide.cruiseActive() || guide.cruiseRoadFresh();
            boolean iconChanged = icon != guide.icon || !n(nextRoad).equals(guide.nextRoad);
            String previousRoad = previousRoute ? guide.curRoad : guide.currentRoad();
            roadChanged = curRoad != null && curRoad.length() > 0
                    && !curRoad.equals(previousRoad) && previousRoad.length() > 0;
            /* v1.9.29：必须在赋值前取旧值，否则下面的“距离跳增”判据永远不成立。 */
            prevSeg = guide.fresh() ? guide.segRemainDis : -1;
            guide.curRoad = n(curRoad);
            guide.nextRoad = n(nextRoad);
            guide.nextNextRoad = n(nextNextRoad);
            guide.icon = icon;
            guide.newIcon = newIcon;
            guide.nextNextIcon = nextNextIcon;
            guide.segRemainDis = segDis;
            guide.segRemainTime = segTime;
            guide.routeRemainDis = routeDis;
            guide.routeRemainTime = routeTime;
            guide.limitedSpeed = limited;
            guide.cameraDist = camDist;
            guide.cameraType = camType;
            guide.cameraSpeed = camSpeed;
            guide.curSpeed = curSpeed;
            guide.direction = direction;
            guide.routeAllDis = routeAllDis;
            guide.routeAllTime = routeAllTime;
            guide.roundaboutNum = roundaboutNum;
            guide.updatedMs = SystemClock.elapsedRealtime();
            modeChanged = (previousKnown || routeStartedAt > 0) && previousRoute != guide.hasRoute();
            boolean full = due(fullGuideAt, 1000);
            if (full) fullGuideAt = SystemClock.elapsedRealtime();
            if (iconChanged || full) {
                fl().log("NAV", "引导" + (full ? "" : "变化") + " ICON=" + icon
                        + " NEW_ICON=" + newIcon + " 当前=" + n(curRoad)
                        + " 下一=" + n(nextRoad) + " 下下=" + n(nextNextRoad)
                        + " 距离=" + segDis + "m 时长=" + segTime + "s"
                        + " 剩余=" + routeDis + "m 限速=" + limited
                        + " 车速=" + curSpeed + " 航向=" + direction
                        + " 电子眼=" + camDist + "/" + camType
                        + " 全程=" + routeAllDis + "/" + routeAllTime
                        + " 环岛出口=" + roundaboutNum);
            }
        }
        if (roadChanged || modeChanged || (prevSeg > 0 && segDis > prevSeg + 50)) {
            long laneAge = lanes == null || lanes.length == 0 ? -1 : guide.updatedMs - lanes[0].updatedMs;
            boolean sameBatch = changeIntersection(modeChanged, laneAge, guide.curRoad);
            fl().log("NAV", "清旧灯 换路=" + roadChanged + " 切换导航=" + modeChanged
                    + " 距离=" + prevSeg + "→" + segDis + " 车道=" + (sameBatch ? "关联新路段" : "清除")
                    + " 车道先到ms=" + laneAge);
        }
        if (modeChanged && !guide.hasRoute()) amapGuidance = "路线结束";
        if (guide.hasRoute()) routeStartedAt = 0;
        notifyNav();
    }

    // v2.6.0: cruise road name (60021) - Amap pushes it while cruising only;
    // 10001 CUR_ROAD_NAME also carries it but only as a secondary source here.
    /** v1.9.30：高德 10001 车辆位置（GCJ-02，和 regeo 同一坐标系）。 */
    public void updateCarPosition(double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        if (lat == 0 && lon == 0) return;
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return;
        synchronized (carPos) {
            carPos.lat = lat;
            carPos.lon = lon;
            carPos.updatedMs = SystemClock.elapsedRealtime();
        }
        if (weatherProvider != null) weatherProvider.onPositionAvailable();
    }

    public void updateCruiseRoad(String name) {
        boolean changed;
        boolean roadChanged;
        synchronized (guide) {
            String road = n(name);
            String previous = guide.currentRoad();
            changed = !road.equals(guide.cruiseRoad);
            roadChanged = changed && !guide.hasRoute() && road.length() > 0
                    && previous.length() > 0 && !road.equals(previous);
            guide.cruiseRoad = road;
            guide.cruiseRoadAt = SystemClock.elapsedRealtime();
            if (changed) fl().log("NAV", "巡航路名 → " + road);
        }
        if (roadChanged) {
            long laneAge = lanes == null || lanes.length == 0 ? -1 : guide.cruiseRoadAt - lanes[0].updatedMs;
            boolean kept = changeIntersection(false, laneAge, guide.cruiseRoad);
            fl().log("NAV", "巡航换路，车道=" + (kept ? "关联新路段" : "清除") + " 车道先到ms=" + laneAge);
        }
        /* v1.9.29：路名没变就不触发 UI 刷新（60021 巡航时 ~47 条/分钟）。 */
        if (changed) notifyNav();
    }

    public void updateAmapState(int state) {
        if (state == 13 || state == 14) {
            naviVolumeBridge.onAmapTtsState(state == 13);
        }
        if (state == 2) {
            naviVolumeBridge.reset("高德退出");
            clearNavigation();
            fl().log("NAV", "高德退出 EXTRA_STATE=2");
            return;
        }
        if (state == 37 || state == 38) {
            onAmapDayNightFeedback(state == 38);
            return;
        }
        if (state == 3 || state == 4) {
            amapWindow = state == 3 ? "前台" : "后台";
            fl().log("NAV", "高德窗口=" + amapWindow + " EXTRA_STATE=" + state);
            return;
        }
        if (state == 8 || state == 10 || state == 9 || state == 12) {
            boolean start = state == 8 || state == 10;
            boolean endingRoute = !start && (guide.hasRoute() || "导航".equals(amapGuidance)
                    || "模拟导航".equals(amapGuidance));
            amapGuidance = state == 8 ? "导航" : state == 10 ? "模拟导航" : "未导航";
            // 12404 can also reply 9 to a status query while already cruising.
            if (start) {
                routeEndedAt = 0;
                if (!guide.hasRoute()) {
                    routeStartedAt = SystemClock.elapsedRealtime();
                    laneAwaitingGuide = false;
                }
            } else if (endingRoute) {
                endGuidance();
            }
            fl().log("NAV", "高德引导=" + amapGuidance + " EXTRA_STATE=" + state
                    + " 已清路线=" + endingRoute);
            return;
        }
        boolean wasCruising = guide.cruiseActive();
        synchronized (guide) {
            if (state == guide.amapState
                    && SystemClock.elapsedRealtime() - guide.amapStateAt < 1000) {
                return;
            }
            guide.amapState = state;
            guide.amapStateAt = SystemClock.elapsedRealtime();
            if (state == 40) guide.lastCruiseAt = guide.amapStateAt;
            fl().log("NAV", "高德状态 EXTRA_STATE=" + state
                    + " 有路线=" + guide.hasRoute());
        }
        if (wasCruising != guide.cruiseActive()) notifyNav();
    }

    public void setNaviVoiceVolumeEnabled(boolean enabled) {
        prefs.setNaviVoiceVolumeFollow(enabled);
        naviVolumeBridge.setEnabled(enabled);
        fl().log("NAV_VOLUME", "独立导航音量=" + (enabled ? "开" : "关"));
    }

    void onSystemVolume(int type, int level) {
        naviVolumeBridge.onVolume(type, level);
    }

    /**
     * 用户主动结束导航（极简卡右侧 X）。
     *
     * <p>高德收到 10010 后不一定补发 10019 退出帧（模拟导航实测没有），
     * 而 10001 的最后一条帧还能"新鲜"30 秒——不清的话，X 按下去画面要愣半分钟。
     * 这里立刻把引导字段清空；如果高德其实没退成功，它每秒都在推 10001，
     * 下一帧会自动把状态恢复（误清无害）。
     */
    public void clearNavigation() {
        amapGuidance = "未知";
        routeEndedAt = 0;
        synchronized (guide) {
            guide.curRoad = "";
            guide.cruiseRoad = "";
            guide.cruiseRoadAt = 0;
            guide.amapStateAt = 0;
            guide.lastCruiseAt = 0;
            guide.curSpeed = -1;
            guide.limitedSpeed = 0;
            guide.amapState = -1;
            guide.updatedMs = 0;
        }
        clearRouteData();
    }

    private void endGuidance() {
        routeEndedAt = SystemClock.elapsedRealtime();
        // Preserve the road name and the independent 13/14 pair for the arrival announcement.
        guide.lastCruiseAt = routeEndedAt;
        clearRouteData();
    }

    private boolean recentRouteEnd() {
        return routeEndedAt > 0 && SystemClock.elapsedRealtime() - routeEndedAt < ROUTE_END_GRACE_MS;
    }

    private void clearRouteData() {
        routeStartedAt = 0;
        synchronized (guide) {
            guide.nextRoad = "";
            guide.nextNextRoad = "";
            guide.cameraDist = -1;
            guide.cameraSpeed = -1;
            guide.cameraType = -1;
            guide.icon = -1;
            guide.newIcon = -1;
            guide.nextNextIcon = -1;
            guide.segRemainDis = -1;
            guide.segRemainTime = -1;
            guide.routeRemainDis = -1;
            guide.routeRemainTime = -1;
            guide.routeAllDis = -1;
            guide.routeAllTime = -1;
            guide.roundaboutNum = 0;
        }
        tmc.enabled = false;
        tmc.segs = new TmcSeg[0];
        tmc.updatedMs = 0;
        lastTmcHash = Integer.MIN_VALUE;
        clearIntersection();
        notifyNav();
    }

    private boolean changeIntersection(boolean modeChanged, long laneAge, String road) {
        boolean route = guide.hasRoute();
        boolean firstGuide = route && routeStartedAt > 0 && guide.updatedMs - routeStartedAt <= LANE_GUIDE_BATCH_MS;
        boolean sameMode = !modeChanged && laneRouteKnown && laneRouteBacked == route;
        boolean keep = (firstGuide || sameMode) && laneAwaitingGuide && guide.fresh()
                && laneAge >= 0 && laneAge <= LANE_GUIDE_BATCH_MS;
        clearTrafficLight();
        if (keep) {
            laneRouteKnown = true;
            laneRouteBacked = route;
            laneCurRoad = road;
            laneNextRoad = guide.nextRoad;
            laneAwaitingGuide = false;
        } else {
            clearLanes();
        }
        return keep;
    }

    private void clearIntersection() {
        clearTrafficLight();
        clearLanes();
    }

    private void clearLanes() {
        main.removeCallbacks(expireDisabledLanes);
        lanes = new Lane[0];
        laneCurRoad = "";
        laneNextRoad = "";
        laneRouteKnown = false;
        laneAwaitingGuide = false;
        laneUnavailableAt = 0;
    }

    private final Runnable expireDisabledLanes = new Runnable() {
        @Override public void run() {
            if (laneUnavailableAt == 0) return;
            clearLanes();
            fl().log("LANE", "未启用后未恢复，清除旧车道");
            notifyNav();
        }
    };

    public void noteLaneFrame(String outcome, int count) {
        laneFrames++;
        if ("有效".equals(outcome)) {
            laneValidFrames++;
        } else if ("未启用".equals(outcome)) {
            laneDisabledFrames++;
            laneAwaitingGuide = false;
            if (laneUnavailableAt == 0 && lanes != null && lanes.length > 0) {
                laneUnavailableAt = SystemClock.elapsedRealtime();
                main.postDelayed(expireDisabledLanes, LANE_UNAVAILABLE_GRACE_MS);
            }
        } else if (!"清除".equals(outcome)) {
            laneInvalidFrames++;
            laneAwaitingGuide = false;
        }
        fl().log("LANE", "接收结果=" + outcome + " 车道数=" + count
                + " 有路线=" + guide.hasRoute() + " 高德状态=" + guide.amapState);
    }

    public void updateLanes(Lane[] newLanes) {
        boolean restored = laneUnavailableAt != 0;
        main.removeCallbacks(expireDisabledLanes);
        laneUnavailableAt = 0;
        laneAwaitingGuide = newLanes != null && newLanes.length > 0;
        int oldN = lanes != null ? lanes.length : 0;
        boolean changed = restored || newLanes == null || lanes == null
                || newLanes.length != oldN || lanes.length == 0;
        if (!changed && newLanes.length > 0 && lanes.length > 0) {
            for (int i = 0; i < newLanes.length; i++) {
                if (newLanes[i].type != lanes[i].type
                        || newLanes[i].backIcon != lanes[i].backIcon
                        || newLanes[i].advised != lanes[i].advised) {
                    changed = true;
                    break;
                }
            }
        }
        /* v1.9.29：记录这一帧车道对应的引导段，供 laneLive() 判断是否还属于同一段。
         * 13012 在导航中只有 2~3 帧/分钟，固定 120 秒会把长直路上的车道行误隐藏。 */
        boolean segmentChanged;
        synchronized (guide) {
            String newCur = guide.hasRoute() ? guide.curRoad : guide.currentRoad();
            String newNext = guide.nextRoad;
            segmentChanged = !n(newCur).equals(laneCurRoad)
                    || !n(newNext).equals(laneNextRoad);
            laneCurRoad = newCur;
            laneNextRoad = newNext;
            laneRouteBacked = guide.hasRoute();
            laneRouteKnown = guide.fresh() || driving();
        }
        lanes = newLanes;
        if (changed) {
            StringBuilder sb = new StringBuilder();
            if (newLanes != null) {
                for (int i = 0; i < newLanes.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append('#').append(newLanes[i].number)
                            .append(":t").append(newLanes[i].type)
                            .append(":b").append(newLanes[i].backIcon)
                            .append(newLanes[i].advised ? "*" : "");
                }
            }
            fl().log("LANE", "车道变化 [" + sb + "] (t=类型 b=背景图标 *=推荐)");
        }
        /* 车道内容没变但引导段变了，也要通知：否则换段后新帧到齐、车道行仍要等 1s tick。 */
        if (changed || segmentChanged) notifyNav();
    }

    /**
     * v1.9.29：车道行是否还该显示。
     *
     * <p>导航中车道帧很稀疏（实车 2~3 帧/分钟），原来固定 120 秒新鲜度会让
     * 长直路上的车道行整行消失。现在改成“跟随当前引导段”：
     * <ul>
     *   <li>导航中：只要当前 nextRoad 与车道帧记录的 nextRoad 一致，最多保留 5 分钟；</li>
     *   <li>nextRoad 变了（转过弯/换路）或退出导航 → 立即不显示；</li>
     *   <li>无目的地巡航：没有引导段，最多保留 120 秒（上一段导航的尾巴）。</li>
     * </ul>
     * 数据本身仍然只来自高德 13012，不伪造。
     */
    public boolean laneLive(boolean navigating) {
        return "有效".equals(laneReason(navigating));
    }

    private String laneReason(boolean navigating) {
        Lane[] l = lanes;
        if (l == null || l.length == 0) return "未收到有效车道";
        long age = SystemClock.elapsedRealtime() - l[0].updatedMs;
        if (age < 0 || age >= (navigating ? 300000 : 120000)) return "车道已过期";
        if (laneUnavailableAt > 0
                && SystemClock.elapsedRealtime() - laneUnavailableAt >= LANE_UNAVAILABLE_GRACE_MS) {
            return "高德车道数据已暂停";
        }
        if (laneRouteKnown && laneRouteBacked != navigating) return "导航与巡航已切换";
        String road = navigating ? guide.curRoad : guide.currentRoad();
        if (laneCurRoad != null && laneCurRoad.length() > 0
                && road.length() > 0 && !laneCurRoad.equals(road)) {
            return "当前道路已变化";
        }
        if (navigating) {
            String next = guide.nextRoad;
            if (laneNextRoad != null && laneNextRoad.length() > 0
                    && next != null && next.length() > 0
                    && !laneNextRoad.equals(next)) {
                return "下一道路已变化";
            }
        }
        return "有效";
    }

    /* ------------------------------------------------------------------
     * v2.1.6：三主页统一的显示门控
     *
     * 三个主页各写一套「什么时候显示」的判据，结果就是同一时刻一个界面显示、
     * 另一个不显示（最典型：退出导航后信息页还挂着 2 分钟旧车道）。
     * 判据收到这里，页面只管画。
     * ------------------------------------------------------------------ */

    public static final int NAV_IDLE = 0, NAV_ROUTE = 1, NAV_CRUISE = 2;

    /** 导航 / 巡航 / 空闲——三主页共用的状态判定（原先在 NavCard、MinimNavCard 各写一份）。 */
    public int navState() {
        Guide g = guide;
        if (g.hasRoute()) return NAV_ROUTE;
        if (g.cruiseActive() || g.currentRoad().length() > 0) return NAV_CRUISE;
        return NAV_IDLE;
    }

    public boolean navigating() {
        return navState() == NAV_ROUTE;
    }

    public boolean cruising() {
        return navState() == NAV_CRUISE;
    }

    /** 导航中或巡航中——车道条/电子眼有没有位置放。 */
    public boolean driving() {
        return navState() != NAV_IDLE;
    }

    /** 车道条：行驶中，且车道帧属于当前引导段。 */
    public boolean laneVisible() {
        return driving() && laneLive(navigating());
    }

    /**
     * 红绿灯：只判新鲜 / 倒计时还有 / 灯灭后的极短冷却。
     *
     * <p>不额外加「行驶中」门控——60073 只有 10 秒有效期，导航一停它自己就消失了，
     * 多加一层反而造成「卡片页还亮着、极简页已经没了」。
     *
     * <p><b>v2.1.7：冷却 8 秒 → 1 秒。</b>2026-10-27 用四份实车日志（10-16/19/20/25）
     * 统计了 66 次真实过路口：「灯灭」中位只持续 1.0 秒，下一盏灯在
     * <b>中位 2.5 秒</b>后到达（P90 4.3 秒），其中 97% 落在 8 秒内。
     * 也就是说原来的 8 秒冷却把几乎每一个「下一个路口」都吞掉了，
     * 用户实际要等 9~10 秒才看见灯，表现就是「快到路口才出现」。
     *
     * <p>1 秒只压掉灯灭瞬间那种亚秒级翻回（日志里 16.7% 在 1 秒内，最长只多等 1 秒），
     *
     * <p>v2.1.8 曾把这里改成 rawLeftNow()（让灯撑到倒计时真归零），实车反馈不好——
     * 倒计时末段会变成「--」，已撤回，保持 v2.1.7 的行为。
     */
    public boolean tlVisible() {
        refreshTrafficLightSelection();
        synchronized (tl) {
            TrafficLight t = tl;
            long now = SystemClock.elapsedRealtime();
            boolean cooling = t.clearedAt > 0 && now - t.clearedAt < TL_COOLDOWN_MS;
            if (!t.fresh() || cooling) return false;
            if (t.patched) {
                long elapsed = (now - t.updatedMs) / 1000;
                for (TrafficSignal s : t.patchSignals) {
                    if (!s.valid()) continue;
                    if (s.seconds < 0 || s.seconds - elapsed > 0) return true;
                }
                return false;
            }
            /* v3.6.0：判据只看「高德推没推有效的灯态」，不再掺导航/巡航状态。
             *
             * 高德什么时候推 60073 由它自己决定（实测：有路线时每分钟 50+ 帧，
             * 纯巡航时可能一帧都没有）。我们能做的只是「推了就显示、没推就隐藏」，
             * 而不是自己按导航/巡航再筛一遍——旧代码里 TrafficSignalStrip 在
             * 非导航态把方向强制成 UNKNOWN，NavCard 虽未拦灯但页面本身在巡航态
             * 会把整块导航区让位，结果就是巡航时灯明明收到了却看不见。
             *
             * leftNow()>0 仍然保留：倒计时归零就是这盏灯已经过完了。 */
            return t.leftNow() > 0 && (t.status == 1 || t.status == 4);
        }
    }

    /** v2.1.7：灯灭后的冷却，只够压掉亚秒级翻回。见 {@link #tlVisible()} 的统计。 */
    private static final long TL_COOLDOWN_MS = 1000;

    /** 电子眼：行驶中且相机帧新鲜。 */
    public boolean cameraVisible() {
        return driving() && guide.cameraFresh();
    }

    public void updateLyricLine(String line) {
        synchronized (music) {
            if (line == null || line.length() == 0) return;
            // v2.4.0: dedup independent of UI consumption - the same line
            // arrives on two channels and used to be appended twice
            if (line.equals(lastLyricLine)) return;
            lastLyricLine = line;
            music.lyricLine = line;
            if (music.playing) {
                music.playedMs += SystemClock.elapsedRealtime() - music.trackStartMs;
                music.trackStartMs = SystemClock.elapsedRealtime();
            }
        }
        notifyMusic();
    }

    public void updateTrack(String title, String artist, String album, long durationMs) {
        synchronized (music) {
            boolean newTrack = false;
            if (title != null && title.length() > 0 && !title.equals(music.title)) {
                long now = SystemClock.elapsedRealtime();
                // v2.4.0 de-bounce: the two channels occasionally disagree for
                // one frame; a title that flips back within 3 s is the same track
                boolean bounceBack = title.equals(prevTitle)
                        && now - lastTrackChangeAt < 3000;
                if (!bounceBack) {
                    prevTitle = music.title;
                    lastTrackChangeAt = now;
                    newTrack = true;
                } else {
                    newTrack = false;
                }
                music.title = title;
            }
            if (artist != null) music.artist = artist;
            if (album != null) music.album = album;
            if (durationMs > 0) music.durationMs = durationMs;
            if (title != null && title.length() > 0) music.lastMetaAt = SystemClock.elapsedRealtime();
            if (newTrack) {
                music.playedMs = 0;
                music.trackStartMs = SystemClock.elapsedRealtime();
                music.lyricLine = "";
                lastLyricLine = "";
                fl().log("MUSIC", "切歌 → " + title
                        + (durationMs > 0 ? " 时长" + (durationMs / 1000) + "s" : ""));
            }
        }
        notifyMusic();
    }

    public void updatePlayStatus(boolean playing) {
        synchronized (music) {
            /* 点击播控后 900ms 内的迟到回推若与乐观态相反，忽略：
             * 车机 A2DP_PLAYSTATUS 常比 binder 指令慢半拍，别把刚翻好的按钮打回旧态。 */
            if (playing != optimisticPlayValue
                    && SystemClock.elapsedRealtime() < optimisticPlayUntilMs) return;
            if (playing == music.playing) return;
            music.playing = playing;
            if (playing) {
                music.trackStartMs = SystemClock.elapsedRealtime();
            } else {
                music.playedMs += SystemClock.elapsedRealtime() - music.trackStartMs;
            }
        }
        notifyMusic();
    }

    void updateCar(long fieldsMask) {
        notifyCar();
    }

    public VehicleProvider vehicle() {
        return vehicleProvider;
    }

    public ConnectivityProvider connectivity() {
        return connectivity;
    }

    public AirProvider air() {
        return airProvider;
    }

    public DiagnoseProvider diagnose() {
        return diagnoseProvider;
    }

    public WeatherProvider weather() {
        return weatherProvider;
    }

    public Prefs prefs() {
        return prefs;
    }

    public interface AirListener { void onAir(); }

    private final CopyOnWriteArrayList<AirListener> airLs = new CopyOnWriteArrayList<AirListener>();

    public void addAirListener(AirListener l) { if (l != null) airLs.addIfAbsent(l); }
    public void removeAirListener(AirListener l) { airLs.remove(l); }

    public void notifyAirPublic() {
        main.post(new Runnable() { public void run() { for (AirListener l : airLs) try { l.onAir(); } catch (Throwable ignored) { } } });
    }

    // ---------------------------------------------------------------- weather

    public interface WeatherListener { void onWeather(); }

    private final CopyOnWriteArrayList<WeatherListener> weatherLs =
            new CopyOnWriteArrayList<WeatherListener>();

    public void addWeatherListener(WeatherListener l) { if (l != null) weatherLs.addIfAbsent(l); }
    public void removeWeatherListener(WeatherListener l) { weatherLs.remove(l); }

    /** 天气快照变了（取到新数据 / 失败 / 开始加载）。 */
    public void notifyWeatherPublic() {
        main.post(new Runnable() {
            public void run() {
                for (WeatherListener l : weatherLs) try { l.onWeather(); } catch (Throwable ignored) { }
            }
        });
    }

    io.github.ybshayu.ns.diag.FlightLog fl() {
        return io.github.ybshayu.ns.diag.FlightLog.get(ctx);
    }

    /** v3.2.1: public log access for pages (wallpaper picker etc.). */
    public void logPublic(String tag, String msg) {
        fl().log(tag, msg);
    }

    public boolean loggingEnabled() {
        return fl().isLogEnabled();
    }

    private void logNavigationPresentation(boolean force) {
        if (!loggingEnabled()) return;
        int state = navState();
        String laneState = driving() ? laneReason(navigating()) : "缺少行驶状态";
        boolean lightVisible = tlVisible();
        String presentation = "模式=" + (state == NAV_ROUTE ? "导航" : state == NAV_CRUISE ? "巡航" : "空闲")
                + " 有路线=" + guide.hasRoute() + " 高德状态=" + guide.amapState
                + " 高德窗口=" + amapWindow + " 最近引导状态=" + amapGuidance
                + " NiSA前台=" + !uiMuted + " 红绿灯显示=" + lightVisible
                + " 灯来源=" + lightSource()
                + " 灯数=" + (lightVisible ? trafficSignals().length : 0)
                + " 车道判定=" + laneState;
        if (!force && presentation.equals(lastNavigationPresentation)) return;
        lastNavigationPresentation = presentation;
        long now = SystemClock.elapsedRealtime();
        fl().log("NAV_UI", "显示判定 " + presentation
                + " 高德断流ms=" + (lastAmapFrameAt == 0 ? -1 : now - lastAmapFrameAt)
                + " 灯龄ms=" + (tl.updatedMs == 0 ? -1 : now - tl.updatedMs)
                + " 车道累计=" + laneFrames + " 有效=" + laneValidFrames
                + " 未启用=" + laneDisabledFrames + " 异常=" + laneInvalidFrames);
    }

    // ---- v3.3.2: lights drive day/night ----------------------------------

    private boolean lightNightKnown;
    private boolean lightNight;
    /* v2.1.0：灯光→昼夜改为**立即生效**。
     * 原来的 2.4 秒去抖是为了压掉 2026-10-16 那次 lights=1 只持续 2 秒的抖动，
     * 但用户 2026-10-20 明确要求“切换灯光后桌面立即跟随”，去抖会让人感觉慢半拍。
     * 抖动问题改由 UI 侧“手动覆盖让位”处理（见 HomeActivity.onThemeChanged）。 */

    /**
     * Called whenever a light channel reports a change.
     *
     * The car derives its own day/night index from the ILL light byte (MCU 65H
     * -> onDayNightAutoStateResponse), so "headlights on" has to mean night
     * here too. Previously nothing connected the two, which is why turning the
     * headlights on did nothing to the UI.
     *
     * Only drives the theme when the light value actually changes, so a manual
     * day/night toggle is not fought over by a constant light reading.
     */
    public synchronized void onLightChanged() {
        DataHub.Car c = car;
        int rawLights;
        boolean night, beam, rear, fog;
        synchronized (c) {
            Boolean headlights = c.headlightsOn();
            if (headlights == null) return;
            night = headlights;
            rawLights = c.lights;
            beam = c.beamLight;
            rear = c.rearLight;
            fog = c.frontFog;
        }
        /* v3.10.0: 高德 9.1 的 10048 昼夜广播入口已实机验证可用。
         * 原车灯信号仍由诊断通道送到这里；桥接发送 1=日间 / 2=夜间，
         * 让高德重新跟随大灯，不需要改高德包或平台签名。 */
        if (headlightRequested && guide.amapGeneration == fl().amapGeneration()) sendHeadlightToAmap(night);
        syncDayNightToAmap(night, "灯光变化");
        // v1.7.7：场景助手「夜间自动」关掉时，灯光不再驱动主题（只按时段切）。
        // 放在这里而不是 UI 层：这是唯一一处灯光→主题的驱动点。
        if (!prefs.getScenario(ScenarioEngine.SCN_NIGHT)) return;
        if (lightNightKnown && lightNight == night) return;
        lightNightKnown = true;
        lightNight = night;
        fl().log("DN", "灯光联动 → " + (night ? "夜间" : "白天")
                + "（立即生效，诊断lights=" + rawLights + " 大灯=" + beam
                + " 后灯=" + rear + " 前雾=" + fog + "）");
        io.github.ybshayu.ns.ThemeState.setNight(lightNight);
    }

    private static final long AMAP_FRAME_GAP_MS = 5000;
    private boolean amapNightKnown, amapNight;
    private long lastAmapFrameAt;
    private boolean settingRequested;
    private boolean headlightRequested;
    private static final long[] DAY_NIGHT_RETRY_MS = {1000, 2000, 5000};
    private int dayNightRetryIndex = DAY_NIGHT_RETRY_MS.length;
    private final Runnable dayNightRetry = new Runnable() {
        @Override
        public void run() {
            synchronized (DataHub.this) {
                if (!amapNightKnown || dayNightRetryIndex >= DAY_NIGHT_RETRY_MS.length) return;
                if (guide.amapGeneration != fl().amapGeneration()) return;
                sendDayNightToAmap(amapNight, "延后重发" + (dayNightRetryIndex + 1));
                dayNightRetryIndex++;
                if (dayNightRetryIndex < DAY_NIGHT_RETRY_MS.length) {
                    main.removeCallbacks(this);
                    main.postDelayed(this, DAY_NIGHT_RETRY_MS[dayNightRetryIndex]);
                }
            }
        }
    };

    /** 高德 10016 类型 0 询问的是实际灯光。开机时等首个有效值，不能用桌面主题代替。 */
    public synchronized void onAmapHeadlightRequest() {
        Boolean on = car.headlightsOn();
        if (on == null) {
            headlightRequested = true;
            return;
        }
        sendHeadlightToAmap(on);
    }

    private void sendHeadlightToAmap(boolean on) {
        headlightRequested = false;
        int state = on ? 0 : 1;
        try {
            ctx.sendBroadcast(AmapControl.request(ctx, 10017).putExtra("EXTRA_TYPE", 0)
                    .putExtra("EXTRA_STATE", state).putExtra("EXTRA_HEADLIGHT_STATE", state));
            fl().log("DN", "高德大灯回复 10017 → " + (on ? "开(0)" : "关(1)"));
        } catch (RuntimeException failure) {
            fl().log("DN", "高德大灯回复失败 " + failure);
        }
    }

    /** 车机 Settings 索引和系统广播仅在尚未取得真实灯光时补充昼夜模式。 */
    public synchronized void bridgeDayNightToAmap(boolean night, String source) {
        if (car.headlightsOn() == null) syncDayNightToAmap(night, source);
    }

    private void syncDayNightToAmap(boolean night, String source) {
        if (amapNightKnown && amapNight == night) return;
        amapNightKnown = true;
        amapNight = night;
        sendDayNightToAmap(night, source);
        scheduleDayNightRetry();
    }

    private synchronized void onAmapDayNightFeedback(boolean night) {
        boolean matched = amapNightKnown && amapNight == night;
        if (matched) cancelDayNightRetry();
        fl().log("DN", "高德昼夜反馈 " + (night ? "夜间(38)" : "日间(37)") + " 与当前目标一致=" + matched);
    }

    /** 断流后补发一次。即使广播连续，高德的 60020 也需要单独答复。 */
    public void onAmapFrameReceived(boolean dayNightRequested) {
        long now = SystemClock.elapsedRealtime();
        if (lastAmapFrameAt == 0 || now - lastAmapFrameAt > AMAP_FRAME_GAP_MS) {
            fl().recordAmapEnvironment("高德广播恢复");
            if (lastAmapFrameAt > 0) fl().log("ANAVI", "广播恢复，间隔ms=" + (now - lastAmapFrameAt));
        }
        refreshAmapGeneration();
        synchronized (this) {
            boolean resumed = lastAmapFrameAt == 0 || now - lastAmapFrameAt > AMAP_FRAME_GAP_MS;
            if (amapNightKnown && (dayNightRequested || resumed)) {
                sendDayNightToAmap(amapNight, dayNightRequested ? "高德查询60020" : "高德启动补发");
                if (resumed) scheduleDayNightRetry();
            } else if (dayNightRequested) {
                fl().log("DN", "高德查询60020，等待车机昼夜信号");
            }
            lastAmapFrameAt = now;
        }
    }

    private void checkBackgroundSetting() {
        if (!loggingEnabled()) {
            settingRequested = false;
            return;
        }
        if (settingRequested || lastAmapFrameAt == 0
                || SystemClock.elapsedRealtime() - lastAmapFrameAt > AMAP_FRAME_GAP_MS) return;
        settingRequested = true;
        try {
            String pkg = AmapControl.targetPkg(ctx);
            ctx.sendBroadcast(new Intent("AUTONAVI_STANDARD_BROADCAST_RECV")
                    .setPackage(pkg).putExtra("KEY_TYPE", 12007)
                    .putExtra("EXTRA_SETTING_TYPE", 1));
            for (int request = 0; request <= 1; request++) {
                ctx.sendBroadcast(new Intent("AUTONAVI_STANDARD_BROADCAST_RECV")
                        .setPackage(pkg).putExtra("KEY_TYPE", 12404)
                        .putExtra("EXTRA_REQUEST_AUTO_STATE", request));
            }
            fl().log("AMAP_SETTING", "查询后台巡航播报开关 12007、窗口和引导状态 12404");
        } catch (RuntimeException failure) {
            fl().log("AMAP_SETTING", "查询失败 " + failure);
        }
    }

    private void scheduleDayNightRetry() {
        main.removeCallbacks(dayNightRetry);
        dayNightRetryIndex = 0;
        main.postDelayed(dayNightRetry, DAY_NIGHT_RETRY_MS[0]);
    }

    private void cancelDayNightRetry() {
        main.removeCallbacks(dayNightRetry);
        dayNightRetryIndex = DAY_NIGHT_RETRY_MS.length;
    }

    private void refreshAmapGeneration() {
        long generation = fl().amapGeneration();
        if (generation == guide.amapGeneration) return;
        naviVolumeBridge.reset("高德安装变化");
        clearNavigation();
        synchronized (keyTypeCounts) {
            keyTypeCounts.clear();
            anaviTotal = 0;
        }
        synchronized (tl) {
            // 换包后是新的会话，旧路口的防闪烁冷却不能挡住原版的第一盏灯。
            tl.clearedAt = 0;
            tl.framesPatched = 0;
            tl.framesVanilla = 0;
            tl.framesRoute = 0;
            tl.framesCruise = 0;
            tl.sourceSwitches = 0;
            tl.conflictCount = 0;
            tl.prevStatus = -99;
            tl.prevStatusAt = 0;
            tl.prevFrameDirection = TrafficSignal.UNKNOWN;
            tl.lastPatchedCount = -1;
            tl.lastPatchedJson = null;
            tl.lastFramePatched = false;
        }
        synchronized (this) {
            cancelDayNightRetry();
            headlightRequested = false;
            lastAmapFrameAt = 0;
            guide.amapGeneration = generation;
        }
        amapWindow = "未知";
        amapGuidance = "未知";
        settingRequested = false;
        lastNavigationPresentation = "";
        laneFrames = 0;
        laneValidFrames = 0;
        laneDisabledFrames = 0;
        laneInvalidFrames = 0;
        prevPatchedCount = Integer.MIN_VALUE;
        fl().log("AMAP_ENV", "高德已更换，清除旧灯态、车道及计数");
    }

    private void sendDayNightToAmap(boolean night, String reason) {
        try {
            ctx.sendBroadcast(AmapControl.request(ctx, 10048).putExtra("EXTRA_DAY_NIGHT_MODE", night ? 2 : 1));
            fl().log("DN", "高德昼夜请求(" + reason + ") → "
                    + (night ? "夜间(2)" : "日间(1)"));
        } catch (Throwable t) {
            fl().log("DN", "高德昼夜桥接失败 " + t);
        }
    }

    /** v3.3.2: lights are authoritative once the car actually delivers them. */
    public boolean lightThemeActive() {
        return lightNightKnown;
    }

    // ---- v2.5.0 full-rate capture (1 Hz per channel, reusable forever) ----
    private long fullGuideAt, fullTlAt, fullLaneAt;

    private boolean due(long last, long minMs) {
        return SystemClock.elapsedRealtime() - last >= minMs;
    }

    private static String n(String s) {
        return s == null ? "" : s;
    }
}
