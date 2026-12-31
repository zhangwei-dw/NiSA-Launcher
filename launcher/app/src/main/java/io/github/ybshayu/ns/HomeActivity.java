package io.github.ybshayu.ns;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Apps;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WirelessAdb;
import io.github.ybshayu.ns.data.DynamicWallpaperStore;
import io.github.ybshayu.ns.ui.DynamicWallpaperView;
import io.github.ybshayu.ns.data.ScenarioEngine;
import io.github.ybshayu.ns.preview.TrafficReplay;
import io.github.ybshayu.ns.ui.LyricScrollView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.ScalingRoot;
import io.github.ybshayu.ns.ui.Tokens;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.WallpaperView;
import io.github.ybshayu.ns.ui.home.DockBar;
import io.github.ybshayu.ns.ui.home.StatusBar;
import io.github.ybshayu.ns.ui.home.HomeScreen;
import io.github.ybshayu.ns.ui.dash.DashHome;
import io.github.ybshayu.ns.ui.page.AppsPage;
import io.github.ybshayu.ns.ui.page.Page;
import io.github.ybshayu.ns.ui.page.ScenarioPage;
import io.github.ybshayu.ns.ui.page.SettingsPage;
import io.github.ybshayu.ns.ui.page.WallpaperPage;

import java.util.Calendar;

/**
 * NiSA桌面（UI设计规范 v1.0 实现）。
 *
 * 一棵 Activity：ScalingRoot 把 1280×720 设计空间缩放到实屏，
 * stage 里依次是壁纸 → 主页 → 内页 → 悬浮窗 → toast。
 * 数据全部来自 DataHub（HSAE binder + 高德广播），UI 只读快照。
 */
public class HomeActivity extends Activity implements ThemeState.Listener {

    /* 内页索引 */
    /* v1.7.7：导航 Hub 页已删除，导航入口直接打开高德 App。 */
    /* v2.5.7：取消方控后「方向盘按键」页整页删除，内页从 5 个变 4 个，索引整体 -1。 */
    private static final int PAGE_APPS = 0;
    private static final int PAGE_WALLPAPER = 1;
    private static final int PAGE_SCENARIO = 2;
    private static final int PAGE_SETTINGS = 3;
    private static final int PAGE_COUNT = 4;

    private DataHub hub;
    private Prefs prefs;
    private AppRepo appRepo;

    private ScalingRoot scalingRoot;
    private FrameLayout stage;
    private WallpaperView wallpaper;
    private DynamicWallpaperView dynamicWallpaper;
    private boolean wallpaperResumed;
    private HomeScreen home;
    /**
     * 驾驶舱 2.0（homePage = 3）：新主页根容器（{@code ui/dash}）。
     * 旧三套主页（0 卡片 / 1 信息 / 2 极简）原样保留 —— 设置页把 homePage 写回 0/1/2 即可回滚，
     * 两条路径互不覆盖：只有 {@link #homePageMode} 指向的那一套可见。
     */
    private DashHome dashHome;
    /** 构造 DashHome 失败（老机型 / OOM 等）：回落旧主页并提示一次，不让桌面起不来。 */
    private boolean dashFallback;
    /** 当前主页形态：3 = 驾驶舱 2.0；0/1/2 = 旧版卡片 / 信息 / 极简。 */
    private int homePageMode = 2;
    private TrafficReplay trafficReplay;
    private DockBar dock;
    /* v2.2.0：顶栏挂在 stage 层（页面之上、toast 之下），所有页面常驻。 */
    private StatusBar statusBar;
    private TextView toast;
    /* v2.1.1：超速边缘红光层（纯显示，见 EdgeFlashView）。 */
    private io.github.ybshayu.ns.ui.EdgeFlashView edgeFlash;
    /* v1.0.2 规范第 1 项：卡片主页两侧上滑弹出的四应用快捷面板（挂 stage，toast 之下）。 */
    private io.github.ybshayu.ns.ui.home.QuickPanel quickPanel;

    /* USB 歌词（上游 v1.0.7 融合）：Dock 原地展开 + 全屏浮层/选择器，配色走 Tokens。 */
    private static final int DOCK_LYRIC_EXPANSION_GAP = 12;
    private static final int DOCK_LYRIC_EXPANSION_LINES = 5;
    private static final float DOCK_LYRIC_EXPANSION_TEXT = 28f;
    private boolean dockLyricExpanded;
    private FrameLayout dockLyricExpansion;
    private LyricScrollView dockLyricExpansionView;
    private FrameLayout lyricOverlay;
    private TextView lyricOverlayTitle;
    private TextView lyricOverlayStatus;
    private TextView lyricOverlayOffset;
    private LyricScrollView lyricOverlayView;
    private FrameLayout lyricPickerOverlay;
    private LinearLayout lyricPickerList;
    private TextView lyricPickerStatus;
    private int lyricPickerToken;

    /* Dock 几何：内页常驻，所以放在 Activity 的 stage 层（页面之上、toast 之下）。
     * 内页底部要给 Dock 让出位置，见 ui/page/Page 的 wrap 内边距。 */
    private static final int DOCK_MARGIN = 26;
    /**
     * v2.7.4：顶栏改用「先保证背景、再固定白字」，不再是"猜字色"。
     *
     * <p>三条硬数字（sRGB 亮度 0~255，因为 Android 的 alpha 混合就发生在 sRGB 空间）：
     * <ul>
     *   <li>白字要 4.5:1，背景必须 ≤ <b>118</b></li>
     *   <li>白字 / 深字对比度相等的那一点在 <b>128</b>（≈50% 灰）——导航区大字按它分流</li>
     *   <li>自定义壁纸在 {@code drawCustom()} 里已经全局压了 22% 黑，采样必须乘 0.78</li>
     * </ul>
     */
    private static final double SCRIM_TARGET_V = 118.0;
    /** 导航区大字换深色的分界（128 ≈ 50% 灰，两种字色对比度在这点相等）。 */
    private static final double DARK_TEXT_V = 128.0;
    /** 自定义壁纸在 WallpaperView.drawCustom() 里叠的全局压暗。 */
    private static final double CUSTOM_SCRIM = 0.78;
    /** 顶栏补黑的强度上限（再深就明显发黑了）。 */
    private static final double SCRIM_MAX = 0.55;

    private static final int DOCK_BOTTOM = 16;
    private static final int DOCK_HEIGHT = 72;

    private final Page[] pages = new Page[PAGE_COUNT];
    private int current = -1;

    /* P0-4：向单例 DataHub 注册的监听要保存引用，onDestroy 时逐一反注册，
     * 否则每次 Activity 重建都会把整棵 View 树泄漏在单例里。 */
    private DataHub.NavListener navListener;
    private DataHub.MusicListener musicListener;
    private DataHub.CarListener carListener;
    private DataHub.ConnListener connListener;
    private DataHub.AirListener airListener;
    private DataHub.WeatherListener weatherListener;
    private Page.Host pageHost;
    /** 复用同一个 Calendar，避免每秒 tick 分配。 */
    private final Calendar clockCal = Calendar.getInstance();

    private final Handler main = new Handler(Looper.getMainLooper());

    /**
     * v2.7.21：内存采样，每 60 秒一条。
     *
     * <p>为什么要加：车机只有 384MB，但之前整份飞行日志里<b>一条内存记录都没有</b>，
     * 老爷问"还扛得住吗"，我根本没法回答 —— 只能靠猜，那不行。
     *
     * <p>三项要一起看：
     * <ul>
     *   <li><b>java</b>：Dalvik 堆。持续上涨通常是 View / 集合泄漏</li>
     *   <li><b>native</b>：Skia 位图与 JNI 缓冲。壁纸、应用图标解码都落在这里</li>
     *   <li><b>系统可用</b>：这才是决定会不会被 LMK 杀的指标，java 堆没满也可能先被杀</li>
     * </ul>
     */
    private final Runnable memTask = new Runnable() {
        public void run() {
            sampleMemory();
            main.postDelayed(this, 60000L);
        }
    };

    private void sampleMemory() {
        try {
            Runtime rt = Runtime.getRuntime();
            long max = rt.maxMemory();
            long used = rt.totalMemory() - rt.freeMemory();
            long nat = android.os.Debug.getNativeHeapAllocatedSize();
            String avail = "?";
            String total = "?";
            String low = "";
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                avail = mb(mi.availMem);
                total = mb(mi.totalMem);
                low = mi.lowMemory ? " ★低内存" : "";
            }
            io.github.ybshayu.ns.diag.FlightLog.get(this).log("MEM",
                    "java " + mb(used) + "/" + mb(max)
                            + " · native " + mb(nat)
                            + " · 系统可用 " + avail + "/" + total + low);
        } catch (Throwable t) {
            io.github.ybshayu.ns.diag.FlightLog.get(this).log("MEM", "采样失败 " + t);
        }
    }

    private static String mb(long bytes) {
        return (bytes / 1048576L) + "MB";
    }

    /* v1.9.29：刷新合并。
     * 导航中高德 10001/10019/60073/13011 合计 ~10 条/秒，原来每条都 post 一次
     * 全量 refresh()，主线程被车道/路况视图重建占满，表现就是导航显示滞后、
     * 卡住不动。这里同一时刻只保留一个 pending，80ms 内到达的多次请求合并成一次。 */
    private boolean refreshPending;
    private final Runnable refreshTask = new Runnable() {
        public void run() {
            refreshPending = false;
            refresh();
        }
    };

    /* v1.9.29：回家/公司失败提示。命令发出后仍没有新的导航帧，
     * 说明高德没接（未设置地址/未运行），只提示，不自动打开高德。 */
    private int routeToken;

    /* v2.1.1：上次按回家/公司的时刻，1.5 秒防抖（实车出现过 216ms 双击）。 */
    private long lastRoutePressMs;

    /* v2.1.5：用户最后一次「主动跳到别的应用」的时刻（点回家/公司、点应用图标）。
     * 开机窗口内的 8/20/35 秒复位是为了压掉车机自带高德的抢前台，
     * 但用户自己跳走时不能抢——否则刚点开的导航会被顶掉。 */
    private long lastUserJumpMs;
    /** v2.9.13：桌面是否在前台（开机复位任务据此跳过无谓的拉前台）。 */
    private boolean homeResumed;
    /** v2.9.13：开机复位序列只排一次，避免 BootReceiver + HOME 双入口重复排队。 */
    private boolean bootReassertScheduled;
    /** 开机抢前台窗口截止时刻（elapsedRealtime）；0 = 非开机窗口。 */
    private long bootWindowEndMs;
    /** 开机窗口内失焦回抢计数，封顶防止与车机桌面无限互抢。 */
    private int bootReassertCount;
    private static final int BOOT_REASSERT_MAX = 24;
    /** 系统判定「用户主动离开桌面」的时刻（Home 键/切换任务时由 onUserLeaveHint 回调）。 */
    private long userLeaveHintAt;

    /* 开机后把桌面拉回前台（车机自带桌面/高德开机自启会抢焦点）。 */
    private final Runnable bootReassertTask = new Runnable() {
        public void run() {
            if (homeResumed) return;
            long now = SystemClock.elapsedRealtime();
            if (now > bootWindowEndMs) return;
            if (bootReassertCount >= BOOT_REASSERT_MAX) return;
            /* 用户主动跳去别的应用（导航/应用卡）时让路，不抢。 */
            if (lastUserJumpMs > 0 && now - lastUserJumpMs < 90000) return;
            bootReassertCount++;
            bringToFront();
        }
    };

    /* v1.9.29：性能观测（只有飞行日志开启时才会落盘）。 */
    private long perfLastLog, perfCount, perfSum, perfMax;

    private Bitmap dayBmp, nightBmp;
    /** 导航区大字用深色（true）/ 白色（false）；顶栏永远是白色。 */
    private boolean topBright;
    /** 当前壁纸顶部带 P95 亮度（0~255，未叠加压暗的原始值）。 */
    private double topLum;
    /** v1.0.2 第 3 项：导航条带（文字所在区域）采样结果，换壁纸时重算并缓存。 */
    private boolean navBandLum;
    /** v2.6.0：导航压暗层 / 死区提亮层（都在壁纸之上、内容之下）。 */
    private View navDimLayer;
    private boolean navDimShown;
    private String loadedDayPath = "", loadedNightPath = "";

    private ScenarioEngine scenarios;

    /* v1.7.7：方控昼夜键的"手动覆盖"。按键直接翻转主题；
     * 本项目的昼夜还受"壁纸模式 + 灯光 + 时段"三路影响，所以手动翻转要能被记住，
     * 但又必须在**灯光真的变化**时让位，见 tick 里的灯光变化检测。 */
    private Boolean manualNight;
    private int lastLightsForManual = Integer.MIN_VALUE;

    /** 极简页最近一次应用的昼夜（用于只在昼夜变化时重建三张卡）。 */
    private Boolean lastMinimNight;

    private final Runnable tick = new Runnable() {
        public void run() {
            updateClock();
            requestRefresh();
            if (scenarios != null) scenarios.onTick(hub);   // 场景助手（每秒判一次）
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        hub = DataHub.get(this);
        prefs = hub.prefs();
        hub.start();

        /* v2.3.4：手机端预览用的演示数据注入。
         * 只有 `am start ... --ez demo true` 才会触发，车机正常开机永远不带这个 extra。 */
        if (getIntent() != null && getIntent().getBooleanExtra("demo", false)) {
            int stopSec = getIntent().getIntExtra("demoStopSec", 0);
            int parkSec = getIntent().getIntExtra("demoParkSec", 0);
            io.github.ybshayu.ns.data.DemoInject.start(hub, stopSec, parkSec);
            hub.logPublic("DEMO", "演示数据已注入（仅本次进程，重启即恢复真实数据）"
                    + (stopSec > 0 ? "；" + stopSec + " 秒后模拟广播断流（车速保持）" : ""));
        }

        /* v2.5.8：调试用 —— `--ez resetColors true` 走设置页「恢复默认」同一条代码路径。
         * 手机 MIUI 会把 `input tap` 吞掉（实测点顶栏图标都没反应），没法用点击验证开关/按钮。 */
        if (getIntent() != null && getIntent().getBooleanExtra("resetColors", false)) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                        public void run() {
                            Page pg = ensurePage(PAGE_SETTINGS);
                            if (pg instanceof SettingsPage) {
                                ((SettingsPage) pg).resetAllColors();
                            }
                        }
                    }, 900);
        }

        /* v2.7.4：调试用 —— `--ez openChangelog true` 直接打开「更新记录」浮层。
         * 同样是因为这台手机把 `input tap` 吞掉了，点不进设置页那个入口。 */
        if (getIntent() != null && getIntent().getBooleanExtra("openChangelog", false)) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                        public void run() {
                            showPage(PAGE_SETTINGS);
                            if (pages[PAGE_SETTINGS] instanceof SettingsPage) {
                                ((SettingsPage) pages[PAGE_SETTINGS]).showChangelogForDebug();
                            }
                        }
                    }, 900);
        }

        /* v2.4.5：调试用 —— `--ei openPage N` 直接打开指定内页
         * （v2.5.7 起内页改编号：0 应用 / 1 壁纸 / 2 场景 / 3 设置；99 = 壁纸+选择器）。
         * 手机上没有 adb 点击权限时用它截图核对内页布局。 */
        if (getIntent() != null && getIntent().hasExtra("openPage")) {
            final int pg = getIntent().getIntExtra("openPage", -1);
            if (pg >= 0 && pg < PAGE_COUNT) {
                /* 等 buildStage() 把页面建好再切 */
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            public void run() {
                                showPage(pg);
                            }
                        }, 900);
            } else if (pg == 99) {
                /* 99 = 壁纸页 + 直接打开文件选择器（调试用） */
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            public void run() {
                                showPage(PAGE_WALLPAPER);
                                if (pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
                                    ((WallpaperPage) pages[PAGE_WALLPAPER]).openPickerForDebug();
                                }
                            }
                        }, 900);
            }
        }

        /* P3-16：调试用 —— `--ei arrangeMode 1` 直接进应用页的编辑（排序）模式。
         * 这台手机 `input tap` 被系统吞掉，点不进右下角那个「编辑」，只能这样截图核对。 */
        if (getIntent() != null && getIntent().getIntExtra("arrangeMode", 0) != 0) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                        public void run() {
                            showPage(PAGE_APPS);
                            if (pages[PAGE_APPS] instanceof AppsPage) {
                                ((AppsPage) pages[PAGE_APPS]).setArrangeMode(true);
                            }
                        }
                    }, 900);
        }

        /* 应用仓库：PackageManager 动态查询 + 安装/卸载广播同步 */
        appRepo = new AppRepo(this);
        appRepo.start();

        /* 保活服务：把进程优先级抬到前台级，防低内存车机 LMK 杀桌面 */
        try {
            startService(new Intent(this, io.github.ybshayu.ns.data.KeepAliveService.class));
        } catch (Throwable ignored) {
        }

        buildUi();
        if (TrafficReplay.available(this)) {
            trafficReplay = new TrafficReplay(this, hub, stage, new TrafficReplay.Listener() {
                public void onRefresh() { refresh(); }
                public void onHomePage(int page) {
                    showPage(-1);
                    switchHomePage(page);
                }
            });
            trafficReplay.handleIntent(getIntent());
        }

        /* 验收辅助：adb shell am start --ei page 1 可直接进信息页（不影响正常启动）。 */
        int forcePage = getIntent() != null ? getIntent().getIntExtra("page", -1) : -1;
        if (forcePage >= 0 && forcePage <= 2) {
            home.setPage(forcePage, false);
            prefs.setHomePage(forcePage);
            /* v2.7.15：setPage(..., false) 不触发 onPageChanged，Dock 会停在初始 GONE。
             * 之前用这个调试入口验「信息页要有 Dock」会得到假结论（以为回归了），
             * 必须在这里补一次 —— 正常滑页路径由 onPageChanged 负责。 */
            updateDockVisibility();
        } else if (forcePage == 3) {
            /* 验收辅助：--ei page 3 直接落驾驶舱 2.0 主页（写 prefs 以便重启后保持）。 */
            switchHomePage(3);
        }

        /* 验收辅助：--ei fakeSource 1(FM) / 2(USB) 注入假数据，让手机也能看到
         * 非蓝牙卡片的真实布局。真车上 ISource 会覆盖它，正常启动不会传这个参数。 */
        int fakeSrc = getIntent() != null ? getIntent().getIntExtra("fakeSource", -1) : -1;
        if (fakeSrc >= 0) {
            hub.debugForceSource(fakeSrc);
            refresh();
        }
        /* v2.2.0：冷启动也要刷一次顶栏主题。上次停在极简页时
         * setPage(..., false) 不触发 onPageChanged，浅底白字会看不见。 */
        updateTopbarTheme();

        /* v2.7.21：内存采样在启动 3 秒后先记一条，之后每 60 秒一条。
         * onDestroy 里的 removeCallbacksAndMessages(null) 会一并清掉。 */
        main.postDelayed(memTask, 3000L);

        /* 验收辅助：--ez edgeflash true 直接触发一次超速边缘红光。
         * 场景引擎在测试手机上被 ACC 门挡住（无车辆 binder），只能这样在台架上验证。 */
        if (getIntent() != null && getIntent().getBooleanExtra("edgeflash", false)) {
            main.postDelayed(new Runnable() {
                public void run() {
                    if (edgeFlash != null) edgeFlash.flash();
                }
            }, 2500);
        }

        /* 验收辅助：--ez route true 触发回家流程，并在 200ms 后再触发一次——
         * 飞行日志里应只出现一条“回家”记录，用于验证 1.5s 防抖。 */
        if (getIntent() != null && getIntent().getBooleanExtra("route", false)) {
            main.postDelayed(new Runnable() {
                public void run() {
                    startAmapRoute(true);
                }
            }, 2500);
            main.postDelayed(new Runnable() {
                public void run() {
                    startAmapRoute(true);
                }
            }, 2700);
        }

        ThemeState.addListener(this);
        navListener = new DataHub.NavListener() {
            public void onNav() {
                requestRefresh();
            }
        };
        musicListener = new DataHub.MusicListener() {
            public void onMusic() {
                requestRefresh();
            }
        };
        carListener = new DataHub.CarListener() {
            public void onCar() {
                /* v2.1.0：灯光字节一变，立即清掉手动昼夜覆盖并重刷壁纸，
                 * 不再等 tick 的 1 秒轮询（用户要求“切灯就立即跟随”）。 */
                if (hub.car.lights != lastLightsForManual) {
                    lastLightsForManual = hub.car.lights;
                    manualNight = null;
                    applyWallpaper(false);
                    applyColors();
                }
                requestRefresh();
            }
        };
        connListener = new DataHub.ConnListener() {
            public void onConn() {
                requestRefresh();
            }
        };
        airListener = new DataHub.AirListener() {
            public void onAir() {
                requestRefresh();
            }
        };
        weatherListener = new DataHub.WeatherListener() {
            public void onWeather() {
                requestRefresh();
            }
        };
        hub.addNavListener(navListener);
        hub.addMusicListener(musicListener);
        hub.addCarListener(carListener);
        hub.addConnListener(connListener);
        hub.addAirListener(airListener);
        hub.addWeatherListener(weatherListener);
        /* v2.5.7：方控（方向盘按键）整体取消 —— 按键监听已移除，见 CHANGELOG。 */

        /* 用户自定义配色：默认全 0，等于规范原样 */
        Palette.loadUserColors(prefs.getUserColors());

        /* v2.1.0：车道推荐已改成只信 13012 的 trafficLaneAdvised，
         * 不再需要后台扫描 84 张 land_N 图片判断“红色占比”，启动时省掉这次扫描。 */

        /* 场景助手引擎：只做本车真做得到的事（见 ScenarioEngine 的注释） */
        scenarios = new ScenarioEngine(prefs, new ScenarioEngine.Ui() {
            public void toast(String msg) {
                HomeActivity.this.toast(msg);
            }

            public void toastBig(String msg) {
                HomeActivity.this.toastBig(msg);
            }

            public void openAmap() {
                openApp(Apps.amap(HomeActivity.this));
            }

            public void pauseMusic() {
                hub.musicPause();
            }

            public void flashOverspeed() {
                if (edgeFlash != null) edgeFlash.flash();
            }

            public void log(String msg) {
                hub.logPublic("SCN", msg);
            }
        });

        applyWallpaper(true);
        showPage(-1);
        updateClock();
        applyColors();

        /* 开机窗口内把桌面拉回前台：车机自带桌面开机优先级比 NiSA 高，会先起来。
         * 策略：BOOT_COMPLETED 里先拉起本 Activity（BootReceiver），这里再用「定时 + 失焦即回抢」
         * 把它盖回来。首枪提前到 1.5 秒，之后拉长间隔；最多 24 次封顶，避免无限互抢。 */
        boolean bootWindow = (getIntent() != null
                && getIntent().getBooleanExtra("fromBoot", false))
                || SystemClock.elapsedRealtime() < 60000;
        if (bootWindow && !bootReassertScheduled) {
            bootReassertScheduled = true;
            long now = SystemClock.elapsedRealtime();
            bootWindowEndMs = Math.max(now + 60000L, 90000L);
            long[] delays = {1500, 4000, 9000, 16000, 28000, 45000};
            for (int i = 0; i < delays.length; i++) {
                main.postDelayed(bootReassertTask, delays[i]);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (trafficReplay == null) return;
        setIntent(intent);
        int page = intent.getIntExtra("page", -1);
        if (page >= 0 && page <= 2) {
            showPage(-1);
            home.setPage(page, true);
            updateDockVisibility();
            updateTopbarTheme();
        } else if (page == 3) {
            showPage(-1);
            switchHomePage(3);
        }
        trafficReplay.handleIntent(intent);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        homeResumed = true;
        main.removeCallbacks(bootReassertTask);   // 已在前台，撤销待执行的抢前台任务
        syncHomePageFromPrefs();   // adb / 设置页在后台改过 homePage 时，回前台对齐
        if (trafficReplay != null) trafficReplay.resume();
        wallpaperResumed = true;
        home.refreshHomeLock();
        updateWallpaperPlayback();
        hub.setUiMuted(false);
        hub.notifyAllUi();
        io.github.ybshayu.ns.data.Heading.start(this);   // 指南针 GPS 航向
        if (pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
            ((WallpaperPage) pages[PAGE_WALLPAPER]).onHostResume();
        }
        if (pages[PAGE_SETTINGS] instanceof SettingsPage) {
            ((SettingsPage) pages[PAGE_SETTINGS]).onHostResume();
        }
        refresh();
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        homeResumed = false;
        long now = SystemClock.elapsedRealtime();
        /* 用户按 Home 键 / 最近任务 / 系统主动切换时，系统会先回调 onUserLeaveHint；
         * 车机自带桌面在后台被系统拉起时不会走这个回调。借此区分“用户主动走”与“被盖住”。 */
        boolean userLeft = userLeaveHintAt > 0 && now - userLeaveHintAt < 1500L;
        if (userLeft) lastUserJumpMs = now;   // 用户主动离开：开机窗口内也不抢回来
        boolean userJumpRecent = lastUserJumpMs > 0 && now - lastUserJumpMs < 90000L;
        /* 开机窗口内一失焦（典型：车机自带桌面后启动盖上来）就 0.7 秒后回抢，
         * 比等固定定时器响应快；用户主动跳走时这里直接不排、bootReassertTask 也会让路。 */
        if (!userLeft && !userJumpRecent && bootWindowEndMs > 0 && now <= bootWindowEndMs
                && bootReassertCount < BOOT_REASSERT_MAX) {
            main.removeCallbacks(bootReassertTask);
            main.postDelayed(bootReassertTask, 700);
        }
        if (trafficReplay != null) trafficReplay.pause();
        wallpaperResumed = false;
        updateWallpaperPlayback();
        io.github.ybshayu.ns.data.Heading.stop();
        hub.setUiMuted(true);
        main.removeCallbacks(tick);
        main.removeCallbacks(refreshTask);
        refreshPending = false;
    }

    /** 系统回调：用户主动离开桌面（Home 键 / 切换任务等）。 */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        userLeaveHintAt = SystemClock.elapsedRealtime();
    }

    /**
     * 所有从桌面发起的对外跳转（应用卡/应用页/快捷面板/设置页系统入口/卸载确认页等）
     * 都统一经过这里：只要目标不是本应用自己的 HomeActivity，就记为用户主动离开，
     * 开机窗口内不再把桌面抢回来。
     */
    @Override
    public void startActivity(Intent intent) {
        boolean toSelf = intent != null && intent.getComponent() != null
                && getPackageName().equals(intent.getComponent().getPackageName())
                && HomeActivity.class.getName().equals(intent.getComponent().getClassName());
        if (!toSelf) {
            lastUserJumpMs = SystemClock.elapsedRealtime();
        }
        super.startActivity(intent);
    }

    /**
     * v2.9.14：Android 6+ 运行时授权回调（壁纸页存储权限）。
     * 不写 @Override：编译期 bootclasspath 是 API 19，Activity 里还没有这个方法；
     * Android 9 运行时按签名反射回调到这里，再转给 WallpaperPage。
     */
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (pages == null) return;
        if (pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
            ((WallpaperPage) pages[PAGE_WALLPAPER]).onRequestPermissionsResult(
                    requestCode, permissions, grantResults);
        }
        if (pages[PAGE_SETTINGS] instanceof SettingsPage) {
            ((SettingsPage) pages[PAGE_SETTINGS]).onRequestPermissionsResult(
                    requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onDestroy() {
        if (trafficReplay != null) trafficReplay.destroy();
        if (dynamicWallpaper != null) dynamicWallpaper.setVideo("");
        ThemeState.removeListener(this);
        /* P0-4：DataHub 是进程单例，不反注册会把整棵 View 树（含 4 个内页）永久持有。 */
        if (hub != null) {
            hub.removeNavListener(navListener);
            hub.removeMusicListener(musicListener);
            hub.removeCarListener(carListener);
            hub.removeConnListener(connListener);
            hub.removeAirListener(airListener);
            hub.removeWeatherListener(weatherListener);
        }
        /* P0-4：MinimBackdrop 的静态 source 持有 WallpaperView（进而持有 Activity）。 */
        io.github.ybshayu.ns.ui.minim.MinimBackdrop.setSource(null);
        if (wallpaper != null) wallpaper.setCustom(null);
        recycleWallpaperBitmaps();
        if (appRepo != null) appRepo.stop();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void recycleWallpaperBitmaps() {
        if (dayBmp != null && !dayBmp.isRecycled()) dayBmp.recycle();
        if (nightBmp != null && !nightBmp.isRecycled()) nightBmp.recycle();
        dayBmp = null;
        nightBmp = null;
        loadedDayPath = "";
        loadedNightPath = "";
    }

    /**
     * P0-4：3GB 车机上被系统提示内存紧张时主动释放可重建的缓存（图标 / 缩略图 /
     * 毛玻璃底图 / 未在显示的壁纸槽），避免被 LMK 直接杀掉。
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (hub == null || prefs == null) return;
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            io.github.ybshayu.ns.data.AppRepo.trimMemory();
            io.github.ybshayu.ns.ui.page.WallpaperPage.trimMemory();
            io.github.ybshayu.ns.ui.dash.WallpaperSheet.trimMemory();
            io.github.ybshayu.ns.ui.minim.MinimBackdrop.trimMemory();
            /* P2：内存吃紧时自动把极简页毛玻璃降级为纯色卡面（下次换壁纸/昼夜时按偏好恢复）。 */
            if (io.github.ybshayu.ns.ui.minim.MinimSkin.glass()) {
                io.github.ybshayu.ns.ui.minim.MinimSkin.setGlass(false);
                if (home != null) home.refreshMinimGlass();
            }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            /* 只释放当前没有显示的那一槽；正在显示的位图仍被 WallpaperView 引用。 */
            boolean night = effectiveNight();
            Bitmap keep = night ? nightBmp : dayBmp;
            if (dayBmp != null && dayBmp != keep) {
                if (!dayBmp.isRecycled()) dayBmp.recycle();
                dayBmp = null;
                loadedDayPath = "";
            }
            if (nightBmp != null && nightBmp != keep) {
                if (!nightBmp.isRecycled()) nightBmp.recycle();
                nightBmp = null;
                loadedNightPath = "";
            }
        }
    }

    /* ================= UI 搭建 ================= */

    private void buildUi() {
        scalingRoot = new ScalingRoot(this);
        setContentView(scalingRoot);

        stage = new FrameLayout(this);
        scalingRoot.addView(stage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 壁纸铺底 */
        wallpaper = new WallpaperView(this);
        stage.addView(wallpaper, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        /* v2.9.8：极简页毛玻璃底图以壁纸层为模糊来源 */
        io.github.ybshayu.ns.ui.minim.MinimBackdrop.setSource(wallpaper);

        /* P0-1：此前这里连续执行了两遍完全相同的 new DynamicWallpaperView + addView，
         * 第一个实例被字段覆盖后仍滞留在 stage 里（孤儿 TextureView ~8MB GPU 缓冲 +
         * 广播监听永不反注册）。只创建一份。 */
        dynamicWallpaper = new DynamicWallpaperView(this);
        dynamicWallpaper.setListener(new DynamicWallpaperView.Listener() {
            public void onPlaybackError() {
                toast("动态壁纸暂时无法播放，已显示静态封面");
            }
        });
        stage.addView(dynamicWallpaper, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* v2.6.0：壁纸之上、所有内容之下的两层（业界 scrim 的标准放法）：
         *  navDimLayer —— 导航中压暗 30%（设置页开关控制）。
         *  （死区提亮不在这里，画在 WallpaperView 内部，少一个合成图层。）
         * 都是 setClickable(false)，不会吞掉卡片/内页的点击。 */
        navDimLayer = new View(this);
        navDimLayer.setBackgroundColor(0x4D000000);     // 黑 30%
        navDimLayer.setClickable(false);
        navDimLayer.setFocusable(false);
        navDimLayer.setVisibility(View.GONE);
        stage.addView(navDimLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* v2.6.2：冷启动时 applyWallpaper() 跑在 buildUi() **之前**（那时这两层还不存在），
         * 所以这里用已经算好的 topLum 补一次可见性，否则死区遮罩永远不显示。 */
        applyTopLuma(topLum);

        /* 主页。v2.2.0：顶栏实例由这里创建并挂到 stage，HomeScreen 只持引用刷数据。 */
        statusBar = new StatusBar(this);
        home = new HomeScreen(this, appRepo, prefs, statusBar);
        // 恢复上次选的布局（卡片式 / 信息页）
        home.setPage(prefs.getHomePage(), false);
        home.setListener(new HomeScreen.Listener() {
            public void onToggleDayNight() {
                toggleDayNight();   // 顶栏昼夜图标 / 极简卡品牌点击
            }

            public void onHomeLockChanged(boolean locked) {
                refreshHomeLockDesc();
                toast(locked ? "主页已锁定" : "主页已解锁");
            }

            public void onOpenHome() {
                showPage(-1);       // 顶栏首页图标 = 回桌面
            }

            public void onSwitchHomeLayout() {
                if (current >= 0) showPage(-1);   // 在内页就先回桌面
                home.togglePage();                // 三套主页循环
            }

            public void onOpenNav() {
                openApp(Apps.amap(HomeActivity.this));   // 导航入口 = 直接开高德（跟随设置包）
            }

            public void onOpenApps() {
                showPage(PAGE_APPS);
            }

            public void onOpenWallpaper() {
                showPage(PAGE_WALLPAPER);
            }

            public void onOpenSettings() {
                showPage(PAGE_SETTINGS);
            }

            public void onOpenApp(String pkg, String label) {
                launchPkg(pkg, label);
            }

            public void onSearch() {
                openApp(Apps.amap(HomeActivity.this));   // 高德（跟随设置包）
            }

            public void onGoHome() {
                startAmapRoute(true);
            }

            public void onGoCompany() {
                startAmapRoute(false);
            }

            /** v1.1.5：第三个快捷入口（常用地址 / 学校）。 */
            public void onGoCustom() {
                startAmapCustomRoute();
            }

            public void onMusicToggle() {
                musicToggle();
            }

            public void onMusicPrev() {
                musicSkip(false);
            }

            public void onMusicNext() {
                musicSkip(true);
            }

            /** v2.9.11：极简页音源芯片点击 → 切换车机主音源。 */
            public void onMusicSource(int src) {
                boolean ok = hub.selectSource(src, "极简音源按钮");
                if (!ok) {
                    toast("切换音源失败：车机音源服务未就绪");
                } else {
                    toast("音源 → " + (src == io.github.ybshayu.ns.binder.SourceClient.SRC_RADIO ? "FM"
                            : src == io.github.ybshayu.ns.binder.SourceClient.SRC_USB_MUSIC ? "USB" : "蓝牙"));
                }
                refresh();
            }

            public void onSeek(float ratio) {
                DataHub.Music m = hub.now;
                if (m.durationMs > 0) {
                    long pos = (long) (ratio * m.durationMs);
                    hub.seekTo(pos);
                    refresh();
                }
            }

            public void onWeatherRefresh() {
                refreshWeather(true);
            }

            /** 极简导航卡的 X：给高德发 10010 结束导航。 */
            public void onExitNav() {
                io.github.ybshayu.ns.data.AmapControl.exitNavigation(HomeActivity.this);
                hub.logPublic("NAV", "用户点 X → 发送 10010 结束高德导航");
                hub.clearNavigation();   // 立刻收起导航态，不等 30 秒过期
                toast("已退出导航");
            }

            public void onToggle(int which, boolean on) {
                onConnToggle(which, on);
            }

            public void onPageChanged(int index) {
                prefs.setHomePage(index);
                /* v1.0.2：面板只属于卡片页；主页间切换（顶栏长按等路径）也收起 */
                if (quickPanel != null && quickPanel.isShowing()) quickPanel.dismiss();
                /* v2.3.8：Dock 显隐统一走 updateDockVisibility()。
                 * 注意这里收到的 index 是**主页序号 0/1/2**（卡片页/信息页/极简页），
                 * 不是内页索引 —— v2.3.3 曾误用 `index >= 0`，导致滑一次冒一次 Dock。 */
                updateDockVisibility();
                /* v2.2.0：极简页昼间是浅色纸底，顶栏文字要转深色。 */
                updateTopbarTheme();
                /* v1.0.2 第 6 项：设置页锁定行的副文字跟随当前主页。 */
                refreshHomeLockDesc();
                /* v1.9.29：切页不再弹 toast。立即刷新，目标页第一帧就是完整数据。 */
                updateClock();
                refresh();
            }
        });
        stage.addView(home, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* ================= 驾驶舱 2.0（homePage = 3）=================
         * 只建一份、只在自己被选中时可见（见 syncHomeViews()）。
         * 构造失败（老机型 / OOM / 资源缺失）不拖垮桌面：回落旧主页 + 写回 homePage=2 + 飞行日志。 */
        int wantHome = prefs.getHomePage();
        homePageMode = wantHome == 3 ? 3 : Math.max(0, Math.min(2, wantHome));
        if (homePageMode == 3) {
            try {
                dashHome = new DashHome(this, hub, prefs, appRepo);
                dashHome.setListener(new DashHome.Listener() {
                    public void onOpenApp(String pkg, String label) {
                        launchPkg(pkg, label);
                    }

                    public void onOpenApps() {
                        showPage(PAGE_APPS);
                    }

                    public void onOpenSettings() {
                        showPage(PAGE_SETTINGS);
                    }

                    public void onOpenNav() {
                        openApp(Apps.amap(HomeActivity.this));
                    }

                    public void onGoHome() {
                        startAmapRoute(true);
                    }

                    public void onGoCompany() {
                        startAmapRoute(false);
                    }

                    public void onGoCustom() {
                        startAmapCustomRoute();
                    }

                    public void onToggleDayNight() {
                        toggleDayNight();
                    }

                    public void onMusicPrev() {
                        musicSkip(false);
                    }

                    public void onMusicPlayPause() {
                        musicToggle();
                    }

                    public void onMusicNext() {
                        musicSkip(true);
                    }

                    /** §5.4 信源芯片：原样转发 selectSource，不乐观高亮（回读 currentSource）。 */
                    public void onMusicSource(int src) {
                        selectMediaSource(src, "驾驶舱音源芯片");
                    }

                    public void onWeatherRefresh() {
                        refreshWeather(true);
                    }

                    /** 长按天气卡 → 城市选择（浮层在 SettingsPage 内部，不复制一份，直接跳设置页）。 */
                    public void onWeatherPickCity() {
                        showPage(PAGE_SETTINGS);
                        toast("在「设置 → 天气」里选城市");
                    }

                    /** 左下角胶囊（原空调位）：点按切换无线 ADB 开关。 */
                    public void onAdbClick() {
                        toggleWirelessAdb();
                    }

                    public void onOpenQuickPanel() {
                        if (quickPanel != null) quickPanel.show(1);
                    }

                    public void onDockApp(int index) {
                        onDashDockApp(index);
                    }

                    public void onWallpaperChanged() {
                        applyWallpaper(true);
                        if (dashHome != null) dashHome.refreshWallpaperSheet();
                        if (pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
                            ((WallpaperPage) pages[PAGE_WALLPAPER]).rebuild();
                        }
                    }

                    /** 托盘「导入」→ 复用既有壁纸页 + 文件选择器（不另写选择器）。 */
                    public void onWallpaperImport() {
                        showPage(PAGE_WALLPAPER);
                        if (pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
                            ((WallpaperPage) pages[PAGE_WALLPAPER]).openPickerForDebug();
                        }
                    }

                    /** 常用应用空槽 → 复用 QuickPanel 的「更换第 N 格」选择器。 */
                    public void onPickQuickApp(int slot) {
                        if (quickPanel == null) return;
                        /* 选择器是 QuickPanel 的子 View，openPick() 本身不负责把面板变可见。 */
                        quickPanel.show(1);
                        quickPanel.openPick(slot);
                    }

                    public void onToast(String msg) {
                        toast(msg);
                    }

                    /** 壁纸页双击 → 下一张。 */
                    public void onWallpaperNext() {
                        cycleWallpaperNext();
                    }
                });
                stage.addView(dashHome, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
            } catch (Throwable t) {
                dashHome = null;
                dashFallback = true;
                homePageMode = 2;
                try {
                    prefs.setHomePage(2);   // 写回旧主页，免得每次启动都构造失败一遍
                } catch (Throwable ignored) {
                }
                try {
                    io.github.ybshayu.ns.diag.FlightLog.get(this).logSync("DASH",
                            "驾驶舱构造失败，已回落旧主页(homePage=2)：" + t);
                } catch (Throwable ignored) {
                }
            }
        }

        /* 内页 */
        buildPages();

        /* v2.2.0：顶栏加在内页之后 → 盖在内页之上；在 Dock 之前 → Dock 仍能点。
         * 这样主页（含极简页）和 5 个内页都常驻顶栏，不会再被 HomeScreen 的 GONE 带走。 */
        stage.addView(statusBar, Ui.flpm(FrameLayout.LayoutParams.MATCH_PARENT, 60,
                Gravity.TOP, 0, 0, 0, 0));

        /* Dock：加在内页之后 → 盖在内页之上，任何页面都看得见、点得到。
         * toast 在它之后添加，仍然是最上层。 */
        buildDock();

        /* v2.1.1：超速边缘红光层——盖在 Dock 之上、toast 之下，纯显示、不拦截触摸。 */
        edgeFlash = new io.github.ybshayu.ns.ui.EdgeFlashView(this);
        stage.addView(edgeFlash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* v1.0.2 第 1 项：快捷面板——卡片主页两侧上滑唤出，GONE 时不拦任何触摸；
         * 挂在 edgeFlash 之上、toast 之下，收起那次点击由它自己的 scrim 消费。 */
        quickPanel = new io.github.ybshayu.ns.ui.home.QuickPanel(this, appRepo, prefs);
        quickPanel.setListener(new io.github.ybshayu.ns.ui.home.QuickPanel.Listener() {
            public void onQuickApp(String pkg, String label) {
                launchPkg(pkg, label);
            }

            public void onQuickPick(int slot) {
                quickPanel.openPick(slot);
            }
        });
        stage.addView(quickPanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* Phase 2 决策 2：告警触发期间 EdgeFlash 须位于 QuickPanel scrim 之上，
         * 否则 0x6605070A 遮罩会压暗约 40% 红光；保持在 toast 之下。 */
        edgeFlash.bringToFront();

        /* toast */
        toast = Ui.shadowText(this, "", 15, Palette.TX, false);
        toast.setBackground(Ui.glass(13f, 0xEB080A0F, 0x28FFFFFF));
        toast.setPadding(24, 11, 24, 11);
        toast.setAlpha(0f);
        toast.setVisibility(View.GONE);
        stage.addView(toast, Ui.flpm(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 0, 0, 200));

        if (dashFallback) toast("驾驶舱界面初始化失败，已切回旧版主页");
    }

    /**
     * 常驻 Dock（v1.6.0）。
     *
     * 以前 Dock 挂在 HomeScreen 里，进内页就跟着主页一起隐藏；现在挂在 stage 上，
     * 内页也一直可见——车机上"回首页 / 切页面 / 控制音乐"这三件事任何一屏都该够得着。
     * 内页内容给 Dock 让位（见 Page 的底部内边距），不会互相压住。
     */
    private void buildDock() {
        dock = new DockBar(this);
        dock.setListener(new DockBar.Listener() {
            public void onMusicToggle() {
                musicToggle();
            }

            public void onPrev() {
                musicSkip(false);
            }

            public void onNext() {
                musicSkip(true);
            }

            public void onGoHome() {
                startAmapRoute(true);
            }

            public void onGoCompany() {
                startAmapRoute(false);
            }

            public void onGoCustom() {
                startAmapCustomRoute();
            }

            public void onSeek(float ratio) {
                DataHub.Music m = hub.now;
                if (m.durationMs > 0) {
                    hub.seekTo((long) (ratio * m.durationMs));
                    refresh();
                }
            }

            public void onToggleLyrics() {
                toggleDockLyricExpansion();
            }
        });
        stage.addView(dock, Ui.flpm(FrameLayout.LayoutParams.MATCH_PARENT, DOCK_HEIGHT,
                Gravity.BOTTOM, DOCK_MARGIN, 0, DOCK_MARGIN, DOCK_BOTTOM));
        buildDockLyricExpansion();
    }

    private void buildPages() {
        pageHost = new Page.Host() {
            public void onBack() {
                showPage(-1);
            }

            public void toast(String msg) {
                HomeActivity.this.toast(msg);
            }

            public android.view.ViewGroup overlayHost() {
                return stage;
            }
        };
        /* P1-8：四个内页不再在冷启动时全部构造（AppsPage/SettingsPage/WallpaperPage 都很重），
         * 改为首次打开时由 ensurePage() 按需创建。 */
    }

    /**
     * P1-8：按需构造内页，插到顶栏之下（保持原 z 序），首次切到该页才付构造成本。
     */
    private Page ensurePage(int index) {
        if (index < 0 || index >= PAGE_COUNT) return null;
        if (pages[index] != null) return pages[index];
        Page p = null;
        switch (index) {
            case PAGE_APPS: {
                final AppsPage ap = new AppsPage(this, appRepo, prefs);
                ap.setListener(new AppsPage.Listener() {
                    public void onApp(String pkg, String label) {
                        launchPkg(pkg, label);
                    }

                    public void onFavChanged() {
                        home.refreshApps();
                    }
                });
                p = ap;
                break;
            }
            case PAGE_WALLPAPER: {
                final WallpaperPage wp = new WallpaperPage(this);
                wp.bind(prefs);
                wp.setListener(new WallpaperPage.Listener() {
                    public void onWallpaperChanged() {
                        applyWallpaper(true);
                    }

                    public void onModeChanged(int mode) {
                        applyWallpaper(true);
                    }

                    public void toast(String msg) {
                        HomeActivity.this.toast(msg);
                    }
                });
                p = wp;
                break;
            }
            case PAGE_SCENARIO: {
                final ScenarioPage sp = new ScenarioPage(this);
                sp.bind(prefs);
                p = sp;
                break;
            }
            case PAGE_SETTINGS: {
                final SettingsPage stp = new SettingsPage(this);
                stp.bind(prefs);
                /* v1.0.2 第 6 项：锁定行副文字首次填充（构造期 home 尚未建好，只能延后）。 */
                stp.post(new Runnable() {
                    public void run() {
                        refreshHomeLockDesc();
                    }
                });
                stp.setListener(new SettingsPage.Listener() {
                    public void onColorsChanged() {
                        applyColors();
                        /* 驾驶舱 2.0 的强调色 / 文字色也来自 Palette（DashTokens 代理）。 */
                        if (dashHome != null) dashHome.refreshTheme();
                    }

                    /** v2.4.4：两个「显示导航信息」开关，改完立刻生效。 */
                    public void onNavInfoChanged() {
                        if (home != null) home.applyNavInfoSwitches();
                        refresh();
                    }

                    public void onNaviVoiceVolumeChanged(boolean enabled) {
                        if (hub != null) hub.setNaviVoiceVolumeEnabled(enabled);
                    }

                    /** v1.0.2 第 6 项：主页锁定开关变化即刻生效。 */
                    public void onHomeLockChanged() {
                        home.refreshHomeLock();
                        refreshHomeLockDesc();
                    }

                    /** v2.9.9：极简页毛玻璃开关，立即重画三张卡。 */
                    public void onMinimGlassChanged() {
                        if (home != null) home.refreshMinimGlass();
                    }

                    /** v1.1.1：车辆模型切换，立即换掉极简导航卡的车模图片。 */
                    public void onCarModelChanged() {
                        if (home != null) home.refreshMinimCarModel();
                        /* 驾驶舱 2.0：车模有缓存（LruCache），换图后要强制重新 load。 */
                        if (dashHome != null) dashHome.refreshCarModel();
                    }

                    /** v1.1.5：常用地址名称变了，刷新 Dock 与极简导航卡的第三个快捷按钮。 */
                    public void onCustomAddrChanged() {
                        if (home != null) home.refreshCustomLabel();
                        if (dock != null && prefs != null) dock.setCustomLabel(prefs.getCustomAddrName());
                        /* 驾驶舱 2.0 三目的地的「学校」名称 / 说明 / 空态文案跟着改。 */
                        if (dashHome != null) dashHome.refreshDestinations();
                    }

                    /** v2.0.1：无线 ADB 开关变了，驾驶舱左下角 IP 胶囊立即刷新。 */
                    public void onAdbChanged() {
                        if (dashHome != null) dashHome.requestRefresh();
                    }

                    /** USB 歌词：打开全屏歌词浮层（手动选歌词 / 调偏移）。 */
                    public void onOpenUsbLyrics() {
                        showLyricOverlay();
                    }

                    public void onOpenPage(int which) {
                        switch (which) {
                            /* v2.5.7：case 0（方向盘按键页）随方控一起删除。 */
                            case 1:
                                showPage(PAGE_SCENARIO);
                                break;
                            case 2:
                                showPage(PAGE_WALLPAPER);
                                break;
                            default:
                                toast("NiSA桌面 · " + LauncherApp.versionName(HomeActivity.this));
                                break;
                        }
                    }

                    public void onWeatherCity(int adcode, String name) {
                        if (hub.weather() == null) return;
                        hub.weather().setManualCity(adcode, name);
                        toast(adcode == 0 ? "天气城市：自动定位" : "天气城市：" + name);
                    }

                    public void onWeatherRefresh() {
                        refreshWeather(true);
                    }

                    public void toast(String msg) {
                        HomeActivity.this.toast(msg);
                    }
                });
                p = stp;
                break;
            }
            default:
                break;
        }
        if (p == null) return null;
        p.setHost(pageHost);
        p.setVisibility(View.GONE);
        if (stage != null) {
            int at = statusBar != null ? stage.indexOfChild(statusBar) : -1;
            if (at < 0) at = stage.getChildCount();
            stage.addView(p, at, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        pages[index] = p;
        /* 惰性创建的内页内文字用默认色构造；若用户配置过自定义内页文字色，这里补刷一次
         * （启动时原本由 applyColors() 统一刷，新页晚于它创建）。 */
        int pageTxt = Palette.pageTxt();
        if (pageTxt != Palette.TX) Ui.retintText(p, Palette.TX, pageTxt);
        Ui.retintCards(p, Palette.card(), Palette.cardBd());
        if (toast != null) toast.bringToFront();
        return p;
    }

    /**
     * v2.3.8：Dock 显隐的**唯一判定处**（之前散落两处，导致连着两次改错）。
     *
     * <p>用户 2026-11-07 明确的口径：
     * <ul>
     *   <li><b>5 个内页</b>（current ≥ 0）：要 Dock</li>
     *   <li><b>信息页</b>（pageIndex = 1）：v2.9.19 起<b>不要</b> Dock ——
     *       第二屏改成整屏巡航信息板，右下自带音乐卡，再挂一条 Dock 会压住卡片</li>
     *   <li><b>卡片主页</b>（pageIndex = 0）：不要 —— 音乐信息已经做成音乐卡</li>
     *   <li><b>极简页</b>（pageIndex = 2）：不要 —— 三张竖卡铺满整屏</li>
     * </ul>
     * 注意两个 index 语义不同：`current` 是**内页**索引（-1 = 在某个主页），
     * `home.pageIndex()` 是**主页**序号（0/1/2）。别再混用。
     */
    private void updateDockVisibility() {
        if (dock == null) return;
        boolean onInnerPage = current >= 0;
        /* 驾驶舱 2.0 主页自带浮动 Dock（DashDock）：旧 DockBar 在旧主页/它上面都不该出现。
         * 内页（应用/壁纸/场景/设置）仍沿用旧 DockBar，保持既有行为。 */
        boolean dashboard = current < 0 && isDashHome();
        dock.setVisibility(onInnerPage && !dashboard ? View.VISIBLE : View.GONE);
        if (!onInnerPage) collapseDockLyricExpansion(false);
    }

    /** 驾驶舱 2.0 是否已建好且为当前主页形态（不等于「正在显示」——内页遮挡时仍是它）。 */
    private boolean isDashHome() {
        return dashHome != null && homePageMode == 3;
    }

    /**
     * 两套主页实现（旧 {@link HomeScreen} / 新 {@link DashHome}）的可见性唯一出口。
     *
     * <p>只有一套可见，且内页（current ≥ 0）时两套都隐藏。
     */
    private void syncHomeViews() {
        boolean dash = current < 0 && isDashHome();
        if (dashHome != null) {
            dashHome.setVisibility(dash ? View.VISIBLE : View.GONE);
            /* 被内页盖住期间不刷新（见 DashHome.requestRefresh 的可见性门），回桌面补一拍。 */
            if (dash) dashHome.requestRefresh();
        }
        if (home != null) {
            home.setVisibility(dash ? View.GONE
                    : (current < 0 ? View.VISIBLE : View.GONE));
        }
    }

    /**
     * 主页形态切换的统一入口：0/1/2 = 旧版卡片 / 信息 / 极简，3 = 驾驶舱 2.0。
     *
     * <p>不论哪条路径（轮播演示 {@code TrafficReplay.onHomePage}、{@code --ei page N}、
     * 以及将来设置页的入口）都走这里，避免每个调用点各写一遍可见性/顶栏/Dock。
     */
    private void switchHomePage(int page) {
        if (page == 3) {
            if (dashHome == null) {
                /* 构造失败的机器上不回退到"看不见的主页"：保持现状并明确提示。 */
                toast("驾驶舱界面不可用，已保持当前主页");
                return;
            }
            homePageMode = 3;
            prefs.setHomePage(3);
        } else {
            homePageMode = Math.max(0, Math.min(2, page));
            prefs.setHomePage(homePageMode);
            if (home != null) home.setPage(homePageMode, true);
        }
        if (current < 0) {
            syncHomeViews();
            updateDockVisibility();
            updateTopbarTheme();
            refreshHomeLockDesc();
            refresh();
        }
    }

    /**
     * 信源芯片切换（极简页与驾驶舱共用）：原样转发 {@code selectSource}，
     * 结果以 {@code currentSource()} 回读为准，不做乐观高亮。
     */
    private void selectMediaSource(int src, String from) {
        if (hub == null) return;
        boolean ok = hub.selectSource(src, from);
        if (!ok) {
            toast("切换音源失败：车机音源服务未就绪");
        } else {
            toast("音源 → " + (src == io.github.ybshayu.ns.binder.SourceClient.SRC_RADIO ? "FM"
                    : src == io.github.ybshayu.ns.binder.SourceClient.SRC_USB_MUSIC ? "USB" : "蓝牙"));
        }
        refresh();
    }

    /**
     * 驾驶舱 Dock 中段 5 个应用按钮（§5.7）：电话 / 音乐 / 导航 / 收音机 / 全部应用。
     *
     * <p>全部走既有入口（{@link #launchPkg} / {@link #openApp} / {@link #showPage}），
     * 不新增跳转路径；包名取自 {@code data/Apps.ALL} 的规范表。
     */
    private void onDashDockApp(int index) {
        switch (index) {
            case 0: {   // 电话
                try {
                    Intent dial = new Intent(Intent.ACTION_DIAL);
                    dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(dial);
                } catch (Throwable t) {
                    toast("未找到电话应用");
                }
                break;
            }
            case 1:     // 音乐
                launchPkg("cn.kuwo.kwmusiccar", "酷我音乐");
                break;
            case 2:     // 导航
                openApp(Apps.amap(this));
                break;
            case 3:     // 收音机
                launchPkg("com.hsae.d531mc.radio", "收音机");
                break;
            case 4:     // 全部应用
            default:
                showPage(PAGE_APPS);
                break;
        }
    }

    /**
     * 壁纸页双击 → 下一张（§9.6）。
     *
     * <p>壁纸库没有独立的"下一张"接口，这里按「自定义图 → 退回预设；已是预设 → 预设里下一档」
     * 的顺序走 Prefs 的既有读写入口（不自己维护索引，索引就是 Prefs 里那一格）。
     */
    private void cycleWallpaperNext() {
        boolean night = effectiveNight();
        int[] list = night ? WallpaperView.NIGHT_PRESETS : WallpaperView.DAY_PRESETS;
        if (list == null || list.length == 0) return;
        String cur = prefs.getWallpaperImage(night);
        if (cur != null && cur.length() > 0) {
            prefs.clearWallpaperImage(night);   // 自定义图 → 回到当前预设
        } else {
            int preset = prefs.getWallpaperPreset(night);
            int idx = 0;
            for (int i = 0; i < list.length; i++) {
                if (list[i] == preset) {
                    idx = i;
                    break;
                }
            }
            prefs.setWallpaperPreset(night, list[(idx + 1) % list.length]);
        }
        /* 动态壁纸是第三种状态：换静态图前先把视频停掉，否则下一次 applyWallpaper 还是会走视频。 */
        String video = prefs.getWallpaperVideo(night);
        if (video != null && video.length() > 0) prefs.setWallpaperVideo(night, "");
        applyWallpaper(true);
        if (dashHome != null) dashHome.refreshWallpaperSheet();
        toast("已切换壁纸");
    }

    /**
     * 对齐「设置页刚改过的主页形态」：设置页把 {@code prefs.setHomePage(0..3)} 写完，
     * 回到桌面立刻生效（无需重启）。本进程启动时是按旧主页起的（dashHome 没建过）→
     * 只能提示下次启动生效（驾驶舱整棵视图树不在内存里，不现搭）。
     */
    private void syncHomePageFromPrefs() {
        if (prefs == null) return;
        int want = prefs.getHomePage();
        if (want == homePageMode) return;
        if (want == 3 && dashHome == null) {
            homePageMode = 3;   // 记下目标值，避免每次回桌面都重复提示
            toast("已选择驾驶舱主页，重启桌面后生效");
            return;
        }
        homePageMode = want == 3 ? 3 : Math.max(0, Math.min(2, want));
        if (homePageMode != 3 && home != null) home.setPage(homePageMode, false);
        if (current < 0) {
            syncHomeViews();
            updateDockVisibility();
            updateTopbarTheme();
        }
    }

    private void showPage(int index) {
        if (index < 0) syncHomePageFromPrefs();   // 设置页刚改过主页 → 回桌面立刻生效
        current = index;
        hub.logPublic("NAV_UI", index < 0 ? "显示主页" : "主页被内页遮挡，内页=" + index);
        /* 快捷面板只属于首页：进内页/回首页都收起，scrim 不残留挡触摸 */
        if (quickPanel != null && quickPanel.isShowing()) quickPanel.dismiss();
        /* P1-8：内页惰性构造，首次打开才创建。 */
        if (index >= 0) ensurePage(index);
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        syncHomeViews();
        /* P1-9：内页自带整屏 scrim，壁纸层无需再参与绘制；用 INVISIBLE 保留布局尺寸
         * （极简页毛玻璃抓图依赖 WallpaperView 有效宽高，不能 GONE）。 */
        if (wallpaper != null) {
            wallpaper.setVisibility(index < 0 ? View.VISIBLE : View.INVISIBLE);
        }
        if (index < 0 && home != null) home.refreshHomeLock();
        updateWallpaperPlayback();
        updateDockVisibility();
        /* v2.2.0：顶栏页面高亮 + 极简页浅底适配。 */
        updateTopbarTheme();
        // 离开应用页时收起卸载浮层，防误长按跨页残留
        if (index != PAGE_APPS && pages[PAGE_APPS] instanceof AppsPage) {
            ((AppsPage) pages[PAGE_APPS]).dismissUninstallOverlay();
            /* P3-16：编辑态与「已隐藏」浮层同样要收，否则切回来还停在编辑模式。 */
            ((AppsPage) pages[PAGE_APPS]).exitArrange();
        }
        // 壁纸页的删除确认 / 文件选择器同理
        if (index != PAGE_WALLPAPER && pages[PAGE_WALLPAPER] instanceof WallpaperPage) {
            ((WallpaperPage) pages[PAGE_WALLPAPER]).dismissOverlays();
        }
        // 设置页的城市选择 / 网络诊断浮层
        if (index != PAGE_SETTINGS && pages[PAGE_SETTINGS] instanceof SettingsPage) {
            ((SettingsPage) pages[PAGE_SETTINGS]).dismissOverlays();
        }
        if (index >= 0 && toast != null) toast.bringToFront();
        refresh();
    }

    /**
     * v2.2.0：顶栏跟随当前页面刷三件事。
     * 1) 当前页高亮（内页索引 / 主页 -1）；
     * 2) 极简页昼间是浅色纸底 → 文字转深色，否则白字看不见；
     * 3) 昼夜图标跟随 ThemeState（车灯自动切换也会走到这里）。
     */
    /**
     * v2.5.0：判断壁纸**顶部带**（顶栏所在的那一条）够不够亮，亮则文字切深色。
     *
     * <p>用 WCAG 相对亮度而不是 (R+G+B)/3：三元平均对蓝天、绿植这类偏色画面判断偏差极大
     * （业界实测两份判据在 240 张样图上只有一半结论相同）。取 **P90** 而不是平均值 ——
     * 文字可能正好压在最亮的一小块上，平均值会被大片暗区拉低。
     *
     * <p>阈值 0.32：白字在亮度 0.32 的背景上对比度只有 1.05/0.37 ≈ 2.8:1，
     * 低于 WCAG 正常文字 4.5:1 的要求；而深色字（L≈0.02）在同样背景上是 5.0:1，够用。
     */
    /**
     * 采样壁纸**顶部带**（设计坐标 y 0~72，正好是顶栏那一条）的 P95 亮度。
     *
     * <p>为什么不取全屏、也不取平均：
     * <ul>
     *   <li>只有顶栏与导航区是直接压在壁纸上的，卡片区都有玻璃底</li>
     *   <li>顶栏只占 y 0~60，混入下面的内容会把亮区稀释</li>
     *   <li>取 P95 而不是均值 —— 文字可能正压在最亮的一小块上，均值会被大片暗区拉低</li>
     * </ul>
     *
     * @return 0~255 的 sRGB 亮度（**未**叠加 22% 全局压暗）
     */
    private double topBandV(Bitmap bmp) {
        if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return 0;
        int w = bmp.getWidth(), h = bmp.getHeight();
        int bandH = Math.max(1, (int) (h * 72f / 720f));
        int stepX = Math.max(1, w / 64), stepY = Math.max(1, bandH / 8);
        double[] vals = new double[800];
        int n = 0;
        for (int y = 0; y < bandH && n < vals.length; y += stepY) {
            for (int x = 0; x < w && n < vals.length; x += stepX) {
                int c = bmp.getPixel(x, y);
                /* 直接用 sRGB 加权亮度：Android 的 alpha 混合就是在 sRGB 空间做的，
                 * 用这里算出的值去推"压暗后还剩多少"和实际合成结果一致。 */
                vals[n++] = 0.2126 * ((c >> 16) & 0xFF)
                        + 0.7152 * ((c >> 8) & 0xFF)
                        + 0.0722 * (c & 0xFF);
            }
        }
        if (n == 0) return 0;
        java.util.Arrays.sort(vals, 0, n);
        int idx = (int) (n * 0.95);
        if (idx >= n) idx = n - 1;
        return vals[idx];
    }

    /**
     * 预设渐变的顶部亮度（0~255，已含各预设自己的 drawScrim）。
     *
     * <p>预设是程序画的、颜色是常量，不用采样位图。五个预设的顶部都远低于 118，
     * 所以走预设时顶栏一定不补黑、一定是白字 —— 这也是原型里"玻璃压在深色渐变上"的观感。
     */
    private double presetTopV() {
        int top;
        switch (wallpaper.preset()) {
            case WallpaperView.DAY_CLEAR:  top = 0x1B4F8A; break;
            case WallpaperView.DAY_DAWN:   top = 0x2B2B3D; break;
            case WallpaperView.NIGHT_DEEP: top = 0x05070F; break;
            case WallpaperView.NIGHT_PURPLE: top = 0x0A0A18; break;
            case WallpaperView.DAY_SUNSET:
            default:                       top = 0x0A1440; break;
        }
        double v = 0.2126 * ((top >> 16) & 0xFF)
                + 0.7152 * ((top >> 8) & 0xFF)
                + 0.0722 * (top & 0xFF);
        return v * 0.90;   // 各预设顶部自己还有 10~18% 的 drawScrim
    }

    /**
     * v2.7.4：按"屏幕上真实看到的背景亮度"决定顶栏补黑多少、导航区大字用什么颜色。
     *
     * <p>这里是上一版最大的错：采样用的是原始位图，而 {@code WallpaperView.drawCustom()}
     * 会给自定义壁纸全局压 22% 黑 —— 于是浅灰壁纸被判成"亮"，配了深色字，
     * 实际背景却已经是 L≈0.09（深色），深字对比度只有 2.15:1，糊成一团。
     * 现在先乘 0.78 还原成屏幕上的亮度再判断。
     *
     * <p>顶栏不再"猜"字色：**永远白字**，背景不够就补一层黑渐变把它压到 118 以下。
     * 这样任何壁纸都成立，也不用再给白字配阴影（阴影才是"发虚"的来源）。
     */
    private void applyTopLuma(double rawV) {
        topLum = rawV;
        if (wallpaper == null) return;      // buildUi 之前还可能没有壁纸层
        if (wallpaper.isDynamic()) {
            wallpaper.setTopScrim(0.58f);
            topBright = false;
            return;
        }
        boolean custom = wallpaper.isCustom();
        /* 屏幕上真实看到的亮度：自定义图已经叠过 22% 黑；预设渐变是程序画的，
         * 顶部颜色是常量，直接查表（全部远低于 118，不需要补黑）。 */
        double seen = custom ? rawV * CUSTOM_SCRIM : presetTopV();

        /* 顶栏：白字，背景不足就补黑 */
        double a = 0;
        if (seen > SCRIM_TARGET_V) a = 1.0 - SCRIM_TARGET_V / seen;
        if (a > SCRIM_MAX) a = SCRIM_MAX;
        if (a < 0.02) a = 0;
        if (wallpaper != null) wallpaper.setTopScrim((float) a);

        /* 导航区大字：白字 / 深字在 128 处对比度相等，按它分流 */
        topBright = seen > DARK_TEXT_V;

        android.util.Log.d("TOPLUMA", "raw=" + String.format(java.util.Locale.US, "%.0f", rawV)
                + " seen=" + String.format(java.util.Locale.US, "%.0f", seen)
                + " scrim=" + String.format(java.util.Locale.US, "%.2f", a)
                + " navDark=" + topBright);
    }

    /**
     * v2.6.0：导航中压暗壁纸（设置页「导航时压暗壁纸」开关）。
     *
     * <p>定位要说清楚：这层**不是**用来保证可读性的（那是 applyTopLuma 的活），
     * 只是导航时把背景压暗、减少干扰。所以是平铺 30% 黑而不是渐变。
     * 层级在 stage 里紧跟壁纸之后，内页/顶栏/Dock 全在它上面，天然不受影响。
     */
    private void applyNavDim() {
        if (navDimLayer == null) return;
        boolean want = hub != null && hub.navigating() && prefs != null && prefs.getNavDim();
        if (want == navDimShown) return;
        navDimShown = want;
        navDimLayer.animate().cancel();
        if (want) {
            navDimLayer.setVisibility(View.VISIBLE);
            navDimLayer.setAlpha(0f);
            navDimLayer.animate().alpha(1f).setDuration(280).start();
        } else {
            navDimLayer.animate().alpha(0f).setDuration(280)
                    .withEndAction(new Runnable() {
                        public void run() {
                            if (!navDimShown) navDimLayer.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }

    /**
     * v1.0.2 第 3 项：按**导航文字所在区域**（设计坐标 x 347~1254、y 68~204 的导航条带）
     * 采样壁纸亮度，决定主/副导航文字用浅色还是深色。
     *
     * <p>与顶栏采样的差别：顶栏只看最上面 72px；导航大字压在 y 68~204 的中部条带上，
     * 明暗混杂壁纸经常"上暗下亮"，用顶栏结果判导航字会判反。缓存进 navBandLum，
     * 只在壁纸变化（applyWallpaper）时重算一次——滚动/布局不触发重复运算。
     *
     * @return true = 条带偏亮，导航文字应用深色
     */
    private boolean navBandBright(Bitmap bmp) {
        if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return false;
        int w = bmp.getWidth(), h = bmp.getHeight();
        /* 设计坐标 1280×720 → 位图比例。导航条带与第二行车道/电子眼都在上半屏，
         * 用同一份结果（规范：主副导航文字一起判）。 */
        int x0 = (int) (w * 347f / 1280f), x1 = (int) (w * 1254f / 1280f);
        int y0 = (int) (h * 68f / 720f), y1 = (int) (h * 220f / 720f);
        int stepX = Math.max(1, (x1 - x0) / 48), stepY = Math.max(1, (y1 - y0) / 12);
        double[] vals = new double[600];
        int n = 0;
        for (int y = y0; y < y1 && n < vals.length; y += stepY) {
            for (int x = x0; x < x1 && n < vals.length; x += stepX) {
                int c = bmp.getPixel(x, y);
                vals[n++] = 0.2126 * ((c >> 16) & 0xFF)
                        + 0.7152 * ((c >> 8) & 0xFF)
                        + 0.0722 * (c & 0xFF);
            }
        }
        if (n == 0) return false;
        /* P95：文字可能正好压在条带最亮的一小块上，均值会被大片暗区拉低。 */
        java.util.Arrays.sort(vals, 0, n);
        double p95 = vals[Math.min(n - 1, (int) (n * 0.95))];
        double seen = wallpaper.isCustom() ? p95 * CUSTOM_SCRIM : p95;
        return seen > DARK_TEXT_V;
    }

    private void updateTopbarTheme() {
        if (statusBar == null) return;
        statusBar.setActive(current);
        boolean minim = current < 0 && home != null && home.pageIndex() == 2;
        /* v2.2.1：极简页回退 v2.1.9 —— 这一页不挂顶栏，三张竖卡铺满整屏。
         * 其余 2 个主页 + 5 个内页顶栏照常驻。
         * 驾驶舱 2.0 自带 DashTopBar → 旧顶栏同样让位（否则两条顶栏叠在 y=14 那一行）。 */
        boolean dash = current < 0 && isDashHome();
        statusBar.setVisibility((minim || dash) ? View.GONE : View.VISIBLE);
        /* v2.2.3：顶栏昼夜图标必须和**壁纸同一判据**（effectiveNight 含时段兜底）。
         * 原来读 ThemeState.isNight()——它只认车灯/手动，车里没接诊断线时恒为 false，
         * 于是壁纸已经是星空、图标还挂着太阳，两套判据打架。 */
        boolean night = effectiveNight();
        /* v2.7.4 + v1.0.13：极简页（浅纸底）与白天巡航第二屏（浅色天光渐变，
         * 自家绘制、不经过 WallpaperView 顶部补黑）必须用深色字；其余情况顶栏恒白字，
         * 背景不够亮由 WallpaperView 的顶部补黑保证，不再按亮度猜字色。 */
        boolean cruiseDay = current < 0 && home != null && home.pageIndex() == 1 && !night;
        statusBar.setLightMode((minim || cruiseDay) && !night);
        statusBar.setNight(night);
        /* v1.0.2 第 3 项：导航区大字改按**导航条带**自身的亮度分流（缓存值）。
         * 原来复用顶栏采样——明暗混杂壁纸上"上暗下亮"时会判反。 */
        if (home != null) home.setNavTextLight(navBandLum);
    }

    /* ================= 数据刷新 ================= */

    /**
     * v1.9.29：合并刷新请求。
     *
     * <p>导航中 10001/10019/60073/13011 合计约 10 条/秒，每个回调都直接 refresh()
     * 会把主线程占满。这里 80ms 内只保留一次，且用 postDelayed 让同一批广播先到齐。
     */
    private void requestRefresh() {
        if (refreshPending) return;
        refreshPending = true;
        main.postDelayed(refreshTask, 80);
    }

    /**
     * 回家/公司。<b>v2.1.3：按用户要求改为“点一下就拉起高德车机版，
     * 并在高德里自动开始回家/公司导航”。</b>
     *
     * <p>流程：openApp 拉起高德 → 900ms 后发 10045→10040（AmapControl，
     * 已不含 10031）。先拉起再发的原因：高德的协议接收器是运行时动态注册的，
     * 高德进程冷启动头一秒广播会丢；先拉起最稳。
     *
     * <p>不再发 10031（GoBackground）、不再自动回桌面——用户要留在高德里看导航。
     * 保留 1.5 秒防抖（2026-10-25 实车出现过 216ms 双击）与 25 秒失败提示。
     */
    private void startAmapRoute(final boolean home) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRoutePressMs < 1500) return;
        lastRoutePressMs = now;
        final int token = ++routeToken;
        final long before = hub.guide.updatedMs;
        toast(home ? "正在导航回家" : "正在导航去公司");
        hub.logPublic("NAV", (home ? "回家" : "公司")
                + " → 拉起高德车机版 + 900ms 后发 10045/10040");
        openApp(io.github.ybshayu.ns.data.Apps.amap(this));
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                if (home) io.github.ybshayu.ns.data.AmapControl.startHomeNavigation(HomeActivity.this);
                else io.github.ybshayu.ns.data.AmapControl.startCompanyNavigation(HomeActivity.this);
            }
        }, 900);
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                DataHub.Guide g = hub.guide;
                /* 巡航时 routeRemainDis 恒为 -1；导航中有正数。只看这一项即可，
                 * icon 在直行段可能是 0，不能拿来判失败。 */
                boolean started = g.updatedMs > before && g.routeRemainDis > 0;
                if (!started) toast("未发起导航：请确认高德已设置家/公司地址");
            }
        }, 25000);
    }

    /**
     * v1.1.5：第三个快捷入口（常用地址 / 学校）。
     *
     * <p>流程与 {@link #startAmapRoute} 一致（先拉起高德、900ms 后发指令、1.5 秒防抖、25 秒失败提示），
     * 区别是走 KEY_TYPE 10007 直接带经纬度与名称发终点导航，不再依赖高德里保存的家/公司地址。
     */
    private void startAmapCustomRoute() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRoutePressMs < 1500) return;
        if (prefs == null || !prefs.hasCustomAddrGeo()) {
            toast("未设置「" + (prefs == null ? "学校" : prefs.getCustomAddrName())
                    + "」坐标：请到 设置 → 常用地址 解析地址或填写经纬度");
            return;
        }
        lastRoutePressMs = now;
        final int token = ++routeToken;
        final long before = hub.guide.updatedMs;
        final String name = prefs.getCustomAddrName();
        final double lat = prefs.getCustomAddrLat();
        final double lon = prefs.getCustomAddrLon();
        toast("正在导航去" + name);
        hub.logPublic("NAV", name + "（常用地址）→ 拉起高德车机版 + 900ms 后发 10007 ("
                + lat + "," + lon + ")");
        openApp(io.github.ybshayu.ns.data.Apps.amap(this));
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                io.github.ybshayu.ns.data.AmapControl.startCustomNavigation(
                        HomeActivity.this, name, lat, lon);
            }
        }, 900);
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                DataHub.Guide g = hub.guide;
                boolean started = g.updatedMs > before && g.routeRemainDis > 0;
                if (!started) toast("未发起导航：请检查「" + name + "」的坐标是否正确");
            }
        }, 25000);
    }

    /**
     * 把桌面任务拉回前台（API 19 可用）。先试 ActivityManager.moveTaskToFront，
     * 失败再 startActivity；两者都是幂等的，桌面已在前台时不会多开实例。
     *
     * <p>v2.1.5：用户刚主动跳去别的应用（点回家/公司、点应用图标）时不抢——
     * 开机窗口内的 8/20/35 秒复位只用来对付车机自带高德的开机自启，
     * 不能把用户自己打开的导航顶掉（v2.1.3 明确要求「人留在高德里看导航」）。
     */
    private void bringToFront() {
        /* v2.9.13 修复：lastUserJumpMs 初始为 0，原写法在开机后 90 秒内
         * （elapsedRealtime()-0 < 90000）恒为 true，8/20/35s 的复位全部被吞掉，
         * 导致开机被车机系统桌面盖住后不会自动回桌面，必须手按 Home。 */
        if (lastUserJumpMs > 0
                && SystemClock.elapsedRealtime() - lastUserJumpMs < 90000) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            if (am != null) am.moveTaskToFront(getTaskId(), 0);
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(this, HomeActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void refresh() {
        if (home == null) return;
        long t0 = SystemClock.elapsedRealtime();
        /* 驾驶舱 2.0 在屏时旧 HomeScreen 是 GONE：它是纯显示层、不持有任何需要累积的状态，
         * 所以不往看不见的视图上刷（导航中每秒十来次合并刷新，白刷浪费主线程）。
         * 切回旧主页时 switchHomePage() 末尾会补一次完整 refresh()。 */
        if (!(current < 0 && isDashHome())) {
            home.updateNav(hub);
            home.updateCar(hub);
            home.updateWeather(hub);
            home.updateCapsule(hub);
            home.updateLocation(hub);   // v2.0.0：顶栏 km/h 后的定位城市
            home.updateMusic(hub);   // 极简音乐卡（v1.9.0）
        }
        updateDock();
        applyNavDim();

        if (pages[PAGE_SETTINGS] != null && pages[PAGE_SETTINGS].getVisibility() == View.VISIBLE) {
            SettingsPage sp = (SettingsPage) pages[PAGE_SETTINGS];
            sp.setWeatherState(weatherStateText());
            /* Phase 2 决策 1：导航/巡航中置灰并锁定「信息页显示驾驶信息」开关。 */
            sp.setNavActive(hub.navigating() || hub.cruising());
        }
        updateSettingsLyricState();
        updateLyricOverlay();

        /* v1.9.29 性能观测：60 秒一条，只有飞行日志开启时才落盘。 */
        long dt = SystemClock.elapsedRealtime() - t0;
        perfCount++;
        perfSum += dt;
        if (dt > perfMax) perfMax = dt;
        long now = SystemClock.elapsedRealtime();
        if (perfLastLog == 0) perfLastLog = now;
        if (now - perfLastLog >= 60000) {
            hub.logPublic("PERF", "refresh " + perfCount + " 次 · 平均 "
                    + (perfCount > 0 ? perfSum / perfCount : 0) + "ms · 最大 " + perfMax + "ms");
            perfLastLog = now;
            perfCount = 0;
            perfSum = 0;
            perfMax = 0;
        }
    }

    /** 设置页天气行的副标题：城市 + 数据状态。 */
    private String weatherStateText() {
        DataHub.Weather w = hub.weather;
        String city = w.usable() ? w.city : "";
        String head = prefs.getWeatherManualAdcode() > 0
                ? "手动 · " + prefs.getWeatherManualName()
                : (city.length() > 0 ? (w.cached ? "上次定位 · " : "自动定位 · ") + city : "自动定位");
        if (w.failMsg != null && w.failMsg.length() > 0) {
            return head + (w.usable() ? " · " + w.temp + "° " + w.text : "") + " · " + w.failMsg;
        }
        if (w.usable()) {
            String t = w.reportTime != null && w.reportTime.length() >= 16
                    ? w.reportTime.substring(11, 16) : "";
            return head + " · " + w.temp + "° " + w.text + (t.length() > 0 ? " · " + t + " 更新" : "");
        }
        if (w.loading) return head + " · 获取中…";
        return head + " · 暂无数据（点开可手动选城市）";
    }

    /** 播放/暂停统一入口：发指令、立即刷新，未接音源时给明确反馈。 */
    private void musicToggle() {
        boolean ok = hub.musicPlayPause();
        if (!ok) toast("当前音源未连接，无法播放");
        refresh();
    }

    /** 上一首/下一首统一入口：发指令、立即刷新，未接音源时给明确反馈。 */
    private void musicSkip(boolean next) {
        boolean ok = next ? hub.musicNext() : hub.musicPrev();
        if (!ok) toast("当前音源未连接，无法切歌");
        refresh();
    }

    /** Dock 的音乐区（原来在 HomeScreen 里，Dock 搬到 Activity 后跟着搬）。 */
    private void updateDock() {
        if (dock == null) return;
        DataHub.Music m = hub.now;
        // 歌手后面拼专辑名（本车 A2DP 会推 album 字段）。
        // 两者各自可能为空，用 " · " 拼接时要跳过空项，否则会出现「· 清流」这种前导分隔符。
        StringBuilder ab = new StringBuilder();
        if (m.artist != null && m.artist.length() > 0) ab.append(m.artist);
        if (m.album != null && m.album.length() > 0) {
            if (ab.length() > 0) ab.append(" · ");
            ab.append(m.album);
        }
        dock.setMusic(m.title, ab.toString(), m.playing);
        refreshDockLyricDisplay(m);
        /* v2.8.0：FM 没有进度概念 → 传 -1 让 Dock 把进度条整条隐藏。
         * USB 有回调推的真实进度；蓝牙继续用估算（progressSec 内部区分）。 */
        if (m.source == 1) {
            dock.setProgress(-1f);
        } else {
            int dur = (int) (m.durationMs / 1000L);
            int pos = m.progressSec();
            dock.setProgress(dur > 0 ? Math.min(1f, pos / (float) dur) : 0f);
        }
        dock.setMusicConnected(m.hasData() || hub.isBtMusicConnected());
    }

    /** 手动刷天气（出行卡点提示 / 设置页按钮）。 */
    private void refreshWeather(boolean toastResult) {
        if (hub.weather() == null) return;
        hub.weather().refreshNow(toastResult ? new io.github.ybshayu.ns.data.WeatherProvider.Done() {
            public void onDone(boolean ok, String msg) {
                refresh();
                toast(msg);
            }
        } : null);
    }

    private void updateClock() {
        long wallMs = System.currentTimeMillis();
        if (hub.weather() != null) hub.weather().onClockTick(wallMs);
        displayClock(hub.clock.displayTime(wallMs, SystemClock.elapsedRealtime()));
    }

    private void displayClock(long timeMs) {
        String hhmm = "--:--";
        if (timeMs == 0L) {
            home.updateClock(hhmm, "正在校时", "");
        } else {
            clockCal.setTimeInMillis(timeMs);
            hhmm = pad(clockCal.get(Calendar.HOUR_OF_DAY)) + ":" + pad(clockCal.get(Calendar.MINUTE));
            home.updateClock(hhmm, dateOnlyOf(clockCal), weekOf(clockCal));
        }
        /* P1-11：Page.setClock 目前是空实现且内页无时钟，原循环每秒对 4 个 GONE 页调用属白费，
         * 保留可见性判断仅作将来内页时钟的挂点。 */
        for (Page p : pages) {
            if (p != null && p.getVisibility() == View.VISIBLE) p.setClock(hhmm);
        }
    }

    /** "10月14日 周三"——顶栏时间下面那一行。 */
    private static String weekdayOf(Calendar c) {
        String[] W = {"日", "一", "二", "三", "四", "五", "六"};
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 周"
                + W[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    /** 只取"10月14日"——信息页式主页的日期行不带星期（星期已在前一行）。 */
    private static String dateOnlyOf(Calendar c) {
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日";
    }

    /** 只取"周三"。 */
    private static String weekOf(Calendar c) {
        String[] W = {"日", "一", "二", "三", "四", "五", "六"};
        return "周" + W[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    private static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    /* ================= 壁纸与昼夜 ================= */

    /**
     * 手动切换昼夜。
     *
     * <p>点左上角品牌字"NiSA"**直接翻转昼夜壁纸**，不进入自动循环档。
     * 翻转立即生效并记录一次"手动覆盖"，避免本项目的时段规则立即把它改回去。
     *
     * <p>**大灯变化仍然照常驱动昼夜**：`manualNight` 会在灯光字节变化时被清掉，
     * 即"手动切一次，直到大灯真的变"。
     */
    private void toggleDayNight() {
        /* v2.2.3：翻转的基准必须是**用户当前看到的那个状态**（effectiveNight），
         * 不能是 ThemeState.isNight()——后者与壁纸可能不一致，会导致"点一下没反应"。 */
        boolean night = !effectiveNight();
        manualNight = night;
        prefs.setWallpaperMode(Prefs.WP_AUTO);   // 回到自动档：手动切完，灯光还能接管
        ThemeState.setNight(night);
        statusBar.pulseDayNight();
        toast(night ? "已切换：夜间模式" : "已切换：日间模式");
        /* 兜底：若 ThemeState 已经是目标值（车灯通道没数据、effectiveNight 靠时段兜底时会发生），
         * setNight 不会再回调 onThemeChanged —— 这里补一次，保证「点一下一定有反应」。
         * 驾驶舱 2.0 的主题重刷挂在 applyWallpaper() 里（DashTokens.setNightOverride 变化触发）。 */
        applyWallpaper(false);
    }

    /**
     * v2.0.1：左下角胶囊点按 → 切换无线 ADB（ADB over TCP/IP，端口 5555）。
     *
     * <p>开关在后台线程走 su（{@code WirelessAdb}），成功后写 Prefs 并立刻刷新左下角胶囊
     * 与设置页开关；失败只 toast 原因，开关状态保持原样（不假装成功）。
     */
    private void toggleWirelessAdb() {
        if (prefs == null) return;
        final boolean want = !prefs.getAdbWifi();
        toast(want ? "正在开启无线 ADB…" : "正在关闭无线 ADB…");
        WirelessAdb.setEnabled(this, want, new WirelessAdb.Callback() {
            public void onDone(boolean ok, boolean enabled, String detail) {
                if (ok) {
                    prefs.setAdbWifi(enabled);
                    if (enabled) {
                        String ep = WirelessAdb.endpoint(HomeActivity.this);
                        toast("无线 ADB 已开启：" + (ep != null ? ep : "等待网络连接"));
                    } else {
                        toast("无线 ADB 已关闭");
                    }
                } else {
                    toast("无线 ADB " + (enabled ? "开启" : "关闭") + "失败：" + detail);
                }
                if (dashHome != null) dashHome.requestRefresh();
                if (pages[PAGE_SETTINGS] instanceof SettingsPage) {
                    ((SettingsPage) pages[PAGE_SETTINGS]).refreshAdbState();
                }
            }
        });
    }

    /**
     * 有效昼夜：模式优先，自动时看车灯。
     *
     * 判据是「诊断通道的灯光字节有没有数据」——实车验证过这条通道（每 2 秒轮询，
     * 只有 0/1 两个值，本身就是昼夜标志）。**不能用 illKnown**：车辆 ILL 回调
     * 实车全程没推送过，靠它判断会退化成"只按时间切"，开着大灯也不变夜间。
     * 车灯通道完全没数据时（比如没接诊断线）才退回时段。
     */
    private boolean effectiveNight() {
        int mode = prefs.getWallpaperMode();
        if (mode == Prefs.WP_DAY) return false;
        if (mode == Prefs.WP_NIGHT) return true;
        if (manualNight != null) return manualNight;   // 方控刚手动切过，先听它的
        if (hub.car.lights >= 0 || hub.car.illKnown) return ThemeState.isNight();
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour >= 18 || hour < 6;
    }

    private void applyWallpaper(boolean reload) {
        boolean night = effectiveNight();

        /* 驾驶舱 2.0：夜/昼极性与壁纸同一判据（effectiveNight）。极性真的翻转了才重刷整棵树，
         * 只是换壁纸（极性没变）时不必重刷所有卡片颜色。 */
        if (io.github.ybshayu.ns.ui.dash.DashTokens.setNightOverride(night) && dashHome != null) {
            dashHome.refreshTheme();
        }

        /* 极简页的面板色跟壁纸同源：昼夜一变就重建三张卡
         * （MinimSkin 色值在构造期读取，重建即重刷）。 */
        if (lastMinimNight == null || lastMinimNight != night) {
            lastMinimNight = night;
            io.github.ybshayu.ns.ui.minim.MinimSkin.setNight(night);
            io.github.ybshayu.ns.ui.minim.MinimSkin.setGlass(prefs.getMinimGlass());
            if (home != null) home.refreshMinimTheme();
        }

        Bitmap replacedDay = null, replacedNight = null;
        if (!reload && (night ? nightBmp : dayBmp) == null) reload = true;  // 释放过的槽按需重新解码
        if (reload) {
            String wantDay = wallpaperImagePath(false);
            String wantNight = wallpaperImagePath(true);
            if (!wantDay.equals(loadedDayPath)) {
                replacedDay = dayBmp;
                dayBmp = decode(wantDay);
                loadedDayPath = wantDay;
            }
            if (!wantNight.equals(loadedNightPath)) {
                replacedNight = nightBmp;
                nightBmp = decode(wantNight);
                loadedNightPath = wantNight;
            }
        }

        /* v2.7.4：顺序必须是「先定壁纸类型 → 再采样」。
         * 上一版采样在 setCustom 之前，wallpaper.isCustom() 还是上一个状态，
         * 而自定义图要多乘 0.78（全局压暗）—— 判据会整体偏亮一档。 */
        Bitmap custom = night ? nightBmp : dayBmp;
        String video = prefs.getWallpaperVideo(night);
        boolean useVideo = video.length() > 0;
        wallpaper.setDynamic(useVideo);
        if (home != null) home.setDynamicWallpaper(useVideo);
        if (dynamicWallpaper != null) dynamicWallpaper.setVideo(useVideo ? video : "");
        int preset = prefs.getWallpaperPreset(night);
        boolean hasCustom = custom != null && !custom.isRecycled();
        if (hasCustom) {
            wallpaper.setCustom(custom);
        } else {
            wallpaper.setPreset(preset);
        }
        /* P1-7：旧壁纸已不再被 WallpaperView 引用，立刻回收释放 native 内存。 */
        recycleIfUnused(replacedDay, dayBmp, nightBmp);
        recycleIfUnused(replacedNight, dayBmp, nightBmp);

        /* v2.6.1：亮度采样必须放在解码**之后**（位图 null 时会永远按"暗壁纸"判）。 */
        applyTopLuma(hasCustom ? topBandV(custom) : 0);
        /* v1.0.2 第 3 项：导航条带亮度单独采样并缓存——换壁纸/昼夜切换才重算。 */
        navBandLum = hasCustom ? navBandBright(custom) : false;
        updateTopbarTheme();   // 导航区大字立刻跟上
        /* v2.9.8：壁纸内容变了，极简页毛玻璃重画（MinimBackdrop 按版本号重建模糊底图） */
        if (home != null) home.refreshMinimGlass();
    }

    private String wallpaperImagePath(boolean night) {
        String video = prefs.getWallpaperVideo(night);
        return video.length() > 0 ? DynamicWallpaperStore.coverPath(video) : prefs.getWallpaperImage(night);
    }

    private void updateWallpaperPlayback() {
        if (dynamicWallpaper != null) dynamicWallpaper.setPlaybackAllowed(wallpaperResumed && current < 0);
    }

    private static Bitmap decode(String path) {
        if (path == null || path.length() == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= 1920) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            /* P2：壁纸是不透明照片，RGB_565 省一半 native 内存（1920×1080 约 8.3MB → 4.1MB）。 */
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void recycleIfUnused(Bitmap b, Bitmap keepA, Bitmap keepB) {
        if (b != null && b != keepA && b != keepB && !b.isRecycled()) {
            b.recycle();
        }
    }

    @Override
    public void onThemeChanged(boolean night) {
        /* v2.1.0：灯光/系统把主题切到与手动覆盖相反的状态时，手动覆盖立即让位，
         * 不再等 tick 的 1 秒检查。 */
        if (manualNight != null && manualNight.booleanValue() != night) {
            manualNight = null;
        }
        applyWallpaper(false);
        applyColors();   // 昼夜可能换了另一套用户配色
        updateTopbarTheme();   // v2.2.0：昼夜图标 + 极简页浅底深浅切换
        /* 驾驶舱 2.0 的整树重刷在 applyWallpaper() 里按"极性是否翻转"触发（见那里的注释），
         * 这里不重复调 —— 否则车灯通道没数据时 ThemeState 变了但 effectiveNight 没变，
         * 白刷一遍还可能与壁纸极性不一致。 */
    }

    /* ================= 用户配色 ================= */

    private int lastHomeTxt = Palette.TX;
    private int lastPageTxt = Palette.TX;

    /**
     * 把用户自定义色刷到现有 View 上。
     *
     * v5 的文字色是构造期写死的，没有主题对象；这里按"原本是默认色"做替换，
     * 语义色（强调蓝 / 红 / 绿 / 琥珀）不动。
     */
    private void applyColors() {
        if (home == null) return;
        int newHome = Palette.homeTxt();
        int newPage = Palette.pageTxt();
        Ui.retintText(home, lastHomeTxt, newHome);
        // Dock 常驻在 stage 上（不在 home 里），所以单独刷一遍
        if (dock != null) Ui.retintText(dock, lastHomeTxt, newHome);
        lastHomeTxt = newHome;
        for (Page p : pages) {
            if (p != null) Ui.retintText(p, lastPageTxt, newPage);
        }
        lastPageTxt = newPage;

        Ui.retintCards(home, Palette.card(), Palette.cardBd());
        for (Page p : pages) {
            if (p != null) Ui.retintCards(p, Palette.card(), Palette.cardBd());
        }
    }

    /**
     * 状态栏三个开关：切换 WiFi / 热点 / 蓝牙，并把这次用户操作写进飞行日志
     * （和 ConnectivityProvider 的状态变化行配对）。
     */
    private void onConnToggle(int which, boolean on) {
        if (hub == null || hub.connectivity() == null) return;
        String what = which == StatusBar.TOGGLE_WIFI ? "WiFi"
                : which == StatusBar.TOGGLE_HOTSPOT ? "热点" : "蓝牙";
        boolean ok;
        if (which == StatusBar.TOGGLE_WIFI) ok = hub.connectivity().setWifi(on);
        else if (which == StatusBar.TOGGLE_HOTSPOT) ok = hub.connectivity().setHotspot(on);
        else ok = hub.connectivity().setBluetooth(on);
        hub.logPublic("CONN", "用户开关 " + what + " → " + (on ? "开" : "关")
                + (ok ? "" : "（系统拒绝）"));
        toast(what + (ok ? (on ? " 已打开" : " 已关闭") : " 切换被系统拒绝"));
        refresh();
    }

    /* ================= 应用启动 ================= */

    /** 按包名启动；空包名 = 未安装，本应用 = 跳到设置页。 */
    private void launchPkg(String pkg, String label) {
        if (pkg == null || pkg.length() == 0) {
            toast(label + " 未安装（开发中）");
            return;
        }
        if (pkg.equals(getPackageName())) {
            showPage(PAGE_SETTINGS);
            return;
        }
        boolean launched = AppRepo.launch(this, pkg);
        if (io.github.ybshayu.ns.data.AmapControl.targetPkg(this).equals(pkg)) {
            hub.logPublic("NAV_UI", "从 NiSA 打开高德 请求成功=" + launched);
        }
        if (!launched) {
            toast("打开 " + label + " 失败");
        } else {
            /* v2.9.13：任何用户主动跳转都记时刻，开机复位窗口内不再把桌面抢回来。 */
            lastUserJumpMs = SystemClock.elapsedRealtime();
        }
    }

    private void launchApp(Apps.App a) {
        launchPkg(a.pkg, a.name);
    }

    private void openApp(Apps.App a) {
        /* v2.1.5：用户主动打开应用 → 记一笔，开机窗口内的复位要让路。 */
        lastUserJumpMs = SystemClock.elapsedRealtime();
        launchApp(a);
    }

    /**
     * 系统键：BACK 从内页回主页、MENU 打开设置。
     *
     * <p>放在 dispatchKeyEvent 而不是 onKeyDown：在事件**进入视图树之前**就拿到，
     * 任何获得焦点的子 View（可点卡片、滚动容器、toast）先消费掉都不会漏。
     *
     * <p>v2.5.7：方控（方向盘按键）整体取消，这里不再转发 `hub.keys()`；
     * 但 BACK / MENU 这两条**必须保留**，否则内页退不出去。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (lyricPickerOverlay != null && lyricPickerOverlay.isShown()) {
                closeLyricPicker();
                return true;
            }
            if (lyricOverlay != null && lyricOverlay.getVisibility() == View.VISIBLE) {
                closeLyricOverlay();
                return true;
            }
            switch (ev.getKeyCode()) {
                case KeyEvent.KEYCODE_BACK:
                    if (current >= 0) showPage(-1);
                    else if (dashHome != null && dashHome.isSheetOpen()) dashHome.hideSheet();
                    return true;   // HOME 应用不吃返回键
                case KeyEvent.KEYCODE_MENU:
                    showPage(PAGE_SETTINGS);
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(ev);
    }

    /* ================= 手势 =================
     * 边缘手势（规范 §11）：左边缘右滑 → 应用抽屉；右边缘左滑 → 设置。只在首页生效。
     * 翻页手势：内页之间左右滑切换。首页不启用——首页的应用卡本身就是横向滑动的，
     * 再叠翻页会打架。 */

    /** v1.0.2 第 6 项：锁定当前主页开启时，首页左右滑动不再切换主页。 */
    private boolean homeLocked() {
        return prefs != null && prefs.getHomeLock();
    }

    /** v1.0.2 第 6 项：设置页锁定行的"当前：xx"副文字。 */
    private void refreshHomeLockDesc() {
        if (pages[PAGE_SETTINGS] instanceof SettingsPage && home != null) {
            ((SettingsPage) pages[PAGE_SETTINGS]).refreshHomeLock(home.pageIndex());
        }
    }

    private static final int EDGE_PX = 48;     // 屏幕坐标下的边缘触发带
    private static final int SWIPE_MIN = 90;   // 触发所需的最小横向位移

    private float edgeDownX, edgeDownY;
    private int edgeSide;                      // 0 无 / 1 左边缘 / 2 右边缘
    private boolean edgeFired;

    private float pageDownX, pageDownY;
    /** v2.9.2：DOWN 时的绝对坐标。MOVE 里 ev.getRawX() 已经是当前点，不能拿来
     * 判"DOWN 落在哪"，必须存一份。应用条让路判定用它。 */
    private float rawDownX;
    private float rawDownY;
    private boolean pageFired;
    /* Dock 常驻之后，落在 Dock 上的手势不再算"翻页"——否则在 Dock 上横滑
     * （比如拖进度条）会顺手把页面翻走。 */
    private final android.graphics.Rect dockHit = new android.graphics.Rect();
    private boolean downOnDock;
    /** 手势用的屏幕宽度（阈值都按它的比例算），见 dispatchTouchEvent 里的说明。 */
    private float gestureW;
    /* v1.0.2 第 1 项：两侧上滑快捷面板。起点落在左右两侧加宽触发带（设计宽 15%）
     * 内、竖向主导上滑超过屏高 14% 就弹出面板。与翻页/边缘横滑靠方向支配互斥，
     * 不存在同一手势两条件同时满足的歧义态。 */
    private boolean quickFired;
    private static final float QUICK_BAND_FRAC = 0.15f;   // 触发带 = 屏宽 15%
    private static final float QUICK_DY_FRAC = 0.14f;     // 上滑距离 = 屏高 14%
    private static final float QUICK_H = 720f;            // 设计高（竖向阈值分母）

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        /* 歌词浮层可见时手势交给浮层自身，不触发边缘/翻页手势。 */
        if (lyricOverlay != null && lyricOverlay.getVisibility() == View.VISIBLE) {
            return super.dispatchTouchEvent(ev);
        }
        /* 驾驶舱 2.0 主页：翻页（两页跟手）、上滑托盘、双击换壁纸都由 DashHome 自己的
         * DashSwipe 在 dispatchTouchEvent 里处理；这里必须让路，否则旧主页的
         * 「两侧上滑开快捷面板 / 边缘滑进内页 / 左右滑切旧主页」会先吃掉同一份手势。 */
        if (current < 0 && isDashHome()) {
            return super.dispatchTouchEvent(ev);
        }
        int w = getWindow() != null && getWindow().getDecorView() != null
                ? getWindow().getDecorView().getWidth() : 0;
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                edgeSide = 0;
                edgeFired = false;
                pageFired = false;
                quickFired = false;
                pageDownX = ev.getX();
                pageDownY = ev.getY();
                rawDownX = ev.getRawX();
                rawDownY = ev.getRawY();
                downOnDock = dock != null && dock.getVisibility() == View.VISIBLE
                        && dock.getGlobalVisibleRect(dockHit)
                        && dockHit.contains((int) ev.getRawX(), (int) ev.getRawY());
                /* 边缘手势的判定必须用**设计坐标**：ScalingRoot 把 1280x720 设计空间
                 * 缩放到实屏（1920x1080 上的 1.5 倍），Activity 收到的 ev.getX() 已经是
                 * 缩放后的值。原来直接拿它跟 EDGE_PX=48 比，1920 宽的实屏上 x<48 只对应
                 * 屏幕最左 25px，而 ev.getX()=23 就被判成"左边缘右滑开抽屉"，
                 * 于是双页切换的右滑被吃得干干净净（2026-10-15 实测）。
                 * 这里统一换成设计坐标再比。 */
                /* 手势阈值按**比例**算，不按绝对像素。
                 * ScalingRoot 把 1280x720 设计空间缩放平移到实屏，Activity 收到的
                 * ev.getX() 与设计坐标之间存在 scale + translation 两重变换，
                 * 实测 1927px 宽的实屏上 x=200 到手只剩 31.3——拿固定 48 当边缘带
                 * 会把屏幕左侧一大片都判成"左边缘手势"，双页切换的右滑被吃得干干净净
                 * （2026-10-15 实测，用户反馈"左滑右滑都没反应"的根因之一）。
                 * 改成：边缘带 = 实屏宽度的 3%，翻页阈值 = 实屏宽度的 10%。 */
                /* ev.getX() 的坐标范围**不等于屏幕宽**——MIUI 的手势侧栏 + ScalingRoot
                 * 的缩放平移会把坐标压掉（实测 1927px 宽的屏上 input 发 x=300，到
                 * Activity 手里只剩 23）。所以比例阈值不能拿屏幕宽当分母，
                 * 要拿"ScalingRoot 的设计宽"当分母：ev.getX() 就是设计坐标。
                 * （2026-10-15 实测：拿 1927 当分母时 x=23 被判成左边缘手势，
                 *  用户右滑切页被吃得干干净净。） */
                /* 边缘带用**本次事件的坐标峰值**定，不用固定设计宽。
                 * 实测（MIUI + ScalingRoot）：1927px 宽的实屏上 input 发 x=300，
                 * Activity 收到 23；发 x=1500 收到约 1300。也就是 ev.getX() 大致
                 * 落在 0..1900 这个范围里，但压缩比例不是常数。
                 * 固定阈值必然误判（原来 edgeSide=1 把右滑切页全吃了）。
                 * 改成：DOWN 时先记下 x，等第一次 MOVE 用"位移方向 + 起点占比"
                 * 判断——只有起点真的落在最左/最右 6% 才算边缘手势。 */
                gestureW = w > 0 ? w : 1920;
                /* 边缘手势：起点落在坐标范围最左/最右 6% 才算。
                 * 放在 MOVE 里判（首次位移时定），不用固定像素阈值——
                 * 实测 ev.getX() 经过 ScalingRoot + MIUI 侧栏压缩后，
                 * 固定 48px 会把起点 x=23（用户其实点在屏幕 x=300）误判成左边缘，
                 * 右滑切页被吃得干干净净。 */
                if (edgeSide != 0) {
                    edgeDownX = ev.getX();
                    edgeDownY = ev.getY();
                }
                break;
            case android.view.MotionEvent.ACTION_MOVE:
                if (current < 0 && home.isMinimBrandLongPressed()) return super.dispatchTouchEvent(ev);
                /* ---- v1.0.2 第 1 项：两侧上滑 = 快捷面板（优先于翻页判定）----
                 * 起点在左右两侧 15% 触发带内 + 上滑主导 + 位移超屏高 14% 才触发。
                 * 只在首页（current < 0）生效，**卡片页与信息页**都支持（v1.0.2 补，
                 * 用户要求两页手势与范围一致）；极简页不启用。翻页是横滑主导、
                 * 边缘手势是横向内向滑，方向支配三者互斥。面板已开着时再上滑不重复触发。 */
                if (!quickFired && !edgeFired && !pageFired && edgeSide == 0
                        && current < 0
                        && (home.pageIndex() == 0 || home.pageIndex() == 1)
                        /* Phase 2 决策 2/3：导航/巡航中禁用边缘快捷面板，避免驾驶分心。 */
                        && (hub == null || !(hub.navigating() || hub.cruising()))
                        && (quickPanel == null || !quickPanel.isShowing())) {
                    float qdx = ev.getX() - pageDownX;
                    float qdy = ev.getY() - pageDownY;
                    float band = gestureW > 0 ? gestureW * QUICK_BAND_FRAC : 0;
                    float dyNeed = QUICK_H * QUICK_DY_FRAC;
                    boolean inBand = pageDownX <= band || pageDownX >= gestureW - band;
                    if (inBand && qdy < -dyNeed && Math.abs(qdy) > Math.abs(qdx) * 1.5f
                            && !home.isPickingUpCard()) {
                        quickFired = true;
                        quickPanel.show(pageDownX <= band ? 1 : 2);
                        return true;
                    }
                }
                /* 首次位移时定边缘手势：起点在坐标范围最左/最右一小条内才算。
                 * 用绝对值 6 而不是比例——实测 MIUI + ScalingRoot 会把坐标大幅
                 * 压缩（屏幕 x=300 → 收到 23，约 13 倍），比例阈值（哪怕 6%）
                 * 依然会把普通起点误判成边缘，双页切换被吃光。
                 * 只有真的按在屏幕最边缘那十几个像素上，才会收到 x<6。 */
                if (!edgeFired && !pageFired && edgeSide == 0 && current < 0) {
                    if (pageDownX <= 6f) edgeSide = 1;
                    else if (pageDownX >= gestureW - 6f) edgeSide = 2;
                    if (edgeSide != 0) {
                        edgeDownX = pageDownX;
                        edgeDownY = pageDownY;
                    }
                }
                if (edgeSide != 0 && !edgeFired) {
                    float dx = ev.getX() - edgeDownX;
                    float dy = ev.getY() - edgeDownY;
                    boolean inward = edgeSide == 1 ? dx > SWIPE_MIN : dx < -SWIPE_MIN;
                    if (inward && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        edgeFired = true;
                        showPage(edgeSide == 1 ? PAGE_APPS : PAGE_SETTINGS);
                        return true;   // 吃掉这次手势，别再传给卡片
                    }
                } else if (current < 0 && !pageFired && edgeSide == 0 && !downOnDock
                        && !home.isPickingUpCard()) {
                    /* 首页：左右滑 = 在两套主页布局之间切换（v1.7.0 双主页）。
                     * v1.0.2 第 6 项：设置里开启「锁定当前主页」后不再切换，
                     * 用户仍可以从设置里的入口主动换样式。锁定重启保留（Prefs 落盘）。
                     * 手势放在 Activity 的 dispatchTouchEvent 里做，而不是
                     * HomeScreen 的 onInterceptTouchEvent——后者会被子 View
                     * （尤其是 信息页那片铺满的 NavPanels）挡住收不到事件，
                     * 实测"左滑进得去、右滑回不来"。
                     * v1.9.6：极简页长按拾起卡片时不抢手势，让给"拖卡换位"。
                     * v2.9.2：卡片页应用条内横滑选 app 时也让路——否则同一份
                     * 手势既滑 app 又翻页（用户实测"明明在选 app 却翻了页"）。
                     * 让路条件带方向：应用条还能往这个方向滑才让（贴尽头继续
                     * 同向滑 = 翻页意图，手势照常接管）。 */
                    // 阈值按比例：见上面边缘带的说明
                    float dx = ev.getX() - pageDownX;
                    float dy = ev.getY() - pageDownY;
                    float need = gestureW > 0 ? gestureW * 0.10f : SWIPE_MIN;
                    int swipeDir = dx < 0 ? -1 : 1;
                    if (Math.abs(dx) > need && Math.abs(dx) > Math.abs(dy) * 1.6f
                            && !home.canSwipeAppsAt(rawDownX, rawDownY, swipeDir)
                            && !homeLocked()
                            && (quickPanel == null || !quickPanel.isShowing())) {
                        pageFired = true;
                        /* v1.9.16：三页循环——左滑下一页、右滑上一页，两端自动绕回。 */
                        int np = (home.pageIndex() + (dx < 0 ? 1 : -1) + 3) % 3;
                        home.setPage(np, true);
                        return true;
                    }
                } else if (current >= 0 && !pageFired && edgeSide == 0 && !downOnDock) {
                    // 内页之间翻页：左滑下一页 / 右滑上一页
                    float dx2 = ev.getX() - pageDownX;
                    float dy2 = ev.getY() - pageDownY;
                    float need2 = gestureW > 0 ? gestureW * 0.12f : SWIPE_MIN;
                    if (Math.abs(dx2) > need2 && Math.abs(dx2) > Math.abs(dy2) * 1.6f) {
                        pageFired = true;
                        int next = current + (dx2 < 0 ? 1 : -1);
                        if (next >= 0 && next < PAGE_COUNT) showPage(next);
                        return true;
                    }
                }
                break;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                boolean eaten = edgeFired || pageFired || quickFired;
                edgeSide = 0;
                edgeFired = false;
                pageFired = false;
                quickFired = false;
                if (eaten) return true;
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(ev);
    }

    /* ================= 杂项 ================= */


    private Runnable toastHide;

    public void toast(String msg) {
        showToast(msg, false);
    }

    /** v1.9.15：居中大字提示（上车问候等），解决"看不见、太小"的反馈。 */
    public void toastBig(String msg) {
        showToast(msg, true);
    }

    private void showToast(String msg, boolean big) {
        if (toast == null || msg == null) return;
        toast.setText(msg);
        toast.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, big ? 30 : 17);
        toast.setPadding(big ? 44 : 24, big ? 20 : 11, big ? 44 : 24, big ? 20 : 11);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) toast.getLayoutParams();
        if (lp != null) {
            lp.gravity = big ? Gravity.CENTER
                    : (Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            lp.bottomMargin = big ? 0 : 200;
            toast.setLayoutParams(lp);
        }
        toast.setVisibility(View.VISIBLE);
        toast.animate().cancel();
        toast.animate().alpha(1f).setDuration(160).start();
        if (toastHide != null) main.removeCallbacks(toastHide);
        toastHide = new Runnable() {
            public void run() {
                if (toast == null) return;
                toast.animate().alpha(0f).setDuration(240).withEndAction(new Runnable() {
                    public void run() {
                        if (toast != null) toast.setVisibility(View.GONE);
                    }
                }).start();
            }
        };
        main.postDelayed(toastHide, big ? 2400 : 1500);
    }

    /* ================= v1.0.7：USB 歌词 Dock 原地展开 + 全屏浮层 ================= */

    private boolean dockUsbLyricsReady() {
        if (hub == null) return false;
        DataHub.Music m = hub.now;
        return m != null && m.source == io.github.ybshayu.ns.binder.SourceClient.SRC_USB_MUSIC
                && m.lyricDoc != null && m.lyricDoc.hasLines();
    }

    private void buildDockLyricExpansion() {
        dockLyricExpansion = Ui.frame(this);
        dockLyricExpansion.setVisibility(View.GONE);
        dockLyricExpansionView = new LyricScrollView(this, Tokens.lyric(), Tokens.tx3(),
                DOCK_LYRIC_EXPANSION_TEXT);
        dockLyricExpansion.addView(dockLyricExpansionView,
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
        dockLyricExpansionView.setTapListener(new OnClickListener() {
            public void onClick(View v) {
                collapseDockLyricExpansion(true);
            }
        });
        stage.addView(dockLyricExpansion, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START));
        if (toast != null) toast.bringToFront();
    }

    private void toggleDockLyricExpansion() {
        if (dockLyricExpanded) collapseDockLyricExpansion(true);
        else expandDockLyricExpansion();
    }

    private void expandDockLyricExpansion() {
        if (dockLyricExpansion == null || dock == null || dock.getVisibility() != View.VISIBLE
                || !dockUsbLyricsReady()) {
            return;
        }
        dockLyricExpanded = true;
        refreshDockLyricDisplay(hub == null ? null : hub.now);
        dockLyricExpansion.animate().cancel();
        updateDockLyricExpansionContent();
        positionDockLyricExpansion();
        dockLyricExpansion.setVisibility(View.VISIBLE);
        dockLyricExpansion.setAlpha(0f);
        dockLyricExpansion.setTranslationY(16f);
        dockLyricExpansion.animate().alpha(1f).translationY(0f).setDuration(160).start();
    }

    private void collapseDockLyricExpansion(boolean animate) {
        if (dockLyricExpansion == null) {
            dockLyricExpanded = false;
            return;
        }
        if (!dockLyricExpanded && dockLyricExpansion.getVisibility() != View.VISIBLE) return;
        dockLyricExpanded = false;
        refreshDockLyricDisplay(hub == null ? null : hub.now);
        dockLyricExpansion.animate().cancel();
        if (!animate || dockLyricExpansion.getVisibility() != View.VISIBLE) {
            dockLyricExpansion.setVisibility(View.GONE);
            dockLyricExpansion.setAlpha(1f);
            dockLyricExpansion.setTranslationY(0f);
            return;
        }
        dockLyricExpansion.animate().alpha(0f).translationY(14f).setDuration(120)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (!dockLyricExpanded && dockLyricExpansion != null) {
                            dockLyricExpansion.setVisibility(View.GONE);
                            dockLyricExpansion.setAlpha(1f);
                            dockLyricExpansion.setTranslationY(0f);
                        }
                    }
                }).start();
    }

    private void updateDockLyricExpansionContent() {
        if (!dockLyricExpanded || dockLyricExpansionView == null) return;
        if (!dockUsbLyricsReady()) {
            collapseDockLyricExpansion(false);
            return;
        }
        DataHub.Music m = hub.now;
        int idx = m.lyricIndex;
        if (idx < 0) {
            idx = m.lyricDoc.indexAt(m.realPosMs >= 0 ? m.realPosMs : 0,
                    m.lyricOffsetMs);
        }
        dockLyricExpansionView.setDocument(m.lyricDoc, idx);
    }

    private void positionDockLyricExpansion() {
        if (!dockLyricExpanded || dockLyricExpansion == null || dock == null
                || stage == null || dockLyricExpansionView == null) return;
        if (stage.getHeight() <= 0 || dock.getHeight() <= 0 || dock.getWidth() <= 0) return;
        android.graphics.Rect bounds = new android.graphics.Rect();
        if (!dock.getLyricBounds(bounds)) return;
        int width = bounds.width();
        int left = dock.getLeft() + bounds.left;
        int bottom = stage.getHeight() - dock.getTop() + DOCK_LYRIC_EXPANSION_GAP;
        dockLyricExpansionView.setTextSize(DOCK_LYRIC_EXPANSION_TEXT);
        int lineHeight = dockLyricExpansionView.getLineHeightPx();
        int height = lineHeight > 0
                ? lineHeight * DOCK_LYRIC_EXPANSION_LINES : 170;
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) dockLyricExpansion.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(width, height, Gravity.BOTTOM | Gravity.START);
            dockLyricExpansion.setLayoutParams(lp);
        }
        if (lp.width != width || lp.height != height || lp.leftMargin != left
                || lp.bottomMargin != bottom
                || lp.gravity != (Gravity.BOTTOM | Gravity.START)) {
            lp.width = width;
            lp.height = height;
            lp.setMargins(left, 0, 0, bottom);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            dockLyricExpansion.setLayoutParams(lp);
        }
    }

    private void refreshDockLyricDisplay(DataHub.Music m) {
        if (dock == null || m == null) return;
        boolean usbLyrics = m.source == io.github.ybshayu.ns.binder.SourceClient.SRC_USB_MUSIC
                && m.lyricDoc != null && m.lyricDoc.hasLines();
        String lyricLine;
        if (m.source == io.github.ybshayu.ns.binder.SourceClient.SRC_USB_MUSIC) {
            int idx = m.lyricIndex;
            if (idx < 0 && usbLyrics) {
                idx = m.lyricDoc.indexAt(m.realPosMs >= 0 ? m.realPosMs : 0,
                        m.lyricOffsetMs);
            }
            lyricLine = usbLyrics && idx >= 0 ? m.lyricDoc.textAt(idx) : "";
        } else {
            lyricLine = hub.currentLyricLine();
        }
        int dur = (int) (m.durationMs / 1000L);
        String timeLine = fmtMusicTime(m.progressSec()) + " / " + fmtMusicTime(dur);
        dock.setLyric(lyricLine, timeLine, usbLyrics, dockLyricExpanded && usbLyrics);
        updateDockLyricExpansionContent();
    }

    private static String fmtMusicTime(int sec) {
        if (sec <= 0) return "--:--";
        return String.format(java.util.Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    private void updateSettingsLyricState() {
        if (pages[PAGE_SETTINGS] instanceof SettingsPage && hub != null) {
            ((SettingsPage) pages[PAGE_SETTINGS]).setUsbLyricState(hub.usbLyricStatusText());
        }
    }

    private void showLyricOverlay() {
        collapseDockLyricExpansion(false);
        if (lyricOverlay == null) buildLyricOverlay();
        closeLyricPicker();
        lyricOverlay.setVisibility(View.VISIBLE);
        lyricOverlay.bringToFront();
        if (toast != null) toast.bringToFront();
        updateLyricOverlay();
    }

    private void closeLyricOverlay() {
        closeLyricPicker();
        if (lyricOverlay != null) lyricOverlay.setVisibility(View.GONE);
    }

    private void buildLyricOverlay() {
        FrameLayout scrim = Ui.frame(this);
        scrim.setBackgroundColor(0xF705070A);
        scrim.setClickable(true);
        scrim.setPadding(34, 28, 34, 28);

        LinearLayout col = Ui.col(this);
        scrim.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(this, "USB 歌词", 22, Tokens.tx(), true));
        head.addView(Ui.spacer(this));
        head.addView(overlayButton("关闭", new OnClickListener() {
            public void onClick(View v) {
                closeLyricOverlay();
            }
        }));
        col.addView(head, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        lyricOverlayTitle = Ui.text(this, "未在播放 USB 音乐", 16, Tokens.tx(), true);
        lyricOverlayTitle.setSingleLine(true);
        lyricOverlayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(lyricOverlayTitle, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        lyricOverlayStatus = Ui.text(this, "播放 USB 音乐后自动匹配同名 .lrc", 12, Tokens.tx(), false);
        lyricOverlayStatus.setAlpha(0.55f);
        lyricOverlayStatus.setSingleLine(true);
        lyricOverlayStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(lyricOverlayStatus, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));

        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        lyricOverlayOffset = Ui.text(this, "偏移：0s", 12, Tokens.tx(), false);
        lyricOverlayOffset.setAlpha(0.55f);
        controls.addView(lyricOverlayOffset);
        controls.addView(Ui.spacer(this));
        controls.addView(overlayButton("提前 0.5s", new OnClickListener() {
            public void onClick(View v) {
                adjustLyricOffset(500);
            }
        }), Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
        controls.addView(overlayButton("延后 0.5s", new OnClickListener() {
            public void onClick(View v) {
                adjustLyricOffset(-500);
            }
        }), Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
        controls.addView(overlayButton("选择歌词", new OnClickListener() {
            public void onClick(View v) {
                showLyricPicker();
            }
        }), Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
        controls.addView(overlayButton("自动匹配", new OnClickListener() {
            public void onClick(View v) {
                if (hub.clearManualUsbLyric()) {
                    toast("已恢复自动匹配");
                } else {
                    toast("先播放 USB 音乐");
                }
            }
        }), Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
        col.addView(controls, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 0));

        lyricOverlayView = new LyricScrollView(this, Tokens.lyric(), Tokens.tx3(), 28f);
        lyricOverlayView.setEmptyText("当前没有 USB 音乐。请先播放 U 盘里的歌曲。");
        col.addView(lyricOverlayView, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
                0, 10, 0, 0));

        lyricOverlay = scrim;
        stage.addView(scrim, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        scrim.setVisibility(View.GONE);
    }

    private TextView overlayButton(String label, OnClickListener click) {
        TextView t = Ui.text(this, label, 13, Tokens.tx(), false);
        t.setBackground(Ui.glass(12f, 0x18FFFFFF, 0x28FFFFFF));
        t.setPadding(16, 9, 16, 9);
        t.setOnClickListener(click);
        return t;
    }

    private void adjustLyricOffset(int deltaMs) {
        if (!hub.adjustUsbLyricOffset(deltaMs)) {
            toast("先播放 USB 音乐");
            return;
        }
        updateLyricOverlay();
    }

    private void updateLyricOverlay() {
        if (lyricOverlay == null || lyricOverlay.getVisibility() != View.VISIBLE || hub == null) return;
        DataHub.Music m = hub.usbSlot;
        boolean hasTrack = m != null && m.title != null && m.title.length() > 0;
        if (!hasTrack) {
            lyricOverlayTitle.setText("未在播放 USB 音乐");
            lyricOverlayStatus.setText("播放 U 盘音乐后自动匹配同名 .lrc");
            lyricOverlayOffset.setText("偏移：0s");
            lyricOverlayView.setEmptyText("当前没有 USB 音乐。请先播放 U 盘里的歌曲。");
            lyricOverlayView.setDocument(null, -1);
            return;
        }
        String title = m.title == null ? "" : m.title;
        if (m.artist != null && m.artist.length() > 0) title += " · " + m.artist;
        lyricOverlayTitle.setText(title);
        lyricOverlayStatus.setText(hub.usbLyricStatusText());
        lyricOverlayOffset.setText("偏移：" + DataHub.formatOffset(m.lyricOffsetMs));
        if (m.lyricDoc != null && m.lyricDoc.hasLines()) {
            int idx = m.lyricIndex;
            if (idx < 0) {
                idx = m.lyricDoc.indexAt(m.realPosMs >= 0 ? m.realPosMs : 0,
                        m.lyricOffsetMs);
            }
            lyricOverlayView.setDocument(m.lyricDoc, idx);
        } else {
            String empty = m.lyricLoading ? "正在后台匹配歌词…"
                    : "未找到匹配歌词。\n请把同名 .lrc 放到 U 盘音乐同目录，"
                    + "或点击「选择歌词」手动关联。";
            lyricOverlayView.setEmptyText(empty);
            lyricOverlayView.setDocument(null, -1);
        }
    }

    private void showLyricPicker() {
        if (lyricOverlay == null) return;
        closeLyricPicker();
        final FrameLayout scrim = Ui.frame(this);
        scrim.setBackgroundColor(0xFB05070A);
        scrim.setClickable(true);
        scrim.setPadding(34, 28, 34, 28);

        LinearLayout col = Ui.col(this);
        scrim.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(this, "选择歌词文件", 20, Tokens.tx(), true));
        lyricPickerStatus = Ui.text(this, "正在扫描 U 盘中的 .lrc…", 12, Tokens.tx(), false);
        lyricPickerStatus.setAlpha(0.5f);
        head.addView(lyricPickerStatus, Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
        head.addView(Ui.spacer(this));
        head.addView(overlayButton("关闭", new OnClickListener() {
            public void onClick(View v) {
                closeLyricPicker();
            }
        }));
        col.addView(head, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        lyricPickerList = Ui.col(this);
        lyricPickerList.setPadding(0, 0, 0, 10);
        sv.addView(lyricPickerList, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
                0, 12, 0, 0));

        lyricOverlay.addView(scrim, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
        lyricPickerOverlay = scrim;
        final int token = ++lyricPickerToken;
        hub.listUsbLyrics(new DataHub.LyricListCallback() {
            public void onList(final java.util.ArrayList<String> paths) {
                if (token != lyricPickerToken || lyricPickerOverlay != scrim
                        || !scrim.isShown()) return;
                populateLyricPicker(paths);
            }
        });
    }

    private void populateLyricPicker(java.util.ArrayList<String> paths) {
        if (lyricPickerList == null) return;
        lyricPickerList.removeAllViews();
        if (paths == null || paths.isEmpty()) {
            lyricPickerStatus.setText("未找到 .lrc 文件");
            TextView hint = Ui.text(this,
                    "没有找到可选的歌词文件。请把 .lrc 放到 U 盘，"
                    + "支持 UTF-8 / GBK，文件名或 [ti:] 与歌名对应。",
                    13, Tokens.tx(), false);
            hint.setAlpha(0.6f);
            hint.setLineSpacing(0, 1.35f);
            lyricPickerList.addView(hint, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 16, 0, 0));
            return;
        }
        lyricPickerStatus.setText("共 " + paths.size() + " 个 .lrc · 点一下关联");
        String currentPath = hub.usbSlot.lyricPath == null ? "" : hub.usbSlot.lyricPath;
        int count = Math.min(paths.size(), 200);
        for (int i = 0; i < count; i++) {
            final String path = paths.get(i);
            String name = baseName(path);
            LinearLayout row = Ui.col(this);
            boolean selected = path.equals(currentPath);
            row.setBackground(Ui.glass(12f, selected ? 0x332E6BF0 : 0x12FFFFFF,
                    selected ? Tokens.NAV_ACC : 0x1FFFFFFF));
            row.setPadding(14, 9, 14, 9);
            TextView file = Ui.text(this, name, 15,
                    selected ? Tokens.ACC_TEXT : Tokens.tx(), true);
            file.setSingleLine(true);
            file.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(file);
            TextView full = Ui.text(this, path, 11, Tokens.tx(), false);
            full.setAlpha(0.45f);
            full.setSingleLine(true);
            full.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            row.addView(full, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (hub.bindManualUsbLyric(path)) {
                        toast("已关联歌词：" + baseName(path));
                        closeLyricPicker();
                        updateLyricOverlay();
                    } else {
                        toast("先播放 USB 音乐");
                    }
                }
            });
            lyricPickerList.addView(row, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, i == 0 ? 0 : 8, 0, 0));
        }
    }

    private void closeLyricPicker() {
        lyricPickerToken++;
        if (lyricPickerOverlay != null) {
            android.view.ViewParent parent = lyricPickerOverlay.getParent();
            if (parent instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) parent).removeView(lyricPickerOverlay);
            }
            lyricPickerOverlay = null;
        }
    }

    private static String baseName(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
