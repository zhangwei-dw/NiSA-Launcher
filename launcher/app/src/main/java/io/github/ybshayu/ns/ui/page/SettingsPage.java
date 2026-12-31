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
import io.github.ybshayu.ns.data.WeatherCities;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.Palette;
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
 * 设置页（规范 §9）。
 *
 * 左栏：桌面开关 / 天气 / 飞行日志 / 原车系统设置入口。
 * 右栏：颜色自定义——10 个槽位 × 27 色板，默认全 0 即规范原样。
 */
public class SettingsPage extends Page {

    public interface Listener {
        void onOpenPage(int which);

        /** v2.4.4：导航信息显示开关变了，主页要立即生效。 */
        void onNavInfoChanged();
        void onNaviVoiceVolumeChanged(boolean enabled);
        /** v1.0.2 第 6 项：主页锁定开关变了，Activity 立即生效。 */
        void onHomeLockChanged();
        /** v2.9.9：极简页毛玻璃开关变了，主页立即重画。 */
        void onMinimGlassChanged();
        /** v1.1.1：车辆模型切换，极简页导航卡立即换图。 */
        void onCarModelChanged();
        /** v1.1.5：常用地址（第三个快捷入口）变更，刷新快捷按钮名称。 */
        void onCustomAddrChanged();
        /** USB 歌词：打开全屏歌词浮层（手动选歌词 / 调偏移）。 */
        void onOpenUsbLyrics();
        void onColorsChanged();
        void onWeatherCity(int adcode, String name);
        void onWeatherRefresh();
        void toast(String msg);
    }

    /* 槽位 0：导航压暗；1–2：主页导航信息；3：主页锁定（v1.0.2）；
     * 4：极简页毛玻璃（v2.9.9）；5：USB 随机播放（v2.9.18）；6：原车导航独立音量（上游 v1.0.4）。 */
    private final View[] switches = new View[7];
    /** v1.0.2 第 6 项：「锁定当前主页」行的副文字（实时显示当前主页样式）。 */
    private TextView lockDesc;
    private TextView usbLyricDesc;

    /* ---------- 色板（index 0 = 默认，用 v5 原色） ---------- */
    private static final int[] SWATCHES = {
            0x00000000,
            0xFFFFFFFF, 0xFFF2F6FC, 0xFFD5DBE3, 0xFF9AA5B1, 0xFF5D6B7C, 0xFF17202C,
            0xFFFF5257, 0xFFC62828, 0xFFFF9F43, 0xFFFFB020, 0xFFFFD54D,
            0xFF2ECF74, 0xFF1FA05C, 0xFF4DD0C4, 0xFFA7F3D0,
            0xFF4FC3F7, 0xFF9FD8FF, 0xFF2E6BF0, 0xFF5B7CFF, 0xFFB39DDB, 0xFFD9C8FF, 0xFF7A3FF0,
            0xFFF48FB1, 0xFFFF6B9D, 0xFFB47700, 0xFFF5E6C8,
    };
    private static final String[] SWATCH_NAMES = {
            "默认",
            "白", "浅白", "银灰", "灰", "深灰", "墨黑",
            "红", "深红", "橙", "琥珀", "黄",
            "绿", "深绿", "青", "薄荷",
            "天蓝", "淡蓝", "蓝", "靛蓝", "紫", "淡紫", "深紫",
            "粉", "玫红", "棕", "米",
    };

    /**
     * v2.5.8：5 组 → 3 组。删掉「页面文字」「首页文字」两组 ——
     * 顶栏与导航区大字现在由壁纸亮度自动切深浅（v2.5.1），手调色只会被覆盖，
     * 留着就是让用户白调一顿。保留的三组与壁纸亮度无关。
     */
    private static final int[][] SECTIONS = {
            {Palette.SLOT_CARD_DAY, Palette.SLOT_CARD_NIGHT},
            {Palette.SLOT_LANE_DAY, Palette.SLOT_LANE_NIGHT},
            {Palette.SLOT_LANE_ADV_DAY, Palette.SLOT_LANE_ADV_NIGHT},
    };
    private static final String[] SECTION_NAMES = {
            "卡片底色", "普通车道箭头", "推荐车道箭头",
    };
    private static final String[] SECTION_HINTS = {
            "底部三张卡与 Dock", "车道条里普通箭头", "导航时推荐的那条车道",
    };

    private static final int SW_SIZE = 40;
    private static final int SW_COLS = 6;

    private final View[][] dotGrid = new View[SECTIONS.length][2];
    private final TextView[][] curLabel = new TextView[SECTIONS.length][2];

    private Prefs prefs;
    private Listener listener;
    /** Phase 2 决策 1：导航/巡航中置灰「信息页显示驾驶信息」开关，防误关致驾驶信息黑屏。 */
    private boolean navDriving;
    /** v2.0.2：设置页“关于/更新记录”浮层。 */
    private View changelogOverlay;

    /* 高德控制包选择（v-custom） */
    private TextView amapPkgDesc;
    private View amapOverlay;

    /* v1.1.1：极简页车辆模型选择 */
    private TextView carModelDesc;
    private View carModelOverlay;

    /* v1.1.5：第三个导航快捷入口——常用地址（学校） */
    private TextView customAddrDesc;
    private View customAddrOverlay;
    private boolean addrGeocoding;
    private int addrSearchToken;

    /* v1.1.2：自定义车模——存储文件选择器 + 权限 */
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

    /* v2.1.5：系统自检面板。每 2 秒刷一次，但只在页面可见时才真的更新。 */
    private TextView[] healthBinder;
    private TextView healthAmap, healthWeather, healthNet, healthGps, healthLog;
    /* P1-14：自检刷新只在页面可见时运行（原实现不可见时也每 2 秒空转一次）。
     * 可见性切换由 onVisibilityChanged 启停，间隔放宽到 3 秒。 */
    private final Runnable healthRefresh = new Runnable() {
        public void run() {
            if (!isShown()) return;
            refreshHealth();
            postDelayed(this, 3000);
        }
    };

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        removeCallbacks(healthRefresh);
        if (visibility == VISIBLE) postDelayed(healthRefresh, 250);
    }

    public SettingsPage(Context c) {
        super(c, "设置", "桌面设置 · 系统设置走原车应用");

        LinearLayout wrap = Ui.row(c);
        body.addView(wrap, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* ================= 左栏 ================= */
        ScrollView ls = new ScrollView(c);
        ls.setVerticalScrollBarEnabled(false);
        ls.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout left = Ui.col(c);
        /* v2.5.2：底部留呼吸位，否则最后一行（天气）滚到底仍贴着 Dock。 */
        left.setPadding(0, 0, 0, 18);
        ls.addView(left, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(ls, Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 0, 0, 8, 0));

        /* 桌面开关 */
        FrameLayout p1 = panel(c);
        LinearLayout c1 = Ui.col(c);
        p1.addView(c1, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(p1, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        c1.addView(panelTitle(c, "桌面"));
        /* v2.5.2：删掉「红绿灯倒计时」与「昼夜自动切换」两个空壳开关 ——
         * 前者的 apply() 是 `case 0: break`，后者同样空实现，点了只会弹「已保存」。
         * 红绿灯本来就跟着广播走；昼夜自动由车灯/时段驱动，且壁纸页已有「自动/白天/夜间」
         * 三档（优先级最高），再放一个开关就是两处控制同一件事。 */
        c1.addView(rowToggle(c, 0, "导航时压暗壁纸", "导航中降低壁纸亮度"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v1.1.4：卡片页固定隐藏导航/巡航信息，原「卡片页显示导航信息」开关移除。 */
        c1.addView(rowToggle(c, 2, "信息页显示驾驶信息", "关闭后只保留天气与音乐，导航/灯组/车道/车速全隐藏"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(rowToggle(c, 6, "原车导航独立音量", "高德播报时，旋钮和音量键调节导航音量"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v1.0.2 第 6 项：锁定当前主页。开启后左右滑动不再切换主页；
         * 副文字实时显示当前主页样式，用户仍可从设置里的入口主动更换。 */
        c1.addView(lockRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(usbLyricRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v2.9.9：极简页毛玻璃效果开关（默认开） */
        c1.addView(rowToggle(c, 4, "极简页毛玻璃效果", "卡片模糊壁纸 · 关闭恢复纯色卡面"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v2.9.18：USB 随机播放（重插 U 盘后自动保持随机） */
        c1.addView(rowToggle(c, 5, "USB 随机播放", "重插 U 盘后保持随机模式"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v1.1.1：极简页车辆模型（内置车模图片点选） */
        c1.addView(carModelRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(amapPkgRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(customAddrRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(link(c, "场景助手", "上车欢迎 · 下班回家…", 1));
        c1.addView(link(c, "壁纸", "昼夜双槽 · U 盘导入", 2));
        c1.addView(weatherRow(c));

        /* 飞行日志 */
        FrameLayout p2 = panel(c);
        LinearLayout c2 = Ui.col(c);
        p2.addView(c2, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(p2, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        c2.addView(panelTitle(c, "飞行日志"));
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
        c2.addView(logBtn, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        /* v2.8.1：音源自检入口已移除。
         * 它的任务（验证 IRadioManager.next() 能否真切台）已于 2026-11-09 18:22
         * 实车完成，6/6 成功、0 失败，卡片三键确认可用。
         * 代码里的 DataHub.diagRadioNext() 保留着 —— 以后要复测，在这里加回一行按钮即可，
         * 不必重新写判定逻辑。日常不显示，免得设置页多一个只有排查时才用的入口。 */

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
        c2.addView(logRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        TextView logPath = Ui.text(c, "日志位置：U 盘 / nisalog / log-<日期>.txt（14 天自动清理）",
                11, Palette.TX, false);
        logPath.setAlpha(0.4f);
        logPath.setLineSpacing(0, 1.5f);
        c2.addView(logPath, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        /* ---------- v2.1.5：系统自检 ----------
         * 车机上没有 adb、没有 logcat，哪个功能坏了只能靠猜。这一屏把桌面依赖的
         * 6 个车机服务 + 高德 + 天气 + 网络 + 定位 + 日志一次列清，
         * 打叉的那一行就是断掉的那条链路。 */
        FrameLayout pHealth = panel(c);
        LinearLayout cH = Ui.col(c);
        pHealth.addView(cH, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(pHealth, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        cH.addView(panelTitle(c, "系统自检"));
        healthBinder = new TextView[Health.BINDERS.length];
        for (int i = 0; i < Health.BINDERS.length; i++) {
            healthBinder[i] = healthRow(c, cH, Health.BINDERS[i].label);
        }
        healthAmap = healthRow(c, cH, "高德导航");
        healthWeather = healthRow(c, cH, "天气");
        healthNet = healthRow(c, cH, "网络");
        healthGps = healthRow(c, cH, "定位");
        healthLog = healthRow(c, cH, "飞行日志");

        TextView healthHint = Ui.text(c, "每 30 秒自动巡检，服务重启后会自动重连",
                11, Palette.TX2, false);
        healthHint.setAlpha(0.45f);
        cH.addView(healthHint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 0, 0));

        /* P1-14：构造期不再同步跑 refreshHealth（含 PackageManager/Binder 调用）也不再启动空转定时器；
         * 首次可见时由 onVisibilityChanged 调度。 */

        /* 原车系统设置 */
        FrameLayout p3 = panel(c);
        LinearLayout c3 = Ui.col(c);
        p3.addView(c3, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        left.addView(p3, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        c3.addView(panelTitle(c, "系统设置（原车）"));
        c3.addView(sys(c, "WLAN / 热点", "Wi-Fi 列表 · TCU 热点", Settings.ACTION_WIFI_SETTINGS));
        c3.addView(sys(c, "蓝牙", "配对 · 连接/断开", Settings.ACTION_BLUETOOTH_SETTINGS));
        c3.addView(sys(c, "显示", "亮度 · 自动背光 · 壁纸", Settings.ACTION_DISPLAY_SETTINGS));
        c3.addView(sys(c, "声音", "5 种音量 · 随速音量", Settings.ACTION_SOUND_SETTINGS));
        c3.addView(sys(c, "时间", "GPS 自动对时", Settings.ACTION_DATE_SETTINGS));
        c3.addView(sys(c, "行车视频", "需免责确认", null));

        /* 关于 / 更新记录（v2.0.2）：版本号 + APK 内置 CHANGELOG */
        FrameLayout p4 = panel(c);
        LinearLayout c4 = Ui.col(c);
        p4.addView(c4, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(p4, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        c4.addView(panelTitle(c, "关于"));
        c4.addView(prow(c, "版本", "v" + appVersionName() + " (" + appVersionCode() + ")",
                Palette.TX), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        TextView history = Ui.text(c, "查看更新记录", 14, Palette.TX, true);
        history.setBackground(Ui.chip());
        history.setPadding(18, 11, 18, 11);
        history.setGravity(Gravity.CENTER);
        history.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showChangelog();
            }
        });
        c4.addView(history, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));
        TextView historyHint = Ui.text(c, "更新记录已打包在 APK 内，离线可看",
                11, Palette.TX, false);
        historyHint.setAlpha(0.45f);
        c4.addView(historyHint, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ================= 右栏：颜色自定义 ================= */
        ScrollView rs = new ScrollView(c);
        rs.setVerticalScrollBarEnabled(false);
        rs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout right = Ui.col(c);
        /* v2.5.2：右栏同样留底部呼吸位（色块多时滚到底不贴 Dock）。 */
        right.setPadding(0, 0, 0, 18);
        rs.addView(right, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(rs, Ui.lpm(0, LayoutParams.MATCH_PARENT, 1.15f, 8, 0, 0, 0));

        LinearLayout titleRow = Ui.row(c);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(Ui.text(c, "颜色自定义", 17, Palette.TX, true));
        titleRow.addView(Ui.spacer(c));
        /* v2.5.8：整组恢复默认。原来只有每个色块里的「默认」小点，只能一格一格点回来；
         * 而且被删掉的两组（页面文字/首页文字）在 prefs 里还留着值，没有这个按钮就再也清不掉。 */
        TextView resetAll = Ui.text(c, "恢复默认", 12, Palette.TX, false);
        resetAll.setBackground(Ui.glass(11f, 0x1AFFFFFF, 0x33FFFFFF));
        resetAll.setPadding(14, 7, 14, 7);
        resetAll.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                resetAllColors();
            }
        });
        titleRow.addView(resetAll);
        right.addView(titleRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 4));
        TextView colorHint = Ui.text(c, "点色块立即生效；右上「恢复默认」清空全部自定义。"
                + "白天黑夜都看不清时，优先试 白 / 黄 / 天蓝。", 11, Palette.TX, false);
        colorHint.setAlpha(0.5f);
        colorHint.setLineSpacing(0, 1.5f);
        right.addView(colorHint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 10));

        for (int s = 0; s < SECTIONS.length; s++) {
            right.addView(colorSection(c, s), Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, s == 0 ? 0 : 12, 0, 0));
        }
    }

    private static String logLabel(FlightLog fl) {
        return "飞行日志：" + (fl.isLogEnabled() ? "开" : "关");
    }

    /* ---------- 颜色分组 ---------- */

    private View colorSection(Context c, final int s) {
        FrameLayout box = panel(c);
        LinearLayout col = Ui.col(c);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, SECTION_NAMES[s], 14, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView hint = Ui.text(c, SECTION_HINTS[s], 11, Palette.TX, false);
        hint.setAlpha(0.4f);
        head.addView(hint);
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout pair = Ui.row(c);
        for (int night = 0; night < 2; night++) {
            final int which = SECTIONS[s][night];
            LinearLayout column = Ui.col(c);

            LinearLayout lab = Ui.row(c);
            lab.setGravity(Gravity.CENTER_VERTICAL);
            lab.addView(Ui.text(c, night == 0 ? "昼间" : "夜间", 12, Palette.TX, true));
            curLabel[s][night] = Ui.text(c, "默认", 11, Palette.TX, false);
            curLabel[s][night].setAlpha(0.55f);
            lab.addView(curLabel[s][night], Ui.lpm(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
            column.addView(lab, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            LinearLayout grid = Ui.col(c);
            dotGrid[s][night] = grid;
            column.addView(grid, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

            pair.addView(column, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, night == 0 ? 0 : 16, 0, 0, 0));
        }
        col.addView(pair, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return box;
    }

    /**
     * v2.5.8：清空**全部 10 个槽位**并立即生效。
     *
     * <p>为什么清 10 个而不是界面上剩的 6 个：被删掉的「页面文字」「首页文字」两组
     * prefs 里仍存着值，`Palette.pageTxt()/homeTxt()` 照旧会读 —— 不清就是"看不见、
     * 改不回去，还在跟壁纸自适应打架"。
     */
    public void resetAllColors() {
        if (prefs == null) return;
        int[] zero = new int[10];
        prefs.setUserColors(zero);
        Palette.loadUserColors(zero);
        refreshSwatches();
        if (listener != null) {
            listener.onColorsChanged();
            listener.toast("已恢复默认配色");
        }
    }

    /** 重建所有色块网格（也要在外部改色后调用）。 */
    public void refreshSwatches() {
        if (prefs == null) return;
        Context c = getContext();
        for (int s = 0; s < SECTIONS.length; s++) {
            for (int night = 0; night < 2; night++) {
                final int which = SECTIONS[s][night];
                LinearLayout grid = (LinearLayout) dotGrid[s][night];
                if (grid == null) continue;
                grid.removeAllViews();
                int cur = prefs.getUserColors()[which];

                for (int i = 0; i < SWATCHES.length; i += SW_COLS) {
                    LinearLayout row = Ui.row(c);
                    for (int j = 0; j < SW_COLS; j++) {
                        int idx = i + j;
                        if (idx >= SWATCHES.length) {
                            row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 6, 0, 0, 0));
                            continue;
                        }
                        row.addView(swatch(c, which, idx, cur),
                                Ui.lpm(0, SW_SIZE, 1f, j == 0 ? 0 : 6, 0, 0, 0));
                    }
                    grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, SW_SIZE,
                            0, 0, i == 0 ? 0 : 6, 0, 0));
                }
                curLabel[s][night].setText(cur == 0 ? "默认"
                        : String.format("#%06X", cur & 0xFFFFFF));
            }
        }
    }

    private View swatch(Context c, final int which, final int idx, int cur) {
        int color = SWATCHES[idx];
        boolean active = (cur == 0 && idx == 0) || (cur != 0 && color == cur);

        View dot = new View(c);
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        if (idx == 0) {
            d.setColor(0x33888888);
            d.setStroke(active ? 4 : 2, 0xFF888888);
        } else {
            d.setColor(color);
            d.setStroke(active ? 4 : 1, active ? 0xFFFF9F43 : 0x66000000);
        }
        dot.setBackground(d);
        dot.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (prefs == null) return;
                int[] colors = prefs.getUserColors();
                colors[which] = SWATCHES[idx];
                prefs.setUserColors(colors);
                Palette.loadUserColors(colors);
                refreshSwatches();
                if (listener != null) {
                    listener.onColorsChanged();
                    listener.toast(slotName(which) + " → " + SWATCH_NAMES[idx]);
                }
            }
        });
        return dot;
    }

    private static String slotName(int which) {
        for (int s = 0; s < SECTIONS.length; s++) {
            if (SECTIONS[s][0] == which) return SECTION_NAMES[s] + "·昼间";
            if (SECTIONS[s][1] == which) return SECTION_NAMES[s] + "·夜间";
        }
        return "颜色";
    }

    /* ---------- 通用行 ---------- */

    private View rowToggle(Context c, final int which, String key, String desc) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, key, 14, Palette.TX, false));
        TextView d = Ui.text(c, desc, 11, Palette.TX, false);
        d.setAlpha(0.4f);
        texts.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        switches[which] = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                /* Phase 2 决策 1：导航/巡航中禁止关闭信息页驾驶信息。 */
                if (which == 2 && navDriving) return;
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                apply(which, on);
            }
        });
        r.addView(switches[which], Ui.lp(46, 26));

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /**
     * 高德控制包选择行（v-custom）。
     * 决定「×结束导航 / 回家 / 去公司 / 压后台」广播发给哪个高德包，
     * 同时「打开高德 / 导航入口」也拉起同一个包，避免控制与显示割裂。
     */
    private View amapPkgRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showAmapPkgPicker();
            }
        });

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "高德控制包", 14, Palette.TX, false));
        amapPkgDesc = Ui.text(c, "", 11, Palette.TX, false);
        amapPkgDesc.setAlpha(0.4f);
        texts.addView(amapPkgDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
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
        dismissCarModelPicker();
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

    /* ---------- v1.1.1 / v1.1.2：极简页车辆模型 ---------- */

    private static final String[] CAR_MODEL_NAMES = {"随昼夜", "白色经典", "夜间亮灯", "自定义"};
    private static final String[] CAR_MODEL_DESCS = {
            "白天白车 · 夜间亮灯", "白色车身 · 固定", "点亮尾灯 · 固定", "从存储导入图片"};

    /** 车辆模型行：副标题显示当前选择，点开图片选择浮层。 */
    private View carModelRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showCarModelPicker();
            }
        });

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "车辆模型", 14, Palette.TX, false));
        carModelDesc = Ui.text(c, "", 11, Palette.TX, false);
        carModelDesc.setAlpha(0.4f);
        texts.addView(carModelDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    private void refreshCarModelDesc() {
        if (carModelDesc == null) return;
        int m = prefs == null ? Prefs.CAR_AUTO : prefs.getCarModel();
        if (m == Prefs.CAR_CUSTOM) {
            carModelDesc.setText(CarModelStore.hasCustom(getContext())
                    ? "当前：自定义（导入图片）"
                    : "当前：自定义（未导入，暂用随昼夜）");
        } else if (m == Prefs.CAR_AUTO) {
            carModelDesc.setText("当前：随昼夜（昼白 · 夜亮灯）");
        } else {
            carModelDesc.setText("当前：" + CAR_MODEL_NAMES[m]);
        }
    }

    /** 车辆模型图片选择浮层（内嵌 View，车机上 Dialog 会渲染成黑块）。 */
    private void showCarModelPicker() {
        dismissAmapPicker();
        dismissCarModelPicker();
        dismissCarFilePicker();
        final Context c = getContext();
        final int current = prefs == null ? Prefs.CAR_AUTO : prefs.getCarModel();

        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);
        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissCarModelPicker();
            }
        });

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "车辆模型", 20, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissCarModelPicker();
            }
        });
        head.addView(close, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView hint = Ui.text(c, "选择极简导航卡上的车模图片，点选立即生效。",
                11, Palette.TX, false);
        hint.setAlpha(0.45f);
        hint.setLineSpacing(0, 1.4f);
        col.addView(hint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));

        LinearLayout opts = Ui.row(c);
        for (int i = 0; i < 4; i++) {
            opts.addView(carModelCard(c, i, i == current),
                    Ui.lpm(0, 300, 1f, i == 0 ? 0 : 12, 0, 0, 0));
        }
        col.addView(opts, Ui.lpm(LayoutParams.MATCH_PARENT, 300, 0, 0, 14, 0, 0));

        /* v1.1.2：从存储导入自定义车模图片 */
        LinearLayout foot = Ui.row(c);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        boolean hasCustom = CarModelStore.hasCustom(c);
        TextView imp = Ui.text(c, hasCustom ? "更换自定义车模图片…" : "从存储导入自定义车模图片…",
                13, Palette.TX, true);
        imp.setBackground(Ui.glass(12f, 0x3D4DA3FF, Palette.ACC));
        imp.setPadding(18, 10, 18, 10);
        imp.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                openCarFilePicker();
            }
        });
        foot.addView(imp);
        TextView tip = Ui.text(c,
                "支持 PNG / JPG / WebP / BMP，透明背景效果最好；长边超过 1024 自动压缩，导入后复制到车机内部存储，拔 U 盘不影响。",
                10, Palette.TX, false);
        tip.setAlpha(0.45f);
        tip.setLineSpacing(0, 1.3f);
        foot.addView(tip, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));
        col.addView(foot, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 14, 0, 0));

        ViewGroup root = (host != null && host.overlayHost() != null)
                ? host.overlayHost() : this;
        root.addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        carModelOverlay = scrim;
    }

    /** 单个车模选项卡：预览图 + 名称 + 说明；选中态蓝边 + 对勾。 */
    private View carModelCard(Context c, final int model, boolean selected) {
        boolean hasCustom = model == Prefs.CAR_CUSTOM && CarModelStore.hasCustom(c);
        if (model == Prefs.CAR_CUSTOM && !hasCustom) selected = false;
        LinearLayout card = Ui.col(c);
        card.setPadding(12, 12, 12, 12);
        card.setBackground(Ui.glass(16f, selected ? 0x3D4DA3FF : 0x14FFFFFF,
                selected ? Palette.ACC : 0x33FFFFFF));
        card.setClickable(true);

        FrameLayout preview = Ui.frame(c);
        preview.setBackground(Ui.glass(12f, 0x1AFFFFFF, 0x1FFFFFFF));
        if (model == Prefs.CAR_AUTO) {
            /* 随昼夜：两张并排（左白车、右夜间亮灯） */
            LinearLayout pair = Ui.row(c);
            pair.setGravity(Gravity.CENTER);
            pair.addView(carThumb(c, R.drawable.mm_car_suv),
                    Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 4, 6, 2, 6));
            pair.addView(carThumb(c, R.drawable.mm_car_suv_drak),
                    Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 2, 6, 4, 6));
            preview.addView(pair, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        } else if (model == Prefs.CAR_CUSTOM) {
            CarModelStore.Loaded cu = CarModelStore.loadCustom(c);
            if (cu != null && cu.bitmap != null) {
                ImageView iv = new ImageView(c);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageBitmap(cu.bitmap);
                iv.setPadding(6, 6, 6, 6);
                preview.addView(iv, new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            } else {
                LinearLayout empty = Ui.col(c);
                empty.setGravity(Gravity.CENTER);
                TextView plus = Ui.text(c, "＋", 40, Palette.ACC, true);
                plus.setGravity(Gravity.CENTER);
                empty.addView(plus);
                TextView go = Ui.text(c, "从存储导入", 12, Palette.TX, false);
                go.setGravity(Gravity.CENTER);
                go.setAlpha(0.65f);
                empty.addView(go, Ui.lpm(LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT, 0, 0, 6, 0, 0));
                preview.addView(empty, new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
        } else {
            int res = model == Prefs.CAR_WHITE
                    ? R.drawable.mm_car_suv : R.drawable.mm_car_suv_drak;
            preview.addView(carThumb(c, res), new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        card.addView(preview, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        LinearLayout nameRow = Ui.row(c);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameRow.addView(Ui.text(c, CAR_MODEL_NAMES[model], 14, Palette.TX, selected));
        nameRow.addView(Ui.spacer(c));
        if (selected) {
            TextView tick = Ui.text(c, "\u2713", 16, Palette.ACC, true);
            nameRow.addView(tick);
        }
        card.addView(nameRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 0, 0));
        TextView desc = Ui.text(c, hasCustom ? "已导入 · 点按使用" : CAR_MODEL_DESCS[model],
                11, Palette.TX2, false);
        desc.setAlpha(0.7f);
        desc.setSingleLine(true);
        card.addView(desc, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 0, 0));

        card.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (model == Prefs.CAR_CUSTOM && !CarModelStore.hasCustom(getContext())) {
                    openCarFilePicker();
                    return;
                }
                chooseCarModel(model);
            }
        });
        return card;
    }

    private void chooseCarModel(int model) {
        if (prefs == null) return;
        prefs.setCarModel(model);
        refreshCarModelDesc();
        dismissCarModelPicker();
        if (listener != null) {
            listener.onCarModelChanged();
            listener.toast("车辆模型已切换：" + CAR_MODEL_NAMES[model]);
        }
    }

    private ImageView carThumb(Context c, int res) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    private void dismissCarModelPicker() {
        if (carModelOverlay == null) return;
        ViewGroup root = (ViewGroup) carModelOverlay.getParent();
        if (root != null) root.removeView(carModelOverlay);
        carModelOverlay = null;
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
        dismissCarModelPicker();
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
                "选一张图片作为极简导航卡车模：PNG / JPG / WebP / BMP，透明背景效果最好；导入后复制到车机内部存储。",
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
        if (carFilePath != null) carFilePath.setText("自动扫描：U 盘 + 车机");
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
        if (carFilePath != null) carFilePath.setText("找到 " + found.size() + " 张图片 · 点按即导入");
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

    /* ---------- 导入并应用 ---------- */

    private void importCarFrom(final String path) {
        if (carImporting) {
            if (listener != null) listener.toast("正在导入，请稍等");
            return;
        }
        carImporting = true;
        final Context app = getContext().getApplicationContext();
        if (listener != null) listener.toast("正在导入车模…");
        new Thread(new Runnable() {
            public void run() {
                final File out = CarModelStore.importImage(app, path);
                post(new Runnable() {
                    public void run() {
                        carImporting = false;
                        if (out == null) {
                            if (listener != null) {
                                listener.toast("导入失败：图片无法读取或写入车机存储");
                            }
                            return;
                        }
                        dismissCarFilePicker();
                        if (prefs != null) prefs.setCarModel(Prefs.CAR_CUSTOM);
                        refreshCarModelDesc();
                        if (listener != null) {
                            listener.onCarModelChanged();
                            listener.toast("自定义车模已导入并应用");
                        }
                        showCarModelPicker();
                    }
                });
            }
        }, "car-import").start();
    }

    /** v1.0.2 第 6 项：「锁定当前主页」行。开关同 rowToggle，但副文字要跟着主页变。 */
    private View lockRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "锁定当前主页", 14, Palette.TX, false));
        lockDesc = Ui.text(c, "", 11, Palette.TX, false);
        lockDesc.setAlpha(0.4f);
        texts.addView(lockDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        switches[3] = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                apply(3, on);
            }
        });
        r.addView(switches[3], Ui.lp(46, 26));

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 由 Activity 在 bind 与主页切换时喂当前主页名。 */
    public void refreshHomeLock(int homePageIndex) {
        if (prefs != null) setToggleState(switches[3], prefs.getHomeLock());
        if (lockDesc != null) {
            lockDesc.setText("当前：" + (homePageIndex == 0 ? "卡片式"
                    : homePageIndex == 1 ? "信息式" : "极简模式"));
        }
    }

    private void apply(int which, boolean on) {
        if (prefs == null) return;
        switch (which) {
            case 0:
                prefs.setNavDim(on);
                break;
            case 1:
                prefs.setNavInfoOn(0, on);
                if (listener != null) listener.onNavInfoChanged();
                break;
            case 2:
                prefs.setNavInfoOn(1, on);
                if (listener != null) listener.onNavInfoChanged();
                break;
            case 3:
                /* v1.0.2 第 6 项：锁定当前主页。重启保留由 Prefs 落盘保证。 */
                prefs.setHomeLock(on);
                if (listener != null) listener.onHomeLockChanged();
                break;
            case 4:
                /* v2.9.9：极简页毛玻璃效果。 */
                prefs.setMinimGlass(on);
                io.github.ybshayu.ns.ui.minim.MinimSkin.setGlass(on);
                if (listener != null) listener.onMinimGlassChanged();
                break;
            case 5:
                /* v2.9.18：USB 随机播放，偏好持久化 + 立即下发 + 重插自愈。 */
                io.github.ybshayu.ns.data.DataHub
                        .get(switches[5].getContext()).setUsbShuffle(on);
                break;
            case 6:
                /* v1.0.4：高德播报时把原车音量控制切到导航独立音量。 */
                if (listener != null) listener.onNaviVoiceVolumeChanged(on);
                break;
        }
        if (listener != null) {
            listener.toast("已保存");
        }
    }

    /* ---------- 天气 ---------- */

    private TextView weaDesc;
    private FrameLayout cityOverlay;

    /** 天气行：显示当前城市/数据状态，点开选城市。 */
    private View weatherRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showCityPicker();
            }
        });

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "天气", 14, Palette.TX, false));
        weaDesc = Ui.text(c, "自动定位", 11, Palette.TX, false);
        weaDesc.setAlpha(0.4f);
        texts.addView(weaDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 天气行副标题（由 Activity 的 refresh 喂）。 */
    public void setWeatherState(String s) {
        if (weaDesc != null && s != null) weaDesc.setText(s);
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

    private View link(Context c, String key, String desc, final int which) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenPage(which);
            }
        });
        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, key, 14, Palette.TX, false));
        TextView d = Ui.text(c, desc, 11, Palette.TX, false);
        d.setAlpha(0.4f);
        texts.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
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

    private View sys(Context c, String key, String desc, final String action) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (action == null) {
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
        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, key, 14, Palette.TX, false));
        TextView d = Ui.text(c, desc, 11, Palette.TX, false);
        d.setAlpha(0.4f);
        texts.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /* ================= v1.1.6：常用地址（输入提示接口 + 离线重放） ================= */

    /** 常用地址行：副标题显示名称 + 坐标状态，点开编辑浮层。 */
    private View customAddrRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showCustomAddrEditor();
            }
        });

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "常用地址（第三个快捷按钮）", 14, Palette.TX, false));
        customAddrDesc = Ui.text(c, "", 11, Palette.TX, false);
        customAddrDesc.setAlpha(0.4f);
        texts.addView(customAddrDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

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
        dismissCarModelPicker();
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

    /** 离开页面时收起浮层（城市选择 / 网络诊断）。 */
    public void dismissOverlays() {
        dismissChangelog();
        dismissAmapPicker();
        dismissCustomAddrEditor();
        dismissCarModelPicker();
        dismissCarFilePicker();
        if (cityOverlay != null) cityOverlay.setVisibility(GONE);
        if (diagOverlay != null) {
            ViewGroup p = (ViewGroup) diagOverlay.getParent();
            if (p != null) p.removeView(diagOverlay);
            diagOverlay = null;
        }
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 由 HomeActivity.refresh() 调用；导航/巡航中强制打开并置灰开关 2。 */
    public void setNavActive(boolean driving) {
        if (navDriving == driving) return;
        navDriving = driving;
        if (switches[2] != null) {
            switches[2].setEnabled(!driving);
            switches[2].setAlpha(driving ? 0.45f : 1f);
            if (driving) setToggleState(switches[2], true);
            else if (prefs != null) setToggleState(switches[2], prefs.getNavInfoOn(1));
        }
    }

    private View usbLyricRow(Context context) {
        LinearLayout r = Ui.row(context);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenUsbLyrics();
            }
        });
        LinearLayout texts = Ui.col(context);
        texts.addView(Ui.text(context, "USB 歌词", 14, Palette.TX, false));
        usbLyricDesc = Ui.text(context, "播放 USB 音乐后自动匹配同名 .lrc", 11, Palette.TX, false);
        usbLyricDesc.setAlpha(0.4f);
        usbLyricDesc.setSingleLine(true);
        usbLyricDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(usbLyricDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(context, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(context);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(context);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    public void setUsbLyricState(String s) {
        if (usbLyricDesc != null && s != null
                && !s.equals(usbLyricDesc.getText().toString())) {
            usbLyricDesc.setText(s);
        }
    }

    public void bind(Prefs p) {
        prefs = p;
        setToggleState(switches[0], p.getNavDim());
        if (switches[1] != null) setToggleState(switches[1], p.getNavInfoOn(0));
        if (switches[2] != null) setToggleState(switches[2], p.getNavInfoOn(1));
        if (switches[3] != null) setToggleState(switches[3], p.getHomeLock());
        if (switches[4] != null) setToggleState(switches[4], p.getMinimGlass());
        if (switches[5] != null) setToggleState(switches[5], p.getUsbShuffle());
        if (switches[6] != null) setToggleState(switches[6], p.getNaviVoiceVolumeFollow());
        refreshAmapPkgDesc();
        refreshCustomAddrDesc();
        refreshCarModelDesc();
        refreshSwatches();
        refreshCityChips();
    }
}
