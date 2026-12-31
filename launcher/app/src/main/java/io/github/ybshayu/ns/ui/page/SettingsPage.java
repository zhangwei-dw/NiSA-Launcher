package io.github.ybshayu.ns.ui.page;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.R;
import io.github.ybshayu.ns.data.AmapInputTips;
import io.github.ybshayu.ns.data.CarModelStore;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Health;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.RootAccess;
import io.github.ybshayu.ns.data.WeatherCities;
import io.github.ybshayu.ns.data.WirelessAdb;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.dash.DashSettingsCar;
import io.github.ybshayu.ns.ui.dash.DashTokens;
import io.github.ybshayu.ns.ui.Ui;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 设置页（§5.10：7 组 / 13 项；v2.0.1 高级组新增「无线 ADB」，v2.0.2 高级组新增「Root 权限」）。
 *
 * <p>2.0.0 按重设计稿重排：左侧导航 236 宽 7 组（桌面 / 导航与媒体 / 车模 / 常用地址 / 高级 /
 * 原车设置 / 关于），右侧按组切换卡片列出全部 13 项；「车模」组点进独立内页
 * {@link DashSettingsCar}（昼 / 夜双槽上传 + 去背开关 + 恢复默认）。
 *
 * <p>删掉的 7 项（连同控件与 Prefs 读取，键保留不读，逐条见开发文档 §5.10）：
 * 桌面旧开关 4 个（壁纸压暗 / 驾驶信息 / 主页锁 / 毛玻璃）、车模四档手选、设置里的
 * 应用内页入口（已移到应用抽屉）、整块右栏色板。壁纸入口由第 2 页（壁纸页 + 壁纸库托盘）
 * 取代，设置里不再有「壁纸」行。
 *
 * <p>配色走 {@link DashTokens}（夜 / 昼两套极性），与驾驶舱主页同一套令牌；浮层仍是深色遮罩。
 */
public class SettingsPage extends Page {

    public interface Listener {
        void onOpenPage(int which);

        /** v2.4.4：导航信息显示开关变了，主页要立即生效。 */
        void onNavInfoChanged();
        void onNaviVoiceVolumeChanged(boolean enabled);
        /** v1.0.2 第 6 项：主页锁定开关变了，Activity 立即生效。 */
        void onHomeLockChanged();
        /** v2.9.9：旧极简页模糊开关的回调（UI 已删，接口保留兼容 Activity）。 */
        void onMinimGlassChanged();
        /** v1.1.1：车模换图，旧极简页导航卡立即换图。 */
        void onCarModelChanged();
        /** v1.1.5：常用地址（第三个快捷入口）变更，刷新快捷按钮名称。 */
        void onCustomAddrChanged();
        /** v2.0.1：无线 ADB 开关变了，驾驶舱左下角 IP 胶囊立即刷新。 */
        void onAdbChanged();
        /** USB 歌词：打开全屏歌词浮层（手动选歌词 / 调偏移）。 */
        void onOpenUsbLyrics();
        void onColorsChanged();
        void onWeatherCity(int adcode, String name);
        void onWeatherRefresh();
        void toast(String msg);
    }

    /* ================= 2.0.0 设置页重排（§5.10：7 组 / 11 项；v2.0.1 +无线 ADB、v2.0.2 +Root 权限 = 13 项） =================
     * 可写开关只剩两个（沿用原 Prefs 键）：USB 随机播放（原槽位 5）、原车导航独立音量（原槽位 6）。
     * 原槽位 0/1/2/3/4（壁纸压暗 / 驾驶信息 / 主页锁 / 旧极简模糊）已随 §5.10 删项去掉 ——
     * Prefs 里的键保留不读，旧值不会影响新桌面。 */
    private View swUsb;
    private View swNaviVol;
    /** v2.0.1：无线 ADB 开关 + 副标（高级组）。 */
    private View swAdb;
    private TextView adbDesc;
    private boolean adbBusy;
    /** v2.0.2：高级 → Root 权限（检测 / 获取 root）的副标、右侧胶囊与忙标志。 */
    private TextView rootDesc;
    private TextView rootBtn;
    private boolean rootBusy;
    private TextView usbLyricDesc;
    /** 「车模」组行的副标：已上传几张 + 纯黑底去背开关状态。 */
    private TextView carRowDesc;

    private Prefs prefs;
    private Listener listener;
    /** Phase 2 决策 1：曾用于导航中置灰驾驶信息开关。该项已删，字段只留给 setNavActive 记账。 */
    private boolean navDriving;
    /** v2.0.2：设置页“关于/更新记录”浮层。 */
    private View changelogOverlay;

    /* 天气（桌面 → 天气城市） */
    private TextView weaDesc;
    private FrameLayout cityOverlay;

    /* 高德控制包选择（v-custom） */
    private TextView amapPkgDesc;
    private View amapOverlay;

    /* v1.1.5：第三个导航快捷入口——常用地址（学校） */
    private TextView customAddrDesc;
    private View customAddrOverlay;
    private boolean addrGeocoding;
    private int addrSearchToken;

    /* v1.1.2：自定义车模——存储文件选择器 + 权限（2.0.0 起按昼 / 夜槽位导入） */
    private static final int REQ_CAR_STORAGE = 4207;
    private static final int CAR_SCAN_MAX = 40;
    private static final int CAR_SCAN_VISITED = 700;
    private static final ExecutorService CAR_THUMBS = Executors.newFixedThreadPool(2);
    private View carFileOverlay;
    private LinearLayout carFileList;
    private TextView carFilePath;
    private File carFileDir;
    private int carFileToken;
    private boolean carImporting;
    private boolean carPermShown;
    private Runnable carPermPending;
    /** 当前正在给哪个车模槽选图：false = 白天 car_day.png，true = 夜间 car_night.png。 */
    private boolean carSlotNight;

    /* v2.1.5：系统自检（2.0.0 起收进「高级 → 系统自检」浮层，每 3 秒刷一次，只在浮层可见时跑） */
    private TextView[] healthBinder;
    private TextView healthAmap, healthWeather, healthNet, healthGps, healthLog;
    private View healthOverlay;
    /** 飞行日志浮层（高级 → 飞行日志：开关 / 立即清理 / 路径）。 */
    private View logOverlay;
    /* P1-14：自检刷新只在浮层开着时运行。 */
    private final Runnable healthRefresh = new Runnable() {
        public void run() {
            if (!isShown() || healthOverlay == null) return;
            refreshHealth();
            postDelayed(this, 3000);
        }
    };

    /* ---------- §5.10 左侧导航（7 组） ---------- */
    private static final String[] NAV_LABELS = {
            "桌面", "导航与媒体", "车模", "常用地址", "高级", "原车设置", "关于",
    };
    private static final String[] NAV_ICONS = {
            IconPaths.SLIDERS, IconPaths.NAV, IconPaths.CAR, IconPaths.SCHOOL,
            IconPaths.PULSE, IconPaths.GEAR, IconPaths.FLAG2,
    };
    /** 导航里「车模」组的下标：点开独立内页（DashSettingsCar，§5.10.1）。 */
    private static final int NAV_CAR = 2;
    /** 设置行高：设计 50，压到 44 才能把分组项装进 540 内容区（见类注释）。 */
    private static final int S_ROW_H = 44;
    private final View[] navRows = new View[NAV_LABELS.length];
    private final IconView[] navIcons = new IconView[NAV_LABELS.length];
    private final TextView[] navLabels = new TextView[NAV_LABELS.length];

    /* 右侧内容区：左侧导航选中的那一组（同一时刻只显示一组）⇄ 车模内页 */
    private FrameLayout mainBox;
    private ScrollView overviewScroll;
    private ScrollView carScroll;
    private DashSettingsCar dashCar;
    /** 右侧头部标题 / 副标（跟随左侧选中的分组刷新）。 */
    private TextView groupTitle;
    private TextView groupSub;
    /** 7 个分组页（下标与 NAV_LABELS 对齐；车模组走独立内页，这一格不用）。 */
    private final LinearLayout[] groupPages = new LinearLayout[NAV_LABELS.length];
    /** 当前选中的左侧分组（回总览时回到它）。 */
    private int activeGroup = 0;
    /** 分组副标（与 NAV_LABELS 一一对应）。 */
    private static final String[] GROUP_SUB = {
            "2 项 · USB 随机播放 / 天气城市",
            "3 项 · 原车导航独立音量 / 高德控制包 / USB 歌词",
            "",
            "1 项 · 常用地址（学校）",
            "4 项 · 飞行日志 / 系统自检 / 无线 ADB / Root 权限",
            "6 项 · 原车系统设置快捷跳转",
            "2 项 · 版本 / 更新记录",
    };
    /** 隐藏回滚入口（§3.5）：连点「版本」5 次的计数。 */
    private int verClicks;
    private long verLastMs;

    /* ---------- 2.0.0 换皮：昼夜极性守卫 ----------
     * 本页的卡片 / 行 / 胶囊全是构造期 new 出来的，颜色（tile / line / tx / tx2 / tx3）在那一刻
     * 就固化进 GradientDrawable 与 TextView 了，而 SettingsPage 是缓存单例：车灯或壁纸模式翻
     * 夜昼后再进设置页，若实例已存在就会停在旧极性。
     *
     * 这里刻意选"重刷颜色"而不是"重建整页"：整页重建要连带重挂 Listener、重绑两个开关的 Prefs
     * 状态、处理 8 个浮层的引用与滚动位置，风险远大于收益；所以只在构造期登记一批「换极性要
     * 重刷」的回调（{@link #themeText} / {@link #themeGlass} / 行内分隔线），极性真的变了才逐条
     * 跑一遍 —— View 树、点击监听、已打开的浮层与当前所在页（总览 / 车模内页）一律不动。
     * 极性没变时只有一次 Boolean 比较，不重刷任何东西。 */
    /** 换极性要重刷的颜色回调（构造期登记）。 */
    private final ArrayList<Runnable> themePaint = new ArrayList<Runnable>();
    /** 上次绘制用的昼夜极性；null = 构造还没走完（此前的可见性回调一律忽略）。 */
    private Boolean paintedNight;
    /** 左侧导航当前高亮项（-1 = 总览）：重刷时按它恢复高亮。 */
    private int navActive = -1;

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) removeCallbacks(healthRefresh);
        else if (paintedNight != null) {
            refreshPolarity();
            refreshAdbState();
            refreshRootDesc();
        }
    }

    /** 极性变了才重刷（见上面字段注释）；只在回页 / 回前台时调。 */
    private void refreshPolarity() {
        boolean night = DashTokens.night();
        if (paintedNight != null && paintedNight.booleanValue() == night) return;
        paintedNight = Boolean.valueOf(night);
        for (int i = 0; i < themePaint.size(); i++) themePaint.get(i).run();
        paintNav(navActive);
        if (dashCar != null) dashCar.applyTheme();   // 车模内页自己有一份极性重刷（只改色，不重读图）
    }

    /** 登记一条「文字色随极性重刷」：tone 0 = tx()、1 = tx2()、2 = tx3()。 */
    private void themeText(final TextView t, final int tone) {
        if (t == null) return;
        themePaint.add(new Runnable() {
            public void run() {
                t.setTextColor(tone == 0 ? DashTokens.tx()
                        : tone == 1 ? DashTokens.tx2() : DashTokens.tx3());
            }
        });
    }

    /** 登记一条「玻璃底随极性重刷」：card = tile + line，否则 tile2 + line2。 */
    private void themeGlass(final View v, final float radius, final boolean card) {
        if (v == null) return;
        themePaint.add(new Runnable() {
            public void run() {
                v.setBackground(Ui.glass(radius,
                        card ? DashTokens.tile() : DashTokens.tile2(),
                        card ? DashTokens.line() : DashTokens.line2()));
            }
        });
    }

    public SettingsPage(Context c) {
        super(c, "设置", "桌面设置 · 系统设置走原车应用");

        LinearLayout wrap = Ui.row(c);
        body.addView(wrap, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* ================= 左：导航 236 宽（§5.10） ================= */
        final FrameLayout navBox = Ui.frame(c);
        navBox.setBackground(Ui.glass(24f, DashTokens.tile(), DashTokens.line()));
        themeGlass(navBox, 24f, true);
        navBox.setPadding(10, 10, 10, 10);
        LinearLayout nav = Ui.col(c);
        navBox.addView(nav, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        for (int i = 0; i < NAV_LABELS.length; i++) {
            final int idx = i;
            LinearLayout r = Ui.row(c);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(14, 0, 14, 0);
            r.setClickable(true);
            r.setFocusable(true);
            r.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    onNavClick(idx);
                }
            });
            IconView ic = Ui.icon(c, NAV_ICONS[i], 20, DashTokens.tx2());
            r.addView(ic, Ui.lpm(20, 20, 0, 0, 0, 12, 0));
            TextView lb = Ui.text(c, NAV_LABELS[i], 15, DashTokens.tx2(), false);
            lb.setSingleLine(true);
            r.addView(lb);
            navIcons[i] = ic;
            navLabels[i] = lb;
            navRows[i] = r;
            nav.addView(r, Ui.lp(LayoutParams.MATCH_PARENT, 50));
        }
        nav.addView(Ui.spacer(c), Ui.lp(0, 0, 1f));
        TextView ver = Ui.text(c, "NiSA Launcher v" + appVersionName() + "\n7 组 · 13 项",
                11.5f, DashTokens.tx3(), false);
        themeText(ver, 2);
        ver.setLineSpacing(0, 1.5f);
        ver.setPadding(14, 8, 14, 6);
        nav.addView(ver, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(navBox, Ui.lp(236, LayoutParams.MATCH_PARENT));

        /* ================= 右：内容区（按左侧导航分 7 组，同一时刻只显示当前选中的一组） ================= */
        mainBox = Ui.frame(c);
        wrap.addView(mainBox, Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 18, 0, 0, 0));

        overviewScroll = new ScrollView(c);
        overviewScroll.setVerticalScrollBarEnabled(false);
        overviewScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout ov = Ui.col(c);
        ov.setPadding(0, 0, 0, 0);
        overviewScroll.addView(ov, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        mainBox.addView(overviewScroll, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        groupTitle = Ui.text(c, NAV_LABELS[0], 22, DashTokens.tx(), true);
        themeText(groupTitle, 0);
        head.addView(groupTitle);
        groupSub = Ui.text(c, GROUP_SUB[0], 13, DashTokens.tx3(), false);
        themeText(groupSub, 2);
        head.addView(groupSub,
                Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
        ov.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, 30));

        /* 分组页容器：7 个子页叠放，只把左侧导航当前选中的那一组设为 VISIBLE。
         * 原来是把 7 张卡片两列铺成一个「总览」，左侧导航点了几乎没反应（像摆设）；
         * 现在左侧点哪组，右侧就只显示哪组。车模组（NAV_CAR）不占这里 —— 点它直接
         * 打开独立内页 DashSettingsCar（§5.10.1）。 */
        LinearLayout groupHost = Ui.col(c);
        ov.addView(groupHost, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 0, 0));
        for (int i = 0; i < NAV_LABELS.length; i++) {
            LinearLayout g = Ui.col(c);
            g.setVisibility(GONE);
            groupPages[i] = g;
            groupHost.addView(g, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }

        /* ---------- 0 桌面 ---------- */
        LinearLayout cDesk = card(c);
        cDesk.addView(cardTitle(c, "桌面"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        swUsb = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                apply(5, on);
            }
        });
        cDesk.addView(sRow(c, "USB 随机播放", sSub(c, "重插 U 盘后保持随机模式"), swUsb,
                new OnClickListener() {
                    public void onClick(View v) {
                        if (swUsb != null) swUsb.performClick();
                    }
                }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        cDesk.addView(weatherRow(c), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        groupPages[0].addView(cDesk, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        /* ---------- 1 导航与媒体 ---------- */
        LinearLayout cNav = card(c);
        cNav.addView(cardTitle(c, "导航与媒体"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        swNaviVol = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                apply(6, on);
            }
        });
        cNav.addView(sRow(c, "原车导航独立音量", sSub(c, "高德播报时，旋钮和音量键调节导航音量"),
                swNaviVol, new OnClickListener() {
                    public void onClick(View v) {
                        if (swNaviVol != null) swNaviVol.performClick();
                    }
                }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        cNav.addView(amapPkgRow(c), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        cNav.addView(usbLyricRow(c), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        groupPages[1].addView(cNav, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        /* ---------- 2 车模：左侧导航点它直接进独立内页（openCarPage），不占分组页 ---------- */

        /* ---------- 3 常用地址 ---------- */
        LinearLayout cAddr = card(c);
        cAddr.addView(cardTitle(c, "常用地址"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        cAddr.addView(customAddrRow(c), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        groupPages[3].addView(cAddr, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        /* ---------- 4 高级 ---------- */
        LinearLayout cAdv = card(c);
        cAdv.addView(cardTitle(c, "高级"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        cAdv.addView(sRow(c, "飞行日志", sSub(c, "开关 · 立即清理 · 日志路径"), sArrow(c),
                new OnClickListener() {
                    public void onClick(View v) {
                        showLogOverlay();
                    }
                }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        cAdv.addView(sRow(c, "系统自检", sSub(c, "5 个车机服务 · 高德 · 天气 · 网络 · 定位"),
                sArrow(c), new OnClickListener() {
                    public void onClick(View v) {
                        showHealthOverlay();
                    }
                }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        swAdb = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                onAdbToggle(v);
            }
        });
        adbDesc = sSub(c, "");
        cAdv.addView(sRow(c, "无线 ADB", adbDesc, swAdb, new OnClickListener() {
            public void onClick(View v) {
                if (swAdb != null) swAdb.performClick();
            }
        }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        /* v2.0.2：Root 权限——点按「检测 root」/ 整行 = 执行 su -c id：
         * 没授权时由 su 管理程序弹窗，允许即完成「获取 root」；结果写副标并 toast。 */
        rootDesc = sSub(c, "");
        refreshRootDesc();
        rootBtn = smallPill(c, "检测 root", new OnClickListener() {
            public void onClick(View v) {
                checkRoot();
            }
        });
        cAdv.addView(sRow(c, "Root 权限", rootDesc, rootBtn, new OnClickListener() {
            public void onClick(View v) {
                checkRoot();
            }
        }, false), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        groupPages[4].addView(cAdv, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        /* ---------- 5 原车设置 ---------- */
        LinearLayout cSys = card(c);
        cSys.addView(cardTitle(c, "系统设置（原车）"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        String[][] pills = {
                {"WLAN / 热点", Settings.ACTION_WIFI_SETTINGS},
                {"蓝牙", Settings.ACTION_BLUETOOTH_SETTINGS},
                {"显示", Settings.ACTION_DISPLAY_SETTINGS},
                {"声音", Settings.ACTION_SOUND_SETTINGS},
                {"时间", Settings.ACTION_DATE_SETTINGS},
                {"行车视频", null},
        };
        LinearLayout pillBox = Ui.col(c);
        pillBox.setPadding(0, 4, 0, 6);
        for (int i = 0; i < pills.length; i += 3) {
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int j = 0; j < 3; j++) {
                int k = i + j;
                row.addView(sysPill(c, pills[k][0], pills[k][1]),
                        Ui.lpm(0, 38, 1f, j == 0 ? 0 : 8, 0, 0, 0));
            }
            pillBox.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, 38,
                    0, 0, i == 0 ? 0 : 8, 0, 0));
        }
        cSys.addView(pillBox, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        groupPages[5].addView(cSys, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        /* ---------- 6 关于 ---------- */
        LinearLayout cAbout = card(c);
        cAbout.addView(cardTitle(c, "关于"), Ui.lp(LayoutParams.MATCH_PARENT, 20));
        cAbout.addView(sRow(c, "版本", sSub(c, "NiSA Launcher v" + appVersionName()), null,
                new OnClickListener() {
                    public void onClick(View v) {
                        tapVersion();
                    }
                }, true), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        cAbout.addView(sRow(c, "查看更新记录", sSub(c, "已打包在 APK 内，离线可看"), sArrow(c),
                new OnClickListener() {
                    public void onClick(View v) {
                        showChangelog();
                    }
                }, false), Ui.lp(LayoutParams.MATCH_PARENT, S_ROW_H));
        groupPages[6].addView(cAbout, Ui.lp(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        refreshCarRowDesc();
        /* 构造走完才允许极性重刷（此前 onVisibilityChanged 一律跳过）。 */
        paintedNight = Boolean.valueOf(DashTokens.night());
        showGroup(activeGroup);
    }

    /* ================= 右侧卡片 / 行 / 胶囊（§5.10 规格） ================= */

    /** 右侧卡片：圆角 24 · --tile 底 + 1px --line 描边 · 内边距 上 10 / 左右 16 / 下 8。 */
    private LinearLayout card(Context c) {
        LinearLayout col = Ui.col(c);
        col.setBackground(Ui.glass(24f, DashTokens.tile(), DashTokens.line()));
        themeGlass(col, 24f, true);
        col.setPadding(16, 10, 16, 8);
        return col;
    }

    /** 组标题（12px --t3）。 */
    private TextView cardTitle(Context c, String s) {
        TextView t = Ui.text(c, s, 12, DashTokens.tx3(), false);
        themeText(t, 2);
        return t;
    }

    /** 行副标（12px --t3 · 单行省略）。 */
    private TextView sSub(Context c, String s) {
        TextView t = Ui.text(c, s, 12, DashTokens.tx3(), false);
        themeText(t, 2);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** 行尾 18px 箭头。 */
    private TextView sArrow(Context c) {
        TextView t = Ui.text(c, "›", 18, DashTokens.tx3(), false);
        themeText(t, 2);
        return t;
    }

    /**
     * 设置行：主标 15px + 副标 12px，右侧开关 46×26 或 18px 箭头。
     *
     * @param right   右侧控件（开关 / 箭头 / null）
     * @param click   整行点击（右侧是开关时传"转发给开关"的 click，让整行都能点）
     * @param divider 行底 1px 分隔线（同一张卡多行时，非末行传 true）
     */
    private FrameLayout sRow(Context c, String title, TextView sub, View right,
                             OnClickListener click, boolean divider) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout texts = Ui.col(c);
        TextView t = Ui.text(c, title, 15, DashTokens.tx(), false);
        themeText(t, 0);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        texts.addView(sub, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        if (right != null) {
            r.addView(right, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, 12, 0, 0, 0));
        }

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (divider) {
            final View line = new View(c);
            line.setBackgroundColor(DashTokens.line2());
            themePaint.add(new Runnable() {
                public void run() {
                    line.setBackgroundColor(DashTokens.line2());
                }
            });
            box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        }
        if (click != null) {
            box.setClickable(true);
            box.setFocusable(true);
            box.setOnClickListener(click);
        }
        return box;
    }

    /** 原车设置胶囊：38 高 / 圆角 19 / tile2 底 + line2 描边 / 13px（§5.10）。 */
    private TextView sysPill(Context c, String label, final String action) {
        TextView t = Ui.text(c, label, 13, DashTokens.tx2(), false);
        themeText(t, 1);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(Ui.glass(19f, DashTokens.tile2(), DashTokens.line2()));
        themeGlass(t, 19f, false);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (action == null) {
                    /* 行车视频：保留原车的免责确认提示（不直接跳转）。 */
                    if (listener != null) listener.toast("行车视频需在系统设置里确认免责");
                    return;
                }
                try {
                    Intent i = new Intent(action);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(i);
                } catch (Throwable t) {
                    if (listener != null) listener.toast("本机没有这个设置页");
                }
            }
        });
        return t;
    }

    /** 行尾小胶囊按钮（v2.0.2：高级 → Root 权限的「检测 root」）：14 圆角 · accSoft 底 · acc2 字。 */
    private TextView smallPill(Context c, String label, OnClickListener l) {
        final TextView t = Ui.text(c, label, 12.5f, DashTokens.acc2(), false);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(14, 6, 14, 6);
        t.setBackground(Ui.glass(14f, DashTokens.accSoft(), 0));
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(l);
        themePaint.add(new Runnable() {
            public void run() {
                t.setTextColor(DashTokens.acc2());
                t.setBackground(Ui.glass(14f, DashTokens.accSoft(), 0));
            }
        });
        return t;
    }

    /* ================= 右侧内容切换：分组页 ⇄ 车模内页（§5.10.1） ================= */

    private void onNavClick(int idx) {
        if (idx == NAV_CAR) {
            openCarPage();
            return;
        }
        showGroup(idx);
    }

    /** 右侧切到左侧导航选中的那一组：只显示这一组的卡片，标题 / 副标 / 高亮同步。 */
    private void showGroup(int idx) {
        if (idx < 0 || idx >= groupPages.length || idx == NAV_CAR) idx = 0;
        activeGroup = idx;
        for (int i = 0; i < groupPages.length; i++) {
            if (groupPages[i] != null) {
                groupPages[i].setVisibility(i == idx ? VISIBLE : GONE);
            }
        }
        if (groupTitle != null) Ui.setText(groupTitle, NAV_LABELS[idx]);
        if (groupSub != null) Ui.setText(groupSub, idx < GROUP_SUB.length ? GROUP_SUB[idx] : "");
        if (overviewScroll != null) {
            overviewScroll.setVisibility(VISIBLE);
            overviewScroll.scrollTo(0, 0);
        }
        if (carScroll != null) carScroll.setVisibility(GONE);
        paintNav(idx);
    }

    /** 打开「设置 · 车模」内页（DashSettingsCar，车模组高亮）。 */
    private void openCarPage() {
        if (dashCar == null) {
            Context c = getContext();
            dashCar = new DashSettingsCar(c, prefs != null ? prefs
                    : new Prefs(c.getApplicationContext()));
            dashCar.setListener(new DashSettingsCar.Listener() {
                public void onCarChanged() {
                    refreshCarRowDesc();
                    if (listener != null) listener.onCarModelChanged();
                }

                public void onToast(String msg) {
                    if (listener != null) listener.toast(msg);
                }

                public void onPickImage(boolean night) {
                    carSlotNight = night;
                    openCarFilePicker();
                }

                public void onBack() {
                    showOverview();
                }
            });
            carScroll = new ScrollView(c);
            carScroll.setVerticalScrollBarEnabled(false);
            carScroll.setOverScrollMode(OVER_SCROLL_NEVER);
            /* 内页自身按 540 高排（正好是 Page 内容区高度，差一点时靠外层 ScrollView 兜底）。 */
            carScroll.addView(dashCar, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, 540));
            carScroll.setVisibility(GONE);
            mainBox.addView(carScroll, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        dashCar.refresh();
        overviewScroll.setVisibility(GONE);
        carScroll.setVisibility(VISIBLE);
        paintNav(NAV_CAR);
    }

    /** 回设置总览（车模内页的「‹ 全部设置」）→ 回到之前选中的左侧分组。 */
    private void showOverview() {
        showGroup(activeGroup);
        refreshCarRowDesc();
    }

    /** 左侧导航高亮（0..6 = 对应分组 / NAV_CAR 表示正在车模内页）。 */
    private void paintNav(int active) {
        navActive = active;
        for (int i = 0; i < navRows.length; i++) {
            boolean on = i == active;
            if (navRows[i] != null) {
                if (on) navRows[i].setBackground(Ui.glass(16f, DashTokens.accSoft(), 0));
                else navRows[i].setBackground(null);
            }
            if (navIcons[i] != null) {
                navIcons[i].setColor(on ? DashTokens.acc2() : DashTokens.tx2());
            }
            if (navLabels[i] != null) {
                navLabels[i].setTextColor(on ? DashTokens.acc2() : DashTokens.tx2());
            }
        }
    }

    /** 「车模」组行副标：已上传几张 + 纯黑底去背开关状态（设计稿文案）。 */
    private void refreshCarRowDesc() {
        if (carRowDesc == null) return;
        Context app = getContext().getApplicationContext();
        int n = 0;
        try {
            if (CarModelStore.hasCustom(app, false)) n++;
            if (CarModelStore.hasCustom(app, true)) n++;
        } catch (Throwable ignored) {
        }
        boolean keying = prefs != null && prefs.getCarKeying();
        Ui.setText(carRowDesc, (n == 0 ? "未上传，使用内置车模" : "已上传 " + n + " 张")
                + " · 纯黑底自动去背 " + (keying ? "开" : "关"));
    }

    /**
     * §3.5 隐藏回滚入口：连点「版本」5 次，在驾驶舱（homePage=3）与旧极简页（homePage=2）之间切。
     * 落盘后由 {@code HomeActivity.syncHomePageFromPrefs()} 在回桌面 / 回前台时对齐。
     */
    private void tapVersion() {
        long now = SystemClock.elapsedRealtime();
        if (now - verLastMs > 2500L) verClicks = 0;
        verLastMs = now;
        verClicks++;
        if (verClicks < 5) return;
        verClicks = 0;
        if (prefs == null) return;
        int next = prefs.getHomePage() == 3 ? 2 : 3;
        prefs.setHomePage(next);
        if (listener != null) {
            listener.toast(next == 3 ? "已切回驾驶舱主页（回桌面 / 重启后生效）"
                    : "已切回旧极简主页（回桌面 / 重启后生效）");
        }
    }

    /* ================= 高级：飞行日志 / 系统自检 浮层 ================= */

    /** 高级 · 飞行日志浮层（开关 / 立即清理 / 路径）。 */
    private void showLogOverlay() {
        dismissLogOverlay();
        dismissHealthOverlay();
        final Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissLogOverlay();
            }
        });

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "飞行日志", 20, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissLogOverlay();
            }
        });
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        final FlightLog fl = FlightLog.get(c.getApplicationContext());
        final TextView logBtn = Ui.text(c, "", 14, Palette.TX, true);
        logBtn.setBackground(Ui.chip());
        logBtn.setPadding(18, 11, 18, 11);
        logBtn.setGravity(Gravity.CENTER);
        logBtn.setText(logLabel(fl));
        logBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                boolean en = !fl.isLogEnabled();
                fl.setLogEnabled(en);
                logBtn.setText(logLabel(fl));
                if (listener != null) {
                    listener.toast(en ? "日志已开启（恢复 U 盘镜像）" : "日志已关闭（停写 + 停镜像）");
                }
            }
        });
        col.addView(logBtn, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 14, 0, 0));

        LinearLayout logRow = Ui.row(c);
        logRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView clean = Ui.text(c, "立即清理全部日志", 13, Palette.TX, false);
        clean.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        clean.setPadding(14, 8, 14, 8);
        clean.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                fl.cleanNow();
                if (listener != null) listener.toast("车机与 U 盘日志已清理");
            }
        });
        logRow.addView(clean);
        TextView logHint = Ui.text(c, "默认关闭，排查问题时再打开", 11, Palette.TX, false);
        logHint.setAlpha(0.45f);
        logRow.addView(logHint, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));
        col.addView(logRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 0, 0));

        TextView logPath = Ui.text(c, "日志位置：U 盘 / nisalog / log-<日期>.txt（14 天自动清理）",
                11, Palette.TX, false);
        logPath.setAlpha(0.4f);
        logPath.setLineSpacing(0, 1.5f);
        col.addView(logPath, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 8, 0, 0));

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
        logOverlay = scrim;
    }

    private void dismissLogOverlay() {
        if (logOverlay == null) return;
        ViewGroup p = (ViewGroup) logOverlay.getParent();
        if (p != null) p.removeView(logOverlay);
        logOverlay = null;
    }

    /**
     * 高级 · 系统自检浮层：5 个车机 Binder + 高德 / 天气 / 网络 / 定位 / 日志，3 秒刷新。
     * 车机上没有 adb、没有 logcat，打叉的那一行就是断掉的那条链路。
     */
    private void showHealthOverlay() {
        dismissHealthOverlay();
        dismissLogOverlay();
        final Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissHealthOverlay();
            }
        });

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "系统自检", 20, Palette.TX, true));
        TextView hint0 = Ui.text(c, "每 30 秒自动巡检，服务重启后会自动重连", 11, Palette.TX, false);
        hint0.setAlpha(0.45f);
        head.addView(hint0, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissHealthOverlay();
            }
        });
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(c);
        list.setPadding(0, 0, 0, 8);
        sv.addView(list, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        healthBinder = new TextView[Health.BINDERS.length];
        for (int i = 0; i < Health.BINDERS.length; i++) {
            healthBinder[i] = healthRow(c, list, Health.BINDERS[i].label);
        }
        healthAmap = healthRow(c, list, "高德导航");
        healthWeather = healthRow(c, list, "天气");
        healthNet = healthRow(c, list, "网络");
        healthGps = healthRow(c, list, "定位");
        healthLog = healthRow(c, list, "飞行日志");

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
        healthOverlay = scrim;
        refreshHealth();
        removeCallbacks(healthRefresh);
        postDelayed(healthRefresh, 3000);
    }

    private void dismissHealthOverlay() {
        removeCallbacks(healthRefresh);
        if (healthOverlay == null) return;
        ViewGroup p = (ViewGroup) healthOverlay.getParent();
        if (p != null) p.removeView(healthOverlay);
        healthOverlay = null;
    }

    /* ---------- 设置行：气象 / 高德包 / 常用地址 / USB 歌词 ---------- */

    /** 天气行：副标显示当前城市/数据状态（setWeatherState 喂），点开选城市浮层。 */
    private View weatherRow(Context c) {
        weaDesc = sSub(c, "自动定位");
        return sRow(c, "天气城市", weaDesc, sArrow(c), new OnClickListener() {
            public void onClick(View v) {
                showCityPicker();
            }
        }, false);
    }

    /**
     * 高德控制包选择行（v-custom）。
     * 决定「×结束导航 / 回家 / 去公司 / 压后台」广播发给哪个高德包，
     * 同时「打开高德 / 导航入口」也拉起同一个包，避免控制与显示割裂。
     */
    private View amapPkgRow(Context c) {
        amapPkgDesc = sSub(c, "");
        return sRow(c, "高德控制包", amapPkgDesc, sArrow(c), new OnClickListener() {
            public void onClick(View v) {
                showAmapPkgPicker();
            }
        }, true);
    }

    /** 常用地址行：副标显示名称 + 坐标状态，点开编辑浮层（§5.11，行为沿用）。 */
    private View customAddrRow(Context c) {
        customAddrDesc = sSub(c, "未设置");
        return sRow(c, "学校（第三个快捷按钮）", customAddrDesc, sArrow(c),
                new OnClickListener() {
                    public void onClick(View v) {
                        showCustomAddrEditor();
                    }
                }, false);
    }

    /** USB 歌词入口（保留 v2.9.19 整合的手动选词/偏移浮层入口），放进「导航与媒体」组。 */
    private View usbLyricRow(Context c) {
        usbLyricDesc = sSub(c, "播放 USB 音乐后自动匹配同名 .lrc");
        return sRow(c, "USB 歌词", usbLyricDesc, sArrow(c), new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenUsbLyrics();
            }
        }, false);
    }

    /**
     * 清空**全部 10 个**用户色槽位（v2.5.8「恢复默认」的同一段逻辑）。
     *
     * <p>2.0.0 起设置页不再暴露色板 UI（§5.10 删项），但 {@code HomeActivity} 的调试入口
     * {@code --ez resetColors true} 仍调这个方法，所以保留（无 UI 入口，只清数据）。
     */
    public void resetAllColors() {
        if (prefs == null) return;
        int[] zero = new int[10];
        prefs.setUserColors(zero);
        Palette.loadUserColors(zero);
        if (listener != null) {
            listener.onColorsChanged();
            listener.toast("已恢复默认配色");
        }
    }
    private static String logLabel(FlightLog fl) {
        return "飞行日志：" + (fl.isLogEnabled() ? "开" : "关");
    }

    /** 副标题：显示当前选中的包名（去掉 com.autonavi. 前缀，短一点）。 */
    private void refreshAmapPkgDesc() {
        if (amapPkgDesc == null) return;
        String pkg = prefs == null ? Prefs.AMAP_PKG_OFFICIAL : prefs.getAmapPkg();
        String shortName = pkg.equals(Prefs.AMAP_PKG_OFFICIAL) ? "官方包" : pkg;
        amapPkgDesc.setText("控制目标：" + shortName);
    }

    /** 扫描设备上已安装的高德车机包（含官方包），供点选。 */
    private java.util.ArrayList<String> installedAmapPkgs() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        out.add(Prefs.AMAP_PKG_OFFICIAL);   // 官方包永远置顶
        try {
            java.util.List<PackageInfo> all = getContext().getPackageManager()
                    .getInstalledPackages(0);
            for (PackageInfo pi : all) {
                String p = pi.packageName;
                if (p == null || out.contains(p)) continue;
                String low = p.toLowerCase(java.util.Locale.US);
                if (low.contains("autonavi") || low.contains("amap")) {
                    out.add(p);
                }
            }
        } catch (Throwable t) {
        }
        return out;
    }

    /** 高德控制包选择浮层（内嵌 View，车机上 Dialog 会渲染成黑块）。 */
    private void showAmapPkgPicker() {
        dismissAmapPicker();
        dismissCustomAddrEditor();
        final Context c = getContext();
        final java.util.ArrayList<String> pkgs = installedAmapPkgs();

        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissAmapPicker();
            }
        });

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "高德控制包", 20, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissAmapPicker();
            }
        });
        head.addView(close, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView hint = Ui.text(c, "选择「×结束导航 / 回家 / 公司 / 压后台」作用于哪个高德包；打开高德入口也会拉起该包。",
                11, Palette.TX, false);
        hint.setAlpha(0.45f);
        hint.setLineSpacing(0, 1.4f);
        col.addView(hint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = Ui.col(c);
        sv.addView(list, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        final String current = prefs == null ? Prefs.AMAP_PKG_OFFICIAL : prefs.getAmapPkg();
        PackageManager pm = c.getPackageManager();
        for (int i = 0; i < pkgs.size(); i++) {
            final String pkg = pkgs.get(i);
            String label = pkg.equals(Prefs.AMAP_PKG_OFFICIAL) ? "官方高德车机版" : pkg;
            try {
                android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence l = pm.getApplicationLabel(ai);
                if (l != null && l.length() > 0) label = l.toString();
            } catch (Throwable ignored) {
            }
            final boolean selected = pkg.equals(current);
            LinearLayout item = Ui.row(c);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(16, 14, 16, 14);
            item.setBackground(Ui.glass(12f, selected ? 0x3D4DA3FF : 0x0FFFFFFF,
                    selected ? Palette.ACC : 0x28FFFFFF));
            TextView name = Ui.text(c, label, 15, Palette.TX, selected);
            item.addView(name, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
            TextView pk = Ui.text(c, pkg, 11, Palette.TX2, false);
            pk.setAlpha(0.6f);
            item.addView(pk, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, 12, 0, 0, 0));
            if (selected) {
                TextView tick = Ui.text(c, "\u2713", 16, Palette.ACC, true);
                item.addView(tick, Ui.lpm(LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT, 0, 12, 0, 0, 0));
            }
            item.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (prefs != null) {
                        prefs.setAmapPkg(pkg);
                        refreshAmapPkgDesc();
                        if (listener != null) listener.toast("高德控制包已切换：" + pkg);
                    }
                    dismissAmapPicker();
                }
            });
            list.addView(item, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 0 : 8, 0, 0));
        }

        TextView empty = Ui.text(c, "未检测到其它高德包。装好其它高德车机版后再进来选择即可。",
                11, Palette.TX2, false);
        empty.setAlpha(0.5f);
        list.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 14, 0, 0));

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        amapOverlay = scrim;
    }

    private void dismissAmapPicker() {
        if (amapOverlay == null) return;
        ViewGroup root = (ViewGroup) amapOverlay.getParent();
        if (root != null) root.removeView(amapOverlay);
        amapOverlay = null;
    }

    /* ==================== v1.1.2：从存储选择自定义车模图片 ==================== */

    private static final String[] CAR_IMG_EXT = {".jpg", ".jpeg", ".png", ".webp", ".bmp"};

    private static boolean isCarImage(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.US);
        for (String e : CAR_IMG_EXT) {
            if (n.endsWith(e)) return true;
        }
        return false;
    }

    /** 文件选择浮层（逐层浏览 + 自动扫描 U 盘/车机；点图片直接导入并应用）。 */
    private void openCarFilePicker() {
        dismissCarFilePicker();
        final Context c = getContext();
        carImporting = false;
        carFileDir = null;
        carFileToken++;

        FrameLayout root = Ui.frame(c);
        root.setBackgroundColor(0xF2080B12);
        root.setPadding(28, 76, 28, 28 + DOCK_SPACE);
        root.setClickable(true);

        LinearLayout col = Ui.col(c);
        root.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView up = Ui.text(c, "返回上级", 13, Palette.TX, false);
        up.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        up.setPadding(14, 8, 14, 8);
        up.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (carFileDir == null) return;
                File parent = carFileDir.getParentFile();
                if (parent != null && parent.canRead()) openCarDir(parent);
            }
        });
        head.addView(up);

        carFilePath = Ui.text(c, "", 14, Palette.TX, true);
        carFilePath.setSingleLine(true);
        carFilePath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        head.addView(carFilePath, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));

        TextView close = Ui.text(c, "关闭", 13, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(14, 8, 14, 8);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissCarFilePicker();
            }
        });
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout quick = Ui.row(c);
        TextView scan = Ui.text(c, "自动扫描 U 盘/车机", 11, Palette.TX, true);
        scan.setBackground(Ui.glass(999f, 0x334DA3FF, Palette.ACC));
        scan.setPadding(14, 7, 14, 7);
        scan.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                startCarScan();
            }
        });
        quick.addView(scan, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 0, 8, 0));
        String[][] shortcuts = {
                {"相册", "/sdcard/Pictures"},
                {"相机", "/sdcard/DCIM"},
                {"下载", "/sdcard/Download"},
                {"存储根目录", "/sdcard"},
                {"U 盘", WallpaperPage.udiskRoot()},
        };
        for (String[] s : shortcuts) {
            if (s[1] == null || !new File(s[1]).isDirectory()) continue;
            final String dir = s[1];
            TextView t = Ui.text(c, s[0], 11, Palette.TX, false);
            t.setBackground(Ui.glass(999f, 0x14FFFFFF, 0x1AFFFFFF));
            t.setPadding(14, 7, 14, 7);
            t.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    openCarDir(new File(dir));
                }
            });
            quick.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 0, 8, 0));
        }
        col.addView(quick, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 12, 0, 0));

        TextView hint = Ui.text(c,
                "选一张图片作为「" + carSlotLabel() + "」：PNG / JPG / WebP / BMP，透明背景效果最好，纯黑底会按"
                        + "「纯黑底自动去背」开关抠成透明；导入后复制到车机内部存储，拔 U 盘不影响。",
                11, Palette.TX, false);
        hint.setAlpha(0.5f);
        col.addView(hint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 0, 0));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        carFileList = Ui.col(c);
        carFileList.setPadding(0, 12, 0, 24);
        sv.addView(carFileList, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        ViewGroup hostRoot = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        hostRoot.addView(root, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        carFileOverlay = root;

        if (hasStoragePerm()) {
            startCarScan();
        } else {
            showCarPermPanel();
            ensureCarStorage(null);
        }
    }

    private void dismissCarFilePicker() {
        carFileToken++;
        carFileDir = null;
        carPermPending = null;
        carPermShown = false;
        if (carFileOverlay == null) return;
        ViewGroup p = (ViewGroup) carFileOverlay.getParent();
        if (p != null) p.removeView(carFileOverlay);
        carFileOverlay = null;
        carFileList = null;
        carFilePath = null;
    }

    /* ---------- 存储权限（与壁纸页同一套流程，各自请求码） ---------- */

    private boolean hasStoragePerm() {
        try {
            if (Build.VERSION.SDK_INT < 23) return true;
            Object r = getContext().getClass()
                    .getMethod("checkSelfPermission", String.class)
                    .invoke(getContext(), Manifest.permission.READ_EXTERNAL_STORAGE);
            return r instanceof Integer
                    && ((Integer) r).intValue() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean requestStoragePermission(Activity act) {
        if (act == null) return false;
        try {
            java.lang.reflect.Method m = Activity.class.getMethod("requestPermissions",
                    String[].class, int.class);
            m.invoke(act, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_CAR_STORAGE);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private Activity activity() {
        Context c = getContext();
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private void ensureCarStorage(Runnable then) {
        if (hasStoragePerm()) {
            carPermShown = false;
            if (then != null) then.run();
            return;
        }
        carPermPending = then;
        if (requestStoragePermission(activity())) return;
        showCarPermPanel();
    }

    /** HomeActivity 转发系统授权结果。 */
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_CAR_STORAGE) return;
        boolean ok = hasStoragePerm()
                || (grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED);
        if (ok) {
            carPermShown = false;
            Runnable r = carPermPending;
            carPermPending = null;
            if (r != null) r.run();
            else if (carFileOverlay != null) startCarScan();
        } else {
            showCarPermPanel();
        }
    }

    /** HomeActivity.onResume 调：从系统设置授权后返回，自动继续刚才的操作。 */
    public void onHostResume() {
        /* 换皮：回前台也对一次极性（车灯可能在后台变了）。极性没变时只是一次比较。 */
        if (paintedNight != null) refreshPolarity();
        /* 从系统设置 / Wi-Fi 页回来：网络 IP 可能变了，刷新无线 ADB 副标。 */
        refreshAdbState();
        refreshRootDesc();
        if (!carPermShown || carFileOverlay == null || !hasStoragePerm()) return;
        carPermShown = false;
        carPermPending = null;
        if (carFileDir != null) openCarDir(carFileDir);
        else startCarScan();
    }

    private void openAppSettings() {
        if (listener != null) listener.toast("请在系统设置 → 应用 → NiSA桌面 中开启存储权限");
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getContext().getPackageName(), null));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void showCarPermPanel() {
        if (carFileList == null) return;
        carPermShown = true;
        if (carFilePath != null) carFilePath.setText("需要「存储」权限");
        carFileList.removeAllViews();
        final Context c = getContext();
        TextView msg = Ui.text(c,
                "读取相册、下载、车机存储和 U 盘里的图片作为车模，需要允许 NiSA 桌面访问「存储 / 照片和媒体」。\n"
                        + "点下面按钮授权；若系统不再弹窗，请到应用详情里手动开启后返回本页。",
                13, Palette.TX, false);
        msg.setAlpha(0.8f);
        msg.setLineSpacing(0, 1.5f);
        carFileList.addView(msg, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 16, 10, 10));

        TextView grant = Ui.text(c, "授予存储权限", 14, Palette.TX, true);
        grant.setGravity(Gravity.CENTER);
        grant.setPadding(20, 12, 20, 12);
        grant.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        grant.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (!requestStoragePermission(activity())) {
                    openAppSettings();
                }
            }
        });
        carFileList.addView(grant, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 10, 4));

        TextView settings = Ui.text(c, "去系统设置授权", 13, Palette.TX, false);
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(20, 11, 20, 11);
        settings.setBackground(Ui.glass(12f, 0x14FFFFFF, 0x33FFFFFF));
        settings.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                openAppSettings();
            }
        });
        carFileList.addView(settings, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 10, 4));

        TextView recheck = Ui.text(c, "已授权，重新扫描", 13, Palette.ACC, true);
        recheck.setGravity(Gravity.CENTER);
        recheck.setPadding(20, 11, 20, 11);
        recheck.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (!hasStoragePerm()) {
                    if (listener != null) listener.toast("尚未获得存储权限，请点上方按钮授权");
                    return;
                }
                carPermShown = false;
                carFileDir = null;
                startCarScan();
            }
        });
        carFileList.addView(recheck, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 10, 4));
    }

    /* ---------- 自动扫描 U 盘 / 车机 ---------- */

    private void startCarScan() {
        if (!hasStoragePerm()) {
            showCarPermPanel();
            ensureCarStorage(null);
            return;
        }
        final int token = ++carFileToken;
        carFileDir = null;
        if (carFilePath != null) carFilePath.setText("自动扫描（" + carSlotLabel() + "）：U 盘 + 车机");
        if (carFileList == null) return;
        carFileList.removeAllViews();
        final Context c = getContext();
        TextView loading = Ui.text(c, "正在扫描 U 盘和车机上的图片…", 13, Palette.TX, false);
        loading.setAlpha(0.7f);
        carFileList.addView(loading, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 16, 0, 0));
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                final List<File> found = scanCarImages(app, token);
                post(new Runnable() {
                    public void run() {
                        if (token != carFileToken || carFileOverlay == null || carFileList == null) return;
                        showCarScanResults(found);
                    }
                });
            }
        }, "car-scan").start();
    }

    /** 扫描 U 盘 + 车机常见目录里的图片（深度/数量受限，不把整盘翻一遍）。 */
    private List<File> scanCarImages(Context ctx, int token) {
        LinkedHashMap<String, File> out = new LinkedHashMap<String, File>();
        String usb = WallpaperPage.udiskRoot();
        ArrayList<String> roots = new ArrayList<String>();
        ArrayList<Integer> depths = new ArrayList<Integer>();
        if (usb != null) {
            roots.add(usb);
            depths.add(4);
        }
        String[] carDirs = {"/sdcard/Pictures", "/sdcard/DCIM", "/sdcard/Download",
                "/sdcard/Images", "/sdcard", "/mnt/sdcard/Pictures"};
        for (String p : carDirs) {
            if (new File(p).isDirectory() && !roots.contains(p)) {
                roots.add(p);
                depths.add(p.equals("/sdcard") ? 2 : 4);
            }
        }
        int[] visited = {0};
        for (int i = 0; i < roots.size() && out.size() < CAR_SCAN_MAX; i++) {
            if (token != carFileToken) break;
            walkCarImages(new File(roots.get(i)), 0, depths.get(i), out, usb, visited, token);
        }
        return new ArrayList<File>(out.values());
    }

    private void walkCarImages(File dir, int depth, int maxDepth,
                               LinkedHashMap<String, File> out, String usb,
                               int[] visited, int token) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth
                || visited[0] >= CAR_SCAN_VISITED || out.size() >= CAR_SCAN_MAX) {
            return;
        }
        File[] fs;
        try {
            fs = dir.listFiles();
        } catch (Throwable t) {
            return;
        }
        if (fs == null) return;
        for (File f : fs) {
            if (token != carFileToken || visited[0] >= CAR_SCAN_VISITED
                    || out.size() >= CAR_SCAN_MAX) {
                break;
            }
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (n.equalsIgnoreCase("Android") || n.equalsIgnoreCase("LOST.DIR")
                        || n.equalsIgnoreCase("System Volume Information")
                        || n.equalsIgnoreCase("nisalog")) {
                    continue;
                }
                walkCarImages(f, depth + 1, maxDepth, out, usb, visited, token);
                continue;
            }
            visited[0]++;
            if (!isCarImage(n)) continue;
            long len = f.length();
            if (len <= 0 || len > 20L * 1024 * 1024) continue;
            String path;
            try {
                path = f.getCanonicalPath();
            } catch (Throwable t) {
                path = f.getAbsolutePath();
            }
            if (out.containsKey(path)) continue;
            /* 只收能解出宽高的真实图片（过滤改后缀的假图）。 */
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try {
                BitmapFactory.decodeFile(path, o);
            } catch (Throwable t) {
                continue;
            }
            if (o.outWidth < 32 || o.outHeight < 32) continue;
            out.put(path, f);
        }
    }

    private void showCarScanResults(List<File> found) {
        if (carFileList == null) return;
        carFileList.removeAllViews();
        Context c = getContext();
        if (found.isEmpty()) {
            if (carFilePath != null) carFilePath.setText("自动扫描：没有找到图片");
            TextView t = Ui.text(c,
                    "没有找到可读取的图片。\n可点上面的「相册 / 相机 / 下载 / U 盘」手动浏览。",
                    13, Palette.TX, false);
            t.setAlpha(0.7f);
            t.setLineSpacing(0, 1.5f);
            carFileList.addView(t, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 16, 0, 0));
            return;
        }
        if (carFilePath != null) {
            carFilePath.setText("找到 " + found.size() + " 张图片 · 点按导入到" + carSlotLabel());
        }
        int perRow = 4;
        for (int i = 0; i < found.size(); i += perRow) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < perRow; j++) {
                int k = i + j;
                if (k < found.size()) {
                    row.addView(carScanCell(c, found.get(k)),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 10, 0, 0, 10));
                } else {
                    row.addView(Ui.spacer(c),
                            Ui.lpm(0, 1, 1f, j == 0 ? 0 : 10, 0, 0, 10));
                }
            }
            carFileList.addView(row, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    private View carScanCell(Context c, final File item) {
        final String path = item.getAbsolutePath();
        LinearLayout cell = Ui.col(c);
        cell.setPadding(8, 8, 8, 8);
        cell.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));

        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(0x22000000);
        iv.setPadding(4, 4, 4, 4);
        loadCarThumb(iv, path);
        cell.addView(iv, Ui.lp(LayoutParams.MATCH_PARENT, 120));

        TextView name = Ui.text(c, item.getName(), 11, Palette.TX, false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        cell.addView(name, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 6, 0, 0));
        TextView meta = Ui.text(c, "点按导入", 9, Palette.ACC, true);
        cell.addView(meta);

        cell.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                importCarFrom(path);
            }
        });
        return cell;
    }

    /** 缩略图后台降采样加载（目标高 ~200px），避免大图把列表拖卡。 */
    private void loadCarThumb(final ImageView iv, final String path) {
        iv.setTag(path);
        CAR_THUMBS.execute(new Runnable() {
            public void run() {
                BitmapFactory.Options b = new BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                try {
                    BitmapFactory.decodeFile(path, b);
                } catch (Throwable ignored) {
                }
                int s = 1;
                int max = Math.max(b.outWidth, b.outHeight);
                while (max / s > 400) s *= 2;
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = s;
                android.graphics.Bitmap bmp = null;
                try {
                    bmp = BitmapFactory.decodeFile(path, o);
                } catch (Throwable ignored) {
                }
                final android.graphics.Bitmap result = bmp;
                post(new Runnable() {
                    public void run() {
                        if (result != null && path.equals(iv.getTag())) iv.setImageBitmap(result);
                    }
                });
            }
        });
    }

    /* ---------- 目录浏览（手动换目录） ---------- */

    private void openCarDir(final File dir) {
        if (dir == null || !dir.isDirectory()) return;
        if (!hasStoragePerm()) {
            ensureCarStorage(new Runnable() {
                public void run() {
                    openCarDir(dir);
                }
            });
            return;
        }
        carPermShown = false;
        carFileToken++;
        carFileDir = dir;
        if (carFilePath != null) carFilePath.setText(dir.getAbsolutePath());
        if (carFileList == null) return;
        carFileList.removeAllViews();
        Context c = getContext();

        File[] fs = dir.listFiles();
        if (fs == null) {
            carFileList.addView(Ui.text(c, "无法读取该目录（存储权限不足或目录不可访问）",
                            13, Palette.TX, false),
                    Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 16, 0, 0));
            return;
        }
        List<File> dirs = new ArrayList<File>();
        List<File> imgs = new ArrayList<File>();
        int shown = 0;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                dirs.add(f);
            } else if (isCarImage(n) && shown < 300) {
                imgs.add(f);
                shown++;
            }
        }
        Comparator<File> byName = new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        Collections.sort(dirs, byName);
        Collections.sort(imgs, byName);

        if (dirs.isEmpty() && imgs.isEmpty()) {
            carFileList.addView(Ui.text(c, "此目录没有图片，可用「返回上级」换目录",
                            13, Palette.TX, false),
                    Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 16, 0, 0));
            return;
        }
        for (final File d : dirs) {
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));
            row.setPadding(16, 11, 16, 11);
            row.addView(Ui.icon(c, IconPaths.FOLDER, 18, Palette.TX),
                    Ui.lpm(18, 18, 0, 0, 0, 10, 0));
            row.addView(Ui.text(c, d.getName(), 13, Palette.TX, false));
            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    openCarDir(d);
                }
            });
            carFileList.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 6, 4, 0, 0));
        }
        for (final File f : imgs) {
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(12, 8, 12, 8);
            row.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x14FFFFFF));

            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setBackgroundColor(0x22000000);
            loadCarThumb(iv, f.getAbsolutePath());
            row.addView(iv, Ui.lp(84, 52));

            TextView name = Ui.text(c, f.getName(), 13, Palette.TX, false);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            row.addView(name, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 12, 0, 0, 0));
            row.addView(Ui.text(c, "点按导入", 11, Palette.ACC, true));
            final String path = f.getAbsolutePath();
            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    importCarFrom(path);
                }
            });
            carFileList.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 6, 4, 0, 0));
        }
    }

    /** 当前选图目标槽的显示名（选图浮层的提示都带上，防"传错槽"看不出来）。 */
    private String carSlotLabel() {
        return carSlotNight ? "夜间车模 car_night.png" : "白天车模 car_day.png";
    }

    /* ---------- 导入并应用（2.0.0：昼 / 夜双槽 + 去背开关） ---------- */

    /**
     * 选好的图片 → 后台线程导入到对应槽位（{@code car_day.png} / {@code car_night.png}）。
     *
     * <p>走 {@link CarModelStore#importImageEx}（4 参版）才能拿到 {@code ImportResult}：
     * {@code keyingFallback} = 去背判定不是纯黑底，已按原样保存 —— 这句话必须弹给用户，
     * store 自己不弹 toast。槽位键（CAR_CUSTOM_DAY / NIGHT）与缓存失效都由 store 内部写好，
     * 这里只负责切档（不切 CAR_CUSTOM 的话 {@code load()} 仍走内置图，看着像"导入没生效"）
     * + 刷新预览 + 通知主页重载车模。
     */
    private void importCarFrom(final String path) {
        if (carImporting) {
            if (listener != null) listener.toast("正在导入，请稍等");
            return;
        }
        carImporting = true;
        final Context app = getContext().getApplicationContext();
        final boolean night = carSlotNight;
        final boolean keying = prefs != null && prefs.getCarKeying();
        if (listener != null) listener.toast("正在导入" + (night ? "夜间" : "白天") + "车模…");
        new Thread(new Runnable() {
            public void run() {
                final CarModelStore.ImportResult r;
                try {
                    r = CarModelStore.importImageEx(app, path, night, keying);
                } catch (Throwable t) {
                    post(new Runnable() {
                        public void run() {
                            carImporting = false;
                            if (listener != null) {
                                listener.toast("导入失败：图片无法读取或写入车机存储");
                            }
                        }
                    });
                    return;
                }
                post(new Runnable() {
                    public void run() {
                        carImporting = false;
                        if (r == null || r.file == null) {
                            /* 失败不覆盖旧图：store 返回 null 时槽位文件没动过。 */
                            if (listener != null) {
                                listener.toast("导入失败：图片无法读取或写入车机存储");
                            }
                            return;
                        }
                        dismissCarFilePicker();
                        if (prefs != null) prefs.setCarModel(Prefs.CAR_CUSTOM);
                        CarModelStore.invalidateCustom();
                        refreshCarRowDesc();
                        if (dashCar != null) dashCar.refresh();
                        if (listener != null) {
                            listener.onCarModelChanged();
                            if (r.keyingFallback) {
                                listener.toast("未识别到黑底，已按原样保存");
                            } else if (r.keyingApplied) {
                                listener.toast("车模已导入并自动去背");
                            } else {
                                listener.toast("车模已导入");
                            }
                        }
                    }
                });
            }
        }, "car-import").start();
    }

    /**
     * 由 Activity 在 bind 与主页切换时喂当前主页编号。
     *
     * <p>2.0.0：主页锁那一行已随 §5.10 删除（两页滑动不再可锁），保留方法签名兼容
     * {@code HomeActivity.refreshHomeLockDesc()} 的调用。
     */
    public void refreshHomeLock(int homePageIndex) {
        // 无 UI 可刷；保留签名（HomeActivity 仍会调用）。
    }

    /**
     * 开关落盘。
     *
     * <p>2.0.0 只剩两个可写开关：5 = USB 随机播放（{@code DataHub.setUsbShuffle} 内部写 Prefs +
     * 立即下发 + 重插自愈）、6 = 原车导航独立音量（回调 Activity 走 {@code hub.setNaviVoiceVolumeEnabled}，
     * 它自己写 Prefs）。原 0/1/2/3/4 号开关随 §5.10 删项去掉，这里不再有对应 case。
     */
    private void apply(int which, boolean on) {
        if (prefs == null) return;
        switch (which) {
            case 5:
                /* v2.9.18：USB 随机播放，偏好持久化 + 立即下发 + 重插自愈。 */
                DataHub.get(getContext()).setUsbShuffle(on);
                break;
            case 6:
                /* v1.0.4：高德播报时把原车音量控制切到导航独立音量。 */
                if (listener != null) listener.onNaviVoiceVolumeChanged(on);
                break;
            default:
                return;
        }
        if (listener != null) {
            listener.toast("已保存");
        }
    }

    /** 天气行副标题（由 Activity 的 refresh 喂）。 */
    public void setWeatherState(String s) {
        if (weaDesc != null && s != null) weaDesc.setText(s);
    }

    /* ================= v2.0.1 无线 ADB（高级 → 无线 ADB） ================= */

    /** 开关点击：后台走 su 开 / 关无线 ADB，成功后写 Prefs 再同步开关与副标。 */
    private void onAdbToggle(final View v) {
        if (prefs == null || adbBusy) return;
        final boolean want = !toggleOn(v);
        adbBusy = true;
        setToggleState(v, want);
        if (adbDesc != null) adbDesc.setText(want ? "正在开启无线 ADB…" : "正在关闭无线 ADB…");
        final Context app = getContext().getApplicationContext();
        WirelessAdb.setEnabled(app, want, new WirelessAdb.Callback() {
            public void onDone(boolean ok, boolean enabled, String detail) {
                adbBusy = false;
                if (ok) {
                    if (prefs != null) prefs.setAdbWifi(enabled);
                    if (swAdb != null) setToggleState(swAdb, enabled);
                    refreshAdbDesc();
                    if (listener != null) {
                        if (enabled) {
                            String ep = WirelessAdb.endpoint(getContext());
                            listener.toast("无线 ADB 已开启：" + (ep != null ? ep : "等待网络连接"));
                        } else {
                            listener.toast("无线 ADB 已关闭");
                        }
                        listener.onAdbChanged();
                    }
                } else {
                    if (swAdb != null && prefs != null) setToggleState(swAdb, prefs.getAdbWifi());
                    refreshAdbDesc();
                    if (listener != null) {
                        listener.toast("无线 ADB " + (enabled ? "开启" : "关闭") + "失败：" + detail);
                    }
                }
            }
        });
    }

    /** 副标：开启时显示 ip:5555；关闭时显示本机 IP（没有网络显示未连接网络）。 */
    private void refreshAdbDesc() {
        if (adbDesc == null) return;
        boolean on = prefs != null && prefs.getAdbWifi();
        String ip = WirelessAdb.ipv4(getContext());
        if (on) {
            String ep = ip == null ? null : ip + ":" + WirelessAdb.PORT;
            adbDesc.setText(ep != null ? "已开启 · " + ep : "已开启 · 等待网络连接");
        } else {
            adbDesc.setText(ip != null ? "关闭 · 本机 IP " + ip : "关闭 · 未连接网络");
        }
    }

    /** 左下角胶囊 / 别处切换无线 ADB 后同步本页开关与副标（HomeActivity 回调）。 */
    public void refreshAdbState() {
        if (swAdb != null && prefs != null) setToggleState(swAdb, prefs.getAdbWifi());
        refreshAdbDesc();
    }

    /* ================= v2.0.2 Root 权限（高级 → Root 权限：检测 / 获取） ================= */

    /**
     * 点按「检测 root」/ 整行：后台执行 {@code su -c id}。设备有 su 但本应用尚未被授权时，
     * Magisk / SuperSU 会弹授权窗，用户点允许即完成「获取 root」（见 {@link RootAccess}）。
     */
    private void checkRoot() {
        if (rootBusy) {
            if (listener != null) listener.toast("正在检测 root 权限…");
            return;
        }
        rootBusy = true;
        if (rootDesc != null) rootDesc.setText("正在检测 root 权限…（如有授权弹窗请允许）");
        RootAccess.request(new RootAccess.Callback() {
            public void onDone(RootAccess.Result r) {
                rootBusy = false;
                refreshRootDesc();
                try {
                    FlightLog fl = FlightLog.get(getContext().getApplicationContext());
                    fl.log("ROOT", "root 检测：" + r.state + " " + r.detail);
                    fl.flushAsync();
                } catch (Throwable ignored) {
                }
                if (listener == null) return;
                if (r.state == RootAccess.STATE_GRANTED) {
                    listener.toast("已获取 root 权限（" + r.detail + "）");
                } else if (r.state == RootAccess.STATE_DENIED) {
                    listener.toast("未获得 root 授权：" + r.detail);
                } else {
                    listener.toast("未检测到 root：设备没有 su（" + r.detail + "）");
                }
            }
        });
    }

    /** 副标回显最近一次检测结果（不主动跑 su；从未检测过提示点按）。 */
    private void refreshRootDesc() {
        if (rootDesc == null) return;
        if (rootBusy) return;
        RootAccess.Result r = RootAccess.last();
        if (r == null) {
            rootDesc.setText("点击检测 / 获取 root 授权");
            return;
        }
        if (r.state == RootAccess.STATE_GRANTED) {
            rootDesc.setText("已获取 root · " + r.detail);
        } else if (r.state == RootAccess.STATE_DENIED) {
            rootDesc.setText("未授权 · 点按重新申请");
        } else {
            rootDesc.setText("未检测到 su · 设备未 root");
        }
    }

    /** 城市选择浮层（内嵌 View，车机上 PopupWindow / Dialog 会渲染成黑块）。 */
    private void showCityPicker() {
        if (cityOverlay != null) {
            cityOverlay.setVisibility(VISIBLE);
            return;
        }
        final Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "天气城市", 20, Palette.TX, true));
        TextView hint = Ui.text(c, "自动定位使用高德或系统位置",
                11, Palette.TX, false);
        hint.setAlpha(0.45f);
        head.addView(hint, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));

        TextView refresh = Ui.text(c, "立即刷新", 14, Palette.TX, true);
        refresh.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        refresh.setPadding(20, 10, 20, 10);
        refresh.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onWeatherRefresh();
            }
        });
        head.addView(refresh);

        /* 车机是定向流量（只有白名单应用能上网），天气不通时先跑这个看断在哪一层 */
        TextView diag = Ui.text(c, "网络诊断", 14, Palette.TX, false);
        diag.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        diag.setPadding(18, 10, 18, 10);
        diag.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showNetDiag();
            }
        });
        head.addView(diag, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));

        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                cityOverlay.setVisibility(GONE);
            }
        });
        head.addView(close, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout grid = Ui.col(c);
        sv.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        /* 自动定位 + 城市（6 列，够大点） */
        java.util.ArrayList<String[]> items = new java.util.ArrayList<String[]>();
        items.add(new String[]{"自动定位", "0"});
        for (String[] city : WeatherCities.LIST) items.add(city);

        final int cols = 6;
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < cols; j++) {
                int idx = i + j;
                if (idx < items.size()) {
                    row.addView(cityChip(c, items.get(idx)),
                            Ui.lpm(0, 40, 1f, j == 0 ? 0 : 8, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 8, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, 40, 0, 0, i == 0 ? 0 : 8, 0, 0));
        }

        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        cityOverlay = scrim;
        refreshCityChips();
    }

    /* ---------- 关于 / 更新记录（v2.0.2） ---------- */

    private String appVersionName() {
        try {
            PackageInfo pi = getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private int appVersionCode() {
        try {
            PackageInfo pi = getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 设置页「查看更新记录」：浮层 + 滚动显示 APK 内置的 CHANGELOG。
     *
     * <p><b>v2.7.8：改成每次打开都重建、关闭就移除。</b>
     * 原来复用 {@code changelogOverlay} 实例（存在就 setVisibility(VISIBLE)），
     * 实测在 Activity 被重建后旧实例还挂在已销毁的视图树上，复用它就是 0×0 / 隐藏状态，
     * 用户看到的就是「点了没反应、里面空白」。重建一次的成本可以忽略。
     */
    private void showChangelog() {
        dismissChangelog();
        Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        /* v2.7.13：90% → 98%。原来底下的设置页还能透出来，跟正文抢视线；
         * 更新记录是"要读"的内容，给一块干净的底比透出壁纸重要。 */
        scrim.setBackgroundColor(0xFA05070A);
        scrim.setClickable(true);

        LinearLayout col = Ui.col(c);
        col.setPadding(36, 30, 36, 30);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "更新记录", 20, Palette.TX, true));
        TextView ver = Ui.text(c, "v" + appVersionName() + " (" + appVersionCode() + ")",
                12, Palette.TX, false);
        ver.setAlpha(0.55f);
        head.addView(ver, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));

        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissChangelog();
            }
        });
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        TextView text = Ui.text(c, readChangelog(), 13, Palette.TX, false);
        text.setLineSpacing(0, 1.45f);
        sv.addView(text, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scrim.bringToFront();       // 压在顶栏 / Dock 之上
        changelogOverlay = scrim;
    }

    /** 关掉并**从视图树里移除**更新记录浮层（不留隐藏实例，避免下次复用到失效的视图）。 */
    private void dismissChangelog() {
        if (changelogOverlay == null) return;
        ViewParent pr = changelogOverlay.getParent();
        if (pr instanceof ViewGroup) ((ViewGroup) pr).removeView(changelogOverlay);
        changelogOverlay = null;
    }

    /** v2.7.5：调试用 —— 直接打开「更新记录」浮层（手机点击被系统吞掉）。 */
    public void showChangelogForDebug() {
        post(new Runnable() {
            public void run() {
                showChangelog();
            }
        });
    }

    /** 读取构建时打进 assets 的 changelog.txt；去掉 Markdown 标记便于车机阅读。 */
    private String readChangelog() {
        try {
            InputStream in = getContext().getAssets().open("changelog.txt");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            String s = new String(bo.toByteArray(), "UTF-8");
            s = s.replace("**", "").replace("`", "").replace("\r", "");
            s = s.replaceAll("(?m)^#{1,6}\\s*", "");
            s = s.replaceAll("(?m)^>\\s?", "");
            /* v2.7.13：Markdown 表格在车机上是一屏管道符（| # | 原因 | 证据 |），
             * 没法读。把分隔行整行删掉，数据行拆成「甲 · 乙 · 丙」，
             * 其余水平线也去掉 —— 只保留文字本身。 */
            s = s.replaceAll("(?m)^\\|?[\\s:|-]{6,}\\|?$", "");
            StringBuilder sb = new StringBuilder();
            for (String line : s.split("\n")) {
                String t = line.trim();
                if (t.startsWith("|") && t.endsWith("|") && t.length() > 2) {
                    String[] cells = t.substring(1, t.length() - 1).split("\\|");
                    StringBuilder row = new StringBuilder();
                    for (String cell : cells) {
                        String v = cell.trim();
                        if (v.length() == 0) continue;
                        if (row.length() > 0) row.append(" · ");
                        row.append(v);
                    }
                    if (row.length() > 0) {
                        sb.append("· ").append(row).append('\n');
                        continue;
                    }
                }
                if (t.matches("^-{3,}$")) continue;          // 水平线
                sb.append(line).append('\n');
            }
            s = sb.toString().replaceAll("\n{3,}", "\n\n");
            /* v2.7.4：4 个版本的小节比原来长，上限从 3 万提到 6 万字符。 */
            if (s.length() > 60000) {
                s = s.substring(0, 60000) + "\n\n…（更早记录见仓库 CHANGELOG.md）";
            }
            s = s.trim();
            if (s.length() < 20) {
                return "更新记录为空。\n\n说明：构建时没能读到仓库的 CHANGELOG.md，"
                        + "请重新构建一次（build.ps1 会把最近 4 个版本打进 APK）。";
            }
            return s;
        } catch (Throwable t) {
            return "暂无更新记录（构建时未打包 CHANGELOG）。\n\n"
                    + "技术原因：" + t.getClass().getSimpleName();
        }
    }

    /* ---------- 网络诊断 ---------- */

    private NetDiagOverlay diagOverlay;

    /**
     * 车机 TCU 是定向流量（只有白名单应用能上网），天气不通时靠这页判断
     * 是"按应用拦"还是"按域名拦"、断在哪一层。结果也会写进飞行日志。
     */
    private void showNetDiag() {
        if (diagOverlay != null) {
            diagOverlay.setVisibility(VISIBLE);
            return;
        }
        diagOverlay = new NetDiagOverlay(getContext(), new NetDiagOverlay.Listener() {
            public void onClose() {
                if (diagOverlay == null) return;
                ViewGroup p = (ViewGroup) diagOverlay.getParent();
                if (p != null) p.removeView(diagOverlay);
                diagOverlay = null;
            }

            public void onToast(String msg) {
                if (listener != null) listener.toast(msg);
            }
        });
        addView(diagOverlay, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private View cityChip(final Context c, final String[] item) {
        final TextView t = Ui.text(c, item[0], 14, Palette.TX, false);
        t.setGravity(Gravity.CENTER);
        t.setTag(item);
        t.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                int adcode = 0;
                try {
                    adcode = Integer.parseInt(item[1]);
                } catch (Throwable ignored) {
                }
                if (listener != null) {
                    listener.onWeatherCity(adcode, adcode == 0 ? "" : item[0]);
                }
                refreshCityChips();
            }
        });
        return t;
    }

    private void refreshCityChips() {
        if (cityOverlay == null || prefs == null) return;
        int cur = prefs.getWeatherManualAdcode();
        ViewGroup grid = (ViewGroup) ((ViewGroup) cityOverlay.getChildAt(0)).getChildAt(1);
        retintCityChips(grid, cur);
    }

    private void retintCityChips(View v, int cur) {
        if (v instanceof TextView && v.getTag() instanceof String[]) {
            String[] item = (String[]) v.getTag();
            int adcode = 0;
            try {
                adcode = Integer.parseInt(item[1]);
            } catch (Throwable ignored) {
            }
            boolean on = adcode == cur;
            ((TextView) v).setTextColor(on ? Palette.ACC : Palette.TX);
            v.setBackground(Ui.glass(13f, on ? 0x3D4DA3FF : Palette.CHIP_BG,
                    on ? Palette.ACC : Palette.CHIP_BD));
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) retintCityChips(g.getChildAt(i), cur);
        }
    }

    /* ---------------- v2.1.5：系统自检 ---------------- */

    /** 一行「名称 …… 状态」，返回右侧状态 TextView 供刷新。 */
    private TextView healthRow(Context c, LinearLayout parent, String key) {
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = Ui.text(c, key, 13, Palette.TX, false);
        k.setAlpha(0.85f);
        TextView v = Ui.text(c, "--", 13, Palette.TX2, true);
        row.addView(k, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 0, 0, 12, 0));
        row.addView(v);
        parent.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 9, 0, 0));
        return v;
    }

    private static void setHealth(TextView v, String text, int color) {
        if (v == null) return;
        if (!text.equals(v.getText().toString())) v.setText(text);
        v.setTextColor(color);
    }

    private static boolean pkgInstalled(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 现场探一次并刷新全部行。不缓存结果——点开看到的必须是此刻的状态。 */
    private void refreshHealth() {
        Context c = getContext();
        if (c == null || healthBinder == null) return;
        DataHub hub = DataHub.get(c);

        Health.Item[] items = hub.healthSnapshot();
        for (int i = 0; i < items.length && i < healthBinder.length; i++) {
            Health.Item it = items[i];
            setHealth(healthBinder[i], it.stateText(),
                    it.ok() ? Palette.GRN : it.core ? Palette.RED : Palette.AMB);
        }

        /* 高德：装没装 + 最近一帧导航数据多久以前（跟随所选控制包） */
        String amapPkg = prefs == null ? Prefs.AMAP_PKG_OFFICIAL : prefs.getAmapPkg();
        if (!pkgInstalled(c, amapPkg)) {
            setHealth(healthAmap, "未安装", Palette.RED);
        } else {
            long age = hub.guide.updatedMs == 0 ? -1
                    : (SystemClock.elapsedRealtime() - hub.guide.updatedMs) / 1000;
            if (age < 0) {
                setHealth(healthAmap, "已安装 · 暂无数据", Palette.TX2);
            } else if (age < 60) {
                setHealth(healthAmap, "已安装 · " + age + " 秒前", Palette.GRN);
            } else {
                setHealth(healthAmap, "已安装 · " + (age / 60) + " 分钟前", Palette.AMB);
            }
        }

        /* 天气：城市 + 温度 + 数据年龄 */
        DataHub.Weather w = hub.weather;
        if (w.usable()) {
            long min = w.fetchedAtMs > 0
                    ? (System.currentTimeMillis() - w.fetchedAtMs) / 60000 : -1;
            String s = (w.city == null || w.city.length() == 0 ? "" : w.city + " ")
                    + w.temp + "°";
            if (min >= 0) s += " · " + min + " 分钟前";
            if (w.source != null && w.source.length() > 0) s += " · " + w.source;
            if (w.cached) s += " · 缓存";
            setHealth(healthWeather, s, w.cached || min > 30 ? Palette.AMB : Palette.GRN);
        } else {
            setHealth(healthWeather, "不可用", Palette.AMB);
        }

        /* 网络 / 定位 / 日志 */
        DataHub.Conn conn = hub.conn;
        String net = conn.wifi ? "WiFi" : conn.hotspot ? "热点" : "无网络";
        if (conn.bluetooth) net += " · 蓝牙开";
        setHealth(healthNet, net, (conn.wifi || conn.hotspot) ? Palette.GRN : Palette.AMB);

        long age = android.os.SystemClock.elapsedRealtime() - hub.carPos.updatedMs;
        boolean pos = hub.carPos.valid() && age >= 0 && age <= 60000L;
        String position = "暂无高德位置";
        if (pos) position = "已定位（高德）";
        else if (w.usable() && !w.cached && "gps".equals(w.source)) position = "天气使用 GPS";
        else if (w.usable() && !w.cached && "network".equals(w.source)) position = "天气使用系统网络定位";
        setHealth(healthGps, position, pos ? Palette.GRN : Palette.TX2);

        boolean logOn = FlightLog.get(c.getApplicationContext()).isLogEnabled();
        setHealth(healthLog, logOn ? "已开启" : "已关闭",
                logOn ? Palette.GRN : Palette.TX2);
    }

    /* ================= v1.1.6：常用地址（输入提示接口 + 离线重放） ================= */


    private void refreshCustomAddrDesc() {
        if (customAddrDesc == null) return;
        if (prefs == null) {
            customAddrDesc.setText("未设置");
            return;
        }
        String name = prefs.getCustomAddrName();
        if (prefs.hasCustomAddrGeo()) {
            customAddrDesc.setText(String.format(Locale.US, "%s · 已设坐标 %.5f, %.5f",
                    name, prefs.getCustomAddrLat(), prefs.getCustomAddrLon()));
        } else if (prefs.getCustomAddrText().length() > 0) {
            customAddrDesc.setText(name + " · 未设坐标（点这里搜索选择）");
        } else {
            customAddrDesc.setText(name + " · 未设置地址（点这里填写）");
        }
    }

    private EditText addrField(Context c, String hint, String value, int inputType) {
        EditText et = new EditText(c);
        et.setHint(hint);
        et.setText(value == null ? "" : value);
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 13);
        et.setTextColor(Palette.TX);
        et.setHintTextColor(0x66FFFFFF);
        et.setBackground(Ui.glass(10f, 0x14FFFFFF, 0x26FFFFFF));
        et.setPadding(14, 8, 14, 8);
        et.setSingleLine(true);
        et.setInputType(inputType);
        return et;
    }

    private void hideAddrKeyboard(View anchor) {
        try {
            InputMethodManager imm = (InputMethodManager) getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    private void dismissCustomAddrEditor() {
        addrGeocoding = false;
        addrSearchToken++;
        if (customAddrOverlay == null) return;
        ViewGroup p = (ViewGroup) customAddrOverlay.getParent();
        if (p != null) p.removeView(customAddrOverlay);
        customAddrOverlay = null;
    }

    /**
     * 常用地址编辑浮层（v1.1.6 改用高德「输入提示」接口）：
     * 输入关键词 → 返回候选列表 → 手动点选想要的位置 → 坐标自动填入 → 保存并生效。
     * 支持「离线重放」：只读取已保存的接口返回（内置两份真实样本 + 本机缓存的联网结果），不调用 API。
     */
    private void showCustomAddrEditor() {
        dismissCustomAddrEditor();
        dismissAmapPicker();
        dismissCarFilePicker();
        final Context c = getContext();
        final Prefs p0 = prefs != null ? prefs : new Prefs(c.getApplicationContext());

        final FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xF4080B12);
        scrim.setPadding(44, 20, 44, 20 + DOCK_SPACE);
        scrim.setClickable(true);

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* 顶部标题 + 离线重放开关 + 关闭 */
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "常用地址 · 选择位置", 18, Palette.TX, true));
        head.addView(Ui.spacer(c));
        final TextView replayBtn = Ui.text(c, "", 12, Palette.TX, true);
        replayBtn.setBackground(Ui.glass(11f, 0x14FFFFFF, 0x2EFFFFFF));
        replayBtn.setPadding(14, 8, 14, 8);
        head.addView(replayBtn, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 12, 0, 0));
        final TextView close = Ui.text(c, "关闭", 13, Palette.TX, false);
        close.setBackground(Ui.glass(11f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(16, 8, 16, 8);
        head.addView(close);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 表单区（固定不滚动，保证按钮与输入框始终可见） */
        LinearLayout form = Ui.col(c);
        form.setPadding(0, 10, 0, 4);
        col.addView(form, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 第一行：按钮名称 + 经纬度 */
        LinearLayout rowA = Ui.row(c);
        final EditText nameEt = addrField(c, "按钮名称（默认 学校）", p0.getCustomAddrName(),
                InputType.TYPE_CLASS_TEXT);
        final String initCoord = p0.hasCustomAddrGeo()
                ? String.format(Locale.US, "%.6f,%.6f", p0.getCustomAddrLat(), p0.getCustomAddrLon())
                : "";
        final EditText coordEt = addrField(c, "经纬度：纬度,经度", initCoord,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        rowA.addView(nameEt, Ui.lpm(0, 42, 1f, 0, 0, 0, 0));
        rowA.addView(coordEt, Ui.lpm(0, 42, 1.35f, 10, 0, 0, 0));
        form.addView(rowA, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 第二行：关键词 + 城市 + 搜索按钮 */
        LinearLayout rowB = Ui.row(c);
        rowB.setGravity(Gravity.CENTER_VERTICAL);
        final EditText kwEt = addrField(c, "关键词，如 深圳大学 / 科技园",
                p0.getCustomAddrText().length() > 0 ? p0.getCustomAddrText() : "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText cityEt = addrField(c, "城市(可空)", p0.getCustomAddrCity(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final TextView searchBtn = Ui.text(c, "搜索候选", 13, 0xFFFFFFFF, true);
        searchBtn.setBackground(Ui.glass(11f, Palette.ACC, Palette.ACC));
        searchBtn.setGravity(Gravity.CENTER);
        rowB.addView(kwEt, Ui.lpm(0, 42, 1f, 0, 8, 0, 0));
        rowB.addView(cityEt, Ui.lpm(0, 42, 0.42f, 10, 8, 0, 0));
        rowB.addView(searchBtn, Ui.lpm(116, 42, 0f, 10, 8, 0, 0));
        form.addView(rowB, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 第三行：Web Key */
        final EditText keyEt = addrField(c, "高德 Web 服务 Key",
                p0.getAmapWebKey(), InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        form.addView(keyEt, Ui.lpm(LayoutParams.MATCH_PARENT, 40, 0, 0, 0, 0, 0));

        /* 状态行 */
        final TextView status = Ui.text(c, p0.hasCustomAddrGeo()
                ? "当前已设置坐标；输入关键词点「搜索候选」，或点下方离线样例验证"
                : "尚未设置坐标；搜索后点选候选即可填入坐标", 11, Palette.TX, false);
        status.setAlpha(0.7f);
        status.setSingleLine(true);
        form.addView(status, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 6, 0, 4, 0));

        /* 候选结果列表（独立滚动，占据剩余空间） */
        final LinearLayout resultsBox = Ui.col(c);
        final ScrollView resultsSv = new ScrollView(c);
        resultsSv.setVerticalScrollBarEnabled(false);
        resultsSv.addView(resultsBox, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(resultsSv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 4, 0, 0));

        /* 离线样本快捷行（不消耗接口调用） */
        LinearLayout samplesRow = Ui.row(c);
        samplesRow.setGravity(Gravity.CENTER_VERTICAL);
        samplesRow.addView(Ui.text(c, "离线样例", 11, Palette.TX, false), Ui.lp(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        HorizontalScrollView hsv = new HorizontalScrollView(c);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = Ui.row(c);
        hsv.addView(chips, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        samplesRow.addView(hsv, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 10, 6, 0, 0));
        col.addView(samplesRow, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 底部固定保存栏 */
        LinearLayout bottom = Ui.row(c);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        TextView tipTxt = Ui.text(c, "点选有坐标的候选后自动填入经纬度，按钮名称可改", 11, Palette.TX, false);
        tipTxt.setAlpha(0.5f);
        bottom.addView(tipTxt, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        final TextView save = Ui.text(c, "保存并生效", 14, 0xFFFFFFFF, true);
        save.setBackground(Ui.glass(12f, Palette.ACC, Palette.ACC));
        save.setPadding(24, 11, 24, 11);
        save.setGravity(Gravity.CENTER);
        bottom.addView(save, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 8, 0, 0));
        col.addView(bottom, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 8, 0, 0, 0));

        /* 可变状态（用单元素数组供内部类引用） */
        final boolean[] replayMode = {p0.getTipsReplayMode()};
        final List<AmapInputTips.Tip>[] curTips = new List[]{new ArrayList<AmapInputTips.Tip>()};
        final int[] selectedIdx = {-1};
        final String[] lastAutoName = {""};

        final Runnable[] renderListRef = new Runnable[1];
        final Runnable[] renderSamplesRef = new Runnable[1];

        final Runnable renderList = new Runnable() {
            public void run() {
                resultsBox.removeAllViews();
                if (curTips[0].isEmpty()) {
                    TextView empty = Ui.text(c, "候选列表为空。输入关键词点「搜索候选」，或点下方「离线样例」查看已保存的返回。",
                            12, Palette.TX, false);
                    empty.setAlpha(0.45f);
                    empty.setPadding(8, 14, 8, 8);
                    resultsBox.addView(empty);
                    return;
                }
                for (int i = 0; i < curTips[0].size(); i++) {
                    final AmapInputTips.Tip t = curTips[0].get(i);
                    final int idx = i;
                    final boolean sel = i == selectedIdx[0];
                    LinearLayout item = Ui.row(c);
                    item.setGravity(Gravity.CENTER_VERTICAL);
                    item.setPadding(14, 8, 14, 8);
                    item.setBackground(Ui.glass(11f,
                            !t.hasCoord ? 0x0AFFFFFF : (sel ? 0x3D4DA3FF : 0x14FFFFFF),
                            sel ? Palette.ACC : 0x22FFFFFF));

                    LinearLayout texts = Ui.col(c);
                    TextView nm = Ui.text(c, t.name.length() > 0 ? t.name : "(未命名地点)",
                            14, Palette.TX, sel);
                    if (!t.hasCoord) nm.setAlpha(0.45f);
                    texts.addView(nm);
                    String sub = t.district;
                    if (t.address.length() > 0) sub = (sub.length() > 0 ? sub + " · " : "") + t.address;
                    if (sub.length() == 0) sub = "无详细地址";
                    TextView subTv = Ui.text(c, sub, 11, Palette.TX, false);
                    subTv.setSingleLine(true);
                    subTv.setAlpha(t.hasCoord ? 0.6f : 0.3f);
                    texts.addView(subTv, Ui.lpm(LayoutParams.MATCH_PARENT,
                            LayoutParams.WRAP_CONTENT, 0, 2, 0, 0, 0));
                    item.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

                    String coordTxt = t.hasCoord
                            ? String.format(Locale.US, "%.5f, %.5f", t.lat, t.lon) : "无坐标 · 不可选";
                    TextView coordTv = Ui.text(c, coordTxt, 11,
                            t.hasCoord ? Palette.ACC : Palette.TX, t.hasCoord);
                    coordTv.setAlpha(t.hasCoord ? 0.95f : 0.35f);
                    item.addView(coordTv, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                            0, 10, 0, 0, 0));

                    item.setOnClickListener(new OnClickListener() {
                        public void onClick(View v) {
                            if (!t.hasCoord) {
                                status.setText("「" + t.name + "」没有坐标（行政区域/线路类结果），请选择其他候选");
                                return;
                            }
                            selectedIdx[0] = idx;
                            coordEt.setText(String.format(Locale.US, "%.6f,%.6f", t.lat, t.lon));
                            String curName = nameEt.getText().toString().trim();
                            if (curName.length() == 0 || curName.equals("学校")
                                    || curName.equals(lastAutoName[0])) {
                                nameEt.setText(t.name);
                                lastAutoName[0] = t.name;
                            }
                            renderListRef[0].run();
                            status.setText("已选：" + t.name + " → 坐标已填入");
                            hideAddrKeyboard(v);
                        }
                    });
                    resultsBox.addView(item, Ui.lpm(LayoutParams.MATCH_PARENT,
                            LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 6));
                }
            }
        };
        renderListRef[0] = renderList;

        final boolean[] replayHolder = replayMode;
        replayBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                replayHolder[0] = !replayHolder[0];
                p0.setTipsReplayMode(replayHolder[0]);
                styleReplayBtn(replayBtn, replayHolder[0]);
                status.setText(replayHolder[0]
                        ? "离线重放已开启：只读已保存的结果，不调用接口"
                        : "离线重放已关闭：点「搜索候选」才联网查询一次");
            }
        });
        styleReplayBtn(replayBtn, replayMode[0]);

        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                hideAddrKeyboard(v);
                dismissCustomAddrEditor();
            }
        });

        final boolean[] searchRunning = {false};
        final Runnable doSearch = new Runnable() {
            public void run() {
                if (searchRunning[0]) {
                    status.setText("上一次查询尚未返回，请稍候…");
                    return;
                }
                String kw = kwEt.getText().toString().trim();
                final String city = cityEt.getText().toString().trim();
                final String key = keyEt.getText().toString().trim();
                final boolean replay = replayHolder[0];
                if (kw.length() == 0) {
                    status.setText("请先输入关键词（例如：深圳大学）");
                    return;
                }
                if (!replay && key.length() == 0) {
                    status.setText("请填写高德 Web 服务 Key（或开启离线重放使用已存结果）");
                    return;
                }
                p0.setAmapWebKey(key);
                p0.setCustomAddrCity(city);
                hideAddrKeyboard(kwEt);
                searchRunning[0] = true;
                addrGeocoding = true;
                searchBtn.setEnabled(false);
                searchBtn.setAlpha(0.5f);
                status.setText(replay ? "正在读取已保存的离线结果…" : "正在搜索候选（仅此一次联网）…");
                final int token = ++addrSearchToken;
                final Context app = c.getApplicationContext();
                new Thread(new Runnable() {
                    public void run() {
                        final String fkw = kw;
                        final AmapInputTips.Result r = AmapInputTips.query(
                                app, fkw, city, key, replay);
                        post(new Runnable() {
                            public void run() {
                                searchRunning[0] = false;
                                addrGeocoding = false;
                                searchBtn.setEnabled(true);
                                searchBtn.setAlpha(1f);
                                if (customAddrOverlay != scrim || token != addrSearchToken) return;
                                selectedIdx[0] = -1;
                                if (r.ok) {
                                    curTips[0] = r.tips;
                                    renderListRef[0].run();
                                    String src = r.replay
                                            ? ("离线重放 · " + ("builtin".equals(r.origin) ? "内置样本" : "本机缓存"))
                                            : "联网返回（已存档到本机）";
                                    status.setText(src + "：候选 " + r.tips.size()
                                            + " 条（带坐标 " + countCoord(r.tips) + " 条），请点选");
                                    renderSamplesRef[0].run();
                                } else {
                                    curTips[0] = new ArrayList<AmapInputTips.Tip>();
                                    renderListRef[0].run();
                                    status.setText((r.replay ? "离线重放未命中：" : "搜索失败：") + r.error);
                                }
                            }
                        });
                    }
                }).start();
            }
        };

        searchBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                doSearch.run();
            }
        });

        renderSamplesRef[0] = new Runnable() {
            public void run() {
                chips.removeAllViews();
                List<AmapInputTips.Sample> samples = AmapInputTips.listSamples(c.getApplicationContext());
                for (int i = 0; i < samples.size(); i++) {
                    final AmapInputTips.Sample s = samples.get(i);
                    TextView chip = Ui.text(c, s.keywords + "(" + s.count + ")", 11, Palette.TX, false);
                    chip.setBackground(Ui.glass(10f, 0x14FFFFFF, 0x26FFFFFF));
                    chip.setPadding(12, 5, 12, 5);
                    chip.setOnClickListener(new OnClickListener() {
                        public void onClick(View v) {
                            /* 点离线样例 = 明确离线验证，不联网 */
                            replayHolder[0] = true;
                            p0.setTipsReplayMode(true);
                            styleReplayBtn(replayBtn, true);
                            kwEt.setText(s.keywords);
                            cityEt.setText(s.city);
                            doSearch.run();
                        }
                    });
                    chips.addView(chip, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                            0, i == 0 ? 0 : 8, 0, 0, 0));
                }
            }
        };
        renderSamplesRef[0].run();
        renderListRef[0].run();

        save.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                hideAddrKeyboard(v);
                String name = nameEt.getText().toString().trim();
                if (name.length() == 0) name = "学校";
                String kw = kwEt.getText().toString().trim();
                String key = keyEt.getText().toString().trim();
                String cs = coordEt.getText().toString().trim();
                double lat = 0, lon = 0;
                boolean geo = false;
                if (cs.length() > 0) {
                    String[] parts = cs.replace('，', ',').split(",");
                    if (parts.length != 2) {
                        status.setText("经纬度格式不对：请填 纬度,经度（例如 22.532641,113.936577）");
                        return;
                    }
                    try {
                        lat = Double.parseDouble(parts[0].trim());
                        lon = Double.parseDouble(parts[1].trim());
                        geo = lat > 3.0 && lat < 54.0 && lon > 72.0 && lon < 136.0;
                    } catch (Throwable ignored) {
                        geo = false;
                    }
                    if (!geo) {
                        status.setText("经纬度超出范围：纬度 3~54、经度 72~136（中国大陆）");
                        return;
                    }
                }
                p0.setCustomAddrName(name);
                p0.setCustomAddrText(kw);
                p0.setCustomAddrCity(cityEt.getText().toString().trim());
                p0.setAmapWebKey(key);
                if (geo) p0.setCustomAddrGeo(lat, lon);
                else p0.setCustomAddrGeo(0, 0);
                refreshCustomAddrDesc();
                dismissCustomAddrEditor();
                if (listener != null) {
                    listener.onCustomAddrChanged();
                    listener.toast(geo ? "常用地址已保存：" + name
                            : "已保存名称与关键词；未设坐标，导航前请先选择候选");
                }
            }
        });

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
        customAddrOverlay = scrim;
    }

    private static void styleReplayBtn(TextView btn, boolean on) {
        btn.setText(on ? "离线重放：开" : "离线重放：关");
        btn.setBackground(Ui.glass(11f, on ? 0x3D4DA3FF : 0x14FFFFFF, on ? Palette.ACC : 0x2EFFFFFF));
        btn.setTextColor(on ? Palette.ACC : Palette.TX);
    }

    private static int countCoord(List<AmapInputTips.Tip> tips) {
        int n = 0;
        for (AmapInputTips.Tip t : tips) if (t.hasCoord) n++;
        return n;
    }

    /** 离开页面时收起全部浮层（更新记录 / 高德包 / 常用地址 / 车模选图 / 日志 / 自检 / 城市 / 网络诊断）。 */
    public void dismissOverlays() {
        dismissChangelog();
        dismissAmapPicker();
        dismissCustomAddrEditor();
        dismissCarFilePicker();
        dismissLogOverlay();
        dismissHealthOverlay();
        if (cityOverlay != null) cityOverlay.setVisibility(GONE);
        if (diagOverlay != null) {
            ViewGroup p = (ViewGroup) diagOverlay.getParent();
            if (p != null) p.removeView(diagOverlay);
            diagOverlay = null;
        }
        /* 离开设置页时回总览：下次进来不会直接停在车模内页。 */
        showOverview();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 由 {@code HomeActivity.refresh()} 调用。
     *
     * <p>原先用于导航/巡航中强制打开并置灰驾驶信息开关（§5.10 已删该项），
     * 保留签名只为不改 Activity 调用点，行为退化成只记状态。
     */
    public void setNavActive(boolean driving) {
        navDriving = driving;
    }

    public void setUsbLyricState(String s) {
        if (usbLyricDesc != null && s != null
                && !s.equals(usbLyricDesc.getText().toString())) {
            usbLyricDesc.setText(s);
        }
    }

    public void bind(Prefs p) {
        prefs = p;
        if (swUsb != null) setToggleState(swUsb, p.getUsbShuffle());
        if (swNaviVol != null) setToggleState(swNaviVol, p.getNaviVoiceVolumeFollow());
        if (swAdb != null) setToggleState(swAdb, p.getAdbWifi());
        refreshAdbDesc();
        refreshRootDesc();
        refreshAmapPkgDesc();
        refreshCustomAddrDesc();
        refreshCarRowDesc();
        refreshCityChips();
        if (dashCar != null) dashCar.refresh();
    }
}


