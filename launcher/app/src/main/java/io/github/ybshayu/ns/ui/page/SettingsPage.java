package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Health;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WeatherCities;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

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

    /* v2.1.5：系统自检面板。每 2 秒刷一次，但只在页面可见时才真的更新。 */
    private TextView[] healthBinder;
    private TextView healthAmap, healthWeather, healthNet, healthGps, healthLog;
    private final Runnable healthRefresh = new Runnable() {
        public void run() {
            if (isShown()) refreshHealth();
            postDelayed(this, 2000);
        }
    };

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
        c1.addView(rowToggle(c, 1, "卡片页显示导航信息", "关闭后卡片页仅剩天气/音乐/应用三卡"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(rowToggle(c, 2, "信息页显示驾驶信息", "关闭后只保留天气与音乐，导航/灯组/车道/车速全隐藏"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(rowToggle(c, 6, "原车导航独立音量", "高德播报时，旋钮和音量键调节导航音量"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v1.0.2 第 6 项：锁定当前主页。开启后左右滑动不再切换主页；
         * 副文字实时显示当前主页样式，用户仍可从设置里的入口主动更换。 */
        c1.addView(lockRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v2.9.9：极简页毛玻璃效果开关（默认开） */
        c1.addView(rowToggle(c, 4, "极简页毛玻璃效果", "卡片模糊壁纸 · 关闭恢复纯色卡面"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        /* v2.9.18：USB 随机播放（重插 U 盘后自动保持随机） */
        c1.addView(rowToggle(c, 5, "USB 随机播放", "重插 U 盘后保持随机模式"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(amapPkgRow(c), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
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

        refreshHealth();
        postDelayed(healthRefresh, 2000);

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

    /** 离开页面时收起浮层（城市选择 / 网络诊断）。 */
    public void dismissOverlays() {
        dismissChangelog();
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

    public void bind(Prefs p) {
        prefs = p;
        setToggleState(switches[0], p.getNavDim());
        setToggleState(switches[1], p.getNavInfoOn(0));
        setToggleState(switches[2], p.getNavInfoOn(1));
        setToggleState(switches[3], p.getHomeLock());
        setToggleState(switches[4], p.getMinimGlass());
        setToggleState(switches[5], p.getUsbShuffle());
        setToggleState(switches[6], p.getNaviVoiceVolumeFollow());
        refreshAmapPkgDesc();
        refreshSwatches();
        refreshCityChips();
    }
}
